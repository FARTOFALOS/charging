package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Pure rules for manual commands through Tuya Cloud: request bodies, property codes, the 1 A ramp when the
 * current is lowered while charging, the read-back verdict and Tuya's error codes in Russian. No Android and no
 * network, so tools/tests/CloudControlTest.java checks all of it on a desktop JDK.
 *
 * Tuya OpenAPI calls used (docs: developer.tuya.com → Cloud Development → API Reference):
 * - write: POST /v2.0/cloud/thing/{device_id}/shadow/properties/issue, body {"properties":"{\"code\":value}"} —
 *   "properties" is a string of JSON keyed by the property code, not by dp_id. success only means the cloud
 *   took the request; the station's own new report is what confirms it.
 * - fallback when that answers 2008: POST /v1.0/iot-03/devices/{device_id}/commands, {"commands":[{code, value}]}.
 * - read-back: GET /v2.0/cloud/thing/{device_id}/shadow/properties (value, dp_id, code and report time).
 * Codes come only from the station's own shadow read; they are never guessed.
 */
final class CloudControl {
    private CloudControl() { }

    /** Feyree tripped an error when the current dropped 16 → 8 A at once while charging; 1 A steps are the owner's choice. */
    static final int STEP_A = 1;
    /** At least this long between two ramp steps: the station ramps about 1 A per 8 s. */
    static final long STEP_MS = 8000;
    /** Read-backs after each write, counted from the write. The last one is the deadline: then the result is unknown. */
    static final long[] VERIFY_AT = {5000, 15000, 30000, 45000};
    /** A cloud command that waited longer than this is not sent: the owner confirmed it for "now". */
    static final long QUEUE_MS = 60000;
    /** Phone and Tuya clocks may differ a little: a report up to this much before the write still counts. */
    static final long CLOCK_SKEW_MS = 30000;
    /** After a stop sent through the cloud, a stop the station reports within this time is the owner's, not a failure. */
    static final long STOP_QUIET_MS = 120000;
    /** Manual controls use the last poll this long when it said the station is online (polls are ten minutes apart). */
    static final long VIEW_MS = 15 * 60000L;
    /** Tuya: "command or value not supported" by the shadow write; the v1 commands call is tried instead. */
    static final int NOT_SUPPORTED = 2008;

    static final String NOT_SENT = "Нет связи с облаком Tuya — команда не отправлена.";
    static final String NO_ANSWER = "Облако Tuya не ответило на команду. Результат неизвестен; повторно не отправляю — проверьте показания.";

    enum Kind { VALUE, START, STOP }
    enum Verdict { CONFIRMED, PENDING }

    static Kind kind(String dp, Object value) {
        if (!"124".equals(dp)) return Kind.VALUE;
        return "OpenCharging".equals(value) ? Kind.START : Kind.STOP;
    }

    // ------------------------------------------------------------------ request bodies

    private static final Pattern CODE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    static boolean validCode(String code) { return code != null && CODE.matcher(code).matches(); }

    /** JSON text of one value. Only whole numbers, booleans and strings are ever written to the station. */
    static String json(Object value) {
        if (value instanceof Boolean) return value.toString();
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte)
            return Long.toString(((Number) value).longValue());
        if (value instanceof String) return quote((String) value);
        throw new IllegalArgumentException("Недопустимое значение команды");
    }

    /** A JSON string literal: quote, backslash and control characters escaped. Same bytes on Android and desktop. */
    static String quote(String s) {
        StringBuilder out = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') out.append('\\').append(ch);
            else if (ch < 0x20) out.append(String.format(Locale.US, "\\u%04x", (int) ch));
            else out.append(ch);
        }
        return out.append('"').toString();
    }

    private static void requireCode(String code) {
        if (!validCode(code)) throw new IllegalArgumentException("Недопустимый код свойства Tuya");
    }

    /** Body of the shadow write: one code per call, "properties" is itself a JSON string. */
    static String issueBody(String code, Object value) {
        requireCode(code);
        return "{\"properties\":" + quote("{" + quote(code) + ":" + json(value) + "}") + "}";
    }

    /** Body of the v1 commands call (fallback after 2008). */
    static String commandsBody(String code, Object value) {
        requireCode(code);
        return "{\"commands\":[{\"code\":" + quote(code) + ",\"value\":" + json(value) + "}]}";
    }

    // ------------------------------------------------------------------ property codes

    /**
     * dp_id → property code from one shadow read. Entries without a plain code are skipped, and a dp that shows
     * two different codes is dropped: a command for it is refused rather than sent under a guessed name.
     */
    static Map<String, String> codes(JSONArray properties) {
        Map<String, String> out = new TreeMap<>();
        Set<String> conflict = new HashSet<>();
        for (int i = 0; properties != null && i < properties.length(); i++) {
            JSONObject p = properties.optJSONObject(i);
            if (p == null || p.isNull("dp_id") || !(p.opt("code") instanceof String)) continue;
            String dp = p.optString("dp_id", ""), code = (String) p.opt("code");
            if (!dp.matches("[0-9]+") || !validCode(code)) continue;
            String known = out.get(dp);
            if (known != null && !known.equals(code)) conflict.add(dp);
            else out.put(dp, code);
        }
        for (String dp : conflict) out.remove(dp);
        return Collections.unmodifiableMap(out);
    }

    // ------------------------------------------------------------------ the station's state from a poll

    /**
     * The reading as if every value were measured at {@code at}. Tuya keeps each property's latest report, so for
     * a station Tuya says is online right now the latest values are its current state, however long ago they changed.
     */
    static TelemetrySnapshot asFresh(TelemetrySnapshot data, long at, long maxAge) {
        Map<String, Long> times = new TreeMap<>();
        for (String dp : data.values.keySet()) times.put(dp, at);
        return new TelemetrySnapshot(at, data.values, times, maxAge);
    }

    /** Why a command may not go out after its check poll, or null: Tuya must say "online" now and return the properties. */
    static String offlineRefusal(Boolean online, TelemetrySnapshot data) {
        if (Boolean.FALSE.equals(online)) return "Станция не в сети Tuya — команда не отправлена.";
        if (online == null) return "Tuya не подтвердила, что станция в сети, — команда не отправлена.";
        if (data == null || data.values.isEmpty()) return "Tuya не вернула свойства станции — команда не отправлена.";
        return null;
    }

    static double number(Object value, double scale) {
        if (value == null || !(scale > 0)) return Double.NaN;
        try {
            double v = Double.parseDouble(String.valueOf(value).trim()) / scale;
            return Double.isFinite(v) ? v : Double.NaN;
        } catch (NumberFormatException e) { return Double.NaN; }
    }

    /** Charging by the latest values: the state says so, or the last reported current is at least the threshold. */
    static boolean charging(TelemetrySnapshot t, String stateDp, String currentDp, double scale, double threshold) {
        if ("charing".equals(String.valueOf(t.values.get(stateDp)))) return true;
        double amps = number(t.values.get(currentDp), scale);
        return threshold > 0 && Double.isFinite(amps) && amps >= threshold;
    }

    /** Known not to be charging: a state other than "charing" and a current below the threshold. */
    static boolean notCharging(TelemetrySnapshot t, String stateDp, String currentDp, double scale, double threshold) {
        Object state = t.values.get(stateDp);
        double amps = number(t.values.get(currentDp), scale);
        return state != null && !"charing".equals(String.valueOf(state)) && threshold > 0
                && Double.isFinite(amps) && amps >= 0 && amps < threshold;
    }

    // ------------------------------------------------------------------ current ramp

    static int clamp(int amps, int min, int cap) { return Math.max(min, Math.min(cap, amps)); }

    /**
     * Values to write, in order, to take the station's setting {@code from} to {@code target} amps, all within
     * [min, cap] (cap = the lower of the station's maximum and the owner's line limit). Raising, or lowering while
     * not charging, is one write. Lowering while charging goes down 1 A per write, never above the cap even when the
     * station was set above it. Empty: nothing to write. Null: the setting or the range is unknown.
     */
    static int[] steps(int from, int target, boolean charging, int min, int cap) {
        if (min <= 0 || cap < min || from <= 0) return null;
        int goal = clamp(target, min, cap);
        if (goal == from) return new int[0];
        if (goal > from || !charging) return new int[] {goal};
        int first = Math.min(from - STEP_A, cap);
        int[] out = new int[(first - goal) / STEP_A + 1];
        for (int i = 0; i < out.length; i++) out[i] = first - i * STEP_A;
        out[out.length - 1] = goal;
        return out;
    }

    // ------------------------------------------------------------------ read-back

    /**
     * A report of {@code dp} that came after the write: newer than the one read just before it, and not older than
     * the write minus the clock allowance. Both times are the station's report times from Tuya.
     */
    static boolean newer(TelemetrySnapshot before, TelemetrySnapshot after, String dp, long sentAt) {
        Long at = after.observedAt.get(dp);
        if (at == null) return false;
        Long was = before == null ? null : before.observedAt.get(dp);
        return (was == null || at > was) && at >= sentAt - CLOCK_SKEW_MS;
    }

    static boolean same(Object a, Object b) {
        if (a == null || b == null) return false;
        if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        return String.valueOf(a).trim().equals(String.valueOf(b).trim());
    }

    /**
     * Has the station confirmed the write? A value: it reports the new value after the write. Start: the state
     * becomes "charing" (the current may lag). Stop: the state leaves "charing", or the current falls below the
     * threshold. The cloud's acceptance alone never confirms anything.
     */
    static Verdict verify(Kind kind, String dp, Object target, TelemetrySnapshot before, TelemetrySnapshot after,
                          long sentAt, String stateDp, String currentDp, double scale, double threshold) {
        if (after == null) return Verdict.PENDING;
        boolean ok;
        switch (kind) {
            case START:
                ok = newer(before, after, stateDp, sentAt) && "charing".equals(String.valueOf(after.values.get(stateDp)));
                break;
            case STOP:
                double amps = number(after.values.get(currentDp), scale);
                ok = newer(before, after, stateDp, sentAt) && after.values.get(stateDp) != null
                        && !"charing".equals(String.valueOf(after.values.get(stateDp)))
                        || newer(before, after, currentDp, sentAt) && threshold > 0 && amps >= 0 && amps < threshold;
                break;
            default:
                ok = newer(before, after, dp, sentAt) && same(target, after.values.get(dp));
        }
        return ok ? Verdict.CONFIRMED : Verdict.PENDING;
    }

    /** A stop reported at {@code reportAt} follows the owner's stop sent through the cloud at {@code stopAt}. */
    static boolean afterOwnStop(long reportAt, long stopAt) {
        return stopAt > 0 && reportAt >= stopAt - CLOCK_SKEW_MS && reportAt <= stopAt + STOP_QUIET_MS;
    }

    // ------------------------------------------------------------------ Tuya error codes

    static boolean tokenError(int code) { return code == 1010 || code == 1011 || code == 1012; }

    /** Why Tuya refused, for the owner. A refusal means the command was not carried out. */
    static String errorText(int code) {
        switch (code) {
            case 1010: case 1011: case 1012:
                return "Ключ доступа Tuya устарел (код " + code + "), обновлю его. Повторите команду.";
            case 1100: case 1109:
                return "Tuya отклонила параметры команды (код " + code + ").";
            case 1106:
                return "Нет права на управление (код 1106). В проекте Tuya привяжите аккаунт приложения Tuya с правом "
                        + "управления или переключите устройство в режим DP Instruction.";
            case 2001: case 40000801:
                return "Станция не в сети Tuya (код " + code + ").";
            case NOT_SUPPORTED:
                return "Станция не поддерживает эту команду через облако (код 2008).";
            case 28841002:
                return "Закончился пробный период Tuya IoT Core (код 28841002). Продлите его на platform.tuya.com.";
            case 28841004:
                return "Исчерпана квота запросов Tuya (код 28841004).";
            case 1110: case 1111: case 1113:
                return "Слишком частые запросы к Tuya (код " + code + "). Подождите минуту и повторите.";
            default:
                return "Tuya отказала (код " + code + ").";
        }
    }
}

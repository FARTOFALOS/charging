package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Power outages at home, judged by whether the station is online in Tuya Cloud (or answers on the LAN).
 * The station has no battery: offline usually means the power is off, but it can also mean the modem lost
 * its internet. Every time here is a window, not a moment:
 * - Tuya marks a Wi-Fi device offline 90-225 s after its last data (60 s heartbeat, 75 s server check,
 *   two empty checks; support.tuya.com Kd7zavltjyadq, Kavbmrrjbhiq4), and shows it online for that long
 *   after it died;
 * - we poll every 10 minutes, and confirm a first "offline" with one more poll a few minutes later, so a
 *   short modem blip is not reported as an outage.
 */
final class PowerWatch {
    static final long TUYA_OFFLINE_MIN = 90000, TUYA_OFFLINE_MAX = 225000;
    /**
     * Latest the station can have died before Tuya calls it offline. The 90 s minimum counts from its last
     * heartbeat, and an idle station can die up to a heartbeat (60 s) after that, so only 30 s is certain.
     */
    static final long LOST_MARGIN = 30000;
    /** Power on -> modem and station booted, on Wi-Fi and shown online in Tuya (the modem may reboot too). */
    static final long BOOT_DELAY = 300000;
    /** A first "offline" is confirmed only after this long, whatever triggers the next poll. */
    static final long CONFIRM_AFTER = 210000;
    /** Observations further apart than this may hide a return and a new outage between them. */
    static final long GAP = 45 * 60000L;  // polls are 30 min apart
    /** Windows wider than this are not used for averages. */
    static final long PRECISE = 35 * 60000L;
    static final long OVERDUE_MIN = 6 * 3600000L;
    static final int KEEP = 50;

    enum Event { NONE, SUSPECT, LOST, BACK }

    static final class Outage {
        long lostFrom, lostTo, backFrom, backTo; // lostFrom 0 = not known; back* 0 = still out
        int restart = -1;                        // Tuya log "device restart": -1 not read, 0 none, 1 seen
        boolean overdueSent, gap;                // gap: we stopped observing mid-outage, so it may be several
        long lostAt() { return lostFrom == 0 ? lostTo : (lostFrom + lostTo) / 2; }
        long backAt() { return (backFrom + backTo) / 2; }
        boolean done() { return backTo > 0; }
        long duration() { return done() ? Math.max(0, backAt() - lostAt()) : 0; }
        boolean precise() { return !gap && lostFrom > 0 && lostTo - lostFrom <= PRECISE && backTo - backFrom <= PRECISE; }
        JSONObject json() throws Exception {
            return new JSONObject().put("lf", lostFrom).put("lt", lostTo).put("bf", backFrom).put("bt", backTo)
                    .put("rs", restart).put("od", overdueSent).put("gap", gap);
        }
        static Outage of(JSONObject o) {
            Outage x = new Outage();
            x.lostFrom = o.optLong("lf"); x.lostTo = o.optLong("lt"); x.backFrom = o.optLong("bf"); x.backTo = o.optLong("bt");
            x.restart = o.optInt("rs", -1); x.overdueSent = o.optBoolean("od"); x.gap = o.optBoolean("gap");
            return x;
        }
    }

    int state;          // 0 unknown, 1 online, -2 offline once (waiting for confirmation), -1 outage
    long lastOnline;    // newest time the station is known to have been alive
    long suspectAt;     // poll that first saw it offline
    long lastOffline;   // newest poll that saw it offline
    long lastSeen;      // newest observation of any kind
    Outage current;     // ongoing outage
    final List<Outage> log = new ArrayList<>(); // finished outages, oldest first

    /**
     * One observation. {@code reports} are the station's own report times from this poll (may be empty).
     * {@code cloud}: true for a Tuya Cloud answer (online lags reality), false for a LAN frame (exact).
     */
    Event update(long now, boolean online, Collection<Long> reports, boolean cloud) {
        boolean gap = lastSeen > 0 && now - lastSeen > GAP;
        lastSeen = Math.max(lastSeen, now);
        if (gap && current != null) current.gap = true;
        if (online) {
            long alive = cloud ? now - TUYA_OFFLINE_MAX : now;
            for (Long r : reports) if (r != null && r <= now && r > alive) alive = r;
            Event e = Event.NONE;
            if (state == -1 && current != null) {
                // Back after the last "offline" poll minus boot time, and no later than its first new report.
                long first = Long.MAX_VALUE;
                if (cloud) for (Long r : reports) if (r != null && r > lastOffline && r <= now && r < first) first = r;
                long to = first == Long.MAX_VALUE ? now : first;
                current.backTo = to;
                current.backFrom = Math.min(to, Math.max(current.lostTo, lastOffline - BOOT_DELAY));
                log.add(current);
                while (log.size() > KEEP) log.remove(0);
                current = null;
                e = Event.BACK;
            }
            state = 1;
            suspectAt = 0;
            if (alive > lastOnline) lastOnline = alive;
            return e;
        }
        lastOffline = now;
        if (state == -1) return Event.NONE;
        // A suspicion from before a gap in observation may belong to an outage that has since ended.
        if (state != -2 || gap) { state = -2; suspectAt = now; return Event.SUSPECT; }
        if (now - suspectAt < CONFIRM_AFTER) return Event.NONE;
        Outage o = new Outage();
        o.lostFrom = lastOnline;
        o.lostTo = Math.max(lastOnline, suspectAt - LOST_MARGIN);
        current = o;
        state = -1;
        return Event.LOST;
    }

    /**
     * Narrow the newest outage with Tuya's device log (type 1 online, 2 offline, 9 restart).
     * Each entry is {type, event_time}. Times outside the outage are ignored.
     */
    void refine(Outage o, List<long[]> events) {
        if (o == null || events == null) return;
        long backEnd = o.backTo == 0 ? Long.MAX_VALUE : o.backTo, offline = 0;
        for (long[] e : events)  // Tuya's own "offline" for this outage: the last one before our offline polls ended
            if (e[0] == 2 && e[1] >= o.lostFrom && e[1] <= lastOffline && e[1] > offline) offline = e[1];
        long online = Long.MAX_VALUE;
        boolean restart = false;
        for (long[] e : events) {
            if (e[0] == 1 && e[1] > Math.max(o.lostFrom, offline) && e[1] <= backEnd && e[1] < online) online = e[1];
            if (e[0] == 9 && e[1] > o.lostFrom && e[1] <= backEnd) restart = true;
        }
        if (offline > 0) { // went silent 90-225 s before Tuya called it offline
            long from = Math.max(o.lostFrom, offline - TUYA_OFFLINE_MAX), to = Math.min(o.lostTo, offline - LOST_MARGIN);
            if (from <= to) { o.lostFrom = from; o.lostTo = to; }
        }
        if (online != Long.MAX_VALUE && o.done()) { // reconnects within seconds of booting
            long to = Math.min(o.backTo, online), from = Math.max(o.backFrom, online - BOOT_DELAY);
            if (from <= to) { o.backFrom = from; o.backTo = to; }
        }
        o.restart = restart ? 1 : 0;
    }

    /** True once per outage when it lasts much longer than usual: the modem may be off or asleep. */
    boolean overdue(long now) {
        if (current == null || current.overdueSent) return false;
        long limit = Math.max(OVERDUE_MIN, 2 * typicalOutage());
        if (now - current.lostTo < limit) return false;
        current.overdueSent = true;
        return true;
    }

    private static long median(List<Long> v) {
        if (v.size() < 2) return 0;
        Collections.sort(v);
        int n = v.size();
        return n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2;
    }

    /** Median length of the last precise outages, or 0 with fewer than two. */
    long typicalOutage() {
        List<Long> v = new ArrayList<>();
        for (int i = log.size() - 1; i >= 0 && v.size() < 5; i--) if (log.get(i).precise()) v.add(log.get(i).duration());
        return median(v);
    }

    /** Median time with power between precise outages, or 0 with fewer than two gaps. */
    long typicalUptime() {
        List<Long> v = new ArrayList<>();
        for (int i = log.size() - 1; i >= 1 && v.size() < 5; i--) {
            if (!log.get(i).precise() || !log.get(i - 1).precise()) continue;
            long gap = log.get(i).lostAt() - log.get(i - 1).backAt();
            if (gap > 0 && gap < 48 * 3600000L) v.add(gap);
        }
        return median(v);
    }

    String lostText(long now) {
        Outage o = current;
        StringBuilder s = new StringBuilder("Станция пропала из облака Tuya, вероятно, нет света. ");
        s.append(o.lostFrom == 0 ? "Свет пропал до " + hm(o.lostTo, now) : window("Свет пропал", o.lostFrom, o.lostTo, now)).append('.');
        if (!log.isEmpty()) {
            long up = o.lostAt() - log.get(log.size() - 1).backAt();
            if (up > 0 && up < 48 * 3600000L) s.append(" Свет был ").append(dur(up)).append('.');
        }
        long typical = typicalOutage();
        if (typical > 0) s.append(" Обычно отключение длится ").append(dur(typical))
                .append(", ориентировочно свет вернётся около ").append(hm(o.lostAt() + typical, now)).append('.');
        s.append(" Если пропал только интернет модема, это выглядит так же.");
        return s.toString();
    }

    String backText(long now) {
        Outage o = log.get(log.size() - 1);
        StringBuilder s = new StringBuilder(window("Свет вернулся", o.backFrom, o.backTo, now)).append('.');
        if (o.lostFrom > 0 && !o.gap) s.append(" Без света ").append(dur(o.duration())).append('.');
        else if (o.gap) s.append(" Были перерывы в проверках, поэтому длительность неточная: свет мог появляться и пропадать снова.");
        if (o.restart == 1) s.append(" По журналу Tuya станция перезагружалась, значит, пропадало питание.");
        long typical = typicalUptime();
        if (typical > 0) s.append(" Обычно свет держится ").append(dur(typical))
                .append(", следующее отключение ориентировочно около ").append(hm(o.backAt() + typical, now)).append('.');
        return s.toString();
    }

    String overdueText(long now) {
        return "Станции нет в сети уже " + dur(now - current.lostTo) + ". Если свет уже есть, возможно, модем Huawei "
                + "разрядился или уснул: его может понадобиться включить кнопкой.";
    }

    static String window(String what, long from, long to, long now) {
        if (to - from <= 3 * 60000) return what + " около " + hm(to, now);
        boolean dated = !sameDay(from, now) || !sameDay(to, now);  // both ends dated, or neither
        return what + " между " + hm(from, dated) + " и " + hm(to, dated);
    }

    static boolean sameDay(long a, long b) {
        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.US);
        return day.format(new Date(a)).equals(day.format(new Date(b)));
    }

    /** HH:mm, with the date when it is not the same day as {@code now}. */
    static String hm(long t, long now) { return hm(t, !sameDay(t, now)); }

    static String hm(long t, boolean dated) {
        return new SimpleDateFormat(dated ? "dd.MM HH:mm" : "HH:mm", Locale.US).format(new Date(t));
    }

    static String dur(long ms) {
        long min = Math.max(1, Math.round(ms / 60000.0)), h = min / 60;
        return h == 0 ? "около " + min + " мин" : "около " + h + " ч " + (min % 60) + " мин";
    }

    String save() {
        try {
            JSONArray a = new JSONArray();
            for (Outage o : log) a.put(o.json());
            return new JSONObject().put("s", state).put("on", lastOnline).put("su", suspectAt).put("off", lastOffline).put("seen", lastSeen)
                    .put("cur", current == null ? JSONObject.NULL : current.json()).put("log", a).toString();
        } catch (Exception e) { return ""; }
    }

    static PowerWatch load(String json) {
        PowerWatch w = new PowerWatch();
        if (json == null || json.isEmpty()) return w;
        try {
            JSONObject o = new JSONObject(json);
            w.state = o.optInt("s"); w.lastOnline = o.optLong("on"); w.suspectAt = o.optLong("su"); w.lastOffline = o.optLong("off"); w.lastSeen = o.optLong("seen");
            JSONObject cur = o.optJSONObject("cur");
            if (cur != null) w.current = Outage.of(cur);
            JSONArray a = o.optJSONArray("log");
            for (int i = 0; a != null && i < a.length(); i++) w.log.add(Outage.of(a.getJSONObject(i)));
            if (w.state == -1 && w.current == null) w.state = 0;
        } catch (Exception e) { return new PowerWatch(); }
        return w;
    }
}

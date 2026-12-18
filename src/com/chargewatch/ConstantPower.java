package com.chargewatch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/**
 * «Постоянная мощность» (owner, 18.12.2026): keep the power the owner chose (kW) while the grid wanders between
 * ~198 and ~220 V, by moving the station's current setpoint 1 A at a time: up when the voltage sags, down when it
 * recovers. Pure Java (no Android), so tools/tests/ConstantPowerTest.java checks it on a desktop JDK. The service
 * (MonitorService.constantPowerTick) feeds readings in and sends what it returns through the local command queue,
 * where validate() checks every value again. Decision and rejected alternatives: docs/DECISIONS.md, 18.12.2026.
 *
 * - Setpoint from the voltage: I = P / U, U = median of the last 60 s of voltage readings (at least 6 of them).
 *   The car's own current is not integrated: a car that limits itself (end of charge) would wind the setpoint up.
 * - One amp per command (the owner's ramp: Feyree tripped an error when the current dropped 16 → 8 A at once),
 *   within [station minimum, min(station maximum, saved line limit)]. No line limit: no command at all.
 * - Dead band ±1 A around the need P / U (a 2 A wide range, owner 18.12: the current may wander between e.g. 19.9 and 20.9 A
 *   without a command), so a voltage that drifts by a couple of volts, or a car that sits a fraction of an amp off, does not
 *   move the setpoint.
 * - At most one step per minute (the owner's word 18.12: «подстраивать не часто, раз в минуту»), so every step is
 *   decided only on readings taken under the present setpoint. A 4 A change takes 4 minutes; that is the owner's choice.
 * - The reference is the current the car really takes, not the setpoint: a car takes less than set (owner 18.12: set 28 A,
 *   the car follows with a gap), so the setpoint is raised until the real current reaches P / U. A car that sags
 *   to ~14 A lets a raise of 1-2 A through (owner 18.12); only when fourteen raises in a row added less than 0.3 A each (owner
 *   18.12: the car drops from e.g. 22 to 14 A on a sag and takes more only once the setpoint is above the first one) is the car taken to limit itself (end of charge): no raise for 10 minutes, then one more probe. When the grid recovers and
 *   the car takes everything it is given, the real current is above P / U: the setpoint comes down at once by the
 *   whole excess, once a minute (owner 18.12: the house breakers must not trip), at least 1 A. No raise either while the voltage (the median, and the newest reading) is below
 *   the sag threshold; yields to «Защита от просадки»; holds without fresh data, when not charging, after a manual
 *   current (paused until resumed), at a limit stop, on a station fault,
 *   around a scheduled start or stop (the schedule skips its minute when the queue is busy), read-only and away from home.
 */
final class ConstantPower {
    /** Voltage median window, and readings needed in it before any decision (the station is polled every 5 s). */
    static final long WINDOW_MS = 60000;
    static final int MIN_SAMPLES = 6;
    /** No voltage reading for this long breaks the window: older readings are dropped (MonitorService.OFFLINE_MS). */
    static final long GAP_MS = 20000;
    /**
     * At most one step per minute, near or far (owner 18.12). HOLD_MS equals WINDOW_MS, so a step is decided only on
     * readings taken under the present setpoint. RAMP_MS was 15 s for far steps; the owner chose once a minute.
     */
    static final long HOLD_MS = WINDOW_MS;
    static final long RAMP_MS = 60000;
    static final double FAR_A = 2.0;
    /** A step only when the exact need is this far from the current: the range is 2 A wide (owner 18.12). */
    static final double DEADBAND_A = 0.6;
    /** A raise that adds less than this to the real current is futile; FUTILE_MAX of them in a row: the car limits itself. */
    static final double RAISE_GAIN_A = 0.3;
    static final int FUTILE_MAX = 14;
    /** After that, no raise for this long, then one probe. */
    static final long PROBE_MS = 10 * 60000L;
    /**
     * The setpoint never stands more than this above what the car takes (owner 18.12: the car once took 22 A at once when
     * the climate came on with 32 A set). Its sag gap is 6-8 A; 10 A covers it. At the end of charge only 2 A.
     */
    static final int HEADROOM_A = 10, TAPER_HEAD_A = 2;
    /** After a command the station refused or did not confirm. */
    static final long RETRY_MS = 5 * 60000L;
    static final int STEP_A = 1;
    private static final int MAX_SAMPLES = 240;

    enum Reason {
        OFF, NO_TARGET, PAUSED, NO_LIMIT, REMOTE, OBSERVE_ONLY, NO_CONTROL, NO_RANGE, LIMIT_BELOW_MIN, STALE, IDLE,
        LIMIT_STOP, FAULT, OUT_OF_RANGE, ABOVE_LIMIT, SAG, BUSY, SCHEDULE, RETRY, FILTERING,
        AT_MAX, LOW_GRID, CAR_LIMITED, AT_MIN, ON_TARGET, WAIT, STEP, PRESET, TAPER, HEADROOM, KW_CAP
    }

    /** Screen colour of a decision: 0 waiting or idle, 1 regulating, 2 the target is not reached or needs the owner. */
    static final int QUIET = 0, NORMAL = 1, WARN = 2;

    /** What the service knows at one tick. The defaults mean "nothing known". */
    static final class Input {
        boolean on;                      // the mode's switch
        double targetKw = Double.NaN;    // target power, kW
        boolean paused;                  // a current set by hand while the mode was on
        double lineLimit = Double.NaN;   // saved «Максимальный ток», A (NaN or ≤ 0: not set)
        boolean remote, observeOnly;
        boolean control;                 // a write over the LAN is possible: running, connected, protocol 3.3
        int min, max;                    // station range from its nominal, A (0: unknown)
        boolean fresh;                   // voltage, current, setpoint, nominal and state are fresh
        int set = -1;                    // setpoint on the station, A (-1: unknown)
        boolean charging;                // state "charing" and the current at or above the alarm threshold
        double amps = Double.NaN;        // current the car takes, A
        double readVolts = Double.NaN;   // the newest voltage reading, V (for the idle preset)
        boolean taper;                   // the car is nearly full and lowers its current slowly (Taper)
        boolean limitReached;            // energy or percent limit: a stop is due
        boolean fault;                   // station fault bits or the error state
        boolean sag;                     // «Защита от просадки» is acting or about to
        double sagV = Double.NaN;        // its threshold (shown only; the mode raises below it too, owner 19.12)
        boolean busy;                    // a command is queued or being verified, or a manual one has priority
        boolean schedule;                // a scheduled start or stop is due within a minute: it needs a free queue
    }

    static final class Decision {
        final Reason reason;
        /** The setpoint to send now, A, or -1. */
        final int amps;
        final String text;
        final int level;
        Decision(Reason reason, int amps, String text, int level) {
            this.reason = reason; this.amps = amps; this.text = text; this.level = level;
        }
    }

    private static final class Sample {
        final long t; final double v;
        Sample(long t, double v) { this.t = t; this.v = v; }
    }

    private final ArrayList<Sample> samples = new ArrayList<>();
    private int lastSet = -1;
    private boolean changed;
    private long changedAt;
    private long retryAt;
    private boolean retrying;
    private int failedAmps = -1;
    private double volts = Double.NaN;
    private boolean pendingUp;
    private int pendingTo = -1, futile;
    private double pendingAmps = Double.NaN;
    private long probeAt;

    /** A voltage reading of the station (V) at monotonic time t (ms). Repeats and impossible values are ignored. */
    void voltage(long t, double v) {
        if (!Double.isFinite(v) || v < 50 || v > 400) return;
        int n = samples.size();
        if (n > 0) {
            long last = samples.get(n - 1).t;
            if (t <= last) return;
            if (t - last > GAP_MS) samples.clear();
        }
        samples.add(new Sample(t, v));
        trim(t);
    }

    /** A command for a new setpoint went into the queue. */
    void sent(long now) {
        changed = true;
        changedAt = now;
        retrying = false;
    }

    /** The station refused the command, did not confirm it, or the queue did not take it: wait before trying again. */
    void failed(long now, int amps) {
        retrying = true;
        retryAt = now + RETRY_MS;
        failedAmps = amps;
    }

    /** Filtered voltage for the screen (median of the window), NaN when there are too few readings. */
    double volts() { return volts; }

    Decision decide(long now, Input in) {
        trim(now);
        if (!samples.isEmpty() && now - samples.get(samples.size() - 1).t > GAP_MS) samples.clear();
        volts = median();
        if (in.fresh && in.set >= 0 && in.set != lastSet) {
            // Any change of the setpoint (ours confirmed, the protection's, the owner's) restarts the step interval.
            if (lastSet >= 0) { changed = true; changedAt = now; }
            lastSet = in.set;
            if (in.set != pendingTo) pendingUp = false;
        }
        if (pendingUp && in.fresh && in.set == pendingTo && Double.isFinite(in.amps) && changed && now - changedAt >= HOLD_MS) {
            // The raise has been under the station for a minute: did the car take more?
            futile = in.amps - pendingAmps < RAISE_GAIN_A ? futile + 1 : 0;
            if (futile >= FUTILE_MAX) probeAt = now + PROBE_MS;
            pendingUp = false;
        }
        String head = head(in.targetKw);
        if (!in.on) { retrying = false; return new Decision(Reason.OFF, -1, "", QUIET); }
        if (!(in.targetKw > 0)) return quiet(Reason.NO_TARGET, "Цель мощности не задана", WARN);
        if (!(in.lineLimit > 0)) return quiet(Reason.NO_LIMIT, head + " · задайте предел линии в настройках", WARN);
        if (in.paused) return quiet(Reason.PAUSED, head + " · пауза: ток задан вручную", QUIET);
        if (in.remote) return quiet(Reason.REMOTE, head + " · вне дома не регулирую: только по Wi-Fi", QUIET);
        if (in.observeOnly) return quiet(Reason.OBSERVE_ONLY, head + " · только наблюдение", QUIET);
        if (!in.control) { samples.clear(); return quiet(Reason.NO_CONTROL, head + " · нет управления по Wi-Fi", QUIET); }
        if (in.min <= 0 || in.max < in.min) return quiet(Reason.NO_RANGE, head + " · номинал станции не получен", QUIET);
        int cap = (int) Math.min(in.max, Math.floor(in.lineLimit));
        if (cap < in.min)
            return quiet(Reason.LIMIT_BELOW_MIN, head + " · предел линии " + cap + " А ниже минимума станции " + in.min + " А", WARN);
        if (!in.fresh || in.set < 0) { samples.clear(); return quiet(Reason.STALE, head + " · нет свежих данных", QUIET); }
        if (!in.charging) {
            samples.clear();
            // Idle preset (owner 18.12): a new charge must not start at a high setpoint left on the station (26-32 A) and
            // run there for the first minute; keep it at most at what gives the target at the present voltage.
            int start = amps(in.targetKw, in.readVolts, in.min, cap);
            if (start > 0 && in.set > start && !in.busy && !in.schedule && !in.limitReached && !in.fault
                    && !(retrying && now < retryAt) && !(changed && now - changedAt < HOLD_MS)) {
                pendingUp = false;
                return new Decision(Reason.PRESET, start, head + " · ждёт зарядки, установка " + in.set + " → " + start + " А", NORMAL);
            }
            return quiet(Reason.IDLE, head + " · ждёт зарядки", QUIET);
        }
        if (in.limitReached) return quiet(Reason.LIMIT_STOP, head + " · лимит достигнут, жду остановки", QUIET);
        if (in.fault) return quiet(Reason.FAULT, head + " · станция сообщает неисправность", WARN);
        if (in.set < in.min || in.set > in.max)
            return quiet(Reason.OUT_OF_RANGE, head + " · на станции " + in.set + " А — вне диапазона " + in.min + "–" + in.max + " А", WARN);
        if (in.set > cap)
            return quiet(Reason.ABOVE_LIMIT, head + " · на станции " + in.set + " А — выше предела линии " + cap + " А", WARN);
        if (in.sag) return quiet(Reason.SAG, head + " · уступает защите от просадки", QUIET);
        if (in.busy) return quiet(Reason.BUSY, head + " · жду ответа станции", QUIET);
        if (in.schedule) return quiet(Reason.SCHEDULE, head + " · уступает расписанию", QUIET);
        if (retrying && now < retryAt)
            return quiet(Reason.RETRY, head + " · шаг к " + failedAmps + " А не прошёл, повтор через " + minutes(retryAt - now), WARN);
        retrying = false;

        double watts = in.targetKw * 1000;
        if (!Double.isFinite(volts)) return quiet(Reason.FILTERING, head + " · измеряю сеть", QUIET);
        double need = watts / volts;
        // What the car takes now; the setpoint only when the reading is missing.
        double ref = Double.isFinite(in.amps) ? in.amps : in.set;
        boolean far = Math.abs(need - ref) >= FAR_A;
        int want;
        int top = Double.isFinite(in.amps)
                ? Math.max(in.min, (int) Math.ceil(in.amps) + (in.taper ? TAPER_HEAD_A : HEADROOM_A)) : Integer.MAX_VALUE;
        // Hard ceiling (owner 18.12): the target is the most the car may take, whatever it asks for (climate, letting go of
        // its limit). The station never gives more than its setpoint, so the setpoint never stands above the current that
        // gives the target now. Raised at most to floor(need); pulled down only once it is more than 0.5 A above need,
        // so a voltage wandering by a volt does not toggle it.
        int kwCap = Math.max(in.min, (int) Math.round(need));
        int kwDown = Math.max(in.min, (int) Math.floor(need + 1.0));
        top = Math.min(top, kwDown);
        if (in.set > top) {
            // Too much over the target or over the car's current: straight to the current that gives the target (owner
            // 19.12: one cut, not 25 -> 22 -> 21), or to the headroom limit if that is lower.
            futile = 0;
            want = Math.min(top, kwCap);
            // The car may take a little more than the setpoint (0.8 A over, 19.12): cut by what it really takes too.
            if (ref > need) want = Math.min(want, in.set - (int) Math.round(ref - need));
            want = Math.max(in.min, want);
        } else if (need >= ref + DEADBAND_A) {
            if (in.set >= cap)
                return quiet(Reason.AT_MAX, head + " · упор " + cap + " А" + (cap < in.max ? " (предел линии)" : ""), WARN);
            // No "below the sag threshold: do not raise" rule any more (owner 19.12): raising the current on a sag is the
            // whole point of the mode; the kW ceiling and the line limit bound it.
            if (in.taper)
                return quiet(Reason.TAPER, head + " · машина почти заряжена: берёт " + one(in.amps) + " А, не повышаю", NORMAL);
            if (in.set + STEP_A > kwCap)
                return quiet(Reason.KW_CAP, head + " · потолок " + in.set + " А: машина берёт " + one(in.amps) + " А, больше цели не дам", NORMAL);
            if (in.set + STEP_A > top)
                return quiet(Reason.HEADROOM, head + " · машина берёт " + one(in.amps) + " А, установка " + in.set + " А — запас " + HEADROOM_A + " А, не повышаю", WARN);
            if (futile >= FUTILE_MAX) {
                if (now < probeAt)
                    return quiet(Reason.CAR_LIMITED, head + " · машина берёт " + one(in.amps) + " А при установке " + in.set + " А", WARN);
                futile = FUTILE_MAX - 1;   // one more probe
            }
            want = in.set + STEP_A;
        } else if (need <= ref - DEADBAND_A) {
            if (in.set <= in.min) return quiet(Reason.AT_MIN, head + " · минимум станции " + in.min + " А", WARN);
            futile = 0;
            want = Math.max(in.min, in.set - (int) Math.max(STEP_A, Math.round(ref - need)));
        } else {
            futile = 0;
            return quiet(Reason.ON_TARGET, head + " · держу " + (Math.abs(ref - in.set) >= 1 ? one(ref) + " А при установке " + in.set : String.valueOf(in.set)) + " А", NORMAL);
        }
        long interval = far ? RAMP_MS : HOLD_MS;
        if (changed && now - changedAt < interval)
            return quiet(Reason.WAIT, head + " · " + in.set + " → " + want + " А через " + seconds(changedAt + interval - now), NORMAL);
        pendingUp = want > in.set; pendingTo = want; pendingAmps = in.amps;
        return new Decision(Reason.STEP, want, head + " · " + in.set + " → " + want + " А", NORMAL);
    }

    private static Decision quiet(Reason reason, String text, int level) { return new Decision(reason, -1, text, level); }

    private void trim(long now) {
        while (!samples.isEmpty() && (samples.get(0).t < now - WINDOW_MS || samples.size() > MAX_SAMPLES)) samples.remove(0);
    }

    /** Median of the readings in the window, NaN when fewer than MIN_SAMPLES. */
    private double median() {
        int n = samples.size();
        if (n < MIN_SAMPLES) return Double.NaN;
        double[] v = new double[n];
        for (int i = 0; i < n; i++) v[i] = samples.get(i).v;
        Arrays.sort(v);
        return n % 2 == 1 ? v[n / 2] : (v[n / 2 - 1] + v[n / 2]) / 2;
    }

    /** "Цель 4,0 кВт": the start of every line of this mode on the screen. */
    static String head(double kw) {
        return "Цель " + (Double.isFinite(kw) && kw > 0 ? one(kw) : "—") + " кВт";
    }

    /** One decimal with a comma, the same on every phone: 4,0. */
    static String one(double v) {
        return String.format(Locale.US, "%.1f", v).replace('.', ',');
    }

    private static String seconds(long ms) {
        return Math.max(1, (ms + 999) / 1000) + " с";
    }

    private static String minutes(long ms) {
        return Math.max(1, (ms + 59999) / 60000) + " мин";
    }

    /** The setpoint that gives this power at this voltage, rounded and kept inside [min, cap]; -1 when unknown. */
    static int amps(double kw, double volts, int min, int cap) {
        if (!(kw > 0) || !(volts > 50) || min <= 0 || cap < min) return -1;
        long a = Math.round(kw * 1000 / volts);
        return (int) Math.max(min, Math.min(cap, a));
    }
}

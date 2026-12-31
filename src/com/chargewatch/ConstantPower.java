package com.chargewatch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/**
 * «Постоянная мощность» (owner 18-19.12.2026): the owner sets a target in kW; the regulator sets the station's current so
 * that the car takes that power, up and down, at any grid voltage. Pure Java, tested by tools/tests/ConstantPowerTest.java.
 *
 * Once a minute while charging: need = P / U (U = median of the last 60 s of voltage readings), err = need - the current
 * the car really takes. Inside ±0.6 A nothing is sent. Otherwise a command: setpoint + round(err), within [station
 * minimum, min(station maximum, «Максимальный ток»)]. A raise goes straight to what is needed (owner 19.12). A cut goes
 * down in steps (owner 31.12, see CUT_BELOW_A): the setpoint is never put more than 2 A below the car's real current, and
 * the next step waits until the car has followed. A car that takes less than the setpoint (its own limit, a 6-8 A gap)
 * is corrected by the next minute's measurement.
 *
 * A car that does not respond to a raise is probed further, not given up on (owner 27.12, his rule of 18.12: on a grid sag
 * the car cuts to ~14 A and takes more only once the setpoint stands well above the one it started with): a raise that
 * added less than 0.3 A while the setpoint stands 2 A or more above the car's current makes the next raises +2 A a
 * minute, up to the line limit; the first raise the car follows ends the probing. Only at the limit does the screen say
 * that the car limits itself. Taper (end of charge) stops raising altogether.
 * Without charging the setpoint is kept at most at what gives the target (a new charge must not start at 32 A).
 * Holds on stale data, away from home, read-only, a limit stop, a station fault, around a scheduled start or stop.
 */
final class ConstantPower {
    /** Voltage median window, and readings needed in it before any decision (the station is polled every 5 s). */
    static final long WINDOW_MS = 60000;
    static final int MIN_SAMPLES = 6;
    /** No voltage reading for this long breaks the window: older readings are dropped (MonitorService.OFFLINE_MS). */
    static final long GAP_MS = 20000;
    /** One command a minute at most (owner 18.12), except the steps of a cut (CUT_HOLD_MS); readings under the present setpoint. */
    static final long HOLD_MS = WINDOW_MS;
    /** Nothing is sent while the car's current is this close to the need: ±0.6 A ≈ ±0.12 kW (owner 19.12: exact target). */
    static final double DEADBAND_A = 0.6;
    /** A raise that adds less than this, with the setpoint 2 A over the car: the car does not respond; probe further. */
    static final double RAISE_GAIN_A = 0.3;
    /**
     * While the car does not respond, each minute's raise is this many amps, up to the line limit (owner 27.12: «нужно
     * было сделать этот больший зазор»). Small steps find the lowest setpoint the car answers, which keeps the jump small
     * when the car later lifts its own limit and takes the whole setpoint (19.12 13:42).
     */
    static final int PROBE_STEP_A = 2;
    /** After a command the station refused or did not confirm. */
    static final long RETRY_MS = 5 * 60000L;
    static final int STEP_A = 1;
    /**
     * The station stops on its own fault «перегрузка по току» about a second after the setpoint falls far below what the
     * car takes: 19.12 13:42 (car 27.8 A, cut 27 → 21 A) and 31.12 16:43 (car 28.7 A for 30 s without a fault, then cut
     * 28 → 21 A, fault 1.2 s later). So a cut never puts the setpoint more than this below the car's real current.
     */
    static final double CUT_BELOW_A = 2;
    /** Between the steps of a cut while the car takes the whole setpoint: it follows in 4-8 s, readings come every 5 s. */
    static final long CUT_HOLD_MS = 10000;
    /** The car takes the whole setpoint when it is within this of it; below that it limits itself: one command a minute. */
    static final double FOLLOWS_A = 1;
    /** After a jump of the car's current (3 A or more, the setpoint unchanged) nothing is raised for 30 s. Cuts do not wait. */
    static final double JUMP_A = 3;
    static final long SETTLE_MS = 30000;
    /**
     * Before that, 13:34–13:42, the setpoint went 27 ↔ 28 A almost every minute: the need lay between the two. A step
     * back against the previous one within 10 minutes is sent only when the error is 1.5 A or more.
     */
    static final double REVERSE_A = 1.5;
    static final long REVERSE_MS = 10 * 60000L;
    private static final int MAX_SAMPLES = 240;

    enum Reason {
        OFF, NO_TARGET, NO_LIMIT, REMOTE, OBSERVE_ONLY, NO_CONTROL, NO_RANGE, LIMIT_BELOW_MIN, STALE, IDLE,
        LIMIT_STOP, FAULT, OUT_OF_RANGE, BUSY, SCHEDULE, RETRY, FILTERING,
        AT_MAX, CAR_LIMITED, AT_MIN, ON_TARGET, WAIT, STEP, PRESET, TAPER
    }

    /** Screen colour of a decision: 0 waiting or idle, 1 regulating, 2 the target is not reached or needs the owner. */
    static final int QUIET = 0, NORMAL = 1, WARN = 2;

    /** What the service knows at one tick. The defaults mean "nothing known". */
    static final class Input {
        boolean on;                      // the mode's switch
        double targetKw = Double.NaN;    // target power, kW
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
    private boolean raised;
    private int raisedTo = -1;
    private double raisedFrom = Double.NaN;
    private boolean probing;
    private double prevAmps = Double.NaN;
    private int prevAmpsSet = -1;
    private long jumpAt = Long.MIN_VALUE / 2;
    private int lastDir;
    private long lastDirAt;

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
        }
        if (in.charging && Double.isFinite(in.amps)) {
            if (Double.isFinite(prevAmps) && in.set == prevAmpsSet && Math.abs(in.amps - prevAmps) >= JUMP_A) jumpAt = now;
            prevAmps = in.amps; prevAmpsSet = in.set;
        } else { prevAmps = Double.NaN; lastDir = 0; probing = false; }
        String head = head(in.targetKw);
        if (!in.on) { retrying = false; return new Decision(Reason.OFF, -1, "", QUIET); }
        if (!(in.targetKw > 0)) return quiet(Reason.NO_TARGET, "Цель мощности не задана", WARN);
        if (!(in.lineLimit > 0)) return quiet(Reason.NO_LIMIT, head + " · задайте предел линии в настройках", WARN);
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
                raised = false;
                return new Decision(Reason.PRESET, start, head + " · ждёт зарядки, установка " + in.set + " → " + start + " А", NORMAL);
            }
            return quiet(Reason.IDLE, head + " · ждёт зарядки", QUIET);
        }
        if (in.limitReached) return quiet(Reason.LIMIT_STOP, head + " · лимит достигнут, жду остановки", QUIET);
        if (in.fault) return quiet(Reason.FAULT, head + " · станция сообщает неисправность", WARN);
        if (in.set < in.min || in.set > in.max)
            return quiet(Reason.OUT_OF_RANGE, head + " · на станции " + in.set + " А — вне диапазона " + in.min + "–" + in.max + " А", WARN);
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
        if (raised && in.set == raisedTo && changed && now - changedAt >= HOLD_MS) {
            // A minute under our raise: did the car take more? If not, and the setpoint is well above it, it limits itself.
            probing = ref - raisedFrom < RAISE_GAIN_A && in.set >= ref + 2;
            raised = false;
        }
        double err = need - ref;
        if (Math.abs(err) < DEADBAND_A)
            return quiet(Reason.ON_TARGET, head + " · держу " + one(ref * volts / 1000) + " кВт (" + one(ref) + " А, установка " + in.set + " А)", NORMAL);
        if (err > 0) {
            if (in.taper)
                return quiet(Reason.TAPER, head + " · машина почти заряжена: берёт " + one(ref) + " А, не повышаю", NORMAL);
            if (in.set >= cap && ref <= in.set - 2)
                return quiet(Reason.CAR_LIMITED, head + " · упор " + cap + " А" + (cap < in.max ? " (предел линии)" : "")
                        + ": машина сама берёт " + one(ref) + " А, жду, когда снимет ограничение", WARN);
            if (in.set >= cap)
                return quiet(Reason.AT_MAX, head + " · упор " + cap + " А" + (cap < in.max ? " (предел линии)" : ""), WARN);
        } else if (in.set <= in.min) return quiet(Reason.AT_MIN, head + " · минимум станции " + in.min + " А", WARN);
        int dir = err > 0 ? 1 : -1;
        if (dir == -lastDir && now - lastDirAt < REVERSE_MS && Math.abs(err) < REVERSE_A)
            return quiet(Reason.ON_TARGET, head + " · держу " + one(ref * volts / 1000) + " кВт (" + one(ref) + " А, установка " + in.set + " А): цель между двумя уставками", NORMAL);
        int want = in.set + (int) (err > 0 && probing ? PROBE_STEP_A : Math.round(err));
        if (want == in.set) want = in.set + dir;
        if (dir < 0) want = Math.max(want, (int) Math.ceil(ref - CUT_BELOW_A - 1e-9));
        // The line limit wins over the step: a setpoint above it would be refused (validate), so the cut goes to it at once.
        want = Math.max(in.min, Math.min(cap, want));
        if (dir < 0 && want >= in.set)
            return quiet(Reason.WAIT, head + " · снижаю ток, жду машину: берёт " + one(ref) + " А при установке " + in.set + " А", NORMAL);
        long hold = dir < 0 && ref >= in.set - FOLLOWS_A ? CUT_HOLD_MS : HOLD_MS;
        if (changed && now - changedAt < hold)
            return quiet(Reason.WAIT, head + " · " + in.set + " → " + want + " А через " + seconds(changedAt + hold - now), NORMAL);
        if (dir > 0 && now - jumpAt < SETTLE_MS)
            return quiet(Reason.WAIT, head + " · ток машины скачком изменился, жду " + seconds(jumpAt + SETTLE_MS - now), NORMAL);
        raised = want > in.set; raisedTo = want; raisedFrom = ref;
        lastDir = want > in.set ? 1 : -1; lastDirAt = now;
        return new Decision(Reason.STEP, want, head + " · " + in.set + " → " + want + " А"
                + (want > in.set && probing ? ": машина ограничивает ток, повышаю установку" : ""), NORMAL);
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

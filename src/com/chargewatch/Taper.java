package com.chargewatch;

import java.util.ArrayList;
import java.util.List;

/**
 * End of charge (owner 18.12.2026): above ~90 % the Tesla lowers its current slowly and steadily, whatever the setpoint,
 * down to 3 A and less. Anything else that lowers the car's current is not an end of charge: its sharp cut on a grid sag,
 * the same cut spread over a few readings, a step down for its own reasons and then a flat line.
 *
 * Recognised (26.12.2026, after a false «Battery almost full» at 53 %): per-minute medians of the car's current over
 * the last STEADY_MIN minutes, all within one charge with no gap, fall by DROP_A or more in total, and fall
 * steadily: no minute rises by more than RISE_A, no minute falls by more than STEP_A, no single minute carries more than
 * MAX_SHARE of the total fall, and the fall from 20 % to 80 % of its total takes SPREAD_MIN minutes or more (so a step,
 * even one spread over a minute or two, followed by a flat line fails, while a smooth fall or the car's 1 A stairs every
 * few minutes pass). Plus, as before: our setpoint not lowered,
 * the car below the setpoint, no sharp jump between readings. When the app estimates the battery level (car confirmed
 * for this session) and it is below MIN_PCT, never.
 *
 * Two falls, not one (owner 26.12.2026: the notice should come «не после первого плавного снижения, а после первого или
 * второго»): the steady fall above only makes a candidate, silently. The end of charge is announced, and «Постоянная
 * мощность» stops raising, when the current then keeps falling: a completed minute CONFIRM_A or more below the level at
 * the candidate, within CONFIRM_MS, with no minute falling faster than STEP_A on the way. A shelf (no such fall within
 * CONFIRM_MS) or a rise of more than CONFIRM_A drops the candidate. Pure Java, tested by tools/tests/ConstantPowerTest.java.
 */
final class Taper {
    static final int STEADY_MIN = 8;                 // minute steps that must show the steady fall
    static final double DROP_A = 2.0;                // total fall over those minutes
    static final double STEP_A = 1.5;                // fastest fall in one minute (a sag cut is faster)
    static final double RISE_A = 0.3;                // a minute may rise this much (meter noise), no more
    static final double MAX_SHARE = 0.5;
    static final int SPREAD_MIN = 4;
    static final double JUMP_A = 3.0, BELOW_SET_A = 1.0;
    static final double MIN_PCT = 80;
    static final double CONFIRM_A = 1.0;             // the second fall: this far below the level at the candidate
    static final long CONFIRM_MS = 15 * 60000L;      // ... within this time, or the candidate is dropped (a shelf)
    private static final long MINUTE = 60000L;

    /** Completed minutes: {minute index, median amps}. */
    private final List<double[]> minutes = new ArrayList<>();
    private final List<Double> current = new ArrayList<>();
    private long currentMinute = Long.MIN_VALUE;
    private boolean on;
    private long candidateMinute = Long.MIN_VALUE;   // minute of the first steady fall, MIN_VALUE when none
    private double candidateLevel = Double.NaN;
    private double onAmps = Double.NaN, lastAmps = Double.NaN;
    private int lastSet = -1;

    private void reset() {
        minutes.clear(); current.clear(); currentMinute = Long.MIN_VALUE; dropCandidate();
    }

    private void dropCandidate() { candidateMinute = Long.MIN_VALUE; candidateLevel = Double.NaN; }

    /** A first steady fall was seen and waits for the second (for the screen and tests). */
    boolean candidate() { return candidateMinute != Long.MIN_VALUE; }

    boolean feed(long t, double amps, int set, boolean charging) {
        return feed(t, amps, set, charging, Double.NaN);
    }

    /**
     * One reading while the station is polled; returns true once, when the end of charge is first recognised.
     * percent: the app's estimate of the battery level, NaN when unknown.
     */
    boolean feed(long t, double amps, int set, boolean charging, double percent) {
        if (!charging || !Double.isFinite(amps)) { reset(); on = false; lastAmps = Double.NaN; lastSet = -1; return false; }
        if (set >= 0 && lastSet >= 0 && set < lastSet) reset();                  // our own cut, not the car's
        if (set >= 0) lastSet = set;
        if (Double.isFinite(lastAmps) && lastAmps - amps >= JUMP_A) reset();     // a sharp cut: the sag case
        lastAmps = amps;
        if (on && amps >= onAmps + DROP_A) { on = false; reset(); }               // it takes more again
        long minute = Math.floorDiv(t, MINUTE);
        if (minute != currentMinute) {
            if (!current.isEmpty()) {
                if (!minutes.isEmpty() && (long) minutes.get(minutes.size() - 1)[0] != currentMinute - 1) minutes.clear();
                minutes.add(new double[]{currentMinute, median(current)});
                while (minutes.size() > STEADY_MIN + 1) minutes.remove(0);
            }
            current.clear();
            currentMinute = minute;
        }
        current.add(amps);
        if (on) return false;
        if (Double.isFinite(percent) && percent < MIN_PCT) { dropCandidate(); return false; }
        if (set < 0 || amps > set - BELOW_SET_A) return false;
        if (minutes.isEmpty() || (long) minutes.get(minutes.size() - 1)[0] != minute - 1) return false;  // a gap
        double last = minutes.get(minutes.size() - 1)[1];
        if (candidate()) {
            if (minutes.size() >= 2 && last - minutes.get(minutes.size() - 2)[1] < -STEP_A) { dropCandidate(); return false; }
            if (last > candidateLevel + CONFIRM_A || (minute - candidateMinute) * MINUTE > CONFIRM_MS) {
                dropCandidate();
                return false;
            }
            if (last <= candidateLevel - CONFIRM_A) {
                dropCandidate();
                on = true; onAmps = amps;
                return true;
            }
            return false;
        }
        if (minutes.size() < STEADY_MIN + 1 || !steadyFall(minutes)) return false;
        candidateMinute = minute; candidateLevel = last;
        return false;
    }

    /** The minutes (consecutive) fall steadily: see the class comment. */
    static boolean steadyFall(List<double[]> m) {
        double total = m.get(0)[1] - m.get(m.size() - 1)[1];
        if (total < DROP_A) return false;
        double biggest = 0;
        for (int i = 1; i < m.size(); i++) {
            double d = m.get(i)[1] - m.get(i - 1)[1];
            if (d > RISE_A || d < -STEP_A) return false;
            biggest = Math.max(biggest, -d);
        }
        if (biggest > MAX_SHARE * total) return false;
        int from = -1, to = -1;
        for (int i = 1; i < m.size(); i++) {
            double fallen = m.get(0)[1] - m.get(i)[1];
            if (from < 0 && fallen >= 0.2 * total) from = i;
            if (to < 0 && fallen >= 0.8 * total) to = i;
        }
        return from >= 0 && to >= 0 && to - from >= SPREAD_MIN;
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        java.util.Collections.sort(s);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    boolean on() { return on; }
}

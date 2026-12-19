package com.chargewatch;

import java.util.ArrayDeque;

/**
 * End of charge (owner 18.12.2026): above ~90 % the Tesla lowers its current slowly, whatever the setpoint, down to 3 A
 * and less. That differs from its sharp cut to ~14 A on a grid sag (a drop of 3 A or more at once, which the regulator
 * answers by raising the setpoint). A slow fall of 2 A or more over 6-10 minutes, with no sharp step, our setpoint not
 * lowered and the car below it: the car is nearly full. «Постоянная мощность» then stops raising, and the owner gets one
 * notice with a voice. Pure Java, tested by tools/tests/ConstantPowerTest.java.
 */
final class Taper {
    static final long WINDOW_MS = 10 * 60000L, MIN_SPAN_MS = 6 * 60000L;
    static final double DROP_A = 2.0, JUMP_A = 3.0, BELOW_SET_A = 1.0;

    private final ArrayDeque<double[]> samples = new ArrayDeque<>();   // {t, amps}
    private boolean on;
    private double onAmps = Double.NaN, lastAmps = Double.NaN;
    private int lastSet = -1;

    /** One reading while the station is polled; returns true once, when the end of charge is first recognised. */
    boolean feed(long t, double amps, int set, boolean charging) {
        if (!charging || !Double.isFinite(amps)) { samples.clear(); on = false; lastAmps = Double.NaN; lastSet = -1; return false; }
        if (set >= 0 && lastSet >= 0 && set < lastSet) samples.clear();          // our own cut, not the car's
        if (set >= 0) lastSet = set;
        if (Double.isFinite(lastAmps) && lastAmps - amps >= JUMP_A) samples.clear(); // a sharp cut: the sag case
        lastAmps = amps;
        if (on && amps >= onAmps + DROP_A) { on = false; samples.clear(); }       // it takes more again
        samples.addLast(new double[]{t, amps});
        while (!samples.isEmpty() && samples.peekFirst()[0] < t - WINDOW_MS) samples.removeFirst();
        if (on) return false;
        double max = amps;
        for (double[] s : samples) max = Math.max(max, s[1]);
        long span = t - (long) samples.peekFirst()[0];
        if (span >= MIN_SPAN_MS && max - amps >= DROP_A && set >= 0 && amps <= set - BELOW_SET_A) {
            on = true; onAmps = amps;
            return true;
        }
        return false;
    }

    boolean on() { return on; }
}

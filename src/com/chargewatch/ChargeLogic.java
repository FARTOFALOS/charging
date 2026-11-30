package com.chargewatch;

/** Domain calculations shared by service and repeatable desktop tests; no Android dependencies. */
final class ChargeLogic {
    static int minutes(String value) {
        if (value == null || !value.matches("\\d{2}:\\d{2}")) return -1;
        int h = Integer.parseInt(value.substring(0, 2)), m = Integer.parseInt(value.substring(3));
        return h < 24 && m < 60 ? h * 60 + m : -1;
    }
    static boolean inWindow(int minute, int start, int end) {
        if (minute < 0 || start < 0 || end < 0 || start == end) return false;
        return start < end ? minute >= start && minute < end : minute >= start || minute < end;
    }
    static double estimate(double start, double energy, double capacity, double efficiency) {
        if (!Double.isFinite(start) || !Double.isFinite(energy) || !Double.isFinite(capacity)
                || !Double.isFinite(efficiency) || start < 0 || start > 100 || energy < 0
                || capacity <= 0 || efficiency <= 0 || efficiency > 100) return Double.NaN;
        return Math.max(0, Math.min(100, start + energy * efficiency / capacity));
    }
    static double energyDelta(double previous, double current) {
        if (!Double.isFinite(previous) || !Double.isFinite(current) || current < 0) return 0;
        // A reset starts a new counter segment, never subtract previously observed energy.
        return current >= previous ? current - previous : current;
    }

    static boolean canPriceInterval(long previousAt, long now, boolean gap, boolean counterReset,
            boolean previousNight, boolean currentNight, double previousPrice, double price) {
        return previousAt > 0 && now > previousAt && now - previousAt < 20000 && !gap && !counterReset
                && previousNight == currentNight && Double.isFinite(price) && price >= 0 && price == previousPrice;
    }

    static boolean operationObserved(boolean start, boolean accepted, double amps, double threshold, boolean chargingState) {
        if (!accepted || !Double.isFinite(amps) || !Double.isFinite(threshold) || threshold <= 0) return false;
        return start ? chargingState && amps >= threshold : amps >= 0 && amps < threshold;
    }
}

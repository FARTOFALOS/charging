package com.chargewatch;

/** All deadlines use elapsed time. A screen resume is a one-shot request. */
final class CloudSchedule {
    static final long PERIOD = 600000L, QUICK = 10000L;
    private long next, earliest;
    private volatile boolean requested;
    private int failures;
    private static final long[] RECOVERY = {QUICK, 30000, 60000, 120000, 300000, PERIOD};

    void local() {
        failures = 0;
        requested = false;
        next = 0;
    }
    void refresh() { requested = true; }
    boolean begin(long tick) {
        if (tick < earliest || (!requested && tick < next)) return false;
        requested = false;
        earliest = tick + QUICK;
        next = tick + PERIOD;
        return true;
    }
    void confirm(long tick) { next = tick + QUICK; }
    boolean result(long tick, boolean valid) {
        if (valid) { failures = 0; return false; }
        // A handover can interrupt both LAN and cloud. Detect recovery promptly,
        // then back off if the station stays offline. Alert only once per gap.
        failures = Math.min(failures + 1, RECOVERY.length);
        next = tick + RECOVERY[failures - 1];
        return failures == 2;
    }
}

package com.chargewatch;

/** All deadlines use elapsed time. A screen resume is a one-shot request. */
final class CloudSchedule {
    static final long PERIOD = 1800000L, QUICK = 10000L;
    private long next, earliest;
    private volatile boolean requested;
    private int failures;
    // One quick retry for a network blip, then back to the normal 30 minutes: the owner wants few requests.
    private static final long[] RECOVERY = {QUICK, PERIOD};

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
    /**
     * A full poll made now outside the rhythm (the check before a cloud command): the next regular one comes a
     * period later. Whatever the poll shows re-arms its own confirmation (confirm/delay) after this call.
     */
    void polled(long tick) {
        requested = false;
        earliest = tick + QUICK;
        next = tick + PERIOD;
    }
    void confirm(long tick) { next = tick + QUICK; }
    /** Next poll in {@code ms} (a confirmation poll), unless one is already due sooner. */
    void delay(long tick, long ms) { next = Math.min(next, tick + ms); }
    /** Elapsed time of the next scheduled poll (a screen request can come sooner). */
    long next() { return next; }
    boolean result(long tick, boolean valid) {
        if (valid) { failures = 0; return false; }
        // A handover can interrupt both LAN and cloud: retry once after 10 s, then keep
        // the normal 30 minutes. Report once per gap, on the second failure.
        if (failures < Integer.MAX_VALUE) failures++;
        next = tick + RECOVERY[Math.min(failures, RECOVERY.length) - 1];
        return failures == 2;
    }
}

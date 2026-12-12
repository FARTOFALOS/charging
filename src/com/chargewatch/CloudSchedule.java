package com.chargewatch;

/** All deadlines use elapsed time. A screen resume is a one-shot request. */
final class CloudSchedule {
    static final long PERIOD = 600000L, QUICK = 10000L;
    private long next, earliest;
    private volatile boolean requested;
    private boolean retry, noData;

    void local() {
        retry = noData = requested = false;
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
        if (valid) { retry = noData = false; return false; }
        if (noData) return false;
        if (!retry) { retry = true; confirm(tick); return false; }
        noData = true;
        return true;
    }
}

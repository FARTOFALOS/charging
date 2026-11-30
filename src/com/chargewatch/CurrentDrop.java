package com.chargewatch;

/** Tracks measured current edges. Socket/DP staleness is separate from a measured zero. */
final class CurrentDrop {
    enum Event { NONE, FIRST_LOW, LOW_WITH_REPLIES, LINK_AFTER_LOW, LINK_LOST }

    private final long confirmMs, linkTimeoutMs;
    private boolean flowing, confirmed;
    private long firstLow = -1, lastLow = -1;

    CurrentDrop(long confirmMs, long linkTimeoutMs) {
        this.confirmMs = confirmMs;
        this.linkTimeoutMs = linkTimeoutMs;
    }

    Event measure(long now, double amps, double threshold) {
        if (!Double.isFinite(amps) || amps < 0 || !Double.isFinite(threshold) || threshold <= 0) return Event.NONE;
        if (amps >= threshold) {
            clear();
            flowing = true;
            return Event.NONE;
        }
        if (!flowing) return Event.NONE;
        if (firstLow < 0) {
            firstLow = lastLow = now;
            return Event.FIRST_LOW;
        }
        if (now <= lastLow) return Event.NONE;
        if (now - lastLow >= linkTimeoutMs && !confirmed) {
            firstLow = lastLow = now;
            return Event.FIRST_LOW;
        }
        lastLow = now;
        if (!confirmed && now - firstLow >= confirmMs) {
            confirmed = true;
            return Event.LOW_WITH_REPLIES;
        }
        return Event.NONE;
    }

    Event linkLost(long lastReply) {
        // An outage well after a known pause is a separate incident.
        boolean followedLow = firstLow >= 0 && lastReply >= lastLow
                && lastReply - lastLow < linkTimeoutMs && lastReply - firstLow < 2 * linkTimeoutMs;
        clear();
        return followedLow ? Event.LINK_AFTER_LOW : Event.LINK_LOST;
    }

    void clear() {
        flowing = confirmed = false;
        firstLow = lastLow = -1;
    }
}

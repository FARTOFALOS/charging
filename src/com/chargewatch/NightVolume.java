package com.chargewatch;

/**
 * Night voice (owner 26.12.2026): from 00:00 to 10:00 by the phone's clock the app's voice and alarm melody sound at 30 %
 * of the alarm stream's maximum, whatever the phone's own volume is («я ночью сплю… независимо от телефона, чтобы всегда
 * работало всего лишь на 30%»). Sound sets the alarm stream to that level for the length of its own sound and puts the
 * owner's volume back after it, also after a crash (the saved volume is kept in preferences). Pure Java, tested by
 * tools/tests/NightVolumeTest.java. Decision: docs/DECISIONS.md, 26.12.2026.
 */
final class NightVolume {
    /** Minutes of the day: night is [FROM_MIN, TO_MIN), 00:00 included, 10:00 not. */
    static final int FROM_MIN = 0, TO_MIN = 10 * 60;
    static final double SHARE = 0.3;

    private NightVolume() { }

    static boolean night(int minuteOfDay) { return minuteOfDay >= FROM_MIN && minuteOfDay < TO_MIN; }

    /** 30 % of the stream's maximum, at least 1 so a night alarm is never silent. */
    static int level(int max) { return Math.max(1, (int) Math.round(SHARE * max)); }

    /**
     * The volume to put back after our sound, or -1 to leave the stream as it is: nothing saved, or the owner moved the
     * volume while we played (then his choice stays).
     */
    static int restoreTo(int saved, int applied, int current) {
        if (saved < 0 || applied < 0) return -1;
        return current == applied ? saved : -1;
    }
}

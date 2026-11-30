package com.chargewatch;

public final class ChargeLogicTest {
    private static int count;
    private static void check(String label, boolean passed) {
        if (!passed) throw new AssertionError(label);
        System.out.println("PASS " + label);
        count++;
    }

    public static void main(String[] args) {
        int start = ChargeLogic.minutes("23:00"), end = ChargeLogic.minutes("07:00");
        check("night window spans midnight", ChargeLogic.inWindow(0, start, end));
        check("start included and end excluded", ChargeLogic.inWindow(start, start, end) && !ChargeLogic.inWindow(end, start, end));
        check("invalid config rejected", ChargeLogic.minutes("24:00") == -1 && ChargeLogic.minutes("05:80") == -1
                && !ChargeLogic.inWindow(0, 0, 0));
        check("duplicate reading adds no energy", ChargeLogic.energyDelta(8, 8) == 0);
        check("counter reset preserves newly observed segment", ChargeLogic.energyDelta(8, .1) == .1);
        check("unobserved energy does not become a measured delta", ChargeLogic.energyDelta(Double.NaN, 8) == 0);
        check("continuous stable price allocates energy", ChargeLogic.canPriceInterval(1000, 6000, false, false, false, false, 4.32, 4.32));
        check("disconnect cannot allocate tariff", !ChargeLogic.canPriceInterval(1000, 22000, true, false, true, true, 2.16, 2.16));
        check("tariff boundary cannot allocate full delta to one rate", !ChargeLogic.canPriceInterval(1000, 6000, false, false, false, true, 4.32, 2.16));
        check("price edit cannot reprice interval", !ChargeLogic.canPriceInterval(1000, 6000, false, false, false, false, 4.32, 5));
        check("negative and missing inputs do not estimate SOC", Double.isNaN(ChargeLogic.estimate(-1, 5, 80, 90))
                && Double.isNaN(ChargeLogic.estimate(0, Double.NaN, 80, 90)));
        check("SOC estimate accounts for efficiency", ChargeLogic.estimate(20, 8, 80, 90) == 29);
        check("unknown station nominal is not guessed", ChargerCapabilities.currentSpec(null) == null && ChargerCapabilities.currentSpec("Other") == null);
        int[] spec = ChargerCapabilities.currentSpec("Max32A");
        check("cap reduction before send rejects queued setting", ChargerCapabilities.validCurrent(spec, 20, 19)
                && !ChargerCapabilities.validCurrent(spec, 15, 19));
        check("unset or fractional current is rejected", !ChargerCapabilities.validCurrent(spec, 0, 19)
                && !ChargerCapabilities.validCurrent(spec, 20, 19.5));
        check("acceptance alone does not confirm a start", !ChargeLogic.operationObserved(true, true, 0, 3, false));
        check("drop without acceptance cannot confirm stop", !ChargeLogic.operationObserved(false, false, 0, 3, false));
        check("accepted and observed start/stop", ChargeLogic.operationObserved(true, true, 15, 3, true)
                && ChargeLogic.operationObserved(false, true, 0, 3, false));
        checkCurrentDrops();
        System.out.println("Charge logic tests passed: " + count);
    }

    private static void checkCurrentDrops() {
        CurrentDrop d = new CurrentDrop(6000, 20000);
        check("an initial measured zero without prior charging is not a drop", d.measure(1, 0, 3) == CurrentDrop.Event.NONE);
        d.measure(2, 12, 3);
        check("threshold equality still counts as current", d.measure(3, 3, 3) == CurrentDrop.Event.NONE);
        check("first low sample is recorded", d.measure(100, 2.9, 3) == CurrentDrop.Event.FIRST_LOW);
        check("missing current or a duplicate timestamp cannot confirm a drop",
                d.measure(10000, Double.NaN, 3) == CurrentDrop.Event.NONE
                        && d.measure(100, 0, 3) == CurrentDrop.Event.NONE);
        check("unanswered station after measured low is a linked incident", d.linkLost(101) == CurrentDrop.Event.LINK_AFTER_LOW);
        check("no sample is not zero current", d.linkLost(120) == CurrentDrop.Event.LINK_LOST);
        d.measure(1000, 14, 3);
        d.measure(2000, 0, 3);
        check("repeat low before confirmation window is inconclusive", d.measure(7000, 0, 3) == CurrentDrop.Event.NONE);
        check("new low sample confirms an online pause", d.measure(8000, 0, 3) == CurrentDrop.Event.LOW_WITH_REPLIES);
        check("online pause is reported once", d.measure(9000, 0, 3) == CurrentDrop.Event.NONE);
        check("link loss long after a pause is a separate incident", d.measure(55000, 0, 3) == CurrentDrop.Event.NONE
                && d.linkLost(55000) == CurrentDrop.Event.LINK_LOST);
        d.measure(60000, 14, 3);
        d.measure(61000, 0, 3);
        d.measure(62000, 14, 3);
        check("short dip followed by resumed current does not taint later outage", d.linkLost(62000) == CurrentDrop.Event.LINK_LOST);
        d.measure(100000, 14, 3);
        d.measure(101000, 0, 3);
        d.clear();
        check("observed finish or confirmed stop clears the pending drop", d.linkLost(102000) == CurrentDrop.Event.LINK_LOST);
    }
}

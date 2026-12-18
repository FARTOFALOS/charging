package com.chargewatch;

import org.json.JSONObject;

/** «Показания для Claude»: throttling, heartbeat, daily caps, message contents. Run by tools/tests/test-cloud.sh. */
public class FeedLogicTest {
    static int failures;
    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        long t = 1_800_000_000_000L - (1_800_000_000_000L % 86400000L) + 3600000L; // 01:00 UTC of some day
        FeedLogic f = new FeedLogic();
        String k1 = FeedLogic.key("lan", "charing", 31.6, null);
        check(f.statusDue(t, k1), "first status goes at once");
        f.markStatus(t, k1);
        check(!f.statusDue(t + 30000, k1), "same state 30 s later: no post");
        check(FeedLogic.key("lan", "charing", 31.0, null).equals(k1), "current wobble under 2 A keeps the key");
        String k2 = FeedLogic.key("lan", "charing", 16.0, null);
        check(!k2.equals(k1), "current 31.6 -> 16 A changes the key");
        check(!f.statusDue(t + 60000, k2), "changed state 1 min after a post waits (2 min gap)");
        check(f.statusDue(t + 120000, k2), "changed state after 2 min goes");
        check(!f.statusDue(t + 14 * 60000, k1), "unchanged state before 15 min: no heartbeat");
        check(f.statusDue(t + 15 * 60000, k1), "unchanged state after 15 min: heartbeat");
        check(f.statusDue(t - 1000, k1), "clock moved back: post rather than go silent");

        FeedLogic cap = new FeedLogic();
        long now = t;
        for (int i = 0; i < FeedLogic.STATUS_CAP; i++) { now += FeedLogic.HEARTBEAT_MS / 100; cap.markStatus(now, "k" + i); }
        check(!cap.statusDue(now + FeedLogic.HEARTBEAT_MS, "x"), "status posts stop at the daily cap");
        check(cap.eventAllowed(now), "alarms still allowed after the status cap");
        for (int i = cap.sentToday(); i < FeedLogic.TOTAL_CAP; i++) cap.markEvent(now);
        check(!cap.eventAllowed(now), "everything stops at the total cap (ntfy.sh allows 250 a day)");
        check(cap.statusDue(now + 86400000L, "x"), "next day the count starts again");

        JSONObject m = FeedLogic.message("status", t, 9, "cloud", "charing", Boolean.TRUE, 31.64, 228.7, 7.234, 1234.567, Double.NaN,
                "Tuya · 31.6 А", null, null);
        check("teslacat".equals(m.getString("app")) && m.getInt("build") == 9, "app and build in every post");
        check(m.getDouble("A") == 31.6 && m.getDouble("V") == 229 && m.getDouble("kW") == 7.23, "numbers rounded");
        check(!m.has("C") && !m.has("title"), "NaN and empty fields left out");
        check(m.getBoolean("online"), "online flag kept");
        String text = m.toString().toLowerCase();
        check(!text.contains("dev") && !text.contains("key") && !text.contains("ip"), "no device id, key or address fields");
        check("none".equals(FeedLogic.source(false, true)) && "cloud".equals(FeedLogic.source(true, true))
                && "lan".equals(FeedLogic.source(true, false)), "source names");
        check(FeedLogic.URL.equals("https://ntfy.sh/" + FeedLogic.TOPIC), "posts go to ntfy.sh only");

        System.out.println(failures == 0 ? "FeedLogicTest: all passed" : "FeedLogicTest: " + failures + " failed");
        if (failures != 0) System.exit(1);
    }
}

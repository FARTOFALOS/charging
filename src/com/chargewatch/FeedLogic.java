package com.chargewatch;

import org.json.JSONObject;

import java.util.Locale;

/**
 * «Показания для Claude»: when to post the station's readings to the public ntfy.sh topic and what goes in a post.
 * Pure Java (no Android), so tools/tests can check it. Sending: Feed.
 *
 * Why ntfy.sh: it takes a post without any account or key, so the owner sets up nothing. A GitHub Actions workflow
 * (.github/workflows/feed.yml) copies the topic into the branch "feed" of this repository, where any Claude session
 * reads it (git or raw.githubusercontent.com). Decision and alternatives: docs/DECISIONS.md, 18.12.2026.
 *
 * What a post carries: readings (current, voltage, power, meter, temperature), the station's status word, where the
 * reading came from (Wi-Fi or Tuya), the app's status line and alarm texts. Never the device id, keys or the IP.
 */
final class FeedLogic {
    /** Public topic: anyone who knows the name can read it and post into it (the relay keeps only "app":"teslacat"). */
    static final String TOPIC = "teslacat-feed-7q3m9x2k";
    static final String URL = "https://ntfy.sh/" + TOPIC;
    /** A changed state is posted at most this often. */
    static final long MIN_GAP_MS = 2 * 60000L;
    /** An unchanged state is repeated this often, so a silent feed means the app or the phone is down. */
    static final long HEARTBEAT_MS = 15 * 60000L;
    /** ntfy.sh lets an anonymous phone post 250 messages a day; status posts stop at 180, alarms may go up to 230. */
    static final int STATUS_CAP = 180, TOTAL_CAP = 230;

    private long lastSentAt;
    private String lastKey = "";
    private long day = -1;
    private int sentToday;

    private void roll(long now) {
        long d = now / 86400000L;
        if (d != day) { day = d; sentToday = 0; }
    }

    /** True if a status post with this coarse key should go now. Call mark() after posting. */
    synchronized boolean statusDue(long now, String key) {
        roll(now);
        if (sentToday >= STATUS_CAP) return false;
        if (lastSentAt == 0 || now < lastSentAt) return true;
        long gap = now - lastSentAt;
        if (gap >= HEARTBEAT_MS) return true;
        return !key.equals(lastKey) && gap >= MIN_GAP_MS;
    }

    /** Alarms and events go immediately, within the daily total. */
    synchronized boolean eventAllowed(long now) {
        roll(now);
        return sentToday < TOTAL_CAP;
    }

    synchronized void markStatus(long now, String key) {
        roll(now);
        lastSentAt = now; lastKey = key; sentToday++;
    }

    synchronized void markEvent(long now) {
        roll(now);
        sentToday++;
    }

    synchronized int sentToday() { return sentToday; }

    /** Coarse state: a change here is worth a post; small current wobble (under 2 A) is not. */
    static String key(String source, String state, double amps, Boolean online) {
        String a = Double.isFinite(amps) ? String.valueOf(Math.round(amps / 2.0)) : "-";
        return source + "|" + state + "|" + a + "|" + online;
    }

    /** One post. NaN numbers and empty strings are left out. */
    static JSONObject message(String kind, long at, int build, String source, String state, Boolean online,
                              double amps, double volts, double kw, double meterKwh, double tempC,
                              String status, String title, String text) {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "teslacat").put("kind", kind).put("at", at).put("build", build).put("src", source);
            if (state != null && !state.isEmpty()) o.put("state", state);
            if (online != null) o.put("online", online.booleanValue());
            num(o, "A", amps, 1); num(o, "V", volts, 0); num(o, "kW", kw, 2); num(o, "kWh", meterKwh, 2); num(o, "C", tempC, 0);
            if (status != null && !status.isEmpty()) o.put("status", status);
            if (title != null && !title.isEmpty()) o.put("title", title);
            if (text != null && !text.isEmpty()) o.put("text", text);
        } catch (org.json.JSONException ignored) { }
        return o;
    }

    private static void num(JSONObject o, String name, double v, int digits) throws org.json.JSONException {
        if (!Double.isFinite(v)) return;
        o.put(name, Double.parseDouble(String.format(Locale.US, "%." + digits + "f", v)));
    }

    /** "lan" when the reading came over Wi-Fi, "cloud" when from Tuya, "none" when there is no fresh reading. */
    static String source(boolean connected, boolean remote) {
        if (!connected) return "none";
        return remote ? "cloud" : "lan";
    }
}

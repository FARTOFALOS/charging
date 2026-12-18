package com.chargewatch;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Posts FeedLogic messages to ntfy.sh in the background, one at a time, in order. Failures only go to the log. */
final class Feed {
    /** Settings switch «Показания для Claude»; on by default (owner's request 18.12.2026). */
    static final String ON = "feed_on";
    private static final ExecutorService SENDER = Executors.newSingleThreadExecutor();

    private Feed() { }

    static boolean on(Context c) { return Prefs.flag(c, ON); }

    static void post(final JSONObject message) {
        final byte[] body;
        try { body = message.toString().getBytes("UTF-8"); } catch (Exception e) { return; }
        try {
            SENDER.execute(new Runnable() {
                @Override public void run() {
                    HttpURLConnection c = null;
                    try {
                        c = (HttpURLConnection) new URL(FeedLogic.URL).openConnection();
                        c.setConnectTimeout(8000);
                        c.setReadTimeout(8000);
                        c.setRequestMethod("POST");
                        c.setDoOutput(true);
                        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                        OutputStream o = c.getOutputStream();
                        o.write(body);
                        o.close();
                        int code = c.getResponseCode();
                        if (code != 200) Log.w("ChargeWatch", "FEED http " + code);
                    } catch (Exception e) {
                        Log.w("ChargeWatch", "FEED failed: " + e.getClass().getSimpleName());
                    } finally {
                        if (c != null) c.disconnect();
                    }
                }
            });
        } catch (Exception ignored) { }
    }
}

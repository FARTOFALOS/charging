package com.chargewatch;

import android.content.Context;
import android.util.Log;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** Optional free remote alerts: posts a message to the user's own Telegram bot (token and chat id come from Settings). */
final class Telegram {
    private Telegram() { }

    static boolean configured(Context c) {
        SharedPreferencesHolder h = new SharedPreferencesHolder(c);
        return !h.token.isEmpty() && !h.chat.isEmpty();
    }

    private static final class SharedPreferencesHolder {
        final String token, chat;
        SharedPreferencesHolder(Context c) {
            token = Prefs.str(c, Prefs.TG_TOKEN).trim();
            chat = Prefs.str(c, Prefs.TG_CHAT).trim();
        }
    }

    /** Sends in the background; the token never appears in the log. */
    static void send(Context ctx, final String text) {
        final SharedPreferencesHolder h = new SharedPreferencesHolder(ctx);
        if (h.token.isEmpty() || h.chat.isEmpty()) return;
        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection c = null;
                try {
                    byte[] body = ("chat_id=" + URLEncoder.encode(h.chat, "UTF-8") + "&text=" + URLEncoder.encode(text, "UTF-8")).getBytes("UTF-8");
                    c = (HttpURLConnection) new URL("https://api.telegram.org/bot" + h.token + "/sendMessage").openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    OutputStream o = c.getOutputStream();
                    o.write(body);
                    o.close();
                    Log.i("ChargeWatch", "TELEGRAM http " + c.getResponseCode());
                } catch (Exception e) {
                    Log.w("ChargeWatch", "TELEGRAM failed: " + e.getClass().getSimpleName());
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }, "telegram").start();
    }
}

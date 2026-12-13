package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Power outages at home, judged by whether the station is online in Tuya Cloud (or answers on the LAN).
 * The station has no battery: offline usually means the power is off, but it can also mean the modem lost
 * its internet. Tuya marks a Wi-Fi device offline about 2-3 minutes after it goes silent, and we only look
 * every 10 minutes, so every time here is a window, not a moment.
 */
final class PowerWatch {
    /** Tuya: a Wi-Fi device shows offline ~2-3 min after it stops answering (two missed 75 s checks). */
    static final long TUYA_OFFLINE_DELAY = 150000;
    /** After power returns the station boots and joins Wi-Fi before its first report. */
    static final long BOOT_DELAY = 90000;
    static final int KEEP = 50;

    enum Event { NONE, LOST, BACK }

    static final class Outage {
        long lostFrom, lostTo, backFrom, backTo; // lostFrom 0 = not known; back* 0 = still out
        long lostAt() { return lostFrom == 0 ? lostTo : (lostFrom + lostTo) / 2; }
        long backAt() { return (backFrom + backTo) / 2; }
        boolean done() { return backTo > 0; }
        long duration() { return done() ? Math.max(0, backAt() - lostAt()) : 0; }
        JSONObject json() throws Exception {
            return new JSONObject().put("lf", lostFrom).put("lt", lostTo).put("bf", backFrom).put("bt", backTo);
        }
        static Outage of(JSONObject o) {
            Outage x = new Outage();
            x.lostFrom = o.optLong("lf"); x.lostTo = o.optLong("lt"); x.backFrom = o.optLong("bf"); x.backTo = o.optLong("bt");
            return x;
        }
    }

    int state;          // 0 unknown, 1 online, -1 offline
    long lastOnline;    // newest time the station was seen alive
    long lastOffline;   // newest poll that saw it offline
    Outage current;     // ongoing outage
    final List<Outage> log = new ArrayList<>(); // finished outages, oldest first

    /**
     * One observation. {@code reports} are the station's own report times from this poll (may be empty).
     * Returns LOST when the station has just gone offline, BACK when it has just come back.
     */
    Event update(long now, boolean online, Collection<Long> reports) {
        if (online) {
            Event e = Event.NONE;
            if (state == -1 && current != null) {
                long first = Long.MAX_VALUE;
                for (Long r : reports) if (r != null && r > lastOffline && r <= now && r < first) first = r;
                // Power came back after the last offline poll (minus boot time) and before the first new report.
                long to = first == Long.MAX_VALUE ? now : first;
                long from = Math.max(current.lostTo, lastOffline - BOOT_DELAY);
                if (first != Long.MAX_VALUE) from = Math.max(from, first - BOOT_DELAY);
                current.backTo = to;
                current.backFrom = Math.min(from, to);
                log.add(current);
                while (log.size() > KEEP) log.remove(0);
                current = null;
                e = Event.BACK;
            }
            state = 1;
            if (now > lastOnline) lastOnline = now;
            return e;
        }
        lastOffline = now;
        if (state == -1) return Event.NONE;
        long from = lastOnline;
        for (Long r : reports) if (r != null && r > from && r <= now) from = r;
        Outage o = new Outage();
        o.lostTo = Math.max(from, now - TUYA_OFFLINE_DELAY);
        o.lostFrom = from;
        current = o;
        state = -1;
        return Event.LOST;
    }

    /** Average length of the last finished outages, or 0 with fewer than two. */
    long typicalOutage() {
        int n = 0; long sum = 0;
        for (int i = log.size() - 1; i >= 0 && n < 5; i--) { sum += log.get(i).duration(); n++; }
        return n >= 2 ? sum / n : 0;
    }

    /** Average time with power between finished outages, or 0 with fewer than two gaps. */
    long typicalUptime() {
        int n = 0; long sum = 0;
        for (int i = log.size() - 1; i >= 1 && n < 5; i--) {
            long gap = log.get(i).lostAt() - log.get(i - 1).backAt();
            if (gap > 0) { sum += gap; n++; }
        }
        return n >= 2 ? sum / n : 0;
    }

    String lostText(long now) {
        Outage o = current;
        StringBuilder s = new StringBuilder("Станция пропала из облака Tuya, вероятно, нет света. ");
        s.append(o.lostFrom == 0 ? "Свет пропал до " + hm(o.lostTo) : window("Свет пропал", o.lostFrom, o.lostTo)).append('.');
        if (!log.isEmpty()) {
            long up = o.lostAt() - log.get(log.size() - 1).backAt();
            if (up > 0) s.append(" Свет был ").append(dur(up)).append('.');
        }
        long typical = typicalOutage();
        if (typical > 0) s.append(" Обычно отключение длится ").append(dur(typical))
                .append(", ориентировочно свет вернётся около ").append(hm(o.lostAt() + typical)).append('.');
        return s.toString();
    }

    String backText() {
        Outage o = log.get(log.size() - 1);
        StringBuilder s = new StringBuilder(window("Свет вернулся", o.backFrom, o.backTo)).append('.');
        if (o.lostFrom > 0) s.append(" Без света ").append(dur(o.duration())).append('.');
        long typical = typicalUptime();
        if (typical > 0) s.append(" Обычно свет держится ").append(dur(typical))
                .append(", следующее отключение ориентировочно около ").append(hm(o.backAt() + typical)).append('.');
        return s.toString();
    }

    static String window(String what, long from, long to) {
        return to - from <= 3 * 60000 ? what + " около " + hm(to) : what + " между " + hm(from) + " и " + hm(to);
    }

    static String hm(long t) { return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(t)); }

    static String dur(long ms) {
        long min = Math.max(1, Math.round(ms / 60000.0)), h = min / 60;
        return h == 0 ? "около " + min + " мин" : "около " + h + " ч " + (min % 60) + " мин";
    }

    String save() {
        try {
            JSONArray a = new JSONArray();
            for (Outage o : log) a.put(o.json());
            return new JSONObject().put("s", state).put("on", lastOnline).put("off", lastOffline)
                    .put("cur", current == null ? JSONObject.NULL : current.json()).put("log", a).toString();
        } catch (Exception e) { return ""; }
    }

    static PowerWatch load(String json) {
        PowerWatch w = new PowerWatch();
        if (json == null || json.isEmpty()) return w;
        try {
            JSONObject o = new JSONObject(json);
            w.state = o.optInt("s"); w.lastOnline = o.optLong("on"); w.lastOffline = o.optLong("off");
            JSONObject cur = o.optJSONObject("cur");
            if (cur != null) w.current = Outage.of(cur);
            JSONArray a = o.optJSONArray("log");
            for (int i = 0; a != null && i < a.length(); i++) w.log.add(Outage.of(a.getJSONObject(i)));
            if (w.state == -1 && w.current == null) w.state = 0;
        } catch (Exception e) { return new PowerWatch(); }
        return w;
    }
}

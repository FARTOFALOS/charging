package com.chargewatch;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Everything the app remembers: 5-minute candles of voltage and current (like exchange quotes),
 * the event log with a snapshot of the charger's data at the moment of each event,
 * the log of slow data-point changes, and the last raw frames. Candles, events and changes
 * survive restarts (small files in the app's private storage).
 */
final class History {
    private History() { }

    /** Base candle size. Bigger timeframes (5 min, 1 h, ...) are built from these on the fly, like in a trading terminal. */
    static final long BUCKET = 60 * 1000L;
    private static final long DAY = 24L * 3600 * 1000;
    private static final int MAX_EVENTS = 1000, MAX_CHANGES = 1500, MAX_RAW = 60, MAX_RECENT = 300, CTX_POINTS = 90;
    private static long keepMs = 7 * DAY;
    private static long lastPrune = 0;

    /** One candle: open/high/low/close for voltage (V) and current (A). */
    static final class Candle {
        long t;
        float vo, vh, vl, vc, ao, ah, al, ac;
        boolean hasV, hasA;
        int n;
    }

    static final class Event {
        long t;
        String kind;   // "alert" or "info"
        String title, text;
        String snap;   // JSON of all data points at that moment
        String ctx;    // JSON array of [t, volts, amps] for the last minutes before it
        boolean demo;  // synthetic debug event: kept in memory only, never written to disk
    }

    static final class Change {
        long t;
        String dp, from, to;
    }

    /** One charging session (plug-in to finish or interruption). */
    static final class Session {
        long plugAt;               // when the car was first seen plugged in (0 = unknown)
        long t0, t1;               // charging started / ended
        double kwh, minV, maxV, maxA, avgA, peakKw;
        double startV, endV;       // grid voltage at the start and at the end
        int setA;                  // current limit set in the charger
        double kwhDay, kwhNight;   // energy split by tariff zone
        double pDay, pNight;       // prices that applied (0 = not recorded)
        String source = "";        // how it started: plug-in, app, schedule, ...
        String reason = "";        // how it ended
        boolean demo;
    }

    static final class Raw {
        long t;
        String json;
    }

    private static final Object L = new Object();
    private static final TreeMap<Long, Candle> candles = new TreeMap<>();
    private static final ArrayList<Event> events = new ArrayList<>();
    private static final ArrayList<Change> changes = new ArrayList<>();
    private static final ArrayList<Session> sessions = new ArrayList<>();
    private static final ArrayDeque<Raw> raws = new ArrayDeque<>();
    private static final ArrayDeque<double[]> recent = new ArrayDeque<>();
    private static Candle cur;
    private static File dir;
    private static boolean loaded;

    // ------------------------------------------------------------------ lifecycle

    static void init(Context c) {
        synchronized (L) {
            if (loaded) return;
            dir = c.getApplicationContext().getFilesDir();
            loaded = true;
            keepMs = keepFor(c);
            long minT = System.currentTimeMillis() - keepMs;
            for (String line : readLines("candles.csv")) {
                try {
                    String[] f = line.split(",");
                    Candle k = new Candle();
                    k.t = Long.parseLong(f[0]);
                    if (k.t < minT) continue;
                    k.vo = Float.parseFloat(f[1]); k.vh = Float.parseFloat(f[2]);
                    k.vl = Float.parseFloat(f[3]); k.vc = Float.parseFloat(f[4]);
                    k.ao = Float.parseFloat(f[5]); k.ah = Float.parseFloat(f[6]);
                    k.al = Float.parseFloat(f[7]); k.ac = Float.parseFloat(f[8]);
                    k.n = Integer.parseInt(f[9]);
                    k.hasV = k.vh > 0; k.hasA = true;
                    candles.put(k.t, k);
                } catch (Exception ignored) { }
            }
            rewriteCandles();
            for (String line : readLines("events.jsonl")) {
                try {
                    JSONObject o = new JSONObject(line);
                    Event e = new Event();
                    e.t = o.getLong("t"); e.kind = o.getString("k"); e.title = o.getString("title");
                    e.text = o.optString("text"); e.snap = o.optString("snap"); e.ctx = o.optString("ctx");
                    events.add(e);
                } catch (Exception ignored) { }
            }
            for (String line : readLines("sessions.jsonl")) {
                try {
                    JSONObject o = new JSONObject(line);
                    Session s = new Session();
                    s.t0 = o.getLong("t0"); s.t1 = o.getLong("t1"); s.kwh = o.getDouble("kwh");
                    s.minV = o.optDouble("minV", 0); s.maxV = o.optDouble("maxV", 0);
                    s.maxA = o.optDouble("maxA", 0); s.avgA = o.optDouble("avgA", 0); s.reason = o.optString("reason");
                    s.plugAt = o.optLong("plugAt", 0); s.peakKw = o.optDouble("peakKw", 0);
                    s.startV = o.optDouble("startV", 0); s.endV = o.optDouble("endV", 0); s.setA = o.optInt("setA", 0);
                    s.kwhDay = o.optDouble("kwhDay", 0); s.kwhNight = o.optDouble("kwhNight", 0);
                    s.pDay = o.optDouble("pDay", 0); s.pNight = o.optDouble("pNight", 0); s.source = o.optString("source");
                    if (s.kwhDay + s.kwhNight <= 0) s.kwhDay = s.kwh;
                    sessions.add(s);
                } catch (Exception ignored) { }
            }
            for (String line : readLines("changes.tsv")) {
                String[] f = line.split("\t", -1);
                if (f.length < 4) continue;
                try {
                    Change c2 = new Change();
                    c2.t = Long.parseLong(f[0]); c2.dp = f[1]; c2.from = f[2]; c2.to = f[3];
                    changes.add(c2);
                } catch (Exception ignored) { }
            }
            pruneLocked(System.currentTimeMillis());
        }
    }

    static long keepFor(Context c) {
        return (long) (Math.max(1, Prefs.num(c, Prefs.HISTORY_DAYS)) * DAY);
    }

    /** Sessions are the wallet's records: kept much longer than the chart history. */
    private static final long SESSION_KEEP_MS = 800 * DAY;

    /** Removes everything older than the retention period (once an hour at most). */
    static void maintain(Context c, long now) {
        synchronized (L) {
            if (now - lastPrune < 3600000L) return;
            keepMs = keepFor(c);
            pruneLocked(now);
        }
    }

    private static void pruneLocked(long now) {
        lastPrune = now;
        long min = now - keepMs;
        boolean cs = !candles.headMap(min).isEmpty();
        candles.headMap(min).clear();
        boolean ev = false, ch = false, ss = false;
        for (Iterator<Event> it = events.iterator(); it.hasNext(); ) if (it.next().t < min) { it.remove(); ev = true; }
        for (Iterator<Change> it = changes.iterator(); it.hasNext(); ) if (it.next().t < min) { it.remove(); ch = true; }
        for (Iterator<Session> it = sessions.iterator(); it.hasNext(); ) if (it.next().t1 < now - SESSION_KEEP_MS) { it.remove(); ss = true; }
        if (cs) rewriteCandles();
        if (ev) rewriteEvents();
        if (ch) rewriteChanges();
        if (ss) rewriteSessions();
    }

    private static void rewriteChanges() {
        if (dir == null) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, "changes.tsv"), false), "UTF-8")) {
            for (Change c : changes) w.write(c.t + "\t" + c.dp + "\t" + c.from + "\t" + c.to + "\n");
        } catch (Exception ignored) { }
    }

    private static void rewriteSessions() {
        if (dir == null) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, "sessions.jsonl"), false), "UTF-8")) {
            for (Session s : sessions) if (!s.demo) { w.write(sessionJson(s).toString()); w.write("\n"); }
        } catch (Exception ignored) { }
    }

    private static JSONObject sessionJson(Session s) {
        JSONObject o = new JSONObject();
        try {
            o.put("t0", s.t0); o.put("t1", s.t1); o.put("kwh", s.kwh); o.put("minV", s.minV);
            o.put("maxV", s.maxV); o.put("maxA", s.maxA); o.put("avgA", s.avgA); o.put("reason", s.reason);
            o.put("plugAt", s.plugAt); o.put("peakKw", s.peakKw); o.put("startV", s.startV); o.put("endV", s.endV);
            o.put("setA", s.setA); o.put("kwhDay", s.kwhDay); o.put("kwhNight", s.kwhNight);
            o.put("pDay", s.pDay); o.put("pNight", s.pNight); o.put("source", s.source);
        } catch (Exception ignored) { }
        return o;
    }

    /** Candles of any timeframe built from the 1-minute base candles (open of the first, close of the last, extremes of all). */
    static List<Candle> aggregated(long since, long tf) {
        synchronized (L) {
            ArrayList<Candle> out = new ArrayList<>();
            Candle acc = null;
            for (Candle k : candles.tailMap(since - since % tf, true).values()) {
                long b = k.t - k.t % tf;
                if (acc == null || acc.t != b) {
                    acc = new Candle();
                    acc.t = b;
                    out.add(acc);
                }
                if (k.hasV) {
                    if (!acc.hasV) { acc.vo = k.vo; acc.vh = k.vh; acc.vl = k.vl; acc.hasV = true; }
                    else { acc.vh = Math.max(acc.vh, k.vh); acc.vl = Math.min(acc.vl, k.vl); }
                    acc.vc = k.vc;
                }
                if (k.hasA) {
                    if (!acc.hasA) { acc.ao = k.ao; acc.ah = k.ah; acc.al = k.al; acc.hasA = true; }
                    else { acc.ah = Math.max(acc.ah, k.ah); acc.al = Math.min(acc.al, k.al); }
                    acc.ac = k.ac;
                }
                acc.n += k.n;
            }
            return out;
        }
    }

    /** Time of the oldest stored candle (0 when there is none). */
    static long oldestCandle() {
        synchronized (L) { return candles.isEmpty() ? 0 : candles.firstKey(); }
    }

    /** Writes the unfinished candle so a restart does not lose it. */
    static void flush() {
        synchronized (L) {
            if (cur != null) appendLine("candles.csv", csv(cur));
        }
    }

    static void clearAll() {
        synchronized (L) {
            candles.clear(); events.clear(); changes.clear(); sessions.clear(); raws.clear(); recent.clear(); cur = null;
            if (dir != null) {
                new File(dir, "sessions.jsonl").delete();
                new File(dir, "candles.csv").delete();
                new File(dir, "events.jsonl").delete();
                new File(dir, "changes.tsv").delete();
            }
        }
    }

    // ------------------------------------------------------------------ recording

    /** Called for every status frame: volts or amps may be NaN if not known yet. */
    static void sample(long t, double volts, double amps) {
        synchronized (L) {
            long b = t - t % BUCKET;
            if (cur == null || cur.t != b) {
                if (cur != null) appendLine("candles.csv", csv(cur));
                Candle k = candles.get(b);
                if (k == null) { k = new Candle(); k.t = b; }
                cur = k;
                candles.put(b, k);
            }
            if (!Double.isNaN(volts)) {
                float v = (float) volts;
                if (!cur.hasV) { cur.vo = cur.vh = cur.vl = v; cur.hasV = true; }
                cur.vh = Math.max(cur.vh, v); cur.vl = Math.min(cur.vl, v); cur.vc = v;
            }
            if (!Double.isNaN(amps)) {
                float a = (float) amps;
                if (!cur.hasA) { cur.ao = cur.ah = cur.al = a; cur.hasA = true; }
                cur.ah = Math.max(cur.ah, a); cur.al = Math.min(cur.al, a); cur.ac = a;
            }
            cur.n++;
            recent.addLast(new double[]{t, Double.isNaN(volts) ? 0 : volts, Double.isNaN(amps) ? 0 : amps});
            while (recent.size() > MAX_RECENT) recent.removeFirst();
        }
    }

    static void addSession(Session s) {
        synchronized (L) {
            sessions.add(s);
            appendLine("sessions.jsonl", sessionJson(s).toString());
        }
    }

    static List<Session> sessions() {
        synchronized (L) { return new ArrayList<>(sessions); }
    }

    /** Last second-by-second readings [t, volts, amps] (about the last 5 minutes). */
    static List<double[]> recentSamples() {
        synchronized (L) { return new ArrayList<>(recent); }
    }

    static void raw(long t, String json) {
        synchronized (L) {
            Raw r = new Raw();
            r.t = t;
            r.json = json.length() > 600 ? json.substring(0, 600) + "…" : json;
            raws.addLast(r);
            while (raws.size() > MAX_RAW) raws.removeFirst();
        }
    }

    static void change(long t, String dp, String from, String to) {
        synchronized (L) {
            Change c = new Change();
            c.t = t; c.dp = dp; c.from = from; c.to = to;
            changes.add(c);
            while (changes.size() > MAX_CHANGES) changes.remove(0);
            appendLine("changes.tsv", t + "\t" + dp + "\t" + from + "\t" + to);
        }
    }

    /** Stores an event together with the charger's data at that moment and the last readings before it. */
    static void event(long t, String kind, String title, String text, String snapJson) {
        synchronized (L) {
            Event e = new Event();
            e.t = t; e.kind = kind; e.title = title; e.text = text; e.snap = snapJson;
            JSONArray ctx = new JSONArray();
            int skip = Math.max(0, recent.size() - CTX_POINTS);
            int idx = 0;
            for (double[] r : recent) {
                if (idx++ < skip) continue;
                JSONArray p = new JSONArray();
                try { p.put((long) r[0]); p.put(r[1]); p.put(r[2]); } catch (Exception ignored) { }
                ctx.put(p);
            }
            e.ctx = ctx.toString();
            events.add(e);
            while (events.size() > MAX_EVENTS) events.remove(0);
            rewriteEvents();
        }
    }

    // ------------------------------------------------------------------ reading (copies, safe for the UI thread)

    static List<Candle> candlesSince(long since) {
        synchronized (L) {
            ArrayList<Candle> out = new ArrayList<>();
            for (Map.Entry<Long, Candle> e : candles.tailMap(since, true).entrySet()) {
                Candle k = e.getValue();
                Candle c = new Candle();
                c.t = k.t; c.vo = k.vo; c.vh = k.vh; c.vl = k.vl; c.vc = k.vc;
                c.ao = k.ao; c.ah = k.ah; c.al = k.al; c.ac = k.ac; c.hasV = k.hasV; c.hasA = k.hasA; c.n = k.n;
                out.add(c);
            }
            return out;
        }
    }

    static List<Event> events() {
        synchronized (L) { return new ArrayList<>(events); }
    }

    static List<Change> changes() {
        synchronized (L) { return new ArrayList<>(changes); }
    }

    static List<Raw> raws() {
        synchronized (L) { return new ArrayList<>(raws); }
    }

    /** Debug: fills memory (not the files) with synthetic 1-minute candles (3 days) and ~5 months of sessions. */
    static void seedDemo() {
        synchronized (L) {
            long now = System.currentTimeMillis();
            long start = now - now % BUCKET - 3L * DAY;
            java.util.Random r = new java.util.Random(7);
            double v = 222;
            java.util.Calendar cal = java.util.Calendar.getInstance();
            for (long t = start; t < now - BUCKET; t += BUCKET) {
                cal.setTimeInMillis(t);
                int hour = cal.get(java.util.Calendar.HOUR_OF_DAY);
                // the grid sags in the evening peak (18-23) and recovers at night
                double base = (hour >= 18 && hour < 23) ? 211 : (hour >= 23 || hour < 6) ? 223 : 219;
                Candle k = new Candle();
                k.t = t; k.hasV = k.hasA = true; k.vo = (float) v;
                double lo = v, hi = v;
                for (int i = 0; i < 6; i++) {
                    v += r.nextGaussian() * 1.1 + (base - v) * 0.06;
                    if (r.nextInt(900) == 0) v -= 22;
                    lo = Math.min(lo, v); hi = Math.max(hi, v);
                }
                k.vc = (float) v; k.vh = (float) hi; k.vl = (float) lo;
                boolean on = hour >= 23 || hour < 5;
                k.ao = k.ac = on ? 18.8f : 0f; k.ah = on ? 19.4f : 0f; k.al = on ? 18.2f : 0f;
                k.n = 60;
                candles.put(t, k);
            }
            // synthetic sessions (memory only) for the statistics and wallet screens: mostly night charging
            java.util.Random rs = new java.util.Random(11);
            String[] sources = {"подключение (автозапуск)", "приложение", "расписание", "Tuya / машина"};
            for (int i = 150; i >= 0; i--) {
                if (rs.nextInt(4) == 0) continue;
                Session s = new Session();
                s.demo = true;
                boolean night = rs.nextInt(5) != 0;
                cal.setTimeInMillis(now - i * DAY);
                cal.set(java.util.Calendar.HOUR_OF_DAY, night ? 22 + rs.nextInt(2) : 8 + rs.nextInt(8));
                cal.set(java.util.Calendar.MINUTE, rs.nextInt(60));
                s.plugAt = cal.getTimeInMillis() - rs.nextInt(40) * 60000L;
                s.t0 = cal.getTimeInMillis();
                double hours = 1.5 + rs.nextDouble() * 6;
                s.t1 = s.t0 + (long) (hours * 3600 * 1000);
                s.avgA = 17 + rs.nextDouble() * 2; s.maxA = s.avgA + 0.6; s.setA = 18;
                s.kwh = hours * s.avgA * 0.215; s.peakKw = s.maxA * 0.225;
                s.minV = 198 + rs.nextInt(15); s.maxV = 224 + rs.nextInt(8);
                s.startV = s.minV + 4; s.endV = s.maxV - 3;
                // split by clock: night 23:00-07:00
                double nightH = 0, dayH = 0;
                for (long t = s.t0; t < s.t1; t += 60000L) {
                    cal.setTimeInMillis(t);
                    int hr = cal.get(java.util.Calendar.HOUR_OF_DAY);
                    if (hr >= 23 || hr < 7) nightH += 1; else dayH += 1;
                }
                double tot = Math.max(1, nightH + dayH);
                s.kwhNight = s.kwh * nightH / tot; s.kwhDay = s.kwh * dayH / tot;
                s.pDay = 4.32; s.pNight = 2.16;
                s.source = sources[rs.nextInt(sources.length)];
                s.reason = rs.nextInt(8) == 0 ? "прервана" : "завершена";
                sessions.add(s);
            }
            // two synthetic events with data snapshots, to inspect the event screen
            try {
                for (int i = 0; i < 2; i++) {
                    Event e = new Event();
                    e.demo = true;
                    e.t = now - (i == 0 ? 25 : 180) * 60000L;
                    e.kind = i == 0 ? "alert" : "info";
                    e.title = i == 0 ? "⚡ Ток пропал — машина не заряжается" : "🔋 Зарядка завершена";
                    e.text = i == 0 ? "Ток упал до 0.0 A (порог 3.0 A), зарядка не сообщила о завершении." : "";
                    JSONObject s = new JSONObject();
                    s.put("101", i == 0 ? "connect" : "finish"); s.put("102", 1884); s.put("105", 0); s.put("10", i == 0 ? 8 : 0);
                    s.put("109", 0); s.put("110", 171); s.put("124", "WaitOperation");
                    e.snap = s.toString();
                    JSONArray ctx = new JSONArray();
                    for (int j = 0; j < 40; j++) {
                        JSONArray p = new JSONArray();
                        p.put(e.t - (40 - j) * 3000L); p.put(i == 0 ? 214 - j * 0.8 : 213 + (j % 3)); p.put(18.8);
                        ctx.put(p);
                    }
                    e.ctx = ctx.toString();
                    events.add(e);
                }
            } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ files

    private static String csv(Candle k) {
        return String.format(Locale.US, "%d,%.1f,%.1f,%.1f,%.1f,%.2f,%.2f,%.2f,%.2f,%d",
                k.t, k.vo, k.vh, k.vl, k.vc, k.ao, k.ah, k.al, k.ac, k.n);
    }

    private static List<String> readLines(String name) {
        ArrayList<String> out = new ArrayList<>();
        if (dir == null) return out;
        File f = new File(dir, name);
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String s;
            while ((s = r.readLine()) != null) if (!s.isEmpty()) out.add(s);
        } catch (Exception ignored) { }
        return out;
    }

    private static void appendLine(String name, String line) {
        if (dir == null) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, name), true), "UTF-8")) {
            w.write(line);
            w.write("\n");
        } catch (Exception ignored) { }
    }

    private static void rewriteCandles() {
        if (dir == null) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, "candles.csv"), false), "UTF-8")) {
            for (Candle k : candles.values()) { w.write(csv(k)); w.write("\n"); }
        } catch (Exception ignored) { }
    }

    private static void rewriteEvents() {
        if (dir == null) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, "events.jsonl"), false), "UTF-8")) {
            for (Event e : events) {
                if (e.demo) continue;
                JSONObject o = new JSONObject();
                o.put("t", e.t); o.put("k", e.kind); o.put("title", e.title);
                o.put("text", e.text); o.put("snap", e.snap); o.put("ctx", e.ctx);
                w.write(o.toString());
                w.write("\n");
            }
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("unused")
    private static void unusedIterator(Iterator<?> it) { }
}

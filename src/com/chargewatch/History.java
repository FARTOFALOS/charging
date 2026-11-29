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

    static final long BUCKET = 5 * 60 * 1000L;
    private static final long KEEP_MS = 8L * 24 * 3600 * 1000;
    private static final int MAX_EVENTS = 200, MAX_CHANGES = 400, MAX_RAW = 60, MAX_RECENT = 300, CTX_POINTS = 90;

    /** One 5-minute candle: open/high/low/close for voltage (V) and current (A). */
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
        long t0, t1;
        double kwh, minV, maxV, maxA, avgA;
        String reason = "";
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
            long minT = System.currentTimeMillis() - KEEP_MS;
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
        }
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
            try {
                JSONObject o = new JSONObject();
                o.put("t0", s.t0); o.put("t1", s.t1); o.put("kwh", s.kwh); o.put("minV", s.minV);
                o.put("maxV", s.maxV); o.put("maxA", s.maxA); o.put("avgA", s.avgA); o.put("reason", s.reason);
                appendLine("sessions.jsonl", o.toString());
            } catch (Exception ignored) { }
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

    /** Debug: fills memory (not the files) with two synthetic days so the chart can be inspected. */
    static void seedDemo() {
        synchronized (L) {
            long now = System.currentTimeMillis();
            long start = now - now % BUCKET - 2L * 24 * 3600 * 1000;
            java.util.Random r = new java.util.Random(7);
            double v = 222;
            for (long t = start; t < now - BUCKET; t += BUCKET) {
                Candle k = new Candle();
                k.t = t; k.hasV = k.hasA = true; k.vo = (float) v;
                double lo = v, hi = v;
                for (int i = 0; i < 10; i++) {
                    v += r.nextGaussian() * 1.4 + (222 - v) * 0.08;
                    if (r.nextInt(400) == 0) v -= 28;
                    lo = Math.min(lo, v); hi = Math.max(hi, v);
                }
                k.vc = (float) v; k.vh = (float) hi; k.vl = (float) lo;
                boolean on = ((t / BUCKET) % 220) < 150;
                k.ao = k.ac = on ? 18.8f : 0f; k.ah = on ? 19.4f : 0f; k.al = on ? 18.2f : 0f;
                k.n = 300;
                candles.put(t, k);
            }
            // synthetic sessions (memory only) for the statistics screen
            java.util.Random rs = new java.util.Random(11);
            for (int i = 13; i >= 0; i--) {
                if (rs.nextInt(5) == 0) continue;
                Session s = new Session();
                s.demo = true;
                s.t1 = now - i * 24L * 3600 * 1000 - rs.nextInt(6 * 3600 * 1000);
                double hours = 1 + rs.nextDouble() * 6;
                s.t0 = s.t1 - (long) (hours * 3600 * 1000);
                s.avgA = 17 + rs.nextDouble() * 2; s.maxA = s.avgA + 0.6;
                s.kwh = hours * s.avgA * 0.215;
                s.minV = 198 + rs.nextInt(15); s.maxV = 224 + rs.nextInt(8);
                s.reason = rs.nextInt(6) == 0 ? "прервана" : "завершена";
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

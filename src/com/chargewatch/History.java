package com.chargewatch;

import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

/** Real measurements are persisted transactionally; demo datasets never share storage or collections. */
final class History {
    private History() { }
    static final long BUCKET = 60000L;
    private static final long DAY = 86400000L;
    private static final int MAX_RAW = 60, MAX_RECENT = 300, CTX_POINTS = 90;
    private static final Object L = new Object();
    private static long keepMs = 90 * DAY, lastPrune, lastTelemetryAt;
    private static boolean loaded, demoMode;
    private static HistoryStore store;
    private static String initError = "";

    static final class Candle {
        long t;
        float vo, vh, vl, vc, ao, ah, al, ac;
        boolean hasV, hasA;
        int n;
        double kwMin = Double.NaN, kwMax = Double.NaN, kwLast = Double.NaN;
        double tempMin = Double.NaN, tempMax = Double.NaN, tempLast = Double.NaN;
        double energyLast = Double.NaN, setAmpsLast = Double.NaN;
        String state = "";
        long firstAt, lastAt;
    }
    static final class Event {
        long t;
        String kind, title, text, snap, ctx;
        boolean demo;
    }
    static final class Change {
        long t;
        String dp, from, to;
    }
    static final class Session {
        long plugAt, t0, t1;
        double kwh, minV, maxV, maxA, avgA, peakKw, startV, endV;
        int setA;
        double kwhDay, kwhNight, pDay, pNight;
        String source = "", reason = "", id = "", coverageNote = "";
        boolean demo;
        double kwhUnknown, costKnown = Double.NaN;
        long observedFrom, observedTo, gapMs;
        boolean startKnown, endKnown;
        int interruptions;
        JSONObject daily = new JSONObject();
    }
    static final class Raw { long t; String json; }

    private static final TreeMap<Long, Candle> candles = new TreeMap<>(), demoCandles = new TreeMap<>();
    private static final ArrayList<Event> events = new ArrayList<>(), demoEvents = new ArrayList<>();
    private static final ArrayList<Change> changes = new ArrayList<>();
    private static final ArrayList<Session> sessions = new ArrayList<>(), demoSessions = new ArrayList<>();
    private static final ArrayDeque<Raw> raws = new ArrayDeque<>();
    private static final ArrayDeque<double[]> recent = new ArrayDeque<>();
    private static Candle cur;

    static String storageError() { synchronized (L) { return !initError.isEmpty() ? initError : store == null ? "" : store.error; } }
    static boolean isDemo() { synchronized (L) { return demoMode; } }
    static void exitDemo() { synchronized (L) { demoMode = false; demoCandles.clear(); demoSessions.clear(); demoEvents.clear(); } }
    private static TreeMap<Long, Candle> displayedCandles() { return demoMode ? demoCandles : candles; }

    static void init(Context c) {
        synchronized (L) {
            if (loaded) return;
            keepMs = keepFor(c);
            try {
                store = new HistoryStore(c);
                store.migrateLegacy();
                long min = System.currentTimeMillis() - keepMs;
                for (JSONObject o : store.read("candle", min)) { Candle k = candleFrom(o); candles.put(k.t, k); }
                for (JSONObject o : store.read("event", min)) events.add(eventFrom(o));
                for (JSONObject o : store.read("session", 0)) sessions.add(sessionFrom(o));
                for (JSONObject o : store.read("change", min)) {
                    Change ch = new Change(); ch.t = o.optLong("t"); ch.dp = o.optString("dp");
                    ch.from = o.optString("from"); ch.to = o.optString("to"); changes.add(ch);
                }
                loaded = true;
                pruneLocked(System.currentTimeMillis());
            } catch (Exception e) {
                initError = "История недоступна: исходные данные сохранены. " + e.getClass().getSimpleName();
                Log.e("ChargeWatch", "History initialization failed", e);
                loaded = true;
            }
        }
    }

    static long keepFor(Context c) {
        return (long)(Math.max(1, Prefs.get(c).contains(Prefs.HISTORY_DAYS) ? Prefs.num(c, Prefs.HISTORY_DAYS) : 90) * DAY);
    }
    static void maintain(Context c, long now) {
        synchronized (L) {
            if (now - lastPrune < 3600000L) return;
            keepMs = keepFor(c); pruneLocked(now);
        }
    }
    private static void pruneLocked(long now) {
        lastPrune = now; long min = now - keepMs;
        candles.headMap(min).clear();
        for (Iterator<Event> it = events.iterator(); it.hasNext();) if (it.next().t < min) it.remove();
        for (Iterator<Change> it = changes.iterator(); it.hasNext();) if (it.next().t < min) it.remove();
        // Limit the screen's in-memory window. The complete archive stays in SQLite for export.
    }

    static void checkpointActive(JSONObject state) {
        synchronized (L) { if (store != null && state != null) store.put("active", "current", System.currentTimeMillis(), state); }
    }
    static JSONObject loadActive() {
        synchronized (L) {
            if (store == null) return null;
            List<JSONObject> records = store.read("active", 0);
            return records.isEmpty() ? null : records.get(0);
        }
    }
    static void clearActive() { synchronized (L) { if (store != null) store.clearActive(); } }

    /** Capture all observed DP values, including unknown ones, with their provenance. */
    static void recordTelemetry(long t, JSONObject snapshot, String quality) {
        synchronized (L) {
            if (snapshot == null) return;
            if (store != null && (lastTelemetryAt == 0 || t - lastTelemetryAt >= 4000)) {
                store.telemetry(t, snapshot, quality == null ? "observed" : quality); lastTelemetryAt = t;
            }
            if (cur == null || cur.t != t - t % BUCKET) return;
            double kw = scaled(snapshot, "109"), temp = scaled(snapshot, "110");
            if (Double.isFinite(kw)) {
                cur.kwMin = Double.isFinite(cur.kwMin) ? Math.min(cur.kwMin, kw) : kw;
                cur.kwMax = Double.isFinite(cur.kwMax) ? Math.max(cur.kwMax, kw) : kw; cur.kwLast = kw;
            }
            if (Double.isFinite(temp)) {
                cur.tempMin = Double.isFinite(cur.tempMin) ? Math.min(cur.tempMin, temp) : temp;
                cur.tempMax = Double.isFinite(cur.tempMax) ? Math.max(cur.tempMax, temp) : temp; cur.tempLast = temp;
            }
            double energy = scaled(snapshot, "112"); if (Double.isFinite(energy)) cur.energyLast = energy;
            if (snapshot.has("101")) cur.state = snapshot.optString("101");
            String max = snapshot.optString("113");
            String dp = max.equals("Max16A") ? "114" : max.equals("Max32A") ? "115" : max.equals("Max40A") ? "116"
                    : max.equals("Max50A") ? "117" : max.equals("Max80A") ? "126" : "";
            if (!dp.isEmpty() && snapshot.has(dp)) cur.setAmpsLast = snapshot.optDouble(dp, Double.NaN);
            persistCandle(cur);
        }
    }
    private static double scaled(JSONObject o, String key) { return o.has(key) ? o.optDouble(key, Double.NaN) / 10.0 : Double.NaN; }
    static List<JSONObject> telemetryBetween(long from, long to, int limit) {
        synchronized (L) { return store == null ? new ArrayList<JSONObject>() : store.telemetrySince(from, to, limit); }
    }
    static void gap(long from, long to, String reason) {
        if (to <= from) return;
        JSONObject o = new JSONObject();
        try { o.put("from", from); o.put("to", to); o.put("reason", reason); }
        catch (Exception e) { Log.e("ChargeWatch", "Gap encoding failed", e); return; }
        synchronized (L) { if (store != null) store.put("gap", from + ":" + to, from, o); }
        event(to, "gap", "Пробел наблюдения", reason + " · " + Math.max(1, (to - from) / 1000) + " с", "");
    }
    static List<JSONObject> gapsSince(long from) {
        synchronized (L) {
            ArrayList<JSONObject> result = new ArrayList<>();
            if (store != null && !demoMode) {
                for (JSONObject gap : store.read("gap", 0)) if (gap.optLong("to") >= from) result.add(gap);
            }
            return result;
        }
    }
    static void flush() { synchronized (L) { persistCandle(cur); } }

    static void backup(Context context, java.io.OutputStream output) throws java.io.IOException {
        init(context);
        synchronized (L) {
            if (store == null || !initError.isEmpty()) throw new java.io.IOException("История недоступна");
            persistCandle(cur);
            store.export(output);
        }
    }
    static void clearAll() {
        synchronized (L) {
            if (store != null) store.clear();
            candles.clear(); events.clear(); changes.clear(); sessions.clear(); raws.clear(); recent.clear(); cur = null;
            exitDemo();
        }
    }

    /** Every frame updates the real data, even while a separate demo is displayed. */
    static void sample(long t, double volts, double amps) {
        synchronized (L) {
            long bucket = t - t % BUCKET;
            if (cur == null || cur.t != bucket) {
                persistCandle(cur);
                cur = candles.get(bucket);
                if (cur == null) { cur = new Candle(); cur.t = bucket; }
                candles.put(bucket, cur);
            }
            if (Double.isFinite(volts)) {
                float v = (float)volts;
                if (!cur.hasV) { cur.vo = cur.vh = cur.vl = v; cur.hasV = true; }
                cur.vh = Math.max(cur.vh, v); cur.vl = Math.min(cur.vl, v); cur.vc = v;
            }
            if (Double.isFinite(amps)) {
                float a = (float)amps;
                if (!cur.hasA) { cur.ao = cur.ah = cur.al = a; cur.hasA = true; }
                cur.ah = Math.max(cur.ah, a); cur.al = Math.min(cur.al, a); cur.ac = a;
            }
            cur.n++; if (cur.firstAt == 0) cur.firstAt = t; cur.lastAt = t;
            recent.addLast(new double[]{t, volts, amps});
            while (recent.size() > MAX_RECENT) recent.removeFirst();
        }
    }
    static void addSession(Session s) {
        synchronized (L) {
            if (s.demo) { demoSessions.add(s); return; }
            if (s.id == null || s.id.isEmpty()) s.id = "session:" + s.t0;
            Session copy = sessionFrom(sessionJson(s)); boolean found = false;
            for (int i = 0; i < sessions.size(); i++) {
                if (s.id.equals(sessions.get(i).id)) { sessions.set(i, copy); found = true; break; }
            }
            if (!found) sessions.add(copy);
            if (store != null) store.finishSession(s.id, s.t0, sessionJson(s));
        }
    }
    static void raw(long t, String json) {
        synchronized (L) {
            Raw r = new Raw(); r.t = t; r.json = json;
            raws.addLast(r); while (raws.size() > MAX_RAW) raws.removeFirst();
        }
    }
    static void change(long t, String dp, String from, String to) {
        synchronized (L) {
            Change c = new Change(); c.t = t; c.dp = dp; c.from = from; c.to = to; changes.add(c);
            if (store != null) {
                JSONObject o = new JSONObject();
                try { o.put("t", t); o.put("dp", dp); o.put("from", from); o.put("to", to); }
                catch (Exception e) { Log.e("ChargeWatch", "Change encoding failed", e); return; }
                store.put("change", UUID.randomUUID().toString(), t, o);
            }
        }
    }
    static void event(long t, String kind, String title, String text, String snapJson) {
        synchronized (L) {
            Event e = new Event(); e.t = t; e.kind = kind; e.title = title; e.text = text; e.snap = snapJson;
            JSONArray ctx = new JSONArray(); int skip = Math.max(0, recent.size() - CTX_POINTS), index = 0;
            for (double[] row : recent) {
                if (index++ < skip) continue;
                JSONArray point = new JSONArray();
                try {
                    point.put((long)row[0]); point.put(Double.isFinite(row[1]) ? row[1] : JSONObject.NULL);
                    point.put(Double.isFinite(row[2]) ? row[2] : JSONObject.NULL); ctx.put(point);
                } catch (Exception ex) { Log.e("ChargeWatch", "Event context encoding failed", ex); }
            }
            e.ctx = ctx.toString(); events.add(e);
            if (store != null) store.put("event", UUID.randomUUID().toString(), t, eventJson(e));
        }
    }

    static List<Candle> aggregated(long since, long tf) {
        synchronized (L) {
            if (tf < BUCKET) tf = BUCKET;
            ArrayList<Candle> out = new ArrayList<>(); Candle acc = null;
            for (Candle k : displayedCandles().tailMap(since - since % tf, true).values()) {
                long bucket = k.t - k.t % tf;
                if (acc == null || acc.t != bucket) { acc = new Candle(); acc.t = bucket; out.add(acc); }
                if (k.hasV) {
                    if (!acc.hasV) { acc.vo = k.vo; acc.vh = k.vh; acc.vl = k.vl; acc.hasV = true; }
                    else { acc.vh = Math.max(acc.vh, k.vh); acc.vl = Math.min(acc.vl, k.vl); } acc.vc = k.vc;
                }
                if (k.hasA) {
                    if (!acc.hasA) { acc.ao = k.ao; acc.ah = k.ah; acc.al = k.al; acc.hasA = true; }
                    else { acc.ah = Math.max(acc.ah, k.ah); acc.al = Math.min(acc.al, k.al); } acc.ac = k.ac;
                }
                if (Double.isFinite(k.kwMin)) acc.kwMin = Double.isFinite(acc.kwMin) ? Math.min(acc.kwMin, k.kwMin) : k.kwMin;
                if (Double.isFinite(k.kwMax)) acc.kwMax = Double.isFinite(acc.kwMax) ? Math.max(acc.kwMax, k.kwMax) : k.kwMax;
                if (Double.isFinite(k.tempMin)) acc.tempMin = Double.isFinite(acc.tempMin) ? Math.min(acc.tempMin, k.tempMin) : k.tempMin;
                if (Double.isFinite(k.tempMax)) acc.tempMax = Double.isFinite(acc.tempMax) ? Math.max(acc.tempMax, k.tempMax) : k.tempMax;
                if (Double.isFinite(k.kwLast)) acc.kwLast = k.kwLast;
                if (Double.isFinite(k.tempLast)) acc.tempLast = k.tempLast;
                if (Double.isFinite(k.energyLast)) acc.energyLast = k.energyLast;
                if (Double.isFinite(k.setAmpsLast)) acc.setAmpsLast = k.setAmpsLast;
                if (!k.state.isEmpty()) acc.state = k.state;
                if (acc.firstAt == 0) acc.firstAt = k.firstAt; acc.lastAt = k.lastAt; acc.n += k.n;
            }
            return out;
        }
    }
    static long oldestCandle() { synchronized (L) { return displayedCandles().isEmpty() ? 0 : displayedCandles().firstKey(); } }
    static List<Candle> candlesSince(long since) {
        synchronized (L) {
            ArrayList<Candle> out = new ArrayList<>();
            for (Candle k : displayedCandles().tailMap(since, true).values()) out.add(copyCandle(k));
            return out;
        }
    }
    private static Candle copyCandle(Candle k) {
        Candle copy = new Candle();
        copy.t = k.t; copy.n = k.n; copy.firstAt = k.firstAt; copy.lastAt = k.lastAt;
        copy.hasV = k.hasV; copy.vo = k.vo; copy.vh = k.vh; copy.vl = k.vl; copy.vc = k.vc;
        copy.hasA = k.hasA; copy.ao = k.ao; copy.ah = k.ah; copy.al = k.al; copy.ac = k.ac;
        copy.kwMin = k.kwMin; copy.kwMax = k.kwMax; copy.kwLast = k.kwLast;
        copy.tempMin = k.tempMin; copy.tempMax = k.tempMax; copy.tempLast = k.tempLast;
        copy.energyLast = k.energyLast; copy.setAmpsLast = k.setAmpsLast; copy.state = k.state;
        return copy;
    }
    static List<Session> sessions() {
        synchronized (L) {
            ArrayList<Session> out = new ArrayList<>();
            for (Session s : demoMode ? demoSessions : sessions) { Session copy = sessionFrom(sessionJson(s)); copy.demo = s.demo; out.add(copy); }
            return out;
        }
    }
    static List<Event> events() {
        synchronized (L) {
            ArrayList<Event> out = new ArrayList<>();
            for (Event e : demoMode ? demoEvents : events) { Event copy = eventFrom(eventJson(e)); copy.demo = e.demo; out.add(copy); }
            return out;
        }
    }
    static List<Change> changes() {
        synchronized (L) {
            ArrayList<Change> out = new ArrayList<>(); if (demoMode) return out;
            for (Change c : changes) { Change copy = new Change(); copy.t=c.t; copy.dp=c.dp; copy.from=c.from; copy.to=c.to; out.add(copy); }
            return out;
        }
    }
    static List<Raw> raws() {
        synchronized (L) {
            ArrayList<Raw> out = new ArrayList<>(); if (demoMode) return out;
            for (Raw r : raws) { Raw copy = new Raw(); copy.t=r.t; copy.json=r.json; out.add(copy); }
            return out;
        }
    }
    static List<double[]> recentSamples() {
        synchronized (L) {
            ArrayList<double[]> out = new ArrayList<>();
            for (double[] row : recent) out.add(row.clone()); return out;
        }
    }

    private static void putFinite(JSONObject o, String key, double value) throws Exception { if (Double.isFinite(value)) o.put(key, value); }
    private static JSONObject sessionJson(Session s) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", s.id); o.put("t0", s.t0); o.put("t1", s.t1); o.put("kwh", s.kwh); o.put("minV", s.minV);
            o.put("maxV", s.maxV); o.put("maxA", s.maxA); o.put("avgA", s.avgA); o.put("reason", s.reason);
            o.put("plugAt", s.plugAt); o.put("peakKw", s.peakKw); o.put("startV", s.startV); o.put("endV", s.endV);
            o.put("setA", s.setA); o.put("kwhDay", s.kwhDay); o.put("kwhNight", s.kwhNight);
            o.put("pDay", s.pDay); o.put("pNight", s.pNight); o.put("source", s.source);
            o.put("kwhUnknown", s.kwhUnknown); putFinite(o, "costKnown", s.costKnown);
            o.put("observedFrom", s.observedFrom); o.put("observedTo", s.observedTo); o.put("gapMs", s.gapMs);
            o.put("daily", s.daily); o.put("interruptions", s.interruptions);
            o.put("startKnown", s.startKnown); o.put("endKnown", s.endKnown); o.put("coverageNote", s.coverageNote);
        } catch (Exception e) { Log.e("ChargeWatch", "Session encoding failed", e); }
        return o;
    }
    private static Session sessionFrom(JSONObject o) {
        Session s = new Session(); s.id = o.optString("id", o.optString("_id"));
        s.t0 = o.optLong("t0"); s.t1 = o.optLong("t1"); s.kwh = o.optDouble("kwh", 0);
        s.minV = o.optDouble("minV", 0); s.maxV = o.optDouble("maxV", 0); s.maxA = o.optDouble("maxA", 0);
        s.avgA = o.optDouble("avgA", 0); s.reason = o.optString("reason"); s.plugAt = o.optLong("plugAt");
        s.peakKw = o.optDouble("peakKw", 0); s.startV = o.optDouble("startV", 0); s.endV = o.optDouble("endV", 0);
        s.setA = o.optInt("setA"); s.kwhDay = o.optDouble("kwhDay", 0); s.kwhNight = o.optDouble("kwhNight", 0);
        s.pDay = o.optDouble("pDay", 0); s.pNight = o.optDouble("pNight", 0); s.source = o.optString("source");
        s.kwhUnknown = o.optDouble("kwhUnknown", Math.max(0, s.kwh - s.kwhDay - s.kwhNight));
        s.costKnown = o.optDouble("costKnown", Double.NaN);
        s.observedFrom = o.optLong("observedFrom"); s.observedTo = o.optLong("observedTo"); s.gapMs = o.optLong("gapMs");
        s.interruptions = o.optInt("interruptions");
        if (o.optJSONObject("daily") != null) {
            try { s.daily = new JSONObject(o.optJSONObject("daily").toString()); }
            catch (org.json.JSONException e) { Log.e("ChargeWatch", "Invalid daily totals", e); }
        }
        s.startKnown = o.optBoolean("startKnown"); s.endKnown = o.optBoolean("endKnown"); s.coverageNote = o.optString("coverageNote"); return s;
    }
    private static JSONObject candleJson(Candle k) {
        JSONObject o = new JSONObject();
        try {
            o.put("t", k.t); o.put("vo", k.vo); o.put("vh", k.vh); o.put("vl", k.vl); o.put("vc", k.vc);
            o.put("ao", k.ao); o.put("ah", k.ah); o.put("al", k.al); o.put("ac", k.ac);
            o.put("hasV", k.hasV); o.put("hasA", k.hasA); o.put("n", k.n);
            putFinite(o, "kwMin", k.kwMin); putFinite(o, "kwMax", k.kwMax); putFinite(o, "kwLast", k.kwLast);
            putFinite(o, "tempMin", k.tempMin); putFinite(o, "tempMax", k.tempMax); putFinite(o, "tempLast", k.tempLast);
            putFinite(o, "energyLast", k.energyLast); putFinite(o, "setAmpsLast", k.setAmpsLast);
            o.put("state", k.state); o.put("firstAt", k.firstAt); o.put("lastAt", k.lastAt);
        } catch (Exception e) { Log.e("ChargeWatch", "Candle encoding failed", e); }
        return o;
    }
    private static Candle candleFrom(JSONObject o) {
        Candle k = new Candle(); k.t = o.optLong("t");
        k.vo=(float)o.optDouble("vo",0); k.vh=(float)o.optDouble("vh",0); k.vl=(float)o.optDouble("vl",0); k.vc=(float)o.optDouble("vc",0);
        k.ao=(float)o.optDouble("ao",0); k.ah=(float)o.optDouble("ah",0); k.al=(float)o.optDouble("al",0); k.ac=(float)o.optDouble("ac",0);
        k.hasV=o.optBoolean("hasV"); k.hasA=o.optBoolean("hasA"); k.n=o.optInt("n");
        k.kwMin=o.optDouble("kwMin",Double.NaN); k.kwMax=o.optDouble("kwMax",Double.NaN); k.kwLast=o.optDouble("kwLast",Double.NaN);
        k.tempMin=o.optDouble("tempMin",Double.NaN); k.tempMax=o.optDouble("tempMax",Double.NaN); k.tempLast=o.optDouble("tempLast",Double.NaN);
        k.energyLast=o.optDouble("energyLast",Double.NaN); k.setAmpsLast=o.optDouble("setAmpsLast",Double.NaN);
        k.state=o.optString("state"); k.firstAt=o.optLong("firstAt"); k.lastAt=o.optLong("lastAt"); return k;
    }
    private static void persistCandle(Candle k) { if (store != null && k != null) store.put("candle", String.valueOf(k.t), k.t, candleJson(k)); }
    private static JSONObject eventJson(Event e) {
        JSONObject o = new JSONObject();
        try { o.put("t",e.t); o.put("k",e.kind); o.put("title",e.title); o.put("text",e.text); o.put("snap",e.snap); o.put("ctx",e.ctx); }
        catch (Exception ex) { Log.e("ChargeWatch", "Event encoding failed", ex); } return o;
    }
    private static Event eventFrom(JSONObject o) {
        Event e = new Event(); e.t=o.optLong("t"); e.kind=o.optString("k"); e.title=o.optString("title");
        e.text=o.optString("text"); e.snap=o.optString("snap"); e.ctx=o.optString("ctx"); return e;
    }

    static void seedDemo() {
        synchronized (L) {
            demoMode = true; demoCandles.clear(); demoSessions.clear(); demoEvents.clear();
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
                demoCandles.put(t, k);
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
                demoSessions.add(s);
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
                    demoEvents.add(e);
                }
            } catch (Exception e) { Log.e("ChargeWatch", "Demo generation failed", e); }
        }
    }

}

package com.chargewatch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Exchange-style candlestick chart: selectable timeframe (1 min ... 4 h), drag to scroll through the history,
 * pinch to zoom, tap for O/H/L/C, double tap to show everything. Two charts can share one time window (peer).
 * Data comes as 1-minute base candles and is aggregated to the chosen timeframe here.
 */
final class CandleChart extends View {
    static final int UP = 0xFF64D9B3, DOWN = 0xFFFF7382, GRID = 0xFF263846, TEXT = 0xFF9AAEBE, BG = 0xFF101821;

    enum Metric { VOLTAGE, CURRENT, POWER, TEMPERATURE }
    private final Metric metric;
    private boolean lineMode, overview;
    void setOverview(boolean value) { overview = value; if (value) setBackgroundColor(0x00000000); invalidate(); }
    private long relativeTo;
    void setRelativeTime(long origin) { relativeTo = origin; }
    private List<org.json.JSONObject> gaps = new ArrayList<>();
    private final float d;
    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTag = new Paint(Paint.ANTI_ALIAS_FLAG);

    private List<History.Candle> base = new ArrayList<>();
    private List<History.Candle> agg = new ArrayList<>();
    private List<History.Event> marks = new ArrayList<>();
    private long tf = 5 * 60000L;
    private long viewFrom, viewTo;
    private boolean follow = true;
    private long now = System.currentTimeMillis();
    private boolean interactive = true;
    private CandleChart peer;
    private long selT = Long.MIN_VALUE;

    // layout of the last draw
    private float plotL, plotT, plotR, plotB, slotW;
    private long alignedFrom;
    private int slots;
    private double yMin, yMax;

    // gestures
    private final ScaleGestureDetector scaler;
    private final GestureDetector doubleTap;
    private final float slop;
    private float lastX, downX;
    private boolean panning, scaledNow;
    private Runnable onWindowChanged;

    CandleChart(Context c, boolean voltage) {
        this(c, voltage ? Metric.VOLTAGE : Metric.CURRENT);
    }

    CandleChart(Context c, Metric metric) {
        super(c);
        this.metric = metric;
        this.d = c.getResources().getDisplayMetrics().density;
        this.slop = ViewConfiguration.get(c).getScaledTouchSlop();
        pText.setTextSize(10.5f * d);
        pText.setColor(TEXT);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeWidth(1f * d);
        pFill.setStyle(Paint.Style.FILL);
        pTag.setStyle(Paint.Style.FILL);
        setBackgroundColor(BG);
        viewTo = now + tf;
        viewFrom = viewTo - 6 * 3600000L;
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector s) { scaledNow = true; return true; }
            @Override public boolean onScale(ScaleGestureDetector s) {
                float f = s.getScaleFactor();
                if (f <= 0) return true;
                zoomAround(s.getFocusX(), 1f / f);
                return true;
            }
        });
        doubleTap = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) { showAll(); return true; }
        });
    }

    // ------------------------------------------------------------------ configuration

    void setLineMode(boolean on) { lineMode = on; invalidate(); }
    void setGaps(List<org.json.JSONObject> intervals) { gaps = intervals; invalidate(); }
    void setInteractive(boolean on) { interactive = on; }
    void setPeer(CandleChart p) { peer = p; }
    void setOnWindowChanged(Runnable r) { onWindowChanged = r; }
    long timeframe() { return tf; }
    long span() { return viewTo - viewFrom; }
    long from() { return viewFrom; }
    long to() { return viewTo; }
    boolean isFollowing() { return follow; }

    /** Feeds fresh 1-minute candles; a following window slides with the clock. */
    void setBase(List<History.Candle> baseCandles, List<History.Event> events, long nowMs) {
        base = baseCandles;
        marks = events;
        now = nowMs;
        reaggregate();
        if (follow) {
            long span = viewTo - viewFrom;
            viewTo = now + tf;
            viewFrom = viewTo - span;
        }
        invalidate();
    }

    void setTimeframe(long newTf) {
        tf = newTf;
        reaggregate();
        invalidate();
    }

    /** Follows "now" and shows the last spanMs. */
    void showRange(long spanMs) {
        follow = true;
        viewTo = now + tf;
        viewFrom = viewTo - spanMs;
        windowChanged(false);
    }

    /** A fixed window, e.g. last night. */
    void showWindow(long from, long to) {
        follow = false;
        viewFrom = from;
        viewTo = to;
        windowChanged(false);
    }

    /** Whole stored history. */
    void showAll() {
        long start = base.isEmpty() ? now - 6 * 3600000L : base.get(0).t;
        follow = true;
        viewTo = now + tf;
        viewFrom = Math.min(start, now - 30 * 60000L) - tf;
        windowChanged(true);
    }

    /** Window pushed by the other chart. */
    void applyWindow(long from, long to, boolean following) {
        viewFrom = from;
        viewTo = to;
        follow = following;
        invalidate();
    }

    private void windowChanged(boolean notifyOwner) {
        invalidate();
        if (peer != null) peer.applyWindow(viewFrom, viewTo, follow);
        if (notifyOwner && onWindowChanged != null) onWindowChanged.run();
    }

    private void reaggregate() {
        agg = new ArrayList<>();
        History.Candle acc = null;
        for (History.Candle k : base) {
            long b = k.t - k.t % tf;
            if (acc == null || acc.t != b) {
                acc = new History.Candle();
                acc.t = b;
                agg.add(acc);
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
            if (Double.isFinite(k.kwLast)) {
                acc.kwMin = Double.isFinite(acc.kwMin) ? Math.min(acc.kwMin, k.kwMin) : k.kwMin;
                acc.kwMax = Double.isFinite(acc.kwMax) ? Math.max(acc.kwMax, k.kwMax) : k.kwMax;
                acc.kwLast = k.kwLast;
            }
            if (Double.isFinite(k.tempLast)) {
                acc.tempMin = Double.isFinite(acc.tempMin) ? Math.min(acc.tempMin, k.tempMin) : k.tempMin;
                acc.tempMax = Double.isFinite(acc.tempMax) ? Math.max(acc.tempMax, k.tempMax) : k.tempMax;
                acc.tempLast = k.tempLast;
            }
        }
    }

    private float lo(History.Candle k) {
        switch (metric) {
            case VOLTAGE: return k.vl;
            case POWER: return (float) k.kwMin;
            case TEMPERATURE: return (float) k.tempMin;
            default: return k.al;
        }
    }
    private float hi(History.Candle k) {
        switch (metric) {
            case VOLTAGE: return k.vh;
            case POWER: return (float) k.kwMax;
            case TEMPERATURE: return (float) k.tempMax;
            default: return k.ah;
        }
    }
    private float op(History.Candle k) {
        return metric == Metric.VOLTAGE ? k.vo : metric == Metric.CURRENT ? k.ao : cl(k);
    }
    private float cl(History.Candle k) {
        switch (metric) {
            case VOLTAGE: return k.vc;
            case POWER: return (float) k.kwLast;
            case TEMPERATURE: return (float) k.tempLast;
            default: return k.ac;
        }
    }
    private boolean has(History.Candle k) {
        switch (metric) {
            case VOLTAGE: return k.hasV;
            case POWER: return Double.isFinite(k.kwLast);
            case TEMPERATURE: return Double.isFinite(k.tempLast);
            default: return k.hasA;
        }
    }

    private float y(double v) {
        return (float) (plotB - (v - yMin) / (yMax - yMin) * (plotB - plotT));
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (overview) { drawOverview(c, w, h); return; }
        boolean compact = !interactive;
        plotL = 6 * d;
        plotR = w - 50 * d;
        plotT = 8 * d;
        plotB = h - 20 * d;

        alignedFrom = viewFrom - Math.floorMod(viewFrom, tf);
        slots = (int) Math.max(1, (viewTo - alignedFrom + tf - 1) / tf);
        slotW = (plotR - plotL) / slots;

        // value range of what is visible
        boolean any = false;
        double mn = 1e9, mx = -1e9;
        for (History.Candle k : agg) {
            if (!has(k) || k.t < alignedFrom - tf || k.t > viewTo) continue;
            any = true;
            mn = Math.min(mn, lo(k));
            mx = Math.max(mx, hi(k));
        }
        if (!any) {
            pText.setTextAlign(Paint.Align.CENTER);
            c.drawText("Нет данных за этот период", w / 2f, h / 2f, pText);
            pText.setTextAlign(Paint.Align.LEFT);
            return;
        }
        double minSpan = metric == Metric.VOLTAGE ? 6 : metric == Metric.POWER ? 1 : 4;
        boolean zeroFloor = metric == Metric.CURRENT || metric == Metric.POWER;
        boolean nonNegative = mn >= 0;
        if (mx - mn < minSpan) {
            double mid = (mx + mn) / 2;
            mn = mid - minSpan / 2;
            mx = mid + minSpan / 2;
            if (zeroFloor && nonNegative && mn < 0) { mx -= mn; mn = 0; } // current is never negative
        }
        double pad = (mx - mn) * 0.08;
        yMin = mn - pad;
        yMax = mx + pad;
        if (zeroFloor && nonNegative) yMin = 0;

        // grid + price labels on the right
        pLine.setColor(GRID);
        pLine.setPathEffect(null);
        int rows = compact ? 2 : 4;
        for (int i = 0; i <= rows; i++) {
            double v = yMin + (yMax - yMin) * i / rows;
            float yy = y(v);
            c.drawLine(plotL, yy, plotR, yy, pLine);
            c.drawText(String.format(Locale.US, "%.1f", v), plotR + 4 * d, yy + 4 * d, pText);
        }

        // time labels
        long span = viewTo - viewFrom;
        String fmt = tf >= 24L * 3600000 ? "dd.MM" : span > 30L * 3600000 ? "dd.MM HH:mm" : "HH:mm";
        SimpleDateFormat tfmt = new SimpleDateFormat(fmt, Locale.getDefault());
        int ticks = compact ? 3 : fmt.length() > 5 ? 2 : 4; // date + time labels are wide: fewer of them
        for (int i = 0; i <= ticks; i++) {
            long t = viewFrom + span * i / ticks;
            float x = plotL + (plotR - plotL) * i / ticks;
            pText.setTextAlign(i == 0 ? Paint.Align.LEFT : i == ticks ? Paint.Align.RIGHT : Paint.Align.CENTER);
            long minute = Math.max(0, (t - relativeTo) / 60000);
            String label = relativeTo > 0 ? (minute >= 60 ? minute / 60 + "ч " + minute % 60 + "м" : minute + "м")
                    : tfmt.format(new Date(t));
            c.drawText(label, x, h - 5 * d, pText);
            pLine.setColor(GRID);
            c.drawLine(x, plotT, x, plotB, pLine);
        }
        pText.setTextAlign(Paint.Align.LEFT);

        // midnight separators for multi-day windows
        if (relativeTo == 0 && span > 20L * 3600000) {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.setTimeInMillis(viewFrom);
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0);
            cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0);
            pLine.setColor(0xFF33414F);
            for (int n = 0; n < 40; n++) {
                cal.add(java.util.Calendar.DAY_OF_YEAR, 1);
                long t = cal.getTimeInMillis();
                if (t >= viewTo) break;
                float x = plotL + (plotR - plotL) * (t - viewFrom) / span;
                c.drawLine(x, plotT, x, plotB, pLine);
            }
        }

        c.save();
        c.clipRect(plotL, plotT, plotR, plotB);
        for (org.json.JSONObject gap : gaps) {
            long from = gap.optLong("from"), to = gap.optLong("to");
            if (to <= viewFrom || from >= viewTo) continue;
            float gl = plotL + (plotR - plotL) * (from - viewFrom) / span;
            float gr = plotL + (plotR - plotL) * (to - viewFrom) / span;
            pFill.setColor(0x33F0BA75);
            c.drawRect(gl, plotT, Math.max(gl + d, gr), plotB, pFill);
        }
        if (lineMode) {
            History.Candle previous = null;
            pLine.setColor(0xFF86DDF4); pLine.setStrokeWidth(1.7f * d);
            for (History.Candle k : base) {
                if (!has(k) || k.t < viewFrom - 60000 || k.t > viewTo) continue;
                float x = plotL + (plotR - plotL) * (k.t - viewFrom) / span;
                if (previous != null && k.t - previous.t == History.BUCKET && !crossesGap(previous, k)) {
                    float oldX = plotL + (plotR - plotL) * (previous.t - viewFrom) / span;
                    c.drawLine(oldX, y(cl(previous)), x, y(cl(k)), pLine);
                } else c.drawPoint(x, y(cl(k)), pLine);
                previous = k;
            }
        }
        // candles
        float body = Math.max(1f, slotW * 0.72f);
        float wick = Math.max(1f, Math.min(1.4f * d, body));
        if (!lineMode) for (History.Candle k : agg) {
            if (!has(k) || k.t < alignedFrom - tf || k.t > viewTo) continue;
            int i = (int) ((k.t - alignedFrom) / tf);
            float cx = plotL + slotW * (i + 0.5f);
            if (cx < plotL - body || cx > plotR + body) continue;
            boolean up = cl(k) >= op(k);
            int col = up ? UP : DOWN;
            pLine.setColor(col);
            pLine.setStrokeWidth(wick);
            c.drawLine(cx, y(hi(k)), cx, y(lo(k)), pLine);
            pFill.setColor(col);
            float yo = y(op(k)), yc = y(cl(k));
            float top = Math.min(yo, yc), bot = Math.max(yo, yc);
            if (bot - top < 1.2f * d) { top -= 0.6f * d; bot += 0.6f * d; }
            if (body > 1.5f) c.drawRect(cx - body / 2, top, cx + body / 2, bot, pFill);
        }
        pLine.setStrokeWidth(1f * d);
        c.restore();

        // event markers along the bottom
        for (History.Event e : marks) {
            if (e.t < viewFrom || e.t >= viewTo) continue;
            float cx = plotL + (plotR - plotL) * (e.t - viewFrom) / span;
            pFill.setColor("alert".equals(e.kind) ? DOWN : 0xFF5B8DEF);
            if ("cmd".equals(e.kind)) pFill.setColor(0xFFF0BA75);
            Path tri = new Path();
            tri.moveTo(cx, plotB - 9 * d);
            tri.lineTo(cx - 4 * d, plotB - 1 * d);
            tri.lineTo(cx + 4 * d, plotB - 1 * d);
            tri.close();
            c.drawPath(tri, pFill);
        }

        // last value tag
        History.Candle last = null;
        for (History.Candle k : agg) if (has(k) && k.t <= viewTo) last = k;
        if (last != null) {
            boolean up = cl(last) >= op(last);
            float ly = y(cl(last));
            pLine.setColor(up ? UP : DOWN);
            pLine.setPathEffect(new DashPathEffect(new float[]{4 * d, 3 * d}, 0));
            c.drawLine(plotL, ly, plotR, ly, pLine);
            pLine.setPathEffect(null);
            pTag.setColor(up ? UP : DOWN);
            String s = String.format(Locale.US, "%.1f", cl(last));
            float tw = pText.measureText(s);
            RectF r = new RectF(plotR + 1 * d, ly - 8 * d, plotR + tw + 9 * d, ly + 8 * d);
            c.drawRoundRect(r, 3 * d, 3 * d, pTag);
            int old = pText.getColor();
            pText.setColor(0xFFFFFFFF);
            c.drawText(s, plotR + 5 * d, ly + 4 * d, pText);
            pText.setColor(old);
        }

        // crosshair + readout
        if (!compact && selT != Long.MIN_VALUE && selT >= alignedFrom - tf && selT < viewTo) {
            float cx = plotL + slotW * ((selT - alignedFrom) / tf + 0.5f);
            pLine.setColor(0xFF8B98A5);
            pLine.setPathEffect(new DashPathEffect(new float[]{3 * d, 3 * d}, 0));
            c.drawLine(cx, plotT, cx, plotB, pLine);
            pLine.setPathEffect(null);
            History.Candle k = null;
            for (History.Candle q : agg) if (q.t == selT) { k = q; break; }
            String head = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(selT))
                    + (tf >= 3600000L ? "  (" + tfLabel(tf) + ")" : "");
            String body2 = "нет данных";
            if (k != null && has(k)) {
                body2 = metric == Metric.VOLTAGE || metric == Metric.CURRENT
                    ? String.format(Locale.US, "O %.1f  H %.1f  L %.1f  C %.1f", op(k), hi(k), lo(k), cl(k))
                    : String.format(Locale.US, "Мин %.1f  макс %.1f  посл. %.1f", lo(k), hi(k), cl(k));
            }
            float tw = Math.max(pText.measureText(head), pText.measureText(body2)) + 12 * d;
            float bx = Math.min(Math.max(cx - tw / 2, plotL), plotR - tw);
            pTag.setColor(0xEE1E2733);
            c.drawRoundRect(new RectF(bx, plotT, bx + tw, plotT + 36 * d), 6 * d, 6 * d, pTag);
            int old = pText.getColor();
            pText.setColor(0xFFE6EDF3);
            c.drawText(head, bx + 6 * d, plotT + 14 * d, pText);
            c.drawText(body2, bx + 6 * d, plotT + 29 * d, pText);
            pText.setColor(old);
        }
    }

    private void drawOverview(Canvas canvas, int width, int height) {
        float inset = 2 * d, top = 5 * d, bottom = height - 5 * d;
        long span = Math.max(1, viewTo - viewFrom);
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        int count = 0;
        for (History.Candle sample : base) {
            if (!has(sample) || sample.t < viewFrom || sample.t > viewTo) continue;
            lo = Math.min(lo, cl(sample)); hi = Math.max(hi, cl(sample)); count++;
        }
        pLine.setColor(0xFF253246); pLine.setStrokeWidth(d);
        for (int i = 0; i < 3; i++) {
            float y = top + (bottom - top) * i / 2f;
            canvas.drawLine(inset, y, width - inset, y, pLine);
        }
        if (count < 2) {
            pText.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("Пока мало данных", width / 2f, height / 2f + 4 * d, pText);
            pText.setTextAlign(Paint.Align.LEFT);
            return;
        }
        double mid = (lo + hi) / 2, radius = Math.max(2, (hi - lo) * .59);
        Path trace = new Path();
        Path area = new Path();
        History.Candle previous = null;
        float lastX = 0, lastY = 0;
        for (History.Candle sample : base) {
            if (!has(sample) || sample.t < viewFrom || sample.t > viewTo) continue;
            float x = inset + (width - 2 * inset) * (sample.t - viewFrom) / span;
            float y = bottom - (float)((cl(sample) - mid + radius) / (2 * radius)) * (bottom - top);
            boolean split = previous == null || sample.t - previous.t != History.BUCKET || crossesGap(previous, sample);
            if (split) {
                if (previous != null) { area.lineTo(lastX, bottom); area.close(); }
                trace.moveTo(x, y);
                area.moveTo(x, bottom);
            } else trace.lineTo(x, y);
            area.lineTo(x, y);
            previous = sample; lastX = x; lastY = y;
        }
        area.lineTo(lastX, bottom); area.close();
        pFill.setShader(new android.graphics.LinearGradient(0, top, 0, bottom,
                0x449BC5FF, 0x009BC5FF, android.graphics.Shader.TileMode.CLAMP));
        canvas.drawPath(area, pFill);
        pFill.setShader(null);
        pLine.setColor(0xFF9BC5FF); pLine.setStrokeWidth(1.5f * d);
        canvas.drawPath(trace, pLine);
        pFill.setColor(0xFFE2EDFF);
        canvas.drawCircle(lastX, lastY, 2.4f * d, pFill);
    }

    private boolean crossesGap(History.Candle a, History.Candle b) {
        long from = a.lastAt > 0 ? a.lastAt : a.t;
        long to = b.lastAt > 0 ? b.lastAt : b.t;
        for (org.json.JSONObject gap : gaps) {
            if (gap.optLong("from") < to && gap.optLong("to") > from) return true;
        }
        return false;
    }

    static String tfLabel(long tf) {
        if (tf >= 24L * 3600000) return (tf / (24L * 3600000)) + "д";
        if (tf >= 3600000) return (tf / 3600000) + "ч";
        return (tf / 60000) + "м";
    }

    // ------------------------------------------------------------------ gestures

    private void clampWindow() {
        long span = viewTo - viewFrom;
        long dataStart = base.isEmpty() ? now - span : base.get(0).t;
        long maxSpan = Math.max(30 * 60000L, (now - dataStart) * 5 / 4 + 30 * 60000L);
        long minSpan = Math.max(6 * tf, 10 * 60000L);
        if (span > maxSpan) span = maxSpan;
        if (span < minSpan) span = minSpan;
        long maxTo = now + tf + span / 10;
        long minFrom = dataStart - span / 10;
        if (viewTo > maxTo) viewTo = maxTo;
        viewFrom = viewTo - span;
        if (viewFrom < minFrom) { viewFrom = minFrom; viewTo = viewFrom + span; }
        follow = viewTo >= now;
    }

    private void zoomAround(float focusX, float spanFactor) {
        long span = viewTo - viewFrom;
        float frac = Math.max(0f, Math.min(1f, (focusX - plotL) / Math.max(1f, plotR - plotL)));
        long focusT = viewFrom + (long) (frac * span);
        long newSpan = (long) (span * spanFactor);
        viewFrom = focusT - (long) (frac * newSpan);
        viewTo = viewFrom + newSpan;
        clampWindow();
        windowChanged(true);
    }

    private void pan(float dx) {
        long span = viewTo - viewFrom;
        long shift = (long) (-dx / Math.max(1f, plotR - plotL) * span);
        viewFrom += shift;
        viewTo += shift;
        clampWindow();
        windowChanged(true);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!interactive) return false;
        scaler.onTouchEvent(e);
        doubleTap.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                lastX = downX = e.getX();
                panning = false;
                scaledNow = false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                lastX = e.getX();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                lastX = e.getX(e.getActionIndex() == 0 ? 1 : 0);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scaler.isInProgress() && e.getPointerCount() == 1) {
                    if (panning || Math.abs(e.getX() - downX) > slop) {
                        panning = true;
                        pan(e.getX() - lastX);
                    }
                    lastX = e.getX();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!panning && !scaledNow && slotW > 0) {
                    long t = alignedFrom + (long) ((e.getX() - plotL) / slotW) * tf;
                    selT = (t == selT || e.getX() < plotL || e.getX() > plotR) ? Long.MIN_VALUE : t;
                    invalidate();
                }
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }
}

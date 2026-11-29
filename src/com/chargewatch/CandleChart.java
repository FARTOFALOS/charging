package com.chargewatch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Exchange-style candlestick chart (5-minute candles) with a price scale, last-value tag, crosshair and event markers. */
final class CandleChart extends View {
    static final int UP = 0xFF2EBD85, DOWN = 0xFFF6465D, GRID = 0xFF222B36, TEXT = 0xFF8B98A5, BG = 0xFF111820;

    private final boolean voltage;
    private final String unit;
    private final float d;
    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTag = new Paint(Paint.ANTI_ALIAS_FLAG);

    private List<History.Candle> data = new ArrayList<>();
    private List<History.Event> marks = new ArrayList<>();
    private long from, to;
    private int sel = -1;

    // layout of the last draw
    private float plotL, plotT, plotR, plotB, slotW;
    private int slots;
    private double yMin, yMax;

    CandleChart(Context c, boolean voltage) {
        super(c);
        this.voltage = voltage;
        this.unit = voltage ? "В" : "А";
        this.d = c.getResources().getDisplayMetrics().density;
        pText.setTextSize(10.5f * d);
        pText.setColor(TEXT);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeWidth(1f * d);
        pFill.setStyle(Paint.Style.FILL);
        pTag.setStyle(Paint.Style.FILL);
        setBackgroundColor(BG);
    }

    void setData(List<History.Candle> list, List<History.Event> events, long from, long to) {
        this.data = list;
        this.marks = events;
        this.from = from - from % History.BUCKET;
        this.to = to - to % History.BUCKET + History.BUCKET;
        invalidate();
    }

    private float lo(History.Candle k) { return voltage ? k.vl : k.al; }
    private float hi(History.Candle k) { return voltage ? k.vh : k.ah; }
    private float op(History.Candle k) { return voltage ? k.vo : k.ao; }
    private float cl(History.Candle k) { return voltage ? k.vc : k.ac; }
    private boolean has(History.Candle k) { return voltage ? k.hasV : k.hasA; }

    private float y(double v) {
        return (float) (plotB - (v - yMin) / (yMax - yMin) * (plotB - plotT));
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        plotL = 6 * d;
        plotR = w - 50 * d;
        plotT = 8 * d;
        plotB = h - 20 * d;

        slots = (int) Math.max(1, (to - from) / History.BUCKET);
        slotW = (plotR - plotL) / slots;

        // value range
        boolean any = false;
        double mn = 1e9, mx = -1e9;
        for (History.Candle k : data) {
            if (!has(k)) continue;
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
        double minSpan = voltage ? 6 : 4;
        if (mx - mn < minSpan) { double mid = (mx + mn) / 2; mn = mid - minSpan / 2; mx = mid + minSpan / 2; }
        double pad = (mx - mn) * 0.08;
        yMin = mn - pad;
        yMax = mx + pad;
        if (!voltage && mn >= 0) yMin = 0; // current is never negative: start the scale at zero

        // grid + price labels on the right
        pLine.setColor(GRID);
        pLine.setPathEffect(null);
        int rows = 4;
        for (int i = 0; i <= rows; i++) {
            double v = yMin + (yMax - yMin) * i / rows;
            float yy = y(v);
            c.drawLine(plotL, yy, plotR, yy, pLine);
            c.drawText(fmt(v), plotR + 4 * d, yy + 4 * d, pText);
        }

        // time labels
        SimpleDateFormat tf = new SimpleDateFormat((to - from) > 26L * 3600 * 1000 ? "dd.MM HH:mm" : "HH:mm", Locale.getDefault());
        int ticks = 4;
        for (int i = 0; i <= ticks; i++) {
            long t = from + (to - from) * i / ticks;
            float x = plotL + (plotR - plotL) * i / ticks;
            pText.setTextAlign(i == 0 ? Paint.Align.LEFT : i == ticks ? Paint.Align.RIGHT : Paint.Align.CENTER);
            c.drawText(tf.format(new Date(t)), x, h - 5 * d, pText);
            pLine.setColor(GRID);
            c.drawLine(x, plotT, x, plotB, pLine);
        }
        pText.setTextAlign(Paint.Align.LEFT);

        // candles
        float body = Math.max(1f * d, slotW * 0.72f);
        float wick = Math.max(1f, Math.min(1.4f * d, body));
        for (History.Candle k : data) {
            if (!has(k)) continue;
            int i = (int) ((k.t - from) / History.BUCKET);
            if (i < 0 || i >= slots) continue;
            float cx = plotL + slotW * (i + 0.5f);
            boolean up = cl(k) >= op(k);
            int col = up ? UP : DOWN;
            pLine.setColor(col);
            pLine.setStrokeWidth(wick);
            c.drawLine(cx, y(hi(k)), cx, y(lo(k)), pLine);
            pFill.setColor(col);
            float yo = y(op(k)), yc = y(cl(k));
            float top = Math.min(yo, yc), bot = Math.max(yo, yc);
            if (bot - top < 1.2f * d) { top -= 0.6f * d; bot += 0.6f * d; }
            c.drawRect(cx - body / 2, top, cx + body / 2, bot, pFill);
        }
        pLine.setStrokeWidth(1f * d);

        // event markers along the bottom
        for (History.Event e : marks) {
            if (e.t < from || e.t >= to) continue;
            int i = (int) ((e.t - from) / History.BUCKET);
            float cx = plotL + slotW * (i + 0.5f);
            pFill.setColor("alert".equals(e.kind) ? DOWN : 0xFF5B8DEF);
            Path tri = new Path();
            tri.moveTo(cx, plotB - 9 * d);
            tri.lineTo(cx - 4 * d, plotB - 1 * d);
            tri.lineTo(cx + 4 * d, plotB - 1 * d);
            tri.close();
            c.drawPath(tri, pFill);
        }

        // last value tag
        History.Candle last = null;
        for (History.Candle k : data) if (has(k)) last = k;
        if (last != null) {
            boolean up = cl(last) >= op(last);
            float ly = y(cl(last));
            pLine.setColor(up ? UP : DOWN);
            pLine.setPathEffect(new DashPathEffect(new float[]{4 * d, 3 * d}, 0));
            c.drawLine(plotL, ly, plotR, ly, pLine);
            pLine.setPathEffect(null);
            pTag.setColor(up ? UP : DOWN);
            String s = fmt(cl(last));
            float tw = pText.measureText(s);
            RectF r = new RectF(plotR + 1 * d, ly - 8 * d, plotR + tw + 9 * d, ly + 8 * d);
            c.drawRoundRect(r, 3 * d, 3 * d, pTag);
            int old = pText.getColor();
            pText.setColor(0xFFFFFFFF);
            c.drawText(s, plotR + 5 * d, ly + 4 * d, pText);
            pText.setColor(old);
        }

        // crosshair + readout
        if (sel >= 0 && sel < slots) {
            float cx = plotL + slotW * (sel + 0.5f);
            pLine.setColor(0xFF8B98A5);
            pLine.setPathEffect(new DashPathEffect(new float[]{3 * d, 3 * d}, 0));
            c.drawLine(cx, plotT, cx, plotB, pLine);
            pLine.setPathEffect(null);
            long t = from + (long) sel * History.BUCKET;
            History.Candle k = null;
            for (History.Candle q : data) if (q.t == t) { k = q; break; }
            String head = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(t));
            String body2 = (k != null && has(k))
                    ? String.format(Locale.US, "O %s  H %s  L %s  C %s", fmt(op(k)), fmt(hi(k)), fmt(lo(k)), fmt(cl(k)))
                    : "нет данных";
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

    private String fmt(double v) {
        return voltage ? String.format(Locale.US, "%.1f", v) : String.format(Locale.US, "%.1f", v);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                getParent().requestDisallowInterceptTouchEvent(true);
                if (slotW > 0) {
                    int i = (int) ((e.getX() - plotL) / slotW);
                    sel = (i >= 0 && i < slots) ? i : -1;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    String unit() { return unit; }
}

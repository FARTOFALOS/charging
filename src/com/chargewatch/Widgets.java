package com.chargewatch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import java.util.Locale;

/** Small custom dashboard views: ring gauge, bar chart, sparkline. All drawn with Canvas, no resources. */
final class Widgets {
    private Widgets() { }

    static final int GRID = 0xFF222B36, TEXT = 0xFFE6EDF3, MUTED = 0xFF8B98A5;

    // ------------------------------------------------------------------ ring gauge

    static final class RingGauge extends View {
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float value, min, max = 1;
        private int color = 0xFF2EBD85;
        private String valueText = "—", unit = "", label = "";
        private int[] zoneColors;
        private float[] zoneEdges; // ascending values; zoneColors.length == zoneEdges.length + 1

        RingGauge(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            p.setStrokeCap(Paint.Cap.ROUND);
        }

        void set(float value, float min, float max, int color, String valueText, String unit, String label) {
            this.value = value; this.min = min; this.max = max; this.color = color;
            this.valueText = valueText; this.unit = unit; this.label = label;
            invalidate();
        }

        /** Optional coloured track segments, e.g. red / yellow / green / red for the grid voltage. */
        void setZones(float[] edges, int[] colors) { zoneEdges = edges; zoneColors = colors; }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float size = Math.min(w, h);
            float stroke = 11 * d;
            RectF r = new RectF((w - size) / 2 + stroke, (h - size) / 2 + stroke + 2 * d, (w + size) / 2 - stroke, (h + size) / 2 - stroke + 2 * d);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            // track
            if (zoneEdges == null) {
                p.setColor(GRID);
                c.drawArc(r, 135, 270, false, p);
            } else {
                float lo = min;
                for (int i = 0; i <= zoneEdges.length; i++) {
                    float hi = i < zoneEdges.length ? Math.min(zoneEdges[i], max) : max;
                    if (hi > lo) {
                        p.setColor((zoneColors[i] & 0x00FFFFFF) | 0x44000000);
                        float a0 = 135 + 270 * (lo - min) / (max - min);
                        c.drawArc(r, a0, 270 * (hi - lo) / (max - min), false, p);
                    }
                    lo = Math.max(lo, hi);
                }
            }
            // value
            float f = Math.max(0, Math.min(1, (value - min) / (max - min)));
            if (f > 0.003f) {
                p.setColor(color);
                c.drawArc(r, 135, 270 * f, false, p);
            }
            // marker for zoned gauges: a dot at the current position
            if (zoneEdges != null) {
                double ang = Math.toRadians(135 + 270 * f);
                float cx = (float) (r.centerX() + r.width() / 2 * Math.cos(ang));
                float cy = (float) (r.centerY() + r.height() / 2 * Math.sin(ang));
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy, 5.5f * d, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(TEXT);
            p.setFakeBoldText(true);
            p.setTextSize(28 * d);
            c.drawText(valueText, w / 2, h / 2 + 8 * d, p);
            p.setFakeBoldText(false);
            p.setColor(MUTED);
            p.setTextSize(12 * d);
            c.drawText(unit, w / 2, h / 2 + 26 * d, p);
            p.setTextSize(12 * d);
            c.drawText(label, w / 2, h - 6 * d, p);
        }
    }

    // ------------------------------------------------------------------ bar chart

    static final class BarChart extends View {
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private double[] values = new double[0];
        private String[] labels = new String[0];
        private int color = 0xFFF0B90B;
        private String unit = "";

        BarChart(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
        }

        void set(double[] values, String[] labels, int color, String unit) {
            this.values = values; this.labels = labels; this.color = color; this.unit = unit;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            int n = values.length;
            if (n == 0) return;
            double mx = 0;
            for (double v : values) mx = Math.max(mx, v);
            if (mx <= 0) {
                p.setColor(MUTED);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(12 * d);
                c.drawText("Пока нет завершённых сессий", w / 2, h / 2, p);
                return;
            }
            float top = 18 * d, bottom = h - 20 * d;
            float slot = w / n;
            float bw = Math.min(slot * 0.62f, 28 * d);
            p.setTextSize(10 * d);
            for (int i = 0; i < n; i++) {
                float cx = slot * (i + 0.5f);
                float bh = (float) (values[i] / mx * (bottom - top));
                p.setColor(GRID);
                c.drawRoundRect(new RectF(cx - bw / 2, top, cx + bw / 2, bottom), 4 * d, 4 * d, p);
                if (values[i] > 0) {
                    p.setColor(i == n - 1 ? 0xFF2EBD85 : color);
                    c.drawRoundRect(new RectF(cx - bw / 2, bottom - Math.max(bh, 3 * d), cx + bw / 2, bottom), 4 * d, 4 * d, p);
                    p.setColor(TEXT);
                    p.setTextAlign(Paint.Align.CENTER);
                    if (n <= 8) c.drawText(String.format(Locale.US, "%.1f", values[i]), cx, bottom - bh - 4 * d, p);
                }
                p.setColor(MUTED);
                p.setTextAlign(Paint.Align.CENTER);
                if (n <= 8 || i % 2 == (n - 1) % 2) c.drawText(i < labels.length ? labels[i] : "", cx, h - 5 * d, p);
            }
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(MUTED);
            c.drawText(String.format(Locale.US, "макс %.1f %s", mx, unit), 2 * d, 11 * d, p);
        }
    }

    // ------------------------------------------------------------------ sparkline

    static final class Sparkline extends View {
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private double[] data = new double[0];
        private int color = 0xFF5B8DEF;
        private String unit = "";

        Sparkline(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
        }

        void set(double[] data, int color, String unit) {
            this.data = data; this.color = color; this.unit = unit;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            int n = data.length;
            if (n < 2) {
                p.setColor(MUTED);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(12 * d);
                c.drawText("Накапливаю данные…", w / 2, h / 2, p);
                return;
            }
            double mn = 1e18, mx = -1e18;
            for (double v : data) { mn = Math.min(mn, v); mx = Math.max(mx, v); }
            if (mx - mn < 2) { double m = (mx + mn) / 2; mn = m - 1; mx = m + 1; }
            float top = 14 * d, bottom = h - 4 * d;
            Path line = new Path(), fill = new Path();
            for (int i = 0; i < n; i++) {
                float x = w * i / (n - 1);
                float y = (float) (bottom - (data[i] - mn) / (mx - mn) * (bottom - top));
                if (i == 0) { line.moveTo(x, y); fill.moveTo(x, bottom); fill.lineTo(x, y); }
                else { line.lineTo(x, y); fill.lineTo(x, y); }
            }
            fill.lineTo(w, bottom);
            fill.close();
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, top, 0, bottom, (color & 0x00FFFFFF) | 0x55000000, (color & 0x00FFFFFF) | 0x05000000, Shader.TileMode.CLAMP));
            c.drawPath(fill, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2 * d);
            p.setColor(color);
            c.drawPath(line, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(10 * d);
            p.setColor(MUTED);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(String.format(Locale.US, "%.1f %s", mx, unit), 2 * d, 10 * d, p);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(String.format(Locale.US, "%.1f %s", mn, unit), w - 2 * d, 10 * d, p);
        }
    }
}

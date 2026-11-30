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

    static final class NavIcon extends android.graphics.drawable.Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int type;
        NavIcon(int type, int size, int color) {
            this.type = type;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.65f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            setBounds(0, 0, size, size);
        }
        @Override public void setTint(int color) { paint.setColor(color); invalidateSelf(); }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        @Override public void draw(Canvas c) {
            c.save();
            c.translate(getBounds().left, getBounds().top);
            c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            if (type == 0) {
                Path bolt = new Path();
                bolt.moveTo(13, 2); bolt.lineTo(5, 13); bolt.lineTo(11, 13);
                bolt.lineTo(10, 22); bolt.lineTo(19, 10); bolt.lineTo(13, 10); bolt.close();
                c.drawPath(bolt, paint);
            } else if (type == 1) {
                c.drawCircle(12, 12, 8.5f, paint);
                c.drawLine(12, 7, 12, 12, paint); c.drawLine(12, 12, 15.8f, 14, paint);
            } else if (type == 2) {
                c.drawLine(4, 6, 20, 6, paint); c.drawLine(4, 12, 20, 12, paint); c.drawLine(4, 18, 20, 18, paint);
                c.drawCircle(9, 6, 2.1f, paint); c.drawCircle(15, 12, 2.1f, paint); c.drawCircle(8, 18, 2.1f, paint);
            } else if (type == 4) {
                Path p = new Path();
                p.moveTo(3, 17); p.cubicTo(6, 16, 7, 9, 10, 9); p.cubicTo(13, 9, 13, 14, 16, 14); p.cubicTo(19, 14, 19, 8, 21, 6);
                c.drawPath(p, paint);
            } else if (type == 5) {
                c.drawLine(4, 7, 20, 7, paint); c.drawLine(4, 12, 14, 12, paint); c.drawLine(4, 17, 17, 17, paint);
                c.drawCircle(19, 12, 1.5f, paint);
            } else if (type == 6) {
                c.drawRoundRect(new android.graphics.RectF(4, 10, 7.5f, 20), 1.75f, 1.75f, paint);
                c.drawRoundRect(new android.graphics.RectF(10.25f, 5, 13.75f, 20), 1.75f, 1.75f, paint);
                c.drawRoundRect(new android.graphics.RectF(16.5f, 12, 20, 20), 1.75f, 1.75f, paint);
            } else {
                c.drawCircle(5, 12, 1.15f, paint); c.drawCircle(12, 12, 1.15f, paint); c.drawCircle(19, 12, 1.15f, paint);
            }
            c.restore();
        }
    }

    /** Actual current fills the arc; the thin diamond marks the station's setting. */
    static final class EnergyDial extends View {
        private static final float START = 140f, SWEEP = 260f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final Path marker = new Path();
        private float density, measured, target, shown, phase;
        private int accent = 0xFF87B9FF;
        private boolean flowing;
        private android.animation.ValueAnimator reading, pulse;

        EnergyDial(Context context) {
            super(context);
            density = getResources().getDisplayMetrics().density;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void update(float value, float setpoint, int color, boolean active) {
            float next = Float.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0;
            target = setpoint;
            accent = color;
            boolean motion = active && android.animation.ValueAnimator.areAnimatorsEnabled();
            if (motion != flowing) {
                flowing = motion;
                if (flowing) {
                    pulse = android.animation.ValueAnimator.ofFloat(0, 1);
                    pulse.setInterpolator(new android.view.animation.LinearInterpolator());
                    pulse.setDuration(2200);
                    pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                    pulse.addUpdateListener(timer -> { phase = (float) timer.getAnimatedValue(); invalidate(); });
                    pulse.start();
                } else stopPulse();
            }
            if (Math.abs(next - measured) > .002f) {
                measured = next;
                if (reading != null) reading.cancel();
                if (motion) {
                    reading = android.animation.ValueAnimator.ofFloat(shown, measured);
                    reading.setDuration(460);
                    reading.addUpdateListener(timer -> { shown = (float) timer.getAnimatedValue(); invalidate(); });
                    reading.start();
                } else shown = measured;
            }
            invalidate();
        }

        private void stopPulse() {
            if (pulse != null) { pulse.cancel(); pulse = null; }
        }

        void stopAnimation() {
            stopPulse();
            flowing = false;
            if (reading != null) { reading.cancel(); reading = null; }
            shown = measured;
        }

        @Override protected void onDetachedFromWindow() { stopAnimation(); super.onDetachedFromWindow(); }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() * .53f;
            float r = Math.min(getWidth() * .46f, getHeight() * .45f);
            float d = density;
            if (r < 8 * d) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new android.graphics.RadialGradient(cx, cy, r * 1.30f,
                    new int[]{0x0010192B, 0x260D274A, 0x0010192B},
                    new float[]{0, .64f, 1}, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r * 1.30f, paint);
            paint.setShader(null);

            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i <= 52; i++) {
                float angle = (float) Math.toRadians(START + SWEEP * i / 52f);
                float cos = (float) Math.cos(angle), sin = (float) Math.sin(angle);
                boolean filled = i / 52f <= shown && shown > 0;
                paint.setColor(filled ? alpha(accent, i % 4 == 0 ? 204 : 128) : i % 4 == 0 ? 0xFF46586E : 0xFF243143);
                paint.setStrokeWidth((i % 4 == 0 ? 1.5f : .8f) * d);
                float foot = r - (i % 4 == 0 ? 7 : 3.5f) * d;
                canvas.drawLine(cx + cos * foot, cy + sin * foot, cx + cos * r, cy + sin * r, paint);
            }

            float inner = r - 15 * d;
            bounds.set(cx - inner, cy - inner, cx + inner, cy + inner);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3 * d);
            paint.setColor(0xFF1C2C40);
            canvas.drawArc(bounds, START, SWEEP, false, paint);
            if (shown > 0) {
                paint.setColor(alpha(accent, 38));
                paint.setStrokeWidth(11 * d);
                canvas.drawArc(bounds, START, SWEEP * shown, false, paint);
                paint.setColor(accent);
                paint.setStrokeWidth(3 * d);
                canvas.drawArc(bounds, START, SWEEP * shown, false, paint);
                if (flowing) {
                    float head = Math.max(0, Math.min(shown, phase * (shown + .16f) - .08f));
                    float tail = Math.max(0, head - .08f);
                    paint.setColor(alpha(0xFFE5FBFF, (int)(180 * Math.sin(phase * Math.PI))));
                    canvas.drawArc(bounds, START + SWEEP * tail, SWEEP * (head - tail), false, paint);
                }
            }
            if (Float.isFinite(target) && target >= 0) {
                float angle = (float) Math.toRadians(START + SWEEP * Math.min(1, target));
                float x = cx + (float) Math.cos(angle) * (r + 3 * d);
                float y = cy + (float) Math.sin(angle) * (r + 3 * d);
                marker.reset();
                marker.moveTo(x, y - 3 * d); marker.lineTo(x + 3 * d, y);
                marker.lineTo(x, y + 3 * d); marker.lineTo(x - 3 * d, y); marker.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFE7EFFB);
                canvas.drawPath(marker, paint);
            }
        }

        private int alpha(int color, int alpha) { return (color & 0xffffff) | (alpha << 24); }
    }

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

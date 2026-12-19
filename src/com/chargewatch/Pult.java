package com.chargewatch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Views of the redesigned "Пульт" screen: the live instrument panel and the history chart. */
final class Pult {
    private Pult() {}

    static final int CYAN = 0xFF62E6FF, VIOLET = 0xFFB9A2FF, WHITE = 0xFFE2E8F2, AMBER = 0xFFFFC46B,
            ROSE = 0xFFFF7A9A, ORANGE = 0xFFFFB36B, GREYC = 0xFF78828F, MUTED = 0xFF8F9AAC, TEXT = 0xFFF2F5FA;

    static int alpha(int color, float a) { return (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24) | (color & 0xFFFFFF); }

    interface OnPick { void pick(int index); }
    interface OnHold { void hold(); }

    // ------------------------------------------------------------------ background light

    /** Near-black background lit by three soft pools of light. The top pool follows the charging state,
     *  so the screen itself hints at what is happening; the others carry the current and voltage colours. */
    static final class Glow extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int state = 0xFF4E7BFF;
        void setState(int color) { if (color != state) { state = color; invalidateSelf(); } }

        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float W = b.width(), H = b.height();
            c.drawColor(0xFF05060A);
            pool(c, W * .18f, H * .07f, W * .75f, alpha(state, .26f));
            pool(c, W * .95f, H * .52f, W * .70f, alpha(VIOLET, .13f));
            pool(c, W * .15f, H * .98f, W * .65f, alpha(0xFF2F6BFF, .14f));
        }
        private void pool(Canvas c, float x, float y, float r, int color) {
            p.setShader(new android.graphics.RadialGradient(x, y, r, new int[]{color, alpha(color, ((color >>> 24) / 255f) * .35f), 0},
                    new float[]{0, .45f, 1}, Shader.TileMode.CLAMP));
            c.drawCircle(x, y, r, p);
            p.setShader(null);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    // ------------------------------------------------------------------ live panel ("Микс В")

    /** Three instruments: current as rising sine threads, voltage as dashed lines with a 10 s spread band,
     *  power as hatching with a scan line. The level is the value; motion speed follows the value. */
    static final class NowPanel extends View {
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final double[] histV = new double[10];
        private int histN, histPos;
        private double amps = Double.NaN, set = Double.NaN, maxA = 32, volts = Double.NaN, kw = Double.NaN, lowV = 207, highV = 245;
        private boolean fresh, lost, lowCurrent;
        private String lostText = "";
        private float phaseI, phaseV, scanP;
        private long lastFrame;
        private final float[] colLeft = new float[3], colRight = new float[3];
        private OnPick pick;
        /** Holding the kW figure this long opens «Постоянная мощность» (the owner's gesture, 18.12.2026). */
        static final long HOLD_MS = 2000;
        private OnHold hold;
        private float downX, downY;
        private long holdStart;
        private boolean held;
        private double targetKw = Double.NaN;
        private boolean targetActive;
        private final Runnable holdDone = new Runnable() {
            @Override public void run() {
                if (holdStart == 0) return;
                holdStart = 0; held = true;
                invalidate();
                if (hold != null) hold.hold();
            }
        };

        NowPanel(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            setClickable(true);
        }

        void setOnPick(OnPick listener) { pick = listener; }

        void setOnHold(OnHold listener) { hold = listener; setLongClickable(listener != null); }

        /** Target of «Постоянная мощность» on the kW instrument (NaN: none); dim while it is not regulating. */
        void setTarget(double kw, boolean active) {
            if (Double.compare(kw, targetKw) == 0 && active == targetActive) return;
            targetKw = kw; targetActive = active;
            invalidate();
        }

        void update(double amps, double set, double maxA, double volts, double lowV, double highV, double kw,
                    boolean fresh, boolean lost, String lostText, double lowThreshold) {
            this.amps = amps; this.set = set; this.maxA = maxA > 0 ? maxA : 32; this.volts = volts; this.kw = kw;
            this.lowV = lowV > 0 ? lowV : 207; this.highV = highV > 0 ? highV : 245;
            this.fresh = fresh; this.lost = lost; this.lostText = lostText;
            this.lowCurrent = fresh && Double.isFinite(amps) && Double.isFinite(set) && amps > lowThreshold && amps < 0.6 * set;
            if (fresh && Double.isFinite(volts)) { histV[histPos] = volts; histPos = (histPos + 1) % histV.length; histN = Math.min(histV.length, histN + 1); }
            setContentDescription("Ток " + fmt(amps, 1) + " ампер, сеть " + fmt(volts, 1) + " вольт, мощность " + fmt(kw, 1) + " киловатт");
            invalidate();
        }

        private int column(float x) {
            for (int i = 0; i < 3; i++) if (x >= colLeft[i] - 6 * d && x <= colRight[i] + 6 * d) return i;
            return -1;
        }

        /** A tap opens the column's chart; holding the kW column for 2 s opens the target instead. */
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX(); downY = e.getY(); held = false;
                    if (hold != null && column(downX) == 2) {
                        holdStart = SystemClock.uptimeMillis();
                        postDelayed(holdDone, HOLD_MS);
                        invalidate();
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (holdStart != 0 && Math.hypot(e.getX() - downX, e.getY() - downY) > 12 * d) cancelHold();
                    break;
                case MotionEvent.ACTION_UP:
                    cancelHold();
                    if (!held && pick != null) { int i = column(e.getX()); if (i >= 0) pick.pick(i); }
                    held = false;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    cancelHold();
                    held = false;
                    break;
                default:
                    break;
            }
            return true;
        }

        private void cancelHold() {
            if (holdStart == 0) return;
            holdStart = 0;
            removeCallbacks(holdDone);
            invalidate();
        }

        /** Accessibility services long-press the panel instead of holding the kW figure. */
        @Override public boolean performLongClick() {
            if (hold == null) return super.performLongClick();
            hold.hold();
            return true;
        }

        @Override protected void onDetachedFromWindow() {
            cancelHold();
            super.onDetachedFromWindow();
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), (int) (196 * d));
        }

        @Override protected void onDraw(Canvas c) {
            long nowNs = System.nanoTime();
            float dt = lastFrame == 0 ? 0 : Math.min(0.1f, (nowNs - lastFrame) / 1e9f);
            lastFrame = nowNs;
            boolean live = fresh && !lost;
            double ri = Double.isFinite(amps) ? Math.max(0, Math.min(1, amps / maxA)) : 0;
            double rp = Double.isFinite(kw) ? Math.max(0, Math.min(1, kw / 7.4)) : 0;
            if (live) {
                phaseI = (phaseI + dt * (12 * d) / (float) (2.4 - 1.8 * ri)) % (12 * d);
                phaseV = (phaseV + dt * (8 * d) / 1.86f) % (8 * d);
                scanP = (scanP + dt / (float) (3.6 - 1.6 * rp)) % 1f;
            }
            float W = getWidth(), gap = 18 * d, usable = W - 2 * gap;
            float[] frac = {0.344f, 0.294f, 0.239f};
            float sum = frac[0] + frac[1] + frac[2], x = 0;
            float top = 0, instTop = 62 * d, instBottom = getHeight() - 8 * d;
            for (int i = 0; i < 3; i++) {
                float cw = usable * frac[i] / sum;
                colLeft[i] = x; colRight[i] = x + cw;
                drawColumn(c, i, x, cw, top, instTop, instBottom, ri, rp);
                x += cw + gap;
            }
            if (targetActive && Double.isFinite(targetKw)) {
                // «Постоянная мощность» is regulating (owner 18.12): an amber frame round the kW instrument, slowly blinking.
                float pulse = .35f + .65f * (float) (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 1600.0 * 2 * Math.PI));
                p.setShader(null); p.setPathEffect(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d);
                p.setColor(alpha(AMBER, pulse));
                c.drawRoundRect(new android.graphics.RectF(colLeft[2] - 8 * d, 1 * d, Math.min(colRight[2] + 8 * d, getWidth() - 1.5f * d), getHeight() - 1 * d), 12 * d, 12 * d, p);
            }
            if (lost && !lostText.isEmpty()) {
                t.setColor(ROSE); t.setTextSize(10 * d); t.setFakeBoldText(true); t.setLetterSpacing(.12f); t.setTextAlign(Paint.Align.RIGHT);
                c.drawText(lostText, W, 10 * d, t);
                t.setFakeBoldText(false); t.setLetterSpacing(0); t.setTextAlign(Paint.Align.LEFT);
            }
            if (holdStart != 0) {
                // Progress of the 2-second hold, under the kW figure.
                float progress = Math.min(1f, (SystemClock.uptimeMillis() - holdStart) / (float) HOLD_MS), hy = 47 * d;
                p.setShader(null); p.setPathEffect(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d);
                p.setColor(alpha(AMBER, .25f)); c.drawLine(colLeft[2], hy, colRight[2], hy, p);
                p.setColor(AMBER); c.drawLine(colLeft[2], hy, colLeft[2] + progress * (colRight[2] - colLeft[2]), hy, p);
            }
            if ((live || holdStart != 0 || targetActive) && isShown()) postInvalidateOnAnimation();
        }

        private void drawColumn(Canvas c, int i, float x, float cw, float top, float y0, float y1, double ri, double rp) {
            boolean live = fresh && !lost;
            String[] caps = {"ТОК · А", "СЕТЬ · В", "КВТ"};
            float[] sizes = {40, 26, 22};
            double v = i == 0 ? amps : i == 1 ? volts : kw;
            double lo = i == 0 ? 0 : i == 1 ? 180 : 0, hi = i == 0 ? Math.max(32, maxA) : i == 1 ? 250 : 8;
            double lab = i == 0 ? 8 : i == 1 ? 10 : 2;
            boolean bad = i == 0 ? lowCurrent : i == 1 && Double.isFinite(volts) && volts > highV;
            int base = i == 0 ? CYAN : i == 1 ? VIOLET : WHITE;
            int col = !live ? GREYC : bad ? (i == 0 ? ROSE : ORANGE) : base;
            float op = live ? 1f : 0.55f;

            t.setTextAlign(Paint.Align.LEFT);
            t.setColor(alpha(MUTED, op)); t.setTextSize(10 * d); t.setLetterSpacing(.16f); t.setFakeBoldText(true);
            c.drawText(caps[i], x, top + 12 * d, t);
            t.setLetterSpacing(-.02f); t.setFakeBoldText(false);
            t.setColor(alpha(live ? (bad ? col : (i == 2 ? WHITE : base)) : MUTED, op));
            t.setTextSize(sizes[i] * d);
            t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            c.drawText(fmt(v, 1), x, top + 18 * d + sizes[i] * d * 0.92f, t);
            t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL)); t.setLetterSpacing(0);

            float fx0 = x + 24 * d, fx1 = x + cw - 8 * d, fy0 = y0, fy1 = y1, fh = fy1 - fy0;
            // labels + frame
            t.setTextSize(9 * d); t.setColor(alpha(0xFF7F8A9C, op)); t.setTextAlign(Paint.Align.RIGHT);
            for (double k = lo; k <= hi + 1e-9; k += lab) c.drawText(trim(k), x + 20 * d, (float) (fy1 - (k - lo) / (hi - lo) * fh) + 3 * d, t);
            t.setTextAlign(Paint.Align.LEFT);
            p.setStyle(Paint.Style.FILL); p.setColor(alpha(0xFFFFFFFF, .015f)); c.drawRect(fx0, fy0, fx1, fy1, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(alpha(0xFFFFFFFF, .09f)); c.drawRect(fx0, fy0, fx1, fy1, p);
            p.setColor(alpha(0xFFFFFFFF, .5f)); float b = 7 * d;
            c.drawLine(fx0, fy0, fx0 + b, fy0, p); c.drawLine(fx0, fy0, fx0, fy0 + b, p);
            c.drawLine(fx1, fy0, fx1 - b, fy0, p); c.drawLine(fx1, fy0, fx1, fy0 + b, p);
            c.drawLine(fx0, fy1, fx0 + b, fy1, p); c.drawLine(fx0, fy1, fx0, fy1 - b, p);
            c.drawLine(fx1, fy1, fx1 - b, fy1, p); c.drawLine(fx1, fy1, fx1, fy1 - b, p);
            for (double k = lo; k <= hi + 1e-9; k += lab / 2) {
                boolean maj = Math.abs(k / lab - Math.round(k / lab)) < 1e-6;
                float yy = (float) (fy1 - (k - lo) / (hi - lo) * fh);
                p.setColor(alpha(0xFFFFFFFF, maj ? .5f : .22f)); c.drawLine(fx0, yy, fx0 + (maj ? 7 : 4) * d, yy, p);
            }
            if (i == 1) {
                float yLo = (float) (fy1 - (lowV - lo) / (hi - lo) * fh), yHi = (float) (fy1 - (highV - lo) / (hi - lo) * fh);
                p.setStyle(Paint.Style.FILL); p.setColor(alpha(VIOLET, .04f)); c.drawRect(fx0, yHi, fx1, yLo, p);
                p.setStyle(Paint.Style.STROKE); p.setColor(alpha(VIOLET, .6f)); p.setPathEffect(new DashPathEffect(new float[]{3 * d, 3 * d}, 0));
                c.drawLine(fx0, yLo, fx1, yLo, p); c.drawLine(fx0, yHi, fx1, yHi, p); p.setPathEffect(null);
            }
            if (!Double.isFinite(v)) {
                if (i == 2) drawTarget(c, fx0, fx1, fy1, fh, lo, hi);
                return;
            }
            float level = (float) Math.max(0.008, Math.min(1, (v - lo) / (hi - lo)));
            float ly = fy1 - level * fh, ix0 = fx0 + 2 * d, ix1 = fx1 - 2 * d;
            c.save();
            c.clipRect(ix0, ly, ix1, fy1);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, fy1, 0, ly, alpha(col, .03f), alpha(col, .2f), Shader.TileMode.CLAMP));
            c.drawRect(ix0, ly, ix1, fy1, p); p.setShader(null);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * d);
            if (i == 0) {
                p.setShader(new LinearGradient(0, fy1, 0, ly, alpha(col, .35f), alpha(col, 1f), Shader.TileMode.CLAMP));
                float period = 12 * d, amp = 2.6f * d;
                for (float cx = ix0 + 3 * d; cx < ix1; cx += 6 * d) {
                    path.reset();
                    for (float yy = fy1 + period; yy >= ly - period; yy -= 1.5f * d) {
                        float xx = cx + amp * (float) Math.sin(2 * Math.PI * (yy + phaseI) / period);
                        if (yy == fy1 + period) path.moveTo(xx, yy); else path.lineTo(xx, yy);
                    }
                    c.drawPath(path, p);
                }
                p.setShader(null);
            } else if (i == 1) {
                p.setColor(alpha(col, .7f)); p.setStrokeWidth(1);
                p.setPathEffect(new DashPathEffect(new float[]{6 * d, 3 * d}, 0));
                float step = 4 * d, off = phaseV % step;
                for (float yy = fy1 - off; yy >= ly; yy -= step) c.drawLine(ix0, yy, ix1, yy, p);
                p.setPathEffect(null);
            } else {
                p.setColor(alpha(col, .42f)); p.setStrokeWidth(1);
                for (float yy = fy1; yy >= ly; yy -= 3 * d) c.drawLine(ix0, yy, ix1, yy, p);
                if (live && rp > 0.02) {
                    float sy = fy1 - scanP * (fy1 - ly);
                    p.setShader(new LinearGradient(ix0, 0, ix1, 0, new int[]{0, 0xCCFFFFFF, 0}, null, Shader.TileMode.CLAMP));
                    p.setStrokeWidth(1 * d); c.drawLine(ix0, sy, ix1, sy, p); p.setShader(null);
                }
            }
            c.restore();
            if (i == 1 && live && histN > 1) {
                double mn = 1e9, mx = -1e9; for (int k = 0; k < histN; k++) { mn = Math.min(mn, histV[k]); mx = Math.max(mx, histV[k]); }
                float yA = (float) (fy1 - Math.max(0, Math.min(1, (mx - lo) / (hi - lo))) * fh), yB = (float) (fy1 - Math.max(0, Math.min(1, (mn - lo) / (hi - lo))) * fh);
                if (yB - yA < 2 * d) { float m = (yA + yB) / 2; yA = m - d; yB = m + d; }
                p.setStyle(Paint.Style.FILL); p.setColor(alpha(col, .14f)); c.drawRect(fx0, yA, fx1, yB, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(alpha(col, .5f)); c.drawLine(fx0, yA, fx1, yA, p); c.drawLine(fx0, yB, fx1, yB, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setColor(alpha(col, .3f)); p.setStrokeWidth(4 * d); c.drawLine(fx0 - 3 * d, ly, fx1 + 8 * d, ly, p);
            p.setColor(col); p.setStrokeWidth(1.5f * d); c.drawLine(fx0 - 3 * d, ly, fx1 + 8 * d, ly, p);
            if (i == 0 && Double.isFinite(set)) {
                float sy = (float) (fy1 - Math.max(0, Math.min(1, set / hi)) * fh);
                p.setColor(alpha(AMBER, .9f)); p.setStrokeWidth(1); p.setPathEffect(new DashPathEffect(new float[]{4 * d, 3 * d}, 0));
                c.drawLine(fx0, sy, fx1, sy, p); p.setPathEffect(null);
                p.setStyle(Paint.Style.FILL); path.reset();
                path.moveTo(fx1 + 2 * d, sy); path.lineTo(fx1 + 8 * d, sy - 4 * d); path.lineTo(fx1 + 8 * d, sy + 4 * d); path.close();
                c.drawPath(path, p);
            }
            if (i == 2) drawTarget(c, fx0, fx1, fy1, fh, lo, hi);
        }

        /** The power target as the current column shows its setpoint: an amber dashed line with a pointer. */
        private void drawTarget(Canvas c, float fx0, float fx1, float fy1, float fh, double lo, double hi) {
            if (!Double.isFinite(targetKw)) return;
            float ty = (float) (fy1 - Math.max(0, Math.min(1, (targetKw - lo) / (hi - lo))) * fh);
            p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1);
            p.setColor(alpha(AMBER, targetActive ? .9f : .4f));
            p.setPathEffect(new DashPathEffect(new float[]{4 * d, 3 * d}, 0));
            c.drawLine(fx0, ty, fx1, ty, p); p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL); path.reset();
            path.moveTo(fx1 + 2 * d, ty); path.lineTo(fx1 + 8 * d, ty - 4 * d); path.lineTo(fx1 + 8 * d, ty + 4 * d); path.close();
            c.drawPath(path, p);
        }
    }

    // ------------------------------------------------------------------ history chart

    /** Line chart for current, voltage or power with a value scale on the right, the setpoint as a step line,
     *  observation gaps hatched, the lowest point labelled and a touch crosshair. */
    static final class TrendChart extends View {
        static final int I = 0, V = 1, P = 2;
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path line = new Path(), area = new Path();
        private int metric = I;
        private long from, to, reqFrom;
        private double maxA = 32, lowV = 207, highV = 245;
        private final ArrayList<double[]> pts = new ArrayList<>();      // t, I, V, P, setpoint
        private final ArrayList<long[]> gaps = new ArrayList<>();
        private int cursor = -1;
        private long cursorT = -1;
        private int heightDp = 300;
        // Value scale set by dragging on the scale (TradingView style); NaN = default range.
        private double vLo = Double.NaN, vHi = Double.NaN, dragLo, dragHi;
        private float downX, downY;
        private int gesture;                       // 0 none, 1 crosshair, 2 scale zoom, 3 vertical pan
        private long lastScaleTap;
        private final android.graphics.BlurMaskFilter glow;
        private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US), hms = new SimpleDateFormat("HH:mm:ss", Locale.US);

        TrendChart(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            glow = new android.graphics.BlurMaskFilter(3 * d, android.graphics.BlurMaskFilter.Blur.NORMAL);
            setClickable(true);
        }

        void setMetric(int m) { metric = m; cursor = -1; cursorT = -1; vLo = vHi = Double.NaN; trimStart(); invalidate(); }
        /** Puts the crosshair on the point nearest to time t (used when an event is tapped). */
        void cursorAt(long tt) {
            int best = -1; long bd = Long.MAX_VALUE;
            for (int k = 0; k < pts.size(); k++) { long dd = Math.abs((long) pts.get(k)[0] - tt); if (dd < bd) { bd = dd; best = k; } }
            cursor = best; cursorT = best >= 0 ? (long) pts.get(best)[0] : -1; invalidate();
        }
        int metric() { return metric; }
        void setHeightDp(int h) { heightDp = h; requestLayout(); }
        void setLimits(double maxA, double lowV, double highV) { this.maxA = maxA > 0 ? maxA : 32; this.lowV = lowV > 0 ? lowV : 207; this.highV = highV > 0 ? highV : 245; }

        /** Rebuilds the series for [from, to] from minute candles, refined by recent raw samples when the window is short. */
        void setData(long from, long to, List<History.Candle> candles, List<double[]> recent, List<JSONObject> gapList) {
            if (this.to - this.reqFrom != to - from) cursorT = -1;
            cursor = -1;
            this.from = from; this.reqFrom = from; this.to = to;
            pts.clear(); gaps.clear();
            long span = Math.max(60000, to - from);
            if (span <= 30 * 60000L && recent != null && recent.size() > 2 && recent.get(0)[0] <= from + 60000) {
                double lastSet = Double.NaN;
                for (History.Candle k : candles) if (k.t <= to && Double.isFinite(k.setAmpsLast)) lastSet = k.setAmpsLast;
                for (double[] r : recent) {
                    if (r[0] < from || r[0] > to) continue;
                    double a = r[2], v = r[1] < 50 ? Double.NaN : r[1];
                    pts.add(new double[]{r[0], a, v, Double.isFinite(a) && Double.isFinite(v) ? a * v / 1000 : Double.NaN, lastSet});
                }
            } else {
                for (History.Candle k : candles) {
                    if (k.t + History.BUCKET < from || k.t > to) continue;
                    double a = k.hasA ? (k.al < 0.6 * k.ac ? k.al : k.ac) : Double.NaN;
                    double v = !k.hasV ? Double.NaN : k.vl >= 50 && k.vc - k.vl > 6 ? k.vl : k.vc >= 50 ? k.vc : k.vh >= 50 ? k.vh : Double.NaN;
                    double kwv = Double.isFinite(k.kwMin) && Double.isFinite(k.kwLast) && k.kwMin < 0.6 * k.kwLast ? k.kwMin : k.kwLast;
                    if (!Double.isFinite(kwv) && Double.isFinite(a) && Double.isFinite(v)) kwv = a * v / 1000;
                    pts.add(new double[]{k.t + History.BUCKET / 2.0, a, v, kwv, k.setAmpsLast});
                }
            }
            // Downsample to at most ~240 points, keeping the minimum of each bucket where it is a real dip.
            int maxPts = 240;
            if (pts.size() > maxPts) {
                ArrayList<double[]> out = new ArrayList<>();
                double bucket = (double) span / maxPts;
                int k = 0;
                while (k < pts.size()) {
                    double end = pts.get(k)[0] + bucket; double[] acc = pts.get(k).clone(); int n = 1;
                    double[] mn = pts.get(k).clone();
                    k++;
                    while (k < pts.size() && pts.get(k)[0] < end) {
                        double[] q = pts.get(k);
                        for (int m = 1; m <= 3; m++) if (Double.isFinite(q[m])) { acc[m] = Double.isFinite(acc[m]) ? acc[m] + q[m] : q[m]; if (!Double.isFinite(mn[m]) || q[m] < mn[m]) mn[m] = q[m]; }
                        acc[4] = q[4]; n++; k++;
                    }
                    double[] r = acc.clone();
                    for (int m = 1; m <= 3; m++) {
                        if (!Double.isFinite(acc[m])) continue;
                        double avg = acc[m] / n;
                        r[m] = m == 2 ? (avg - mn[m] > 6 ? mn[m] : avg) : (mn[m] < 0.6 * avg ? mn[m] : avg);
                    }
                    out.add(r);
                }
                pts.clear(); pts.addAll(out);
            }
            if (gapList != null) for (JSONObject g : gapList) {
                long a = g.optLong("from"), b = g.optLong("to");
                if (b > from && a < to) gaps.add(new long[]{a, b, g.optString("reason").contains("Мониторинг") ? 1 : 0});
            }
            trimStart();
            if (cursorT >= 0) { long keep = cursorT; cursorAt(keep); }
            invalidate();
        }

        /** The window opens where this metric's data begins, not on the empty time before monitoring started. */
        private void trimStart() {
            from = reqFrom;
            int m = metric + 1;
            for (double[] q : pts) {
                if (!Double.isFinite(q[m])) continue;
                long first = (long) q[0];
                if (first > reqFrom + 60000L) from = Math.max(reqFrom, first - Math.max(30000L, (to - first) / 40));
                break;
            }
        }

        private double baseLo() { return metric == V ? 180 : 0; }
        private double baseHi() { return metric == I ? Math.max(32, maxA) : metric == V ? 250 : 8; }
        private double lo() { return Double.isFinite(vLo) ? vLo : baseLo(); }
        private double hi() { return Double.isFinite(vHi) ? vHi : baseHi(); }
        /** A round label step giving a label about every 16 dp for the visible range. */
        private double step() {
            double labels = Math.max(4, (getHeight() - 34 * d) / (16 * d));
            double raw = (hi() - lo()) / labels;
            double[] nice = {0.05, 0.1, 0.2, 0.5, 1, 2, 5, 10, 20, 50, 100};
            for (double k : nice) if (k >= raw) return k;
            return 100;
        }
        private int color() { return metric == I ? CYAN : metric == V ? VIOLET : WHITE; }
        private String unit() { return metric == I ? " А" : metric == V ? " В" : " кВт"; }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), (int) (heightDp * d)); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x0 = 6 * d, x1 = getWidth() - 46 * d, y0 = 8 * d, y1 = getHeight() - 26 * d;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
                downX = e.getX(); downY = e.getY(); dragLo = lo(); dragHi = hi();
                gesture = e.getX() > x1 ? 2 : 0;
                if (gesture == 2) {
                    long now = System.currentTimeMillis();
                    if (now - lastScaleTap < 320) { vLo = vHi = Double.NaN; gesture = 0; invalidate(); }
                    lastScaleTap = now;
                    return true;
                }
            }
            if (action == MotionEvent.ACTION_MOVE && gesture == 2) {
                // Drag up stretches the scale around its centre, drag down compresses it.
                double factor = Math.exp((e.getY() - downY) / (140 * d));
                double centre = (dragLo + dragHi) / 2, half = (dragHi - dragLo) / 2 * factor;
                double minHalf = metric == V ? 1 : metric == I ? 0.25 : 0.05, maxHalf = (baseHi() - baseLo()) * 2;
                half = Math.max(minHalf, Math.min(maxHalf, half));
                vLo = centre - half; vHi = centre + half;
                invalidate(); return true;
            }
            if (action == MotionEvent.ACTION_MOVE && gesture == 0) {
                float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
                if (dx > 8 * d || dy > 8 * d) gesture = dy > dx && Double.isFinite(vLo) ? 3 : 1;
            }
            if (action == MotionEvent.ACTION_MOVE && gesture == 3) {
                double shift = (e.getY() - downY) / Math.max(1, y1 - y0) * (dragHi - dragLo);
                vLo = dragLo + shift; vHi = dragHi + shift;
                invalidate(); return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) { int g = gesture; gesture = 0; if (g >= 2) return true; }
            if (pts.isEmpty()) return true;
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                long tt = from + (long) ((Math.max(x0, Math.min(x1, e.getX())) - x0) / (x1 - x0) * (to - from));
                int best = 0; long bd = Long.MAX_VALUE;
                for (int k = 0; k < pts.size(); k++) { long dd = Math.abs((long) pts.get(k)[0] - tt); if (dd < bd) { bd = dd; best = k; } }
                cursor = best; cursorT = (long) pts.get(best)[0]; invalidate();
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            float W = getWidth(), H = getHeight();
            float x0 = 6 * d, x1 = W - 46 * d, y0 = 8 * d, y1 = H - 26 * d;
            double lo = lo(), hi = hi(), stp = step();
            int col = color(), m = metric + 1;
            long span = Math.max(1, to - from);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setShader(null); p.setPathEffect(null);
            t.setTextSize(10 * d); t.setColor(0xFFC3CAD6); t.setTextAlign(Paint.Align.LEFT);
            if (metric == V) {
                float a = yOf(highV, lo, hi, y0, y1), b = yOf(lowV, lo, hi, y0, y1);
                a = Math.max(y0, a); b = Math.min(y1, b);
                if (b > a) { p.setStyle(Paint.Style.FILL); p.setColor(alpha(VIOLET, .07f)); c.drawRect(x0, a, x1, b, p); p.setStyle(Paint.Style.STROKE); }
            }
            // grid + right scale
            p.setColor(alpha(0xFFFFFFFF, .18f)); c.drawLine(x1, y0, x1, y1, p);
            int every = 1; while ((y1 - y0) * stp * every / (hi - lo) < 15 * d) every++;
            for (double v = Math.ceil(lo / (stp / 2) - 1e-9) * (stp / 2); v <= hi + 1e-9; v += stp / 2) {
                boolean maj = Math.abs(v / stp - Math.round(v / stp)) < 1e-6;
                float y = yOf(v, lo, hi, y0, y1);
                p.setColor(alpha(0xFFFFFFFF, maj ? .6f : .3f)); c.drawLine(x1, y, x1 + (maj ? 6 : 3) * d, y, p);
                if (maj && Math.round(v / stp) % every == 0) { p.setColor(alpha(0xFFFFFFFF, .05f)); c.drawLine(x0, y, x1, y, p); c.drawText(trim(v), x1 + 9 * d, y + 3.5f * d, t); }
            }
            // gaps (labels stacked so neighbours never overlap)
            float[] rowEnd = {-1e9f, -1e9f, -1e9f};
            for (long[] g : gaps) {
                float a = xOf(Math.max(g[0], from), x0, x1), b = Math.max(a + 3 * d, xOf(Math.min(g[1], to), x0, x1));
                int gc = g[2] == 1 ? 0xFFA0AABE : ROSE;
                p.setStyle(Paint.Style.FILL); p.setColor(alpha(gc, .06f)); c.drawRect(a, y0, b, y1, p);
                p.setStyle(Paint.Style.STROKE); p.setColor(alpha(gc, .5f));
                c.save(); c.clipRect(a, y0, b, y1);
                for (float k = a - (y1 - y0); k < b; k += 5 * d) c.drawLine(k, y1, k + (y1 - y0), y0, p);
                c.restore();
                if (b - a > 40 * d) {   // no label on a sliver at the window edge
                    t.setColor(0xFFFF9DB4); t.setTextAlign(Paint.Align.CENTER); t.setFakeBoldText(true);
                    String label = (g[2] == 1 ? "наблюдение выкл. " : "нет связи ") + durText(g[1] - g[0]);
                    float cxl = Math.max(x0 + 70 * d, Math.min(x1 - 70 * d, (a + b) / 2)), half = t.measureText(label) / 2;
                    int row = 0; while (row < 3 && cxl - half < rowEnd[row] + 6 * d) row++;
                    if (row < 3) { rowEnd[row] = cxl + half; c.drawText(label, cxl, y0 + (36 + row * 14) * d, t); }
                    t.setFakeBoldText(false); t.setTextAlign(Paint.Align.LEFT); t.setColor(0xFFC3CAD6);
                }
            }
            if (pts.isEmpty()) {
                t.setColor(MUTED); t.setTextAlign(Paint.Align.CENTER);
                c.drawText("Нет данных за это время", (x0 + x1) / 2, (y0 + y1) / 2, t);
                t.setTextAlign(Paint.Align.LEFT); drawTime(c, x0, x1, H); return;
            }
            c.save(); c.clipRect(x0, y0, x1 + 1, y1);
            // series (break where the time step jumps)
            line.reset(); area.reset();
            double typical = span / Math.max(1.0, pts.size());
            boolean pen = false; float startX = 0, lastX = 0;
            for (double[] q : pts) {
                if (!Double.isFinite(q[m])) { if (pen) closeArea(lastX, startX, y1); pen = false; continue; }
                float x = xOf((long) q[0], x0, x1), y = yOf(q[m], lo, hi, y0, y1);
                if (pen && (x - lastX) > Math.max(3 * typical / span * (x1 - x0), 6 * d)) { closeArea(lastX, startX, y1); pen = false; }
                if (!pen) { line.moveTo(x, y); area.moveTo(x, y); startX = x; pen = true; } else { line.lineTo(x, y); area.lineTo(x, y); }
                lastX = x;
            }
            if (pen) closeArea(lastX, startX, y1);
            drawWaveFill(c, col, x0, x1, y0, y1);
            p.setStyle(Paint.Style.STROKE); p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(alpha(col, .28f)); p.setStrokeWidth(6 * d); p.setMaskFilter(glow); c.drawPath(line, p); p.setMaskFilter(null);
            p.setColor(col); p.setStrokeWidth(2 * d); c.drawPath(line, p);
            // setpoint step line
            if (metric == I) {
                Path sp = new Path(); boolean on = false; float lastY = 0;
                for (double[] q : pts) {
                    if (!Double.isFinite(q[4])) continue;
                    float x = xOf((long) q[0], x0, x1), y = yOf(q[4], lo, hi, y0, y1);
                    if (!on) { sp.moveTo(x0, y); on = true; } else if (Math.abs(y - lastY) > .5f) { sp.lineTo(x, lastY); sp.lineTo(x, y); }
                    lastY = y;
                }
                if (on) { sp.lineTo(x1, lastY); p.setColor(alpha(AMBER, .9f)); p.setStrokeWidth(1.5f * d); p.setPathEffect(new DashPathEffect(new float[]{5 * d, 3 * d}, 0)); c.drawPath(sp, p); p.setPathEffect(null); }
            }
            // lowest point of the window (ignoring idle zeros at the edges for current and power)
            int first = 0, last = pts.size() - 1;
            if (metric != V) { while (first < last && !(pts.get(first)[m] > 0.5)) first++; while (last > first && !(pts.get(last)[m] > 0.5)) last--; }
            int mk = -1; for (int k = first; k <= last; k++) if (Double.isFinite(pts.get(k)[m]) && (mk < 0 || pts.get(k)[m] < pts.get(mk)[m])) mk = k;
            if (mk >= 0 && (metric == V || pts.get(first)[m] > 0.5)) {
                double[] q = pts.get(mk);
                float x = xOf((long) q[0], x0, x1), y = yOf(q[m], lo, hi, y0, y1);
                p.setStyle(Paint.Style.FILL); p.setColor(0xFF05060A); c.drawCircle(x, y, 4 * d, p);
                p.setStyle(Paint.Style.STROKE); p.setColor(ROSE); p.setStrokeWidth(1.8f * d); c.drawCircle(x, y, 4 * d, p);
                String label = fmt(q[m], metric == P ? 2 : 1) + unit() + " · " + (span <= 1800000 ? hms : hm).format(new Date((long) q[0]));
                t.setTextSize(11 * d); t.setFakeBoldText(true); t.setColor(0xFFFFB3C6);
                t.setTextAlign(x > x1 - 100 * d ? Paint.Align.RIGHT : x < x0 + 60 * d ? Paint.Align.LEFT : Paint.Align.CENTER);
                float lx = x > x1 - 100 * d ? x - 8 * d : x < x0 + 60 * d ? x + 8 * d : x;
                c.drawText(label, lx, y > y1 - 26 * d ? y - 9 * d : y + 17 * d, t);
                t.setFakeBoldText(false); t.setTextSize(10 * d); t.setTextAlign(Paint.Align.LEFT);
            }
            c.restore();
            drawTime(c, x0, x1, H);
            // crosshair
            if (cursor >= 0 && cursor < pts.size()) {
                double[] q = pts.get(cursor);
                float x = xOf((long) q[0], x0, x1);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(alpha(TEXT, .8f));
                p.setPathEffect(new DashPathEffect(new float[]{3 * d, 3 * d}, 0)); c.drawLine(x, y0, x, y1, p);
                String time = (span <= 1800000 ? hms : hm).format(new Date((long) q[0]));
                if (Double.isFinite(q[m])) {
                    float y = yOf(q[m], lo, hi, y0, y1);
                    c.drawLine(x0, y, x1, y, p); p.setPathEffect(null);
                    p.setStyle(Paint.Style.FILL); p.setColor(0xFF05060A); c.drawCircle(x, y, 4.5f * d, p);
                    p.setStyle(Paint.Style.STROKE); p.setColor(col); p.setStrokeWidth(2 * d); c.drawCircle(x, y, 4.5f * d, p);
                    tag(c, x1 + 1, Math.max(y0 + 9 * d, Math.min(y1 - 9 * d, y)), 45 * d, fmt(q[m], metric == P ? 2 : 1));
                    String note = metric == V ? "ток " + fmt(q[1], 1) + " А"
                            : metric == P ? "ток " + fmt(q[1], 1) + " А · сеть " + fmt(q[2], 0) + " В"
                            : (Double.isFinite(q[4]) ? "задано " + fmt(q[4], 0) + " А · " : "") + "сеть " + fmt(q[2], 0) + " В";
                    t.setTextSize(11 * d); t.setFakeBoldText(true);
                    float w = t.measureText(note) + 16 * d;
                    p.setStyle(Paint.Style.FILL); p.setColor(0xCC05060A); c.drawRoundRect(new RectF(x0 + 2 * d, y0, x0 + 2 * d + w, y0 + 20 * d), 8 * d, 8 * d, p);
                    t.setColor(0xFFC3CAD6); c.drawText(note, x0 + 10 * d, y0 + 14 * d, t); t.setFakeBoldText(false); t.setTextSize(10 * d);
                }
                p.setPathEffect(null);
                float tw = 58 * d, tx = Math.max(x0, Math.min(x1 - tw, x - tw / 2));
                p.setStyle(Paint.Style.FILL); p.setColor(TEXT); c.drawRoundRect(new RectF(tx, H - 20 * d, tx + tw, H - 2 * d), 4 * d, 4 * d, p);
                t.setColor(0xFF05060A); t.setTextAlign(Paint.Align.CENTER); t.setFakeBoldText(true); c.drawText(time, tx + tw / 2, H - 7 * d, t);
                t.setTextAlign(Paint.Align.LEFT); t.setFakeBoldText(false);
            }
        }

        /** Fill under the line as in the Pult design: line colour at .34 right under the line, fading to nothing at the bottom. */
        private void drawWaveFill(Canvas c, int col, float x0, float x1, float y0, float y1) {
            RectF bounds = new RectF(); area.computeBounds(bounds, false);
            float gTop = Math.max(y0, bounds.top), gBot = Math.max(gTop + 1, y1);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);  // shader is modulated by the paint alpha left over from the grid
            p.setShader(new LinearGradient(0, gTop, 0, gBot, alpha(col, .34f), alpha(col, 0f), Shader.TileMode.CLAMP));
            c.drawPath(area, p);
            p.setShader(null);
        }

        private void closeArea(float lastX, float startX, float y1) { area.lineTo(lastX, y1); area.lineTo(startX, y1); area.close(); }

        private void tag(Canvas c, float x, float y, float w, String text) {
            p.setStyle(Paint.Style.FILL); p.setColor(TEXT);
            c.drawRoundRect(new RectF(x, y - 9 * d, x + w, y + 9 * d), 4 * d, 4 * d, p);
            t.setColor(0xFF05060A); t.setTextSize(11 * d); t.setFakeBoldText(true); t.setTextAlign(Paint.Align.CENTER);
            c.drawText(text, x + w / 2, y + 4 * d, t);
            t.setTextAlign(Paint.Align.LEFT); t.setFakeBoldText(false); t.setTextSize(10 * d);
        }

        private void drawTime(Canvas c, float x0, float x1, float H) {
            t.setColor(0xFF8792A4); t.setTextSize(10 * d);
            t.setTextAlign(Paint.Align.LEFT); c.drawText(hm.format(new Date(from)), x0, H - 6 * d, t);
            t.setTextAlign(Paint.Align.CENTER); c.drawText(hm.format(new Date(from + (to - from) / 2)), (x0 + x1) / 2, H - 6 * d, t);
            t.setTextAlign(Paint.Align.RIGHT); c.drawText("сейчас", x1, H - 6 * d, t);
            t.setTextAlign(Paint.Align.LEFT);
        }

        private float xOf(long tt, float x0, float x1) { return x0 + (x1 - x0) * (tt - from) / (float) Math.max(1, to - from); }
        private float yOf(double v, double lo, double hi, float y0, float y1) {
            double r = (v - lo) / (hi - lo);
            return (float) (y1 - (y1 - y0) * Math.max(-0.5, Math.min(1.5, r)));
        }
    }

    // ------------------------------------------------------------------ time lanes (History, Money)

    static final class Seg {
        final long from, to; final int color; final int style; // 0 solid, 1 hatched, 2 point marker
        Seg(long from, long to, int color, int style) { this.from = from; this.to = to; this.color = color; this.style = style; }
    }
    static final class Lane {
        final String name; final int color; final int base; final List<Seg> segs = new ArrayList<>();
        Lane(String name, int color, int base) { this.name = name; this.color = color; this.base = base; }
    }

    /** Horizontal time lanes: each row shows when something was true (charging, car plugged, link down…). */
    static final class Lanes extends View {
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private List<Lane> lanes = new ArrayList<>();
        private long from, to, now, mark = -1;
        private int markColor = TEXT;
        private float labelW;
        private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);

        Lanes(Context c, float labelWidthDp) { super(c); d = c.getResources().getDisplayMetrics().density; labelW = labelWidthDp * d; }

        void set(List<Lane> lanes, long from, long to, long now) { this.lanes = lanes; this.from = from; this.to = to; this.now = now; invalidate(); requestLayout(); }
        void mark(long t, int color) { mark = t; markColor = color; invalidate(); }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), (int) ((lanes.size() * 28 + 18) * d)); }

        @Override protected void onDraw(Canvas c) {
            float W = getWidth(), x0 = labelW, x1 = W - 2 * d;
            t.setTextSize(11 * d);
            for (int i = 0; i < lanes.size(); i++) {
                Lane ln = lanes.get(i);
                float cy = i * 28 * d + 14 * d;
                if (labelW > 0) { t.setColor(ln.color); t.setFakeBoldText(true); c.drawText(ln.name, 0, cy + 4 * d, t); t.setFakeBoldText(false); }
                p.setStyle(Paint.Style.FILL); p.setColor(alpha(0xFFFFFFFF, .035f));
                c.drawRoundRect(new RectF(x0, cy - 8 * d, x1, cy + 8 * d), 8 * d, 8 * d, p);
                p.setColor(ln.base); c.drawRect(x0, cy - d, x1, cy + d, p);
                for (Seg s : ln.segs) {
                    if (s.to < from || s.from > to) continue;
                    float a = xOf(Math.max(s.from, from), x0, x1), b = xOf(Math.min(Math.min(s.to, to), Math.max(now, s.from)), x0, x1);
                    if (s.style == 2) {
                        float x = xOf(s.from, x0, x1);
                        c.save(); c.rotate(45, x, cy); p.setStyle(Paint.Style.FILL); p.setColor(s.color);
                        c.drawRect(x - 3.5f * d, cy - 3.5f * d, x + 3.5f * d, cy + 3.5f * d, p); c.restore();
                        continue;
                    }
                    if (b - a < 3 * d) { float m = (a + b) / 2; a = m - 1.5f * d; b = m + 1.5f * d; }
                    RectF r = new RectF(a, cy - 6 * d, b, cy + 6 * d);
                    if (s.style == 1) {
                        p.setStyle(Paint.Style.FILL); p.setColor(alpha(s.color, .15f)); c.drawRect(r, p);
                        c.save(); c.clipRect(r); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.6f * d); p.setColor(alpha(s.color, .8f));
                        for (float k = a - 12 * d; k < b; k += 4 * d) c.drawLine(k, r.bottom, k + 12 * d, r.top, p);
                        c.restore();
                    } else {
                        p.setStyle(Paint.Style.FILL); p.setColor(s.color); c.drawRoundRect(r, 5 * d, 5 * d, p);
                    }
                }
            }
            float axisY = lanes.size() * 28 * d + 12 * d;
            t.setColor(0xFF8792A4); t.setTextSize(9 * d);
            for (int k = 0; k <= 4; k++) {
                long tt = from + (to - from) * k / 4;
                t.setTextAlign(k == 0 ? Paint.Align.LEFT : k == 4 ? Paint.Align.RIGHT : Paint.Align.CENTER);
                c.drawText(hm.format(new Date(tt)), xOf(tt, x0, x1), axisY, t);
            }
            t.setTextAlign(Paint.Align.LEFT);
            if (now > from && now < to) { p.setStyle(Paint.Style.FILL); p.setColor(alpha(TEXT, .5f)); float x = xOf(now, x0, x1); c.drawRect(x, 0, x + 1, axisY - 10 * d, p); }
            if (mark >= from && mark <= to) { p.setColor(markColor); float x = xOf(mark, x0, x1); c.drawRect(x - d, 0, x + d, axisY - 10 * d, p); }
        }

        private float xOf(long tt, float x0, float x1) { return x0 + (x1 - x0) * (tt - from) / (float) Math.max(1, to - from); }
    }

    /** Stacked bars per day: night part at the bottom, day part on top; labels above bars; tap selects a day. */
    static final class TimeBars extends View {
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private double[] night = new double[0], day = new double[0];
        private String[] labels = new String[0], tops = new String[0];
        private int selected = -1;
        private OnPick pick;
        static final int NIGHT = 0xFF8C7CFF, DAYC = 0xFFFFC266;

        TimeBars(Context c) { super(c); d = c.getResources().getDisplayMetrics().density; setClickable(true); }
        void setOnPick(OnPick listener) { pick = listener; }
        void set(double[] night, double[] day, String[] labels, String[] tops, int selected) {
            this.night = night; this.day = day; this.labels = labels; this.tops = tops; this.selected = selected; invalidate();
        }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), (int) (190 * d)); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP && night.length > 0 && pick != null) {
                int i = (int) (e.getX() / (getWidth() / (float) night.length));
                pick.pick(Math.max(0, Math.min(night.length - 1, i)));
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            int n = night.length; if (n == 0) return;
            float W = getWidth(), top = 18 * d, bottom = getHeight() - 18 * d, slot = W / n;
            double max = 0; for (int i = 0; i < n; i++) max = Math.max(max, night[i] + day[i]);
            if (max <= 0) max = 1;
            float bw = Math.min(30 * d, slot * (n > 10 ? 0.7f : 0.6f));
            t.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < n; i++) {
                float cx = slot * i + slot / 2;
                boolean on = i == selected;
                if (on) { p.setStyle(Paint.Style.FILL); p.setColor(alpha(0xFFFFFFFF, .05f)); c.drawRoundRect(new RectF(cx - slot / 2 + d, top - 16 * d, cx + slot / 2 - d, bottom), 6 * d, 6 * d, p); }
                float hn = (float) (night[i] / max * (bottom - top)), hd = (float) (day[i] / max * (bottom - top));
                float a = on || selected < 0 ? 1f : .55f;
                p.setStyle(Paint.Style.FILL);
                if (hn + hd < 2 * d) { p.setColor(alpha(0xFFFFFFFF, .1f)); c.drawRect(cx - bw / 2, bottom - 3 * d, cx + bw / 2, bottom, p); }
                else {
                    p.setColor(alpha(NIGHT, a)); c.drawRoundRect(new RectF(cx - bw / 2, bottom - hn, cx + bw / 2, bottom), 3 * d, 3 * d, p);
                    p.setColor(alpha(DAYC, a)); c.drawRoundRect(new RectF(cx - bw / 2, bottom - hn - hd, cx + bw / 2, bottom - hn), 3 * d, 3 * d, p);
                }
                if (tops[i] != null && !tops[i].isEmpty()) {
                    t.setTextSize(9.5f * d); t.setFakeBoldText(true); t.setColor(on ? TEXT : 0xFFA2ACBC);
                    float half = t.measureText(tops[i]) / 2, lx = Math.max(half, Math.min(W - half, cx));
                    c.drawText(tops[i], lx, bottom - hn - hd - 5 * d, t); t.setFakeBoldText(false);
                }
                if (labels[i] != null && !labels[i].isEmpty()) { t.setTextSize(9 * d); t.setColor(on ? TEXT : 0xFF8792A4); c.drawText(labels[i], cx, getHeight() - 4 * d, t); }
            }
            t.setTextAlign(Paint.Align.LEFT);
        }
    }

    static String fmt(double v, int digits) { return Double.isFinite(v) ? String.format(new Locale("ru"), "%." + digits + "f", v) : "—"; }
    static String trim(double v) {
        if (Math.abs(v - Math.round(v)) < 1e-6) return String.valueOf(Math.round(v));
        return String.format(Locale.US, Math.abs(v * 10 - Math.round(v * 10)) < 1e-6 ? "%.1f" : "%.2f", v);
    }
    static String durText(long ms) {
        long s = Math.round(ms / 1000.0);
        if (s < 60) return s + " с";
        if (s < 3600) return s / 60 + " мин" + (s % 60 != 0 ? " " + s % 60 + " с" : "");
        return s / 3600 + " ч " + String.format(Locale.US, "%02d", s / 60 % 60) + " мин";
    }
}

package com.chargewatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Five tabs: Home (dashboard), Control (current, start/stop, timers, scenarios), Chart (5-minute candles),
 * Statistics (energy per day, sessions, outages, grid quality), More (events, raw data, settings).
 */
public class MainActivity extends Activity {
    static final int BG = 0xFF0B0F14, CARD = 0xFF151B23, CARD2 = 0xFF1B232D, TXT = 0xFFE6EDF3, MUTED = 0xFF8B98A5,
            GREEN = 0xFF2EBD85, RED = 0xFFF6465D, YELLOW = 0xFFF0B90B, BLUE = 0xFF5B8DEF, GREY = 0xFF55606C;
    static final String[] TAB_ICON = {"⚡", "🎛", "📈", "📊", "☰"};
    static final String[] TAB_NAME = {"Главная", "Управление", "График", "Статистика", "Ещё"};
    /** Settings a debug/provisioning intent may set (never automations, limits or Telegram). */
    static final String[] EXTRA_KEYS = {Prefs.IP, Prefs.DEV_ID, Prefs.VERSION, Prefs.DP_CURRENT, Prefs.CURRENT_SCALE,
            Prefs.THRESHOLD, Prefs.DP_STATE, Prefs.STATE_ERROR, Prefs.DP_VOLTAGE, Prefs.DP_FAULT, Prefs.ALARM_MODE};

    private final Handler h = new Handler(Looper.getMainLooper());
    private final FrameLayout[] panels = new FrameLayout[5];
    private final TextView[] tabViews = new TextView[5];
    private int tab = 0;
    private int startTab = -1;
    private int rangeHours = 6;
    private int shownEvents = -1;
    private int moreSub = 0;

    // home
    private View dot;
    private TextView hTitle, hSub, mPow, mTemp, mEnergy, mTime, modeDesc, modeVoice, modeMelody, sessText, sessEst;
    private Widgets.RingGauge ringA, ringV;
    private Widgets.Sparkline spark;
    private LinearLayout sessCard;
    private ProgressBar sessBar;
    private Button toggleBtn, silenceBtn;
    private Switch modeSw;
    private boolean modeBinding;
    // control
    private TextView ctlStatus, curVal, curInfo, delayVal, timeVal, rfidInfo;
    private SeekBar curBar, delayBar, timeBar;
    private Button rfidBtn;
    private final List<View> ctlViews = new ArrayList<>();
    private boolean curDirty, delayDirty, timeDirty;
    private int curBarMax = -1;
    // chart
    private CandleChart chartV, chartA;
    private TextView lastV, lastA;
    private final TextView[] chips = new TextView[4];
    // statistics
    private TextView stToday, stWeek, stMonth, stGrid, stOutage;
    private Widgets.BarChart bars;
    private LinearLayout sessionList;
    // more
    private final LinearLayout[] moreSubs = new LinearLayout[3];
    private final TextView[] moreSeg = new TextView[3];
    private LinearLayout eventList;
    private TextView dpTable, chgView, rawView;
    private final Map<String, EditText> fields = new LinkedHashMap<>();

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        History.init(this);
        applyExtras(getIntent());
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(CARD);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        TextView title = tv("⚡ Контроль зарядки", 20, TXT, true);
        title.setPadding(dp(16), dp(14), dp(16), dp(8));
        root.addView(title);

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        buildHome(content);
        buildControl(content);
        buildChart(content);
        buildStats(content);
        buildMore(content);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(CARD);
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            TextView t = tv(TAB_ICON[i] + "\n" + TAB_NAME[i], 11, MUTED, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(8), 0, dp(8));
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showTab(idx); }
            });
            tabViews[i] = t;
            nav.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        MonitorService.createChannels(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        showTab(startTab >= 0 ? startTab : 0);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        applyExtras(i);
        if (startTab >= 0) showTab(startTab);
    }

    @Override protected void onResume() { super.onResume(); h.post(refresh); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(refresh); }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            try {
                refreshHome();
                if (tab == 1) refreshControl();
                if (tab == 2) refreshChart();
                if (tab == 3) refreshStats();
                if (tab == 4) {
                    if (moreSub == 0) refreshEvents(false);
                    if (moreSub == 1) refreshData();
                }
            } catch (RuntimeException e) {
                android.util.Log.e("ChargeWatch", "UI refresh failed", e);
            }
            h.postDelayed(this, 1000);
        }
    };

    private void showTab(int i) {
        tab = i;
        for (int k = 0; k < 5; k++) {
            panels[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            tabViews[k].setTextColor(k == i ? YELLOW : MUTED);
        }
        if (i == 1) refreshControl();
        if (i == 2) refreshChart();
        if (i == 3) refreshStats();
        if (i == 4) showMore(moreSub);
    }

    // ------------------------------------------------------------------ HOME

    private void buildHome(FrameLayout content) {
        LinearLayout box = panel(content, 0);

        silenceBtn = pill("🔕  ВЫКЛЮЧИТЬ ЗВУК", RED, 0xFFFFFFFF);
        silenceBtn.setVisibility(View.GONE);
        silenceBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Sound.stop(); }
        });
        box.addView(silenceBtn, lp(-1, dp(56), 0, 0, 0, 12));

        LinearLayout hero = card(box);
        LinearLayout row = hbox();
        row.setGravity(Gravity.CENTER_VERTICAL);
        dot = new View(this);
        dot.setBackground(oval(GREY));
        row.addView(dot, lp(dp(14), dp(14), 0, 0, 12, 0));
        LinearLayout col = vbox();
        hTitle = tv("Мониторинг выключен", 22, TXT, true);
        hSub = tv("", 13, MUTED, false);
        col.addView(hTitle);
        col.addView(hSub);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        hero.addView(row);

        LinearLayout rings = card(box);
        LinearLayout rr = hbox();
        ringA = new Widgets.RingGauge(this);
        ringV = new Widgets.RingGauge(this);
        ringV.setZones(new float[]{195, 207, 245, 255}, new int[]{RED, YELLOW, GREEN, YELLOW, RED});
        rr.addView(ringA, new LinearLayout.LayoutParams(0, dp(170), 1f));
        rr.addView(ringV, new LinearLayout.LayoutParams(0, dp(170), 1f));
        rings.addView(rr);

        LinearLayout r2 = hbox(), r3 = hbox();
        mPow = tile(r2, "Мощность");
        mTemp = tile(r2, "Температура");
        mEnergy = tile(r3, "Энергия сессии");
        mTime = tile(r3, "Время сессии");
        box.addView(r2, lp(-1, -2, 0, 0, 0, 8));
        box.addView(r3, lp(-1, -2, 0, 0, 0, 12));

        toggleBtn = pill("▶  Включить мониторинг", GREEN, 0xFF04130D);
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onToggle(); }
        });
        box.addView(toggleBtn, lp(-1, dp(60), 0, 0, 0, 12));

        sessCard = card(box);
        sessCard.addView(tv("Текущая сессия", 15, TXT, true));
        sessText = tv("", 14, TXT, false);
        sessCard.addView(sessText, lp(-1, -2, 0, 8, 0, 0));
        sessBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        sessBar.setMax(100);
        sessBar.setProgressTintList(ColorStateList.valueOf(GREEN));
        sessBar.setProgressBackgroundTintList(ColorStateList.valueOf(CARD2));
        sessCard.addView(sessBar, lp(-1, dp(10), 0, 10, 0, 0));
        sessEst = tv("", 13, MUTED, false);
        sessCard.addView(sessEst, lp(-1, -2, 0, 6, 0, 0));
        sessCard.setVisibility(View.GONE);

        LinearLayout sp = card(box);
        sp.addView(tv("Напряжение сети · последние 5 минут", 14, TXT, true), lp(-1, -2, 0, 0, 0, 8));
        spark = new Widgets.Sparkline(this);
        sp.addView(spark, new LinearLayout.LayoutParams(-1, dp(90)));

        LinearLayout mode = card(box);
        mode.addView(tv("Как сообщать о событиях", 15, TXT, true));
        LinearLayout mrow = hbox();
        mrow.setGravity(Gravity.CENTER_VERTICAL);
        modeVoice = tv("🔊 Голос", 14, TXT, true);
        modeMelody = tv("🎵 Мелодия", 14, MUTED, false);
        modeSw = new Switch(this);
        modeSw.setChecked(Prefs.melodyMode(this));
        modeSw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean melody) {
                if (modeBinding) return;
                Prefs.get(MainActivity.this).edit().putString(Prefs.ALARM_MODE, melody ? "melody" : "voice").apply();
                Sound.stop();
                updateModeUi();
            }
        });
        mrow.addView(modeVoice);
        mrow.addView(modeSw, lp(-2, -2, 12, 0, 12, 0));
        mrow.addView(modeMelody);
        mode.addView(mrow, lp(-1, -2, 0, 10, 0, 6));
        modeDesc = tv("", 13, MUTED, false);
        mode.addView(modeDesc);
        Button test = pill("Проверить звук", CARD2, TXT);
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { testSound(); }
        });
        mode.addView(test, lp(-1, dp(44), 0, 12, 0, 0));
        updateModeUi();
    }

    private void updateModeUi() {
        boolean melody = Prefs.melodyMode(this);
        modeBinding = true;
        modeSw.setChecked(melody);
        modeBinding = false;
        modeVoice.setTextColor(melody ? MUTED : TXT);
        modeVoice.setTypeface(null, melody ? Typeface.NORMAL : Typeface.BOLD);
        modeMelody.setTextColor(melody ? TXT : MUTED);
        modeMelody.setTypeface(null, melody ? Typeface.BOLD : Typeface.NORMAL);
        modeDesc.setText(melody
                ? "Мелодия играет без остановки, пока вы сами её не выключите (кнопка здесь или в уведомлении). Звучит только при проблемах."
                : "Телефон один раз скажет, что случилось: «Lost connection», «Charge started», «Charge complete», «Charging stopped», «Charger error». Выключать ничего не нужно.");
    }

    private void testSound() {
        Sound.stop();
        if (Prefs.melodyMode(this)) Sound.melody(this, true);
        else Sound.speak(this, "This is a test. Voice alerts are on.");
    }

    private void onToggle() {
        if (MonitorService.running) {
            startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_STOP));
            return;
        }
        save();
        if (Prefs.str(this, Prefs.DEV_ID).trim().isEmpty() || Prefs.str(this, Prefs.KEY).length() != 16) {
            Toast.makeText(this, "Откройте «Ещё → Настройки»: нужны Device ID и local key из 16 символов", Toast.LENGTH_LONG).show();
            showTab(4);
            showMore(2);
            return;
        }
        startForegroundService(new Intent(this, MonitorService.class));
    }

    private void refreshHome() {
        boolean on = MonitorService.running;
        toggleBtn.setText(on ? "■  Выключить мониторинг" : "▶  Включить мониторинг");
        toggleBtn.setBackground(round(on ? CARD2 : GREEN, 16));
        toggleBtn.setTextColor(on ? RED : 0xFF04130D);
        silenceBtn.setVisibility(Sound.playing ? View.VISIBLE : View.GONE);

        JSONObject d = on ? parse(MonitorService.lastDps) : new JSONObject();
        double sc = Prefs.num(this, Prefs.CURRENT_SCALE);
        double thr = Prefs.num(this, Prefs.THRESHOLD);
        String state = str(d, Prefs.str(this, Prefs.DP_STATE));
        String status = MonitorService.lastStatus;

        int color; String head; String sub;
        if (!on) {
            color = GREY; head = "Мониторинг выключен";
            sub = "Батарея не расходуется. Нажмите «Включить», чтобы следить за зарядкой.";
        } else if (status.startsWith("Нет связи") || status.startsWith("Ищу") || status.startsWith("Определяю") || status.startsWith("Запуск")) {
            color = RED; head = status.startsWith("Нет связи") ? "Нет связи с зарядкой" : "Подключаюсь…";
            sub = status;
        } else {
            head = stateText(state);
            color = "charing".equals(state) ? GREEN : "error".equals(state) ? RED : "finish".equals(state) ? BLUE : YELLOW;
            sub = MonitorService.lastEvent.isEmpty() ? "Связь есть" : "Последнее событие: " + MonitorService.lastEvent;
        }
        hTitle.setText(head);
        hSub.setText(sub);
        dot.setBackground(oval(color));

        double a = num(str(d, Prefs.str(this, Prefs.DP_CURRENT)), Double.NaN) / (sc == 0 ? 1 : sc);
        double v = num(str(d, Prefs.str(this, Prefs.DP_VOLTAGE)), Double.NaN) / 10.0;
        int[] spec = MonitorService.currentSpec();
        int setA = spec == null ? -1 : (int) num(str(d, String.valueOf(spec[0])), -1);
        float maxA = spec == null ? 32 : spec[2];
        boolean haveA = on && !Double.isNaN(a), haveV = on && !Double.isNaN(v) && v > 0;
        ringA.set(haveA ? (float) a : 0, 0, maxA, haveA ? (a >= thr ? GREEN : RED) : GREY,
                haveA ? f1(a) : "—", "А", setA > 0 ? "Ток · задано " + setA + " А" : "Ток");
        int vc = !haveV ? GREY : (v < 195 || v > 255) ? RED : (v < 207 || v > 245) ? YELLOW : GREEN;
        ringV.set(haveV ? (float) v : 170, 170, 270, vc, haveV ? String.format(Locale.US, "%.0f", v) : "—", "В", "Напряжение сети");

        mPow.setText(on ? fmtOr(str(d, "109"), 10, " кВт") : "—");
        mTemp.setText(on ? fmtOr(str(d, "110"), 10, " °C") : "—");
        mEnergy.setText(on ? fmtOr(str(d, "112"), 10, " кВт·ч") : "—");
        String ct = on ? str(d, "120") : "";
        mTime.setText(ct.isEmpty() ? "—" : ct);

        // current session card with cost and estimated battery percentage
        boolean charging = on && haveA && a >= thr;
        sessCard.setVisibility(charging ? View.VISIBLE : View.GONE);
        if (charging) {
            double kwh = num(str(d, "112"), 0) / 10.0;
            double kw = num(str(d, "109"), 0) / 10.0;
            double tariff = Prefs.num(this, Prefs.TARIFF);
            StringBuilder sb = new StringBuilder();
            sb.append(f2(kwh)).append(" кВт·ч  ·  ").append(f1(kw)).append(" кВт");
            if (tariff > 0) sb.append("  ·  ").append(f2(kwh * tariff)).append(' ').append(Prefs.str(this, Prefs.CURRENCY));
            sessText.setText(sb.toString());
            double est = MonitorService.estimatePercent(this, kwh);
            double target = Prefs.num(this, Prefs.TARGET_PCT);
            if (!Double.isNaN(est)) {
                sessBar.setVisibility(View.VISIBLE);
                sessBar.setProgress((int) Math.max(0, Math.min(100, est)));
                String eta = "";
                if (kw > 0.2 && est < target) {
                    double remKwh = (target - est) / 100.0 * Prefs.num(this, Prefs.CAR_KWH) / (Prefs.num(this, Prefs.EFF) / 100.0);
                    eta = "  ·  до цели ≈ " + dur((long) (remKwh / kw * 3600000));
                }
                sessEst.setText("≈ " + String.format(Locale.US, "%.0f", est) + " % (оценка по отданной энергии, старт "
                        + String.format(Locale.US, "%.0f", Prefs.num(this, Prefs.START_PCT)) + " %, цель "
                        + String.format(Locale.US, "%.0f", target) + " %)" + eta);
            } else {
                sessBar.setVisibility(View.GONE);
                sessEst.setText("");
            }
        }

        // voltage of the last minutes
        List<double[]> rs = History.recentSamples();
        double[] vs = new double[rs.size()];
        int n = 0;
        for (double[] r : rs) if (r[1] > 50) vs[n++] = r[1];
        spark.set(java.util.Arrays.copyOf(vs, n), BLUE, "В");
    }

    // ------------------------------------------------------------------ CONTROL

    private void buildControl(FrameLayout content) {
        LinearLayout box = panel(content, 1);
        ctlStatus = tv("", 13, MUTED, false);
        box.addView(ctlStatus, lp(-1, -2, 0, 0, 0, 10));

        // current
        LinearLayout c1 = card(box);
        c1.addView(tv("Ток зарядки", 16, TXT, true));
        curVal = tv("— А", 34, YELLOW, true);
        c1.addView(curVal, lp(-1, -2, 0, 4, 0, 0));
        curBar = seek(c1, 0, 12);
        curBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                int[] spec = MonitorService.currentSpec();
                if (user && spec != null) { curDirty = true; curVal.setText((spec[1] + p) + " А"); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        curInfo = tv("", 12, MUTED, false);
        c1.addView(curInfo, lp(-1, -2, 0, 6, 0, 8));
        Button applyCur = pill("Применить ток", YELLOW, 0xFF111111);
        applyCur.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int[] spec = MonitorService.currentSpec();
                if (spec == null) { toast("Тип зарядки не определён"); return; }
                final int amps = spec[1] + curBar.getProgress();
                final String dpId = String.valueOf(spec[0]);
                confirm("Установить ток " + amps + " А?", "Зарядка изменит ток прямо сейчас. Предел приложения: "
                        + (int) Prefs.num(MainActivity.this, Prefs.MAX_AMPS) + " А (меняется в Настройках).", new Runnable() {
                    @Override public void run() {
                        send("Ток " + amps + " А", dpId, Integer.valueOf(amps));
                        curDirty = false;
                    }
                });
            }
        });
        c1.addView(applyCur, new LinearLayout.LayoutParams(-1, dp(48)));
        ctlViews.add(curBar);
        ctlViews.add(applyCur);

        // start / stop
        LinearLayout c2 = card(box);
        c2.addView(tv("Запуск и остановка", 16, TXT, true), lp(-1, -2, 0, 0, 0, 8));
        LinearLayout r = hbox();
        Button start = pill("▶ Запустить", GREEN, 0xFF04130D);
        Button stop = pill("■ Остановить", RED, 0xFFFFFFFF);
        start.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Запустить зарядку?", "Зарядка начнёт отдавать ток машине (если она подключена и готова).", new Runnable() {
                    @Override public void run() { send("Запуск зарядки", "124", "OpenCharging"); }
                });
            }
        });
        stop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Остановить зарядку?", "Машина перестанет заряжаться. Мониторинг при этом может сообщить «Charging stopped».", new Runnable() {
                    @Override public void run() { send("Остановка зарядки", "124", "CloseCharging"); }
                });
            }
        });
        r.addView(start, new LinearLayout.LayoutParams(0, dp(52), 1f));
        r.addView(stop, lp(0, dp(52), 8, 0, 0, 0));
        ((LinearLayout.LayoutParams) stop.getLayoutParams()).weight = 1f;
        c2.addView(r);
        ctlViews.add(start);
        ctlViews.add(stop);

        // timers
        LinearLayout c3 = card(box);
        c3.addView(tv("Таймеры (как в приложении Tuya)", 16, TXT, true));
        delayVal = tv("Отложенный старт: 0 ч", 14, TXT, false);
        c3.addView(delayVal, lp(-1, -2, 0, 8, 0, 0));
        delayBar = seek(c3, 15, 0);
        delayBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) { delayDirty = true; delayVal.setText("Отложенный старт: " + p + " ч"); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        timeVal = tv("Длительность зарядки: 0 ч (0 = без ограничения)", 14, TXT, false);
        c3.addView(timeVal, lp(-1, -2, 0, 8, 0, 0));
        timeBar = seek(c3, 15, 0);
        timeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) { timeDirty = true; timeVal.setText("Длительность зарядки: " + p + " ч (0 = без ограничения)"); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        Button applyT = pill("Применить таймеры", CARD2, TXT);
        applyT.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final int dl = delayBar.getProgress(), tm = timeBar.getProgress();
                confirm("Применить таймеры?", "Отложенный старт: " + dl + " ч, длительность: " + tm + " ч.", new Runnable() {
                    @Override public void run() {
                        send("Отложенный старт " + dl + " ч", "118", Integer.valueOf(dl));
                        send("Длительность зарядки " + tm + " ч", "119", Integer.valueOf(tm));
                        delayDirty = false;
                        timeDirty = false;
                    }
                });
            }
        });
        c3.addView(applyT, lp(-1, dp(48), 0, 10, 0, 0));
        ctlViews.add(delayBar);
        ctlViews.add(timeBar);
        ctlViews.add(applyT);

        // mode / RFID / energy counter
        LinearLayout c4 = card(box);
        c4.addView(tv("Доступ по карте", 16, TXT, true));
        rfidInfo = tv("Если требование карты RFID включено, зарядка не начнёт заряжать машину, пока не поднесена карта.", 12, MUTED, false);
        c4.addView(rfidInfo, lp(-1, -2, 0, 6, 0, 8));
        rfidBtn = pill("Карта RFID", CARD2, TXT);
        rfidBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final boolean now = "true".equals(str(parse(MonitorService.lastDps), "123"));
                confirm(now ? "Отключить требование RFID?" : "Включить требование RFID?",
                        now ? "Зарядка будет стартовать без карты." : "Без поднесённой карты зарядка не начнёт заряжать машину. Убедитесь, что карта есть.",
                        new Runnable() { @Override public void run() { send(now ? "RFID выключен" : "RFID включён", "123", Boolean.valueOf(!now)); } });
            }
        });
        c4.addView(rfidBtn, new LinearLayout.LayoutParams(-1, dp(46)));
        ctlViews.add(rfidBtn);

        // car + target
        LinearLayout c5 = card(box);
        c5.addView(tv("Машина и цель (оценка заряда)", 16, TXT, true));
        c5.addView(tv("Зарядка не знает, сколько процентов в батарее: это недоступно по её протоколу. Оценка: процент при подключении + отданная энергия × КПД ÷ ёмкость батареи.",
                12, MUTED, false), lp(-1, -2, 0, 4, 0, 4));
        field(c5, "Ёмкость батареи, кВт·ч (полезная)", Prefs.CAR_KWH, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c5, "Процент при подключении", Prefs.START_PCT, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c5, "Целевой процент", Prefs.TARGET_PCT, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c5, "КПД зарядки, %", Prefs.EFF, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        c5.addView(saveButton(), lp(-1, dp(46), 0, 10, 0, 0));

        // scenarios
        box.addView(tv("Сценарии (автоматизации)", 18, TXT, true), lp(-1, -2, 0, 4, 0, 4));
        box.addView(tv("Все выключены по умолчанию. Работают, пока включён мониторинг и есть связь. Токи всегда ограничены защитным пределом.", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 10));

        LinearLayout s1 = card(box);
        flagSwitch(s1, "🛡 Защита от просадки напряжения", Prefs.AUTO_SAG);
        s1.addView(tv("Если напряжение ниже порога 10 секунд, снижает ток; вернёт прежний, когда сеть восстановится на минуту.", 12, MUTED, false), lp(-1, -2, 0, 4, 0, 0));
        field(s1, "Порог напряжения, В", Prefs.SAG_V, InputType.TYPE_CLASS_NUMBER);
        field(s1, "Ток при просадке, А", Prefs.SAG_A, InputType.TYPE_CLASS_NUMBER);
        s1.addView(saveButton(), lp(-1, dp(44), 0, 8, 0, 0));

        LinearLayout s2 = card(box);
        s2.addView(tv("🔋 Остановка по энергии или проценту", 15, TXT, true));
        s2.addView(tv("Останавливает зарядку, когда отдано заданное количество кВт·ч или оценка достигла целевого процента.", 12, MUTED, false), lp(-1, -2, 0, 4, 0, 0));
        field(s2, "Лимит энергии за сессию, кВт·ч (0 = выкл.)", Prefs.AUTO_KWH, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        flagSwitch(s2, "Остановить при целевом проценте", Prefs.AUTO_PCT);
        s2.addView(saveButton(), lp(-1, dp(44), 0, 8, 0, 0));

        LinearLayout s3 = card(box);
        flagSwitch(s3, "⏰ Расписание (ночной тариф)", Prefs.SCHED_ON);
        s3.addView(tv("Каждый день запускает и останавливает зарядку в указанное время (формат ЧЧ:ММ).", 12, MUTED, false), lp(-1, -2, 0, 4, 0, 0));
        field(s3, "Запуск", Prefs.SCHED_START, InputType.TYPE_CLASS_DATETIME);
        field(s3, "Остановка", Prefs.SCHED_STOP, InputType.TYPE_CLASS_DATETIME);
        s3.addView(saveButton(), lp(-1, dp(44), 0, 8, 0, 0));
    }

    private void refreshControl() {
        boolean ok = MonitorService.running && MonitorService.connected && "3.3".equals(MonitorService.protocol);
        ctlStatus.setText(!MonitorService.running ? "Мониторинг выключен: включите его на главной вкладке, чтобы управлять зарядкой."
                : !MonitorService.connected ? "Нет связи с зарядкой: команды недоступны."
                : !"3.3".equals(MonitorService.protocol) ? "Управление проверено только для протокола 3.3 (сейчас " + MonitorService.protocol + ")."
                : "✅ Связь есть. Каждая команда проверяется по ответу зарядки и записывается в журнал.");
        ctlStatus.setTextColor(ok ? GREEN : YELLOW);
        for (View v : ctlViews) { v.setEnabled(ok); v.setAlpha(ok ? 1f : 0.45f); }

        JSONObject d = parse(MonitorService.lastDps);
        int[] spec = MonitorService.currentSpec();
        if (spec != null) {
            int cap = (int) Math.max(spec[1], Math.min(spec[2], Prefs.num(this, Prefs.MAX_AMPS)));
            if (curBarMax != cap - spec[1]) { curBarMax = cap - spec[1]; curBar.setMax(curBarMax); }
            int sp = (int) num(str(d, String.valueOf(spec[0])), -1);
            if (!curDirty && sp > 0) {
                curBar.setProgress(Math.max(0, Math.min(curBarMax, sp - spec[1])));
                curVal.setText(sp + " А");
            }
            curInfo.setText("Задано в зарядке: " + (sp > 0 ? sp + " А" : "—") + "  ·  диапазон " + spec[1] + "–" + cap
                    + " А (максимум зарядки " + spec[2] + " А, предел приложения " + (int) Prefs.num(this, Prefs.MAX_AMPS) + " А)");
        }
        int dl = (int) num(str(d, "118"), -1), tm = (int) num(str(d, "119"), -1);
        if (!delayDirty && dl >= 0) { delayBar.setProgress(dl); delayVal.setText("Отложенный старт: " + dl + " ч"); }
        if (!timeDirty && tm >= 0) { timeBar.setProgress(tm); timeVal.setText("Длительность зарядки: " + tm + " ч (0 = без ограничения)"); }
        String rf = str(d, "123");
        rfidBtn.setText("true".equals(rf) ? "Карта RFID: включена (нажмите, чтобы выключить)" : "Карта RFID: выключена (нажмите, чтобы включить)");
    }

    private void send(String label, String dp, Object value) {
        String err = MonitorService.command(this, label, dp, value);
        toast(err == null ? "Команда отправлена: " + label : err);
    }

    // ------------------------------------------------------------------ CHART

    private void buildChart(FrameLayout content) {
        LinearLayout box = panel(content, 2);
        LinearLayout chipRow = hbox();
        String[] names = {"1 ч", "6 ч", "24 ч", "7 д"};
        final int[] hours = {1, 6, 24, 168};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView c = tv(names[i], 14, MUTED, true);
            c.setGravity(Gravity.CENTER);
            c.setPadding(dp(14), dp(8), dp(14), dp(8));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { rangeHours = hours[idx]; refreshChart(); }
            });
            chips[i] = c;
            chipRow.addView(c, lp(-2, -2, 0, 0, 8, 0));
        }
        box.addView(chipRow, lp(-1, -2, 0, 0, 0, 10));

        LinearLayout c1 = card(box);
        LinearLayout head1 = hbox();
        head1.addView(tv("Напряжение сети, В", 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        lastV = tv("", 14, MUTED, true);
        head1.addView(lastV);
        c1.addView(head1, lp(-1, -2, 0, 0, 0, 8));
        chartV = new CandleChart(this, true);
        c1.addView(chartV, new LinearLayout.LayoutParams(-1, dp(250)));

        LinearLayout c2 = card(box);
        LinearLayout head2 = hbox();
        head2.addView(tv("Ток зарядки, А", 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        lastA = tv("", 14, MUTED, true);
        head2.addView(lastA);
        c2.addView(head2, lp(-1, -2, 0, 0, 0, 8));
        chartA = new CandleChart(this, false);
        c2.addView(chartA, new LinearLayout.LayoutParams(-1, dp(170)));

        box.addView(tv("Одна свеча — 5 минут. Коснитесь графика, чтобы увидеть открытие / максимум / минимум / закрытие (O H L C). "
                + "Зелёная свеча — значение выросло за 5 минут, красная — упало. Треугольники внизу — события (красные — тревоги).",
                12, MUTED, false));
    }

    private void refreshChart() {
        long now = System.currentTimeMillis();
        long from = now - rangeHours * 3600L * 1000L;
        List<History.Candle> data = History.candlesSince(from - History.BUCKET);
        List<History.Event> ev = History.events();
        chartV.setData(data, ev, from, now);
        chartA.setData(data, ev, from, now);
        String[] names = {"1 ч", "6 ч", "24 ч", "7 д"};
        int[] hours = {1, 6, 24, 168};
        for (int i = 0; i < 4; i++) {
            boolean sel = hours[i] == rangeHours;
            chips[i].setBackground(round(sel ? YELLOW : CARD, 18));
            chips[i].setTextColor(sel ? 0xFF111111 : MUTED);
            chips[i].setText(names[i]);
        }
        History.Candle last = null;
        for (History.Candle k : data) last = k;
        lastV.setText(last != null && last.hasV ? f1(last.vc) + " В" : "");
        lastV.setTextColor(last != null && last.vc >= last.vo ? CandleChart.UP : CandleChart.DOWN);
        lastA.setText(last != null && last.hasA ? f1(last.ac) + " А" : "");
        lastA.setTextColor(last != null && last.ac >= last.ao ? CandleChart.UP : CandleChart.DOWN);
    }

    // ------------------------------------------------------------------ STATISTICS

    private void buildStats(FrameLayout content) {
        LinearLayout box = panel(content, 3);
        LinearLayout r = hbox();
        stToday = tile(r, "Сегодня");
        stWeek = tile(r, "7 дней");
        stMonth = tile(r, "30 дней");
        box.addView(r, lp(-1, -2, 0, 0, 0, 12));

        LinearLayout c1 = card(box);
        c1.addView(tv("Энергия по дням, кВт·ч", 15, TXT, true), lp(-1, -2, 0, 0, 0, 8));
        bars = new Widgets.BarChart(this);
        c1.addView(bars, new LinearLayout.LayoutParams(-1, dp(150)));

        LinearLayout c2 = card(box);
        c2.addView(tv("Качество сети за 24 часа", 15, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        stGrid = tv("", 14, TXT, false);
        c2.addView(stGrid);

        LinearLayout c3 = card(box);
        c3.addView(tv("Пропадания связи за 7 дней", 15, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        stOutage = tv("", 14, TXT, false);
        c3.addView(stOutage);

        box.addView(tv("Сессии зарядки", 16, TXT, true), lp(-1, -2, 0, 4, 0, 8));
        sessionList = vbox();
        box.addView(sessionList);
    }

    private void refreshStats() {
        long now = System.currentTimeMillis();
        List<History.Session> ss = History.sessions();
        double tariff = Prefs.num(this, Prefs.TARIFF);
        String cur = Prefs.str(this, Prefs.CURRENCY);

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        long day0 = cal.getTimeInMillis();
        double today = 0, week = 0, month = 0;
        double[] perDay = new double[14];
        String[] lab = new String[14];
        SimpleDateFormat df = new SimpleDateFormat("dd", Locale.getDefault());
        for (int i = 0; i < 14; i++) lab[i] = df.format(new Date(day0 - (13 - i) * 86400000L));
        for (History.Session s : ss) {
            if (s.t1 >= day0) today += s.kwh;
            if (s.t1 >= day0 - 6 * 86400000L) week += s.kwh;
            if (s.t1 >= day0 - 29 * 86400000L) month += s.kwh;
            int idx = 13 - (int) ((day0 + 86400000L - 1 - s.t1) / 86400000L);
            if (idx >= 0 && idx < 14) perDay[idx] += s.kwh;
        }
        stToday.setText(costLine(today, tariff, cur));
        stWeek.setText(costLine(week, tariff, cur));
        stMonth.setText(costLine(month, tariff, cur));
        bars.set(perDay, lab, YELLOW, "кВт·ч");

        // grid quality from candles
        List<History.Candle> cs = History.candlesSince(now - 24L * 3600 * 1000);
        double mn = 1e9, mx = 0, sum = 0;
        int n = 0, sags = 0;
        double lowV = Prefs.num(this, Prefs.LOW_V);
        for (History.Candle k : cs) {
            if (!k.hasV || k.vl < 50) continue;
            mn = Math.min(mn, k.vl); mx = Math.max(mx, k.vh); sum += k.vc; n++;
            if (lowV > 0 && k.vl < lowV) sags++;
        }
        stGrid.setText(n == 0 ? "Данных за сутки пока нет." : "Минимум " + f1(mn) + " В   ·   среднее " + f1(sum / n) + " В   ·   максимум " + f1(mx)
                + " В\nСвечей с просадкой ниже " + (int) lowV + " В: " + sags + " из " + n + " (по 5 минут)");

        // outages = "charger not answering" until "connection restored"
        List<History.Event> ev = History.events();
        long start = 0, total = 0, longest = 0;
        int count = 0;
        long since = now - 7L * 86400000L;
        for (History.Event e : ev) {
            if (e.t < since) continue;
            if (e.title.contains("не отвечает")) { start = e.t; }
            else if (e.title.contains("Связь с зарядкой восстановлена") && start > 0) {
                long dd = e.t - start;
                count++; total += dd; longest = Math.max(longest, dd);
                start = 0;
            }
        }
        boolean ongoing = start > 0;
        if (ongoing) { count++; total += now - start; longest = Math.max(longest, now - start); }
        stOutage.setText(count == 0 ? "Пропаданий связи не было." : "Случаев: " + count + "   ·   всего " + dur(total) + "   ·   самое долгое " + dur(longest)
                + (ongoing ? "\nСейчас связи нет (с " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(start)) + ")." : "")
                + "\nПропадание связи — это отключение света, зарядки или раздачи Wi-Fi.");

        // session list (newest first)
        sessionList.removeAllViews();
        if (ss.isEmpty()) {
            sessionList.addView(tv("Завершённые сессии появятся здесь. Каждая сохраняет длительность, энергию, ток и диапазон напряжения.", 13, MUTED, false));
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        for (int i = ss.size() - 1, k = 0; i >= 0 && k < 20; i--, k++) {
            History.Session s = ss.get(i);
            LinearLayout row = vbox();
            row.setBackground(round(CARD, 14));
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout top = hbox();
            top.addView(tv(f.format(new Date(s.t0)) + "  ·  " + dur(s.t1 - s.t0), 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
            top.addView(tv(f2(s.kwh) + " кВт·ч", 14, s.reason.equals("прервана") ? RED : GREEN, true));
            row.addView(top);
            double hrs = Math.max(0.0166, (s.t1 - s.t0) / 3600000.0);
            row.addView(tv("ср. " + f1(s.avgA) + " А · " + f1(s.kwh / hrs) + " кВт · напряжение " + (int) s.minV + "–" + (int) s.maxV + " В · " + s.reason
                    + (tariff > 0 ? " · " + f2(s.kwh * tariff) + " " + cur : ""), 12, MUTED, false));
            sessionList.addView(row, lp(-1, -2, 0, 0, 0, 8));
        }
    }

    private String costLine(double kwh, double tariff, String cur) {
        return f1(kwh) + " кВт·ч" + (tariff > 0 ? "\n" + f2(kwh * tariff) + " " + cur : "");
    }

    // ------------------------------------------------------------------ MORE (events, data, settings)

    private void buildMore(FrameLayout content) {
        LinearLayout box = panel(content, 4);
        LinearLayout seg = hbox();
        String[] names = {"События", "Данные", "Настройки"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = tv(names[i], 14, MUTED, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(8), dp(10), dp(8), dp(10));
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showMore(idx); }
            });
            moreSeg[i] = t;
            seg.addView(t, lp(0, -2, i == 0 ? 0 : 6, 0, 0, 0));
            ((LinearLayout.LayoutParams) t.getLayoutParams()).weight = 1f;
        }
        box.addView(seg, lp(-1, -2, 0, 0, 0, 12));
        for (int i = 0; i < 3; i++) {
            moreSubs[i] = vbox();
            box.addView(moreSubs[i]);
        }
        buildEvents(moreSubs[0]);
        buildData(moreSubs[1]);
        buildSettings(moreSubs[2]);
    }

    private void showMore(int i) {
        moreSub = i;
        for (int k = 0; k < 3; k++) {
            moreSubs[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            moreSeg[k].setBackground(round(k == i ? YELLOW : CARD, 14));
            moreSeg[k].setTextColor(k == i ? 0xFF111111 : MUTED);
        }
        if (i == 0) refreshEvents(true);
        if (i == 1) refreshData();
    }

    private void buildEvents(LinearLayout box) {
        box.addView(tv("Журнал событий", 18, TXT, true), lp(-1, -2, 0, 0, 0, 4));
        box.addView(tv("Коснитесь события, чтобы увидеть данные зарядки в тот момент и вероятную причину.", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 12));
        eventList = vbox();
        box.addView(eventList);
    }

    private void refreshEvents(boolean force) {
        List<History.Event> ev = History.events();
        if (!force && ev.size() == shownEvents) return;
        shownEvents = ev.size();
        eventList.removeAllViews();
        if (ev.isEmpty()) {
            eventList.addView(tv("Пока событий нет. Они появятся, когда зарядка начнётся, завершится, оборвётся или пропадёт связь.", 14, MUTED, false));
            return;
        }
        Collections.reverse(ev);
        SimpleDateFormat f = new SimpleDateFormat("dd.MM  HH:mm:ss", Locale.getDefault());
        for (final History.Event e : ev) {
            LinearLayout row = hbox();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(round(CARD, 14));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            View dt = new View(this);
            dt.setBackground(oval("alert".equals(e.kind) ? RED : "cmd".equals(e.kind) ? YELLOW : BLUE));
            row.addView(dt, lp(dp(10), dp(10), 0, 0, 12, 0));
            LinearLayout col = vbox();
            col.addView(tv(e.title, 15, TXT, true));
            col.addView(tv(f.format(new Date(e.t)) + (e.text.isEmpty() ? "" : "  ·  " + e.text), 12, MUTED, false));
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(tv("›", 22, MUTED, false));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showEvent(e); }
            });
            eventList.addView(row, lp(-1, -2, 0, 0, 0, 8));
        }
    }

    private void showEvent(History.Event e) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat full = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
        sb.append(full.format(new Date(e.t))).append('\n');
        if (!e.text.isEmpty()) sb.append(e.text).append('\n');

        JSONObject snap = parse(e.snap);
        double minV = Double.NaN;
        StringBuilder volts = new StringBuilder();
        try {
            JSONArray ctx = new JSONArray(e.ctx);
            int from = Math.max(0, ctx.length() - 12);
            for (int i = from; i < ctx.length(); i++) {
                double v = ctx.getJSONArray(i).getDouble(1);
                if (v > 0) volts.append(f1(v)).append(' ');
            }
            for (int i = 0; i < ctx.length(); i++) {
                JSONArray r = ctx.getJSONArray(i);
                if (r.getLong(0) >= e.t - 60000 && r.getDouble(1) > 0) minV = Double.isNaN(minV) ? r.getDouble(1) : Math.min(minV, r.getDouble(1));
            }
        } catch (Exception ignored) { }

        sb.append("\nВЕРОЯТНАЯ ПРИЧИНА (по данным зарядки)\n").append(explain(e, snap, minV)).append('\n');
        sb.append("\nДАННЫЕ ЗАРЯДКИ В ЭТОТ МОМЕНТ\n").append(dpLines(snap));
        if (volts.length() > 0) sb.append("\nНапряжение перед событием, В:\n  ").append(volts).append('\n');

        List<History.Change> ch = History.changes();
        StringBuilder cs = new StringBuilder();
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (History.Change c : ch) {
            if (c.t >= e.t - 120000 && c.t <= e.t + 15000) {
                cs.append("  ").append(tf.format(new Date(c.t))).append("  ").append(dpName(c.dp)).append(": ")
                        .append(c.from).append(" → ").append(c.to).append('\n');
            }
        }
        sb.append("\nЧТО МЕНЯЛОСЬ ЗА 2 МИНУТЫ ДО СОБЫТИЯ\n").append(cs.length() == 0 ? "  Ничего: состояние, режимы и неисправности не менялись.\n" : cs.toString());
        sb.append("\nЗарядка передаёт только своё состояние, коды неисправностей и измерения сети. ")
                .append("Данных самой машины (BMS) в этих сообщениях нет; о стороне машины можно судить по состоянию и ошибке CP.");

        TextView t = tv(sb.toString(), 12, TXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView s = new ScrollView(this);
        s.addView(t);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle(e.title).setView(s)
                .setPositiveButton("Закрыть", null).show();
    }

    private String explain(History.Event e, JSONObject snap, double minV) {
        String state = str(snap, Prefs.str(this, Prefs.DP_STATE));
        int fault = (int) num(str(snap, Prefs.str(this, Prefs.DP_FAULT)), 0);
        String op = str(snap, "124");
        StringBuilder r = new StringBuilder();
        if (e.title.contains("не отвечает")) {
            r.append("  Зарядка перестала отвечать по Wi-Fi: пропало питание зарядки,\n  выключилась раздача на телефоне или пропала связь.\n");
            if (!Double.isNaN(minV) && minV < 190) r.append("  За минуту до этого напряжение просело до ").append(f1(minV)).append(" В — похоже на сбой сети.\n");
            else if (!Double.isNaN(minV)) r.append("  Напряжение перед пропажей было нормальным (мин. ").append(f1(minV)).append(" В): скорее раздача Wi-Fi или питание зарядки.\n");
        } else if (e.title.contains("Ток пропал")) {
            if (fault != 0) r.append("  Зарядка сообщает неисправность: ").append(MonitorService.faultNames(fault)).append(".\n");
            if (!Double.isNaN(minV) && minV < 190) r.append("  Перед остановкой напряжение просело до ").append(f1(minV)).append(" В — защита по низкому напряжению.\n");
            if ("connect".equals(state) || "wait_charing".equals(state)) r.append("  Зарядка вернулась в состояние «").append(stateText(state)).append("»: сессию остановила зарядка или машина (ограничение, таймер, штатная пауза).\n");
            if ("error".equals(state)) r.append("  Зарядка в состоянии ошибки.\n");
            if ("no_connet".equals(state)) r.append("  Коннектор отошёл или машина отключила связь (состояние «не подключено»).\n");
            if (r.length() == 0) r.append("  Явной причины нет: ток упал, а неисправностей и ошибок зарядка не показала. Проверьте разъём и настройки машины.\n");
        } else if (e.title.contains("Неисправность")) {
            r.append("  Коды: ").append(MonitorService.faultNames(fault)).append(".\n");
        } else if (e.title.contains("Ошибка")) {
            r.append("  Зарядка перешла в состояние ошибки.").append(fault != 0 ? " Коды: " + MonitorService.faultNames(fault) + "." : "").append('\n');
        } else if (e.title.contains("напряжение сети")) {
            r.append("  Напряжение вышло за границы, заданные в настройках. Слишком низкое или высокое напряжение может отключить зарядку защитой.\n");
        } else if (e.title.contains("перегревается")) {
            r.append("  Температура зарядки превысила порог из настроек. Проверьте вентиляцию и состояние разъёма.\n");
        } else if (e.title.contains("не заряжается") && e.title.contains("подключена")) {
            r.append("  Машина подключена, но ток не идёт: зарядка ждёт команду запуска (расписание, таймер, RFID) или машина не начала заряд.\n");
        } else if (e.title.contains("завершена")) {
            r.append("  Обычное окончание: зарядка сообщила «finish» (машина набрала лимит или зарядка закончила сессию).\n");
        } else if (e.title.contains("началась")) {
            r.append("  Машина начала потреблять ток.\n");
        } else if (e.title.contains("Команда") || e.title.contains("Выполнено") || e.title.contains("подтверждено")) {
            r.append("  Команда, отправленная из этого приложения или сценария. «Выполнено» значит, что зарядка сама подтвердила новое значение.\n");
        } else {
            r.append("  Информационное событие.\n");
        }
        if (!op.isEmpty() && !op.equals("null")) r.append("  Операция зарядки (DP 124): ").append(op).append('\n');
        return r.toString();
    }

    private void buildData(LinearLayout box) {
        box.addView(tv("Живые данные зарядки", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        LinearLayout c1 = card(box);
        dpTable = mono();
        c1.addView(dpTable);
        box.addView(tv("Журнал изменений состояния", 16, TXT, true), lp(-1, -2, 0, 4, 0, 6));
        box.addView(tv("Записываются смены состояния, неисправностей и режимов (без шумных величин: напряжение, ток, время).", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 6));
        LinearLayout c2 = card(box);
        chgView = mono();
        c2.addView(chgView);
        box.addView(tv("Сырые сообщения зарядки (последние 40)", 16, TXT, true), lp(-1, -2, 0, 4, 0, 6));
        LinearLayout c3 = card(box);
        rawView = mono();
        rawView.setTextSize(10.5f);
        c3.addView(rawView);
    }

    private void refreshData() {
        dpTable.setText(MonitorService.running ? dpLines(parse(MonitorService.lastDps)) : "Мониторинг выключен.");
        List<History.Change> ch = History.changes();
        SimpleDateFormat f = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault());
        StringBuilder sb = new StringBuilder();
        for (int i = ch.size() - 1, n = 0; i >= 0 && n < 60; i--, n++) {
            History.Change c = ch.get(i);
            sb.append(f.format(new Date(c.t))).append("  ").append(dpName(c.dp)).append(": ").append(c.from).append(" → ").append(c.to).append('\n');
        }
        chgView.setText(sb.length() == 0 ? "Изменений пока не было." : sb.toString());
        List<History.Raw> raws = History.raws();
        StringBuilder rb = new StringBuilder();
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (int i = raws.size() - 1, n = 0; i >= 0 && n < 40; i--, n++) {
            rb.append(tf.format(new Date(raws.get(i).t))).append("  ").append(raws.get(i).json).append("\n\n");
        }
        rawView.setText(rb.length() == 0 ? "Сообщений пока нет." : rb.toString());
    }

    private static final String[][] DP_INFO = {
            {"3", "work_state", "state3"}, {"10", "fault", "bits"}, {"11", "alarm_set_1", ""}, {"12", "alarm_set_2", ""},
            {"14", "work_mode", ""}, {"15", "balance_energy", "kWh1000"}, {"16", "clear_energy", ""}, {"18", "switch", ""},
            {"23", "system_version", ""}, {"25", "charge_energy_once", "kWh100"}, {"27", "online_state", ""},
            {"101", "DeviceState", "state"}, {"102", "A_Voltage", "V10"}, {"103", "B_Voltage", "V10"},
            {"104", "C_Voltage", "V10"}, {"105", "A_Current", "A10"}, {"106", "B_Current", "A10"}, {"107", "C_Current", "A10"},
            {"108", "PhaseFlag", ""}, {"109", "DeviceKw", "kW10"}, {"110", "DeviceTemp", "C10"}, {"111", "DeviceTemp2", "C10"},
            {"112", "DeviceKwh", "kWh10"}, {"113", "DeviceMaxSetA", ""}, {"114", "Set16A", "A"}, {"115", "Set32A", "A"},
            {"116", "Set40A", "A"}, {"117", "Set50A", "A"}, {"118", "SetDelayTime", "H"}, {"119", "SetDefineTime", "H"},
            {"120", "Ctime", ""}, {"121", "DelayDis", ""}, {"122", "definedis", ""}, {"123", "RFID", ""},
            {"124", "ChargingOperation", ""}, {"125", "set60a", "A"}, {"126", "set80a", "A"}};

    private static String dpName(String id) {
        for (String[] r : DP_INFO) if (r[0].equals(id)) return id + " " + r[1];
        return id;
    }

    private String dpLines(JSONObject d) {
        if (d == null || d.length() == 0) return "  нет данных\n";
        StringBuilder sb = new StringBuilder();
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = d.keys(); it.hasNext(); ) keys.add(it.next());
        Collections.sort(keys, new java.util.Comparator<String>() {
            @Override public int compare(String a, String b) {
                try { return Integer.parseInt(a) - Integer.parseInt(b); } catch (Exception e) { return a.compareTo(b); }
            }
        });
        for (String k : keys) {
            String raw = str(d, k);
            String name = k, human = raw;
            for (String[] r : DP_INFO) {
                if (!r[0].equals(k)) continue;
                name = k + " " + r[1];
                double n = num(raw, Double.NaN);
                if (r[2].equals("V10")) human = f1(n / 10) + " В";
                else if (r[2].equals("A10")) human = f1(n / 10) + " А";
                else if (r[2].equals("kW10")) human = f1(n / 10) + " кВт";
                else if (r[2].equals("C10")) human = f1(n / 10) + " °C";
                else if (r[2].equals("kWh10")) human = f1(n / 10) + " кВт·ч";
                else if (r[2].equals("kWh100")) human = f2(n / 100) + " кВт·ч";
                else if (r[2].equals("kWh1000")) human = f2(n / 1000) + " кВт·ч";
                else if (r[2].equals("A")) human = raw + " А";
                else if (r[2].equals("H")) human = raw + " ч";
                else if (r[2].equals("bits")) human = raw + (n == 0 ? " (нет)" : " " + MonitorService.faultNames((int) n));
            }
            sb.append(String.format(Locale.US, "%-19s %s\n", name, human));
        }
        return sb.toString();
    }

    private void buildSettings(LinearLayout box) {
        LinearLayout c1 = card(box);
        c1.addView(tv("Зарядка", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        field(c1, "IP зарядки (находится автоматически)", Prefs.IP, InputType.TYPE_CLASS_TEXT);
        field(c1, "Device ID", Prefs.DEV_ID, InputType.TYPE_CLASS_TEXT);
        field(c1, "Local key (16 символов)", Prefs.KEY, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field(c1, "Версия протокола (auto / 3.3 / 3.4 / 3.5)", Prefs.VERSION, InputType.TYPE_CLASS_TEXT);

        LinearLayout c2 = card(box);
        c2.addView(tv("Оповещения", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        field(c2, "Порог тока, А (ниже — тревога)", Prefs.THRESHOLD, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c2, "Предупреждать при напряжении ниже, В (0 = выкл.)", Prefs.LOW_V, InputType.TYPE_CLASS_NUMBER);
        field(c2, "Предупреждать при напряжении выше, В (0 = выкл.)", Prefs.HIGH_V, InputType.TYPE_CLASS_NUMBER);
        field(c2, "Машина подключена, но не заряжается, минут (0 = выкл.)", Prefs.PLUGGED_MIN, InputType.TYPE_CLASS_NUMBER);
        field(c2, "Предупреждать о нагреве выше, °C (0 = выкл.)", Prefs.TEMP_MAX, InputType.TYPE_CLASS_NUMBER);

        LinearLayout c3 = card(box);
        c3.addView(tv("Безопасность управления", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        c3.addView(tv("Приложение не позволит выставить ток выше этого предела, ни вручную, ни сценарием. Установите значение, безопасное для вашей проводки и автомата.", 12, MUTED, false));
        field(c3, "Максимальный ток, А", Prefs.MAX_AMPS, InputType.TYPE_CLASS_NUMBER);

        LinearLayout c4 = card(box);
        c4.addView(tv("Тариф", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        field(c4, "Цена за кВт·ч (0 = не показывать стоимость)", Prefs.TARIFF, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c4, "Валюта", Prefs.CURRENCY, InputType.TYPE_CLASS_TEXT);

        LinearLayout c5 = card(box);
        c5.addView(tv("Telegram (бесплатные тревоги на другой телефон)", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        c5.addView(tv("Создайте бота у @BotFather, вставьте токен и ваш chat id. Тревоги и события будут приходить и в Telegram (нужен интернет на телефоне).", 12, MUTED, false));
        field(c5, "Токен бота", Prefs.TG_TOKEN, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field(c5, "Chat id", Prefs.TG_CHAT, InputType.TYPE_CLASS_TEXT);
        Button tg = pill("Отправить тест в Telegram", CARD2, TXT);
        tg.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                save();
                if (!Telegram.configured(MainActivity.this)) { toast("Заполните токен и chat id"); return; }
                Telegram.send(MainActivity.this, "✅ Контроль зарядки: тестовое сообщение");
                toast("Отправлено, проверьте Telegram");
            }
        });
        c5.addView(tg, lp(-1, dp(46), 0, 10, 0, 0));

        LinearLayout c6 = card(box);
        c6.addView(tv("Номера данных (DP)", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        field(c6, "DP тока", Prefs.DP_CURRENT, InputType.TYPE_CLASS_NUMBER);
        field(c6, "Делитель тока (1, 10, 1000…)", Prefs.CURRENT_SCALE, InputType.TYPE_CLASS_NUMBER);
        field(c6, "DP напряжения", Prefs.DP_VOLTAGE, InputType.TYPE_CLASS_NUMBER);
        field(c6, "DP статуса", Prefs.DP_STATE, InputType.TYPE_CLASS_NUMBER);
        field(c6, "Значение статуса «ошибка»", Prefs.STATE_ERROR, InputType.TYPE_CLASS_TEXT);
        field(c6, "DP неисправностей", Prefs.DP_FAULT, InputType.TYPE_CLASS_NUMBER);

        box.addView(saveButton(), lp(-1, dp(52), 0, 0, 0, 10));

        Button batt = pill("Разрешить работу в фоне (батарея)", CARD2, TXT);
        batt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askBattery(); }
        });
        box.addView(batt, lp(-1, dp(48), 0, 0, 0, 10));

        Button clear = pill("Очистить историю графика, сессий и событий", CARD2, RED);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Очистить историю?", "Свечи напряжения и тока, сессии, журнал событий и изменений будут удалены.", new Runnable() {
                    @Override public void run() { History.clearAll(); shownEvents = -1; }
                });
            }
        });
        box.addView(clear, lp(-1, dp(48), 0, 0, 0, 10));
        box.addView(tv("github.com/FARTOFALOS/charging", 12, MUTED, false));
    }

    private Button saveButton() {
        Button b = pill("Сохранить", YELLOW, 0xFF111111);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                save();
                toast("Сохранено. Мониторинг подхватит настройки после перезапуска.");
            }
        });
        return b;
    }

    private void save() {
        SharedPreferences.Editor e = Prefs.get(this).edit();
        for (Map.Entry<String, EditText> en : fields.entrySet()) {
            String v = en.getValue().getText().toString();
            e.putString(en.getKey(), en.getKey().equals(Prefs.KEY) || en.getKey().equals(Prefs.TG_TOKEN) ? v : v.trim());
        }
        e.apply();
    }

    /** Lets settings be provisioned over adb: am start -n com.chargewatch/.MainActivity --es ip ... --es key_b64 ... */
    private void applyExtras(Intent i) {
        if (i == null || i.getExtras() == null) return;
        SharedPreferences.Editor e = Prefs.get(this).edit();
        for (String k : EXTRA_KEYS) {
            String v = i.getStringExtra(k);
            if (v != null) e.putString(k, v);
        }
        String kb = i.getStringExtra("key_b64");
        if (kb != null) {
            e.putString(Prefs.KEY, new String(android.util.Base64.decode(kb, android.util.Base64.DEFAULT),
                    java.nio.charset.StandardCharsets.UTF_8));
        }
        e.apply();
        startTab = i.getIntExtra("tab", -1);
        if (i.hasExtra("more")) moreSub = i.getIntExtra("more", 0);
        if (i.getBooleanExtra("demo", false)) History.seedDemo(); // debug: synthetic history, memory only
        if (i.getBooleanExtra("test_sound", false)) testSound();
        if (i.getBooleanExtra("autostart", false) && !MonitorService.running) {
            startForegroundService(new Intent(this, MonitorService.class));
        }
    }

    private void askBattery() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast("Уже разрешено");
            return;
        }
        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        i.setData(Uri.parse("package:" + getPackageName()));
        startActivity(i);
    }

    // ------------------------------------------------------------------ helpers: data

    private static JSONObject parse(String s) {
        try { return new JSONObject(s == null || s.isEmpty() ? "{}" : s); } catch (Exception e) { return new JSONObject(); }
    }

    private static String str(JSONObject d, String k) {
        if (d == null || k == null || k.isEmpty() || !d.has(k)) return "";
        return String.valueOf(d.opt(k));
    }

    private static double num(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    private static String f1(double v) { return String.format(Locale.US, "%.1f", v); }
    private static String f2(double v) { return String.format(Locale.US, "%.2f", v); }

    private static String fmtOr(String raw, double div, String unit) {
        double n = num(raw, Double.NaN);
        return Double.isNaN(n) ? "—" : f1(n / div) + unit;
    }

    private static String dur(long ms) {
        long m = Math.max(0, ms / 60000);
        if (m < 60) return Math.max(1, m) + " мин";
        return (m / 60) + " ч " + (m % 60) + " мин";
    }

    static String stateText(String s) {
        switch (s) {
            case "charing": return "Идёт зарядка";
            case "connect": return "Авто подключено, жду старта";
            case "no_connet": return "Авто не подключено";
            case "wait_rfid": return "Ждёт карту RFID";
            case "wait_charing": return "Ожидание старта зарядки";
            case "finish": return "Зарядка завершена";
            case "error": return "Ошибка зарядки";
            default: return s.isEmpty() ? "Связь есть" : s;
        }
    }

    // ------------------------------------------------------------------ helpers: views

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private void confirm(String title, String msg, final Runnable yes) {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle(title).setMessage(msg)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Да", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { yes.run(); }
                }).show();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private TextView tv(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    private TextView mono() {
        TextView t = tv("", 11, TXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        return t;
    }

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout hbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private LinearLayout.LayoutParams lp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private LinearLayout panel(FrameLayout content, int idx) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(false);
        LinearLayout box = vbox();
        box.setPadding(dp(16), dp(4), dp(16), dp(20));
        sv.addView(box);
        FrameLayout fl = new FrameLayout(this);
        fl.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        content.addView(fl, new FrameLayout.LayoutParams(-1, -1));
        panels[idx] = fl;
        return box;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = vbox();
        c.setBackground(round(CARD, 16));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        parent.addView(c, lp(-1, -2, 0, 0, 0, 12));
        return c;
    }

    private TextView tile(LinearLayout row, String label) {
        LinearLayout t = vbox();
        t.setBackground(round(CARD, 14));
        t.setPadding(dp(14), dp(10), dp(14), dp(12));
        t.addView(tv(label, 12, MUTED, false));
        TextView v = tv("—", 20, TXT, true);
        t.addView(v);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.setMargins(row.getChildCount() == 0 ? 0 : dp(8), 0, 0, 0);
        row.addView(t, p);
        return v;
    }

    private Button pill(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(fg);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(round(bg, 16));
        b.setStateListAnimator(null);
        return b;
    }

    private SeekBar seek(LinearLayout parent, int max, int progress) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(progress);
        s.setProgressTintList(ColorStateList.valueOf(YELLOW));
        s.setThumbTintList(ColorStateList.valueOf(YELLOW));
        parent.addView(s, lp(-1, -2, 0, 4, 0, 0));
        return s;
    }

    /** A labelled text field stored under a preference key; save() writes every registered field. */
    private EditText field(LinearLayout parent, String label, String prefKey, int type) {
        parent.addView(tv(label, 12, MUTED, false), lp(-1, -2, 0, 8, 0, 2));
        EditText e = new EditText(this);
        e.setText(Prefs.str(this, prefKey));
        e.setSingleLine(true);   // must come before setInputType: it would otherwise drop the password masking
        e.setInputType(type);
        e.setTextColor(TXT);
        e.setTextSize(15);
        e.setBackground(round(CARD2, 10));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        fields.put(prefKey, e);
        return e;
    }

    /** A switch stored as "1"/"0" under a preference key, applied immediately. */
    private void flagSwitch(LinearLayout parent, String label, final String prefKey) {
        LinearLayout row = hbox();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(tv(label, 15, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        final Switch sw = new Switch(this);
        sw.setChecked(Prefs.flag(this, prefKey));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) {
                Prefs.get(MainActivity.this).edit().putString(prefKey, on ? "1" : "0").apply();
            }
        });
        row.addView(sw);
        parent.addView(row);
    }
}

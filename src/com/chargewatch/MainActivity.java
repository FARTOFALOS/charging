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
    private CandleChart homeChart;
    private long homeChartAt = 0;
    private LinearLayout sessCard;
    private ProgressBar sessBar;
    private Button toggleBtn, silenceBtn;
    private Switch modeSw;
    private boolean modeBinding;
    // control
    private TextView ctlStatus, curVal, curInfo, delayVal, timeVal, rfidInfo, runState, runNote;
    private Button startBtn, stopBtn;
    private SeekBar curBar, delayBar, timeBar;
    private Button rfidBtn;
    private final List<View> ctlViews = new ArrayList<>();
    private boolean curDirty, delayDirty, timeDirty;
    private int curBarMax = -1;
    // chart
    private CandleChart chartV, chartA;
    private TextView lastV, lastA, chartInfo;
    static final long[] TFS = {60000L, 5 * 60000L, 15 * 60000L, 30 * 60000L, 3600000L, 4 * 3600000L};
    static final String[] RANGE_NAMES = {"6 ч", "12 ч", "24 ч", "3 д", "Неделя", "Ночь", "Всё"};
    private final TextView[] tfChips = new TextView[6];
    private final TextView[] rangeChips = new TextView[7];
    private long tfMs = 5 * 60000L;
    private int rangeSel = 0;
    private long chartAt = 0;
    // statistics / wallet
    private int stMode = 0;        // 0 week, 1 month, 2 year, 3 all
    private int stOffset = 0;      // how many periods back
    private boolean stMoney = true;
    private final TextView[] stChips = new TextView[4];
    private final TextView[] stMetric = new TextView[2];
    private TextView stTitle, stWallet, stWalletSub, stSplit, stGrid, stOutage;
    private Widgets.BarChart bars;
    private TextView barsTitle;
    private LinearLayout sessionList;
    private List<History.Session> stShown = new ArrayList<>();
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
        Prefs.migrate(this);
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
        LinearLayout sph = hbox();
        sph.addView(tv("Напряжение сети · последние 6 часов", 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        sph.addView(tv("подробнее ›", 12, MUTED, false));
        sp.addView(sph, lp(-1, -2, 0, 0, 0, 8));
        homeChart = new CandleChart(this, true);
        homeChart.setInteractive(false);
        homeChart.setTimeframe(5 * 60000L);
        homeChart.showRange(6 * 3600000L);
        sp.addView(homeChart, new LinearLayout.LayoutParams(-1, dp(150)));
        sp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(2); }
        });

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
            String cur = Prefs.str(this, Prefs.CURRENCY);
            double dayK = MonitorService.liveKwhDay, nightK = MonitorService.liveKwhNight;
            double money = dayK * Tariff.dayPrice(this) + nightK * Tariff.nightPrice(this);
            if (dayK + nightK <= 0) money = kwh * Tariff.priceAt(this, System.currentTimeMillis());
            boolean night = Tariff.nightAt(this, System.currentTimeMillis());
            StringBuilder sb = new StringBuilder();
            sb.append(f2(kwh)).append(" кВт·ч  ·  ").append(f1(kw)).append(" кВт  ·  ").append(f2(money)).append(' ').append(cur);
            sb.append('\n').append(night ? "🌙 Ночной" : "☀ Дневной").append(" тариф: ")
                    .append(f2(Tariff.priceAt(this, System.currentTimeMillis()))).append(' ').append(cur).append("/кВт·ч");
            if (!MonitorService.liveSource.isEmpty()) sb.append("\nСтарт: ").append(MonitorService.liveSource);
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

        // mini candle chart of the last 6 hours (refreshed every 10 s)
        long tNow = System.currentTimeMillis();
        if (tNow - homeChartAt > 10000) {
            homeChartAt = tNow;
            homeChart.setBase(History.candlesSince(tNow - 7 * 3600000L), History.events(), tNow);
        }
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
                int curSet = (int) num(str(parse(MonitorService.lastDps), dpId), -1);
                String warn = amps > curSet && curSet > 0 ? "\n\nВы увеличиваете ток: убедитесь, что проводка и автомат рассчитаны на " + amps + " А." : "";
                confirm("Установить ток " + amps + " А?", "Зарядка изменит ток прямо сейчас. Предел приложения: "
                        + (int) Prefs.num(MainActivity.this, Prefs.MAX_AMPS) + " А (меняется в Настройках)." + warn, new Runnable() {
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
        // start / stop: only the action that makes sense in the current state is shown
        LinearLayout c2 = card(box);
        c2.addView(tv("Зарядка", 16, TXT, true));
        runState = tv("", 20, TXT, true);
        c2.addView(runState, lp(-1, -2, 0, 6, 0, 0));
        runNote = tv("", 13, MUTED, false);
        c2.addView(runNote, lp(-1, -2, 0, 4, 0, 10));
        startBtn = pill("▶  Запустить зарядку", GREEN, 0xFF04130D);
        stopBtn = pill("■  Остановить зарядку", RED, 0xFFFFFFFF);
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Запустить зарядку?", "Зарядка начнёт отдавать ток машине.", new Runnable() {
                    @Override public void run() { send("Запуск зарядки", "124", "OpenCharging"); }
                });
            }
        });
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Остановить зарядку?", "Машина перестанет заряжаться. Мониторинг может сообщить «Charging stopped».", new Runnable() {
                    @Override public void run() { send("Остановка зарядки", "124", "CloseCharging"); }
                });
            }
        });
        c2.addView(startBtn, new LinearLayout.LayoutParams(-1, dp(56)));
        c2.addView(stopBtn, new LinearLayout.LayoutParams(-1, dp(56)));
        startBtn.setVisibility(View.GONE);
        stopBtn.setVisibility(View.GONE);
        ctlViews.add(startBtn);
        ctlViews.add(stopBtn);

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

        // which action is possible now: stop while charging, start while the car waits, nothing otherwise
        String state = MonitorService.running ? str(d, Prefs.str(this, Prefs.DP_STATE)) : "";
        boolean charging = "charing".equals(state);
        boolean canStart = "connect".equals(state) || "wait_charing".equals(state) || "finish".equals(state);
        runState.setText(!MonitorService.running ? "Мониторинг выключен" : stateText(state));
        runState.setTextColor(charging ? GREEN : "error".equals(state) ? RED : TXT);
        stopBtn.setVisibility(charging ? View.VISIBLE : View.GONE);
        startBtn.setVisibility(canStart ? View.VISIBLE : View.GONE);
        startBtn.setText("finish".equals(state) ? "▶  Запустить заново" : "▶  Запустить зарядку");
        String note = "";
        if (!MonitorService.running) note = "Включите мониторинг на главной вкладке.";
        else if (charging) note = "Машина заряжается. Можно остановить зарядку.";
        else if (canStart) note = "Машина подключена и не заряжается. Можно запустить зарядку.";
        else if ("no_connet".equals(state)) note = "Машина не подключена: запускать и останавливать нечего.";
        else if ("wait_rfid".equals(state)) note = "Зарядка ждёт карту RFID: поднесите карту к считывателю.";
        else if ("error".equals(state)) note = "Зарядка в состоянии ошибки: запуск недоступен.";
        runNote.setText(note);
    }

    private void send(String label, String dp, Object value) {
        String err = MonitorService.command(this, label, dp, value);
        toast(err == null ? "Команда отправлена: " + label : err);
    }

    // ------------------------------------------------------------------ CHART

    private void buildChart(FrameLayout content) {
        LinearLayout box = panel(content, 2);

        box.addView(tv("Таймфрейм свечи", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 4));
        LinearLayout tfRow = hbox();
        for (int i = 0; i < TFS.length; i++) {
            final long tf = TFS[i];
            TextView c = chip(CandleChart.tfLabel(tf));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { applyTf(tf); refreshChart(true); }
            });
            tfChips[i] = c;
            tfRow.addView(c, lp(0, -2, 0, 0, i == TFS.length - 1 ? 0 : 6, 0));
            ((LinearLayout.LayoutParams) c.getLayoutParams()).weight = 1f;
        }
        box.addView(tfRow, lp(-1, -2, 0, 0, 0, 10));

        box.addView(tv("Период", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 4));
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout rangeRow = hbox();
        for (int i = 0; i < RANGE_NAMES.length; i++) {
            final int idx = i;
            TextView c = chip(RANGE_NAMES[i]);
            c.setPadding(dp(14), dp(10), dp(14), dp(10));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { selectRange(idx); }
            });
            rangeChips[i] = c;
            rangeRow.addView(c, lp(-2, -2, 0, 0, 6, 0));
        }
        hs.addView(rangeRow);
        box.addView(hs, lp(-1, -2, 0, 0, 0, 10));

        LinearLayout c1 = card(box);
        LinearLayout head1 = hbox();
        head1.addView(tv("Напряжение сети, В", 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        lastV = tv("", 14, MUTED, true);
        head1.addView(lastV);
        c1.addView(head1, lp(-1, -2, 0, 0, 0, 8));
        chartV = new CandleChart(this, true);
        c1.addView(chartV, new LinearLayout.LayoutParams(-1, dp(300)));

        LinearLayout c2 = card(box);
        LinearLayout head2 = hbox();
        head2.addView(tv("Ток зарядки, А", 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        lastA = tv("", 14, MUTED, true);
        head2.addView(lastA);
        c2.addView(head2, lp(-1, -2, 0, 0, 0, 8));
        chartA = new CandleChart(this, false);
        c2.addView(chartA, new LinearLayout.LayoutParams(-1, dp(170)));

        // both charts share one time window; scrolling or zooming by hand leaves the preset period
        chartV.setPeer(chartA);
        chartA.setPeer(chartV);
        Runnable manual = new Runnable() {
            @Override public void run() { rangeSel = -1; styleChartChips(); }
        };
        chartV.setOnWindowChanged(manual);
        chartA.setOnWindowChanged(manual);
        applyTf(tfMs);

        chartInfo = tv("", 12, MUTED, false);
        box.addView(chartInfo);
        box.addView(tv("Таймфрейм — размер одной свечи. Проведите по графику, чтобы листать историю, сведите пальцы, чтобы приблизить; "
                + "коснитесь свечи, чтобы увидеть O/H/L/C; двойное касание показывает всю историю. "
                + "Зелёная свеча — значение выросло, красная — упало. Треугольники внизу — события.", 12, MUTED, false), lp(-1, -2, 0, 8, 0, 0));
    }

    private TextView chip(String text) {
        TextView c = tv(text, 13, MUTED, true);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(8), dp(10), dp(8), dp(10));
        c.setBackground(round(CARD, 18));
        return c;
    }

    private void applyTf(long tf) {
        tfMs = tf;
        chartV.setTimeframe(tf);
        chartA.setTimeframe(tf);
    }

    /** Smallest timeframe that keeps about 200 candles or fewer in the window. */
    private long autoTf(long spanMs) {
        for (long tf : TFS) if (spanMs / tf <= 220) return tf;
        return TFS[TFS.length - 1];
    }

    private void selectRange(int i) {
        rangeSel = i;
        refreshChart(true);
        long now = System.currentTimeMillis();
        long span;
        switch (i) {
            case 0: span = 6 * 3600000L; break;
            case 1: span = 12 * 3600000L; break;
            case 2: span = 24 * 3600000L; break;
            case 3: span = 72 * 3600000L; break;
            case 4: span = 7 * 24 * 3600000L; break;
            case 5: {
                long[] w = nightWindow(now);
                applyTf(autoTf(w[1] - w[0]));
                chartV.showWindow(w[0], w[1]);
                refreshChart(true);
                return;
            }
            default: {
                long oldest = History.oldestCandle();
                span = oldest == 0 ? 6 * 3600000L : now - oldest;
                applyTf(autoTf(span));
                chartV.showAll();
                refreshChart(true);
                return;
            }
        }
        applyTf(autoTf(span));
        chartV.showRange(span);
        refreshChart(true);
    }

    /** Last night: from the night-tariff start (or 22:00) to its end (or 08:00), padded by half an hour. */
    private long[] nightWindow(long now) {
        boolean tz = Tariff.twoZone(this);
        int a = tz ? Tariff.minutes(Prefs.str(this, Prefs.NIGHT_START)) : 22 * 60;
        int b = tz ? Tariff.minutes(Prefs.str(this, Prefs.NIGHT_END)) : 8 * 60;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.set(Calendar.HOUR_OF_DAY, a / 60); cal.set(Calendar.MINUTE, a % 60);
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() > now) cal.add(Calendar.DAY_OF_YEAR, -1);
        long start = cal.getTimeInMillis();
        int len = ((b - a) % 1440 + 1440) % 1440;
        if (len == 0) len = 1440;
        long end = start + len * 60000L;
        return new long[]{start - 30 * 60000L, Math.min(end, now) + 30 * 60000L};
    }

    private void styleChartChips() {
        for (int i = 0; i < TFS.length; i++) {
            boolean sel = TFS[i] == tfMs;
            tfChips[i].setBackground(round(sel ? YELLOW : CARD, 18));
            tfChips[i].setTextColor(sel ? 0xFF111111 : MUTED);
        }
        for (int i = 0; i < rangeChips.length; i++) {
            boolean sel = i == rangeSel;
            rangeChips[i].setBackground(round(sel ? YELLOW : CARD, 18));
            rangeChips[i].setTextColor(sel ? 0xFF111111 : MUTED);
        }
    }

    private void refreshChart() { refreshChart(false); }

    private void refreshChart(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - chartAt < 5000) return;
        chartAt = now;
        long keep = History.keepFor(this);
        List<History.Candle> base = History.candlesSince(now - keep);
        List<History.Event> ev = History.events();
        chartV.setBase(base, ev, now);
        chartA.setBase(base, ev, now);
        styleChartChips();
        History.Candle last = null;
        for (History.Candle k : base) last = k;
        lastV.setText(last != null && last.hasV ? f1(last.vc) + " В" : "");
        lastV.setTextColor(last != null && last.vc >= last.vo ? CandleChart.UP : CandleChart.DOWN);
        lastA.setText(last != null && last.hasA ? f1(last.ac) + " А" : "");
        lastA.setTextColor(last != null && last.ac >= last.ao ? CandleChart.UP : CandleChart.DOWN);
        long oldest = History.oldestCandle();
        chartInfo.setText("Свеча: " + CandleChart.tfLabel(tfMs) + "  ·  в окне " + dur(chartV.span())
                + (oldest > 0 ? "  ·  история с " + new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(oldest)) : "")
                + "  ·  хранится " + (int) Prefs.num(this, Prefs.HISTORY_DAYS) + " дн.");
    }

    // ------------------------------------------------------------------ STATISTICS / WALLET

    private void buildStats(FrameLayout content) {
        LinearLayout box = panel(content, 3);

        LinearLayout pr = hbox();
        String[] names = {"Неделя", "Месяц", "Год", "Всё"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView c = chip(names[i]);
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { stMode = idx; stOffset = 0; refreshStats(); }
            });
            stChips[i] = c;
            pr.addView(c, lp(0, -2, 0, 0, i == 3 ? 0 : 6, 0));
            ((LinearLayout.LayoutParams) c.getLayoutParams()).weight = 1f;
        }
        box.addView(pr, lp(-1, -2, 0, 0, 0, 10));

        LinearLayout nav = hbox();
        nav.setGravity(Gravity.CENTER_VERTICAL);
        TextView prev = tv("◀", 20, YELLOW, true);
        prev.setPadding(dp(16), dp(6), dp(16), dp(6));
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stOffset++; refreshStats(); }
        });
        TextView next = tv("▶", 20, YELLOW, true);
        next.setPadding(dp(16), dp(6), dp(16), dp(6));
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (stOffset > 0) { stOffset--; refreshStats(); } }
        });
        stTitle = tv("", 16, TXT, true);
        stTitle.setGravity(Gravity.CENTER);
        nav.addView(prev);
        nav.addView(stTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(next);
        box.addView(nav, lp(-1, -2, 0, 0, 0, 8));

        LinearLayout w = card(box);
        w.addView(tv("💰 Кошелёк", 15, TXT, true));
        stWallet = tv("—", 32, YELLOW, true);
        w.addView(stWallet, lp(-1, -2, 0, 4, 0, 0));
        stWalletSub = tv("", 13, MUTED, false);
        w.addView(stWalletSub);
        stSplit = tv("", 14, TXT, false);
        w.addView(stSplit, lp(-1, -2, 0, 10, 0, 0));

        LinearLayout c1 = card(box);
        LinearLayout bh = hbox();
        barsTitle = tv("", 15, TXT, true);
        bh.addView(barsTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        String[] mn = {"кВт·ч", "Деньги"};
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            TextView c = chip(mn[i]);
            c.setPadding(dp(12), dp(6), dp(12), dp(6));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { stMoney = idx == 1; refreshStats(); }
            });
            stMetric[i] = c;
            bh.addView(c, lp(-2, -2, 6, 0, 0, 0));
        }
        c1.addView(bh, lp(-1, -2, 0, 0, 0, 8));
        bars = new Widgets.BarChart(this);
        c1.addView(bars, new LinearLayout.LayoutParams(-1, dp(160)));

        LinearLayout c2 = card(box);
        c2.addView(tv("Качество сети", 15, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        stGrid = tv("", 14, TXT, false);
        c2.addView(stGrid);

        LinearLayout c3 = card(box);
        c3.addView(tv("Пропадания связи", 15, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        stOutage = tv("", 14, TXT, false);
        c3.addView(stOutage);

        box.addView(tv("Сессии зарядки", 16, TXT, true), lp(-1, -2, 0, 4, 0, 8));
        sessionList = vbox();
        box.addView(sessionList);
        Button exp = pill("Экспорт сессий периода в CSV (папка «Загрузки»)", CARD2, TXT);
        exp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportCsv(); }
        });
        box.addView(exp, lp(-1, dp(48), 0, 4, 0, 0));
    }

    private static long startOfDay(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private void refreshStats() {
        long now = System.currentTimeMillis();
        String cur = Prefs.str(this, Prefs.CURRENCY);
        Locale ru = new Locale("ru");

        // period [from, to)
        long from, to;
        String title;
        Calendar cal = Calendar.getInstance();
        if (stMode == 0) {
            to = startOfDay(now) + 86400000L - stOffset * 7L * 86400000L;
            from = to - 7L * 86400000L;
            SimpleDateFormat f = new SimpleDateFormat("dd.MM", ru);
            title = f.format(new Date(from)) + " – " + f.format(new Date(to - 1));
        } else if (stMode == 1) {
            cal.setTimeInMillis(now);
            cal.set(Calendar.DAY_OF_MONTH, 1);
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
            cal.add(Calendar.MONTH, -stOffset);
            from = cal.getTimeInMillis();
            title = new SimpleDateFormat("LLLL yyyy", ru).format(new Date(from));
            cal.add(Calendar.MONTH, 1);
            to = cal.getTimeInMillis();
        } else if (stMode == 2) {
            cal.setTimeInMillis(now);
            cal.set(Calendar.DAY_OF_YEAR, 1);
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
            cal.add(Calendar.YEAR, -stOffset);
            from = cal.getTimeInMillis();
            title = new SimpleDateFormat("yyyy", ru).format(new Date(from)) + " год";
            cal.add(Calendar.YEAR, 1);
            to = cal.getTimeInMillis();
        } else {
            from = 0;
            to = Long.MAX_VALUE;
            title = "За всё время";
        }
        stTitle.setText(title);
        for (int i = 0; i < 4; i++) {
            stChips[i].setBackground(round(i == stMode ? YELLOW : CARD, 18));
            stChips[i].setTextColor(i == stMode ? 0xFF111111 : MUTED);
        }
        stMetric[0].setBackground(round(!stMoney ? YELLOW : CARD, 18));
        stMetric[0].setTextColor(!stMoney ? 0xFF111111 : MUTED);
        stMetric[1].setBackground(round(stMoney ? YELLOW : CARD, 18));
        stMetric[1].setTextColor(stMoney ? 0xFF111111 : MUTED);

        // sessions of the period, newest first
        List<History.Session> all = History.sessions();
        stShown = new ArrayList<>();
        double kwh = 0, kN = 0, kD = 0, cN = 0, cD = 0, saving = 0;
        for (History.Session s : all) {
            if (s.t0 < from || s.t0 >= to) continue;
            stShown.add(s);
            double pd = s.pDay > 0 ? s.pDay : Tariff.dayPrice(this), pn = s.pNight > 0 ? s.pNight : Tariff.nightPrice(this);
            kwh += s.kwh; kN += s.kwhNight; kD += s.kwhDay;
            cN += s.kwhNight * pn; cD += s.kwhDay * pd;
            saving += s.kwhNight * (pd - pn);
        }
        Collections.reverse(stShown);
        double total = cN + cD;
        stWallet.setText(f2(total) + " " + cur);
        stWalletSub.setText(f1(kwh) + " кВт·ч  ·  " + stShown.size() + " сесс." + (kwh > 0 ? "  ·  в среднем " + f2(total / kwh) + " " + cur + "/кВт·ч" : "")
                + (stShown.size() > 0 ? "  ·  " + f2(total / stShown.size()) + " " + cur + " за сессию" : ""));
        if (Tariff.twoZone(this)) {
            stSplit.setText("🌙 Ночь " + f1(kN) + " кВт·ч · " + f2(cN) + " " + cur + (kwh > 0 ? "  (" + Math.round(kN / kwh * 100) + " %)" : "")
                    + "\n☀ День " + f1(kD) + " кВт·ч · " + f2(cD) + " " + cur
                    + "\n💡 Ночной тариф сэкономил " + f2(saving) + " " + cur);
        } else {
            stSplit.setText("Один тариф: " + f2(Tariff.dayPrice(this)) + " " + cur + "/кВт·ч. Двухзонный тариф включается в Настройках.");
        }

        // bars: per day for week / month, per month for year / all
        int n; String[] lab; double[] vals;
        if (stMode == 0 || stMode == 1) {
            n = (int) Math.max(1, Math.round((Math.min(to, now + 86400000L) - from) / 86400000.0));
            if (stMode == 1) n = (int) Math.round((to - from) / 86400000.0);
            vals = new double[n]; lab = new String[n];
            SimpleDateFormat df = new SimpleDateFormat("dd", ru);
            for (int i = 0; i < n; i++) lab[i] = df.format(new Date(from + i * 86400000L + 3600000L));
            for (History.Session s : stShown) {
                int i = (int) ((s.t0 - from) / 86400000L);
                if (i >= 0 && i < n) vals[i] += stMoney ? Tariff.cost(this, s) : s.kwh;
            }
            barsTitle.setText((stMoney ? "Деньги по дням, " + cur : "Энергия по дням, кВт·ч"));
        } else {
            long a = from;
            if (stMode == 3) {
                cal.setTimeInMillis(now);
                cal.set(Calendar.DAY_OF_MONTH, 1);
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
                cal.add(Calendar.MONTH, -11);
                a = cal.getTimeInMillis();
            }
            n = 12;
            vals = new double[n]; lab = new String[n];
            cal.setTimeInMillis(a);
            long[] starts = new long[n + 1];
            SimpleDateFormat mf = new SimpleDateFormat("MM", ru);
            for (int i = 0; i < n; i++) {
                starts[i] = cal.getTimeInMillis();
                lab[i] = mf.format(new Date(starts[i] + 86400000L));
                cal.add(Calendar.MONTH, 1);
            }
            starts[n] = cal.getTimeInMillis();
            for (History.Session s : all) {
                for (int i = 0; i < n; i++) {
                    if (s.t0 >= starts[i] && s.t0 < starts[i + 1]) { vals[i] += stMoney ? Tariff.cost(this, s) : s.kwh; break; }
                }
            }
            barsTitle.setText((stMoney ? "Деньги по месяцам, " + cur : "Энергия по месяцам, кВт·ч")
                    + (stMode == 3 ? " (последние 12)" : ""));
        }
        bars.set(vals, lab, stMoney ? BLUE : YELLOW, stMoney ? cur : "кВт·ч");

        // grid quality (candles are kept for the retention period only)
        List<History.Candle> cs = History.candlesSince(now - History.keepFor(this));
        double mn = 1e9, mx = 0, sum = 0, mn24 = 1e9, mx24 = 0;
        int nv = 0, lowMin = 0;
        double lowV = Prefs.num(this, Prefs.LOW_V);
        for (History.Candle k : cs) {
            if (!k.hasV || k.vl < 50) continue;
            mn = Math.min(mn, k.vl); mx = Math.max(mx, k.vh); sum += k.vc; nv++;
            if (lowV > 0 && k.vl < lowV) lowMin++;
            if (k.t >= now - 86400000L) { mn24 = Math.min(mn24, k.vl); mx24 = Math.max(mx24, k.vh); }
        }
        stGrid.setText(nv == 0 ? "Данных пока нет." : "За сутки: " + f1(mn24 == 1e9 ? mn : mn24) + " – " + f1(mx24 == 0 ? mx : mx24) + " В\n"
                + "За " + (int) Prefs.num(this, Prefs.HISTORY_DAYS) + " дн.: минимум " + f1(mn) + " В · среднее " + f1(sum / nv) + " В · максимум " + f1(mx) + " В\n"
                + "Минут с напряжением ниже " + (int) lowV + " В: " + lowMin);

        // outages = "charger not answering" until "connection restored"
        List<History.Event> ev = History.events();
        long start = 0, totalOut = 0, longest = 0;
        int count = 0;
        for (History.Event e : ev) {
            if (e.title.contains("не отвечает")) { start = e.t; }
            else if (e.title.contains("Связь с зарядкой восстановлена") && start > 0) {
                long dd = e.t - start;
                count++; totalOut += dd; longest = Math.max(longest, dd);
                start = 0;
            }
        }
        boolean ongoing = start > 0 && MonitorService.running && !MonitorService.connected;
        if (ongoing) { count++; totalOut += now - start; longest = Math.max(longest, now - start); }
        stOutage.setText(count == 0 ? "Пропаданий связи не было." : "Случаев: " + count + "   ·   всего " + dur(totalOut) + "   ·   самое долгое " + dur(longest)
                + (ongoing ? "\nСейчас связи нет (с " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(start)) + ")." : "")
                + "\nПропадание связи — это отключение света, зарядки или раздачи Wi-Fi.");

        // session list
        sessionList.removeAllViews();
        if (stShown.isEmpty()) {
            sessionList.addView(tv("За этот период сессий нет. Каждая завершённая сессия сохраняет время подключения и старта, источник, энергию по зонам тарифа, деньги, ток и напряжение.", 13, MUTED, false));
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        for (int i = 0; i < stShown.size() && i < 60; i++) {
            final History.Session s = stShown.get(i);
            LinearLayout row = vbox();
            row.setBackground(round(CARD, 14));
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout top = hbox();
            top.addView(tv(f.format(new Date(s.t0)) + "  ·  " + dur(s.t1 - s.t0), 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
            top.addView(tv(f2(Tariff.cost(this, s)) + " " + cur, 14, s.reason.equals("прервана") ? RED : GREEN, true));
            row.addView(top);
            row.addView(tv(f2(s.kwh) + " кВт·ч  (🌙 " + f1(s.kwhNight) + " · ☀ " + f1(s.kwhDay) + ")  ·  ср. " + f1(s.avgA) + " А  ·  "
                    + (int) s.minV + "–" + (int) s.maxV + " В", 12, MUTED, false));
            row.addView(tv((s.source.isEmpty() ? "старт: —" : "старт: " + s.source) + "  ·  " + s.reason, 12, MUTED, false));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showSession(s); }
            });
            sessionList.addView(row, lp(-1, -2, 0, 0, 0, 8));
        }
    }

    private void showSession(History.Session s) {
        String cur = Prefs.str(this, Prefs.CURRENCY);
        SimpleDateFormat full = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
        double pd = s.pDay > 0 ? s.pDay : Tariff.dayPrice(this), pn = s.pNight > 0 ? s.pNight : Tariff.nightPrice(this);
        double hrs = Math.max(1 / 60.0, (s.t1 - s.t0) / 3600000.0);
        StringBuilder sb = new StringBuilder();
        sb.append("КОГДА\n");
        sb.append("  Подключено:      ").append(s.plugAt > 0 ? full.format(new Date(s.plugAt)) : "неизвестно (до запуска мониторинга)").append('\n');
        sb.append("  Зарядка началась: ").append(full.format(new Date(s.t0))).append('\n');
        sb.append("  Закончилась:     ").append(full.format(new Date(s.t1))).append('\n');
        sb.append("  Длительность:    ").append(dur(s.t1 - s.t0)).append('\n');
        if (s.plugAt > 0 && s.t0 > s.plugAt) sb.append("  Ожидание старта: ").append(dur(s.t0 - s.plugAt)).append('\n');
        sb.append("\nОТКУДА НАЧАЛАСЬ\n  ").append(s.source.isEmpty() ? "не определено" : s.source).append('\n');
        sb.append("ЧЕМ ЗАКОНЧИЛАСЬ\n  ").append(s.reason).append('\n');
        sb.append("\nЭНЕРГИЯ И ДЕНЬГИ\n");
        sb.append("  Всего:  ").append(f2(s.kwh)).append(" кВт·ч\n");
        sb.append("  Ночь:   ").append(f2(s.kwhNight)).append(" кВт·ч × ").append(f2(pn)).append(" = ").append(f2(s.kwhNight * pn)).append(' ').append(cur).append('\n');
        sb.append("  День:   ").append(f2(s.kwhDay)).append(" кВт·ч × ").append(f2(pd)).append(" = ").append(f2(s.kwhDay * pd)).append(' ').append(cur).append('\n');
        sb.append("  ИТОГО:  ").append(f2(s.kwhNight * pn + s.kwhDay * pd)).append(' ').append(cur).append('\n');
        sb.append("  Ночной тариф сэкономил ").append(f2(s.kwhNight * (pd - pn))).append(' ').append(cur).append('\n');
        sb.append("\nТОК И МОЩНОСТЬ\n");
        sb.append("  Ток: средний ").append(f1(s.avgA)).append(" А, максимум ").append(f1(s.maxA)).append(" А");
        if (s.setA > 0) sb.append(", задано ").append(s.setA).append(" А");
        sb.append('\n');
        sb.append("  Мощность: средняя ").append(f1(s.kwh / hrs)).append(" кВт, пик ").append(f1(s.peakKw)).append(" кВт\n");
        sb.append("\nНАПРЯЖЕНИЕ СЕТИ\n");
        sb.append("  В начале ").append(s.startV > 0 ? f1(s.startV) : "—").append(" В · минимум ").append(f1(s.minV))
                .append(" В · максимум ").append(f1(s.maxV)).append(" В · в конце ").append(s.endV > 0 ? f1(s.endV) : "—").append(" В\n");
        TextView t = tv(sb.toString(), 12, TXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle("Сессия " + new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(s.t0)))
                .setView(sv).setPositiveButton("Закрыть", null).show();
    }

    /** Writes the sessions of the shown period to Downloads as a spreadsheet-friendly CSV (semicolons, decimal comma, UTF-8 BOM). */
    private void exportCsv() {
        if (stShown.isEmpty()) { toast("Нет сессий для экспорта"); return; }
        if (Build.VERSION.SDK_INT < 29) { toast("Экспорт доступен на Android 10 и новее"); return; }
        String cur = Prefs.str(this, Prefs.CURRENCY);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("Подключено;Старт;Конец;Минут;кВт·ч;кВт·ч ночь;кВт·ч день;Цена ночь;Цена день;Сумма ").append(cur)
                .append(";Ток средний;Ток макс;Напряжение мин;Напряжение макс;Откуда;Чем закончилась\n");
        for (int i = stShown.size() - 1; i >= 0; i--) {
            History.Session s = stShown.get(i);
            double pd = s.pDay > 0 ? s.pDay : Tariff.dayPrice(this), pn = s.pNight > 0 ? s.pNight : Tariff.nightPrice(this);
            sb.append(s.plugAt > 0 ? f.format(new Date(s.plugAt)) : "").append(';').append(f.format(new Date(s.t0))).append(';')
                    .append(f.format(new Date(s.t1))).append(';').append((s.t1 - s.t0) / 60000).append(';')
                    .append(csvNum(s.kwh)).append(';').append(csvNum(s.kwhNight)).append(';').append(csvNum(s.kwhDay)).append(';')
                    .append(csvNum(pn)).append(';').append(csvNum(pd)).append(';').append(csvNum(s.kwhNight * pn + s.kwhDay * pd)).append(';')
                    .append(csvNum(s.avgA)).append(';').append(csvNum(s.maxA)).append(';').append(csvNum(s.minV)).append(';').append(csvNum(s.maxV)).append(';')
                    .append(s.source.replace(';', ',')).append(';').append(s.reason).append('\n');
        }
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            String name = "charging_sessions_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date()) + ".csv";
            v.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/csv");
            v.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
            Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            java.io.OutputStream os = getContentResolver().openOutputStream(uri);
            os.write(sb.toString().getBytes("UTF-8"));
            os.close();
            toast("Сохранено в «Загрузки»: " + name);
        } catch (Exception e) {
            toast("Не удалось сохранить: " + e.getMessage());
        }
    }

    private static String csvNum(double v) { return String.format(Locale.US, "%.2f", v).replace('.', ','); }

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
        c4.addView(tv("Тариф на электроэнергию", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        c4.addView(tv("Украина, двухзонный счётчик для населения: день 07:00–23:00 — 4,32 грн/кВт·ч, ночь 23:00–07:00 — 2,16 грн/кВт·ч (половина). "
                + "Ночной тариф работает только с двухзонным счётчиком. Цены можно изменить, старые сессии хранят цену, действовавшую на момент зарядки.", 12, MUTED, false));
        flagSwitch(c4, "Двухзонный тариф (день / ночь)", Prefs.NIGHT_ON);
        field(c4, "Цена днём, за кВт·ч", Prefs.TARIFF, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c4, "Цена ночью, за кВт·ч", Prefs.TARIFF_NIGHT, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field(c4, "Ночь начинается (ЧЧ:ММ)", Prefs.NIGHT_START, InputType.TYPE_CLASS_DATETIME);
        field(c4, "Ночь заканчивается (ЧЧ:ММ)", Prefs.NIGHT_END, InputType.TYPE_CLASS_DATETIME);
        field(c4, "Валюта", Prefs.CURRENCY, InputType.TYPE_CLASS_TEXT);
        Button ua = pill("Подставить тариф Украины", CARD2, TXT);
        ua.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                fields.get(Prefs.TARIFF).setText("4.32");
                fields.get(Prefs.TARIFF_NIGHT).setText("2.16");
                fields.get(Prefs.NIGHT_START).setText("23:00");
                fields.get(Prefs.NIGHT_END).setText("07:00");
                fields.get(Prefs.CURRENCY).setText("грн");
                toast("Подставлено. Нажмите «Сохранить» внизу.");
            }
        });
        c4.addView(ua, lp(-1, dp(46), 0, 10, 0, 0));

        LinearLayout c4b = card(box);
        c4b.addView(tv("Хранение истории", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        c4b.addView(tv("Свечи графика, события и журнал изменений старше этого срока удаляются автоматически. "
                + "Сессии и деньги (кошелёк) хранятся дольше, около двух лет.", 12, MUTED, false));
        field(c4b, "Хранить историю графика, дней", Prefs.HISTORY_DAYS, InputType.TYPE_CLASS_NUMBER);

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

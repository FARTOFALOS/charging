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
import android.graphics.drawable.RippleDrawable;
import android.animation.ValueAnimator;
import android.widget.HorizontalScrollView;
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
    static final int BG = 0xFF090D16, CARD = 0xFF121A28, CARD2 = 0xFF1C2A3D, TXT = 0xFFF4F7FF, MUTED = 0xFFA2AFC2,
            GREEN = 0xFF70E9BE, AMBER = 0xFFF3BC80, RED = 0xFFFF788E, YELLOW = 0xFF9BC5FF, BLUE = 0xFF9BC5FF, GREY = 0xFF54677F;
    static final String[] TAB_NAME = {"Пульт", "Графики", "История", "Деньги", "Ещё"};
    static final int[] NAV_PANELS = {0, 2, 5, 3, 4};
    static final int[] NAV_ICONS = {0, 4, 5, 6, 3};
    /** Settings a debug/provisioning intent may set (never automations, limits or Telegram). */
    static final String[] EXTRA_KEYS = {Prefs.IP, Prefs.DEV_ID, Prefs.VERSION, Prefs.DP_CURRENT, Prefs.CURRENT_SCALE,
            Prefs.THRESHOLD, Prefs.DP_STATE, Prefs.STATE_ERROR, Prefs.DP_VOLTAGE, Prefs.DP_FAULT, Prefs.ALARM_MODE};

    private final Handler h = new Handler(Looper.getMainLooper());
    private final FrameLayout[] panels = new FrameLayout[6];
    private final TextView[] tabViews = new TextView[5];
    private final Widgets.NavIcon[] navIcons = new Widgets.NavIcon[5];
    private boolean resumed;
    private static final int REQ_EXPORT_BACKUP = 4094;
    private TextView connectionText, hCurrent, hEvent, hCommand, hCost;
    private Button homeAction, homeApplyCurrent, homeGoal;
    private SeekBar homeCurrentSlider;
    private TextView homeSetpoint, homeCurrentHint;
    private int homeCurrentMin, homeCurrentMax, homeCurrentDp = -1;
    private boolean homeCurrentEdited, homeCurrentDragging, homeCurrentCanApply;
    /** Away from home with «Управление через облако» on, and the last poll found the station online. */
    private boolean viaCloud;
    static final String CLOUD_NOTE = "Команда уйдёт через облако Tuya. Перед отправкой приложение заново прочитает станцию; при зарядке ток снижается по 1 А. Результат подтверждает ответ станции.";
    private Widgets.EnergyDial energyDial;
    private TextView powerUnit;
    private String hapticResultId = "";
    private final ControlHaptics haptics = new ControlHaptics();
    private View homeMeasurements;
    private TextView gridValue, phaseDetail;
    private int tab = 0;
    private int startTab = -1;
    private int rangeHours = 6;
    private TextView scenarioStatus;
    private int shownEvents = -1;
    private int moreSub = 0;

    // home
    private View dot;
    private TextView hTitle, hSub, mPow, mTemp, mEnergy, mTime, modeDesc, modeVoice, modeMelody, sessText, sessEst;
    private CandleChart homeChart;
    private long homeChartAt = 0;
    private LinearLayout sessCard;
    private ProgressBar sessBar;
    private Button toggleBtn, silenceBtn;
    private Switch modeSw;
    private Pult.Glow glow;
    /** Translucent card: the background light shows through. */
    static final int GLASS = 0x0DFFFFFF;
    private LinearLayout soundHolder;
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
    private CandleChart chartV, chartA, chartPower, chartTemp;
    private TextView lastV, lastA, chartInfo;
    static final long[] TFS = {60000L, 5 * 60000L, 15 * 60000L, 30 * 60000L, 3600000L, 4 * 3600000L};
    static final String[] RANGE_NAMES = {"6 ч", "12 ч", "24 ч", "3 д", "Неделя", "Ночь", "Всё"};
    private final TextView[] tfChips = new TextView[6];
    private final TextView[] rangeChips = new TextView[7];
    private long tfMs = 5 * 60000L;
    private int rangeSel = 0;
    private long chartAt = 0;
    private boolean lineMode;
    private long statsAt;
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

    /** "обновлено 14:20 (12 мин назад) · следующее через 17:42": the last cloud poll and a countdown to the next. */
    static String cloudTimer(long now) {
        long at = MonitorService.cloudPolledAt, next = MonitorService.cloudNextAt;
        if (at <= 0) return "жду первого опроса";
        long ago = Math.max(0, now - at), left = next - now;
        String s = "обновлено " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(at))
                + (ago < 60000 ? " (только что)" : " (" + ago / 60000 + " мин назад)");
        if (next > 0 && left > 0) s += String.format(Locale.US, " · следующее через %d:%02d", left / 60000, left / 1000 % 60);
        else if (next > 0) s += " · опрашиваю…";
        return s;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.migrate(this);
        History.init(this);
        applyExtras(getIntent());
        getWindow().setStatusBarColor(0xFF05060A);
        getWindow().setNavigationBarColor(0xFF05060A);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        glow = new Pult.Glow();
        root.setBackground(glow);

        LinearLayout brand = hbox();
        brand.setGravity(Gravity.CENTER_VERTICAL);
        brand.setPadding(dp(21), dp(10), dp(21), dp(10));
        TextView title = tv(isPreview() ? "Зарядка · демо" : "Зарядка", 20, TXT, true);
        title.setLetterSpacing(-.025f);
        brand.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (isPreview()) root.addView(brand);

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        buildHome(content);
        buildControl(content);
        buildChart(content);
        buildStats(content);
        buildMore(content);
        buildLog(content);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xB305060A);
        nav.setPadding(dp(10), dp(4), dp(10), dp(3));
        View navRule = new View(this);
        navRule.setBackgroundColor(0xFF1C293A);
        root.addView(navRule, new LinearLayout.LayoutParams(-1, dp(1)));
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            TextView t = tv(TAB_NAME[i], 11, MUTED, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(2), dp(7), dp(2), dp(7));
            navIcons[i] = new Widgets.NavIcon(NAV_ICONS[i], dp(22), MUTED);
            t.setCompoundDrawables(null, navIcons[i], null, null);
            t.setCompoundDrawablePadding(dp(5));
            t.setContentDescription(TAB_NAME[i]);
            t.setOnClickListener(v -> showTab(NAV_PANELS[idx]));
            tabViews[i] = t;
            nav.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        MonitorService.createChannels(this);
        if (!isPreview() && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (b != null) moreSub = b.getInt("more_sub", moreSub);
        showTab(startTab >= 0 ? startTab : b == null ? 0 : b.getInt("selected_panel", 0));
        SharedPreferences prefs = Prefs.get(this);
        if (!isPreview() && !MonitorService.running && prefs.getBoolean("monitor_requested", false)) {
            startMonitoring(prefs.getBoolean("observe_only", false));
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        applyExtras(i);
        if (isPreview() && startTab >= 0) showTab(startTab);
        else if (Intent.ACTION_MAIN.equals(i.getAction()) || MonitorService.ACTION_OPEN_NOW.equals(i.getAction())) {
            showTab(0);
            View dashboard = panels[0].getChildAt(0);
            if (dashboard instanceof ScrollView) dashboard.scrollTo(0, 0);
        }
    }

    @Override protected void onResume() { super.onResume(); MonitorService.refreshRemote(); resumed = true; h.removeCallbacks(refresh); h.post(refresh); updateDndUi(); Updater.onResume(this); }
    @Override protected void onPause() { super.onPause(); resumed = false; h.removeCallbacks(refresh); if (energyDial != null) energyDial.stopAnimation(); Updater.onPause(this); }
    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); out.putInt("selected_panel", tab); out.putInt("more_sub", moreSub); }

    @Override public void onBackPressed() {
        if (tab != 0) showTab(0);
        else super.onBackPressed();
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            try {
                acknowledgeHaptic();
                if (tab == 0) refreshHome();
                if (tab == 1) refreshControl();
                if (tab == 2) refreshChart();
                if (tab == 3 && System.currentTimeMillis() - statsAt >= 10000) refreshStats();
                if (tab == 5) refreshLog();
                if (tab == 4) {
                    if (moreSub == 0) refreshEvents(false);
                    if (moreSub == 1) refreshData();
                }
            } catch (RuntimeException e) {
                android.util.Log.e("ChargeWatch", "UI refresh failed", e);
            }
            if (resumed) h.postDelayed(this, 1000);
        }
    };

    private void showTab(int i) {
        if (i < 0 || i >= panels.length) i = 0;
        tab = i;
        for (int k = 0; k < panels.length; k++) panels[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
        int nav = i == 0 ? 0 : i == 2 ? 1 : i == 5 ? 2 : i == 3 ? 3 : 4;
        for (int k = 0; k < tabViews.length; k++) {
            tabViews[k].setTextColor(k == nav ? BLUE : MUTED);
            tabViews[k].setBackground(new RippleDrawable(ColorStateList.valueOf(0x229BC5FF),
                    k == nav ? round(0xFF182438, 16) : round(0x00000000, 16), round(0xFFFFFFFF, 16)));
            navIcons[k].setTint(k == nav ? BLUE : MUTED);
            tabViews[k].setSelected(k == nav);
        }
        if (i != 0 && energyDial != null) energyDial.stopAnimation();
        if (i == 0) refreshHome();
        if (i == 1) refreshControl();
        if (i == 2) refreshChart();
        if (i == 3) refreshStats();
        if (i == 4) showMore(moreSub);
        if (i == 5) { logAt = 0; refreshLog(); }
    }

    private void historyTabs(LinearLayout parent, int selected) {
        LinearLayout row = hbox();
        String[] labels = {"Сессии", "Графики", "События"};
        for (int j = 0; j < labels.length; j++) {
            final int n = j;
            Button button = pill(labels[j], j == selected ? BLUE : CARD2, j == selected ? BG : TXT);
            button.setTextSize(13);
            button.setOnClickListener(v -> { if (n == 2) { moreSub = 0; showTab(4); } else showTab(n == 0 ? 3 : 2); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1);
            lp.setMargins(j == 0 ? 0 : dp(6), 0, 0, 0);
            row.addView(button, lp);
        }
        parent.addView(row, lp(-1, -2, 0, 0, 0, 14));
    }

    // ------------------------------------------------------------------ HOME

    // ---- Пульт (redesign): status line, live instrument panel, history chart, current setpoint, one action.
    private Pult.NowPanel nowPanel;
    private TextView cpText, cpScenario;
    private Pult.TrendChart trend;
    private final TextView[] metricChips = new TextView[3];
    private final TextView[] homeTfChips = new TextView[5];
    private final TextView[] unitChips = new TextView[2];
    private LinearLayout customRow;
    private EditText customInput;
    private TextView sessLine, tempText;
    private int homeTf = 0, customValue = 45;
    private boolean customHours;
    private long trendAt;
    static final int PULT_CYAN = 0xFF62E6FF, PULT_AMBER = 0xFFFFC46B;

    private void buildHome(FrameLayout content) {
        LinearLayout box = panel(content, 0);

        LinearLayout header = hbox();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout status = vbox();
        LinearLayout statusRow = hbox();
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        dot = new View(this);
        dot.setBackground(oval(GREY));
        statusRow.addView(dot, lp(dp(8), dp(8), 0, 0, 8, 0));
        hTitle = tv("Мониторинг выключен", 15, TXT, true);
        statusRow.addView(hTitle);
        status.addView(statusRow);
        sessLine = tv("", 12, MUTED, false);
        status.addView(sessLine, lp(-2, -2, 16, 2, 0, 0));
        status.setOnClickListener(v -> showTab(3));
        header.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout right = vbox();
        right.setGravity(Gravity.END);
        tempText = tv("", 12, MUTED, false);
        tempText.setGravity(Gravity.END);
        tempText.setSingleLine(true);
        right.addView(tempText, lp(-2, -2, 0, 0, 0, 0));
        connectionText = tv("", 12, MUTED, false);
        connectionText.setGravity(Gravity.END);
        connectionText.setOnClickListener(view -> {
            if (MonitorService.remote) { MonitorService.refreshRemote(); toast("Запрос показаний Tuya"); return; }
            if (!MonitorService.running || !MonitorService.observationOnly) return;
            confirm("Разрешить управление?", "После переключения доступны ручные команды и включённые сценарии.",
                    () -> startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_ALLOW_CONTROL)));
        });
        right.addView(connectionText, lp(-2, -2, 0, 2, 0, 0));
        header.addView(right);
        box.addView(header, lp(-1, -2, 4, 2, 4, 6));
        hSub = tv("", 13, AMBER, false);
        box.addView(hSub, lp(-1, -2, 4, 0, 4, 8));

        LinearLayout panelCard = vbox();
        panelCard.setPadding(dp(16), dp(12), dp(16), dp(10));
        panelCard.setBackground(round(GLASS, 22));
        nowPanel = new Pult.NowPanel(this);
        nowPanel.setOnPick(i -> { if (bigTrend != null) { bigTrend.setMetric(i); bigAt = 0; styleBigChips(); } showTab(2); });
        nowPanel.setOnHold(() -> { haptics.confirmed(this); showConstantPower(); });
        panelCard.addView(nowPanel, new LinearLayout.LayoutParams(-1, -2));
        cpText = tv("", 12, MUTED, false);
        cpText.setOnClickListener(v -> showConstantPower());
        cpText.setVisibility(View.GONE);
        panelCard.addView(cpText, lp(-1, -2, 0, 6, 0, 0));
        box.addView(panelCard, lp(-1, -2, 0, 0, 0, 10));

        LinearLayout chartCard = vbox();
        chartCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        chartCard.setBackground(round(GLASS, 22));
        LinearLayout metrics = hbox();
        String[] mNames = {"Ток", "Сеть", "кВт"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView chipView = chip(mNames[i]);
            chipView.setOnClickListener(v -> { trend.setMetric(idx); styleMetricChips(); });
            metricChips[i] = chipView;
            metrics.addView(chipView, new LinearLayout.LayoutParams(0, dp(34), 1));
        }
        chartCard.addView(metrics);
        LinearLayout tfs = hbox();
        String[] tfNames = {"15м", "1ч", "6ч", "Сессия", "Своё"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            TextView chipView = chip(tfNames[i]);
            chipView.setOnClickListener(v -> { homeTf = idx; customRow.setVisibility(idx == 4 ? View.VISIBLE : View.GONE); trendAt = 0; styleTfChips(); refreshTrend(); });
            homeTfChips[i] = chipView;
            tfs.addView(chipView, new LinearLayout.LayoutParams(0, dp(32), 1));
        }
        chartCard.addView(tfs, lp(-1, -2, 0, 6, 0, 0));
        customRow = hbox();
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        customRow.addView(tv("Последние", 12, MUTED, true));
        customInput = new EditText(this);
        customInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        customInput.setText(String.valueOf(customValue));
        customInput.setTextColor(TXT);
        customInput.setTextSize(15);
        customInput.setGravity(Gravity.CENTER);
        customInput.setBackground(round(0xFF060A10, 10));
        customInput.setContentDescription("Длина периода графика");
        customInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                try { int v = Integer.parseInt(s.toString().trim()); if (v > 0) { customValue = Math.min(999, v); trendAt = 0; refreshTrend(); styleTfChips(); } }
                catch (NumberFormatException ignored) { }
            }
        });
        customRow.addView(customInput, lp(dp(72), dp(36), 8, 0, 8, 0));
        String[] units = {"мин", "ч"};
        for (int i = 0; i < 2; i++) {
            final boolean hours = i == 1;
            TextView chipView = chip(units[i]);
            chipView.setOnClickListener(v -> { customHours = hours; trendAt = 0; styleTfChips(); refreshTrend(); });
            unitChips[i] = chipView;
            customRow.addView(chipView, new LinearLayout.LayoutParams(dp(52), dp(32)));
        }
        customRow.setVisibility(View.GONE);
        chartCard.addView(customRow, lp(-1, -2, 0, 8, 0, 0));
        trend = new Pult.TrendChart(this);
        trend.setHeightDp(170);
        chartCard.addView(trend, lp(-1, -2, 0, 6, 0, 0));
        buildHomeCurrent(chartCard);
        box.addView(chartCard, lp(-1, -2, 0, 0, 0, 10));
        styleMetricChips();
        styleTfChips();

        homeAction = pill("Включить мониторинг", BLUE, BG);
        homeAction.setOnClickListener(v -> primaryAction());
        homeAction.setOnLongClickListener(v -> {
            if (MonitorService.running || isPreview()) return false;
            startMonitoring(true);
            return true;
        });
        // Main action and monitoring switch share one row so the Pult fits without scrolling.
        LinearLayout actions = hbox();
        homeAction.setTextSize(13);
        homeAction.setSingleLine(true);
        homeAction.setPadding(dp(4), 0, dp(4), 0);
        homeAction.setMinWidth(0); homeAction.setMinimumWidth(0);
        actions.addView(homeAction, new LinearLayout.LayoutParams(0, dp(46), 1));
        toggleBtn = pill("Включить мониторинг", CARD2, TXT);
        toggleBtn.setOnClickListener(v -> onToggle());
        toggleBtn.setTextSize(13);
        toggleBtn.setSingleLine(true);
        toggleBtn.setPadding(dp(6), 0, dp(6), 0);
        toggleBtn.setMinWidth(0); toggleBtn.setMinimumWidth(0);
        LinearLayout.LayoutParams tgl = new LinearLayout.LayoutParams(0, dp(46), 1);
        tgl.leftMargin = dp(8);
        actions.addView(toggleBtn, tgl);
        box.addView(actions, lp(-1, -2, 0, 0, 0, 0));
        silenceBtn = pill("Выключить звук тревоги", RED, BG);
        silenceBtn.setOnClickListener(v -> Sound.stop());
        box.addView(silenceBtn, lp(-1, -2, 0, 8, 0, 0));
        silenceBtn.setVisibility(View.GONE);
        hCommand = tv("", 12, MUTED, false);
        box.addView(hCommand, lp(-1, -2, 4, 8, 4, 0));

        // Last charging start and stop: two short lines, no title (the ▲ ▼ marks say it).
        LinearLayout journal = vbox();
        journal.setBackground(round(GLASS, 18));
        journal.setPadding(dp(14), dp(9), dp(14), dp(9));
        hEvent = tv("", 13, MUTED, false);
        hEvent.setLineSpacing(dp(2), 1f);
        journal.addView(hEvent);
        journal.setOnClickListener(v -> showTab(5));
        box.addView(journal, lp(-1, -2, 0, 8, 0, 12));

        soundHolder = vbox();   // shown in Ещё → Настройки, not on the Pult
        LinearLayout mode = card(soundHolder);
        mode.addView(tv("Как сообщать о событиях", 15, TXT, true));
        LinearLayout mrow = hbox();
        mrow.setGravity(Gravity.CENTER_VERTICAL);
        modeVoice = tv("Голос", 14, TXT, true);
        modeMelody = tv("Мелодия", 14, MUTED, false);
        modeSw = new Switch(this);
        modeSw.setChecked(Prefs.melodyMode(this));
        modeSw.setOnCheckedChangeListener((v, melody) -> {
            if (modeBinding) return;
            Prefs.get(MainActivity.this).edit().putString(Prefs.ALARM_MODE, melody ? "melody" : "voice").apply();
            Sound.stop();
            updateModeUi();
        });
        mrow.addView(modeVoice);
        mrow.addView(modeSw, lp(-2, -2, 12, 0, 12, 0));
        mrow.addView(modeMelody);
        mode.addView(mrow, lp(-1, -2, 0, 10, 0, 6));
        modeDesc = tv("", 13, MUTED, false);
        mode.addView(modeDesc);
        flagSwitch(mode, "Вибрация управления", Prefs.CONTROL_HAPTICS);
        mode.addView(tv("Скорость речи", 13, MUTED, true), lp(-1, -2, 0, 12, 0, 4));
        LinearLayout rates = hbox();
        String[] rNames = {"Медленно", "Спокойно", "Обычно"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView c = chip(rNames[i]);
            rateChips[i] = c;
            c.setOnClickListener(v -> { Prefs.get(this).edit().putFloat(Sound.PREF_RATE, RATES[idx]).apply(); Sound.applyVoice(this); styleRateChips(); testSound(); });
            rates.addView(c, new LinearLayout.LayoutParams(0, dp(34), 1));
        }
        mode.addView(rates);
        styleRateChips();
        voiceLabel = tv("", 13, MUTED, false);
        mode.addView(voiceLabel, lp(-1, -2, 0, 10, 0, 0));
        Button nextVoice = pill("Другой голос", CARD2, TXT);
        nextVoice.setOnClickListener(v -> {
            java.util.List<String> list = Sound.voices();
            if (list.isEmpty()) { Sound.warmUp(this); toast("Голоса загружаются, нажмите ещё раз"); return; }
            int k = list.indexOf(Sound.currentVoice());
            Prefs.get(this).edit().putString(Sound.PREF_VOICE, list.get((k + 1) % list.size())).apply();
            Sound.applyVoice(this);
            updateVoiceLabel();
            Sound.stop();
            Sound.speak(this, "This is a test. Voice alerts are on.");
        });
        Button test = pill("Проверить звук", CARD2, TXT);
        test.setOnClickListener(v -> testSound());
        LinearLayout vrow = hbox();
        vrow.addView(nextVoice, new LinearLayout.LayoutParams(0, dp(44), 1));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, dp(44), 1);
        tl.leftMargin = dp(8);
        vrow.addView(test, tl);
        mode.addView(vrow, lp(-1, -2, 0, 8, 0, 0));
        nextVoice.setTextSize(14); test.setTextSize(14); test.setSingleLine(true); nextVoice.setSingleLine(true);
        Sound.onReady = this::updateVoiceLabel;
        Sound.warmUp(this);
        updateModeUi();

        LinearLayout dndCard = card(soundHolder);
        dndCard.addView(tv("Тревоги при «Не беспокоить»", 15, TXT, true));
        dndText = tv("", 13, MUTED, false);
        dndCard.addView(dndText, lp(-1, -2, 0, 6, 0, 0));
        dndBtn = pill("Разрешить", CARD2, TXT);
        dndBtn.setOnClickListener(v -> {
            try { startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); }
            catch (Exception e) { toast("Откройте вручную: Настройки → Уведомления → Не беспокоить"); }
        });
        dndCard.addView(dndBtn, lp(-1, dp(44), 0, 10, 0, 0));
        updateDndUi();
    }

    private static final float[] RATES = {0.65f, 0.8f, 1.0f};
    private final TextView[] rateChips = new TextView[3];
    private TextView voiceLabel, dndText;
    private Button dndBtn;

    private void styleRateChips() {
        float r = Prefs.get(this).getFloat(Sound.PREF_RATE, 0.8f);
        for (int i = 0; i < 3; i++) {
            boolean on = Math.abs(RATES[i] - r) < 0.01f;
            rateChips[i].setTextColor(on ? PULT_CYAN : MUTED);
            rateChips[i].setBackground(on ? round(0x2662E6FF, 17) : null);
        }
    }

    private void updateVoiceLabel() {
        if (voiceLabel == null) return;
        java.util.List<String> list = Sound.voices();
        String cur = Sound.currentVoice();
        int k = list.indexOf(cur);
        voiceLabel.setText(cur.isEmpty() || k < 0 ? "Голос: системный" : "Голос " + (k + 1) + " из " + list.size() + (Sound.female(cur) ? " · женский" : ""));
    }

    private void updateDndUi() {
        if (dndText == null) return;
        boolean ok = getSystemService(android.app.NotificationManager.class).isNotificationPolicyAccessGranted();
        dndText.setText(ok ? "Разрешено: уведомления о сбоях приходят и при «Не беспокоить»."
                : "Сейчас «Не беспокоить» может заглушить уведомление. Разрешите доступ в настройках телефона.");
        dndBtn.setVisibility(ok ? View.GONE : View.VISIBLE);
        MonitorService.createChannels(this);
        updateVoiceLabel();
    }

    private long onOffAt;

    /** Two lines from History: when charging last switched on and when it last stopped, with times. */
    private CharSequence lastOnOff(long now) {
        History.Event on = null, off = null;
        for (History.Event e : History.events()) {
            String t = e.title == null ? "" : e.title;
            boolean isOn = t.startsWith("Зарядка началась") || t.startsWith("Зарядка возобновилась");
            boolean isOff = t.startsWith("Зарядка завершена") || t.startsWith("Ток упал") || t.startsWith("Станция не отвечает")
                    || t.startsWith("Станция сообщила: автомобиль отключён") || t.contains("Ошибка зарядки") || t.contains("Неисправность зарядки");
            if (isOn && (on == null || e.t > on.t)) on = e;
            if (isOff && (off == null || e.t > off.t)) off = e;
        }
        if (on == null && off == null) return "Включений и выключений ещё не записано";
        StringBuilder b = new StringBuilder();
        History.Event first = on != null && (off == null || on.t >= off.t) ? on : off, second = first == on ? off : on;
        for (History.Event e : new History.Event[]{first, second}) {
            if (e == null) continue;
            if (b.length() > 0) b.append('\n');
            boolean today = new SimpleDateFormat("ddMMyy", Locale.US).format(new Date(e.t)).equals(new SimpleDateFormat("ddMMyy", Locale.US).format(new Date(now)));
            b.append(e == on ? "▲ " : "▼ ")
             .append(new SimpleDateFormat(today ? "HH:mm" : "dd.MM HH:mm", Locale.US).format(new Date(e.t)))
             .append(" · ").append(e.title);
        }
        return b.toString();
    }

    private void styleMetricChips() {
        int[] colors = {PULT_CYAN, 0xFFB9A2FF, 0xFFE2E8F2};
        for (int i = 0; i < 3; i++) {
            boolean on = trend != null && trend.metric() == i;
            metricChips[i].setTextColor(on ? colors[i] : MUTED);
            metricChips[i].setBackground(round(on ? 0xFF1A2230 : 0x00000000, 14));
        }
        trendAt = 0;
        refreshTrend();
    }

    private void styleTfChips() {
        for (int i = 0; i < 5; i++) {
            boolean on = homeTf == i;
            homeTfChips[i].setText(i == 4 && on ? customValue + (customHours ? "ч" : "м") : new String[]{"15м", "1ч", "6ч", "Сессия", "Своё"}[i]);
            homeTfChips[i].setTextColor(on ? PULT_CYAN : MUTED);
            homeTfChips[i].setBackground(round(on ? 0x2962E6FF : 0x00000000, 14));
        }
        for (int i = 0; i < 2; i++) {
            boolean on = customHours == (i == 1);
            unitChips[i].setTextColor(on ? PULT_CYAN : MUTED);
            unitChips[i].setBackground(round(on ? 0x2962E6FF : 0x00000000, 14));
        }
    }

    /** Window of the home chart in ms, ending now. */
    private long trendSpan(long now) {
        if (homeTf == 0) return 15 * 60000L;
        if (homeTf == 1) return 3600000L;
        if (homeTf == 2) return 6 * 3600000L;
        if (homeTf == 4) return Math.max(60000L, Math.min(48 * 3600000L, customValue * (customHours ? 3600000L : 60000L)));
        long session = sessionMs(now);
        return session > 0 ? Math.max(10 * 60000L, session) : 6 * 3600000L;
    }

    /** Session length from the station's charge timer (DP 120, "HH:MM"), or 0 when unknown. */
    private long sessionMs(long now) {
        TelemetrySnapshot reading = MonitorService.telemetry;
        Object value = reading.values.get("120");
        if (value == null || MonitorService.liveSource.isEmpty()) return 0;
        String[] parts = String.valueOf(value).split(":");
        try {
            if (parts.length >= 2) return (Long.parseLong(parts[0].trim()) * 60 + Long.parseLong(parts[1].trim())) * 60000L
                    + (parts.length >= 3 ? Long.parseLong(parts[2].trim()) * 1000L : 0);
        } catch (NumberFormatException ignored) { }
        return 0;
    }

    private void refreshTrend() {
        if (trend == null) return;
        long now = System.currentTimeMillis();
        if (now - trendAt < 5000) return;
        trendAt = now;
        long span = trendSpan(now);
        trend.setLimits(homeCurrentMax > 0 ? homeCurrentMax : 32, Prefs.num(this, Prefs.LOW_V), Prefs.num(this, Prefs.HIGH_V));
        trend.setData(now - span, now, History.candlesSince(now - span - History.BUCKET), History.recentSamples(), History.gapsSince(now - span));
    }

    private void buildHomeCurrent(LinearLayout container) {
        LinearLayout block = vbox();
        View rule = new View(this);
        rule.setBackgroundColor(0x12FFFFFF);
        block.addView(rule, lp(-1, 1, 0, 8, 0, 8));
        LinearLayout row = hbox();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = vbox();
        labels.addView(tv("Установка", 12, MUTED, true));
        homeSetpoint = tv("— А", 20, PULT_AMBER, true);
        labels.addView(homeSetpoint);
        row.addView(labels, lp(dp(84), -2, 0, 0, 4, 0));
        Button minus = pill("−", CARD2, TXT);
        minus.setMinWidth(0); minus.setMinimumWidth(0); minus.setPadding(0, 0, 0, 0);
        minus.setContentDescription("Уменьшить ток на 1 А");
        minus.setOnClickListener(v -> nudgeCurrent(-1));
        row.addView(minus, new LinearLayout.LayoutParams(dp(44), dp(44)));
        homeCurrentSlider = new SeekBar(this);
        homeCurrentSlider.setContentDescription("Задать ток зарядки, в амперах");
        homeCurrentSlider.setProgressTintList(ColorStateList.valueOf(PULT_AMBER));
        homeCurrentSlider.setThumbTintList(ColorStateList.valueOf(0xFFFFF6E6));
        row.addView(homeCurrentSlider, new LinearLayout.LayoutParams(0, dp(44), 1));
        Button plus = pill("+", CARD2, TXT);
        plus.setMinWidth(0); plus.setMinimumWidth(0); plus.setPadding(0, 0, 0, 0);
        plus.setContentDescription("Увеличить ток на 1 А");
        plus.setOnClickListener(v -> nudgeCurrent(1));
        row.addView(plus, new LinearLayout.LayoutParams(dp(44), dp(44)));
        block.addView(row);
        LinearLayout footer = hbox();
        footer.setGravity(Gravity.CENTER_VERTICAL);
        homeCurrentHint = tv("", 12, MUTED, false);
        footer.addView(homeCurrentHint, new LinearLayout.LayoutParams(0, -2, 1));
        homeApplyCurrent = pill("Применить", PULT_AMBER, 0xFF2A1C05);
        homeApplyCurrent.setTextSize(13);
        homeApplyCurrent.setOnClickListener(v -> applyHomeCurrent());
        footer.addView(homeApplyCurrent, lp(-2, dp(40), 8, 0, 0, 0));
        block.addView(footer, lp(-1, -2, 0, 4, 0, 0));
        container.addView(block);

        homeCurrentSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (!user) return;
                homeCurrentEdited = true;
                haptics.tick(MainActivity.this);
                refreshHome();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { homeCurrentDragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) { homeCurrentDragging = false; refreshHome(); }
        });
    }

    private void nudgeCurrent(int delta) {
        if (!homeCurrentSlider.isEnabled()) return;
        int p = Math.max(0, Math.min(homeCurrentSlider.getMax(), homeCurrentSlider.getProgress() + delta));
        homeCurrentSlider.setProgress(p);
        homeCurrentEdited = true;
        haptics.tick(this);
        refreshHome();
    }

    private void refreshHomeCurrent(double amps, double set, boolean fresh, boolean currentFresh,
                                    boolean controllable, int[] spec, long now) {
        TelemetrySnapshot snapshot = MonitorService.telemetry;
        int cap = spec == null ? 0 : (int) Math.min(spec[2], Prefs.num(this, Prefs.MAX_AMPS));
        int min = spec == null ? 0 : spec[1], dpId = spec == null ? -1 : spec[0];
        boolean range = spec != null && cap >= min;
        boolean known = spec != null && (viaCloud || snapshot.fresh("113", now)) && Double.isFinite(set);
        if (homeCurrentDp != dpId || homeCurrentMax != cap || homeCurrentMin != min) {
            homeCurrentEdited = false;
            homeCurrentDragging = false;
            homeCurrentDp = dpId; homeCurrentMax = cap; homeCurrentMin = min;
            homeCurrentSlider.setMax(Math.max(0, cap - min));
        }
        boolean adjustable = range && known && controllable;
        if (!fresh || !range) homeCurrentEdited = false;
        if (!homeCurrentDragging && !homeCurrentEdited && range && Double.isFinite(set))
            homeCurrentSlider.setProgress(Math.max(0, Math.min(cap - min, (int) set - min)));
        int requested = min + homeCurrentSlider.getProgress();
        boolean edited = homeCurrentEdited && range && known && requested != set;
        homeCurrentCanApply = adjustable && edited && !homeCurrentDragging;
        homeCurrentSlider.setEnabled(adjustable);
        homeCurrentSlider.setAlpha(adjustable ? 1f : .55f);
        homeApplyCurrent.setVisibility(homeCurrentCanApply ? View.VISIBLE : View.GONE);
        homeSetpoint.setText(range && (edited || Double.isFinite(set)) ? (edited ? requested : (int) set) + " А" : "— А");
        String hint = !fresh ? "Ожидаем свежие данные"
                : MonitorService.observationOnly ? "Только наблюдение"
                : spec == null || !known ? "Диапазон ещё не получен"
                : !range ? "Задайте предел линии"
                : !controllable ? "Управление временно недоступно"
                : edited ? "Сейчас на станции " + (int) set + " А" : "";
        homeCurrentHint.setText(hint);
        homeCurrentHint.setVisibility(hint.isEmpty() && !homeCurrentCanApply ? View.GONE : View.VISIBLE);
        boolean configureLimit = fresh && known && !range && !MonitorService.observationOnly;
        homeCurrentHint.setOnClickListener(configureLimit ? v -> { moreSub = 2; showTab(4); } : null);
        homeCurrentHint.setTextColor(configureLimit ? BLUE : MUTED);
    }

    private void applyHomeCurrent() {
        if (!homeCurrentCanApply) return;
        final int amps = homeCurrentMin + homeCurrentSlider.getProgress();
        final String dpId = String.valueOf(homeCurrentDp);
        confirm("Задать " + amps + " А?", (viaCloud ? CLOUD_NOTE : "Станция получит новый предел тока.") + constantPowerPauseNote(), () -> {
            homeCurrentEdited = false;
            if (isPreview()) { toast("Демонстрация: команда станции не отправлялась"); refreshHome(); return; }
            send("Ток " + amps + " А", dpId, amps);
            refreshHome();
        });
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
                ? "При сбое мелодия звучит до отключения в приложении или уведомлении."
                : "Телефон озвучит событие один раз.");
    }

    private void testSound() {
        Sound.stop();
        if (Prefs.melodyMode(this)) Sound.melody(this, true);
        else Sound.speak(this, "This is a test. Voice alerts are on.");
    }

    private void onToggle() {
        if (isPreview()) { toast("Демонстрационная версия"); return; }
        if (MonitorService.running) {
            startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_STOP));
            return;
        }
        startMonitoring(false);
    }

    private void startMonitoring(boolean observationOnly) {
        if (Prefs.str(this, Prefs.DEV_ID).trim().isEmpty() ||
                Prefs.str(this, Prefs.KEY).getBytes(java.nio.charset.StandardCharsets.UTF_8).length != 16) {
            Toast.makeText(this, "Откройте «Ещё → Настройки»: нужны Device ID и local key из 16 символов", Toast.LENGTH_LONG).show();
            showTab(4);
            showMore(2);
            return;
        }
        Intent start = new Intent(this, MonitorService.class);
        if (observationOnly) start.setAction(MonitorService.ACTION_OBSERVE);
        startForegroundService(start);
    }

    private TextView homeStat(LinearLayout row, String label) {
        LinearLayout column = vbox();
        column.setPadding(0, 0, dp(8), 0);
        column.addView(tv(label, 11, MUTED, false));
        TextView value = tv("—", 14, TXT, true);
        column.addView(value, lp(-1, -2, 0, 4, 0, 0));
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        return value;
    }

    private boolean fresh() {
        return MonitorService.running && MonitorService.connected
                && MonitorService.telemetry.isFresh(System.currentTimeMillis());
    }

    private String observedState(long now) {
        TelemetrySnapshot reading = MonitorService.telemetry;
        String key = Prefs.str(this, Prefs.DP_STATE);
        return reading.fresh(key, now) ? String.valueOf(reading.values.get(key)) : "";
    }

    private boolean canStart(String state) {
        return "connect".equals(state) || "wait_charing".equals(state) || "finish".equals(state);
    }

    private void refreshHome() {
        if (isPreview()) PreviewState.refresh();
        long now = System.currentTimeMillis();
        TelemetrySnapshot reading = MonitorService.telemetry;
        long age = reading.receivedAt == 0 ? Long.MAX_VALUE : Math.max(0, now - reading.receivedAt);
        boolean running = MonitorService.running, fresh = fresh(), hasReading = running && reading.receivedAt > 0;
        String state = observedState(now);
        TelemetrySnapshot view = MonitorService.cloudView;
        viaCloud = MonitorService.cloudControl(this) && Boolean.TRUE.equals(MonitorService.cloudOnline) && !view.values.isEmpty();
        if (viaCloud) state = String.valueOf(view.values.get(Prefs.str(this, Prefs.DP_STATE)));
        String currentKey = Prefs.str(this, Prefs.DP_CURRENT);
        double amps = reading.number(currentKey, Prefs.num(this, Prefs.CURRENT_SCALE), now);
        double volts = reading.number(Prefs.str(this, Prefs.DP_VOLTAGE), 10, now);
        double kw = reading.number("109", 10, now);
        double temp = reading.number("110", 10, now);
        double fault = reading.number(Prefs.str(this, Prefs.DP_FAULT), 1, now);
        double lowV = Prefs.num(this, Prefs.LOW_V), highV = Prefs.num(this, Prefs.HIGH_V);
        double maxTemp = Prefs.num(this, Prefs.TEMP_MAX);
        String liveWarning = "";
        if (fresh && maxTemp > 0 && temp > maxTemp) liveWarning = "Нагрев станции · " + metric(temp, " °C", 1);
        else if (fresh && highV > 0 && volts > highV) liveWarning = "Высокое напряжение · " + metric(volts, " В", 1);
        int[] spec = MonitorService.currentSpec();
        double set = spec == null ? Double.NaN : viaCloud ? CloudControl.number(view.values.get(String.valueOf(spec[0])), 1)
                : reading.number(String.valueOf(spec[0]), 1, now);
        double threshold = Prefs.num(this, Prefs.THRESHOLD);
        boolean charging = viaCloud ? "charing".equals(state) : fresh && Double.isFinite(amps) && amps >= threshold;
        boolean bad = "error".equals(state) || Double.isFinite(fault) && fault != 0;
        // Only the owner's own command in flight locks the controls: automatic steps («Постоянная мощность» every
        // 15-60 s, the sag protection) must not hide the Stop button.
        CommandResult inFlight = MonitorService.lastCommand;
        boolean pending = inFlight != null && inFlight.userInitiated
                && (inFlight.status == CommandResult.Status.QUEUED
                || inFlight.status == CommandResult.Status.SENT
                || inFlight.status == CommandResult.Status.ACKNOWLEDGED);

        int color = GREY;
        String title = "Мониторинг выключен", detail = "", link = "";
        boolean lost = false;
        if (running && !fresh) {
            boolean offline = hasReading ? age >= 20000 : now - MonitorService.monitorStartedAt >= 20000;
            lost = hasReading;
            color = offline ? RED : AMBER;
            title = offline ? "Нет связи со станцией" : hasReading ? "Показания устарели" : "Подключение к станции";
            detail = offline && MonitorService.offlineAfterLow ? "Связь пропала после замера тока ниже порога." : "";
            link = hasReading ? "нет ответа " + age / 1000 + " с" : "опрос по Wi-Fi";
        } else if (fresh) {
            link = "связь · " + age / 1000 + " с";
            color = bad ? RED : charging ? GREEN : "finish".equals(state) ? BLUE : AMBER;
            title = bad ? "Сбой зарядки" : charging ? "Заряжается"
                    : "charing".equals(state) && Double.isFinite(amps) ? "Подача тока прервалась" : stateText(state);
            boolean lowDuringSession = Double.isFinite(amps) && !charging && !MonitorService.liveSource.isEmpty()
                    && !"finish".equals(state) && !"no_connet".equals(state);
            if (!bad && lowDuringSession) title = "Ток ниже порога";
            detail = bad && Double.isFinite(fault) && fault != 0 ? MonitorService.faultNames((int) fault)
                    : bad ? "Станция сообщила об ошибке."
                    : "wait_rfid".equals(state) ? "Станция ожидает карту RFID."
                    : !charging && Prefs.flag(this, Prefs.MANUAL_HOLD) ? "Автоматический запуск приостановлен." : "";
        }
        if (!bad && !liveWarning.isEmpty()) detail = liveWarning;
        if (running && MonitorService.remote) {
            link = "Tuya ↻ · " + cloudTimer(now);
            if (!fresh && hasReading && reading.maxAge == CloudReader.MAX_AGE
                    && MonitorService.lastStatus.startsWith("Tuya · ") && MonitorService.lastStatus.contains("замер ")) {
                title = "Последний замер";
                detail = MonitorService.lastStatus + ". Нажми Tuya для обновления.";
                lost = false; color = GREY;
                amps = rawValue(reading, currentKey, Prefs.num(this, Prefs.CURRENT_SCALE));
            } else if (!fresh) { title = "Нет свежего замера"; detail = MonitorService.lastStatus; }
            else if (!charging && !bad && state.isEmpty()) title = "Ток ниже порога";
        }
        dot.setBackground(oval(color));
        if (glow != null) glow.setState(color == GREEN ? PULT_CYAN : color == RED ? 0xFFFF5A7A : color == AMBER ? 0xFFFFB36B : 0xFF4E7BFF);
        hTitle.setText(title);
        connectionText.setText(fresh && !MonitorService.remote && MonitorService.observationOnly ? link + " · только чтение" : link);
        connectionText.setClickable(running && (MonitorService.observationOnly || MonitorService.remote));
        connectionText.setTextColor(fresh ? MUTED : color == GREY ? MUTED : color);
        hSub.setText(detail);
        hSub.setTextColor(bad ? RED : AMBER);
        hSub.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
        if (hasReading && !fresh && !MonitorService.remote) {
            kw = rawValue(reading, "109", 10);
            amps = rawValue(reading, currentKey, Prefs.num(this, Prefs.CURRENT_SCALE));
            volts = rawValue(reading, Prefs.str(this, Prefs.DP_VOLTAGE), 10);
            temp = rawValue(reading, "110", 10);
        }
        tempText.setText(Double.isFinite(temp) ? "станция " + metric(temp, " °C", 1) : "");
        tempText.setTextColor(fresh && maxTemp > 0 && temp > maxTemp ? AMBER : MUTED);

        boolean session = running && !MonitorService.remote && !MonitorService.liveSource.isEmpty();
        double energy = session && MonitorService.liveEnergyKnown ? MonitorService.liveKwhTotal : Double.NaN;
        String duration = fresh && reading.fresh("120", now) ? String.valueOf(reading.values.get("120")) : "";
        String line = (duration.isEmpty() ? "" : duration.split(":").length >= 3 ? duration : duration + " ч") + (Double.isFinite(energy) ? (duration.isEmpty() ? "" : " · ") + metric(energy, " кВт·ч", 1) : "");
        sessLine.setText(line.isEmpty() ? "" : line + "  ›");
        sessLine.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);

        double capA = spec == null ? 32 : Math.min(spec[2], Prefs.num(this, Prefs.MAX_AMPS));
        nowPanel.update(hasReading ? amps : Double.NaN, set, capA > 0 ? capA : 32, hasReading ? volts : Double.NaN,
                lowV, highV, hasReading ? kw : Double.NaN, fresh, lost,
                lost ? "НЕТ СВЯЗИ · " + age / 1000 + " с" : "", threshold);
        refreshConstantPower(running);
        refreshTrend();

        CommandResult command = MonitorService.lastCommand;
        hCommand.setVisibility(command == null ? View.GONE : View.VISIBLE);
        if (command != null) {
            hCommand.setText(command.label + " · " + command.detail);
            hCommand.setTextColor(command.status == CommandResult.Status.REJECTED || command.status == CommandResult.Status.UNKNOWN ? AMBER : MUTED);
        }
        boolean controllable = (fresh && "3.3".equals(MonitorService.protocol) || viaCloud) && !pending && !MonitorService.observationOnly;
        boolean operation = (viaCloud ? view : reading).values.containsKey("124");
        homeAction.setText(!running ? "Включить мониторинг" : charging ? "Остановить зарядку"
                : canStart(state) ? "Запустить зарядку" : "Диагностика");
        homeAction.setEnabled(!running || !charging && !canStart(state) || controllable && operation);
        homeAction.setAlpha(homeAction.isEnabled() ? 1 : .5f);
        homeAction.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33477082),
                round(charging ? 0x1AFF7A9A : !running ? BLUE : PULT_CYAN, 26), null));
        homeAction.setTextColor(charging ? 0xFFFFB3C6 : BG);
        if (hasReading && !MonitorService.remote && !Double.isFinite(amps)) amps = rawValue(reading, currentKey, Prefs.num(this, Prefs.CURRENT_SCALE));
        refreshHomeCurrent(hasReading ? amps : Double.NaN, set, fresh || viaCloud, fresh && reading.fresh(currentKey, now),
                controllable, spec, now);
        silenceBtn.setVisibility(Sound.playing ? View.VISIBLE : View.GONE);
        toggleBtn.setVisibility(running ? View.VISIBLE : View.GONE);
        toggleBtn.setText("Выкл. мониторинг");
        if (!History.storageError().isEmpty()) hEvent.setText(History.storageError());
        else if (now - onOffAt >= 10000) { onOffAt = now; hEvent.setText(lastOnOff(now)); }
    }

    // ================================================================== redesigned tabs

    private static final int PANEL_BG = GLASS;

    private LinearLayout darkCard(LinearLayout parent) {
        LinearLayout c = vbox();
        c.setPadding(dp(12), dp(12), dp(12), dp(12));
        c.setBackground(round(PANEL_BG, 22));
        parent.addView(c, lp(-1, -2, 0, 0, 0, 10));
        return c;
    }

    private void styleChips(TextView[] chips, int selected, int color) {
        for (int i = 0; i < chips.length; i++) {
            if (chips[i] == null) continue;
            boolean on = i == selected;
            chips[i].setTextColor(on ? color : MUTED);
            chips[i].setBackground(round(on ? (color & 0x00FFFFFF) | 0x29000000 : 0x00000000, 14));
        }
    }

    private TextView[] chipRow(LinearLayout parent, String[] names, int heightDp, View.OnClickListener[] actions) {
        LinearLayout row = hbox();
        TextView[] out = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            TextView c = chip(names[i]);
            c.setOnClickListener(actions[i]);
            out[i] = c;
            row.addView(c, new LinearLayout.LayoutParams(0, dp(heightDp), 1));
        }
        parent.addView(row, lp(-1, -2, 0, 0, 0, 6));
        return out;
    }

    private EditText numberInput(int value, java.util.function.IntConsumer onValue) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(value));
        e.setTextColor(TXT);
        e.setTextSize(15);
        e.setGravity(Gravity.CENTER);
        e.setBackground(round(0xFF060A10, 10));
        e.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                try { int v = Integer.parseInt(s.toString().trim()); if (v > 0) onValue.accept(Math.min(999, v)); }
                catch (NumberFormatException ignored) { }
            }
        });
        return e;
    }

    private static String hhmmss(long t) { return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(t)); }
    private static String hhmm(long t) { return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(t)); }
    private static String times(int n) {
        int a = n % 100, b = n % 10;
        return n + (a >= 11 && a <= 14 ? " раз" : b >= 2 && b <= 4 ? " раза" : " раз");
    }

    private static String hoursMin(long ms) {
        long m = Math.round(ms / 60000.0);
        return m < 60 ? m + " мин" : m / 60 + " ч " + String.format(Locale.US, "%02d", m % 60) + " мин";
    }

    // ------------------------------------------------------------------ Графики (top of panel 2)

    private Pult.TrendChart bigTrend;
    private TextView[] bigMetric, bigTf, bigUnit;
    private LinearLayout bigCustomRow, bigEvents;
    private EditText bigCustomInput;
    private int bigTfSel = 4, bigCustom = 45;
    private boolean bigCustomH;
    private long bigAt, bigCursorAt = -1;

    private void buildChartTop(LinearLayout box) {
        box.addView(tv("Графики", 20, TXT, true), lp(-1, -2, 4, 4, 4, 10));
        LinearLayout c = darkCard(box);
        View.OnClickListener[] ma = new View.OnClickListener[3];
        for (int i = 0; i < 3; i++) { final int m = i; ma[i] = v -> { bigTrend.setMetric(m); styleBigChips(); bigAt = 0; refreshChartTop(); }; }
        bigMetric = chipRow(c, new String[]{"Ток", "Сеть", "кВт"}, 34, ma);
        String[] tfNames = {"15м", "1ч", "6ч", "24ч", "Сессия", "Своё"};
        View.OnClickListener[] ta = new View.OnClickListener[6];
        for (int i = 0; i < 6; i++) { final int k = i; ta[i] = v -> { bigTfSel = k; bigCursorAt = -1; bigCustomRow.setVisibility(k == 5 ? View.VISIBLE : View.GONE); styleBigChips(); bigAt = 0; refreshChartTop(); }; }
        bigTf = chipRow(c, tfNames, 32, ta);
        for (TextView x : bigTf) x.setTextSize(11);
        bigCustomRow = hbox();
        bigCustomRow.setGravity(Gravity.CENTER_VERTICAL);
        bigCustomRow.addView(tv("Последние", 12, MUTED, true));
        bigCustomInput = numberInput(bigCustom, v -> { bigCustom = v; bigAt = 0; styleBigChips(); refreshChartTop(); });
        bigCustomInput.setContentDescription("Длина периода графика");
        bigCustomRow.addView(bigCustomInput, lp(dp(72), dp(36), 8, 0, 8, 0));
        bigUnit = new TextView[2];
        String[] un = {"мин", "ч"};
        for (int i = 0; i < 2; i++) {
            final boolean h = i == 1;
            bigUnit[i] = chip(un[i]);
            bigUnit[i].setOnClickListener(v -> { bigCustomH = h; bigAt = 0; styleBigChips(); refreshChartTop(); });
            bigCustomRow.addView(bigUnit[i], new LinearLayout.LayoutParams(dp(52), dp(32)));
        }
        bigCustomRow.setVisibility(View.GONE);
        c.addView(bigCustomRow, lp(-1, -2, 0, 0, 0, 6));
        bigTrend = new Pult.TrendChart(this);
        c.addView(bigTrend);
        LinearLayout ev = darkCard(box);
        ev.addView(tv("События в окне", 14, TXT, true));
        ev.addView(tv("Коснитесь события — курсор графика перейдёт к нему.", 12, MUTED, false), lp(-1, -2, 0, 2, 0, 6));
        bigEvents = vbox();
        ev.addView(bigEvents);
        box.addView(tv("Подробно: свечи", 16, TXT, true), lp(-1, -2, 4, 8, 4, 8));
        styleBigChips();
    }

    private void styleBigChips() {
        int[] colors = {PULT_CYAN, 0xFFB9A2FF, 0xFFE2E8F2};
        int m = bigTrend == null ? 0 : bigTrend.metric();
        styleChips(bigMetric, m, colors[m]);
        if (bigTf != null) bigTf[5].setText(bigTfSel == 5 ? bigCustom + (bigCustomH ? "ч" : "м") : "Своё");
        styleChips(bigTf, bigTfSel, PULT_CYAN);
        styleChips(bigUnit, bigCustomH ? 1 : 0, PULT_CYAN);
    }

    private long bigSpan(long now) {
        switch (bigTfSel) {
            case 0: return 15 * 60000L;
            case 1: return 3600000L;
            case 2: return 6 * 3600000L;
            case 3: return 24 * 3600000L;
            case 5: return Math.max(60000L, Math.min(72 * 3600000L, bigCustom * (bigCustomH ? 3600000L : 60000L)));
            default: { long s = sessionMs(now); return s > 0 ? Math.max(10 * 60000L, s) : 6 * 3600000L; }
        }
    }

    /** Opens Графики so that the window reaches back to t and the crosshair sits on t. */
    private void openChartAt(long t, int metric) {
        long now = System.currentTimeMillis();
        long minutes = Math.max(15, (now - t) / 60000 + 10);
        if (minutes > 999) { bigCustomH = true; bigCustom = (int) Math.min(72, minutes / 60 + 1); } else { bigCustomH = false; bigCustom = (int) minutes; }
        bigTfSel = 5;
        if (bigCustomInput != null) bigCustomInput.setText(String.valueOf(bigCustom));
        if (bigCustomRow != null) bigCustomRow.setVisibility(View.VISIBLE);
        if (bigTrend != null && metric >= 0) bigTrend.setMetric(metric);
        bigCursorAt = t;
        bigAt = 0;
        styleBigChips();
        showTab(2);
    }

    private void refreshChartTop() {
        if (bigTrend == null) return;
        long now = System.currentTimeMillis();
        if (now - bigAt < 5000) return;
        bigAt = now;
        long span = bigSpan(now), from = now - span;
        bigTrend.setLimits(homeCurrentMax > 0 ? homeCurrentMax : 32, Prefs.num(this, Prefs.LOW_V), Prefs.num(this, Prefs.HIGH_V));
        bigTrend.setData(from, now, History.candlesSince(from - History.BUCKET), History.recentSamples(), History.gapsSince(from));
        if (bigCursorAt >= 0) { bigTrend.cursorAt(bigCursorAt); bigCursorAt = -1; }
        bigEvents.removeAllViews();
        List<History.Event> all = History.events();
        int shown = 0;
        for (int i = all.size() - 1; i >= 0 && shown < 8; i--) {
            History.Event e = all.get(i);
            if (e.t < from || e.t > now) continue;
            shown++;
            bigEvents.addView(eventRow(e, false, v -> bigTrend.cursorAt(e.t)));
        }
        if (shown == 0) bigEvents.addView(tv("В этом окне событий нет", 12, MUTED, false), lp(-1, -2, 0, 4, 0, 4));
    }

    private int eventColor(History.Event e) {
        String s = (e.title + " " + e.text).toLowerCase(Locale.ROOT);
        if ("cmd".equals(e.kind)) return PULT_AMBER;
        if ("gap".equals(e.kind)) return e.text.contains("Мониторинг") ? 0xFF8F9AAC : 0xFFFF7A9A;
        if (s.contains("напряжен")) return 0xFFB9A2FF;
        if ("alert".equals(e.kind)) return 0xFFFF7A9A;
        if (s.contains("началась") || s.contains("возобнов") || s.contains("восстановлена")) return GREEN;
        return MUTED;
    }

    private View eventRow(History.Event e, boolean expanded, View.OnClickListener click) {
        LinearLayout row = hbox();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(8), 0, dp(8));
        row.addView(tv(hhmmss(e.t), 12, MUTED, false), lp(dp(66), -2, 0, 0, 0, 0));
        View dotView = new View(this);
        dotView.setBackground(oval(eventColor(e)));
        row.addView(dotView, lp(dp(8), dp(8), 0, 5, 10, 0));
        LinearLayout text = vbox();
        text.addView(tv(e.title, 13, TXT, true));
        if (e.text != null && !e.text.isEmpty()) {
            TextView sub = tv(e.text, 12, MUTED, false);
            if (!expanded) { sub.setMaxLines(2); sub.setEllipsize(android.text.TextUtils.TruncateAt.END); }
            text.addView(sub, lp(-1, -2, 0, 2, 0, 0));
        }
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(click);
        row.setContentDescription(hhmmss(e.t) + ", " + e.title);
        return row;
    }

    // ------------------------------------------------------------------ История (panel 5)

    private Pult.Lanes logLanes;
    private LinearLayout logList;
    private TextView logDate, logChargeV, logChargeS, logLinkV, logLinkS, logDropV, logDropS, logObsV, logObsS;
    private TextView[] logWinChips, logFilterChips;
    private int logOffset = 0, logWin = 0, logFilter = 0;
    private long logSel = -1, logAt;

    private TextView[] logTile(LinearLayout row, String label, boolean last) {
        LinearLayout t = vbox();
        t.setPadding(dp(12), dp(9), dp(12), dp(9));
        t.setBackground(round(PANEL_BG, 18));
        t.addView(tv(label, 11, MUTED, true));
        TextView v = tv("—", 16, TXT, true);
        t.addView(v, lp(-1, -2, 0, 2, 0, 0));
        TextView s = tv("", 11, MUTED, false);
        t.addView(s);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        if (!last) p.setMargins(0, 0, dp(8), 0);
        row.addView(t, p);
        return new TextView[]{v, s};
    }

    private void buildLog(FrameLayout content) {
        LinearLayout box = panel(content, 5);
        LinearLayout head = hbox();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(tv("История", 20, TXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button prev = pill("‹", CARD2, TXT);
        prev.setMinWidth(0); prev.setMinimumWidth(0); prev.setPadding(0, 0, 0, 0);
        prev.setContentDescription("Предыдущий день");
        prev.setOnClickListener(v -> { logOffset++; logSel = -1; logAt = 0; refreshLog(); });
        head.addView(prev, new LinearLayout.LayoutParams(dp(44), dp(40)));
        logDate = tv("", 13, TXT, true);
        logDate.setGravity(Gravity.CENTER);
        head.addView(logDate, lp(dp(84), -2, 4, 0, 4, 0));
        Button next = pill("›", CARD2, TXT);
        next.setMinWidth(0); next.setMinimumWidth(0); next.setPadding(0, 0, 0, 0);
        next.setContentDescription("Следующий день");
        next.setOnClickListener(v -> { if (logOffset > 0) { logOffset--; logSel = -1; logAt = 0; refreshLog(); } });
        head.addView(next, new LinearLayout.LayoutParams(dp(44), dp(40)));
        box.addView(head, lp(-1, -2, 4, 4, 4, 10));

        LinearLayout r1 = hbox(), r2 = hbox();
        TextView[] a = logTile(r1, "Ток шёл", false), b = logTile(r1, "Станция не отвечала", true);
        TextView[] cT = logTile(r2, "Ток пропадал при связи", false), dT = logTile(r2, "Наблюдение выключено", true);
        logChargeV = a[0]; logChargeS = a[1]; logLinkV = b[0]; logLinkS = b[1];
        logDropV = cT[0]; logDropS = cT[1]; logObsV = dT[0]; logObsS = dT[1];
        logChargeV.setTextColor(PULT_CYAN); logLinkV.setTextColor(0xFFFF9DB4); logDropV.setTextColor(0xFFFF9DB4);
        box.addView(r1, lp(-1, -2, 0, 0, 0, 8));
        box.addView(r2, lp(-1, -2, 0, 0, 0, 10));

        LinearLayout lanesCard = darkCard(box);
        LinearLayout lh = hbox();
        lh.setGravity(Gravity.CENTER_VERTICAL);
        lh.addView(tv("Что происходило", 13, MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
        lanesCard.addView(lh);
        logWinChips = chipRow(lanesCard, new String[]{"Сутки", "Последняя сессия"}, 32,
                new View.OnClickListener[]{v -> { logWin = 0; logAt = 0; refreshLog(); }, v -> { logWin = 1; logAt = 0; refreshLog(); }});
        logLanes = new Pult.Lanes(this, 84);
        lanesCard.addView(logLanes, lp(-1, -2, 0, 4, 0, 0));

        LinearLayout evCard = darkCard(box);
        String[] fn = {"Все", "Связь", "Ток", "Сеть", "Команды"};
        View.OnClickListener[] fa = new View.OnClickListener[5];
        for (int i = 0; i < 5; i++) { final int k = i; fa[i] = v -> { logFilter = k; logAt = 0; refreshLog(); }; }
        logFilterChips = chipRow(evCard, fn, 32, fa);
        for (TextView fc : logFilterChips) fc.setTextSize(11);
        logList = vbox();
        evCard.addView(logList);
    }

    private boolean logMatches(History.Event e) {
        String s = (e.title + " " + e.text).toLowerCase(Locale.ROOT);
        switch (logFilter) {
            case 1: return "gap".equals(e.kind) || s.contains("не отвечает") || s.contains("связь");
            case 2: return s.contains("ток") || s.contains("зарядка");
            case 3: return s.contains("напряжен");
            case 4: return "cmd".equals(e.kind);
            default: return true;
        }
    }

    private void refreshLog() {
        long now = System.currentTimeMillis();
        if (now - logAt < 10000) return;
        logAt = now;
        java.time.ZoneId zone = Tariff.zone(this);
        java.time.LocalDate dayDate = java.time.LocalDate.now(zone).minusDays(logOffset);
        long dayFrom = dayDate.atStartOfDay(zone).toInstant().toEpochMilli();
        long dayTo = dayDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        logDate.setText(logOffset == 0 ? "сегодня" : logOffset == 1 ? "вчера"
                : dayDate.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", new Locale("ru"))));
        double thr = Prefs.num(this, Prefs.THRESHOLD);
        List<History.Candle> candles = History.candlesSince(dayFrom);
        List<long[]> charge = new ArrayList<>(), car = new ArrayList<>(), drops = new ArrayList<>();
        long chargeMs = 0;
        for (History.Candle k : candles) {
            if (k.t >= dayTo) break;
            long end = k.t + History.BUCKET;
            if (k.hasA && k.ah >= thr) {
                if (!charge.isEmpty() && k.t - charge.get(charge.size() - 1)[1] <= History.BUCKET) charge.get(charge.size() - 1)[1] = end;
                else charge.add(new long[]{k.t, end});
                chargeMs += History.BUCKET;
                if (k.al < thr) drops.add(new long[]{k.t, end});
            }
            if (!k.state.isEmpty() && !"no_connet".equals(k.state)) {
                if (!car.isEmpty() && k.t - car.get(car.size() - 1)[1] <= History.BUCKET) car.get(car.size() - 1)[1] = end;
                else car.add(new long[]{k.t, end});
            }
        }
        List<long[]> linkGaps = new ArrayList<>(), obsGaps = new ArrayList<>();
        long linkMs = 0, linkCharging = 0, obsMs = 0;
        for (JSONObject g : History.gapsSince(dayFrom)) {
            long a = Math.max(dayFrom, g.optLong("from")), b = Math.min(dayTo, g.optLong("to"));
            if (b <= a) continue;
            boolean observer = g.optString("reason").contains("Мониторинг");
            (observer ? obsGaps : linkGaps).add(new long[]{a, b});
            if (observer) obsMs += b - a; else {
                linkMs += b - a;
                for (long[] c : charge) linkCharging += Math.max(0, Math.min(b, c[1]) - Math.max(a, c[0]));
            }
        }
        List<History.Event> dayEvents = new ArrayList<>();
        int dropEvents = 0, openLinks = 0; long firstDrop = -1;
        for (History.Event e : History.events()) {
            if (e.t < dayFrom || e.t >= dayTo) continue;
            dayEvents.add(e);
            if ("alert".equals(e.kind) && e.title.startsWith("Станция не отвечает")) {
                boolean closed = false;
                for (long[] g : linkGaps) if (e.t >= g[0] - 5000 && e.t <= g[1] + 5000) closed = true;
                if (!closed) { openLinks++; linkGaps.add(new long[]{e.t - 20000, e.t}); }
            }
            if ("alert".equals(e.kind) && e.title.startsWith("Ток упал")) { dropEvents++; if (firstDrop < 0) firstDrop = e.t; }
        }
        logChargeV.setText(chargeMs > 0 ? hoursMin(chargeMs) : "—");
        logChargeS.setText(charge.isEmpty() ? "зарядки не было" : "с " + hhmm(charge.get(0)[0]));
        logLinkV.setText(linkGaps.isEmpty() ? "ни разу" : times(linkGaps.size()) + (linkMs > 0 ? " · " + Pult.durText(linkMs) : ""));
        logLinkS.setText(openLinks > 0 ? openLinks + " без записанного окончания" : linkGaps.isEmpty() ? "" : linkCharging > 0 ? "при зарядке " + Pult.durText(linkCharging) : "не во время зарядки");
        logDropV.setText(dropEvents == 0 ? "ни разу" : times(dropEvents));
        logDropS.setText(firstDrop < 0 ? "" : "первый в " + hhmm(firstDrop));
        logObsV.setText(obsMs == 0 ? "—" : Pult.durText(obsMs));
        logObsS.setText(obsGaps.isEmpty() ? "" : "с " + hhmm(obsGaps.get(0)[0]));

        long from = dayFrom, to = dayTo;
        if (logWin == 1 && !charge.isEmpty()) {
            long[] last = charge.get(charge.size() - 1);
            from = Math.max(dayFrom, last[0] - 10 * 60000L);
            to = Math.min(dayTo, Math.max(last[1], Math.min(now, last[1])) + 10 * 60000L);
        }
        List<Pult.Lane> lanes = new ArrayList<>();
        Pult.Lane cur = new Pult.Lane("Ток", PULT_CYAN, 0x0FFFFFFF);
        for (long[] c : charge) cur.segs.add(new Pult.Seg(c[0], c[1], PULT_CYAN, 0));
        for (long[] c : drops) cur.segs.add(new Pult.Seg(c[0], c[1], 0xFFFF7A9A, 0));
        for (long[] g : linkGaps) for (long[] c : charge) if (g[1] > c[0] && g[0] < c[1]) cur.segs.add(new Pult.Seg(g[0], g[1], 0xFFFF7A9A, 1));
        Pult.Lane carLane = new Pult.Lane("Авто", TXT, 0x0FFFFFFF);
        for (long[] c : car) carLane.segs.add(new Pult.Seg(c[0], c[1], 0x47F2F5FA, 0));
        Pult.Lane link = new Pult.Lane("Связь", GREEN, 0x7370E9BE);
        for (long[] g : linkGaps) link.segs.add(new Pult.Seg(g[0], g[1], 0xFFFF7A9A, 1));
        Pult.Lane obs = new Pult.Lane("Наблюдение", 0xFFC3CAD6, 0x59C3CAD6);
        for (long[] g : obsGaps) obs.segs.add(new Pult.Seg(g[0], g[1], 0xFFA0AABE, 1));
        Pult.Lane cmd = new Pult.Lane("Команды", PULT_AMBER, 0x0AFFFFFF);
        for (History.Event e : dayEvents) if ("cmd".equals(e.kind)) cmd.segs.add(new Pult.Seg(e.t, e.t, PULT_AMBER, 2));
        lanes.add(cur); lanes.add(carLane); lanes.add(link); lanes.add(obs); lanes.add(cmd);
        logLanes.set(lanes, from, to, now);
        logLanes.mark(logSel, TXT);
        styleChips(logWinChips, logWin, PULT_CYAN);
        styleChips(logFilterChips, logFilter, TXT);

        logList.removeAllViews();
        int shown = 0;
        for (int i = dayEvents.size() - 1; i >= 0 && shown < 60; i--) {
            History.Event e = dayEvents.get(i);
            if (!logMatches(e)) continue;
            shown++;
            boolean open = e.t == logSel;
            LinearLayout wrap = vbox();
            wrap.addView(eventRow(e, open, v -> { logSel = logSel == e.t ? -1 : e.t; logAt = 0; refreshLog(); }));
            if (open) {
                String s = (e.title + " " + e.text).toLowerCase(Locale.ROOT);
                int metric = s.contains("напряжен") ? Pult.TrendChart.V : Pult.TrendChart.I;
                TextView go = tv("Открыть на графике ›", 13, PULT_CYAN, true);
                go.setPadding(dp(84), dp(2), 0, dp(10));
                go.setOnClickListener(v -> openChartAt(e.t, metric));
                wrap.addView(go);
                wrap.setBackground(round(0x0AFFFFFF, 12));
            }
            logList.addView(wrap);
        }
        if (shown == 0) logList.addView(tv("За этот день событий нет", 12, MUTED, false), lp(-1, -2, 0, 6, 0, 6));
    }

    // ------------------------------------------------------------------ Деньги (top of panel 3)

    private Pult.TimeBars timeBars;
    private Pult.Lanes moneyStrip;
    private TextView mnRange, mnNightH, mnNightS, mnDayH, mnDayS, mnTotal, mnDayTitle, mnDayNight, mnDayDay, mnBarsTitle;
    private LinearLayout mnSplit;
    private View mnSplitNight, mnSplitDay;
    private TextView[] mnPeriod, mnMetric;
    private int mnPer = 1, mnMet = 0, mnSel = -1;
    private long mnAt;

    private void buildMoneyTop(LinearLayout box) {
        LinearLayout head = hbox();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(tv("Деньги", 20, TXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(head, lp(-1, -2, 4, 4, 4, 8));
        mnPeriod = chipRow(box, new String[]{"Неделя", "Месяц"}, 32,
                new View.OnClickListener[]{v -> { mnPer = 0; mnSel = -1; mnAt = 0; refreshMoneyTop(); }, v -> { mnPer = 1; mnSel = -1; mnAt = 0; refreshMoneyTop(); }});

        LinearLayout sum = darkCard(box);
        mnRange = tv("", 12, MUTED, true);
        sum.addView(mnRange);
        LinearLayout cols = hbox();
        LinearLayout n = vbox(), d = vbox();
        n.addView(tv("Ночь", 12, 0xFFC3B9FF, true));
        mnNightH = tv("—", 21, TXT, false); n.addView(mnNightH);
        mnNightS = tv("", 11, MUTED, false); n.addView(mnNightS);
        d.addView(tv("День", 12, 0xFFFFD08A, true));
        mnDayH = tv("—", 21, TXT, false); d.addView(mnDayH);
        mnDayS = tv("", 11, MUTED, false); d.addView(mnDayS);
        cols.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
        cols.addView(d, new LinearLayout.LayoutParams(0, -2, 1));
        sum.addView(cols, lp(-1, -2, 0, 8, 0, 8));
        mnSplit = hbox();
        mnSplitNight = new View(this); mnSplitNight.setBackground(round(Pult.TimeBars.NIGHT, 5));
        mnSplitDay = new View(this); mnSplitDay.setBackground(round(Pult.TimeBars.DAYC, 5));
        mnSplit.addView(mnSplitNight, new LinearLayout.LayoutParams(0, dp(10), 1));
        mnSplit.addView(mnSplitDay, new LinearLayout.LayoutParams(0, dp(10), 1));
        sum.addView(mnSplit);
        mnTotal = tv("", 12, 0xFFC9CED4, false);
        sum.addView(mnTotal, lp(-1, -2, 0, 8, 0, 0));

        LinearLayout barsCard = darkCard(box);
        LinearLayout bh = hbox();
        bh.setGravity(Gravity.CENTER_VERTICAL);
        mnBarsTitle = tv("Часы зарядки по дням", 12, MUTED, true);
        bh.addView(mnBarsTitle, new LinearLayout.LayoutParams(0, -2, 1));
        barsCard.addView(bh);
        mnMetric = chipRow(barsCard, new String[]{"Время", "Деньги"}, 30,
                new View.OnClickListener[]{v -> { mnMet = 0; mnAt = 0; refreshMoneyTop(); }, v -> { mnMet = 1; mnAt = 0; refreshMoneyTop(); }});
        timeBars = new Pult.TimeBars(this);
        timeBars.setOnPick(i -> { mnSel = i; mnAt = 0; refreshMoneyTop(); });
        barsCard.addView(timeBars);

        LinearLayout dayCard = darkCard(box);
        mnDayTitle = tv("", 15, TXT, true);
        dayCard.addView(mnDayTitle);
        moneyStrip = new Pult.Lanes(this, 0);
        dayCard.addView(moneyStrip, lp(-1, -2, 0, 8, 0, 4));
        LinearLayout dd = hbox();
        mnDayNight = tv("", 12, 0xFFC3B9FF, false);
        mnDayDay = tv("", 12, 0xFFFFD08A, false);
        dd.addView(mnDayNight, new LinearLayout.LayoutParams(0, -2, 1));
        dd.addView(mnDayDay, new LinearLayout.LayoutParams(0, -2, 1));
        dayCard.addView(dd);
        box.addView(tv("Сессии и кошелёк", 16, TXT, true), lp(-1, -2, 4, 8, 4, 8));
    }

    private void refreshMoneyTop() {
        if (timeBars == null) return;
        long now = System.currentTimeMillis();
        if (now - mnAt < 30000) return;
        mnAt = now;
        java.time.ZoneId zone = Tariff.zone(this);
        java.time.LocalDate today = java.time.LocalDate.now(zone);
        java.time.LocalDate first = mnPer == 0 ? today.minusDays(6) : today.withDayOfMonth(1);
        int days = (int) (today.toEpochDay() - first.toEpochDay()) + 1;
        long start = first.atStartOfDay(zone).toInstant().toEpochMilli();
        double thr = Prefs.num(this, Prefs.THRESHOLD);
        double pd = Tariff.dayPrice(this), pn = Tariff.nightPrice(this);
        double[] nMin = new double[days], dMin = new double[days], nKwh = new double[days], dKwh = new double[days];
        if (mnSel < 0 || mnSel >= days) mnSel = days - 1;
        List<Pult.Seg> sel = new ArrayList<>();
        long selFrom = first.plusDays(mnSel).atStartOfDay(zone).toInstant().toEpochMilli();
        long selTo = first.plusDays(mnSel + 1).atStartOfDay(zone).toInstant().toEpochMilli();
        for (History.Candle k : History.candlesSince(start)) {
            if (!k.hasA || k.ac < thr && k.ah < thr) continue;
            int idx = (int) (java.time.Instant.ofEpochMilli(k.t).atZone(zone).toLocalDate().toEpochDay() - first.toEpochDay());
            if (idx < 0 || idx >= days) continue;
            boolean night = Tariff.nightAt(this, k.t);
            double kwNow = Double.isFinite(k.kwLast) ? k.kwLast : (k.hasV ? k.ac * k.vc / 1000.0 : 0);
            double kwh = Math.max(0, kwNow) / 60.0;
            if (night) { nMin[idx] += 1; nKwh[idx] += kwh; } else { dMin[idx] += 1; dKwh[idx] += kwh; }
            if (idx == mnSel) {
                int color = night ? Pult.TimeBars.NIGHT : Pult.TimeBars.DAYC;
                if (!sel.isEmpty() && sel.get(sel.size() - 1).color == color && k.t - sel.get(sel.size() - 1).to <= History.BUCKET)
                    sel.set(sel.size() - 1, new Pult.Seg(sel.get(sel.size() - 1).from, k.t + History.BUCKET, color, 0));
                else sel.add(new Pult.Seg(k.t, k.t + History.BUCKET, color, 0));
            }
        }
        double tn = 0, td = 0, kn = 0, kd = 0;
        for (int i = 0; i < days; i++) { tn += nMin[i]; td += dMin[i]; kn += nKwh[i]; kd += dKwh[i]; }
        String cur = " " + Prefs.str(this, Prefs.CURRENCY);
        java.time.format.DateTimeFormatter dm = java.time.format.DateTimeFormatter.ofPattern("d MMMM", new Locale("ru"));
        mnRange.setText((mnPer == 0 ? first.format(dm) + " – " + today.format(dm) : today.format(java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", new Locale("ru")))) + " · время зарядки");
        int pctN = tn + td > 0 ? (int) Math.round(tn / (tn + td) * 100) : 0;
        mnNightH.setText(hoursMin((long) (tn * 60000)));
        mnDayH.setText(hoursMin((long) (td * 60000)));
        mnNightS.setText(pctN + "% · " + f1(kn) + " кВт·ч · " + String.format(Locale.US, "%.2f", kn * pn) + cur);
        mnDayS.setText((tn + td > 0 ? 100 - pctN : 0) + "% · " + f1(kd) + " кВт·ч · " + String.format(Locale.US, "%.2f", kd * pd) + cur);
        ((LinearLayout.LayoutParams) mnSplitNight.getLayoutParams()).weight = (float) Math.max(0.001, tn);
        ((LinearLayout.LayoutParams) mnSplitDay.getLayoutParams()).weight = (float) Math.max(0.001, td);
        mnSplit.requestLayout();
        mnTotal.setText("Итого " + String.format(Locale.US, "%.2f", kn * pn + kd * pd) + cur + " · " + f1(kn + kd) + " кВт·ч");

        double[] bn = new double[days], bd = new double[days];
        String[] labels = new String[days], tops = new String[days];
        for (int i = 0; i < days; i++) {
            java.time.LocalDate dte = first.plusDays(i);
            bn[i] = mnMet == 0 ? nMin[i] : nKwh[i] * pn;
            bd[i] = mnMet == 0 ? dMin[i] : dKwh[i] * pd;
            labels[i] = mnPer == 0 ? dte.getDayOfMonth() + " " + dte.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, new Locale("ru"))
                    : dte.getDayOfMonth() == 1 || dte.getDayOfMonth() % 5 == 0 ? String.valueOf(dte.getDayOfMonth()) : "";
            double tot = nMin[i] + dMin[i];
            boolean showTop = (mnPer == 0 || i == mnSel) && tot > 0;
            tops[i] = !showTop ? "" : mnMet == 0 ? (long) tot / 60 + ":" + String.format(Locale.US, "%02d", (long) tot % 60)
                    : String.format(Locale.US, "%.0f", nKwh[i] * pn + dKwh[i] * pd);
        }
        mnBarsTitle.setText(mnMet == 0 ? "Часы зарядки по дням" : "Деньги по дням");
        timeBars.set(bn, bd, labels, tops, mnSel);
        styleChips(mnPeriod, mnPer, PULT_CYAN);
        styleChips(mnMetric, mnMet, TXT);

        java.time.LocalDate sd = first.plusDays(mnSel);
        mnDayTitle.setText(sd.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM, EEEE", new Locale("ru"))) + " · "
                + String.format(Locale.US, "%.2f", nKwh[mnSel] * pn + dKwh[mnSel] * pd) + cur);
        List<Pult.Lane> one = new ArrayList<>();
        Pult.Lane lane = new Pult.Lane("", TXT, 0x0FFFFFFF);
        if (Tariff.twoZone(this)) {
            for (long t = selFrom; t < selTo; t += 15 * 60000L) {
                if (!Tariff.nightAt(this, t)) continue;
                long e = t + 15 * 60000L;
                if (!lane.segs.isEmpty() && lane.segs.get(lane.segs.size() - 1).to == t) lane.segs.set(lane.segs.size() - 1, new Pult.Seg(lane.segs.get(lane.segs.size() - 1).from, e, 0x298C7CFF, 0));
                else lane.segs.add(new Pult.Seg(t, e, 0x298C7CFF, 0));
            }
        }
        lane.segs.addAll(sel);
        one.add(lane);
        moneyStrip.set(one, selFrom, selTo, Math.max(selTo, now));
        mnDayNight.setText("Ночь " + (nMin[mnSel] > 0 ? hoursMin((long) (nMin[mnSel] * 60000)) : "—") + "\n" + f1(nKwh[mnSel]) + " кВт·ч · " + String.format(Locale.US, "%.2f", nKwh[mnSel] * pn) + cur);
        mnDayDay.setText("День " + (dMin[mnSel] > 0 ? hoursMin((long) (dMin[mnSel] * 60000)) : "—") + "\n" + f1(dKwh[mnSel]) + " кВт·ч · " + String.format(Locale.US, "%.2f", dKwh[mnSel] * pd) + cur);
    }

    private void acknowledgeHaptic() {
        CommandResult result = MonitorService.lastCommand;
        if (result == null || !result.userInitiated || result.status != CommandResult.Status.CONFIRMED
                || result.id.equals(hapticResultId)) return;
        hapticResultId = result.id;
        if (System.currentTimeMillis() - result.at > 5000) return;
        haptics.confirmed(this);
    }

    private double rawValue(TelemetrySnapshot t, String key, double scale) {
        return scale > 0 ? num(String.valueOf(t.values.get(key)), Double.NaN) / scale : Double.NaN;
    }

    private String metric(double n, String unit, int digits) {
        return Double.isFinite(n) ? String.format(new Locale("ru"), "%." + digits + "f%s", n, unit) : "—";
    }

    private void primaryAction() {
        if (isPreview()) { toast("Демонстрация: управление станцией выключено"); return; }
        if (!MonitorService.running) { onToggle(); return; }
        long now = System.currentTimeMillis();
        double amps = MonitorService.telemetry.number(Prefs.str(this, Prefs.DP_CURRENT), Prefs.num(this, Prefs.CURRENT_SCALE), now);
        String state = viaCloud ? String.valueOf(MonitorService.cloudView.values.get(Prefs.str(this, Prefs.DP_STATE))) : observedState(now);
        boolean charging = viaCloud ? "charing".equals(state) : fresh() && Double.isFinite(amps) && amps >= Prefs.num(this, Prefs.THRESHOLD);
        if ((fresh() || viaCloud) && (charging || canStart(state))) {
            String label = charging ? "Остановить зарядку" : "Запустить зарядку";
            confirm(label + "?", viaCloud ? CLOUD_NOTE : charging ? "Мониторинг продолжит следить за станцией." : "Станция сможет подать питание автомобилю.",
                    () -> send(label, "124", charging ? "CloseCharging" : "OpenCharging"));
        } else { moreSub = 1; showTab(4); }
    }

    private void editGoal() {
        LinearLayout layout = vbox();
        layout.setPadding(dp(20), dp(4), dp(20), dp(12));
        int decimal = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
        EditText capacity = goalInput(layout, "Полезная ёмкость, кВт·ч", Prefs.CAR_KWH, decimal);
        EditText start = goalInput(layout, "Заряд при подключении, %", Prefs.START_PCT, decimal);
        EditText target = goalInput(layout, "Цель, %", Prefs.TARGET_PCT, decimal);
        EditText efficiency = goalInput(layout, "КПД зарядки, %", Prefs.EFF, decimal);
        EditText departure = goalInput(layout, "Время выезда, ЧЧ:ММ (необязательно)", Prefs.DEPARTURE, InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        ScrollView scroll = new ScrollView(this); scroll.addView(layout);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Цель зарядки").setView(scroll)
                .setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            double cap = goalNumber(capacity), initial = goalNumber(start), end = goalNumber(target), eff = goalNumber(efficiency);
            String time = departure.getText().toString().trim();
            if (!Double.isFinite(ChargeLogic.estimate(initial, 0, cap, eff)) || !Double.isFinite(end)
                    || end <= 0 || end > 100 || !time.isEmpty() && ChargeLogic.minutes(time) < 0) {
                toast("Проверьте ёмкость, проценты и время выезда в формате ЧЧ:ММ");
                return;
            }
            Prefs.get(this).edit().putString(Prefs.CAR_KWH, String.valueOf(cap)).putString(Prefs.START_PCT, String.valueOf(initial))
                    .putString(Prefs.TARGET_PCT, String.valueOf(end)).putString(Prefs.EFF, String.valueOf(eff))
                    .putString(Prefs.DEPARTURE, time).putString(Prefs.CAR_CONFIRMED, "1")
                    .putString(Prefs.CAR_SESSION, MonitorService.liveSessionId)
                    .putLong(Prefs.CAR_ENTERED, System.currentTimeMillis()).apply();
            dialog.dismiss();
            if (tab == 0) refreshHome();
        }));
        dialog.show();
    }

    private EditText goalInput(LinearLayout layout, String label, String key, int type) {
        TextView caption = tv(label, 13, MUTED, false);
        layout.addView(caption, lp(-1, -2, 0, 8, 0, 2));
        EditText input = new EditText(this);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setTextColor(TXT);
        boolean confirmed = Prefs.flag(this, Prefs.CAR_CONFIRMED)
                && MonitorService.liveSessionId.equals(Prefs.str(this, Prefs.CAR_SESSION));
        input.setText(!confirmed && key.equals(Prefs.START_PCT) ? "" : Prefs.str(this, key));
        layout.addView(input);
        return input;
    }

    private double goalNumber(EditText input) {
        return num(input.getText().toString().replace(',', '.'), Double.NaN);
    }

    // ------------------------------------------------------------------ «Постоянная мощность»

    /** Line under the panel: "" while the mode is off; the service's decision while it runs. */
    private String constantPowerLine(boolean running) {
        if (!Prefs.flag(this, Prefs.CP_ON)) return "";
        String head = ConstantPower.head(Prefs.num(this, Prefs.CP_KW));
        if (!running) return head + " · мониторинг выключен";
        String line = MonitorService.cpLine;
        return line.isEmpty() ? head : line;
    }

    private int constantPowerColor(boolean running, String line) {
        int level = running && !line.isEmpty() ? MonitorService.cpLevel : ConstantPower.QUIET;
        return level == ConstantPower.WARN ? Pult.ROSE : level == ConstantPower.NORMAL ? PULT_AMBER : MUTED;
    }

    private void refreshConstantPower(boolean running) {
        String line = constantPowerLine(running);
        cpText.setText(line);
        cpText.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
        cpText.setTextColor(constantPowerColor(running, line));
        double target = Prefs.num(this, Prefs.CP_KW);
        nowPanel.setTarget(line.isEmpty() || !(target > 0) ? Double.NaN : target,
                running && MonitorService.cpLevel != ConstantPower.QUIET);
    }

    /** Appended to the confirmation of a current set by hand. */
    private String constantPowerPauseNote() {
        return Prefs.flag(this, Prefs.CP_ON) && !Prefs.flag(this, Prefs.CP_PAUSED)
                ? "\n\nПостоянная мощность встанет на паузу; продолжить — удержанием цифры кВт на Пульте." : "";
    }

    /**
     * Target power for «Постоянная мощность» (owner, 18.12.2026): opened by holding the kW figure on the Pult for 2 s.
     * The slider runs in 0.1 kW from the station minimum to the line limit at the present voltage. The regulator itself
     * is ConstantPower, run by MonitorService; nothing is sent from here.
     */
    private void showConstantPower() {
        final boolean on = Prefs.flag(this, Prefs.CP_ON), paused = on && Prefs.flag(this, Prefs.CP_PAUSED);
        final double saved = Prefs.num(this, Prefs.CP_KW);
        int[] spec = MonitorService.currentSpec();
        double limit = Prefs.get(this).contains(Prefs.MAX_AMPS) ? Prefs.num(this, Prefs.MAX_AMPS) : 0;
        String problem = !(limit > 0)
                ? "Сначала задайте допустимый ток вашей линии: «Ещё → Настройки → Безопасность управления». Режим повышает ток только до этого предела."
                : spec == null ? "Номинал станции ещё не получен. Включите мониторинг и дождитесь связи со станцией по Wi-Fi."
                : Math.min(spec[2], Math.floor(limit)) < spec[1]
                ? "Предел линии " + (int) limit + " А ниже минимального тока станции " + spec[1] + " А." : "";
        if (!problem.isEmpty()) {
            AlertDialog.Builder b = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("Постоянная мощность").setMessage(problem).setNegativeButton("Закрыть", null);
            if (!(limit > 0)) b.setPositiveButton("Открыть настройки", (d, w) -> { moreSub = 2; showTab(4); });
            if (on) b.setNeutralButton("Выключить режим", (d, w) -> setConstantPower(false, saved));
            b.show();
            return;
        }
        final int min = spec[1], cap = (int) Math.min(spec[2], Math.floor(limit));
        long now = System.currentTimeMillis();
        TelemetrySnapshot reading = MonitorService.telemetry;
        double measured = MonitorService.cpVolts;
        if (!Double.isFinite(measured)) measured = reading.number(Prefs.str(this, Prefs.DP_VOLTAGE), 10, now);
        final boolean assumed = !(measured > 50);
        final double volts = assumed ? 230 : measured;
        double kwNow = reading.number("109", 10, now);
        double initial = saved > 0 ? saved : kwNow > 0 ? kwNow : volts * min / 1000;
        int start = (int) Math.round(initial * 10);
        // Tenths of a kW; a saved target outside today's range stays where it was.
        final int from = Math.min((int) Math.ceil(volts * min / 100), start), to = Math.max((int) Math.floor(volts * cap / 100), start);

        LinearLayout layout = vbox();
        layout.setPadding(dp(20), dp(8), dp(20), dp(4));
        final TextView value = tv("", 40, PULT_AMBER, false);
        value.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        layout.addView(value);
        final TextView hint = tv("", 13, MUTED, false);
        layout.addView(hint, lp(-1, -2, 0, 4, 0, 8));
        LinearLayout row = hbox();
        row.setGravity(Gravity.CENTER_VERTICAL);
        final SeekBar bar = new SeekBar(this);
        bar.setMax(to - from);
        bar.setProgress(start - from);
        bar.setContentDescription("Цель мощности, киловатты");
        bar.setProgressTintList(ColorStateList.valueOf(PULT_AMBER));
        bar.setThumbTintList(ColorStateList.valueOf(0xFFFFF6E6));
        final Runnable show = () -> {
            double kw = (from + bar.getProgress()) / 10.0, need = kw * 1000 / volts;
            value.setText(ConstantPower.one(kw) + " кВт");
            String at = " при " + Math.round(volts) + " В" + (assumed ? " (сеть пока неизвестна)" : "");
            hint.setText(need >= cap + ConstantPower.DEADBAND_A ? "больше предела: упор " + cap + " А" + at
                    : need <= min - ConstantPower.DEADBAND_A ? "меньше минимума станции " + min + " А" + at
                    : "≈ " + ConstantPower.amps(kw, volts, min, cap) + " А" + at);
        };
        Button minus = pill("−", CARD2, TXT);
        minus.setMinWidth(0); minus.setMinimumWidth(0); minus.setPadding(0, 0, 0, 0);
        minus.setContentDescription("Меньше на 0,1 кВт");
        minus.setOnClickListener(v -> { bar.setProgress(bar.getProgress() - 1); haptics.tick(this); show.run(); });
        row.addView(minus, new LinearLayout.LayoutParams(dp(44), dp(44)));
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(44), 1));
        Button plus = pill("+", CARD2, TXT);
        plus.setMinWidth(0); plus.setMinimumWidth(0); plus.setPadding(0, 0, 0, 0);
        plus.setContentDescription("Больше на 0,1 кВт");
        plus.setOnClickListener(v -> { bar.setProgress(bar.getProgress() + 1); haptics.tick(this); show.run(); });
        row.addView(plus, new LinearLayout.LayoutParams(dp(44), dp(44)));
        layout.addView(row);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) haptics.tick(MainActivity.this); show.run(); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        String state = paused ? "Сейчас на паузе: ток задан вручную.\n\n" : "";
        layout.addView(tv(state + "Ток меняется сам по 1 А, от " + min + " до " + cap + " А: при большом расхождении раз в 15 с, "
                + "рядом с целью не чаще раза в минуту. Только по домашнему Wi-Fi. Уступает защите от просадки; ниже "
                + Math.round(Prefs.num(this, Prefs.SAG_V)) + " В ток не повышает. Ручная установка тока ставит режим на паузу.",
                12, MUTED, false), lp(-1, -2, 0, 10, 0, 0));
        show.run();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        AlertDialog.Builder b = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Постоянная мощность").setView(scroll).setNegativeButton("Отмена", null)
                .setPositiveButton(!on ? "Включить" : paused ? "Продолжить" : "Сохранить",
                        (d, w) -> setConstantPower(true, (from + bar.getProgress()) / 10.0));
        if (on) b.setNeutralButton("Выключить режим", (d, w) -> setConstantPower(false, saved));
        b.show();
    }

    private void setConstantPower(boolean on, double kw) {
        if (on && !(kw > 0)) return;
        SharedPreferences.Editor edit = Prefs.get(this).edit()
                .putString(Prefs.CP_ON, on ? "1" : "0").putString(Prefs.CP_PAUSED, "0");
        if (on) edit.putString(Prefs.CP_KW, String.format(Locale.US, "%.1f", kw));
        edit.apply();
        History.event(System.currentTimeMillis(), "info",
                on ? "Постоянная мощность: цель " + ConstantPower.one(kw) + " кВт" : "Постоянная мощность выключена", "", "{}");
        haptics.confirmed(this);
        if (tab == 0) refreshHome();
        if (tab == 1) refreshControl();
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
                if (user && spec != null) {
                    curDirty = true;
                    curVal.setText((spec[1] + p) + " А");
                    haptics.tick(MainActivity.this);
                }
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
                int curSet = (int) num(str(viaCloud ? MonitorService.cloudView.json() : parse(MonitorService.lastDps), dpId), -1);
                String warn = amps > curSet && curSet > 0 ? "\n\nВы увеличиваете ток: убедитесь, что проводка и автомат рассчитаны на " + amps + " А." : "";
                confirm("Установить ток " + amps + " А?", (viaCloud ? CLOUD_NOTE + "\n\n" : "") + "Зарядка изменит ток прямо сейчас. Предел приложения: "
                        + (int) Prefs.num(MainActivity.this, Prefs.MAX_AMPS) + " А (меняется в Настройках)." + warn + constantPowerPauseNote(), new Runnable() {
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
        scenarioStatus = tv("", 13, MUTED, false);
        c2.addView(scenarioStatus, lp(-1, -2, 0, 0, 0, 8));
        startBtn = pill("▶  Запустить зарядку", GREEN, 0xFF04130D);
        stopBtn = pill("■  Остановить зарядку", RED, 0xFFFFFFFF);
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Запустить зарядку?", viaCloud ? CLOUD_NOTE : "Зарядка начнёт отдавать ток машине.", new Runnable() {
                    @Override public void run() { send("Запуск зарядки", "124", "OpenCharging"); }
                });
            }
        });
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("Остановить зарядку?", viaCloud ? CLOUD_NOTE : "Будет отправлена команда остановки. Мониторинг продолжит наблюдение.", new Runnable() {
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
        Button setupGoal = pill("Настроить и подтвердить цель", CARD2, BLUE);
        setupGoal.setOnClickListener(v -> editGoal());
        c5.addView(setupGoal, lp(-1, dp(46), 0, 10, 0, 0));

        // scenarios
        box.addView(tv("Сценарии (автоматизации)", 18, TXT, true), lp(-1, -2, 0, 4, 0, 4));
        box.addView(tv("Все выключены по умолчанию. Работают, пока включён мониторинг и есть связь. Токи всегда ограничены защитным пределом.", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 10));

        LinearLayout s1 = card(box);
        flagSwitch(s1, "🛡 Защита от просадки напряжения", Prefs.AUTO_SAG);
        s1.addView(tv("Если напряжение ниже порога 10 секунд, снижает ток; вернёт прежний, когда сеть восстановится на минуту.", 12, MUTED, false), lp(-1, -2, 0, 4, 0, 0));
        field(s1, "Порог напряжения, В", Prefs.SAG_V, InputType.TYPE_CLASS_NUMBER);
        field(s1, "Ток при просадке, А", Prefs.SAG_A, InputType.TYPE_CLASS_NUMBER);
        s1.addView(saveButton(), lp(-1, dp(44), 0, 8, 0, 0));

        LinearLayout sp = card(box);
        sp.addView(tv("⚡ Постоянная мощность", 15, TXT, true));
        sp.addView(tv("Держит заданные кВт: при просадке сети повышает ток, при росте напряжения снижает, по 1 А и только до предела линии. "
                + "Только по домашнему Wi-Fi; уступает защите от просадки. На Пульте: удерживайте цифру кВт 2 секунды.", 12, MUTED, false),
                lp(-1, -2, 0, 4, 0, 0));
        cpScenario = tv("", 13, MUTED, false);
        sp.addView(cpScenario, lp(-1, -2, 0, 8, 0, 0));
        Button cpSetup = pill("Настроить", CARD2, BLUE);
        cpSetup.setOnClickListener(v -> showConstantPower());
        sp.addView(cpSetup, lp(-1, dp(44), 0, 8, 0, 0));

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
        viaCloud = MonitorService.cloudControl(this) && Boolean.TRUE.equals(MonitorService.cloudOnline)
                && !MonitorService.cloudView.values.isEmpty();
        boolean ok = (fresh() && "3.3".equals(MonitorService.protocol) || viaCloud) && !MonitorService.observationOnly;
        String status = Prefs.flag(this, Prefs.MANUAL_HOLD) ? "Автозапуск приостановлен до подтверждённого ручного запуска." : "";
        if (Prefs.flag(this, Prefs.SCHED_ON)) {
            status += (status.isEmpty() ? "" : " ") + "Окно " + Prefs.str(this, Prefs.SCHED_START) + "–"
                    + Prefs.str(this, Prefs.SCHED_STOP) + " · " + Tariff.zone(this);
        }
        if (!Prefs.flag(this, Prefs.CONTROL_VERIFIED + "_start") || !Prefs.flag(this, Prefs.CONTROL_VERIFIED + "_stop")) {
            status += (status.isEmpty() ? "" : " ") + "Автоматический запуск и остановка становятся доступны после подтверждения соответствующей ручной команды.";
        }
        scenarioStatus.setText(status);
        scenarioStatus.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        String cp = constantPowerLine(MonitorService.running);
        cpScenario.setText(cp.isEmpty() ? "Выключено" : cp);
        cpScenario.setTextColor(constantPowerColor(MonitorService.running, cp));
        ctlStatus.setText(MonitorService.observationOnly ? "Только наблюдение. Для управления перезапустите мониторинг обычной кнопкой."
                : !MonitorService.running ? "Мониторинг выключен: включите его на главной вкладке, чтобы управлять зарядкой."
                : viaCloud ? "Управление через облако Tuya: ток, запуск и остановка. Таймеры и RFID — только по домашнему Wi-Fi."
                : MonitorService.remote ? "Через облако только наблюдение. Включите «Управление через облако» в настройках Tuya."
                : !MonitorService.connected ? "Нет связи с зарядкой: команды недоступны."
                : !"3.3".equals(MonitorService.protocol) ? "Управление проверено только для протокола 3.3 (сейчас " + MonitorService.protocol + ")."
                : "✅ Связь есть. Каждая команда проверяется по ответу зарядки и записывается в журнал.");
        ctlStatus.setTextColor(ok ? GREEN : YELLOW);
        for (View v : ctlViews) { v.setEnabled(ok); v.setAlpha(ok ? 1f : 0.45f); }

        JSONObject d = viaCloud ? MonitorService.cloudView.json() : parse(MonitorService.lastDps);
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
        toast(err == null ? "Команда ожидает отправки: " + label : err);
    }

    // ------------------------------------------------------------------ CHART

    private void buildChart(FrameLayout content) {
        LinearLayout box = panel(content, 2);
        buildChartTop(box);

        Button viewMode = pill("Вид: свечи", CARD2, TXT);
        viewMode.setOnClickListener(v -> {
            lineMode = !lineMode;
            chartV.setLineMode(lineMode); chartA.setLineMode(lineMode);
            viewMode.setText(lineMode ? "Вид: линия" : "Вид: свечи");
            refreshChart(true);
        });
        box.addView(viewMode, lp(-1, -2, 0, 0, 0, 8));
        box.addView(tv("Таймфрейм", 12, MUTED, false), lp(-1, -2, 0, 0, 0, 4));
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

        LinearLayout c3 = card(box);
        c3.addView(tv("Мощность станции, кВт", 14, TXT, true));
        chartPower = new CandleChart(this, CandleChart.Metric.POWER);
        chartPower.setInteractive(false); chartPower.setLineMode(true);
        c3.addView(chartPower, lp(-1, dp(142), 0, 8, 0, 0));
        LinearLayout c4 = card(box);
        c4.addView(tv("Температура станции, °C", 14, TXT, true));
        chartTemp = new CandleChart(this, CandleChart.Metric.TEMPERATURE);
        chartTemp.setInteractive(false); chartTemp.setLineMode(true);
        c4.addView(chartTemp, lp(-1, dp(142), 0, 8, 0, 0));

        // both charts share one time window; scrolling or zooming by hand leaves the preset period
        chartV.setPeer(chartA);
        chartA.setPeer(chartV);
        Runnable manual = new Runnable() {
            @Override public void run() { rangeSel = -1; styleChartChips(); updateExtraChartWindow(); }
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
        TextView c = tv(text, 12, MUTED, true);
        c.setGravity(Gravity.CENTER);
        c.setSingleLine(true);
        c.setPadding(dp(3), 0, dp(3), 0);
        c.setMinHeight(dp(30));
        c.setBackground(round(CARD, 18));
        return c;
    }

    private void applyTf(long tf) {
        tfMs = tf;
        chartV.setTimeframe(tf);
        chartA.setTimeframe(tf);
        chartPower.setTimeframe(tf); chartTemp.setTimeframe(tf);
    }

    private void updateExtraChartWindow() {
        chartPower.applyWindow(chartV.from(), chartV.to(), chartV.isFollowing());
        chartTemp.applyWindow(chartV.from(), chartV.to(), chartV.isFollowing());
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
        if (force) bigAt = 0;
        refreshChartTop();
        long now = System.currentTimeMillis();
        if (!force && now - chartAt < 5000) return;
        chartAt = now;
        long keep = History.keepFor(this);
        List<History.Candle> base = History.candlesSince(now - keep);
        List<History.Event> ev = History.events();
        List<JSONObject> gaps = History.gapsSince(now - keep);
        chartV.setGaps(gaps); chartA.setGaps(gaps);
        chartV.setBase(base, ev, now);
        chartA.setBase(base, ev, now);
        chartPower.setBase(base, ev, now); chartTemp.setBase(base, ev, now);
        chartPower.setGaps(gaps); chartTemp.setGaps(gaps);
        updateExtraChartWindow();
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
                + "  ·  окно просмотра " + (int) Prefs.num(this, Prefs.HISTORY_DAYS) + " дн.");
    }

    // ------------------------------------------------------------------ STATISTICS / WALLET

    private void buildStats(FrameLayout content) {
        LinearLayout box = panel(content, 3);
        buildMoneyTop(box);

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
        refreshMoneyTop();
        long now = System.currentTimeMillis();
        statsAt = now;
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
        double kwh = 0, kN = 0, kD = 0, unknown = 0, total = 0;
        int incomplete = 0, interrupted = 0;
        for (History.Session s : all) {
            if (s.t0 < from || s.t0 >= to) continue;
            stShown.add(s);
            kwh += s.kwh; kN += s.kwhNight; kD += s.kwhDay;
            unknown += s.kwhUnknown; total += Tariff.cost(this, s);
            if (!s.startKnown || !s.endKnown || s.gapMs > 0) incomplete++;
            interrupted += s.interruptions;
            if (s.interruptions == 0 && (s.reason.contains("прерван") || s.reason.contains("неизвестно"))) interrupted++;
        }
        Collections.reverse(stShown);
        stWallet.setText((unknown > 0 ? "от " : "") + f2(total) + " " + cur);
        stWalletSub.setText(f1(kwh) + " кВт·ч  ·  " + stShown.size() + " сесс."
                + (incomplete > 0 ? " · с неполными данными: " + incomplete : ""));
        stSplit.setText("Ночь " + f1(kN) + " кВт·ч   ·   День " + f1(kD) + " кВт·ч"
                + (unknown > 0 ? "\nБез точного тарифа: " + f1(unknown) + " кВт·ч" : "")
                + (interrupted > 0 ? "\nПрерывания или неизвестное окончание: " + interrupted : ""));

        // New sessions attribute observed increments to their local date, even across midnight.
        // Imported rows have no per-day observations and remain estimated by their session start.
        java.time.ZoneId zone = Tariff.zone(this);
        java.time.LocalDate firstDay = java.time.Instant.ofEpochMilli(stMode == 3 ? now : from).atZone(zone).toLocalDate();
        boolean monthly = stMode >= 2;
        if (stMode == 3) firstDay = firstDay.withDayOfMonth(1).minusMonths(11);
        int slots = stMode == 0 ? 7 : stMode == 1 ? firstDay.lengthOfMonth() : 12;
        String[] labels = new String[slots];
        double[] values = new double[slots];
        for (int i = 0; i < slots; i++) {
            java.time.LocalDate date = monthly ? firstDay.plusMonths(i) : firstDay.plusDays(i);
            labels[i] = monthly ? String.format(Locale.US, "%02d", date.getMonthValue()) : String.valueOf(date.getDayOfMonth());
        }
        boolean legacyAllocations = false;
        for (History.Session session : all) {
            if (session.daily.length() == 0) {
                if (!Double.isNaN(session.costKnown)) continue;
                java.time.LocalDate date = java.time.Instant.ofEpochMilli(session.t0).atZone(zone).toLocalDate();
                int index = dateIndex(firstDay, date, monthly);
                if (index >= 0 && index < slots) {
                    values[index] += stMoney ? Tariff.cost(this, session) : session.kwh;
                    legacyAllocations = true;
                }
                continue;
            }
            Iterator<String> dates = session.daily.keys();
            while (dates.hasNext()) {
                String key = dates.next();
                int index = dateIndex(firstDay, java.time.LocalDate.parse(key), monthly);
                JSONObject bucket = session.daily.optJSONObject(key);
                if (index >= 0 && index < slots && bucket != null) values[index] += bucket.optDouble(stMoney ? "cost" : "kwh", 0);
            }
        }
        barsTitle.setText((stMoney ? "Учтённые расходы" : "Наблюдаемая энергия") + (monthly ? " по месяцам" : " по дням")
                + (legacyAllocations ? " · старые записи по дате начала" : ""));
        bars.set(values, labels, stMoney ? BLUE : GREEN, stMoney ? cur : "кВт·ч");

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
            else if ((e.title.contains("Связь с зарядкой восстановлена") || e.title.contains("Связь со станцией восстановлена")) && start > 0) {
                long dd = e.t - start;
                count++; totalOut += dd; longest = Math.max(longest, dd);
                start = 0;
            }
        }
        boolean ongoing = start > 0 && MonitorService.running && !MonitorService.connected;
        if (ongoing) { count++; totalOut += now - start; longest = Math.max(longest, now - start); }
        stOutage.setText(count == 0 ? "В сохранённых событиях пропаданий связи нет." : "Случаев: " + count + "   ·   всего " + dur(totalOut) + "   ·   самое долгое " + dur(longest)
                + (ongoing ? "\nСейчас связи нет (с " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(start)) + ")." : "")
                + "\nПричина потери связи неизвестна: возможны питание станции или Wi-Fi.");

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
            top.addView(tv((s.kwhUnknown > 0 ? "от " : "") + f2(Tariff.cost(this, s)) + " " + cur, 14, s.reason.equals("прервана") ? RED : GREEN, true));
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

    private int dateIndex(java.time.LocalDate first, java.time.LocalDate date, boolean monthly) {
        if (monthly) return (int) java.time.temporal.ChronoUnit.MONTHS.between(first.withDayOfMonth(1), date.withDayOfMonth(1));
        return (int) java.time.temporal.ChronoUnit.DAYS.between(first, date);
    }

    private void showSession(History.Session s) {
        String cur = Prefs.str(this, Prefs.CURRENCY);
        SimpleDateFormat full = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
        double pd = s.pDay > 0 ? s.pDay : Tariff.dayPrice(this), pn = s.pNight > 0 ? s.pNight : Tariff.nightPrice(this);
        double hrs = Math.max(1 / 60.0, (s.t1 - s.t0) / 3600000.0);
        StringBuilder sb = new StringBuilder();
        sb.append("КОГДА\n");
        sb.append("  Подключено:      ").append(s.plugAt > 0 ? full.format(new Date(s.plugAt)) : "неизвестно (до запуска мониторинга)").append('\n');
        sb.append("  Зарядка началась: ").append(s.startKnown ? "" : "≈ ").append(full.format(new Date(s.t0))).append('\n');
        sb.append("  Закончилась:     ").append(s.endKnown ? full.format(new Date(s.t1)) : "точное время неизвестно").append('\n');
        sb.append("  Длительность:    ").append(dur(s.t1 - s.t0)).append('\n');
        if (s.plugAt > 0 && s.t0 > s.plugAt) sb.append("  Ожидание старта: ").append(dur(s.t0 - s.plugAt)).append('\n');
        sb.append("\nОТКУДА НАЧАЛАСЬ\n  ").append(s.source.isEmpty() ? "не определено" : s.source).append('\n');
        sb.append("ЧЕМ ЗАКОНЧИЛАСЬ\n  ").append(s.reason).append('\n');
        sb.append("\nЭНЕРГИЯ И ДЕНЬГИ\n");
        sb.append("  Всего:  ").append(f2(s.kwh)).append(" кВт·ч\n");
        sb.append("  Ночь: ").append(f2(s.kwhNight)).append(" кВт·ч · день: ").append(f2(s.kwhDay)).append(" кВт·ч\n");
        sb.append("  Учтённая стоимость: ").append(f2(Tariff.cost(this, s))).append(' ').append(cur).append('\n');
        if (s.kwhUnknown > 0) sb.append("  Без точного тарифа: ").append(f2(s.kwhUnknown)).append(" кВт·ч\n");
        if (s.observedFrom > 0) sb.append("  Наблюдение: ").append(full.format(new Date(s.observedFrom)))
                .append(" — ").append(full.format(new Date(s.observedTo))).append('\n');
        if (s.interruptions > 0) sb.append("  Прерывания: ").append(s.interruptions).append('\n');
        if (s.gapMs > 0) sb.append("  Пробелы: ").append(dur(s.gapMs)).append('\n');
        if (!s.coverageNote.isEmpty()) sb.append("  ").append(s.coverageNote).append('\n');
        List<History.Event> timeline = History.events();
        int entries = 0;
        for (History.Event event : timeline) {
            if (event.t < s.t0 || event.t > s.t1 + 5000) continue;
            if (entries++ == 0) sb.append("\nСОБЫТИЯ СЕССИИ\n");
            if (entries > 20) { sb.append("  Остальные события — на графике\n"); break; }
            sb.append("  ").append(full.format(new Date(event.t))).append("  ").append(event.title).append('\n');
        }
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
                .setView(sv).setNeutralButton("Сравнить", (d, which) -> chooseComparison(s))
                .setNegativeButton("На график", (d, which) -> focusChart(s.t0, Math.max(s.t0 + 60000L, s.t1)))
                .setPositiveButton("Закрыть", null).show();
    }

    private void focusChart(long from, long to) {
        showTab(2);
        rangeSel = -1;
        long pad = Math.max(120000L, (to - from) / 12);
        applyTf(autoTf(to - from + 2 * pad));
        chartV.showWindow(from - pad, to + pad);
        refreshChart(true);
    }

    private void chooseComparison(History.Session first) {
        ArrayList<History.Session> choices = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        SimpleDateFormat date = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        List<History.Session> all = History.sessions();
        for (int i = all.size() - 1; i >= 0 && choices.size() < 30; i--) {
            History.Session other = all.get(i);
            if (first.id.equals(other.id) && first.t0 == other.t0) continue;
            choices.add(other); labels.add(date.format(new Date(other.t0)) + " · " + f1(other.kwh) + " кВт·ч");
        }
        if (choices.isEmpty()) { toast("Нужна ещё одна сессия"); return; }
        new AlertDialog.Builder(this).setTitle("Сравнить с сессией")
                .setItems(labels.toArray(new String[0]), (d, which) -> showComparison(first, choices.get(which))).show();
    }

    private void showComparison(History.Session first, History.Session second) {
        LinearLayout content = vbox();
        content.setPadding(dp(16), dp(8), dp(16), dp(8));
        long span = Math.max(60000L, Math.max(first.t1 - first.t0, second.t1 - second.t0));
        for (History.Session session : new History.Session[]{first, second}) {
            String date = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(session.t0));
            content.addView(tv(date + " · " + f1(session.kwh) + " кВт·ч · " + dur(session.t1 - session.t0), 14, TXT, true));
            CandleChart chart = new CandleChart(this, false);
            chart.setInteractive(false); chart.setLineMode(true); chart.setRelativeTime(session.t0);
            List<History.Candle> readings = History.candlesSince(session.t0 - Math.floorMod(session.t0, History.BUCKET));
            readings.removeIf(k -> k.t > session.t1);
            chart.setBase(readings, new ArrayList<History.Event>(), session.t1);
            chart.setGaps(History.gapsSince(session.t0));
            chart.showWindow(session.t0, session.t0 + span);
            content.addView(chart, lp(-1, dp(125), 0, 6, 0, 12));
        }
        content.addView(tv("Ток, А · одна шкала времени от начала каждой сессии", 12, MUTED, false));
        new AlertDialog.Builder(this).setTitle("Сравнение сессий").setView(content).setPositiveButton("Закрыть", null).show();
    }

    /** Writes the sessions of the shown period to Downloads as a spreadsheet-friendly CSV (semicolons, decimal comma, UTF-8 BOM). */
    private void exportCsv() {
        if (stShown.isEmpty()) { toast("Нет сессий для экспорта"); return; }
        if (Build.VERSION.SDK_INT < 29) { toast("Экспорт доступен на Android 10 и новее"); return; }
        String cur = Prefs.str(this, Prefs.CURRENCY);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("Подключено;Старт;Конец;Минут;кВт·ч;кВт·ч ночь;кВт·ч день;Цена ночь;Цена день;Учтённая сумма ").append(cur)
                .append(";кВт·ч без тарифа;Начало наблюдалось;Конец наблюдался;Пробелы сек;Ток средний;Ток макс;Напряжение мин;Напряжение макс;Откуда;Чем закончилась\n");
        for (int i = stShown.size() - 1; i >= 0; i--) {
            History.Session s = stShown.get(i);
            double pd = s.pDay > 0 ? s.pDay : Tariff.dayPrice(this), pn = s.pNight > 0 ? s.pNight : Tariff.nightPrice(this);
            sb.append(s.plugAt > 0 ? f.format(new Date(s.plugAt)) : "").append(';').append(f.format(new Date(s.t0))).append(';')
                    .append(f.format(new Date(s.t1))).append(';').append((s.t1 - s.t0) / 60000).append(';')
                    .append(csvNum(s.kwh)).append(';').append(csvNum(s.kwhNight)).append(';').append(csvNum(s.kwhDay)).append(';')
                    .append(csvNum(pn)).append(';').append(csvNum(pd)).append(';').append(csvNum(Tariff.cost(this, s))).append(';')
                    .append(csvNum(s.kwhUnknown)).append(';').append(s.startKnown).append(';').append(s.endKnown).append(';').append(s.gapMs / 1000).append(';')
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
            t.setPadding(dp(8), dp(14), dp(8), dp(14));
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showMore(idx); }
            });
            moreSeg[i] = t;
            seg.addView(t, lp(0, -2, i == 0 ? 0 : 6, 0, 0, 0));
            ((LinearLayout.LayoutParams) t.getLayoutParams()).weight = 1f;
        }
        box.addView(seg, lp(-1, -2, 0, 0, 0, 12));
        LinearLayout scen = card(box);
        LinearLayout scenRow = hbox();
        scenRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout scenText = vbox();
        scenText.addView(tv("Сценарии и управление", 15, TXT, true));
        scenText.addView(tv("Таймеры, RFID, автоматизация по сети и расписанию", 12, MUTED, false), lp(-1, -2, 0, 3, 0, 0));
        scenRow.addView(scenText, new LinearLayout.LayoutParams(0, -2, 1));
        scenRow.addView(tv("›", 20, BLUE, true));
        scen.addView(scenRow);
        scen.setOnClickListener(v -> showTab(1));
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
        JSONObject incident = snap.optJSONObject("_incident");
        snap.remove("_incident");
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

        if (incident != null) {
            appendIncident(sb, incident, full);
        } else {
            sb.append("\nВЕРОЯТНАЯ ПРИЧИНА (по данным зарядки)\n").append(explain(e, snap, minV)).append('\n');
            sb.append("\nДАННЫЕ ЗАРЯДКИ В ЭТОТ МОМЕНТ\n").append(dpLines(snap));
        }
        if (volts.length() > 0) sb.append("\nНапряжение перед событием, В:\n  ").append(volts).append('\n');

        List<History.Change> ch = History.changes();
        StringBuilder cs = new StringBuilder();
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (History.Change c : ch) {
            if (c.t >= e.t - 120000 && c.t <= e.t) {
                cs.append("  ").append(tf.format(new Date(c.t))).append("  ").append(dpName(c.dp)).append(": ")
                        .append(c.from).append(" → ").append(c.to).append('\n');
            }
        }
        sb.append("\nЧТО МЕНЯЛОСЬ ЗА 2 МИНУТЫ ДО СОБЫТИЯ\n").append(cs.length() == 0 ? "  Изменения в журнале не зафиксированы.\n" : cs.toString());
        sb.append("\nИсточник: ответы станции Tuya. Статус подключения и ошибка CP помогают судить о взаимодействии с машиной. ")
                .append("Сырые сигналы CP и коды BMS автомобиля в этих ответах отсутствуют.");

        TextView t = tv(sb.toString(), 12, TXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView s = new ScrollView(this);
        s.addView(t);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle(e.title).setView(s)
                .setNeutralButton("На график", (dialog, which) -> focusChart(e.t - 10 * 60000L, e.t + 10 * 60000L))
                .setPositiveButton("Закрыть", null).show();
    }

    private void appendIncident(StringBuilder out, JSONObject incident, SimpleDateFormat timeFormat) {
        out.append("\nПОСЛЕДОВАТЕЛЬНОСТЬ\n");
        appendIncidentSample(out, "При зарядке", incident.optJSONObject("priorFlow"), timeFormat);
        appendIncidentSample(out, "Первый низкий замер", incident.optJSONObject("firstLow"), timeFormat);
        appendIncidentSample(out, "Повторный низкий замер", incident.optJSONObject("repeatedLow"), timeFormat);
        long lastReply = incident.optLong("lastReplyAt");
        if (lastReply > 0) out.append("Последний ответ станции: ").append(timeFormat.format(new Date(lastReply))).append('\n');
        if (!"low_online".equals(incident.optString("type"))) out.append("Ток после потери связи неизвестен.\n");
        JSONObject first = incident.optJSONObject("firstLow");
        if (first != null) out.append("\nDP ПЕРВОГО НИЗКОГО ЗАМЕРА\n").append(dpLines(first.optJSONObject("frame")));
        out.append("\nDP ПОСЛЕДНЕГО ОТВЕТА СТАНЦИИ\n").append(dpLines(incident.optJSONObject("lastFrame")));
    }

    private void appendIncidentSample(StringBuilder out, String label, JSONObject sample, SimpleDateFormat timeFormat) {
        if (sample == null) return;
        out.append(label).append(" · ").append(timeFormat.format(new Date(sample.optLong("at"))))
                .append('\n').append("  ").append(metric(sample.optDouble("amps"), " А", 1));
        if (sample.has("volts")) out.append(" · ").append(metric(sample.optDouble("volts"), " В", 1));
        if (sample.has("state")) out.append(" · ").append(sample.optString("state"));
        if (sample.has("fault")) {
            int fault = sample.optInt("fault");
            out.append(" · ").append(fault == 0 ? "станция не сообщила о неисправности" : MonitorService.faultNames(fault));
        }
        out.append('\n');
    }

    private String explain(History.Event e, JSONObject snap, double minV) {
        String state = str(snap, Prefs.str(this, Prefs.DP_STATE));
        int fault = (int) num(str(snap, Prefs.str(this, Prefs.DP_FAULT)), 0);
        String op = str(snap, "124");
        StringBuilder r = new StringBuilder();
        if (e.title.contains("не отвечает")) {
            r.append("  Станция перестала отвечать по Wi-Fi. Причина не установлена.\n");
            if (!Double.isNaN(minV) && minV < 190) r.append("  За минуту до этого напряжение просело до ").append(f1(minV)).append(" В — похоже на сбой сети.\n");
            else if (!Double.isNaN(minV)) r.append("  Напряжение перед пропажей было нормальным (мин. ").append(f1(minV)).append(" В). Это не позволяет отличить сбой питания от потери Wi-Fi.\n");
        } else if (e.title.contains("Ток пропал") || e.title.contains("Зарядка прервалась")) {
            if (fault != 0) r.append("  Зарядка сообщает неисправность: ").append(MonitorService.faultNames(fault)).append(".\n");
            if (!Double.isNaN(minV) && minV < 190) r.append("  Перед остановкой напряжение просело до ").append(f1(minV)).append(" В. Это возможная причина, если станция включила защиту.\n");
            if ("connect".equals(state) || "wait_charing".equals(state)) r.append("  Зарядка вернулась в состояние «").append(stateText(state)).append("»: по одному этому статусу причину определить нельзя.\n");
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

        LinearLayout cloud = card(box);
        cloud.addView(tv("Интернет · Tuya", 16, TXT, true));
        cloud.addView(tv("Без локальной связи проверяем Tuya при открытии и раз в 30 минут. Уведомления приходят только о пропаже и появлении света, остальное пишется в журнал. Для обновления нажмите Tuya на пульте. При падении тока повторим проверку через 10 с. Команды и сценарии доступны только локально.", 13, MUTED, false));
        flagSwitch(cloud, "Резерв через интернет", CloudSettings.ON);
        flagSwitch(cloud, "Западная Европа (выкл. — Центральная)", CloudSettings.WEST);
        flagSwitch(cloud, "Управление через облако", CloudSettings.CONTROL);
        cloud.addView(tv("Вне дома: ток, запуск и остановка через Tuya, только вручную и после подтверждения на экране. "
                + "Нужно право управления в проекте Tuya (аккаунт приложения привязан с правом управления). "
                + "Автоматические сценарии через облако не работают.", 12, MUTED, false));
        EditText client = field(cloud, "Access ID проекта", CloudSettings.ID, InputType.TYPE_CLASS_TEXT);
        EditText password = field(cloud, "Access Secret · пусто — сохранить прежний", CloudSettings.SECRET,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setText("");
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        Button check = pill("Проверить облако", YELLOW, 0xFF111111);
        TextView test = tv("Один запрос показаний без запуска мониторинга", 13, MUTED, false);
        cloud.addView(check);
        cloud.addView(test);
        check.setOnClickListener(v -> {
            String id = client.getText().toString().trim(), secret = password.getText().toString().trim();
            String device = fields.get(Prefs.DEV_ID).getText().toString().trim();
            String dp = fields.get(Prefs.DP_CURRENT).getText().toString().trim();
            boolean west = Prefs.flag(this, CloudSettings.WEST);
            check.setEnabled(false);
            test.setText("Запрашиваю показания…");
            new Thread(() -> {
                String result;
                try {
                    CloudReader reader = new CloudReader(id, secret.isEmpty() ? CloudSettings.decrypt(this) : secret, device, west);
                    TelemetrySnapshot data = reader.read(dp);
                    long age = (System.currentTimeMillis() - data.receivedAt) / 1000;
                    result = "Tuya ответила · DP " + dp + " = " + data.values.get(dp) + " · " + age + " с назад"
                            + (age >= 60 ? " · устарело" : "");
                } catch (CloudReader.Failure e) { result = e.getMessage(); }
                catch (Exception e) { result = "Проверьте интернет, ключи, регион и Device ID"; }
                String message = result;
                runOnUiThread(() -> { test.setText(message); check.setEnabled(true); });
            }, "TuyaTest").start();
        });
        cloud.addView(saveButton());

        if (soundHolder != null) box.addView(soundHolder);
        LinearLayout c2 = card(box);
        c2.addView(tv("Оповещения", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        field(c2, "Порог тока, А (ниже — тревога)", Prefs.THRESHOLD, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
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
        field(c4, "Часовой пояс тарифа и расписания", Prefs.ZONE, InputType.TYPE_CLASS_TEXT);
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
        c4b.addView(tv("Архив сохраняется без ограничения срока. Настройка определяет глубину просмотра "
                + "графиков и событий. Резервная копия включает полный архив.", 12, MUTED, false));
        field(c4b, "Показывать графики и события, дней", Prefs.HISTORY_DAYS, InputType.TYPE_CLASS_NUMBER);
        Button backup = pill("Резервная копия истории", CARD2, TXT);
        backup.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "chargewatch-history.zip");
            startActivityForResult(pick, REQ_EXPORT_BACKUP);
        });
        c4b.addView(backup, lp(-1, -2, 0, 10, 0, 0));
        Button observe = pill("Включить только наблюдение", CARD2, TXT);
        observe.setOnClickListener(v -> {
            if (isPreview()) { toast("Демонстрационная версия"); return; }
            if (MonitorService.running) { toast("Сначала выключите мониторинг"); return; }
            startMonitoring(true);
        });
        c4b.addView(observe, lp(-1, -2, 0, 8, 0, 0));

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

        LinearLayout c5b = card(box);
        flagSwitch(c5b, "Показания для Claude", Feed.ON);
        c5b.addView(tv("Ток, статус станции и тревоги уходят в открытый канал ntfy.sh (при изменениях, но не чаще раза в 2 минуты, "
                + "и раз в 15 минут без изменений), оттуда их читает Claude. ID станции, ключи и адрес не отправляются.", 12, MUTED, false));
        c5b.addView(tv("Канал: " + FeedLogic.TOPIC, 12, MUTED, false));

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
                confirm("Очистить историю?", "Из архива приложения будут удалены подробные показания, графики, завершённые сессии, события, изменения и пробелы наблюдения.", new Runnable() {
                    @Override public void run() { History.clearAll(); shownEvents = -1; }
                });
            }
        });
        box.addView(clear, lp(-1, dp(48), 0, 0, 0, 10));

        LinearLayout c7 = card(box);
        c7.addView(tv("Обновление приложения", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        c7.addView(tv("Установлена сборка " + Updater.installedVersion(this) + ". При открытии приложение не чаще раза в 6 часов "
                + "проверяет релиз на GitHub. Ставится только сборка, подписанная тем же ключом, и Android всегда спрашивает подтверждение.",
                12, MUTED, false));
        Button update = pill("Проверить обновление", CARD2, TXT);
        TextView updateStatus = tv(Updater.lastCheckText(this), 13, MUTED, false);
        update.setOnClickListener(v -> Updater.checkNow(this, updateStatus));
        c7.addView(update, lp(-1, dp(46), 0, 10, 0, 0));
        c7.addView(updateStatus, lp(-1, -2, 0, 8, 0, 0));
        box.addView(tv("github.com/FARTOFALOS/charging", 12, MUTED, false));
    }

    private Button saveButton() {
        Button b = pill("Сохранить", YELLOW, 0xFF111111);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (save()) toast("Сохранено. Для изменения подключения перезапустите мониторинг.");
            }
        });
        return b;
    }

    private boolean save() {
        SharedPreferences.Editor edit = Prefs.get(this).edit();
        EditText cloudSecret = fields.get(CloudSettings.SECRET);
        if (cloudSecret != null && Prefs.flag(this, CloudSettings.ON)
                && (fields.get(CloudSettings.ID).getText().toString().trim().isEmpty()
                || (cloudSecret.getText().toString().trim().isEmpty() && Prefs.str(this, CloudSettings.SECRET).isEmpty()))) {
            toast("Заполните Access ID и Access Secret или отключите резерв Tuya"); return false;
        }
        for (Map.Entry<String, EditText> entry : fields.entrySet()) {
            String key = entry.getKey(), value = entry.getValue().getText().toString();
            if (!key.equals(Prefs.KEY) && !key.equals(Prefs.TG_TOKEN)) value = value.trim();
            if (key.equals(CloudSettings.SECRET)) {
                if (value.isEmpty()) continue;
                try { value = CloudSettings.encrypt(value); }
                catch (Exception e) { toast("Не удалось защитить Access Secret"); return false; }
            }
            if (key.equals(Prefs.MAX_AMPS) && !value.isEmpty()) {
                double limit = num(value.replace(',', '.'), Double.NaN);
                if (!Double.isFinite(limit) || limit < 1 || limit > 80 || limit != Math.floor(limit)) {
                    toast("Предел линии должен быть целым числом от 1 до 80 А"); return false;
                }
            } else if (key.equals(Prefs.ZONE)) {
                try { java.time.ZoneId.of(value); } catch (java.time.DateTimeException e) {
                    if (!"Europe/Kyiv".equals(value)) { toast("Укажите часовой пояс, например Europe/Kyiv"); return false; }
                }
            } else if ((key.equals(Prefs.SCHED_START) || key.equals(Prefs.SCHED_STOP)
                    || key.equals(Prefs.NIGHT_START) || key.equals(Prefs.NIGHT_END)) && ChargeLogic.minutes(value) < 0) {
                toast("Время нужно указать в формате ЧЧ:ММ"); return false;
            }
            edit.putString(key, value);
        }
        edit.apply();
        if (cloudSecret != null) cloudSecret.setText("");
        return true;
    }

    /** Lets settings be provisioned over adb: am start -n com.chargewatch/.MainActivity --es ip ... --es key_b64 ... */
    private void applyExtras(Intent i) {
        if (i == null || i.getExtras() == null || !isPreview()) return;
        SharedPreferences.Editor e = Prefs.get(this).edit();
        for (String k : EXTRA_KEYS) {
            String v = i.getStringExtra(k);
            if (v != null) e.putString(k, v);
        }
        String kb = i.getStringExtra("key_b64");
        if (kb != null) {
            try { e.putString(Prefs.KEY, new String(android.util.Base64.decode(kb, android.util.Base64.DEFAULT),
                    java.nio.charset.StandardCharsets.UTF_8)); }
            catch (IllegalArgumentException ignored) { toast("Некорректный local key"); }
        }
        e.apply();
        startTab = i.getIntExtra("tab", -1);
        if (i.hasExtra("more")) moreSub = i.getIntExtra("more", 0);
        if (i.getBooleanExtra("demo", false)) History.seedDemo();
        if (i.hasExtra("mock")) {
            PreviewState.install(i.getStringExtra("mock"), getApplicationContext());
            History.seedDemo();
        }
        if (i.getBooleanExtra("test_sound", false)) testSound();

    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQ_EXPORT_BACKUP || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException("Не удалось открыть файл");
                History.backup(this, out);
                runOnUiThread(() -> toast("Копия истории сохранена"));
            } catch (Exception e) {
                runOnUiThread(() -> toast("Не удалось сохранить копию: " + e.getMessage()));
            }
        }, "charge-history-export").start();
    }

    private boolean isPreview() { return getPackageName().endsWith(".preview"); }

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
        if (color == CARD || color == CARD2) g.setStroke(dp(1), 0xFF253541);
        if (color == GLASS) g.setStroke(dp(1), 0x17FFFFFF);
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
        t.setIncludeFontPadding(false);
        t.setFontFeatureSettings("tnum");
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
        int gutter = getResources().getConfiguration().screenWidthDp >= 600 ? 36 : 16;
        box.setPadding(dp(gutter), dp(4), dp(gutter), dp(20));
        sv.addView(box);
        FrameLayout fl = new FrameLayout(this);
        fl.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        content.addView(fl, new FrameLayout.LayoutParams(-1, -1));
        panels[idx] = fl;
        return box;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = vbox();
        c.setBackground(round(GLASS, 20));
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
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2286DDF4), round(bg, 14), null));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setMinHeight(dp(48));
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
        if (!CloudSettings.SECRET.equals(prefKey)) e.setText(Prefs.str(this, prefKey));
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

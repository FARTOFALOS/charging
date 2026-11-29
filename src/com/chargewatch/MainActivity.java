package com.chargewatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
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
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** Five tabs: Home (status, numbers, on/off, alert mode), Chart (5-minute candles), Events, Raw data, Settings. */
public class MainActivity extends Activity {
    static final int BG = 0xFF0B0F14, CARD = 0xFF151B23, CARD2 = 0xFF1B232D, TXT = 0xFFE6EDF3, MUTED = 0xFF8B98A5,
            GREEN = 0xFF2EBD85, RED = 0xFFF6465D, YELLOW = 0xFFF0B90B, BLUE = 0xFF5B8DEF, GREY = 0xFF55606C;
    static final String[] TAB_ICON = {"⚡", "📈", "🔔", "🧾", "⚙"};
    static final String[] TAB_NAME = {"Главная", "График", "События", "Данные", "Настройки"};

    private final Handler h = new Handler(Looper.getMainLooper());
    private final FrameLayout[] panels = new FrameLayout[5];
    private final TextView[] tabViews = new TextView[5];
    private int tab = 0;
    private int startTab = -1;
    private int rangeHours = 6;
    private int shownEvents = -1;

    // home
    private View dot;
    private TextView hTitle, hSub, mCur, mVolt, mPow, mTemp, mEnergy, mTime, modeDesc, modeVoice, modeMelody;
    private Button toggleBtn, silenceBtn;
    private Switch modeSw;
    private boolean modeBinding;
    // chart
    private CandleChart chartV, chartA;
    private TextView lastV, lastA;
    private final TextView[] chips = new TextView[4];
    // events / data
    private LinearLayout eventList;
    private TextView dpTable, chgView, rawView;
    // settings
    private EditText ip, devId, key, version, dpCurrent, scale, threshold, dpState, stateError, dpVolt, dpFault;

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
        buildChart(content);
        buildEvents(content);
        buildData(content);
        buildSettings(content);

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
            refreshHome();
            if (tab == 1) refreshChart();
            if (tab == 2) refreshEvents(false);
            if (tab == 3) refreshData();
            h.postDelayed(this, 1000);
        }
    };

    private void showTab(int i) {
        tab = i;
        for (int k = 0; k < 5; k++) {
            panels[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            tabViews[k].setTextColor(k == i ? YELLOW : MUTED);
        }
        if (i == 1) refreshChart();
        if (i == 2) refreshEvents(true);
        if (i == 3) refreshData();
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

        LinearLayout r1 = hbox(), r2 = hbox(), r3 = hbox();
        mCur = tile(r1, "Ток");
        mVolt = tile(r1, "Напряжение");
        mPow = tile(r2, "Мощность");
        mTemp = tile(r2, "Температура");
        mEnergy = tile(r3, "Энергия сессии");
        mTime = tile(r3, "Время сессии");
        box.addView(r1, lp(-1, -2, 0, 0, 0, 8));
        box.addView(r2, lp(-1, -2, 0, 0, 0, 8));
        box.addView(r3, lp(-1, -2, 0, 0, 0, 12));

        toggleBtn = pill("▶  Включить мониторинг", GREEN, 0xFF04130D);
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onToggle(); }
        });
        box.addView(toggleBtn, lp(-1, dp(60), 0, 0, 0, 12));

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
        if (devId.getText().toString().trim().isEmpty() || key.getText().toString().length() != 16) {
            Toast.makeText(this, "Откройте «Настройки»: нужны Device ID и local key из 16 символов", Toast.LENGTH_LONG).show();
            showTab(4);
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

        JSONObject d = parse(MonitorService.lastDps);
        SharedPreferences p = Prefs.get(this);
        double sc = num(p.getString(Prefs.CURRENT_SCALE, "10"), 10);
        double thr = num(p.getString(Prefs.THRESHOLD, "3"), 3);
        String state = on ? str(d, p.getString(Prefs.DP_STATE, "101")) : "";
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

        double a = num(str(d, p.getString(Prefs.DP_CURRENT, "105")), Double.NaN) / (sc == 0 ? 1 : sc);
        double v = num(str(d, p.getString(Prefs.DP_VOLTAGE, "102")), Double.NaN) / 10.0;
        mCur.setText(on && !Double.isNaN(a) ? f1(a) + " А" : "—");
        mCur.setTextColor(on && !Double.isNaN(a) ? (a >= thr ? GREEN : RED) : TXT);
        mVolt.setText(on && !Double.isNaN(v) ? f1(v) + " В" : "—");
        mPow.setText(on ? fmtOr(str(d, "109"), 10, " кВт") : "—");
        mTemp.setText(on ? fmtOr(str(d, "110"), 10, " °C") : "—");
        mEnergy.setText(on ? fmtOr(str(d, "112"), 10, " кВт·ч") : "—");
        String ct = on ? str(d, "120") : "";
        mTime.setText(ct.isEmpty() ? "—" : ct);
    }

    // ------------------------------------------------------------------ CHART

    private void buildChart(FrameLayout content) {
        LinearLayout box = panel(content, 1);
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

    // ------------------------------------------------------------------ EVENTS

    private void buildEvents(FrameLayout content) {
        LinearLayout box = panel(content, 2);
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
            dt.setBackground(oval("alert".equals(e.kind) ? RED : BLUE));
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
        SharedPreferences p = Prefs.get(this);
        String state = str(snap, p.getString(Prefs.DP_STATE, "101"));
        int fault = (int) num(str(snap, p.getString(Prefs.DP_FAULT, "10")), 0);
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
        } else if (e.title.contains("завершена")) {
            r.append("  Обычное окончание: зарядка сообщила «finish» (машина набрала лимит или зарядка закончила сессию).\n");
        } else if (e.title.contains("началась")) {
            r.append("  Машина начала потреблять ток.\n");
        } else {
            r.append("  Информационное событие.\n");
        }
        if (!op.isEmpty() && !op.equals("null")) r.append("  Операция зарядки (DP 124): ").append(op).append('\n');
        return r.toString();
    }

    // ------------------------------------------------------------------ DATA

    private void buildData(FrameLayout content) {
        LinearLayout box = panel(content, 3);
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
            {"10", "fault", "bits"}, {"101", "DeviceState", "state"}, {"102", "A_Voltage", "V10"}, {"103", "B_Voltage", "V10"},
            {"104", "C_Voltage", "V10"}, {"105", "A_Current", "A10"}, {"106", "B_Current", "A10"}, {"107", "C_Current", "A10"},
            {"108", "PhaseFlag", ""}, {"109", "DeviceKw", "kW10"}, {"110", "DeviceTemp", "C10"}, {"112", "DeviceKwh", "kWh10"},
            {"113", "DeviceMaxSetA", ""}, {"115", "Set32A", "A"}, {"118", "SetDelayTime", ""}, {"119", "SetDefineTime", ""},
            {"120", "Ctime", ""}, {"121", "DelayDis", ""}, {"122", "definedis", ""}, {"123", "RFID", ""},
            {"124", "ChargingOperation", ""}, {"125", "set60a", "A"}};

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
                else if (r[2].equals("A")) human = raw + " А";
                else if (r[2].equals("state")) human = raw;
                else if (r[2].equals("bits")) human = raw + (n == 0 ? " (нет)" : " " + MonitorService.faultNames((int) n));
            }
            sb.append(String.format(Locale.US, "%-19s %s\n", name, human));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ SETTINGS

    private void buildSettings(FrameLayout content) {
        LinearLayout box = panel(content, 4);
        SharedPreferences p = Prefs.get(this);
        LinearLayout c1 = card(box);
        c1.addView(tv("Зарядка", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        ip = field(c1, "IP зарядки (находится автоматически)", p.getString(Prefs.IP, ""), InputType.TYPE_CLASS_TEXT);
        devId = field(c1, "Device ID", p.getString(Prefs.DEV_ID, ""), InputType.TYPE_CLASS_TEXT);
        key = field(c1, "Local key (16 символов)", p.getString(Prefs.KEY, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        version = field(c1, "Версия протокола (auto / 3.3 / 3.4 / 3.5)", p.getString(Prefs.VERSION, "auto"), InputType.TYPE_CLASS_TEXT);

        LinearLayout c2 = card(box);
        c2.addView(tv("Правила тревоги", 16, TXT, true), lp(-1, -2, 0, 0, 0, 6));
        threshold = field(c2, "Порог тока, А (ниже — тревога)", p.getString(Prefs.THRESHOLD, "3"), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        dpCurrent = field(c2, "DP тока (номер)", p.getString(Prefs.DP_CURRENT, ""), InputType.TYPE_CLASS_NUMBER);
        scale = field(c2, "Делитель тока (1, 10, 1000…)", p.getString(Prefs.CURRENT_SCALE, "1"), InputType.TYPE_CLASS_NUMBER);
        dpVolt = field(c2, "DP напряжения (номер)", p.getString(Prefs.DP_VOLTAGE, "102"), InputType.TYPE_CLASS_NUMBER);
        dpState = field(c2, "DP статуса (номер)", p.getString(Prefs.DP_STATE, ""), InputType.TYPE_CLASS_NUMBER);
        stateError = field(c2, "Значение статуса «ошибка»", p.getString(Prefs.STATE_ERROR, ""), InputType.TYPE_CLASS_TEXT);
        dpFault = field(c2, "DP неисправностей (номер)", p.getString(Prefs.DP_FAULT, "10"), InputType.TYPE_CLASS_NUMBER);

        Button save = pill("Сохранить", YELLOW, 0xFF111111);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                save();
                Toast.makeText(MainActivity.this, "Сохранено. Перезапустите мониторинг.", Toast.LENGTH_SHORT).show();
            }
        });
        box.addView(save, lp(-1, dp(52), 0, 0, 0, 10));

        Button batt = pill("Разрешить работу в фоне (батарея)", CARD2, TXT);
        batt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askBattery(); }
        });
        box.addView(batt, lp(-1, dp(48), 0, 0, 0, 10));

        Button clear = pill("Очистить историю графика и событий", CARD2, RED);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("Очистить историю?").setMessage("Свечи напряжения и тока, журнал событий и изменений будут удалены.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Очистить", new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int w) { History.clearAll(); shownEvents = -1; }
                        }).show();
            }
        });
        box.addView(clear, lp(-1, dp(48), 0, 0, 0, 10));
        box.addView(tv("github.com/FARTOFALOS/charging", 12, MUTED, false));
    }

    private void save() {
        Prefs.get(this).edit()
                .putString(Prefs.IP, ip.getText().toString().trim())
                .putString(Prefs.DEV_ID, devId.getText().toString().trim())
                .putString(Prefs.KEY, key.getText().toString())
                .putString(Prefs.VERSION, version.getText().toString().trim())
                .putString(Prefs.DP_CURRENT, dpCurrent.getText().toString().trim())
                .putString(Prefs.CURRENT_SCALE, scale.getText().toString().trim())
                .putString(Prefs.THRESHOLD, threshold.getText().toString().trim())
                .putString(Prefs.DP_STATE, dpState.getText().toString().trim())
                .putString(Prefs.STATE_ERROR, stateError.getText().toString().trim())
                .putString(Prefs.DP_VOLTAGE, dpVolt.getText().toString().trim())
                .putString(Prefs.DP_FAULT, dpFault.getText().toString().trim())
                .apply();
    }

    /** Lets settings be provisioned over adb: am start -n com.chargewatch/.MainActivity --es ip ... --es key_b64 ... */
    private void applyExtras(Intent i) {
        if (i == null || i.getExtras() == null) return;
        SharedPreferences.Editor e = Prefs.get(this).edit();
        String[] keys = {Prefs.IP, Prefs.DEV_ID, Prefs.VERSION, Prefs.DP_CURRENT, Prefs.CURRENT_SCALE,
                Prefs.THRESHOLD, Prefs.DP_STATE, Prefs.STATE_ERROR, Prefs.DP_VOLTAGE, Prefs.DP_FAULT, Prefs.ALARM_MODE};
        for (String k : keys) {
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
        if (i.getBooleanExtra("demo", false)) History.seedDemo(); // debug: synthetic chart history, memory only
        if (i.getBooleanExtra("test_sound", false)) testSound();
        if (i.getBooleanExtra("autostart", false) && !MonitorService.running) {
            startForegroundService(new Intent(this, MonitorService.class));
        }
    }

    private void askBattery() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Уже разрешено", Toast.LENGTH_SHORT).show();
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

    private static String fmtOr(String raw, double div, String unit) {
        double n = num(raw, Double.NaN);
        return Double.isNaN(n) ? "—" : f1(n / div) + unit;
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

    private TextView tv(String s, int sp, int color, boolean bold) {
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
        TextView v = tv("—", 22, TXT, true);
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
        b.setTextSize(16);
        b.setTextColor(fg);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(round(bg, 16));
        b.setStateListAnimator(null);
        return b;
    }

    private EditText field(LinearLayout parent, String label, String value, int type) {
        parent.addView(tv(label, 12, MUTED, false), lp(-1, -2, 0, 8, 0, 2));
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(TXT);
        e.setTextSize(15);
        e.setBackground(round(CARD2, 10));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }
}

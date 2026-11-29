package com.chargewatch;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private EditText ip, devId, key, version, dpCurrent, scale, threshold, dpState, stateError;
    private TextView status, dpsView, event;
    private Button toggle, silence;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        applyExtras(getIntent());
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Контроль зарядки");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = big(root, "Остановлен");
        event = small(root, "");

        silence = new Button(this);
        silence.setText("🔕  ВЫКЛЮЧИТЬ ЗВУК ТРЕВОГИ");
        silence.setTextSize(18);
        silence.setBackgroundColor(0xFFD32F2F);
        silence.setTextColor(0xFFFFFFFF);
        silence.setVisibility(View.GONE);
        silence.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { MonitorService.stopAlarm(); }
        });
        root.addView(silence, new LinearLayout.LayoutParams(-1, dp(72)));

        toggle = new Button(this);
        toggle.setTextSize(18);
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onToggle(); }
        });
        root.addView(toggle, new LinearLayout.LayoutParams(-1, dp(64)));

        Button batt = new Button(this);
        batt.setText("Разрешить работу в фоне (батарея)");
        batt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askBattery(); }
        });
        root.addView(batt);

        section(root, "Зарядка");
        SharedPreferences p = Prefs.get(this);
        ip = field(root, "IP зарядки", p.getString(Prefs.IP, ""), InputType.TYPE_CLASS_TEXT);
        devId = field(root, "Device ID", p.getString(Prefs.DEV_ID, ""), InputType.TYPE_CLASS_TEXT);
        key = field(root, "Local key (16 символов)", p.getString(Prefs.KEY, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        version = field(root, "Версия протокола (auto / 3.3 / 3.4 / 3.5)", p.getString(Prefs.VERSION, "auto"), InputType.TYPE_CLASS_TEXT);

        section(root, "Правила");
        dpCurrent = field(root, "DP тока (номер)", p.getString(Prefs.DP_CURRENT, ""), InputType.TYPE_CLASS_NUMBER);
        scale = field(root, "Делитель тока (1, 10, 1000…)", p.getString(Prefs.CURRENT_SCALE, "1"), InputType.TYPE_CLASS_NUMBER);
        threshold = field(root, "Порог, А (ниже — тревога)", p.getString(Prefs.THRESHOLD, "3"), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        dpState = field(root, "DP статуса (номер, можно пусто)", p.getString(Prefs.DP_STATE, ""), InputType.TYPE_CLASS_NUMBER);
        stateError = field(root, "Значение статуса «ошибка»", p.getString(Prefs.STATE_ERROR, ""), InputType.TYPE_CLASS_TEXT);

        Button save = new Button(this);
        save.setText("Сохранить настройки");
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                save();
                Toast.makeText(MainActivity.this, "Сохранено. Перезапустите мониторинг.", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(save);

        section(root, "Сырые данные зарядки (DP)");
        dpsView = small(root, "");
        dpsView.setTypeface(Typeface.MONOSPACE);
        dpsView.setTextIsSelectable(true);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        MonitorService.createChannels(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.post(refresh);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(refresh);
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            status.setText(MonitorService.running
                    ? "🟢 Мониторинг ВКЛЮЧЁН\n" + MonitorService.lastStatus
                    : "⚪ Мониторинг ВЫКЛЮЧЕН — батарея не расходуется");
            event.setText(MonitorService.lastEvent.isEmpty() ? "" : "Последнее событие: " + MonitorService.lastEvent);
            dpsView.setText(MonitorService.lastDps.replace(",\"", ",\n\""));
            toggle.setText(MonitorService.running ? "■  ВЫКЛЮЧИТЬ мониторинг" : "▶  ВКЛЮЧИТЬ мониторинг");
            silence.setVisibility(MonitorService.alarmPlaying ? View.VISIBLE : View.GONE);
            // The service may have found the charger on a new IP: keep the field in sync unless being edited.
            String savedIp = Prefs.get(MainActivity.this).getString(Prefs.IP, "");
            if (!ip.hasFocus() && !savedIp.equals(ip.getText().toString())) ip.setText(savedIp);
            h.postDelayed(this, 1000);
        }
    };

    private void onToggle() {
        if (MonitorService.running) {
            startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_STOP));
            return;
        }
        save();
        if (devId.getText().toString().trim().isEmpty() || key.getText().toString().length() != 16) {
            Toast.makeText(this, "Нужны Device ID и local key из 16 символов", Toast.LENGTH_LONG).show();
            return;
        }
        startForegroundService(new Intent(this, MonitorService.class));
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
                .apply();
    }

    /** Lets settings be provisioned over adb: am start -n com.chargewatch/.MainActivity -e ip ... --es key_b64 ... */
    private void applyExtras(Intent i) {
        if (i == null || i.getExtras() == null) return;
        SharedPreferences.Editor e = Prefs.get(this).edit();
        String[] keys = {Prefs.IP, Prefs.DEV_ID, Prefs.VERSION, Prefs.DP_CURRENT, Prefs.CURRENT_SCALE,
                Prefs.THRESHOLD, Prefs.DP_STATE, Prefs.STATE_ERROR, Prefs.DP_VOLTAGE, Prefs.DP_FAULT};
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

    // ------------------------------------------------------------------ tiny UI helpers

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void section(LinearLayout root, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(4));
        root.addView(t);
    }

    private TextView big(LinearLayout root, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(18);
        t.setPadding(0, dp(12), 0, dp(4));
        root.addView(t);
        return t;
    }

    private TextView small(LinearLayout root, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setPadding(0, 0, 0, dp(8));
        root.addView(t);
        return t;
    }

    private EditText field(LinearLayout root, String label, String value, int type) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(13);
        root.addView(l);
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        root.addView(e);
        return e;
    }

    @SuppressWarnings("unused")
    private static void hide(View v) { v.setVisibility(View.GONE); }
}

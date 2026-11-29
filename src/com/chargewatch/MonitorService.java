package com.chargewatch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONObject;

import java.net.SocketTimeoutException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Foreground service: keeps a direct LAN connection to the Tuya charger and polls its status.
 * It reports what happened either by voice (once) or by a looping melody, depending on the
 * mode chosen on the screen: charge started, charge complete, charging stopped (current lost),
 * charger error / fault, connection lost and restored.
 */
public class MonitorService extends Service implements Runnable {
    public static final String ACTION_STOP = "com.chargewatch.STOP";
    public static final String ACTION_SILENCE = "com.chargewatch.SILENCE";
    // Read from a PC with: adb logcat -d -s ChargeWatch   (never logs the local key)
    static final String TAG = "ChargeWatch";
    static final String CH_STATUS = "status";
    static final String CH_ALERT = "alert_v4";
    static final int ID_STATUS = 1;

    static final long POLL_MS = 5000;
    static final long OFFLINE_MS = 20000;
    static final long SCAN_EVERY_MS = 30000;
    /** After the current vanishes, wait this long for the charger to report "finished" before calling it a failure. */
    static final long DROP_CONFIRM_MS = 6000;
    /** DeviceState value meaning the car is full / the session ended normally (DP 101 of the feyree charger). */
    static final String STATE_FINISH = "finish";
    /** Data points that change all the time (voltage, current, power, temperature, energy, session clock): not logged as changes. */
    static final String VOLATILE = ",102,105,109,110,112,120,";

    public static volatile boolean running;
    public static volatile String lastStatus = "Остановлен";
    public static volatile String lastDps = "";
    public static volatile String lastEvent = "";

    private Thread worker;
    private PowerManager.WakeLock wakeLock;
    private int alertId = 100;

    private final Map<String, Object> dps = new TreeMap<>();
    private boolean wasCharging = false;
    private boolean haveCurrent = false;
    private boolean errorActive = false;
    private int faultBits = 0;
    private long dropAt = 0;

    // Bit labels of the charger's "fault" DP (from the device model).
    static final String[] FAULT_LABELS = {
            "утечка тока", "ошибка CP (разъём/связь с авто)", "перегрев", "низкое напряжение A",
            "низкое напряжение B", "низкое напряжение C", "перенапряжение A", "перенапряжение B",
            "перенапряжение C", "перегрузка по току", "err_10", "err_11", "аварийная кнопка",
            "нет заземления PE", "ошибка датчика утечки", "ошибка PE"};

    static String faultNames(int bits) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < FAULT_LABELS.length; i++) {
            if ((bits & (1 << i)) != 0) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(FAULT_LABELS[i]);
            }
        }
        return sb.length() == 0 ? String.valueOf(bits) : sb.toString();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Sound.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_SILENCE.equals(intent.getAction())) {
            Sound.stop();
            if (worker == null) stopSelf(); // monitoring is off: don't start it just to silence
            return worker == null ? START_NOT_STICKY : START_STICKY;
        }
        History.init(this);
        createChannels(this);
        Notification n = statusNotification("Запуск мониторинга…");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(ID_STATUS, n);
        }
        if (worker == null) {
            running = true;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chargewatch:monitor");
            wakeLock.acquire();
            Log.i(TAG, "START monitoring");
            worker = new Thread(this, "charge-monitor");
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "STOP monitoring");
        History.flush();
        Sound.stop();
        running = false;
        if (worker != null) worker.interrupt();
        worker = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        lastStatus = "Остановлен";
        super.onDestroy();
    }

    // ------------------------------------------------------------------ worker

    @Override
    public void run() {
        SharedPreferences p = Prefs.get(this);
        String ip = p.getString(Prefs.IP, "").trim();
        String devId = p.getString(Prefs.DEV_ID, "").trim();
        String key = p.getString(Prefs.KEY, "");
        String version = p.getString(Prefs.VERSION, "auto").trim();

        long lastOk = System.currentTimeMillis();
        long lastScan = 0;
        boolean offlineAlerted = false;

        while (running) {
            TuyaClient c = null;
            try {
                if (version.isEmpty() || "auto".equals(version)) {
                    setStatus("Определяю версию протокола…");
                    String v = TuyaClient.detectVersion(ip, devId, key, 4000);
                    if (v == null) throw new java.io.IOException("зарядка не ответила на " + ip);
                    version = v;
                    p.edit().putString(Prefs.VERSION, v).apply();
                }
                c = new TuyaClient(ip, devId, key, version);
                c.connect(5000);
                c.setReadTimeout(1000);
                long nextQuery = 0;
                while (running) {
                    long now = System.currentTimeMillis();
                    if (now >= nextQuery) {
                        c.sendQuery();
                        nextQuery = now + POLL_MS;
                    }
                    try {
                        TuyaClient.Frame f = c.readFrame();
                        if (f.text != null && f.text.contains("\"dps\"")) {
                            handleStatus(f.text);
                            lastOk = System.currentTimeMillis();
                            if (offlineAlerted) {
                                info("✅ Связь с зарядкой восстановлена", "Connection restored");
                                offlineAlerted = false;
                            }
                        }
                    } catch (SocketTimeoutException ignored) {
                    }
                    if (System.currentTimeMillis() - lastOk > OFFLINE_MS)
                        throw new java.io.IOException("нет данных больше " + OFFLINE_MS / 1000 + " с");
                }
            } catch (Exception e) {
                if (!running) break;
                setStatus("Нет связи: " + e.getMessage());
                if (!offlineAlerted && System.currentTimeMillis() - lastOk > OFFLINE_MS) {
                    alert("⚠ Зарядка не отвечает",
                            "Нет связи с зарядкой больше " + OFFLINE_MS / 1000
                                    + " с. Возможно, пропал свет или выключена раздача Wi‑Fi.",
                            "Lost connection to the charger");
                    offlineAlerted = true;
                    wasCharging = false;
                    dropAt = 0;
                }
                // The hotspot may have come back on a different subnet: look for the charger again.
                if (running && System.currentTimeMillis() - lastScan > SCAN_EVERY_MS) {
                    lastScan = System.currentTimeMillis();
                    setStatus("Ищу зарядку в сети…");
                    String hit = Discovery.find(devId, key, version);
                    if (hit != null) {
                        String[] parts = hit.split("\\|");
                        if (!parts[0].equals(ip)) {
                            ip = parts[0];
                            p.edit().putString(Prefs.IP, ip).apply();
                            info("Зарядка найдена: " + ip, null);
                        }
                        version = parts[1];
                        p.edit().putString(Prefs.VERSION, version).apply();
                        continue;
                    }
                }
                sleep(3000);
            } finally {
                if (c != null) c.close();
            }
        }
    }

    private void handleStatus(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        JSONObject d = o.optJSONObject("dps");
        if (d == null && o.optJSONObject("data") != null) d = o.getJSONObject("data").optJSONObject("dps");
        if (d == null) return;
        long tNow = System.currentTimeMillis();
        History.raw(tNow, json);
        Iterator<String> it = d.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object nv = d.get(k), ov = dps.get(k);
            // Log every change of the "slow" data points (state, faults, settings...) so a failure can be explained later.
            if (ov != null && !ov.equals(nv) && !VOLATILE.contains("," + k + ",")) {
                History.change(tNow, k, String.valueOf(ov), String.valueOf(nv));
            }
            dps.put(k, nv);
        }
        lastDps = new JSONObject(dps).toString();

        SharedPreferences p = Prefs.get(this);
        String dpCur = p.getString(Prefs.DP_CURRENT, "").trim();
        double scale = parse(p.getString(Prefs.CURRENT_SCALE, "1"), 1);
        double thr = parse(p.getString(Prefs.THRESHOLD, "3"), 3);
        String dpState = p.getString(Prefs.DP_STATE, "").trim();
        String errVal = p.getString(Prefs.STATE_ERROR, "").trim();
        String stateNow = (!dpState.isEmpty() && dps.containsKey(dpState)) ? String.valueOf(dps.get(dpState)) : "";

        // 5-minute candles of voltage and current for the chart.
        String dpV = p.getString(Prefs.DP_VOLTAGE, "102").trim();
        double vNow = (!dpV.isEmpty() && dps.containsKey(dpV)) ? parse(String.valueOf(dps.get(dpV)), 0) / 10.0 : Double.NaN;
        double aNow = (!dpCur.isEmpty() && dps.containsKey(dpCur)) ? parse(String.valueOf(dps.get(dpCur)), 0) / (scale == 0 ? 1 : scale) : Double.NaN;
        History.sample(tNow, vNow, aNow);

        StringBuilder st = new StringBuilder();
        if (!dpCur.isEmpty() && dps.containsKey(dpCur)) {
            double amps = parse(String.valueOf(dps.get(dpCur)), 0) / (scale == 0 ? 1 : scale);
            boolean charging = amps >= thr;
            long now = System.currentTimeMillis();
            if (charging) {
                dropAt = 0;
                if (haveCurrent && !wasCharging) {
                    info(String.format(Locale.US, "🔌 Зарядка началась: %.1f A", amps), "Charge started");
                }
            } else {
                if (haveCurrent && wasCharging) dropAt = now; // current just vanished: decide failure vs. normal end shortly
                if (dropAt > 0) {
                    if (STATE_FINISH.equalsIgnoreCase(stateNow)) {
                        info("🔋 Зарядка завершена", "Charge complete");
                        dropAt = 0;
                    } else if (now - dropAt >= DROP_CONFIRM_MS) {
                        alert("⚡ Ток пропал — машина не заряжается",
                                String.format(Locale.US, "Ток упал до %.1f A (порог %.1f A), зарядка не сообщила о завершении.", amps, thr),
                                "Charging stopped. No current.");
                        dropAt = 0;
                    }
                }
            }
            wasCharging = charging;
            haveCurrent = true;
            st.append(String.format(Locale.US, "Ток %.1f A — %s", amps, charging ? "заряжается" : "НЕ заряжается"));
        } else {
            st.append("Связь есть. Выберите DP тока в настройках.");
        }
        String dpVolt = p.getString(Prefs.DP_VOLTAGE, "102").trim();
        if (!dpVolt.isEmpty() && dps.containsKey(dpVolt)) {
            double volts = parse(String.valueOf(dps.get(dpVolt)), 0) / 10.0;
            st.append(String.format(Locale.US, " · %.0f В", volts));
        }
        if (!stateNow.isEmpty()) {
            st.append(" · статус: ").append(stateNow);
            boolean isErr = !errVal.isEmpty() && errVal.equalsIgnoreCase(stateNow);
            if (isErr && !errorActive) alert("⚠ Ошибка зарядки", "Зарядка сообщает статус: " + stateNow, "Charger error");
            errorActive = isErr;
        }
        String dpFault = p.getString(Prefs.DP_FAULT, "10").trim();
        if (!dpFault.isEmpty() && dps.containsKey(dpFault)) {
            int bits = (int) parse(String.valueOf(dps.get(dpFault)), 0);
            if (bits != 0 && bits != faultBits) {
                alert("⚠ Неисправность зарядки", "Коды: " + faultNames(bits), "Charger fault");
            }
            faultBits = bits;
            if (bits != 0) st.append(" · НЕИСПРАВНОСТЬ: ").append(faultNames(bits));
        }
        setStatus(st.toString());
    }

    // ------------------------------------------------------------------ notifications

    static void createChannels(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        NotificationChannel s = new NotificationChannel(CH_STATUS, "Статус мониторинга", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(s);
        nm.deleteNotificationChannel("alert_v2");
        nm.deleteNotificationChannel("alert_v3");
        // Sound is produced by Sound.java (voice or looping melody) so it can be switched off; the channel only pops up and vibrates.
        NotificationChannel a = new NotificationChannel(CH_ALERT, "Сбой зарядки", NotificationManager.IMPORTANCE_HIGH);
        a.setSound(null, null);
        a.enableVibration(true);
        a.setVibrationPattern(new long[]{0, 800, 300, 800, 300, 800});
        a.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(a);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification statusNotification(String text) {
        Intent stop = new Intent(this, MonitorService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle("Контроль зарядки")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openApp())
                .addAction(new Notification.Action.Builder(null, "Стоп", stopPi).build())
                .build();
    }

    private void setStatus(String s) {
        if (!s.equals(lastStatus)) Log.i(TAG, "STATUS " + s);
        lastStatus = s;
        getSystemService(NotificationManager.class).notify(ID_STATUS, statusNotification(s));
    }

    /** A problem: loud notification, then either the spoken phrase (once) or the looping melody. */
    private void alert(String title, String text, String phrase) {
        Log.w(TAG, "ALERT " + title + " | " + text);
        lastEvent = time() + "  " + title;
        History.event(System.currentTimeMillis(), "alert", title, text, new JSONObject(dps).toString());
        Intent silence = new Intent(this, MonitorService.class).setAction(ACTION_SILENCE);
        PendingIntent silencePi = PendingIntent.getService(this, 2, silence, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .setDeleteIntent(silencePi)
                .addAction(new Notification.Action.Builder(null, "🔕 Выключить звук", silencePi).build())
                .build();
        getSystemService(NotificationManager.class).notify(alertId++, n);
        if (Prefs.melodyMode(this)) Sound.melody(this, true);
        else Sound.speak(this, phrase);
    }

    /** A normal event: quiet notification; spoken in voice mode only (phrase == null means never spoken). */
    private void info(String title, String phrase) {
        Log.i(TAG, "EVENT " + title);
        lastEvent = time() + "  " + title;
        History.event(System.currentTimeMillis(), "info", title, "", new JSONObject(dps).toString());
        Notification n = new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle(title)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build();
        getSystemService(NotificationManager.class).notify(alertId++, n);
        if (phrase != null && !Prefs.melodyMode(this)) Sound.speak(this, phrase);
    }

    // ------------------------------------------------------------------ utils

    private static String time() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }

    private static double parse(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}

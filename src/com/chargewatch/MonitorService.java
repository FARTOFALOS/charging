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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Foreground service: keeps a direct LAN connection to the Tuya charger, polls its status, reports events
 * (voice or looping melody, optional Telegram), keeps session statistics, runs the user's automations and
 * executes control commands queued by the screen (current, start/stop, timers, ...).
 */
public class MonitorService extends Service implements Runnable {
    public static final String ACTION_STOP = "com.chargewatch.STOP";
    public static final String ACTION_SILENCE = "com.chargewatch.SILENCE";
    // Read from a PC with: adb logcat -d -s ChargeWatch   (never logs the local key or the Telegram token)
    static final String TAG = "ChargeWatch";
    static final String CH_STATUS = "status";
    static final String CH_ALERT = "alert_v4";
    static final int ID_STATUS = 1;

    static final long POLL_MS = 5000;
    static final long OFFLINE_MS = 20000;
    static final long SCAN_EVERY_MS = 30000;
    /** After the current vanishes, wait this long for the charger to report "finished" before calling it a failure. */
    static final long DROP_CONFIRM_MS = 6000;
    static final long VERIFY_MS = 12000;
    /** DeviceState value meaning the car is full / the session ended normally (DP 101 of the feyree charger). */
    static final String STATE_FINISH = "finish";
    /** Data points that change all the time (voltage, current, power, temperature, energy, session clock): not logged as changes. */
    static final String VOLATILE = ",102,105,109,110,112,120,";

    public static volatile boolean running;
    public static volatile boolean connected;
    public static volatile String protocol = "";
    public static volatile String lastStatus = "Остановлен";
    public static volatile String lastDps = "";
    public static volatile String lastEvent = "";
    public static volatile long lastFrameAt = 0;
    /** Energy of the running session split by tariff zone (for the live cost on the home screen). */
    public static volatile double liveKwhDay = 0, liveKwhNight = 0;
    public static volatile String liveSource = "";

    // ------------------------------------------------------------------ control commands (queued by the screen / automations)

    static final class Cmd {
        final String label;
        final JSONObject dps;
        Cmd(String label, JSONObject dps) { this.label = label; this.dps = dps; }
    }

    private static final ConcurrentLinkedQueue<Cmd> cmdQueue = new ConcurrentLinkedQueue<>();
    private static final HashSet<String> CONTROL_DPS = new HashSet<>();
    static {
        // Only data points the charger itself reports on the LAN (verified in its status frames): current setting,
        // delay/charge timers, RFID requirement and the start/stop operation. DP 14/16/18 exist only in the cloud model.
        for (String s : new String[]{"114", "115", "116", "117", "118", "119", "123", "124", "126"}) CONTROL_DPS.add(s);
    }

    /** {dp, min, max} of the "set current" data point that matches the charger's rated maximum, or null if unknown. */
    static int[] currentSpec() {
        String max = "Max32A";
        try {
            JSONObject d = new JSONObject(lastDps.isEmpty() ? "{}" : lastDps);
            if (d.has("113")) max = d.getString("113");
        } catch (Exception ignored) { }
        switch (max) {
            case "Max16A": return new int[]{114, 8, 16};
            case "Max32A": return new int[]{115, 8, 32};
            case "Max40A": return new int[]{116, 8, 40};
            case "Max50A": return new int[]{117, 8, 50};
            case "Max80A": return new int[]{126, 24, 80};
            default: return null;
        }
    }

    /**
     * Validates and queues a write. Returns an error text for the user, or null when the command was queued.
     * Every value is range-checked here, and currents are capped by the user's "max current" setting.
     */
    static String command(Context c, String label, String dp, Object value) {
        if (!running || !connected) return "Нет связи с зарядкой — команда не отправлена.";
        if (!"3.3".equals(protocol)) return "Управление проверено только для протокола 3.3 (сейчас " + protocol + ").";
        if (!CONTROL_DPS.contains(dp)) return "Недопустимая команда: DP " + dp;
        try {
            JSONObject dps = new JSONObject();
            int[] spec = currentSpec();
            if (spec != null && dp.equals(String.valueOf(spec[0]))) {
                int a = ((Number) value).intValue();
                int cap = (int) Math.min(spec[2], Prefs.num(c, Prefs.MAX_AMPS));
                if (a < spec[1] || a > cap) return "Ток " + a + " А вне допустимого диапазона " + spec[1] + "–" + cap + " А (предел задан в Настройках).";
                dps.put(dp, a);
            } else if (dp.equals("114") || dp.equals("116") || dp.equals("117") || dp.equals("126") || dp.equals("115")) {
                return "Этот параметр тока не относится к вашей зарядке.";
            } else if (dp.equals("118") || dp.equals("119")) {
                int h = ((Number) value).intValue();
                if (h < 0 || h > 15) return "Часы должны быть от 0 до 15.";
                dps.put(dp, h);
            } else if (dp.equals("124")) {
                String v = String.valueOf(value);
                if (!v.equals("OpenCharging") && !v.equals("CloseCharging")) return "Недопустимая операция.";
                dps.put(dp, v);
            } else if (dp.equals("123")) {
                dps.put(dp, ((Boolean) value).booleanValue());
            } else {
                return "Недопустимая команда.";
            }
            cmdQueue.add(new Cmd(label, dps));
            Log.i(TAG, "CMD queued: " + label + " " + dps);
            return null;
        } catch (Exception e) {
            return "Ошибка команды: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ state

    private Thread worker;
    private PowerManager.WakeLock wakeLock;
    private int alertId = 100;

    private final Map<String, Object> dps = new TreeMap<>();
    private final ArrayList<Object[]> verifying = new ArrayList<>(); // {label, JSONObject dps, Long deadline}
    private boolean wasCharging = false;
    private boolean haveCurrent = false;
    private boolean errorActive = false;
    private int faultBits = 0;
    private long dropAt = 0;

    // session being tracked
    private long sT0 = 0, sPlug = 0;
    private double sMinV, sMaxV, sMaxA, sSumA, sKwh, sPeakKw, sKwhDay, sKwhNight, sLastKwh, sStartV, sEndV;
    private int sN;
    private String sSource = "";
    // when the car was plugged in (0 = unknown) and which start command we sent last
    private long plugAt = 0, lastStartCmdAt = 0;
    private boolean seenUnplugged = false;
    private String lastStartCmd = null;

    // warnings / automations
    private boolean lowVActive, highVActive, tempActive, pluggedAlerted;
    private long pluggedSince = 0;
    private boolean sagActive;
    private long sagSince = 0, okSince = 0;
    private int sagRestoreA = 0;
    private boolean limitDone;
    private int lastSchedKey = -1;
    private String lastKeySet = "";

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
        Prefs.migrate(this);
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
        connected = false;
        cmdQueue.clear();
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
                protocol = version;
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
                    Cmd cmd;
                    while (connected && (cmd = cmdQueue.poll()) != null) {
                        c.sendControl(cmd.dps.toString());
                        verifying.add(new Object[]{cmd.label, cmd.dps, Long.valueOf(System.currentTimeMillis() + VERIFY_MS)});
                        if (cmd.dps.has("124") && "OpenCharging".equals(cmd.dps.optString("124"))) {
                            lastStartCmd = cmd.label.startsWith("Расписание") ? "по расписанию" : "из приложения (кнопка «Запустить»)";
                            lastStartCmdAt = System.currentTimeMillis();
                        }
                        note("🎛 Команда: " + cmd.label);
                        nextQuery = 0; // read the result back right away
                    }
                    try {
                        TuyaClient.Frame f = c.readFrame();
                        if (f.cmd == 7 || f.cmd == 0x12) Log.i(TAG, "FRAME cmd=" + f.cmd + " rc=" + f.retcode + " " + (f.text == null ? "" : f.text));
                        if (f.text != null && f.text.contains("\"dps\"")) {
                            connected = true;
                            lastFrameAt = System.currentTimeMillis();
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
                connected = false;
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
                    cmdQueue.clear();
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
                connected = false;
                if (c != null) c.close();
            }
        }
    }

    // ------------------------------------------------------------------ status handling

    private static double dbl(Object o, double def) {
        if (o == null) return def;
        try { return Double.parseDouble(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }

    private static long ctimeMs(Object o) {
        try {
            String[] p = String.valueOf(o).split(":");
            return (Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Long.parseLong(p[2])) * 1000L;
        } catch (Exception e) { return -1; }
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
        String keySet = dps.keySet().toString();
        if (!keySet.equals(lastKeySet)) {
            lastKeySet = keySet;
            Log.i(TAG, "DPS keys (" + dps.size() + "): " + keySet);
        }

        String dpCur = Prefs.str(this, Prefs.DP_CURRENT).trim();
        double scale = Prefs.num(this, Prefs.CURRENT_SCALE);
        double thr = Prefs.num(this, Prefs.THRESHOLD);
        String dpState = Prefs.str(this, Prefs.DP_STATE).trim();
        String errVal = Prefs.str(this, Prefs.STATE_ERROR).trim();
        String dpV = Prefs.str(this, Prefs.DP_VOLTAGE).trim();
        String stateNow = (!dpState.isEmpty() && dps.containsKey(dpState)) ? String.valueOf(dps.get(dpState)) : "";

        double volts = (!dpV.isEmpty() && dps.containsKey(dpV)) ? dbl(dps.get(dpV), 0) / 10.0 : Double.NaN;
        double amps = (!dpCur.isEmpty() && dps.containsKey(dpCur)) ? dbl(dps.get(dpCur), 0) / (scale == 0 ? 1 : scale) : Double.NaN;
        double kwh = dps.containsKey("112") ? dbl(dps.get("112"), 0) / 10.0 : Double.NaN;
        double tempC = dps.containsKey("110") ? dbl(dps.get("110"), 0) / 10.0 : Double.NaN;

        History.sample(tNow, volts, amps);
        History.maintain(this, tNow);

        // when the car was plugged in: known only if we saw it unplugged first
        if ("no_connet".equals(stateNow)) { plugAt = 0; seenUnplugged = true; }
        else if (!stateNow.isEmpty() && plugAt == 0 && seenUnplugged) { plugAt = tNow; seenUnplugged = false; }

        StringBuilder st = new StringBuilder();
        if (!Double.isNaN(amps)) {
            boolean charging = amps >= thr;
            if (charging) {
                dropAt = 0;
                double kw = dps.containsKey("109") ? dbl(dps.get("109"), 0) / 10.0 : Double.NaN;
                if (sT0 == 0) startSession(tNow, ctimeMs(dps.get("120")), kwh, volts, kw);
                trackSession(tNow, volts, amps, kwh, kw);
                if (haveCurrent && !wasCharging) {
                    info(String.format(Locale.US, "🔌 Зарядка началась: %.1f A", amps), "Charge started");
                }
            } else {
                if (haveCurrent && wasCharging) dropAt = tNow; // current just vanished: decide failure vs. normal end shortly
                if (dropAt > 0) {
                    if (STATE_FINISH.equalsIgnoreCase(stateNow)) {
                        endSession("завершена");
                        info("🔋 Зарядка завершена", "Charge complete");
                        dropAt = 0;
                    } else if (tNow - dropAt >= DROP_CONFIRM_MS) {
                        endSession("прервана");
                        alert("⚡ Ток пропал — машина не заряжается",
                                String.format(Locale.US, "Ток упал до %.1f A (порог %.1f A), зарядка не сообщила о завершении.", amps, thr),
                                "Charging stopped. No current.");
                        dropAt = 0;
                    }
                }
                limitDone = false;
            }
            wasCharging = charging;
            haveCurrent = true;
            st.append(String.format(Locale.US, "Ток %.1f A — %s", amps, charging ? "заряжается" : "НЕ заряжается"));
        } else {
            st.append("Связь есть. Выберите DP тока в настройках.");
        }
        if (!Double.isNaN(volts)) st.append(String.format(Locale.US, " · %.0f В", volts));
        if (!stateNow.isEmpty()) {
            st.append(" · статус: ").append(stateNow);
            boolean isErr = !errVal.isEmpty() && errVal.equalsIgnoreCase(stateNow);
            if (isErr && !errorActive) alert("⚠ Ошибка зарядки", "Зарядка сообщает статус: " + stateNow, "Charger error");
            errorActive = isErr;
        }
        String dpFault = Prefs.str(this, Prefs.DP_FAULT).trim();
        if (!dpFault.isEmpty() && dps.containsKey(dpFault)) {
            int bits = (int) dbl(dps.get(dpFault), 0);
            if (bits != 0 && bits != faultBits) {
                alert("⚠ Неисправность зарядки", "Коды: " + faultNames(bits), "Charger fault");
            }
            faultBits = bits;
            if (bits != 0) st.append(" · НЕИСПРАВНОСТЬ: ").append(faultNames(bits));
        }

        checkWarnings(tNow, volts, tempC, stateNow);
        runAutomations(tNow, volts, amps, kwh);
        checkVerification(tNow);
        setStatus(st.toString());
    }

    // ------------------------------------------------------------------ sessions

    /** How this session began, judged from what the app saw and sent just before. */
    private String guessSource(long now) {
        if (!haveCurrent) return "началась до включения мониторинга";
        if (lastStartCmd != null && now - lastStartCmdAt < 120000) return lastStartCmd;
        return "автоматически после подключения (зарядка / машина / Tuya)";
    }

    private void startSession(long now, long ctimeMs, double kwh, double volts, double kw) {
        sT0 = ctimeMs > 0 ? now - ctimeMs : now;
        sPlug = plugAt;
        sSource = guessSource(now);
        sMinV = 1e9; sMaxV = 0; sMaxA = 0; sSumA = 0; sN = 0; sPeakKw = 0;
        sKwh = Double.isNaN(kwh) ? 0 : kwh;
        sKwhDay = sKwhNight = 0;
        sLastKwh = sKwh;
        // energy already delivered before we first saw the session belongs to the zone it started in
        if (sKwh > 0) { if (Tariff.nightAt(this, sT0)) sKwhNight = sKwh; else sKwhDay = sKwh; }
        sStartV = (!Double.isNaN(volts) && volts > 50) ? volts : 0;
        liveSource = sSource;
        liveKwhDay = sKwhDay;
        liveKwhNight = sKwhNight;
        Log.i(TAG, "SESSION start: " + sSource);
    }

    private void trackSession(long now, double volts, double amps, double kwh, double kw) {
        if (!Double.isNaN(volts) && volts > 50) { sMinV = Math.min(sMinV, volts); sMaxV = Math.max(sMaxV, volts); sEndV = volts; }
        if (!Double.isNaN(amps)) { sMaxA = Math.max(sMaxA, amps); sSumA += amps; sN++; }
        if (!Double.isNaN(kw)) sPeakKw = Math.max(sPeakKw, kw);
        if (!Double.isNaN(kwh)) {
            sKwh = Math.max(sKwh, kwh);
            if (kwh > sLastKwh) {
                // energy is attributed to the tariff zone it was delivered in
                if (Tariff.nightAt(this, now)) sKwhNight += kwh - sLastKwh; else sKwhDay += kwh - sLastKwh;
                sLastKwh = kwh;
            }
        }
        liveKwhDay = sKwhDay;
        liveKwhNight = sKwhNight;
    }

    private void endSession(String reason) {
        if (sT0 == 0) return;
        long now = System.currentTimeMillis();
        if (now - sT0 >= 60000) {
            History.Session s = new History.Session();
            s.plugAt = sPlug;
            s.t0 = sT0; s.t1 = now; s.kwh = sKwh;
            s.minV = sMinV > 1e8 ? 0 : sMinV; s.maxV = sMaxV; s.maxA = sMaxA; s.avgA = sN > 0 ? sSumA / sN : 0;
            s.peakKw = sPeakKw; s.startV = sStartV; s.endV = sEndV; s.setA = Math.max(0, currentSetpoint());
            double tot = sKwhDay + sKwhNight;
            if (tot > 0) { s.kwhDay = sKwhDay * sKwh / tot; s.kwhNight = sKwhNight * sKwh / tot; } else s.kwhDay = sKwh;
            s.pDay = Tariff.dayPrice(this);
            s.pNight = Tariff.nightPrice(this);
            s.source = sSource;
            s.reason = reason;
            History.addSession(s);
            Log.i(TAG, String.format(Locale.US, "SESSION end: %s %.2f kWh (day %.2f, night %.2f)", reason, sKwh, s.kwhDay, s.kwhNight));
        }
        sT0 = 0;
        liveKwhDay = liveKwhNight = 0;
        liveSource = "";
        sagActive = false;
        sagSince = okSince = 0;
        limitDone = false;
    }

    // ------------------------------------------------------------------ warnings (voltage, temperature, plugged but idle)

    private void checkWarnings(long now, double volts, double tempC, String state) {
        if (!Double.isNaN(volts) && volts > 50) {
            double lo = Prefs.num(this, Prefs.LOW_V), hi = Prefs.num(this, Prefs.HIGH_V);
            if (lo > 0) {
                if (volts < lo && !lowVActive) {
                    lowVActive = true;
                    alert("⚠ Низкое напряжение сети", String.format(Locale.US, "%.0f В (предупреждение ниже %.0f В). Защита зарядки может отключить её.", volts, lo), "Low voltage");
                } else if (volts > lo + 5) lowVActive = false;
            }
            if (hi > 0) {
                if (volts > hi && !highVActive) {
                    highVActive = true;
                    alert("⚠ Высокое напряжение сети", String.format(Locale.US, "%.0f В (предупреждение выше %.0f В).", volts, hi), "High voltage");
                } else if (volts < hi - 5) highVActive = false;
            }
        }
        double tmax = Prefs.num(this, Prefs.TEMP_MAX);
        if (tmax > 0 && !Double.isNaN(tempC)) {
            if (tempC > tmax && !tempActive) {
                tempActive = true;
                alert("🌡 Зарядка перегревается", String.format(Locale.US, "%.1f °C (предупреждение выше %.0f °C).", tempC, tmax), "Charger overheating");
            } else if (tempC < tmax - 5) tempActive = false;
        }
        double pm = Prefs.num(this, Prefs.PLUGGED_MIN);
        boolean idlePlugged = "connect".equals(state) || "wait_charing".equals(state);
        if (pm > 0 && idlePlugged) {
            if (pluggedSince == 0) pluggedSince = now;
            if (!pluggedAlerted && now - pluggedSince >= pm * 60000) {
                pluggedAlerted = true;
                alert("🔌 Машина подключена, но не заряжается", String.format(Locale.US, "Уже %.0f мин. Запустите зарядку.", (now - pluggedSince) / 60000.0), "Car connected but not charging");
            }
        } else {
            pluggedSince = 0;
            pluggedAlerted = false;
        }
    }

    // ------------------------------------------------------------------ automations (all off by default)

    private int currentSetpoint() {
        int[] spec = currentSpec();
        if (spec == null) return -1;
        return (int) dbl(dps.get(String.valueOf(spec[0])), -1);
    }

    private String setCurrent(int amps, String label) {
        int[] spec = currentSpec();
        if (spec == null) return "Неизвестный тип зарядки";
        return command(this, label, String.valueOf(spec[0]), Integer.valueOf(amps));
    }

    private void runAutomations(long now, double volts, double amps, double kwh) {
        boolean charging = !Double.isNaN(amps) && amps >= Prefs.num(this, Prefs.THRESHOLD);

        // 1. grid sag protection: lower the current while the voltage is low, restore it when the grid recovers
        if (Prefs.flag(this, Prefs.AUTO_SAG) && charging && !Double.isNaN(volts) && volts > 50) {
            double sagV = Prefs.num(this, Prefs.SAG_V);
            int sagA = (int) Prefs.num(this, Prefs.SAG_A);
            if (!sagActive) {
                if (volts < sagV) {
                    if (sagSince == 0) sagSince = now;
                    if (now - sagSince >= 10000) {
                        int now_a = currentSetpoint();
                        if (now_a > sagA) {
                            String err = setCurrent(sagA, "Защита от просадки: ток " + sagA + " А");
                            if (err == null) {
                                sagRestoreA = now_a;
                                sagActive = true;
                                info(String.format(Locale.US, "🛡 Напряжение %.0f В — ток снижен до %d А", volts, sagA), null);
                            }
                        }
                        sagSince = 0;
                    }
                } else sagSince = 0;
            } else {
                if (volts > sagV + 8) {
                    if (okSince == 0) okSince = now;
                    if (now - okSince >= 60000) {
                        String err = setCurrent(sagRestoreA, "Сеть восстановилась: ток " + sagRestoreA + " А");
                        if (err == null) {
                            sagActive = false;
                            info("🛡 Напряжение в норме — ток возвращён до " + sagRestoreA + " А", null);
                        }
                        okSince = 0;
                    }
                } else okSince = 0;
            }
        }

        // 2. stop at an energy limit or at the estimated target battery percentage
        if (charging && !limitDone && !Double.isNaN(kwh)) {
            double lim = Prefs.num(this, Prefs.AUTO_KWH);
            boolean hit = lim > 0 && kwh >= lim;
            String why = String.format(Locale.US, "лимит %.1f кВт·ч", lim);
            if (!hit && Prefs.flag(this, Prefs.AUTO_PCT)) {
                double est = estimatePercent(this, kwh);
                double target = Prefs.num(this, Prefs.TARGET_PCT);
                if (est >= target) { hit = true; why = String.format(Locale.US, "цель %.0f %% (оценка %.0f %%)", target, est); }
            }
            if (hit) {
                limitDone = true;
                String err = command(this, "Остановка: " + why, "124", "CloseCharging");
                info("🔋 Достигнуто: " + why + (err == null ? " — останавливаю зарядку" : " — не удалось остановить: " + err), null);
            }
        }

        // 3. daily schedule: start / stop at fixed times
        if (Prefs.flag(this, Prefs.SCHED_ON)) {
            Calendar cal = Calendar.getInstance();
            int key = cal.get(Calendar.DAY_OF_YEAR) * 1440 + cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
            String hhmm = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
            if (key != lastSchedKey) {
                if (hhmm.equals(Prefs.str(this, Prefs.SCHED_START).trim())) {
                    lastSchedKey = key;
                    String err = command(this, "Расписание: запуск зарядки", "124", "OpenCharging");
                    info("⏰ Расписание: запуск зарядки" + (err == null ? "" : " — " + err), null);
                } else if (hhmm.equals(Prefs.str(this, Prefs.SCHED_STOP).trim())) {
                    lastSchedKey = key;
                    String err = command(this, "Расписание: остановка зарядки", "124", "CloseCharging");
                    info("⏰ Расписание: остановка зарядки" + (err == null ? "" : " — " + err), null);
                }
            }
        }
    }

    /** Estimated battery % from the energy the charger delivered: start % + kWh * efficiency / capacity. */
    static double estimatePercent(Context c, double kwhDelivered) {
        double cap = Prefs.num(c, Prefs.CAR_KWH);
        if (cap <= 0) return Double.NaN;
        return Prefs.num(c, Prefs.START_PCT) + kwhDelivered * (Prefs.num(c, Prefs.EFF) / 100.0) / cap * 100.0;
    }

    // ------------------------------------------------------------------ command verification

    private void checkVerification(long now) {
        for (Iterator<Object[]> it = verifying.iterator(); it.hasNext(); ) {
            Object[] v = it.next();
            JSONObject want = (JSONObject) v[1];
            boolean all = true;
            Iterator<String> ks = want.keys();
            while (ks.hasNext()) {
                String k = ks.next();
                Object have = dps.get(k);
                String w = String.valueOf(want.opt(k));
                if (have == null || !String.valueOf(have).equals(w)) all = false;
            }
            if (all) {
                note("✅ Выполнено: " + v[0]);
                it.remove();
            } else if (now > ((Long) v[2]).longValue()) {
                it.remove();
                note("⚠ Не подтверждено зарядкой: " + v[0]);
            }
        }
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

    /** Journal-only entry (commands and their results): no notification, no sound. */
    private void note(String title) {
        Log.i(TAG, "NOTE " + title);
        lastEvent = time() + "  " + title;
        History.event(System.currentTimeMillis(), "cmd", title, "", new JSONObject(dps).toString());
    }

    /** A problem: loud notification, then either the spoken phrase (once) or the looping melody; also to Telegram if set up. */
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
        Telegram.send(this, title + "\n" + text);
    }

    /** A normal event: quiet notification; spoken in voice mode only (phrase == null means never spoken or forwarded). */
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
        if (phrase != null) {
            if (!Prefs.melodyMode(this)) Sound.speak(this, phrase);
            Telegram.send(this, title);
        }
    }

    // ------------------------------------------------------------------ utils

    private static String time() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}

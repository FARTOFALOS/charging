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
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.net.SocketTimeoutException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Foreground service: keeps a direct LAN connection to the Tuya charger, polls its status, reports events
 * (voice or looping melody, optional Telegram), keeps session statistics, runs the user's automations and
 * executes control commands queued by the screen (current, start/stop, timers, ...).
 */
public class MonitorService extends Service implements Runnable {
    public static final String ACTION_OPEN_NOW = "com.chargewatch.OPEN_NOW";
    public static final String ACTION_OBSERVE = "com.chargewatch.OBSERVE";
    static final String ACTION_ALLOW_CONTROL = "com.chargewatch.ALLOW_CONTROL";
    public static final String ACTION_STOP = "com.chargewatch.STOP";
    public static final String ACTION_SILENCE = "com.chargewatch.SILENCE";
    // Read from a PC with: adb logcat -d -s ChargeWatch   (never logs the local key or the Telegram token)
    static final String TAG = "ChargeWatch";
    static final String CH_STATUS = "status";
    static final String CH_ALERT_PLAIN = "alert_v4", CH_ALERT_DND = "alert_v5";
    /** Alert channel: the one that rings through «Не беспокоить» once the phone allows it. */
    static String alertChannel(Context c) { return c.getSystemService(NotificationManager.class).isNotificationPolicyAccessGranted() ? CH_ALERT_DND : CH_ALERT_PLAIN; }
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
    static volatile boolean remote;
    private CloudReader cloud;
    private long lastCloudSample;
    private final CloudSchedule cloudSchedule = new CloudSchedule();
    static void refreshRemote() {
        MonitorService service = owner;
        if (remote && service != null) service.cloudSchedule.refresh();
    }
    private final CurrentDrop remoteDrop = new CurrentDrop(DROP_CONFIRM_MS, CloudReader.MAX_AGE);
    static final String POWER_WATCH = "power_watch";
    private PowerWatch power;
    /** Last charging state the station reported (LAN or cloud), for "was it charging when the power went". */
    private volatile String stationState = "";
    private long powerSavedAt;
    /** Confirmation poll after the first "offline": a short modem blip is not an outage. */
    static final long OFFLINE_CONFIRM_MS = 240000;
    static volatile boolean offlineAfterLow;
    static volatile boolean observationOnly;
    /** Wall times of the last cloud poll and of the next scheduled one, for the timer on the screen. */
    static volatile long cloudPolledAt, cloudNextAt;
    public static volatile String protocol = "";
    public static volatile String lastStatus = "Остановлен";
    public static volatile String lastDps = "";
    public static volatile String lastEvent = "";
    public static volatile long lastFrameAt = 0;
    static volatile long monitorStartedAt;
    /** Energy of the running session split by tariff zone (for the live cost on the home screen). */
    public static volatile double liveKwhDay = 0, liveKwhNight = 0;
    public static volatile String liveSource = "";
    public static volatile double liveKwhUnknown, liveCostKnown, liveKwhTotal;
    static volatile boolean liveEnergyKnown;
    static volatile String liveSessionId = "";
    static volatile TelemetrySnapshot telemetry = new TelemetrySnapshot(0, new TreeMap<String,Object>(), new TreeMap<String,Long>());
    static volatile CommandResult lastCommand;
    /** «Постоянная мощность» for the screen: its status line ("" while the mode is off), colour level, filtered voltage. */
    static volatile String cpLine = "";
    static volatile int cpLevel;
    static volatile double cpVolts = Double.NaN;
    private static volatile MonitorService owner;

    // ------------------------------------------------------------------ control commands (queued by the screen / automations)

    static final class Cmd {
        final String id = UUID.randomUUID().toString();
        final String label, dp;
        final Object value;
        final JSONObject dps;
        final boolean automatic;
        final long queued = SystemClock.elapsedRealtime();
        long sentAt, deadline;
        int sequence;
        boolean acknowledged;
        Cmd(String label, String dp, Object value, boolean automatic) throws Exception {
            this.label = label; this.dp = dp; this.value = value; this.automatic = automatic;
            dps = new JSONObject().put(dp, value);
        }
    }
    private static final ConcurrentLinkedQueue<Cmd> cmdQueue = new ConcurrentLinkedQueue<>();
    static int[] currentSpec() {
        TelemetrySnapshot t = remote && cloudView.values.containsKey("113") ? cloudView : telemetry;
        return ChargerCapabilities.currentSpec(String.valueOf(t.values.get("113")));
    }
    static String command(Context c, String label, String dp, Object value) {
        return enqueue(c, label, dp, value, false);
    }
    private static String validate(Context c, String dp, Object value, boolean automatic) {
        long now = System.currentTimeMillis(); TelemetrySnapshot t = telemetry;
        if (remote) return cloudRefusal(c, dp, value, automatic);
        if (observationOnly) return "Включён режим только наблюдения.";
        if (!running || !connected || !t.isFresh(now)) return "Нет свежих данных — команда не отправлена.";
        if (!"3.3".equals(protocol)) return "Запись разрешена только для протокола 3.3.";
        if (!t.values.containsKey(dp) || t.values.get(dp) == JSONObject.NULL) return "Станция не сообщила параметр DP " + dp;
        int[] spec = currentSpec();
        if (specDp(dp)) {
            if (spec == null || !t.fresh("113", now) || !t.fresh(dp, now) || !dp.equals(String.valueOf(spec[0]))) return "Номинал станции не подтверждён.";
            if (!Prefs.get(c).contains(Prefs.MAX_AMPS) || Prefs.num(c, Prefs.MAX_AMPS) <= 0)
                return "Сначала задайте допустимый ток вашей линии в настройках.";
            if (!(value instanceof Number) || !ChargerCapabilities.validCurrent(spec, Prefs.num(c, Prefs.MAX_AMPS), ((Number)value).doubleValue()))
                return "Ток вне подтверждённого диапазона станции и предела линии.";
        } else if (dp.equals("118") || dp.equals("119")) {
            if (!(value instanceof Number)) return "Некорректный таймер.";
            double v = ((Number)value).doubleValue();
            if (!Double.isFinite(v) || v != Math.floor(v) || v < 0 || v > 15) return "Таймер: целое число от 0 до 15 часов.";
        } else if (dp.equals("123")) {
            if (!(value instanceof Boolean)) return "Некорректное значение RFID.";
        } else if (dp.equals("124")) {
            if (!"OpenCharging".equals(value) && !"CloseCharging".equals(value)) return "Неизвестная операция.";
            if (automatic && !Prefs.flag(c, Prefs.CONTROL_VERIFIED + ("OpenCharging".equals(value) ? "_start" : "_stop"))) return "Автозапуск/остановка недоступны до проверки ручной команды на станции.";
            if ("OpenCharging".equals(value)) {
                if (!t.fresh(Prefs.str(c, Prefs.DP_STATE), now) || !t.fresh(Prefs.str(c, Prefs.DP_FAULT), now)) return "Нет свежего состояния и неисправностей.";
                String state = String.valueOf(t.values.get(Prefs.str(c, Prefs.DP_STATE)));
                if (!("connect".equals(state) || "wait_charing".equals(state) || "finish".equals(state))) return "Станция сейчас не готова к запуску.";
                if (t.number(Prefs.str(c, Prefs.DP_FAULT), 1, now) != 0) return "Станция сообщает неисправность.";
                if (automatic && Prefs.flag(c, Prefs.MANUAL_HOLD)) return "Автозапуск приостановлен ручной остановкой или лимитом.";
                if (spec == null || !Prefs.get(c).contains(Prefs.MAX_AMPS)) return "Сначала подтвердите предел тока линии.";
                double set = t.number(String.valueOf(spec[0]), 1, now);
                if (!ChargerCapabilities.validCurrent(spec, Prefs.num(c, Prefs.MAX_AMPS), set)) return "Установленный ток не соответствует пределу линии.";
            }
        } else return "Недопустимая команда DP " + dp;
        if (automatic && !dp.equals("124") && !t.fresh(dp, now)) return "Нет свежего установленного значения.";
        return null;
    }
    private static synchronized String enqueue(Context c, String label, String dp, Object value, boolean automatic) {
        if (remote) return enqueueCloud(c, label, dp, value, automatic);
        String error = validate(c, dp, value, automatic); if (error != null) return error;
        MonitorService service = owner;
        if (service == null || !service.active) return "Мониторинг останавливается.";
        if (cmdQueue.size() >= 4) return "Дождитесь завершения предыдущих команд.";
        for (Cmd pending : cmdQueue) if (pending.dp.equals(dp) && (automatic || !pending.automatic)) return "Команда уже ожидает отправки.";
        try {
            Cmd cmd = new Cmd(label, dp, value, automatic);
            if (!automatic) {
                service.manualPriorityUntil = SystemClock.elapsedRealtime() + VERIFY_MS;
                for (Cmd pending : cmdQueue) {
                    if (pending.automatic && ("124".equals(dp) || pending.dp.equals(dp))) cmdQueue.remove(pending);
                }
                if ("124".equals(dp) && "CloseCharging".equals(value))
                    Prefs.get(c).edit().putString(Prefs.MANUAL_HOLD, "1").apply();
                if (specDp(dp)) { service.manualCurrentChanged = true; pauseConstantPower(c); }
            }
            cmdQueue.add(cmd);
            lastCommand = new CommandResult(cmd.id, label, CommandResult.Status.QUEUED, "Ожидает отправки", !automatic);
            return null;
        } catch (Exception e) { return "Некорректная команда: " + e.getMessage(); }
    }
    private static boolean specDp(String dp) {
        return dp.equals("114") || dp.equals("115") || dp.equals("116") || dp.equals("117") || dp.equals("126");
    }

    /**
     * A current set by hand no longer pauses «Постоянная мощность» (owner 18.12: one system, the owner may give the car more
     * headroom and the mode still holds the kW). The manual command keeps its priority window (manualPriorityUntil); after it
     * the regulator corrects the setpoint if the car's current leaves the dead band. Kept as a hook for the History note.
     */
    private static void pauseConstantPower(Context c) {
        if (!Prefs.flag(c, Prefs.CP_ON) || Prefs.flag(c, Prefs.CP_PAUSED)) return;
        History.event(System.currentTimeMillis(), "info", "Ток задан вручную; Постоянная мощность продолжает держать цель", "", "{}");
    }

    // ------------------------------------------------------------------ manual commands through Tuya Cloud (away from home)

    /** A manual command the owner confirmed on the screen while the LAN is unavailable. One at a time. */
    static final class CloudCmd {
        final String id = UUID.randomUUID().toString(), label, dp;
        final Object value;
        final long queued = SystemClock.elapsedRealtime();
        CloudCmd(String label, String dp, Object value) { this.label = label; this.dp = dp; this.value = value; }
    }
    private static final java.util.concurrent.atomic.AtomicReference<CloudCmd> cloudCmd = new java.util.concurrent.atomic.AtomicReference<>();
    /** The station as the last cloud poll showed it (any age): which buttons the screen offers. Commands re-read it first. */
    static volatile TelemetrySnapshot cloudView = new TelemetrySnapshot(0, new TreeMap<String,Object>(), new TreeMap<String,Long>());
    static volatile Boolean cloudOnline;

    /** «Управление через облако» is on and the monitor is away from the LAN. */
    static boolean cloudControl(Context c) {
        return running && remote && !observationOnly && Prefs.flag(c, CloudSettings.CONTROL);
    }

    /** Why a command may not be queued for the cloud, or null. The full check runs on a fresh read before sending. */
    private static String cloudRefusal(Context c, String dp, Object value, boolean automatic) {
        if (automatic) return "Через Tuya автоматические команды не отправляются.";
        if (!Prefs.flag(c, CloudSettings.CONTROL))
            return "Через Tuya доступно только наблюдение. Включите «Управление через облако» в настройках Tuya.";
        if (observationOnly) return "Включён режим только наблюдения.";
        if (!running) return "Мониторинг выключен.";
        if ("124".equals(dp)) {
            if (!"OpenCharging".equals(value) && !"CloseCharging".equals(value)) return "Неизвестная операция.";
            return null;
        }
        if (specDp(dp)) {
            if (!(value instanceof Integer)) return "Ток: целое число ампер.";
            if (!Prefs.get(c).contains(Prefs.MAX_AMPS) || Prefs.num(c, Prefs.MAX_AMPS) <= 0)
                return "Сначала задайте допустимый ток вашей линии в настройках.";
            return null;
        }
        return "Через облако доступны только ток, запуск и остановка. Таймеры и RFID — по домашнему Wi-Fi.";
    }

    private static synchronized String enqueueCloud(Context c, String label, String dp, Object value, boolean automatic) {
        String error = cloudRefusal(c, dp, value, automatic);
        if (error != null) return error;
        MonitorService service = owner;
        if (service == null || !service.active || service.cloud == null) return "Облако Tuya не настроено.";
        CloudCmd cmd = new CloudCmd(label, dp, value);
        if (!cloudCmd.compareAndSet(null, cmd)) return "Дождитесь завершения предыдущей команды через облако.";
        if ("124".equals(dp) && "CloseCharging".equals(value))
            Prefs.get(c).edit().putString(Prefs.MANUAL_HOLD, "1").apply();
        if (specDp(dp)) pauseConstantPower(c);
        lastCommand = new CommandResult(cmd.id, label, CommandResult.Status.QUEUED, "Ожидает отправки через облако Tuya", true);
        return null;
    }

    private void cloudResult(CloudCmd cmd, CommandResult.Status status, String detail) {
        lastCommand = new CommandResult(cmd.id, cmd.label, status, detail, true);
        if (status != CommandResult.Status.QUEUED)
            History.event(System.currentTimeMillis(), "cmd", cmd.label + " · Tuya", detail, "{}");
    }

    /**
     * Sends one queued cloud command from the worker thread: a fresh poll first (online, properties, codes), the same
     * limits as on the LAN, then one write per step and read-backs until the station itself reports the result.
     * Nothing is ever re-sent by itself: an unanswered write is reported as unknown.
     */
    private void runCloudCommand(CloudCmd cmd) {
        String current = Prefs.str(this, Prefs.DP_CURRENT), stateDp = Prefs.str(this, Prefs.DP_STATE),
                faultDp = Prefs.str(this, Prefs.DP_FAULT);
        double scale = Prefs.num(this, Prefs.CURRENT_SCALE), threshold = Prefs.num(this, Prefs.THRESHOLD);
        if (SystemClock.elapsedRealtime() - cmd.queued > CloudControl.QUEUE_MS) {
            cloudResult(cmd, CommandResult.Status.REJECTED, "Команда ждала дольше минуты — не отправлена. Повторите.");
            return;
        }
        cloudResult(cmd, CommandResult.Status.QUEUED, "Проверяю станцию через облако…");
        CloudReader.Reading r;
        try { r = cloud.poll(current); }
        catch (CloudReader.Failure f) { cloudResult(cmd, CommandResult.Status.REJECTED, CloudControl.errorText(f.code)); return; }
        catch (Exception e) { cloudResult(cmd, CommandResult.Status.REJECTED, CloudControl.NOT_SENT); return; }
        cloudSchedule.polled(SystemClock.elapsedRealtime());
        cloudPolledAt = System.currentTimeMillis();
        cloudOnline = r.online;
        if (r.data != null) cloudView = r.data;
        String refused = CloudControl.offlineRefusal(r.online, r.data);
        if (refused != null) { cloudResult(cmd, CommandResult.Status.REJECTED, refused); return; }
        TelemetrySnapshot t = r.data;
        String code = r.codes.get(cmd.dp);
        if (code == null) {
            cloudResult(cmd, CommandResult.Status.REJECTED, "Tuya не сообщила код свойства DP " + cmd.dp + " — команда не отправлена.");
            return;
        }
        CloudControl.Kind kind = CloudControl.kind(cmd.dp, cmd.value);
        Object[] writes;
        if (kind == CloudControl.Kind.VALUE) {
            int[] spec = ChargerCapabilities.currentSpec(String.valueOf(t.values.get("113")));
            double cap = Prefs.num(this, Prefs.MAX_AMPS);
            int target = (Integer) cmd.value;
            if (spec == null || !cmd.dp.equals(String.valueOf(spec[0]))) {
                cloudResult(cmd, CommandResult.Status.REJECTED, "Номинал станции не подтверждён — команда не отправлена."); return;
            }
            if (!ChargerCapabilities.validCurrent(spec, cap, target)) {
                cloudResult(cmd, CommandResult.Status.REJECTED, "Ток вне диапазона станции и предела линии."); return;
            }
            double from = CloudControl.number(t.values.get(cmd.dp), 1);
            int[] steps = CloudControl.steps(Double.isFinite(from) ? (int) from : 0, target,
                    CloudControl.charging(t, stateDp, current, scale, threshold), spec[1], (int) Math.min(spec[2], cap));
            if (steps == null) { cloudResult(cmd, CommandResult.Status.REJECTED, "Текущая уставка тока неизвестна — команда не отправлена."); return; }
            if (steps.length == 0) { cloudResult(cmd, CommandResult.Status.CONFIRMED, "На станции уже " + target + " А"); return; }
            writes = new Object[steps.length];
            for (int i = 0; i < steps.length; i++) writes[i] = steps[i];
        } else {
            if (kind == CloudControl.Kind.START) {
                String state = String.valueOf(t.values.get(stateDp));
                if (!("connect".equals(state) || "wait_charing".equals(state) || "finish".equals(state))) {
                    cloudResult(cmd, CommandResult.Status.REJECTED, "Станция сейчас не готова к запуску (" + stateLabel(state) + ")."); return;
                }
                double fault = CloudControl.number(t.values.get(faultDp), 1);
                if (!(fault == 0)) { cloudResult(cmd, CommandResult.Status.REJECTED, "Станция сообщает неисправность или её нет в ответе."); return; }
                int[] spec = ChargerCapabilities.currentSpec(String.valueOf(t.values.get("113")));
                double set = spec == null ? Double.NaN : CloudControl.number(t.values.get(String.valueOf(spec[0])), 1);
                if (!ChargerCapabilities.validCurrent(spec, Prefs.num(this, Prefs.MAX_AMPS), set)) {
                    cloudResult(cmd, CommandResult.Status.REJECTED, "Установленный ток не соответствует пределу линии."); return;
                }
            } else if (!CloudControl.charging(t, stateDp, current, scale, threshold)
                    && CloudControl.notCharging(t, stateDp, current, scale, threshold)) {
                cloudResult(cmd, CommandResult.Status.CONFIRMED, "Станция и так не заряжает"); return;
            }
            writes = new Object[] {cmd.value};
        }
        TelemetrySnapshot before = t;
        for (int i = 0; i < writes.length; i++) {
            if (!alive()) return;
            Object value = writes[i];
            String step = writes.length > 1 ? " (шаг " + (i + 1) + " из " + writes.length + ": " + value + " А)" : "";
            long sentAt = System.currentTimeMillis();
            try { cloud.issue(code, value); }
            catch (CloudReader.Failure f) { cloudResult(cmd, CommandResult.Status.REJECTED, CloudControl.errorText(f.code) + step); return; }
            catch (CloudReader.NotSent e) { cloudResult(cmd, CommandResult.Status.REJECTED, CloudControl.NOT_SENT + step); return; }
            catch (Exception e) { cloudResult(cmd, CommandResult.Status.UNKNOWN, CloudControl.NO_ANSWER + step); return; }
            cloudResult(cmd, CommandResult.Status.SENT, "Облако приняло команду, жду ответа станции" + step);
            CloudControl.Verdict verdict = CloudControl.Verdict.PENDING;
            for (long at : CloudControl.VERIFY_AT) {
                while (alive() && System.currentTimeMillis() < sentAt + at) sleep(500);
                if (!alive()) return;
                try {
                    TelemetrySnapshot after = cloud.shadow(current).data;
                    if (after == null) continue;
                    cloudView = after;
                    verdict = CloudControl.verify(kind, cmd.dp, value, before, after, sentAt, stateDp, current, scale, threshold);
                    if (verdict == CloudControl.Verdict.CONFIRMED) { before = after; break; }
                } catch (Exception ignored) { }
            }
            if (verdict != CloudControl.Verdict.CONFIRMED) {
                cloudResult(cmd, CommandResult.Status.UNKNOWN, "Станция не подтвердила команду за 45 с" + step
                        + ". Повторно не отправляю — проверьте показания.");
                return;
            }
            if (i + 1 < writes.length) {
                cloudResult(cmd, CommandResult.Status.ACKNOWLEDGED, "Станция приняла " + value + " А, снижаю дальше по 1 А");
                while (alive() && System.currentTimeMillis() < sentAt + CloudControl.STEP_MS) sleep(500);
            }
        }
        // A confirmed manual start releases the hold of a manual stop, as checkVerification() does for the LAN path.
        if (kind == CloudControl.Kind.START) Prefs.get(this).edit().putString(Prefs.MANUAL_HOLD, "0").apply();
        cloudResult(cmd, CommandResult.Status.CONFIRMED, kind == CloudControl.Kind.START ? "Станция сообщила: идёт зарядка"
                : kind == CloudControl.Kind.STOP ? "Станция сообщила: зарядка остановлена"
                : "Станция сообщила: " + writes[writes.length - 1] + " А");
    }

    // ------------------------------------------------------------------ state

    private Thread worker;
    private volatile boolean active;
    private volatile TuyaClient activeClient;
    private volatile boolean manualCurrentChanged;
    private final Map<String, Long> observedAt = new TreeMap<>();
    private long confirmedStopAt, lastScheduleTick;
    private String confirmedStopReason = "", sessionId = "";
    private long sObservedFrom, sObservedTo, sEnergyAt, sGapMs;
    private boolean sessionPaused, sessionHadGap, restoredSession;
    private double sUnknown, sCostKnown;
    private JSONObject dailyEnergy = new JSONObject();
    private int sInterruptions;
    private long lastGoodWall;
    private long automationAttemptAt, sCheckpointAt;
    private double sLastPrice = Double.NaN;
    private boolean sStartKnown;
    private String sagCommandId = "";
    private boolean departureWarned;
    private volatile long manualPriorityUntil;
    private int sagAppliedA;
    private boolean restoringSag;
    private PowerManager.WakeLock wakeLock;
    private int alertId = 100;

    private final Map<String, Object> dps = new TreeMap<>();
    private final ArrayList<Cmd> verifying = new ArrayList<>();
    private boolean wasCharging = false;
    private boolean haveCurrent = false;
    private boolean errorActive = false;
    private int faultBits = 0;
    private final CurrentDrop currentDrop = new CurrentDrop(DROP_CONFIRM_MS, OFFLINE_MS);
    private JSONObject flowingSample, firstLowSample, lastStationFrame;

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
    private boolean highVActive, tempActive, pluggedAlerted;
    private long pluggedSince = 0;
    private boolean sagActive;
    private long sagSince = 0, okSince = 0;
    private int sagRestoreA = 0;
    private boolean limitDone;
    // «Постоянная мощность»: the regulator, its command in flight, and whether a limit stop is due.
    private final ConstantPower constantPower = new ConstantPower();
    private final Taper taper = new Taper();
    /** Car-side limit log (owner 18.12): voltage before the charge, the last current, to see at which sag the car cuts to ~14 A. */
    private double carIdleVolts = Double.NaN, carLastAmps = Double.NaN;
    private int carLastSet = -1;
    private String cpCommandId = "";
    private int cpCommandAmps;
    private boolean stopDue;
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
        if (intent != null && ACTION_ALLOW_CONTROL.equals(intent.getAction())) {
            if (worker == null) { stopSelf(); return START_NOT_STICKY; }
            Prefs.get(this).edit().putBoolean("observe_only", false).apply();
            observationOnly = false;
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Prefs.get(this).edit().putBoolean("monitor_requested", false).apply();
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
            SharedPreferences preferences = Prefs.get(this);
            if (intent != null) preferences.edit().putBoolean("monitor_requested", true)
                    .putBoolean("observe_only", ACTION_OBSERVE.equals(intent.getAction())).apply();
            observationOnly = preferences.getBoolean("observe_only", false);
            active = true; owner = this; remote = false; running = true; connected = false;
            liveSource = ""; liveSessionId = ""; liveEnergyKnown = false;
            lastFrameAt = 0; lastDps = ""; lastCommand = null; offlineAfterLow = false;
            monitorStartedAt = System.currentTimeMillis();
            telemetry = new TelemetrySnapshot(0, new TreeMap<String,Object>(), new TreeMap<String,Long>());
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
        active = false;
        connected = false;
        TuyaClient socket = activeClient; if (socket != null) socket.close();
        if (worker != null) {
            worker.interrupt();
            try { worker.join(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        checkpoint(); History.flush(); Sound.stop();
        savePower();
        if (owner == this) {
            running = false; connected = false; remote = false; owner = null; cmdQueue.clear(); lastStatus = "Остановлен";
            cpLine = ""; cpLevel = 0; cpVolts = Double.NaN;
        }
        worker = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ worker

    @Override
    public void run() {
        SharedPreferences p = Prefs.get(this);
        String ip = p.getString(Prefs.IP, "").trim(), devId = p.getString(Prefs.DEV_ID, "").trim();
        String key = p.getString(Prefs.KEY, ""), version = p.getString(Prefs.VERSION, "auto").trim();
        long lastOk = SystemClock.elapsedRealtime(), lastScan = 0;
        boolean offlineAlerted = false, cloudAlerted = false; restoreSession();
        String powerRaw = p.getString(POWER_WATCH, "");
        power = PowerWatch.load(powerRaw);
        if (!powerRaw.isEmpty()) {
            // A journal that does not parse would be replaced by an empty one on the next save; keep a copy.
            try { new JSONObject(powerRaw); }
            catch (Exception e) { p.edit().putString(POWER_WATCH + "_bad", powerRaw).apply(); }
        }
        if (Prefs.flag(this, CloudSettings.ON)) {
            try {
                cloud = new CloudReader(Prefs.str(this, CloudSettings.ID), CloudSettings.decrypt(this),
                        devId, Prefs.flag(this, CloudSettings.WEST));
            } catch (Exception e) { setStatus("Tuya не настроена · работаю локально"); }
        }
        while (alive()) {
            TuyaClient c = null;
            try {
                if (cloud != null && !hasWifiInterface()) throw new java.io.IOException("Нет локального Wi-Fi");
                if (version.isEmpty() || "auto".equals(version)) {
                    setStatus("Определяю версию протокола…");
                    String v = TuyaClient.detectVersion(ip, devId, key, 4000);
                    if (!alive()) break;
                    if (v == null) throw new java.io.IOException("станция не ответила");
                    version = v; p.edit().putString(Prefs.VERSION, v).apply();
                }
                if (!remote) protocol = version;
                c = new TuyaClient(ip, devId, key, version); activeClient = c;
                c.connect(5000); if (!alive()) break; c.setReadTimeout(1000);
                dps.clear(); observedAt.clear();
                long nextQuery = 0, connectionStarted = SystemClock.elapsedRealtime();
                while (alive()) {
                    long clock = SystemClock.elapsedRealtime();
                    if (clock >= nextQuery) { c.sendQuery(); nextQuery = clock + POLL_MS; }
                    if (connected && verifying.isEmpty()) {
                        Cmd cmd = cmdQueue.poll();
                        if (cmd != null) {
                            String error = clock - cmd.queued > VERIFY_MS ? "Команда устарела" : validate(this, cmd.dp, cmd.value, cmd.automatic);
                            if (cmd.automatic && clock < manualPriorityUntil) error = "Приоритет ручного управления";
                            if (error != null) result(cmd, CommandResult.Status.REJECTED, error);
                            else {
                                cmd.sentAt = System.currentTimeMillis(); cmd.deadline = clock + VERIFY_MS;
                                verifying.add(cmd); cmd.sequence = c.sendControl(cmd.dps.toString());
                                result(cmd, CommandResult.Status.SENT, "Отправлена; ожидается новое состояние");
                                if ("124".equals(cmd.dp) && "OpenCharging".equals(cmd.value)) {
                                    lastStartCmd = cmd.automatic ? "по расписанию" : "ручная команда приложения";
                                    lastStartCmdAt = cmd.sentAt;
                                }
                                nextQuery = 0;
                            }
                        }
                    }
                    try {
                        TuyaClient.Frame f = c.readFrame(); if (!alive()) break;
                        if (f.cmd == TuyaClient.CONTROL && !verifying.isEmpty()) {
                            Cmd cmd = verifying.get(0);
                            if (cmd.sequence == f.seq && f.retcode != null) {
                                if (f.retcode != 0) {
                                    result(cmd, CommandResult.Status.REJECTED, "Код отказа станции: " + f.retcode);
                                    verifying.clear();
                                } else if (!cmd.acknowledged) {
                                    cmd.acknowledged = true;
                                    result(cmd, CommandResult.Status.ACKNOWLEDGED, "Станция приняла команду; проверяю результат");
                                }
                            }
                        }
                        if (f.text != null && f.cmd != TuyaClient.CONTROL) {
                            if (!remote && !offlineAlerted && SystemClock.elapsedRealtime() - lastOk >= OFFLINE_MS) {
                                reportLinkLost(lastOk);
                                offlineAlerted = true;
                            }
                            // A LAN frame runs the automations inside handleStatus(): they must go through the LAN queue,
                            // not the cloud one (which refuses automatic commands and would end the limit stop for the session).
                            // validate() wants protocol 3.3 for a LAN write, so it is set now as well, and both are restored
                            // when the frame is not accepted.
                            boolean wasRemote = remote;
                            String wasProtocol = protocol;
                            remote = false;
                            protocol = version;
                            boolean accepted = false;
                            try { accepted = handleStatus(f.text); } finally { if (!accepted) { remote = wasRemote; protocol = wasProtocol; } }
                            if (accepted) {
                                if (wasRemote) {
                                    cloudSchedule.local();
                                    CloudCmd waiting = cloudCmd.getAndSet(null);
                                    if (waiting != null) cloudResult(waiting, CommandResult.Status.REJECTED,
                                            "Связь по Wi-Fi вернулась до отправки через облако — повторите команду.");
                                }
                                remote = false;
                                remoteDrop.clear();
                                stationState = String.valueOf(telemetry.values.get(Prefs.str(this, Prefs.DP_STATE)));
                                powerObserved(System.currentTimeMillis(), true, Collections.<Long>emptyList(), false, "");
                                lastOk = SystemClock.elapsedRealtime();
                                if (offlineAlerted) { info("Связь со станцией восстановлена", "Connection restored"); offlineAlerted = false; }
                            }
                        }
                    } catch (SocketTimeoutException ignored) { }
                    checkVerification(SystemClock.elapsedRealtime()); scheduleTick(System.currentTimeMillis());
                    long reference = connected ? lastOk : connectionStarted;
                    if (SystemClock.elapsedRealtime() - reference >= OFFLINE_MS) throw new java.io.IOException("нет корректных данных 20 с");
                }
            } catch (Exception e) {
                if (!alive()) break;
                connected = false; sessionHadGap = sT0 != 0; sagSince = okSince = pluggedSince = 0;
                for (Cmd cmd : verifying) result(cmd, CommandResult.Status.UNKNOWN, "Связь прервана; результат неизвестен");
                verifying.clear(); Cmd pending;
                while ((pending = cmdQueue.poll()) != null) result(pending, CommandResult.Status.REJECTED, "Отменена при разрыве связи");
                if (c != null) { c.close(); c = null; activeClient = null; }
                checkpoint();
                if (cloud != null && alive()) {
                    protocol = "cloud";
                    if (remote && lastCloudSample > 0 && telemetry.receivedAt == lastCloudSample && !offlineAlerted)
                        connected = true;
                    if (!remote) {
                        TelemetrySnapshot previous = telemetry;
                        long wall = System.currentTimeMillis();
                        if (previous.receivedAt > 0 && wall - previous.receivedAt < CloudReader.MAX_AGE) remoteDrop.measure(previous.receivedAt,
                                previous.number(Prefs.str(this, Prefs.DP_CURRENT), Prefs.num(this, Prefs.CURRENT_SCALE), previous.receivedAt),
                                Prefs.num(this, Prefs.THRESHOLD));
                        // Lost the LAN while charging, still on home Wi-Fi: most likely a power cut at home.
                        // Alarm now, as without the cloud; Tuya would only notice in 2-4 minutes.
                        // The home gateway answering proves the phone is still at home: the modem runs on its battery.
                        if (!offlineAlerted && (wasCharging || "charing".equals(stationState)) && homeGatewayAnswers()) {
                            reportLinkLost(lastOk);
                            offlineAlerted = true;
                        }
                        seedCloudEvents(previous);
                        remote = true;
                        savePower();
                        setStatus("Tuya · запрашиваю показания…");
                        cloudSchedule.refresh();
                        currentDrop.clear();
                    }
                    long retryLan = SystemClock.elapsedRealtime() + SCAN_EVERY_MS;
                    do {
                        CloudCmd pendingCloud = cloudCmd.get();
                        if (pendingCloud != null) {
                            try { runCloudCommand(pendingCloud); }
                            catch (Exception unexpected) { cloudResult(pendingCloud, CommandResult.Status.UNKNOWN, CloudControl.NO_ANSWER); }
                            finally { cloudCmd.compareAndSet(pendingCloud, null); }
                            if (!alive()) break;
                        }
                        long tick = SystemClock.elapsedRealtime();
                        if (cloudSchedule.begin(tick)) {
                            cloudPolledAt = System.currentTimeMillis();
                            boolean valid = pollCloud();
                            if (!alive()) break;
                            boolean missing = cloudSchedule.result(SystemClock.elapsedRealtime(), valid);
                            if (valid) {
                                lastOk = SystemClock.elapsedRealtime() - Math.max(0, System.currentTimeMillis() - lastCloudSample);
                                // Separate from the LAN alarm: Tuya still says "online" for minutes after a cut.
                                if (cloudAlerted) info("Данные Tuya снова поступают", null);
                                cloudAlerted = false;
                            } else if (missing && !cloudAlerted) {
                                connected = false;
                                String text = "Две проверки подряд без ответа Tuya. Состояние станции и света неизвестно."
                                        + " Проверю снова через 30 минут.";
                                if ("charing".equals(stationState)) alert("Облако Tuya: нет ответа во время зарядки", text, "Cloud not answering");
                                else notice("Облако Tuya: нет ответа", text);
                                setStatus("Tuya · нет ответа две проверки подряд · состояние света неизвестно");
                                cloudAlerted = true;
                            }
                        }
                        cloudNextAt = System.currentTimeMillis() + Math.max(0, cloudSchedule.next() - SystemClock.elapsedRealtime());
                        scheduleTick(System.currentTimeMillis());
                        sleep(1000);
                    } while (alive() && (SystemClock.elapsedRealtime() < retryLan || !hasWifiInterface()));
                    if (!alive()) break;
                    connected = false;
                } else setStatus("Нет связи: " + e.getMessage());
                if (cloud == null && !offlineAlerted && SystemClock.elapsedRealtime() - lastOk >= OFFLINE_MS) {
                    reportLinkLost(lastOk);
                    offlineAlerted = true;
                }
                scheduleTick(System.currentTimeMillis());
                if (SystemClock.elapsedRealtime() - lastScan >= (cloud == null || lastScan == 0 ? SCAN_EVERY_MS : 120000)
                        && (cloud == null || hasWifiInterface())) {
                    lastScan = SystemClock.elapsedRealtime(); if (!remote) setStatus("Ищу станцию в локальной сети…");
                    String hit = Discovery.find(devId, key, version, cloud != null); if (!alive()) break;
                    if (hit != null) { String[] parts = hit.split("\\|"); ip = parts[0]; version = parts[1];
                        p.edit().putString(Prefs.IP, ip).putString(Prefs.VERSION, version).apply(); }
                }
                sleep(1000);
            } finally {
                if (owner == this) connected = false;
                if (c != null) c.close(); activeClient = null;
            }
        }
    }
    private boolean alive() { return active && owner == this && !Thread.currentThread().isInterrupted(); }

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

    private boolean hasWifiInterface() {
        try {
            for (java.net.NetworkInterface n : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (n.isUp() && n.getName().matches("(swlan|wlan|ap).*") && n.getInetAddresses().hasMoreElements()) return true;
            }
        } catch (Exception ignored) { return true; }
        return false;
    }

    /**
     * One cloud poll. Returns true when Tuya answered with something usable: the station's online flag, or a
     * new current reading. An idle station whose current has not changed is normal, not missing data.
     */
    private boolean pollCloud() {
        String current = Prefs.str(this, Prefs.DP_CURRENT);
        try {
            CloudReader.Reading reading = cloud.poll(current);
            if (!alive()) return false;
            long now = System.currentTimeMillis();
            if (Boolean.FALSE.equals(reading.online)) {
                cloudOnline = false;
                connected = false;
                powerObserved(now, false, Collections.<Long>emptyList(), true, "");
                if (power != null && power.state == -2) {
                    // Any poll (screen open, restart) may have replaced the confirmation time: set it again.
                    long left = Math.max(CloudSchedule.QUICK, power.suspectAt + OFFLINE_CONFIRM_MS - now);
                    cloudSchedule.delay(SystemClock.elapsedRealtime(), left);
                    setStatus("Tuya · станция не в сети · проверю повторно через " + Math.max(1, Math.round(left / 60000.0)) + " мин");
                } else if (power != null && power.current != null) {
                    if (power.overdue(now)) notice("Света нет дольше обычного", power.overdueText(now));
                    setStatus("Tuya · станция не в сети с ~" + PowerWatch.hm(power.current.lostTo, now) + " · вероятно, нет света");
                }
                return true;
            }
            TelemetrySnapshot data = reading.data;
            cloudOnline = reading.online;
            if (data != null && !data.values.isEmpty()) cloudView = data;
            Object state = data.values.get(Prefs.str(this, Prefs.DP_STATE));
            // Power first: a state change caused by the cut belongs in "Свет вернулся", not in a second alarm.
            if (reading.online != null)
                powerObserved(now, true, data.observedAt.values(), true, state == null ? "" : stateLabel(String.valueOf(state)));
            cloudEvents(data, now);
            if (state != null) stationState = String.valueOf(state);
            long at = data.receivedAt;
            double amps = data.number(current, Prefs.num(this, Prefs.CURRENT_SCALE), now);
            if (!Double.isFinite(amps) || amps < 0 || at <= lastGoodWall || at < lastCloudSample) {
                Long lastAt = data.observedAt.get(current);
                setStatus("Tuya · станция в сети · ток без изменений"
                        + (lastAt != null ? " с " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(lastAt)) : ""));
                return true;
            }
            telemetry = data;
            lastDps = data.json().toString();
            lastFrameAt = at;
            connected = true;
            setStatus(String.format(Locale.US, "Tuya · %.1f А · замер %s · только чтение", amps,
                    new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(at))));
            if (at > lastCloudSample) {
                lastCloudSample = at;
                double volts = data.number(Prefs.str(this, Prefs.DP_VOLTAGE), 10, now);
                History.sample(at, volts, amps);
                JSONObject fresh = new JSONObject();
                for (String dp : data.values.keySet()) if (data.fresh(dp, now)) fresh.put(dp, data.values.get(dp));
                History.recordTelemetry(at, fresh, "tuya-cloud");
                History.maintain(this, now);
                CurrentDrop.Event event = remoteDrop.measure(at, amps, Prefs.num(this, Prefs.THRESHOLD));
                if (event == CurrentDrop.Event.FIRST_LOW) {
                    cloudSchedule.confirm(SystemClock.elapsedRealtime());
                    info("Tuya · ток ниже порога, проверяю повторно", null);
                }
                if (event == CurrentDrop.Event.LOW_WITH_REPLIES)
                    alert("Tuya · ток ниже порога", "Два разных замера ниже порога после зарядки.", "Current dropped", fresh);
            }
            return true;
        } catch (Exception e) {
            if (alive()) setStatus("Tuya · " + (e instanceof CloudReader.Failure ? e.getMessage() : "ошибка чтения"));
            if (e instanceof CloudReader.Failure && e.getMessage().contains(String.valueOf(CloudReader.TRIAL_EXPIRED))) {
                SharedPreferences p = Prefs.get(this);
                long now = System.currentTimeMillis();
                if (now - p.getLong("cloud_expired_alert", 0) > 86400000L) {
                    p.edit().putLong("cloud_expired_alert", now).apply();
                    alert("Tuya: закончился пробный период облака", "Tuya отвечает кодом " + CloudReader.TRIAL_EXPIRED
                            + ". Слежение за светом через облако остановлено. Продлите пробный период IoT Core на platform.tuya.com.",
                            "Tuya cloud trial expired", new JSONObject());
                }
                setStatus("Tuya · закончился пробный период облака · свет не отслеживается");
            }
            return false;
        }
    }

    /** Ignore station reports older than this on first start, so an old fault does not alarm. */
    static final long CLOUD_EVENT_HORIZON = 6 * 3600000L;

    /**
     * At the LAN -> cloud switch, mark what the LAN already showed as seen, so the first cloud poll
     * does not alarm again about a state or fault the owner was already told about.
     */
    private void seedCloudEvents(TelemetrySnapshot lan) {
        SharedPreferences p = Prefs.get(this);
        String stateKey = Prefs.str(this, Prefs.DP_STATE), fault = Prefs.str(this, Prefs.DP_FAULT);
        SharedPreferences.Editor e = p.edit();
        if (lastGoodWall > 0) {
            e.putLong("cloud_state_" + stateKey, Math.max(p.getLong("cloud_state_" + stateKey, 0), lastGoodWall));
            e.putLong("cloud_fault_at", Math.max(p.getLong("cloud_fault_at", 0), lastGoodWall));
        }
        Object state = lan.values.get(stateKey), bits = lan.values.get(fault);
        if (state != null) { e.putString("cloud_state_val", String.valueOf(state)); stationState = String.valueOf(state); }
        if (bits != null) e.putString("cloud_fault_val", String.valueOf(bits));
        e.apply();
    }

    /**
     * State changes, the error state and faults from the cloud, judged by each report's own time (polls are
     * minutes apart) and alarmed only when the value changed, so an old report never alarms twice.
     */
    private void cloudEvents(TelemetrySnapshot data, long now) {
        SharedPreferences p = Prefs.get(this);
        String stateKey = Prefs.str(this, Prefs.DP_STATE);
        Long stateAt = data.observedAt.get(stateKey);
        long stateSeen = p.getLong("cloud_state_" + stateKey, 0);
        if (stateAt != null && stateAt > stateSeen) {
            String state = String.valueOf(data.values.get(stateKey)), before = p.getString("cloud_state_val", "");
            String label = stateLabel(state);
            String when = "Время статуса станции " + new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(new Date(stateAt));
            boolean recent = stateAt >= now - CLOUD_EVENT_HORIZON, changed = !state.equals(before);
            PowerWatch.Outage last = power == null || power.log.isEmpty() ? null : power.log.get(power.log.size() - 1);
            boolean afterCut = last != null && stateAt >= last.lostTo - PowerWatch.TUYA_OFFLINE_MAX
                    && stateAt <= last.backTo + 15 * 60000L;
            String errorState = Prefs.str(this, Prefs.STATE_ERROR);
            boolean error = recent && changed && (CloudReader.newProblem(data, stateKey, stateSeen, now - CLOUD_EVENT_HORIZON, "error")
                    || (!errorState.trim().isEmpty() && CloudReader.newProblem(data, stateKey, stateSeen, now - CLOUD_EVENT_HORIZON, errorState)));
            if (error) alert("Tuya · станция сообщила об ошибке", when, "Charger error", data.json());
            else if (recent && !afterCut && "charing".equals(before) && !"charing".equals(state)) {
                // The cloud current-drop check needs two fresh current samples, which a 10-minute poll rarely
                // gets; the state change is what shows that charging stopped.
                if ("connect".equals(state) || "wait_charing".equals(state) || "wait_rfid".equals(state))
                    alert("Tuya · зарядка остановилась", "Станция: " + label + ". " + when, "Charging stopped", data.json());
                else notice("Tuya · зарядка закончилась", "Станция: " + label + ". " + when);
            } else History.event(now, "info", "Tuya · " + label, when, "{}");
            p.edit().putLong("cloud_state_" + stateKey, stateAt).putString("cloud_state_val", state).apply();
        }
        String fault = Prefs.str(this, Prefs.DP_FAULT);
        Long faultAt = data.observedAt.get(fault);
        long faultSeen = p.getLong("cloud_fault_at", 0);
        if (faultAt != null && faultAt > faultSeen) {
            Object bits = data.values.get(fault);
            boolean changed = !String.valueOf(bits).equals(p.getString("cloud_fault_val", "0"));
            if (changed && CloudReader.newProblem(data, fault, faultSeen, now - CLOUD_EVENT_HORIZON, null)) {
                alert("Tuya · неисправность", (bits instanceof Number ? faultNames(((Number) bits).intValue()) : String.valueOf(bits))
                        + " · " + new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(new Date(faultAt)),
                        "Charger fault", data.json());
            }
            p.edit().putLong("cloud_fault_at", faultAt).putString("cloud_fault_val", String.valueOf(bits)).apply();
        }
    }

    private void savePower() {
        if (power == null) return;
        String json = power.save();
        if (json.isEmpty()) return;  // never overwrite the journal with nothing
        powerSavedAt = System.currentTimeMillis();
        Prefs.get(this).edit().putString(POWER_WATCH, json).apply();
    }

    static String stateLabel(String state) {
        return "charing".equals(state) ? "Зарядка" : "finish".equals(state) ? "Завершена"
                : "no_connet".equals(state) ? "Автомобиль отключён" : "connect".equals(state) ? "Автомобиль подключён"
                : "wait_charing".equals(state) ? "Ожидание зарядки" : "error".equals(state) ? "Ошибка" : state;
    }

    /**
     * True when the phone is on Wi-Fi and that network's gateway (the Huawei modem) answers on port 80.
     * A refused connection is an answer too. Hotspot interfaces are not a Wi-Fi network of the phone.
     */
    private boolean homeGatewayAnswers() {
        try {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                android.net.LinkProperties lp = cm.getLinkProperties(n);
                if (caps == null || lp == null || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) continue;
                for (android.net.RouteInfo r : lp.getRoutes()) {
                    if (!r.isDefaultRoute() || r.getGateway() == null || !(r.getGateway() instanceof java.net.Inet4Address)) continue;
                    try (java.net.Socket socket = n.getSocketFactory().createSocket()) {
                        socket.connect(new java.net.InetSocketAddress(r.getGateway(), 80), 1500);
                        return true;
                    } catch (java.net.ConnectException refused) {
                        return true;
                    } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Feed the power-outage tracker and tell the owner when the power goes off or comes back. */
    private PowerWatch.Event powerObserved(long now, boolean online, Collection<Long> reports, boolean fromCloud, String afterBoot) {
        if (power == null) return PowerWatch.Event.NONE;
        boolean charging = "charing".equals(stationState);
        PowerWatch.Event e = power.update(now, online, reports, fromCloud);
        if (e == PowerWatch.Event.NONE || e == PowerWatch.Event.SUSPECT) {
            if (fromCloud || now - powerSavedAt >= 60000) savePower();
            return e;
        }
        if (e == PowerWatch.Event.BACK && cloud != null) {
            PowerWatch.Outage o = power.log.get(power.log.size() - 1);
            try {
                power.refine(o, cloud.powerLog(Math.max(o.lostFrom, o.lostTo - 6 * 3600000L) - 60000, now));
            } catch (Exception ignored) { } // the log is a refinement only
        }
        savePower();
        powerMessage = true;
        try {
        if (e == PowerWatch.Event.LOST) {
            String text = power.lostText(now);
            if (charging) alert("Нет света · зарядка прервана", text, "Power lost", new JSONObject());
            else notice("Нет света", text);
            stationState = "";  // the station is down: it is not charging any more
        } else {
            String text = power.backText(now);
            if (!afterBoot.isEmpty()) text += " Станция сейчас: " + afterBoot + ".";
            notice("Свет вернулся", text);
        }
        } finally { powerMessage = false; }
        return e;
    }

    /** True while the power-cut tracker reports "Нет света" or "Свет вернулся". */
    private boolean powerMessage;

    /**
     * Away from home (cloud mode) the owner wants to hear only that the power went off or came back.
     * Everything else goes to the journal and the status line, without a notification, sound or Telegram.
     */
    private boolean journalOnly(String kind, String title, String text, String evidence) {
        if (!remote || powerMessage) return false;
        Log.i(TAG, "JOURNAL " + title + " | " + text);
        lastEvent = time() + "  " + title;
        History.event(System.currentTimeMillis(), kind, title, text == null ? "" : text, evidence);
        return true;
    }

    /** A quiet notification with text, in the journal and in Telegram, without sound. */
    private void notice(String title, String text) {
        if (journalOnly("info", title, text, "{}")) return;
        Log.i(TAG, "NOTICE " + title + " | " + text);
        lastEvent = time() + "  " + title;
        History.event(System.currentTimeMillis(), "info", title, text, "{}");
        Notification n = new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build();
        getSystemService(NotificationManager.class).notify(alertId++, n);
        Telegram.send(this, title + "\n" + text);
    }

    private synchronized boolean handleStatus(String json) throws Exception {
        JSONObject o;
        try { o = new JSONObject(json); } catch (org.json.JSONException ignored) { return false; }
        JSONObject d = o.optJSONObject("dps");
        if (d == null && o.optJSONObject("data") != null) d = o.getJSONObject("data").optJSONObject("dps");
        if (d == null || d.length() == 0 || !alive()) return false;
        long tNow = System.currentTimeMillis();
        History.raw(tNow, json);
        lastStationFrame = d;
        Iterator<String> it = d.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object nv = d.get(k), ov = dps.get(k);
            // Log every change of the "slow" data points (state, faults, settings...) so a failure can be explained later.
            if (ov != null && !ov.equals(nv) && !VOLATILE.contains("," + k + ",")) {
                History.change(tNow, k, String.valueOf(ov), String.valueOf(nv));
            }
            dps.put(k, nv); observedAt.put(k, tNow);
        }
        telemetry = new TelemetrySnapshot(tNow, dps, observedAt);
        lastDps = telemetry.json().toString(); lastFrameAt = tNow; connected = true;
        offlineAfterLow = false;
        checkVerification(SystemClock.elapsedRealtime());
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
        String stateNow = telemetry.fresh(dpState, tNow) ? String.valueOf(dps.get(dpState)) : "";

        double volts = telemetry.number(dpV, 10, tNow), amps = telemetry.number(dpCur, scale, tNow);
        double kwh = telemetry.number("112", 10, tNow), tempC = telemetry.number("110", 10, tNow);
        String dpFault = Prefs.str(this, Prefs.DP_FAULT).trim();

        if (d.has(dpV) || d.has(dpCur)) History.sample(tNow, d.has(dpV) ? volts : Double.NaN, d.has(dpCur) ? amps : Double.NaN);
        if (d.has(dpV) && Double.isFinite(volts)) constantPower.voltage(SystemClock.elapsedRealtime(), volts);
        History.recordTelemetry(tNow, d, "station");
        long prior = lastGoodWall == 0 && restoredSession ? sObservedTo : lastGoodWall;
        if (prior > 0 && tNow - prior >= OFFLINE_MS) {
            History.gap(prior, tNow, restoredSession && lastGoodWall == 0
                    ? "Мониторинг возобновлён после перезапуска" : "Станция не передавала данные");
            if (sT0 != 0) { sGapMs += tNow - prior; sessionHadGap = true; }
        }
        lastGoodWall = tNow;
        if (sT0 != 0 && !stateNow.isEmpty()) {
            // A lower meter after a blind interval cannot prove continuity with the previous plug.
            if (sessionHadGap && d.has("112") && Double.isFinite(kwh) && Double.isFinite(sLastKwh)
                    && kwh < sLastKwh && !"no_connet".equals(stateNow) && !STATE_FINISH.equals(stateNow)) {
                endSession("Счётчик изменился вне наблюдения; окончание неизвестно", false);
            } else sObservedTo = tNow;
        }
        History.maintain(this, tNow);

        if ("no_connet".equals(stateNow)) {
            if (sT0 != 0) {
                endSession("Станция сообщила: автомобиль отключён", true);
                info("Станция сообщила: автомобиль отключён", null);
            }
            plugAt = 0; seenUnplugged = true;
        } else if (!stateNow.isEmpty() && plugAt == 0 && seenUnplugged) { plugAt = tNow; seenUnplugged = false; }
        if (!Double.isFinite(amps) && sT0 != 0 && d.has(dpState) && STATE_FINISH.equals(stateNow)) {
            endSession("Завершена станцией", false);
            info("Зарядка завершена по статусу станции", "Charge complete");
        }
        StringBuilder st = new StringBuilder();
        if (!Double.isNaN(amps)) {
            boolean charging = amps >= thr; double kw = telemetry.number("109", 10, tNow);
            if (charging) {
                if (sT0 == 0) {
                    startSession(tNow, ctimeMs(dps.get("120")), kwh, volts, kw);
                    if (haveCurrent && !wasCharging) info("Зарядка началась", "Charge started");
                }
                if (d.has(dpCur)) {
                    currentDrop.measure(SystemClock.elapsedRealtime(), amps, thr);
                    flowingSample = incidentSample(tNow, amps, volts, stateNow, dpFault, d);
                    firstLowSample = null;
                    if (sessionPaused) { info("Зарядка возобновилась", "Charge started"); sessionPaused = false; }
                }
                if (d.has(dpCur) || d.has("112")) trackSession(tNow, volts, amps, d.has("112") ? kwh : Double.NaN, kw);
            } else if (sT0 != 0) {
                if (d.has("112")) trackSession(tNow, volts, amps, kwh, kw);
                if (confirmedStopAt > 0 && tNow - confirmedStopAt < 60000) {
                    endSession(confirmedStopReason, true); confirmedStopAt = 0;
                } else if (STATE_FINISH.equalsIgnoreCase(stateNow)) {
                    endSession("Завершена станцией", !sessionHadGap && !restoredSession); info("Зарядка завершена", "Charge complete");
                } else if (d.has(dpCur)) {
                    CurrentDrop.Event event = currentDrop.measure(SystemClock.elapsedRealtime(), amps, thr);
                    if (event == CurrentDrop.Event.FIRST_LOW)
                        firstLowSample = incidentSample(tNow, amps, volts, stateNow, dpFault, d);
                    else if (event == CurrentDrop.Event.LOW_WITH_REPLIES) {
                        if (!sessionPaused) sInterruptions++;
                        sessionPaused = true;
                        JSONObject sample = incidentSample(tNow, amps, volts, stateNow, dpFault, d);
                        alert("Ток упал, станция отвечает",
                                String.format(Locale.US, "Повторный замер: %.1f А, порог %.1f А. Связь есть. %s",
                                        amps, thr, onlineInterruptionHint(sample)), "Charging paused. Charger is online",
                                incidentSnapshot("low_online", sample));
                        checkpoint();
                    }
                }
            }
            wasCharging = charging; haveCurrent = true;
            st.append(String.format(Locale.US, "Ток %.1f A — %s", amps, charging ? "заряжается" : "нет потока энергии"));
        } else st.append("Связь есть; ожидаются свежие показания тока");
        if (!Double.isNaN(volts)) st.append(String.format(Locale.US, " · %.0f В", volts));
        if (!stateNow.isEmpty()) {
            st.append(" · статус: ").append(stateNow);
            boolean isErr = !errVal.isEmpty() && errVal.equalsIgnoreCase(stateNow);
            if (isErr && !errorActive) alert("⚠ Ошибка зарядки", "Зарядка сообщает статус: " + stateNow, "Charger error");
            errorActive = isErr;
        }
        if (!dpFault.isEmpty() && telemetry.fresh(dpFault, tNow)) {
            int bits = (int) dbl(dps.get(dpFault), 0);
            if (bits != 0 && bits != faultBits) {
                alert("⚠ Неисправность зарядки", "Коды: " + faultNames(bits), "Charger fault");
            }
            faultBits = bits;
            if (bits != 0) st.append(" · НЕИСПРАВНОСТЬ: ").append(faultNames(bits));
        }

        if (sT0 != 0 && tNow - sCheckpointAt >= 5000) checkpoint();
        checkWarnings(tNow, volts, tempC, stateNow);
        runAutomations(tNow, volts, amps, sT0 == 0 || !liveEnergyKnown ? Double.NaN : sKwh);
        setStatus(st.toString()); return true;
    }

    private JSONObject incidentSample(long at, double amps, double volts, String state, String faultDp, JSONObject frame) throws Exception {
        JSONObject sample = new JSONObject().put("at", at).put("amps", amps).put("frame", frame);
        if (Double.isFinite(volts)) sample.put("volts", volts);
        if (!state.isEmpty()) sample.put("state", state);
        double fault = telemetry.number(faultDp, 1, at);
        if (Double.isFinite(fault)) sample.put("fault", (int) fault);
        return sample;
    }

    private JSONObject incidentSnapshot(String type, JSONObject repeated) {
        JSONObject snapshot = telemetry.json();
        JSONObject evidence = new JSONObject();
        try {
            evidence.put("type", type).put("lastReplyAt", lastFrameAt);
            evidence.put("priorFlow", flowingSample).put("firstLow", firstLowSample);
            evidence.put("repeatedLow", repeated).put("lastFrame", lastStationFrame);
            snapshot.put("_incident", evidence);
        } catch (org.json.JSONException e) { Log.w(TAG, "Could not add incident evidence", e); }
        return snapshot;
    }

    private String onlineInterruptionHint(JSONObject sample) {
        int fault = sample.optInt("fault");
        if (fault != 0) return "Станция сообщила о неисправности: " + faultNames(fault) + ".";
        String state = sample.optString("state");
        if ("error".equals(state) || state.equals(Prefs.str(this, Prefs.STATE_ERROR))) return "Станция сообщила статус ошибки.";
        if ("wait_rfid".equals(state)) return "Станция ожидает карту RFID.";
        if ("connect".equals(state) || "wait_charing".equals(state))
            return "Станция видит подключённый автомобиль и сообщает ожидание; возможна пауза со стороны машины. Причина не установлена.";
        return "Причина остановки по этому ответу не установлена.";
    }

    private void reportLinkLost(long lastReplyTick) {
        boolean afterLow = currentDrop.linkLost(lastReplyTick) == CurrentDrop.Event.LINK_AFTER_LOW && firstLowSample != null;
        offlineAfterLow = afterLow;
        if (afterLow) {
            if (sT0 != 0 && !sessionPaused) sInterruptions++;
            if (sT0 != 0) sessionPaused = true;
            alert("Станция не отвечает после падения тока",
                    String.format(Locale.US, "Замерен ток %.1f А, затем более 20 секунд без ответа. "
                            + "Потеря питания станции и потеря Wi-Fi по этим данным неразличимы.", firstLowSample.optDouble("amps")),
                    "Current dropped, then charger lost connection", incidentSnapshot("link_after_low", null));
            checkpoint();
        } else {
            firstLowSample = null;
            alert("Станция не отвечает", "Более 20 секунд без телеметрии. Во время разрыва ток неизвестен. "
                    + "Причина потери связи не установлена.", "Lost connection to the charger", incidentSnapshot("link_lost", null));
        }
        flowingSample = firstLowSample = null;
    }

    // ------------------------------------------------------------------ sessions

    /** How this session began, judged from what the app saw and sent just before. */
    private String guessSource(long now) {
        if (!haveCurrent) return "зарядка уже шла при начале наблюдения";
        if (lastStartCmd != null && now - lastStartCmdAt < 120000) return lastStartCmd;
        return "причина начала не установлена";
    }

    private void startSession(long now, long timer, double kwh, double volts, double kw) {
        sessionId = UUID.randomUUID().toString();
        SharedPreferences prefs = Prefs.get(this);
        long entered = prefs.getLong(Prefs.CAR_ENTERED, 0);
        if (Prefs.flag(this, Prefs.CAR_CONFIRMED) && prefs.getString(Prefs.CAR_SESSION, "").isEmpty()
                && entered > 0 && now >= entered && now - entered < 86400000L) {
            prefs.edit().putString(Prefs.CAR_SESSION, sessionId).apply();
        }
        sStartKnown = haveCurrent && !wasCharging && timer <= 15000;
        sT0 = timer > 0 && timer < 86400000L ? now - timer : now;
        sObservedFrom = sObservedTo = now;
        sGapMs = 0;
        sInterruptions = 0;
        dailyEnergy = new JSONObject();
        sPlug = plugAt;
        sSource = guessSource(now);
        sMinV = Double.POSITIVE_INFINITY; sMaxV = 0; sMaxA = 0; sSumA = 0; sN = 0;
        sPeakKw = Double.isFinite(kw) ? kw : 0;
        sKwh = sUnknown = Double.isFinite(kwh) && kwh >= 0 ? kwh : 0;
        sKwhDay = sKwhNight = sCostKnown = 0;
        sLastKwh = kwh;
        sEnergyAt = Double.isFinite(kwh) ? now : 0;
        sLastPrice = Tariff.priceAt(this, now);
        sStartV = sEndV = Double.isFinite(volts) && volts > 50 ? volts : 0;
        sessionPaused = sessionHadGap = restoredSession = limitDone = false;
        publishSession();
        checkpoint();
    }

    private void trackSession(long now, double volts, double amps, double kwh, double kw) {
        if (Double.isFinite(volts) && volts > 50) {
            sMinV = Math.min(sMinV, volts);
            sMaxV = Math.max(sMaxV, volts);
            sEndV = volts;
        }
        if (Double.isFinite(amps) && amps >= Prefs.num(this, Prefs.THRESHOLD)) {
            sMaxA = Math.max(sMaxA, amps); sSumA += amps; sN++;
        }
        if (Double.isFinite(kw)) sPeakKw = Math.max(sPeakKw, kw);
        if (Double.isFinite(kwh) && kwh >= 0 && now > sEnergyAt) {
            double delta = Double.isFinite(sLastKwh) ? ChargeLogic.energyDelta(sLastKwh, kwh) : kwh;
            boolean night = Tariff.nightAt(this, now);
            double price = Tariff.priceAt(this, now);
            boolean known = ChargeLogic.canPriceInterval(sEnergyAt, now, sessionHadGap, kwh < sLastKwh,
                    Tariff.nightAt(this, sEnergyAt), night, sLastPrice, price);
            if (known) {
                if (night) sKwhNight += delta; else sKwhDay += delta;
                sCostKnown += delta * price;
            } else sUnknown += delta;
            if (Double.isFinite(sLastKwh) && kwh < sLastKwh) {
                info("Счётчик энергии станции сбросился; начат новый участок учёта", null);
            }
            if (delta > 0 && sEnergyAt > 0 && now - sEnergyAt < OFFLINE_MS && !sessionHadGap && kwh >= sLastKwh) {
                java.time.LocalDate previous = java.time.Instant.ofEpochMilli(sEnergyAt).atZone(Tariff.zone(this)).toLocalDate();
                java.time.LocalDate current = java.time.Instant.ofEpochMilli(now).atZone(Tariff.zone(this)).toLocalDate();
                if (previous.equals(current)) addDailyEnergy(current.toString(), delta, known ? delta * price : 0);
            }
            sKwh += delta;
            sLastKwh = kwh;
            sEnergyAt = now;
            sLastPrice = price;
            sessionHadGap = false;
        }
        sObservedTo = now;
        publishSession();
    }

    private void addDailyEnergy(String day, double amount, double cost) {
        try {
            JSONObject current = dailyEnergy.optJSONObject(day);
            if (current == null) current = new JSONObject();
            current.put("kwh", current.optDouble("kwh", 0) + amount);
            current.put("cost", current.optDouble("cost", 0) + cost);
            dailyEnergy.put(day, current);
        } catch (org.json.JSONException e) { Log.e(TAG, "Cannot record daily charge total", e); }
    }

    private void publishSession() {
        liveKwhTotal = sKwh; liveKwhDay = sKwhDay; liveKwhNight = sKwhNight;
        liveKwhUnknown = sUnknown; liveCostKnown = sCostKnown; liveSource = sSource;
        liveSessionId = sT0 == 0 ? "" : sessionId;
        liveEnergyKnown = sT0 != 0 && Double.isFinite(sLastKwh);
    }

    private synchronized void checkpoint() {
        if (sT0 == 0) return;
        try {
            JSONObject o = new JSONObject().put("id", sessionId).put("device", Prefs.str(this, Prefs.DEV_ID))
                    .put("t0", sT0).put("plug", sPlug).put("from", sObservedFrom).put("to", sObservedTo)
                    .put("gap", sGapMs).put("interruptions", sInterruptions).put("daily", dailyEnergy).put("energyAt", sEnergyAt).put("source", sSource)
                    .put("startKnown", sStartKnown).put("paused", sessionPaused).put("limitDone", limitDone)
                    .put("kwh", sKwh).put("day", sKwhDay).put("night", sKwhNight).put("unknown", sUnknown)
                    .put("cost", sCostKnown).put("startV", sStartV).put("endV", sEndV).put("maxV", sMaxV)
                    .put("sumA", sSumA).put("maxA", sMaxA).put("n", sN).put("peak", sPeakKw);
            if (Double.isFinite(sLastKwh)) o.put("meter", sLastKwh);
            if (Double.isFinite(sLastPrice)) o.put("price", sLastPrice);
            if (Double.isFinite(sMinV)) o.put("minV", sMinV);
            History.checkpointActive(o);
            sCheckpointAt = System.currentTimeMillis();
        } catch (org.json.JSONException e) { Log.e(TAG, "Cannot encode session checkpoint", e); }
    }

    private synchronized void restoreSession() {
        if (!alive()) return;
        JSONObject o = History.loadActive();
        if (o == null || o.optLong("t0") <= 0) return;
        sessionId = o.optString("id", UUID.randomUUID().toString());
        sT0 = o.optLong("t0"); sPlug = o.optLong("plug");
        sObservedFrom = o.optLong("from"); sObservedTo = o.optLong("to");
        sGapMs = o.optLong("gap"); sInterruptions = o.optInt("interruptions");
        dailyEnergy = o.optJSONObject("daily") == null ? new JSONObject() : o.optJSONObject("daily");
        sEnergyAt = o.optLong("energyAt");
        sSource = o.optString("source"); sStartKnown = o.optBoolean("startKnown");
        sLastKwh = o.optDouble("meter"); sLastPrice = o.optDouble("price");
        sKwh = o.optDouble("kwh", 0); sKwhDay = o.optDouble("day", 0); sKwhNight = o.optDouble("night", 0);
        sUnknown = o.optDouble("unknown", 0); sCostKnown = o.optDouble("cost", 0);
        sStartV = o.optDouble("startV", 0); sEndV = o.optDouble("endV", 0);
        sMinV = o.optDouble("minV", Double.POSITIVE_INFINITY); sMaxV = o.optDouble("maxV", 0);
        sSumA = o.optDouble("sumA", 0); sMaxA = o.optDouble("maxA", 0);
        sN = o.optInt("n"); sPeakKw = o.optDouble("peak", 0);
        sessionPaused = o.optBoolean("paused"); limitDone = o.optBoolean("limitDone");
        restoredSession = sessionHadGap = true;
        if (!Prefs.str(this, Prefs.DEV_ID).equals(o.optString("device"))) {
            endSession("Изменилась станция; окончание неизвестно", false);
        } else {
            plugAt = sPlug;
            publishSession();
            Log.i(TAG, "Restored active charging session");
        }
    }

    private void endSession(String reason, boolean endKnown) {
        if (sT0 == 0) return;
        History.Session session = new History.Session();
        session.id = sessionId; session.plugAt = sPlug;
        session.t0 = sT0; session.t1 = Math.max(sT0, endKnown ? System.currentTimeMillis() : sObservedTo);
        session.observedFrom = sObservedFrom; session.observedTo = sObservedTo; session.gapMs = sGapMs;
        session.startKnown = sStartKnown; session.endKnown = endKnown;
        session.kwh = sKwh; session.kwhDay = sKwhDay; session.kwhNight = sKwhNight;
        session.kwhUnknown = sUnknown; session.costKnown = sCostKnown;
        session.interruptions = sInterruptions; session.daily = dailyEnergy;
        session.minV = Double.isFinite(sMinV) ? sMinV : 0; session.maxV = sMaxV;
        session.maxA = sMaxA; session.avgA = sN > 0 ? sSumA / sN : 0;
        session.peakKw = sPeakKw; session.startV = sStartV; session.endV = sEndV;
        session.setA = Math.max(0, currentSetpoint());
        session.pDay = Tariff.dayPrice(this); session.pNight = Tariff.nightPrice(this);
        session.source = sSource; session.reason = reason;
        History.addSession(session);
        currentDrop.clear();
        flowingSample = firstLowSample = null;
        sT0 = 0;
        departureWarned = false;
        sKwh = sKwhDay = sKwhNight = sUnknown = sCostKnown = 0;
        sSource = "";
        publishSession();
        sagActive = false;
        sagSince = okSince = 0;
        sessionPaused = sessionHadGap = restoredSession = limitDone = false;
    }

    // ------------------------------------------------------------------ warnings (voltage, temperature, plugged but idle)

    private void checkWarnings(long now, double volts, double tempC, String state) {
        if (!Double.isNaN(volts) && volts > 50) {
            // Low voltage is routine on this line (owner decision 2026-11-30): no alert.
            double hi = Prefs.num(this, Prefs.HIGH_V);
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
        boolean idlePlugged = ("connect".equals(state) || "wait_charing".equals(state))
                && !Prefs.flag(this, Prefs.MANUAL_HOLD) && !plannedWait(now);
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
        double amps = telemetry.number(String.valueOf(spec[0]), 1, System.currentTimeMillis());
        return Double.isFinite(amps) ? (int) amps : -1;
    }

    private boolean hasPendingOperation() {
        if (!verifying.isEmpty()) return true;
        return !cmdQueue.isEmpty();
    }

    private void runAutomations(long now, double volts, double amps, double kwh) {
        stopDue = false;
        double threshold = Prefs.num(this, Prefs.THRESHOLD);
        boolean charging = Double.isFinite(amps) && amps >= threshold;
        if (manualCurrentChanged) {
            manualCurrentChanged = false;
            sagCommandId = "";
            sagActive = false;
            sagRestoreA = 0;
            sagSince = okSince = 0;
        }
        checkDeparture(now, kwh, charging);
        if (observationOnly || !charging || SystemClock.elapsedRealtime() < manualPriorityUntil) {
            sagSince = okSince = 0;
            return;
        }

        double limit = Prefs.num(this, Prefs.AUTO_KWH);
        double target = Prefs.num(this, Prefs.TARGET_PCT);
        boolean energyReached = Double.isFinite(kwh) && limit > 0 && kwh >= limit;
        boolean targetReached = Prefs.flag(this, Prefs.AUTO_PCT) && target > 0 && target <= 100
                && estimatePercent(this, kwh) >= target;
        if (energyReached || targetReached) {
            stopDue = true;
            if (!limitDone && !hasPendingOperation() && SystemClock.elapsedRealtime() - automationAttemptAt > VERIFY_MS) {
                automationAttemptAt = SystemClock.elapsedRealtime();
                String label = energyReached ? "Остановка по лимиту энергии" : "Остановка по оценке заряда";
                String error = enqueue(this, label, "124", "CloseCharging", true);
                if (error != null) {
                    info(label + " недоступна: " + error, null);
                    limitDone = true; // advise once for this session; restart requires explicit user action
                }
            }
            return;
        }

        // While «Постоянная мощность» is on the sag protection stands aside completely (owner 19.12: it must not fight the mode).
        if (!Prefs.flag(this, Prefs.AUTO_SAG) || Prefs.flag(this, Prefs.CP_ON) || !Double.isFinite(volts) || volts <= 50 || faultBits != 0 || errorActive) {
            sagSince = okSince = 0;
            if (!Prefs.flag(this, Prefs.AUTO_SAG) || Prefs.flag(this, Prefs.CP_ON)) sagActive = false;
            return;
        }
        double low = Prefs.num(this, Prefs.SAG_V);
        int reduced = (int) Prefs.num(this, Prefs.SAG_A);
        int set = currentSetpoint();
        if (sagActive && set != sagAppliedA) {
            // A lower setting from another controller or the user wins.
            sagActive = false; sagSince = okSince = 0;
        }
        if (!sagActive) {
            if (volts >= low || set <= reduced) { sagSince = 0; return; }
            if (sagSince == 0) sagSince = now;
            if (now - sagSince >= 10000 && !hasPendingOperation() && sagCommandId.isEmpty()) {
                sagRestoreA = set; sagAppliedA = reduced;
                requestSag(reduced, false);
                sagSince = now;
            }
        } else {
            if (volts <= low + 8) { okSince = 0; return; }
            if (okSince == 0) okSince = now;
            if (now - okSince >= 60000 && !hasPendingOperation() && sagCommandId.isEmpty()) {
                requestSag(sagRestoreA, true);
                okSince = now;
            }
        }
    }

    private void requestSag(int amps, boolean restore) {
        int[] spec = currentSpec();
        if (spec == null) return;
        String label = restore ? "Восстановление тока после просадки" : "Снижение тока при просадке";
        String error = enqueue(this, label, String.valueOf(spec[0]), amps, true);
        if (error != null) { info(label + ": " + error, null); return; }
        CommandResult queued = lastCommand;
        if (queued != null && queued.label.equals(label)) sagCommandId = queued.id;
        restoringSag = restore;
    }

    /**
     * «Постоянная мощность» (ConstantPower; owner, 18.12.2026): one decision per pass of the worker loop. A step goes
     * through enqueue() and validate() like the sag protection's, over the LAN only; it yields to that protection, to
     * any manual command and to the limit stop. Nothing here may stop the worker.
     */
    private void constantPowerTick() {
        try {
            long wall = System.currentTimeMillis(), tick = SystemClock.elapsedRealtime();
            ConstantPower.Input in = new ConstantPower.Input();
            in.on = Prefs.flag(this, Prefs.CP_ON);
            in.targetKw = Prefs.num(this, Prefs.CP_KW);
            in.paused = Prefs.flag(this, Prefs.CP_PAUSED);
            if (Prefs.get(this).contains(Prefs.MAX_AMPS) && Prefs.num(this, Prefs.MAX_AMPS) > 0)
                in.lineLimit = Prefs.num(this, Prefs.MAX_AMPS);
            in.remote = remote;
            in.observeOnly = observationOnly;
            in.control = running && connected && !remote && "3.3".equals(protocol);
            int[] spec = currentSpec();
            TelemetrySnapshot t = telemetry;
            String dpV = Prefs.str(this, Prefs.DP_VOLTAGE).trim(), dpCur = Prefs.str(this, Prefs.DP_CURRENT).trim(),
                    dpState = Prefs.str(this, Prefs.DP_STATE).trim();
            if (spec != null) {
                String dpSet = String.valueOf(spec[0]);
                in.min = spec[1]; in.max = spec[2];
                in.fresh = t.isFresh(wall) && t.fresh(dpV, wall) && t.fresh(dpCur, wall) && t.fresh(dpState, wall)
                        && t.fresh("113", wall) && t.fresh(dpSet, wall);
                double set = t.number(dpSet, 1, wall);
                if (Double.isFinite(set) && set == Math.floor(set)) in.set = (int) set;
            }
            in.amps = t.number(dpCur, Prefs.num(this, Prefs.CURRENT_SCALE), wall);
            in.readVolts = t.number(dpV, 10, wall);
            if (taper.feed(tick, in.amps, in.set, in.fresh && "charing".equals(String.valueOf(t.values.get(dpState)))
                    && in.amps >= Prefs.num(this, Prefs.THRESHOLD)))
                info("Машина почти заряжена: ток плавно снижается, сейчас " + ConstantPower.one(in.amps) + " А", "Battery almost full");
            in.taper = taper.on();
            in.charging = "charing".equals(String.valueOf(t.values.get(dpState))) && in.amps >= Prefs.num(this, Prefs.THRESHOLD);
            in.limitReached = stopDue;
            in.fault = faultBits != 0 || errorActive;
            // Counting or dropping (sagSince), holding or restoring (sagActive). Not sagCommandId: a queued sag command that a
            // manual start or stop removed never gets a result, and its id would hold this mode for good.
            in.sag = false;   // the sag protection is off while this mode is on (owner 19.12)
            in.sagV = Prefs.num(this, Prefs.SAG_V);
            in.busy = hasPendingOperation() || tick < manualPriorityUntil;
            in.schedule = scheduleNear(wall);
            ConstantPower.Decision d = constantPower.decide(tick, in);
            cpVolts = constantPower.volts();
            logCarJump(wall, in);
            cpLevel = d.level;
            cpLine = d.text;
            if (d.amps < 0 || spec == null) return;
            String label = "Постоянная мощность: " + d.amps + " А";
            String error = enqueue(this, label, String.valueOf(spec[0]), d.amps, true);
            if (error != null) {
                constantPower.failed(tick, d.amps);
                note(label + " · не отправлена: " + error);
                return;
            }
            constantPower.sent(tick);
            CommandResult queued = lastCommand;
            if (queued != null && label.equals(queued.label)) { cpCommandId = queued.id; cpCommandAmps = d.amps; }
        } catch (RuntimeException e) {
            Log.w(TAG, "constant power", e);
        }
    }

    /**
     * A scheduled start or stop falls in this minute or the next. scheduleTick() skips its minute when any command is
     * in flight, so «Постоянная мощность» keeps the queue free around it.
     */
    /**
     * The car cuts its own current (to ~14 A on a sag) or lets go of that limit with the setpoint unchanged: one History
     * event with the voltage before the charge, the voltage now and the sag between them (owner 18.12: find the car's delta).
     */
    private void logCarJump(long wall, ConstantPower.Input in) {
        double v = telemetry.number(Prefs.str(this, Prefs.DP_VOLTAGE).trim(), 10, wall);
        if (!in.fresh || !Double.isFinite(in.amps)) return;
        if (!(in.amps >= 1)) { if (v > 50) carIdleVolts = v; carLastAmps = in.amps; carLastSet = in.set; return; }
        double was = carLastAmps;
        boolean sameSet = in.set == carLastSet;
        carLastAmps = in.amps; carLastSet = in.set;
        if (!sameSet || !Double.isFinite(was) || was < 1 || Math.abs(in.amps - was) < 3) return;
        boolean cut = in.amps < was;
        String sag = Double.isFinite(carIdleVolts) && v > 50 ? ", до зарядки " + Math.round(carIdleVolts) + " В, просадка " + Math.round(carIdleVolts - v) + " В" : "";
        String text = (cut ? "Машина снизила ток " : "Машина сняла ограничение: ток ") + ConstantPower.one(was) + " → " + ConstantPower.one(in.amps)
                + " А при установке " + in.set + " А; сеть " + (v > 50 ? Math.round(v) + " В" : "—") + sag;
        Log.i(TAG, "CAR " + text);
        History.event(wall, "info", text, "", "{}");
    }

    private boolean scheduleNear(long now) {
        if (!Prefs.flag(this, Prefs.SCHED_ON)) return false;
        java.time.ZonedDateTime t = java.time.Instant.ofEpochMilli(now).atZone(Tariff.zone(this));
        int minute = t.getHour() * 60 + t.getMinute();
        int start = ChargeLogic.minutes(Prefs.str(this, Prefs.SCHED_START)), stop = ChargeLogic.minutes(Prefs.str(this, Prefs.SCHED_STOP));
        return start >= 0 && (start - minute + 1440) % 1440 <= 1 || stop >= 0 && (stop - minute + 1440) % 1440 <= 1;
    }

    private boolean plannedWait(long now) {
        if (!Prefs.flag(this, Prefs.SCHED_ON)) return false;
        java.time.ZonedDateTime t = java.time.Instant.ofEpochMilli(now).atZone(Tariff.zone(this));
        return !ChargeLogic.inWindow(t.getHour() * 60 + t.getMinute(),
                ChargeLogic.minutes(Prefs.str(this, Prefs.SCHED_START)), ChargeLogic.minutes(Prefs.str(this, Prefs.SCHED_STOP)));
    }

    private void scheduleTick(long now) {
        if (alive()) constantPowerTick();
        if (!alive() || observationOnly) return;
        long minute = now / 60000;
        if (lastScheduleTick == minute) return;
        SharedPreferences prefs = Prefs.get(this);
        long previous = prefs.getLong("schedule_observed_minute", minute);
        long from = previous > minute ? minute : Math.max(previous + 1, minute - 1440);
        lastScheduleTick = minute;
        prefs.edit().putLong("schedule_observed_minute", minute).apply();
        if (!Prefs.flag(this, Prefs.SCHED_ON)) return;
        int start = ChargeLogic.minutes(Prefs.str(this, Prefs.SCHED_START));
        int stop = ChargeLogic.minutes(Prefs.str(this, Prefs.SCHED_STOP));
        if (start < 0 || stop < 0 || start == stop) return;
        for (long slot = from; slot <= minute; slot++) {
            java.time.ZonedDateTime t = java.time.Instant.ofEpochMilli(slot * 60000).atZone(Tariff.zone(this));
            int m = t.getHour() * 60 + t.getMinute();
            if (m != start && m != stop) continue;
            boolean open = m == start;
            String key = open ? "schedule_last_start" : "schedule_last_stop";
            String day = t.toLocalDate().toString();
            if (day.equals(prefs.getString(key, ""))) continue; // also handles repeated local hour at DST
            prefs.edit().putString(key, day).apply();
            String label = open ? "Расписание: запуск" : "Расписание: остановка";
            if (remote || slot < minute || !connected || !telemetry.isFresh(now)) {
                info(label + " пропущен — мониторинг или связь были недоступны", null);
                continue;
            }
            double amps = telemetry.number(Prefs.str(this, Prefs.DP_CURRENT), Prefs.num(this, Prefs.CURRENT_SCALE), now);
            if (!Double.isFinite(amps)) { info(label + " пропущен: нет свежего тока", null); continue; }
            boolean charging = amps >= Prefs.num(this, Prefs.THRESHOLD);
            if ((open && charging) || (!open && !charging)) continue;
            String error = hasPendingOperation() || SystemClock.elapsedRealtime() < manualPriorityUntil
                    ? "ожидается предыдущая команда" : enqueue(this, label, "124", open ? "OpenCharging" : "CloseCharging", true);
            if (error != null) info(label + " пропущен: " + error, null);
        }
    }

    static long nextDeparture(Context c, long now) {
        int minutes = ChargeLogic.minutes(Prefs.str(c, Prefs.DEPARTURE).trim());
        if (minutes < 0) return 0;
        java.time.ZonedDateTime t = java.time.Instant.ofEpochMilli(now).atZone(Tariff.zone(c));
        java.time.ZonedDateTime departure = t.toLocalDate().atTime(minutes / 60, minutes % 60).atZone(t.getZone());
        if (!departure.isAfter(t)) departure = departure.plusDays(1);
        return departure.toInstant().toEpochMilli();
    }

    static double hoursToTarget(Context c, double energy, double power) {
        double soc = estimatePercent(c, energy);
        double target = Prefs.num(c, Prefs.TARGET_PCT);
        if (!Double.isFinite(soc) || target <= 0 || target > 100 || !(power > .2)) return Double.NaN;
        return Math.max(0, target - soc) * Prefs.num(c, Prefs.CAR_KWH) / Prefs.num(c, Prefs.EFF) / power;
    }

    private void checkDeparture(long now, double energy, boolean charging) {
        long departure = nextDeparture(this, now);
        double hours = hoursToTarget(this, energy, telemetry.number("109", 10, now));
        if (!charging || departure == 0 || !Double.isFinite(hours)) return;
        boolean late = hours * 3600000 > departure - now;
        if (late && !departureWarned) {
            departureWarned = true;
            info("При текущей мощности цель к выезду может быть не достигнута", "Target may not be reached before departure");
        } else if (!late) departureWarned = false;
    }

    static double estimatePercent(Context c, double kwhDelivered) {
        if (!Prefs.flag(c, Prefs.CAR_CONFIRMED) || !liveEnergyKnown || liveSessionId.isEmpty()
                || !liveSessionId.equals(Prefs.str(c, Prefs.CAR_SESSION))) return Double.NaN;
        return ChargeLogic.estimate(Prefs.num(c, Prefs.START_PCT), kwhDelivered,
                Prefs.num(c, Prefs.CAR_KWH), Prefs.num(c, Prefs.EFF));
    }

    // ------------------------------------------------------------------ command verification

    private void checkVerification(long tick) {
        for (Iterator<Cmd> it = verifying.iterator(); it.hasNext();) {
            Cmd cmd = it.next();
            if (tick >= cmd.deadline) {
                result(cmd, CommandResult.Status.UNKNOWN, "Станция не подтвердила результат вовремя");
                it.remove();
                continue;
            }
            TelemetrySnapshot snapshot = telemetry;
            if (snapshot.receivedAt <= cmd.sentAt) continue;
            if ("124".equals(cmd.dp)) {
                String currentDp = Prefs.str(this, Prefs.DP_CURRENT);
                String stateDp = Prefs.str(this, Prefs.DP_STATE);
                long now = snapshot.receivedAt;
                if (snapshot.observedAt.getOrDefault(currentDp, 0L) <= cmd.sentAt) continue;
                double amps = snapshot.number(currentDp, Prefs.num(this, Prefs.CURRENT_SCALE), now);
                if (!Double.isFinite(amps)) continue;
                boolean open = "OpenCharging".equals(cmd.value);
                boolean echoed = snapshot.observedAt.getOrDefault(cmd.dp, 0L) > cmd.sentAt
                        && cmd.value.equals(snapshot.values.get(cmd.dp));
                boolean chargingState = snapshot.observedAt.getOrDefault(stateDp, 0L) > cmd.sentAt
                        && "charing".equals(snapshot.values.get(stateDp));
                if (!ChargeLogic.operationObserved(open, cmd.acknowledged || echoed,
                        amps, Prefs.num(this, Prefs.THRESHOLD), chargingState)) continue;
                if (!cmd.automatic) {
                    SharedPreferences.Editor edit = Prefs.get(this).edit()
                            .putString(Prefs.CONTROL_VERIFIED + (open ? "_start" : "_stop"), "1");
                    if (open) edit.putString(Prefs.MANUAL_HOLD, "0");
                    edit.apply();
                }
                if (!open) {
                    confirmedStopAt = now;
                    confirmedStopReason = cmd.automatic ? cmd.label : "Остановлена пользователем";
                    if (cmd.automatic && cmd.label.startsWith("Остановка по")) {
                        limitDone = true;
                        Prefs.get(this).edit().putString(Prefs.MANUAL_HOLD, "1").apply();
                    }
                }
                result(cmd, CommandResult.Status.CONFIRMED, open ? "Станция подаёт ток" : "Подача тока остановилась");
            } else {
                if (snapshot.observedAt.getOrDefault(cmd.dp, 0L) <= cmd.sentAt
                        || !String.valueOf(cmd.value).equals(String.valueOf(snapshot.values.get(cmd.dp)))) continue;
                result(cmd, CommandResult.Status.CONFIRMED, "Новое значение прочитано со станции");
            }
            it.remove();
        }
    }

    private void result(Cmd cmd, CommandResult.Status status, String detail) {
        lastCommand = new CommandResult(cmd.id, cmd.label, status, detail, !cmd.automatic);
        note(cmd.label + " · " + detail);
        if (cmd.id.equals(sagCommandId) && (status == CommandResult.Status.REJECTED
                || status == CommandResult.Status.UNKNOWN || status == CommandResult.Status.CONFIRMED)) {
            if (status == CommandResult.Status.CONFIRMED) sagActive = !restoringSag && !manualCurrentChanged;
            sagCommandId = "";
        }
        if (cmd.automatic && cmd.label.startsWith("Остановка по") &&
                (status == CommandResult.Status.REJECTED || status == CommandResult.Status.UNKNOWN)) limitDone = true;
        if (cmd.id.equals(cpCommandId) && (status == CommandResult.Status.REJECTED
                || status == CommandResult.Status.UNKNOWN || status == CommandResult.Status.CONFIRMED)) {
            if (status != CommandResult.Status.CONFIRMED) constantPower.failed(SystemClock.elapsedRealtime(), cpCommandAmps);
            cpCommandId = "";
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
        boolean dnd = nm.isNotificationPolicyAccessGranted();
        // DND bypass can only be set when a channel is created, so the bypassing channel has its own id.
        NotificationChannel a = new NotificationChannel(dnd ? CH_ALERT_DND : CH_ALERT_PLAIN, "Сбой зарядки", NotificationManager.IMPORTANCE_HIGH);
        a.setSound(null, null);
        a.enableVibration(true);
        a.setVibrationPattern(new long[]{0, 800, 300, 800, 300, 800});
        a.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        if (dnd) a.setBypassDnd(true);
        nm.createNotificationChannel(a);
        if (dnd) nm.deleteNotificationChannel(CH_ALERT_PLAIN);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.setAction(ACTION_OPEN_NOW);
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
                .addAction(new Notification.Action.Builder(null, "Остановить мониторинг", stopPi).build())
                .build();
    }

    private void setStatus(String s) {
        if (!alive() || s.equals(lastStatus)) return;
        Log.i(TAG, "STATUS " + s);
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
        alert(title, text, phrase, new JSONObject(dps));
    }

    private void alert(String title, String text, String phrase, JSONObject evidence) {
        if (journalOnly("alert", title, text, evidence.toString())) return;
        Log.w(TAG, "ALERT " + title + " | " + text);
        lastEvent = time() + "  " + title;
        History.event(System.currentTimeMillis(), "alert", title, text, evidence.toString());
        Intent silence = new Intent(this, MonitorService.class).setAction(ACTION_SILENCE);
        PendingIntent silencePi = PendingIntent.getService(this, 2, silence, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, alertChannel(this))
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
        if (journalOnly("info", title, "", new JSONObject(dps).toString())) return;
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
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
}

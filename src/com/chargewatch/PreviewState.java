package com.chargewatch;

import android.content.Context;
import java.util.Map;
import java.util.TreeMap;

/** In-memory fixtures for the separate preview package, which has no network permission. */
final class PreviewState {
    private static String mode = "";

    static void install(String value, Context context) {
        if (!context.getPackageName().endsWith(".preview")) return;
        mode = value == null ? "" : value;
        Prefs.get(context).edit().putString(Prefs.MAX_AMPS, "20").apply();
        MonitorService.lastCommand = "confirmed".equals(mode)
                ? new CommandResult(java.util.UUID.randomUUID().toString(), "Ток 19 А", CommandResult.Status.CONFIRMED,
                        "Станция подтвердила значение · демо", true) : null;
        refresh();
    }

    static void refresh() {
        if (mode.isEmpty()) return;
        boolean idle = mode.equals("idle"), stale = mode.equals("stale"), fault = mode.equals("fault");
        long now = System.currentTimeMillis() - (stale ? 42000 : 1000);
        Map<String, Object> values = new TreeMap<>();
        values.put("101", fault ? "error" : idle ? "connect" : "charing");
        values.put("102", 2130); values.put("105", fault || idle ? 0 : 189);
        values.put("109", fault || idle ? 0 : 40); values.put("110", 298);
        values.put("112", 121); values.put("113", "Max32A"); values.put("115", 19);
        values.put("120", "03:02:24"); values.put("124", "WaitOperation");
        values.put("10", fault ? 4 : 0);
        Map<String, Long> measured = new TreeMap<>();
        for (String key : values.keySet()) measured.put(key, now);
        MonitorService.telemetry = new TelemetrySnapshot(now, values, measured);
        MonitorService.lastFrameAt = now;
        MonitorService.lastDps = MonitorService.telemetry.json().toString();
        MonitorService.connected = !stale; MonitorService.running = true;
        MonitorService.protocol = "3.3";
        MonitorService.liveKwhTotal = 12.1; MonitorService.liveKwhUnknown = 0.7;
        MonitorService.liveCostKnown = 24.62; MonitorService.liveEnergyKnown = true;
        MonitorService.liveSource = "Демонстрационные данные";
        MonitorService.liveSessionId = "preview-session";
        MonitorService.lastEvent = "Демонстрация · начало зарядки";
    }
}

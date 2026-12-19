package com.chargewatch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Restarts monitoring after a phone reboot or an app update (owner 18.12.2026): without it «Постоянная мощность» stood
 * still for 8 minutes after an update while the station kept its last setpoint. Only when the owner had monitoring on
 * (monitor_requested), in the same mode (observe only or with control).
 */
public class AutoStart extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (!Prefs.get(c).getBoolean("monitor_requested", false) || MonitorService.running) return;
        Intent start = new Intent(c, MonitorService.class);
        if (Prefs.get(c).getBoolean("observe_only", false)) start.setAction(MonitorService.ACTION_OBSERVE);
        try {
            c.startForegroundService(start);
            Log.i("ChargeWatch", "AUTOSTART after " + action);
        } catch (RuntimeException e) {
            Log.w("ChargeWatch", "autostart refused", e);
        }
    }
}

package com.chargewatch;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/** The app setting controls brief feedback for station controls, independently of keyboard touch feedback. */
final class ControlHaptics {
    private static final AudioAttributes USAGE = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build();
    private long lastTick;

    void tick(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastTick < 35) return;
        lastTick = now;
        vibrate(context, false);
    }

    void confirmed(Context context) { vibrate(context, true); }

    @SuppressWarnings("deprecation")
    private void vibrate(Context context, boolean confirm) {
        if (!Prefs.flag(context, Prefs.CONTROL_HAPTICS)) return;
        Vibrator vibrator;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = context.getSystemService(VibratorManager.class);
            vibrator = manager == null ? null : manager.getDefaultVibrator();
        } else vibrator = context.getSystemService(Vibrator.class);
        if (vibrator == null || !vibrator.hasVibrator()) return;
        VibrationEffect effect = Build.VERSION.SDK_INT >= 29
                ? VibrationEffect.createPredefined(confirm ? VibrationEffect.EFFECT_DOUBLE_CLICK : VibrationEffect.EFFECT_TICK)
                : VibrationEffect.createOneShot(confirm ? 32 : 12, VibrationEffect.DEFAULT_AMPLITUDE);
        vibrator.vibrate(effect, USAGE);
    }
}

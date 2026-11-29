package com.chargewatch;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.util.Locale;

/**
 * Everything the phone makes noise with: a spoken one-shot phrase (text-to-speech)
 * or an alarm melody that loops until it is switched off. Shared by the service and the screen.
 */
final class Sound {
    private Sound() { }

    static final long TIMED_MS = 120000;
    private static final String TAG = "ChargeWatch";

    /** True while a phrase is being spoken or the melody is playing. */
    static volatile boolean playing = false;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static MediaPlayer player;
    private static TextToSpeech tts;
    private static boolean ttsReady, ttsFailed;
    private static String pending;
    private static long seq;
    private static final Runnable autoStop = new Runnable() {
        @Override public void run() { stop(); }
    };

    /** Speaks the phrase once. Falls back to a timed melody if no speech engine is available. */
    static void speak(final Context ctx, final String phrase) {
        final Context app = ctx.getApplicationContext();
        main.post(new Runnable() {
            @Override public void run() {
                if (ttsFailed) { melody(app, false); return; }
                if (tts == null) {
                    pending = phrase;
                    tts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                        @Override public void onInit(int status) { onTtsInit(app, status); }
                    });
                    return;
                }
                if (!ttsReady) { pending = phrase; return; }
                speakNow(phrase);
            }
        });
    }

    private static void onTtsInit(Context app, int status) {
        boolean ok = status == TextToSpeech.SUCCESS;
        if (ok) {
            int r = tts.setLanguage(Locale.US);
            ok = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
        }
        if (!ok) {
            Log.w(TAG, "TTS unavailable, falling back to melody");
            ttsFailed = true;
            if (tts != null) { tts.shutdown(); tts = null; }
            if (pending != null) { pending = null; melody(app, false); }
            return;
        }
        tts.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { playing = false; }
            @Override public void onError(String id) { playing = false; }
        });
        ttsReady = true;
        if (pending != null) { String p = pending; pending = null; speakNow(p); }
    }

    private static void speakNow(String phrase) {
        stopMelody();
        playing = true;
        Log.i(TAG, "SPEAK " + phrase);
        tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "cw" + (seq++));
    }

    /** Plays the alarm melody; loops until stop() when forever is true, otherwise for TIMED_MS. */
    static void melody(final Context ctx, final boolean forever) {
        final Context app = ctx.getApplicationContext();
        main.post(new Runnable() {
            @Override public void run() {
                stopMelody();
                try {
                    Uri u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                    if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                    MediaPlayer mp = new MediaPlayer();
                    mp.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                    mp.setDataSource(app, u);
                    mp.setLooping(true);
                    mp.prepare();
                    mp.start();
                    player = mp;
                    playing = true;
                    if (!forever) main.postDelayed(autoStop, TIMED_MS);
                } catch (Exception e) {
                    playing = false;
                }
            }
        });
    }

    /** Silences the melody and any phrase being spoken. */
    static void stop() {
        main.post(new Runnable() {
            @Override public void run() {
                stopMelody();
                if (tts != null && ttsReady) tts.stop();
                playing = false;
            }
        });
    }

    private static void stopMelody() {
        main.removeCallbacks(autoStop);
        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try { mp.stop(); } catch (Exception ignored) { }
            mp.release();
        }
    }
}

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
                    TextToSpeech.OnInitListener l = new TextToSpeech.OnInitListener() {
                        @Override public void onInit(int status) { onTtsInit(app, status); }
                    };
                    // Google's engine has the softer voices; fall back to the phone default.
                    tts = hasGoogleTts(app) ? new TextToSpeech(app, l, GOOGLE_TTS) : new TextToSpeech(app, l);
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
        ttsReady = true;
        applyVoice(app);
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
        Runnable r = onReady; if (r != null) r.run();
    }

    /** Called on the main thread once the speech engine is ready (the settings screen refreshes its voice label). */
    static volatile Runnable onReady;
    static final String GOOGLE_TTS = "com.google.android.tts";
    static final String PREF_VOICE = "tts_voice", PREF_RATE = "speech_rate";
    /** Female English voices of Google's engine, softest first. */
    private static final String[] FEMALE = {"en-us-x-sfg", "en-us-x-tpc", "en-us-x-iog", "en-us-x-iob", "en-gb-x-gba", "en-gb-x-rjs"};

    private static boolean hasGoogleTts(Context c) {
        try { c.getPackageManager().getPackageInfo(GOOGLE_TTS, 0); return true; } catch (Exception e) { return false; }
    }

    /** Offline English voices available for alerts, female ones first. */
    static java.util.List<String> voices() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (tts == null || !ttsReady) return out;
        try {
            for (android.speech.tts.Voice v : tts.getVoices()) {
                if (v.isNetworkConnectionRequired() || !"eng".equals(v.getLocale().getISO3Language())) continue;
                if (v.getFeatures() != null && v.getFeatures().contains("notInstalled")) continue;
                out.add(v.getName());
            }
        } catch (Exception e) { Log.w(TAG, "voices", e); }
        java.util.Collections.sort(out, (a, b) -> rank(a) != rank(b) ? rank(a) - rank(b) : a.compareTo(b));
        return out;
    }
    static boolean female(String name) { return rank(name) < 100; }
    private static int rank(String name) {
        for (int i = 0; i < FEMALE.length; i++) if (name.startsWith(FEMALE[i])) return i;
        return 100;
    }

    /** Speech rate (0.8 by default, calmer than normal) and voice (saved choice, else a female voice). */
    static void applyVoice(Context c) {
        if (tts == null || !ttsReady) return;
        android.content.SharedPreferences p = Prefs.get(c);
        tts.setSpeechRate(p.getFloat(PREF_RATE, 0.8f));
        String want = p.getString(PREF_VOICE, "");
        try {
            java.util.List<String> list = voices();
            if (!list.contains(want)) want = !list.isEmpty() && female(list.get(0)) ? list.get(0) : "";
            if (!want.isEmpty()) for (android.speech.tts.Voice v : tts.getVoices()) if (v.getName().equals(want)) { tts.setVoice(v); break; }
        } catch (Exception e) { Log.w(TAG, "voice", e); }
    }
    static String currentVoice() {
        try { return tts != null && ttsReady && tts.getVoice() != null ? tts.getVoice().getName() : ""; } catch (Exception e) { return ""; }
    }
    /** Starts the speech engine so voices() can be listed. */
    static void warmUp(Context ctx) {
        final Context app = ctx.getApplicationContext();
        main.post(() -> {
            if (tts != null || ttsFailed) return;
            TextToSpeech.OnInitListener l = status -> onTtsInit(app, status);
            tts = hasGoogleTts(app) ? new TextToSpeech(app, l, GOOGLE_TTS) : new TextToSpeech(app, l);
        });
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

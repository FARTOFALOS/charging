package com.chargewatch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Over-the-air updates from the public GitHub Release "build-N" with ChargeWatch.apk. The check runs at most every
 * 6 hours on resume, or on the settings button. The APK comes only from GitHub hosts, must be this package signed with
 * the installed app's certificate, and goes to the system installer, which always asks the user. Rules: UpdateLogic.
 */
final class Updater {
    private static final String TAG = "ChargeWatch";
    private static final String LAST_CHECK = "update_checked_at";
    private static final String TITLE = "Обновление Tesla Cat";
    @SuppressWarnings("deprecation")
    private static final int THEME = AlertDialog.THEME_DEVICE_DEFAULT_DARK;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** One check or download at a time, from any thread. */
    private static final AtomicBoolean busy = new AtomicBoolean();

    // Main thread only.
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    /** A newer release found while the app was in the background: offered on the next resume. */
    private static UpdateLogic.Release pendingOffer;
    /** A downloaded and verified APK waits for the installer. */
    private static boolean installWanted;
    /** Continue that install on the next resume: back from the permission screen, or finished in the background. */
    private static boolean continueOnResume;
    /** The user was sent to allow installs from this app. */
    private static boolean askedPermission;

    private Updater() { }

    // ------------------------------------------------------------------ entry points (main thread)

    /** From onResume: finish an install that waits, offer a release found in the background, or check every 6 h. */
    static void onResume(Activity a) {
        foreground = new WeakReference<>(a);
        if (preview(a)) return;
        if (continueOnResume) {
            continueOnResume = false;
            if (installWanted) {
                continueInstall(a);
                return;
            }
        }
        if (pendingOffer != null) {
            UpdateLogic.Release release = pendingOffer;
            pendingOffer = null;
            offer(a, release, null);
            return;
        }
        SharedPreferences prefs = Prefs.get(a);
        long now = System.currentTimeMillis();
        if (busy.get() || !UpdateLogic.due(now, prefs.getLong(LAST_CHECK, 0))) return;
        prefs.edit().putLong(LAST_CHECK, now).apply();   // counts even if the request fails: at most once per 6 h
        check(a, null);
    }

    static void onPause(Activity a) {
        if (foreground.get() == a) foreground.clear();
    }

    /** The settings button: always asks GitHub and writes the answer into status. */
    static void checkNow(Activity a, TextView status) {
        if (preview(a)) {
            status.setText("Демонстрационная версия: обновления выключены");
            return;
        }
        Prefs.get(a).edit().putLong(LAST_CHECK, System.currentTimeMillis()).apply();
        check(a, status);
    }

    static long installedVersion(Context c) {
        try {
            return version(c.getPackageManager().getPackageInfo(c.getPackageName(), 0));
        } catch (PackageManager.NameNotFoundException e) {
            return -1;
        }
    }

    static String lastCheckText(Context c) {
        long last = Prefs.get(c).getLong(LAST_CHECK, 0);
        return last <= 0 ? "Обновления ещё не проверялись"
                : "Последняя проверка: " + new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(new Date(last));
    }

    // ------------------------------------------------------------------ flow

    private static void check(Activity a, final TextView status) {
        if (!busy.compareAndSet(false, true)) {
            report(status, "Проверка или загрузка обновления уже идёт");
            return;
        }
        report(status, "Проверяю GitHub…");
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            UpdateLogic.Release found = null;
            String message;
            try {
                dropInstalledDownload(app);
                UpdateLogic.Release release = UpdateLogic.parseRelease(fetchRelease());
                if (!UpdateLogic.isNewer(release.build, installedVersion(app))) {
                    message = "Установлена последняя версия (на GitHub " + release.tag() + ")";
                } else if (release.url == null) {
                    message = "В релизе " + release.tag() + " нет подходящего файла " + UpdateLogic.ASSET_NAME;
                } else {
                    found = release;
                    message = "Доступна версия " + release.tag();
                }
            } catch (Exception e) {
                message = UpdateLogic.networkProblem(e);
            } finally {
                busy.set(false);
            }
            Log.i(TAG, "UPDATE check: " + message);
            final UpdateLogic.Release newer = found;
            final String text = message;
            MAIN.post(() -> {
                report(status, text);
                if (newer == null) return;
                Activity now = current();
                if (now != null) offer(now, newer, status);
                else pendingOffer = newer;
            });
        }, "update-check").start();
    }

    private static void offer(final Activity a, final UpdateLogic.Release release, final TextView status) {
        new AlertDialog.Builder(a, THEME).setTitle(TITLE)
                .setMessage("Доступна версия " + release.tag() + ". Установить?")
                .setNegativeButton("Позже", null)
                .setPositiveButton("Да", (d, w) -> download(a, release, status))
                .show();
    }

    private static void download(Activity a, final UpdateLogic.Release release, final TextView status) {
        if (!busy.compareAndSet(false, true)) {
            tell(a, "Проверка или загрузка обновления уже идёт");
            return;
        }
        installWanted = false;   // the new file replaces any earlier one
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AlertDialog progress = new AlertDialog.Builder(a, THEME).setTitle(TITLE)
                .setMessage("Загружаю " + release.tag() + "…")
                .setCancelable(false)
                .setNegativeButton("Отмена", (d, w) -> cancelled.set(true))
                .show();
        report(status, "Загружаю " + release.tag() + "…");
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            String problem;
            try {
                try {
                    problem = archiveProblem(app, fetchApk(app, release, cancelled));
                } catch (Exception e) {
                    problem = UpdateLogic.networkProblem(e);
                }
                if (problem != null || cancelled.get()) deleteDownloads(app);
            } finally {
                busy.set(false);
            }
            Log.i(TAG, "UPDATE " + release.tag() + ": " + (cancelled.get() ? "cancelled" : problem == null ? "verified" : problem));
            final String text = problem;
            MAIN.post(() -> {
                dismiss(progress);
                if (cancelled.get()) {
                    report(status, "Загрузка отменена");
                    return;
                }
                if (text != null) {
                    report(status, text);
                    tell(app, text);
                    return;
                }
                report(status, release.tag() + " загружена, подпись совпадает");
                installWanted = true;
                Activity now = current();
                if (now != null) continueInstall(now);
                else continueOnResume = true;   // no activity may start from the background: wait for the user
            });
        }, "update-download").start();
    }

    /** Hands the verified file to the system installer, first asking for the install permission if Android needs it. */
    private static void continueInstall(Activity a) {
        Context app = a.getApplicationContext();
        if (!UpdateFileProvider.file(app).isFile()) {
            installWanted = false;
            askedPermission = false;
            tell(a, "Файл обновления пропал из кэша, проверьте обновление ещё раз");
            return;
        }
        if (!app.getPackageManager().canRequestPackageInstalls()) {
            if (askedPermission) {   // back from the settings screen without allowing
                installWanted = false;
                askedPermission = false;
                tell(a, "Обновление не установлено: Android не разрешил Tesla Cat устанавливать приложения");
            } else {
                askPermission(a);
            }
            return;
        }
        installWanted = false;
        askedPermission = false;
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(UpdateFileProvider.uri(app), UpdateFileProvider.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            a.startActivity(view);
        } catch (ActivityNotFoundException e) {
            tell(a, "На телефоне не найден установщик пакетов Android");
        }
    }

    private static void askPermission(final Activity a) {
        new AlertDialog.Builder(a, THEME).setTitle("Разрешите установку")
                .setMessage("Android ставит обновление только с разрешением «Установка неизвестных приложений» для Tesla Cat. "
                        + "Включите его на следующем экране и вернитесь: установка продолжится.")
                .setNegativeButton("Отмена", (d, w) -> installWanted = false)
                .setOnCancelListener(d -> installWanted = false)
                .setPositiveButton("Открыть настройки", (d, w) -> {
                    Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + a.getPackageName()));
                    askedPermission = true;
                    continueOnResume = true;
                    try {
                        a.startActivity(settings);
                    } catch (ActivityNotFoundException e) {
                        askedPermission = false;
                        continueOnResume = false;
                        installWanted = false;
                        tell(a, "Не удалось открыть настройки. Разрешите установку из Tesla Cat вручную и проверьте обновление ещё раз.");
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ network (background threads)

    private static String fetchRelease() throws IOException {
        HttpURLConnection c = open(UpdateLogic.LATEST_URL, true);
        try {
            if (c.getContentLengthLong() > UpdateLogic.MAX_RELEASE_JSON) throw new UpdateLogic.Failure("Ответ GitHub слишком большой");
            try (InputStream in = c.getInputStream()) {
                return new String(UpdateLogic.readCapped(in, UpdateLogic.MAX_RELEASE_JSON), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    /** Downloads the asset to cache/updates/ChargeWatch.apk, exactly the size the release states. */
    private static File fetchApk(Context c, UpdateLogic.Release release, AtomicBoolean cancelled) throws IOException {
        deleteDownloads(c);
        File dir = UpdateFileProvider.dir(c), apk = UpdateFileProvider.file(c);
        File part = new File(dir, UpdateLogic.ASSET_NAME + ".part");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new UpdateLogic.Failure("Не удалось сохранить файл обновления");
        HttpURLConnection conn = open(release.url, false);
        try {
            long declared = conn.getContentLengthLong();
            if (declared >= 0 && declared != release.size) {
                throw new UpdateLogic.Failure("Размер файла на GitHub не совпадает с релизом");
            }
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                UpdateLogic.copyExactly(in, out, release.size, cancelled);
            }
        } finally {
            conn.disconnect();
        }
        if (!part.renameTo(apk)) throw new UpdateLogic.Failure("Не удалось сохранить файл обновления");
        return apk;
    }

    /**
     * A 200 response for url. Redirects are followed by hand, at most 5, and every hop must stay https on an allowed
     * host: api.github.com for the API; github.com first and then *.githubusercontent.com for the download.
     */
    private static HttpURLConnection open(String url, boolean api) throws IOException {
        String current = url;
        for (int hop = 0; ; hop++) {
            boolean allowed = api ? UpdateLogic.allowedApiUrl(current)
                    : hop == 0 ? UpdateLogic.allowedAssetUrl(current) : UpdateLogic.allowedDownloadUrl(current);
            if (!allowed) throw new UpdateLogic.Failure("Неразрешённый адрес обновления, загрузка отменена");
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            boolean keep = false;
            try {
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(10000);
                c.setReadTimeout(api ? 15000 : 30000);
                c.setRequestProperty("User-Agent", "TeslaCat");
                if (api) c.setRequestProperty("Accept", "application/vnd.github+json");
                int code = c.getResponseCode();
                if (code == HttpURLConnection.HTTP_OK) {
                    keep = true;
                    return c;
                }
                if (!UpdateLogic.isRedirect(code)) throw new UpdateLogic.Failure(UpdateLogic.httpProblem(code, api));
                if (hop >= UpdateLogic.MAX_REDIRECTS) throw new UpdateLogic.Failure("Слишком много перенаправлений на GitHub");
                current = UpdateLogic.redirectTarget(current, c.getHeaderField("Location"), api);
            } finally {
                if (!keep) c.disconnect();
            }
        }
    }

    // ------------------------------------------------------------------ package checks

    /** Null when the APK is this package, signed with the installed app's certificates, and newer; else the reason. */
    @SuppressWarnings("deprecation")
    private static String archiveProblem(Context c, File apk) {
        PackageManager pm = c.getPackageManager();
        // GET_SIGNATURES too on 28+: Android 9 fills an archive's certificates only for that flag.
        int flags = PackageManager.GET_SIGNATURES | (Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : 0);
        PackageInfo installed;
        try {
            installed = pm.getPackageInfo(c.getPackageName(), flags);
        } catch (PackageManager.NameNotFoundException e) {
            installed = null;
        }
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getPath(), flags);
        return UpdateLogic.archiveProblem(c.getPackageName(), archive == null ? null : archive.packageName,
                version(installed), version(archive), certificates(installed), certificates(archive));
    }

    @SuppressWarnings("deprecation")
    private static long version(PackageInfo info) {
        if (info == null) return -1;
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    /** The current signing certificates (DER), from SigningInfo on 28+ when present, else the legacy signatures. */
    @SuppressWarnings("deprecation")
    private static byte[][] certificates(PackageInfo info) {
        if (info == null) return null;
        Signature[] signers = null;
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) signers = info.signingInfo.getApkContentsSigners();
        if (signers == null || signers.length == 0) signers = info.signatures;
        if (signers == null) return null;
        byte[][] out = new byte[signers.length][];
        for (int i = 0; i < signers.length; i++) out[i] = signers[i] == null ? null : signers[i].toByteArray();
        return out;
    }

    /** Deletes a download that is already installed (or older, or unreadable): nothing else would remove it. */
    private static void dropInstalledDownload(Context c) {
        File apk = UpdateFileProvider.file(c);
        if (!apk.isFile()) return;
        PackageInfo info = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        if (info == null || version(info) <= installedVersion(c)) deleteDownloads(c);
    }

    /** Only this class writes into cache/updates: the APK and its partial download. */
    private static void deleteDownloads(Context c) {
        File[] files = UpdateFileProvider.dir(c).listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.delete()) Log.w(TAG, "UPDATE could not delete " + f.getName());
        }
    }

    // ------------------------------------------------------------------ UI helpers (main thread)

    private static Activity current() {
        Activity a = foreground.get();
        return a == null || a.isFinishing() || a.isDestroyed() ? null : a;
    }

    private static boolean preview(Context c) { return c.getPackageName().endsWith(".preview"); }

    private static void report(TextView status, String text) {
        if (status != null) status.setText(text);
    }

    /** A dialog over the resumed activity, or a toast when the app is in the background. */
    private static void tell(Context c, String text) {
        Activity a = current();
        if (a != null) new AlertDialog.Builder(a, THEME).setTitle(TITLE).setMessage(text).setPositiveButton("OK", null).show();
        else Toast.makeText(c.getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }

    private static void dismiss(AlertDialog dialog) {
        try {
            if (dialog.isShowing()) dialog.dismiss();
        } catch (RuntimeException ignored) {
            // its activity was recreated (folding the phone): the window is already gone
        }
    }
}

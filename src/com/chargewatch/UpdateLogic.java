package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Rules of the over-the-air update, kept free of Android classes so the JVM tests run them: which GitHub release is
 * newer, which asset and hosts are trusted, how much may be read, and whether a downloaded APK may go to the installer.
 * Updater does the network, the package manager and the dialogs.
 */
final class UpdateLogic {
    static final String LATEST_URL = "https://api.github.com/repos/FARTOFALOS/charging/releases/latest";
    static final String ASSET_NAME = "ChargeWatch.apk";
    static final String TAG_PREFIX = "build-";
    static final long CHECK_INTERVAL = 6 * 3600000L;
    static final long MAX_RELEASE_JSON = 1024 * 1024;       // a release with a few assets is a few KB
    static final long MAX_APK = 50L * 1024 * 1024;
    static final int MAX_REDIRECTS = 5;
    static final String SIGNATURE_MISMATCH =
            "Подпись не совпадает: эта сборка не встанет поверх. Нужна сборка, подписанная тем же ключом.";

    /** A failure with a message for the user. */
    static class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    /** The latest release: its build number and, when the release carries a usable ChargeWatch.apk, where and how big. */
    static final class Release {
        final long build;
        final String url;     // null when the release has no usable asset
        final long size;

        Release(long build, String url, long size) {
            this.build = build;
            this.url = url;
            this.size = size;
        }

        String tag() { return TAG_PREFIX + build; }
    }

    private UpdateLogic() { }

    // ------------------------------------------------------------------ versions

    /** N from the tag "build-N" (decimal digits, N at least 1), otherwise -1. */
    static long buildNumber(String tag) {
        if (tag == null || !tag.startsWith(TAG_PREFIX)) return -1;
        String digits = tag.substring(TAG_PREFIX.length());
        if (digits.isEmpty() || digits.length() > 18) return -1;
        for (int i = 0; i < digits.length(); i++) {
            char ch = digits.charAt(i);
            if (ch < '0' || ch > '9') return -1;
        }
        long n = Long.parseLong(digits);
        return n > 0 ? n : -1;
    }

    static boolean isNewer(long build, long installedVersion) {
        return build > 0 && build > installedVersion;
    }

    /** The automatic check runs at most every 6 hours; a clock that went back allows one. */
    static boolean due(long now, long lastCheck) {
        return lastCheck <= 0 || now < lastCheck || now - lastCheck >= CHECK_INTERVAL;
    }

    // ------------------------------------------------------------------ release JSON

    /** Parses GitHub's /releases/latest answer. The tag must be build-N; a missing or unusable asset gives url null. */
    static Release parseRelease(String body) throws Failure {
        JSONObject release;
        try {
            release = new JSONObject(body);
        } catch (Exception e) {
            throw new Failure("GitHub вернул непонятный ответ");
        }
        String tag = text(release, "tag_name");
        long build = buildNumber(tag);
        if (build <= 0) throw new Failure("Последний релиз на GitHub не похож на сборку build-N");
        JSONObject asset = findAsset(release.optJSONArray("assets"));
        if (asset == null) return new Release(build, null, -1);
        return new Release(build, text(asset, "browser_download_url"), whole(asset.opt("size")));
    }

    /**
     * The asset named exactly ChargeWatch.apk, if it is fully uploaded, between 1 byte and 50 MB, and downloadable
     * over https from github.com; otherwise null. GitHub does not allow two assets with one name in a release.
     */
    static JSONObject findAsset(JSONArray assets) {
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null || !ASSET_NAME.equals(text(asset, "name"))) continue;
            String state = text(asset, "state");
            long size = whole(asset.opt("size"));
            boolean usable = (state == null || state.equals("uploaded")) && size > 0 && size <= MAX_APK
                    && allowedAssetUrl(text(asset, "browser_download_url"));
            return usable ? asset : null;
        }
        return null;
    }

    private static String text(JSONObject o, String key) {
        Object value = o.opt(key);
        return value instanceof String ? (String) value : null;
    }

    private static long whole(Object value) {
        return value instanceof Integer || value instanceof Long ? ((Number) value).longValue() : -1;
    }

    // ------------------------------------------------------------------ hosts and redirects

    /** The lower-case host of an https URL with no user info and the default port, otherwise null. */
    private static String httpsHost(String url) {
        if (url == null) return null;
        URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            return null;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null) return null;
        if (uri.getPort() != -1 && uri.getPort() != 443) return null;
        String host = uri.getHost();
        return host == null ? null : host.toLowerCase(Locale.ROOT);
    }

    /** The release API and its own redirects (a renamed repository) stay on api.github.com. */
    static boolean allowedApiUrl(String url) {
        return "api.github.com".equals(httpsHost(url));
    }

    /** The asset's browser_download_url must be on github.com itself. */
    static boolean allowedAssetUrl(String url) {
        return "github.com".equals(httpsHost(url));
    }

    /** Download redirects may go to github.com or GitHub's file hosts under githubusercontent.com. */
    static boolean allowedDownloadUrl(String url) {
        String host = httpsHost(url);
        return host != null && (host.equals("github.com") || host.endsWith(".githubusercontent.com"));
    }

    static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    /** The absolute target of a redirect if it stays on the hosts allowed for this request, otherwise a Failure. */
    static String redirectTarget(String current, String location, boolean api) throws Failure {
        if (location == null || location.isEmpty()) throw new Failure("GitHub перенаправил запрос без адреса");
        String target;
        try {
            target = new URI(current).resolve(location).toString();
        } catch (Exception e) {
            throw new Failure("GitHub перенаправил запрос на некорректный адрес");
        }
        if (!(api ? allowedApiUrl(target) : allowedDownloadUrl(target))) {
            throw new Failure("GitHub перенаправил запрос на неразрешённый адрес, загрузка отменена");
        }
        return target;
    }

    static String httpProblem(int code, boolean api) {
        if (code == 404) return api ? "На GitHub пока нет релиза" : "Файл обновления не найден на GitHub";
        if (code == 403 || code == 429) return "GitHub временно ограничил запросы, попробуйте позже";
        return "GitHub ответил HTTP " + code;
    }

    /** A short reason for a failure that is not one of ours. */
    static String networkProblem(Throwable e) {
        if (e instanceof Failure) return e.getMessage();
        if (e instanceof UnknownHostException || e instanceof ConnectException || e instanceof NoRouteToHostException) {
            return "Нет связи с GitHub, проверьте интернет";
        }
        if (e instanceof SocketTimeoutException) return "GitHub не ответил вовремя, попробуйте позже";
        if (e instanceof IOException) return "Не удалось связаться с GitHub (" + e.getClass().getSimpleName() + ")";
        return "Не удалось проверить обновление (" + e.getClass().getSimpleName() + ")";
    }

    // ------------------------------------------------------------------ bounded reading

    /** Reads the whole stream but refuses more than max bytes. */
    static byte[] readCapped(InputStream in, long max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        for (int n; (n = in.read(buf)) != -1; ) {
            total += n;
            if (total > max) throw new Failure("Ответ GitHub слишком большой");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Copies exactly size bytes; a longer or shorter stream, or a cancel, is a Failure. */
    static void copyExactly(InputStream in, OutputStream out, long size, AtomicBoolean cancelled) throws IOException {
        byte[] buf = new byte[16384];
        long total = 0;
        for (int n; (n = in.read(buf)) != -1; ) {
            if (cancelled != null && cancelled.get()) throw new Failure("Загрузка отменена");
            total += n;
            if (total > size) throw new Failure("Файл обновления больше, чем указано в релизе");
            out.write(buf, 0, n);
        }
        if (total != size) throw new Failure("Файл обновления скачался не полностью, попробуйте ещё раз");
    }

    // ------------------------------------------------------------------ signing certificates

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                out[2 * i] = HEX[(digest[i] >> 4) & 0xf];
                out[2 * i + 1] = HEX[digest[i] & 0xf];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** True when both sides have signing certificates and their SHA-256 sets are equal. */
    static boolean sameSigners(byte[][] installed, byte[][] archive) {
        Set<String> a = digests(installed), b = digests(archive);
        return a != null && b != null && a.equals(b);
    }

    private static Set<String> digests(byte[][] certificates) {
        if (certificates == null || certificates.length == 0) return null;
        Set<String> out = new HashSet<>();
        for (byte[] certificate : certificates) {
            if (certificate == null || certificate.length == 0) return null;
            out.add(sha256(certificate));
        }
        return out;
    }

    /**
     * Why a downloaded APK must not go to the installer, or null when it may: it has to be this package, signed with
     * the installed app's certificates, and newer than the installed build.
     */
    static String archiveProblem(String ourPackage, String archivePackage, long installedVersion, long archiveVersion,
            byte[][] installedCertificates, byte[][] archiveCertificates) {
        if (archivePackage == null) return "Файл обновления повреждён: Android не смог его прочитать";
        if (!archivePackage.equals(ourPackage)) {
            return "В файле обновления другое приложение (" + archivePackage + "), установка отменена";
        }
        if (!sameSigners(installedCertificates, archiveCertificates)) return SIGNATURE_MISMATCH;
        if (archiveVersion <= installedVersion) return "Сборка в файле не новее установленной, установка отменена";
        return null;
    }
}

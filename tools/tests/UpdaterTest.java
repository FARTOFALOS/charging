package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** Offline checks of UpdateLogic: no network, no Android. */
public class UpdaterTest {
    static int count;

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Test " + (count + 1) + ": " + what);
        count++;
    }

    interface Action { void run() throws Exception; }

    /** The action must fail with UpdateLogic.Failure whose message contains part. */
    static void fails(Action action, String part, String what) {
        try {
            action.run();
        } catch (UpdateLogic.Failure e) {
            check(e.getMessage().contains(part), what + " -> " + e.getMessage());
            return;
        } catch (Exception e) {
            throw new AssertionError("Test " + (count + 1) + ": " + what + " threw " + e);
        }
        throw new AssertionError("Test " + (count + 1) + ": " + what + " did not fail");
    }

    static final String APK_URL = "https://github.com/FARTOFALOS/charging/releases/download/build-42/ChargeWatch.apk";

    static JSONObject asset(String name, Object size, String url, String state) throws Exception {
        JSONObject a = new JSONObject().put("url", "https://api.github.com/repos/FARTOFALOS/charging/releases/assets/7")
                .put("id", 7).put("name", name).put("label", "").put("content_type", "application/vnd.android.package-archive")
                .put("download_count", 0).put("browser_download_url", url);
        if (size != null) a.put("size", size);
        if (state != null) a.put("state", state);
        return a;
    }

    static String release(Object tag, JSONArray assets) throws Exception {
        JSONObject r = new JSONObject().put("url", "https://api.github.com/repos/FARTOFALOS/charging/releases/1")
                .put("html_url", "https://github.com/FARTOFALOS/charging/releases/tag/build-42").put("id", 1)
                .put("tag_name", tag).put("target_commitish", "e4f05e2").put("name", "Tesla Cat build-42")
                .put("draft", false).put("prerelease", false).put("created_at", "2026-12-13T10:00:00Z")
                .put("body", "Сборка build-42 из main. Ставится поверх, если подписана тем же ключом.");
        if (assets != null) r.put("assets", assets);
        return r.toString();
    }

    public static void main(String[] args) throws Exception {
        // Tags: only "build-N" with N >= 1.
        check(UpdateLogic.buildNumber("build-1") == 1, "build-1");
        check(UpdateLogic.buildNumber("build-123") == 123, "build-123");
        check(UpdateLogic.buildNumber("build-007") == 7, "leading zeros");
        check(UpdateLogic.buildNumber("build-0") == -1, "zero");
        check(UpdateLogic.buildNumber("build-") == -1, "no digits");
        check(UpdateLogic.buildNumber("build-12a") == -1, "letters");
        check(UpdateLogic.buildNumber("build--5") == -1, "negative");
        check(UpdateLogic.buildNumber("build-+5") == -1, "plus sign");
        check(UpdateLogic.buildNumber(" build-5") == -1, "leading space");
        check(UpdateLogic.buildNumber("build-5 ") == -1, "trailing space");
        check(UpdateLogic.buildNumber("Build-5") == -1, "case");
        check(UpdateLogic.buildNumber("v1.0") == -1, "other tag");
        check(UpdateLogic.buildNumber("build-١٢") == -1, "non-ASCII digits");
        check(UpdateLogic.buildNumber("build-99999999999999999999") == -1, "too long");
        check(UpdateLogic.buildNumber(null) == -1, "null");

        // Version compare.
        check(UpdateLogic.isNewer(43, 42), "newer");
        check(!UpdateLogic.isNewer(42, 42), "same");
        check(!UpdateLogic.isNewer(41, 42), "older");
        check(UpdateLogic.isNewer(2, 1), "release over a local build");
        check(!UpdateLogic.isNewer(-1, 0), "unparsed tag");

        // At most one automatic check per 6 hours.
        long now = 1765620000000L, h = 3600000L;
        check(UpdateLogic.due(now, 0), "never checked");
        check(!UpdateLogic.due(now, now - h), "an hour ago");
        check(!UpdateLogic.due(now, now - 6 * h + 1), "just under 6 h");
        check(UpdateLogic.due(now, now - 6 * h), "6 h");
        check(UpdateLogic.due(now, now + h), "clock moved back");

        // Hosts.
        check(UpdateLogic.allowedAssetUrl(APK_URL), "asset on github.com");
        check(UpdateLogic.allowedAssetUrl("HTTPS://GitHub.com/x"), "scheme and host case");
        check(UpdateLogic.allowedAssetUrl("https://github.com:443/x"), "explicit 443");
        check(!UpdateLogic.allowedAssetUrl("http://github.com/x"), "plain http");
        check(!UpdateLogic.allowedAssetUrl("https://github.com:8443/x"), "other port");
        check(!UpdateLogic.allowedAssetUrl("https://user@github.com/x"), "user info");
        check(!UpdateLogic.allowedAssetUrl("https://github.com@evil.example/x"), "user info hiding another host");
        check(!UpdateLogic.allowedAssetUrl("https://github.com.evil.example/x"), "suffix trick");
        check(!UpdateLogic.allowedAssetUrl("https://evil.example/github.com/x"), "path trick");
        check(!UpdateLogic.allowedAssetUrl("https://objects.githubusercontent.com/x"), "asset must start on github.com");
        check(!UpdateLogic.allowedAssetUrl("https://api.github.com/x"), "api host is not an asset host");
        check(!UpdateLogic.allowedAssetUrl("https:github.com/x"), "opaque");
        check(!UpdateLogic.allowedAssetUrl("https://github.com\\@evil.example/x"), "backslash");
        check(!UpdateLogic.allowedAssetUrl(""), "empty");
        check(!UpdateLogic.allowedAssetUrl(null), "null url");
        check(UpdateLogic.allowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset-2e65be/1/2?X-Amz-Signature=ab%2Fcd&response-content-disposition=attachment%3B%20filename%3DChargeWatch.apk"),
                "S3 file host");
        check(UpdateLogic.allowedDownloadUrl("https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sp=r&sig=a%2Bb%3D&jwt=x.y.z"),
                "new file host");
        check(UpdateLogic.allowedDownloadUrl(APK_URL), "github.com again");
        check(!UpdateLogic.allowedDownloadUrl("https://githubusercontent.com/x"), "bare githubusercontent.com");
        check(!UpdateLogic.allowedDownloadUrl("https://evilgithubusercontent.com/x"), "no dot before the suffix");
        check(!UpdateLogic.allowedDownloadUrl("https://objects.githubusercontent.com.evil.example/x"), "suffix in the middle");
        check(!UpdateLogic.allowedDownloadUrl("http://objects.githubusercontent.com/x"), "http file host");
        check(!UpdateLogic.allowedDownloadUrl("https://objects.githubusercontent.com:444/x"), "file host on another port");
        check(UpdateLogic.allowedApiUrl(UpdateLogic.LATEST_URL), "API url");
        check(UpdateLogic.allowedApiUrl("https://api.github.com/repositories/1/releases/latest"), "renamed repository");
        check(!UpdateLogic.allowedApiUrl(APK_URL), "API answers only from api.github.com");

        // Redirects: resolved, then checked against the hosts for this request.
        for (int code : new int[] {301, 302, 303, 307, 308}) check(UpdateLogic.isRedirect(code), "redirect " + code);
        for (int code : new int[] {200, 300, 304, 404}) check(!UpdateLogic.isRedirect(code), "not a redirect " + code);
        String s3 = "https://objects.githubusercontent.com/github-production-release-asset-2e65be/1/2?X-Amz-Expires=300";
        check(UpdateLogic.redirectTarget(APK_URL, s3, false).equals(s3), "absolute redirect to the file host");
        check(UpdateLogic.redirectTarget(APK_URL, "/FARTOFALOS/charging/releases/download/build-42/x.apk", false)
                .equals("https://github.com/FARTOFALOS/charging/releases/download/build-42/x.apk"), "relative redirect");
        check(UpdateLogic.redirectTarget(UpdateLogic.LATEST_URL, "https://api.github.com/repositories/1/releases/latest", true)
                .startsWith("https://api.github.com/"), "API redirect");
        fails(() -> UpdateLogic.redirectTarget(APK_URL, "https://evil.example/ChargeWatch.apk", false), "неразрешённый", "foreign host");
        fails(() -> UpdateLogic.redirectTarget(APK_URL, "http://objects.githubusercontent.com/x", false), "неразрешённый", "downgrade to http");
        fails(() -> UpdateLogic.redirectTarget(APK_URL, "//evil.example/x", false), "неразрешённый", "scheme-relative to another host");
        fails(() -> UpdateLogic.redirectTarget(UpdateLogic.LATEST_URL, APK_URL, true), "неразрешённый", "API redirect off api.github.com");
        fails(() -> UpdateLogic.redirectTarget(APK_URL, null, false), "без адреса", "no Location");
        fails(() -> UpdateLogic.redirectTarget(APK_URL, "https://exa mple.com/", false), "некорректный", "unparsable Location");

        check(UpdateLogic.httpProblem(404, true).contains("нет релиза"), "no release yet");
        check(UpdateLogic.httpProblem(404, false).contains("не найден"), "missing asset file");
        check(UpdateLogic.httpProblem(403, true).contains("ограничил"), "rate limit");
        check(UpdateLogic.httpProblem(500, true).contains("500"), "server error");
        check(UpdateLogic.networkProblem(new java.net.UnknownHostException("api.github.com")).contains("интернет"), "offline");
        check(UpdateLogic.networkProblem(new java.net.SocketTimeoutException()).contains("вовремя"), "timeout");
        check(UpdateLogic.networkProblem(new UpdateLogic.Failure("своё")).equals("своё"), "own message kept");

        // Release JSON.
        JSONArray assets = new JSONArray()
                .put(asset("notes.txt", 10, "https://github.com/FARTOFALOS/charging/releases/download/build-42/notes.txt", "uploaded"))
                .put(asset("ChargeWatch.apk", 412345, APK_URL, "uploaded"));
        UpdateLogic.Release r = UpdateLogic.parseRelease(release("build-42", assets));
        check(r.build == 42 && r.tag().equals("build-42"), "tag parsed");
        check(APK_URL.equals(r.url) && r.size == 412345, "apk asset chosen");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", 5000000000L, APK_URL, null)))).url
                == null, "over 50 MB (as a long), no state field");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", 1234, APK_URL, null)))).size
                == 1234, "missing state is accepted");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("chargewatch.apk", 1234, APK_URL, "uploaded")))).url
                == null, "name is exact");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk.zip", 1234, APK_URL, "uploaded")))).url
                == null, "no prefix match");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", 1234, APK_URL, "open")))).url
                == null, "upload not finished");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", 0, APK_URL, "uploaded")))).url
                == null, "empty file");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", "1234", APK_URL, "uploaded")))).url
                == null, "size must be a number");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", null, APK_URL, "uploaded")))).url
                == null, "size missing");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", 1234,
                APK_URL.replace("https:", "http:"), "uploaded")))).url == null, "http download url");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put(asset("ChargeWatch.apk", 1234,
                "https://objects.githubusercontent.com/x/ChargeWatch.apk", "uploaded")))).url == null, "download url not on github.com");
        check(UpdateLogic.parseRelease(release("build-42", new JSONArray().put("ChargeWatch.apk"))).url == null, "asset not an object");
        UpdateLogic.Release bare = UpdateLogic.parseRelease(release("build-43", null));
        check(bare.build == 43 && bare.url == null && bare.size == -1, "no assets array");
        check(UpdateLogic.parseRelease(release("build-44", new JSONArray().put(asset("ChargeWatch.apk", UpdateLogic.MAX_APK, APK_URL, "uploaded")))).url
                != null, "exactly 50 MB is allowed");
        fails(() -> UpdateLogic.parseRelease(release("v2.0", assets)), "build-N", "tag that is not build-N");
        fails(() -> UpdateLogic.parseRelease(release(42, assets)), "build-N", "tag that is not a string");
        fails(() -> UpdateLogic.parseRelease(new JSONObject().put("assets", assets).toString()), "build-N", "no tag");
        fails(() -> UpdateLogic.parseRelease("<html>rate limited</html>"), "непонятный", "not JSON");
        fails(() -> UpdateLogic.parseRelease("[]"), "непонятный", "JSON array");
        fails(() -> UpdateLogic.parseRelease(null), "непонятный", "no body");

        // Bounded reading.
        byte[] small = "{\"tag_name\":\"build-1\"}".getBytes(StandardCharsets.UTF_8);
        check(new String(UpdateLogic.readCapped(new ByteArrayInputStream(small), small.length), StandardCharsets.UTF_8)
                .equals("{\"tag_name\":\"build-1\"}"), "read within the cap");
        fails(() -> UpdateLogic.readCapped(new ByteArrayInputStream(new byte[20000]), 19999), "слишком большой", "over the cap");
        byte[] apk = new byte[40000];
        for (int i = 0; i < apk.length; i++) apk[i] = (byte) i;
        ByteArrayOutputStream copy = new ByteArrayOutputStream();
        UpdateLogic.copyExactly(new ByteArrayInputStream(apk), copy, apk.length, new AtomicBoolean());
        check(java.util.Arrays.equals(copy.toByteArray(), apk), "exact copy");
        fails(() -> UpdateLogic.copyExactly(new ByteArrayInputStream(apk), new ByteArrayOutputStream(), apk.length - 1, null),
                "больше", "longer than the asset");
        ByteArrayOutputStream partial = new ByteArrayOutputStream();
        fails(() -> UpdateLogic.copyExactly(new ByteArrayInputStream(apk), partial, apk.length + 1, null), "не полностью", "cut short");
        AtomicBoolean cancelled = new AtomicBoolean(true);
        fails(() -> UpdateLogic.copyExactly(new ByteArrayInputStream(apk), new ByteArrayOutputStream(), apk.length, cancelled),
                "отменена", "cancelled");

        // Certificates.
        check(UpdateLogic.sha256("abc".getBytes(StandardCharsets.US_ASCII))
                .equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), "SHA-256 vector");
        byte[] phoneKey = "certificate of the phone's debug key".getBytes(StandardCharsets.UTF_8);
        byte[] otherKey = "throwaway CI key".getBytes(StandardCharsets.UTF_8);
        byte[] thirdKey = "a second signer".getBytes(StandardCharsets.UTF_8);
        check(UpdateLogic.sameSigners(new byte[][] {phoneKey}, new byte[][] {phoneKey.clone()}), "same key");
        check(!UpdateLogic.sameSigners(new byte[][] {phoneKey}, new byte[][] {otherKey}), "other key");
        check(UpdateLogic.sameSigners(new byte[][] {phoneKey, thirdKey}, new byte[][] {thirdKey, phoneKey}), "two signers, any order");
        check(!UpdateLogic.sameSigners(new byte[][] {phoneKey, thirdKey}, new byte[][] {phoneKey}), "missing signer");
        check(!UpdateLogic.sameSigners(new byte[][] {phoneKey}, new byte[][] {phoneKey, otherKey}), "extra signer");
        check(!UpdateLogic.sameSigners(new byte[][] {phoneKey}, new byte[0][]), "unsigned archive");
        check(!UpdateLogic.sameSigners(null, new byte[][] {phoneKey}), "installed unknown");
        check(!UpdateLogic.sameSigners(new byte[][] {phoneKey}, new byte[][] {null}), "null certificate");
        check(!UpdateLogic.sameSigners(new byte[][] {new byte[0]}, new byte[][] {new byte[0]}), "empty certificates");

        // The gate before the installer.
        byte[][] ours = {phoneKey};
        check(UpdateLogic.archiveProblem("com.chargewatch", "com.chargewatch", 41, 42, ours, new byte[][] {phoneKey}) == null,
                "same package, same key, newer");
        check(UpdateLogic.SIGNATURE_MISMATCH.equals(UpdateLogic.archiveProblem("com.chargewatch", "com.chargewatch", 41, 42, ours,
                new byte[][] {otherKey})), "other key is refused");
        check(UpdateLogic.SIGNATURE_MISMATCH.equals("Подпись не совпадает: эта сборка не встанет поверх. Нужна сборка, подписанная тем же ключом."),
                "mismatch text");
        check(UpdateLogic.archiveProblem("com.chargewatch", "com.chargewatch.preview", 41, 42, ours, ours).contains("другое приложение"),
                "other package");
        check(UpdateLogic.archiveProblem("com.chargewatch", "com.evil", 41, 42, ours, ours).contains("com.evil"), "names the package");
        check(UpdateLogic.archiveProblem("com.chargewatch", null, 41, -1, ours, null).contains("повреждён"), "unreadable APK");
        check(UpdateLogic.archiveProblem("com.chargewatch", "com.chargewatch", 42, 42, ours, ours).contains("не новее"), "same build");
        check(UpdateLogic.archiveProblem("com.chargewatch", "com.chargewatch", 42, 7, ours, ours).contains("не новее"), "downgrade");
        check(UpdateLogic.SIGNATURE_MISMATCH.equals(UpdateLogic.archiveProblem("com.chargewatch", "com.chargewatch", 42, 7, ours,
                new byte[][] {otherKey})), "the key is checked before the version");

        System.out.println("Updater tests passed: " + count);
    }
}

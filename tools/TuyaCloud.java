import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Read-only Tuya OpenAPI helper (GET requests only).
 * env: TUYA_ID, TUYA_SECRET, TUYA_HOST (default https://openapi.tuyaeu.com)
 * usage: java TuyaCloud.java /v1.0/devices/<id> [/v2.0/cloud/thing/<id>/shadow/properties ...]
 */
public class TuyaCloud {
    static String id, secret, host;
    static final HttpClient http = HttpClient.newHttpClient();

    public static void main(String[] a) throws Exception {
        id = System.getenv("TUYA_ID");
        secret = System.getenv("TUYA_SECRET");
        host = System.getenv().getOrDefault("TUYA_HOST", "https://openapi.tuyaeu.com");
        String tokenJson = get("/v1.0/token?grant_type=1", "");
        String token = tokenJson.replaceAll(".*\"access_token\":\"([^\"]+)\".*", "$1");
        if (token.equals(tokenJson)) { System.out.println("TOKEN ERROR: " + tokenJson); return; }
        for (String path : a) {
            System.out.println("== " + path);
            System.out.println(get(path, token));
        }
    }

    static String get(String path, String token) throws Exception {
        String t = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String emptyHash = hex(MessageDigest.getInstance("SHA-256").digest(new byte[0]));
        String stringToSign = "GET\n" + emptyHash + "\n\n" + path;
        String str = id + token + t + nonce + stringToSign;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sign = hex(mac.doFinal(str.getBytes(StandardCharsets.UTF_8))).toUpperCase();
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(host + path)).GET()
                .header("client_id", id).header("sign", sign).header("t", t)
                .header("nonce", nonce).header("sign_method", "HMAC-SHA256");
        if (!token.isEmpty()) b.header("access_token", token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}

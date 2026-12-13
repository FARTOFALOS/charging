package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Tuya personal project on fixed hosts. Reads with GET. Writes (POST) only for a manual command the owner confirmed
 * with «Управление через облако» on; the rules for those are in CloudControl. Never log tokens or response bodies.
 */
final class CloudReader {
    private final String id, secret, host, path, devicePath, issuePath, commandsPath;
    private String token = "";
    private long renew;
    /** Set once the shadow write answers 2008: later writes in this run go straight to the v1 commands call. */
    private boolean commandsOnly;
    static final long MAX_AGE = 60000;

    CloudReader(String id, String secret, String device, boolean west) {
        if (!id.matches("[a-zA-Z0-9_-]+") || secret.isEmpty() || !device.matches("[a-zA-Z0-9_-]+"))
            throw new IllegalArgumentException();
        this.id = id;
        this.secret = secret;
        host = west ? "https://openapi-weaz.tuyaeu.com" : "https://openapi.tuyaeu.com";
        path = "/v2.0/cloud/thing/" + device + "/shadow/properties";
        devicePath = "/v1.0/devices/" + device;
        issuePath = path + "/issue";
        commandsPath = "/v1.0/iot-03/devices/" + device + "/commands";
    }

    /** Signature of a GET (empty body). */
    static String sign(String id, String token, String time, String nonce, String path, String secret) throws Exception {
        return sign(id, token, time, nonce, "GET", path, "", secret);
    }

    /**
     * Tuya's request signature: uppercase hex HMAC-SHA256(secret, client_id + access_token + t + nonce + stringToSign),
     * stringToSign = METHOD + "\n" + lowercase hex SHA-256 of the exact UTF-8 body + "\n" + "" (no signed headers)
     * + "\n" + path with its query. The token request itself signs with an empty access_token.
     */
    static String sign(String id, String token, String time, String nonce, String method, String path, String body,
                       String secret) throws Exception {
        String data = id + token + time + nonce + method + "\n" + sha256(body) + "\n\n" + path;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        StringBuilder out = new StringBuilder();
        for (byte b : mac.doFinal(data.getBytes(UTF_8))) out.append(String.format(Locale.US, "%02X", b));
        return out.toString();
    }

    static String sha256(String body) throws Exception {
        StringBuilder out = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(body.getBytes(UTF_8))) out.append(String.format(Locale.US, "%02x", b));
        return out.toString();
    }

    /** Tuya answered and refused (success false): nothing was done. {@code code} is Tuya's, or -1. */
    static final class Failure extends IOException {
        final int code;
        Failure(String message) { this(message, -1); }
        Failure(String message, int code) { super(message); this.code = code; }
    }

    /** The connection failed before the request went out: Tuya cannot have received it. */
    static final class NotSent extends IOException {
        NotSent(Throwable cause) { super("not sent", cause); }
    }

    private static JSONObject envelope(HttpsURLConnection c) throws Exception {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1;) {
                bytes.write(buf, 0, n);
                if (bytes.size() > 262144) throw new Failure("Слишком большой ответ");
            }
            return new JSONObject(bytes.toString("UTF-8"));
        }
    }

    private Failure refusal(JSONObject envelope) {
        int code = envelope.optInt("code", -1);
        if (CloudControl.tokenError(code)) renew = 0;
        return new Failure("Код Tuya " + code, code);
    }

    private JSONObject get(String endpoint, String access) throws Exception {
        HttpsURLConnection c = (HttpsURLConnection) new URL(host + endpoint).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(5000);
            String t = Long.toString(System.currentTimeMillis()), nonce = UUID.randomUUID().toString();
            c.setRequestProperty("client_id", id);
            c.setRequestProperty("t", t);
            c.setRequestProperty("nonce", nonce);
            c.setRequestProperty("sign_method", "HMAC-SHA256");
            c.setRequestProperty("sign", sign(id, access, t, nonce, endpoint, secret));
            if (!access.isEmpty()) c.setRequestProperty("access_token", access);
            int status = c.getResponseCode();
            if (status != 200) throw new Failure("HTTP " + status);
            JSONObject envelope = envelope(c);
            if (!envelope.optBoolean("success")) throw refusal(envelope);
            return envelope.getJSONObject("result");
        } finally { c.disconnect(); }
    }

    /**
     * One write. A Failure is Tuya's refusal (nothing done); NotSent means the connection failed before the request
     * left. Any other exception means Tuya may have received it: the outcome is unknown and the caller must not send
     * it again by itself. The body is streamed with a fixed length, so the HTTP stack cannot repeat it on its own.
     */
    private void post(String endpoint, String body) throws Exception {
        byte[] bytes = body.getBytes(UTF_8);
        HttpsURLConnection c = (HttpsURLConnection) new URL(host + endpoint).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(bytes.length);
            String t = Long.toString(System.currentTimeMillis()), nonce = UUID.randomUUID().toString();
            c.setRequestProperty("client_id", id);
            c.setRequestProperty("t", t);
            c.setRequestProperty("nonce", nonce);
            c.setRequestProperty("sign_method", "HMAC-SHA256");
            c.setRequestProperty("sign", sign(id, token, t, nonce, "POST", endpoint, body, secret));
            c.setRequestProperty("access_token", token);
            c.setRequestProperty("Content-Type", "application/json");
            try { c.connect(); } catch (IOException e) { throw new NotSent(e); }
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            int status = c.getResponseCode();
            if (status != 200) throw new IOException("HTTP " + status);  // it reached a server: unknown, not a refusal
            JSONObject envelope;
            try { envelope = envelope(c); }
            catch (Failure tooLarge) { throw new IOException(tooLarge.getMessage()); }  // unreadable answer: unknown
            if (!envelope.optBoolean("success")) throw refusal(envelope);
        } finally { c.disconnect(); }
    }

    /**
     * Writes one property by its code (from the station's shadow): the shadow write, or the v1 commands call when
     * Tuya answers 2008 to it. The second call is safe because 2008 is a refusal. Exceptions as in {@link #post}.
     */
    void issue(String code, Object value) throws Exception {
        String shadowBody = CloudControl.issueBody(code, value), v1Body = CloudControl.commandsBody(code, value);
        try { token(); }
        catch (Failure f) { throw f; }
        catch (Exception e) { throw new NotSent(e); }
        if (!commandsOnly) {
            try { post(issuePath, shadowBody); return; }
            catch (Failure f) { if (f.code != CloudControl.NOT_SUPPORTED) throw f; }
            commandsOnly = true;
        }
        post(commandsPath, v1Body);
    }

    /** One cloud poll: the station's online flag, then (unless it is offline) its last reported properties. */
    static final class Reading {
        final Boolean online;              // null when Tuya did not say
        final TelemetrySnapshot data;      // null when the station is offline
        final Map<String, String> codes;   // dp_id -> property code from this read; empty when not read
        final long at;                     // wall time of the read
        Reading(Boolean online, TelemetrySnapshot data) {
            this(online, data, Collections.<String, String>emptyMap(), System.currentTimeMillis());
        }
        Reading(Boolean online, TelemetrySnapshot data, Map<String, String> codes, long at) {
            this.online = online; this.data = data; this.codes = codes; this.at = at;
        }
    }

    private void token() throws Exception {
        if (System.currentTimeMillis() >= renew) {
            JSONObject grant = get("/v1.0/token?grant_type=1", "");
            token = grant.getString("access_token");
            renew = System.currentTimeMillis() + Math.max(0, grant.optLong("expire_time", 3600) - 90) * 1000;
        }
    }

    /**
     * One cloud poll: the station's online flag, then (unless it is offline) its last reported properties.
     * A failed device call or a missing flag leaves online unknown (null) instead of failing the poll.
     */
    Reading poll(String current) throws Exception {
        token();
        Boolean online = null;
        try {
            online = online(get(devicePath, token));
        } catch (Failure f) {
            if (f.getMessage().contains(String.valueOf(TRIAL_EXPIRED))) throw f;
        } catch (IOException ignored) { }
        if (Boolean.FALSE.equals(online)) return new Reading(false, null);
        return properties(online, current);
    }

    /** The shadow alone, for a command's read-back: the online flag is not asked (null). */
    Reading shadow(String current) throws Exception {
        token();
        return properties(null, current);
    }

    private Reading properties(Boolean online, String current) throws Exception {
        JSONArray properties = get(path, token).getJSONArray("properties");
        long now = System.currentTimeMillis();
        return new Reading(online, snapshot(properties, current, now), CloudControl.codes(properties), now);
    }

    /** Tuya's error code when the IoT Core trial (or paid plan) has run out. */
    static final int TRIAL_EXPIRED = 28841002;

    static Boolean online(JSONObject device) {
        for (String key : new String[] {"online", "is_online"}) {
            Object v = device.opt(key);
            if (v instanceof Boolean) return (Boolean) v;
            if ("true".equals(String.valueOf(v))) return true;
            if ("false".equals(String.valueOf(v))) return false;
        }
        return null;
    }

    /**
     * Online (1), offline (2) and restart (9) events from the device log, as {type, time} pairs.
     * The log is not documented as complete; callers treat it as a hint and ignore failures.
     */
    List<long[]> powerLog(long from, long to) throws Exception {
        token();
        // Query keys must be in this order (sorted) and unencoded, because the signature covers them as written.
        String query = devicePath + "/logs?end_time=" + to + "&query_type=1&size=50&start_time=" + from + "&type=1,2,9";
        return logEvents(get(query, token));
    }

    static List<long[]> logEvents(JSONObject result) {
        List<long[]> out = new ArrayList<>();
        JSONArray logs = result.optJSONArray("logs");
        for (int i = 0; logs != null && i < logs.length(); i++) {
            JSONObject e = logs.optJSONObject(i);
            if (e == null) continue;
            long type = e.optLong("event_id", -1), at = e.optLong("event_time", 0);
            if ((type == 1 || type == 2 || type == 9) && at > 0) out.add(new long[] {type, at});
        }
        return out;
    }

    TelemetrySnapshot read(String current) throws Exception {
        token();
        return parse(get(path, token).getJSONArray("properties"), current, System.currentTimeMillis());
    }

    static TelemetrySnapshot parse(JSONArray properties, String current, long now) throws Exception {
        TelemetrySnapshot s = snapshot(properties, current, now);
        if (s.receivedAt == 0) throw new Failure("Нет замера тока DP " + current);
        return s;
    }

    /** Like parse, but a missing current reading leaves receivedAt at 0 instead of failing. */
    static TelemetrySnapshot snapshot(JSONArray properties, String current, long now) throws Exception {
        Map<String,Object> values = new TreeMap<>();
        Map<String,Long> times = new TreeMap<>();
        for (int i = 0; i < properties.length(); i++) {
            JSONObject p = properties.getJSONObject(i);
            String dp = p.optString("dp_id", "");
            long at = p.optLong("time", 0);
            if (!dp.matches("[0-9]+") || p.isNull("value") || at <= times.getOrDefault(dp, 0L) || at > now) continue;
            values.put(dp, p.get("value"));
            times.put(dp, at);
        }
        return new TelemetrySnapshot(times.getOrDefault(current, 0L), values, times, MAX_AGE);
    }

    /**
     * Station-reported event that is new since {@code seen}: a non-zero fault bitmap or the error state.
     * Judged by the report's own time, not by freshness, because polls are minutes apart. Reports older
     * than {@code oldest} are ignored so a fault from days ago does not alarm on first start.
     */
    static boolean newProblem(TelemetrySnapshot s, String dp, long seen, long oldest, String errorState) {
        Long at = s.observedAt.get(dp);
        Object v = s.values.get(dp);
        if (at == null || v == null || at <= seen || at < oldest) return false;
        if (errorState != null) return errorState.trim().equalsIgnoreCase(String.valueOf(v).trim());
        return v instanceof Number ? ((Number) v).longValue() != 0 : !"0".equals(String.valueOf(v));
    }
}

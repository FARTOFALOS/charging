package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Tuya personal project, fixed hosts, GET only. Never log tokens or response bodies. */
final class CloudReader {
    private final String id, secret, host, path, devicePath;
    private String token = "";
    private long renew;
    static final long MAX_AGE = 60000;

    CloudReader(String id, String secret, String device, boolean west) {
        if (!id.matches("[a-zA-Z0-9_-]+") || secret.isEmpty() || !device.matches("[a-zA-Z0-9_-]+"))
            throw new IllegalArgumentException();
        this.id = id;
        this.secret = secret;
        host = west ? "https://openapi-weaz.tuyaeu.com" : "https://openapi.tuyaeu.com";
        path = "/v2.0/cloud/thing/" + device + "/shadow/properties";
        devicePath = "/v1.0/devices/" + device;
    }

    static String sign(String id, String token, String time, String nonce, String path, String secret) throws Exception {
        String body = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        String data = id + token + time + nonce + "GET\n" + body + "\n\n" + path;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        StringBuilder out = new StringBuilder();
        for (byte b : mac.doFinal(data.getBytes(UTF_8))) out.append(String.format(Locale.US, "%02X", b));
        return out.toString();
    }

    static final class Failure extends IOException {
        Failure(String message) { super(message); }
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
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) != -1;) {
                    bytes.write(buf, 0, n);
                    if (bytes.size() > 262144) throw new Failure("Слишком большой ответ");
                }
                JSONObject envelope = new JSONObject(bytes.toString("UTF-8"));
                if (!envelope.optBoolean("success")) {
                    int code = envelope.optInt("code", -1);
                    if (code == 1010 || code == 1011 || code == 1012) renew = 0;
                    throw new Failure("Код Tuya " + code);
                }
                return envelope.getJSONObject("result");
            }
        } finally { c.disconnect(); }
    }

    /** One cloud poll: the station's online flag, then (unless it is offline) its last reported properties. */
    static final class Reading {
        final Boolean online;          // null when Tuya did not say
        final TelemetrySnapshot data;  // null when the station is offline
        Reading(Boolean online, TelemetrySnapshot data) { this.online = online; this.data = data; }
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
        return new Reading(online, snapshot(get(path, token).getJSONArray("properties"), current, System.currentTimeMillis()));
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

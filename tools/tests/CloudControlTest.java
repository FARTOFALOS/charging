package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** Cloud commands: request bodies, signatures, codes, the 1 A ramp and the read-back verdict. No network. */
public class CloudControlTest {
    static int count;
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Test " + (count + 1) + ": " + what);
        count++;
    }
    static TelemetrySnapshot snap(long at, Object... kv) {
        Map<String, Object> v = new TreeMap<>(); Map<String, Long> t = new TreeMap<>();
        for (int i = 0; i < kv.length; i += 3) { v.put((String) kv[i], kv[i + 1]); t.put((String) kv[i], (Long) kv[i + 2]); }
        return new TelemetrySnapshot(at, v, t, CloudReader.MAX_AGE);
    }
    static JSONObject prop(int dp, String code, Object value) throws Exception {
        return new JSONObject().put("dp_id", dp).put("code", code).put("value", value).put("time", 1L);
    }

    public static void main(String[] args) throws Exception {
        // Bodies: "properties" is a JSON string keyed by code.
        check(CloudControl.issueBody("charge_cur_set", 12).equals("{\"properties\":\"{\\\"charge_cur_set\\\":12}\"}"),
                CloudControl.issueBody("charge_cur_set", 12));
        JSONObject body = new JSONObject(CloudControl.issueBody("work_state", "CloseCharging"));
        check(new JSONObject(body.getString("properties")).getString("work_state").equals("CloseCharging"), "string value round-trips");
        check(new JSONObject(CloudControl.issueBody("x", "a\"b\\c\n")).getString("properties").equals("{\"x\":\"a\\\"b\\\\c\\u000a\"}"),
                "quotes, backslashes and control characters escaped");
        JSONObject cmds = new JSONObject(CloudControl.commandsBody("switch", true));
        check(cmds.getJSONArray("commands").getJSONObject(0).getBoolean("value"), "v1 commands body");
        try { CloudControl.issueBody("bad code", 1); check(false, "a code with a space is refused"); }
        catch (IllegalArgumentException expected) { check(true, "a code with a space is refused"); }
        try { CloudControl.issueBody("ok", 1.5); check(false, "fractional value refused"); }
        catch (IllegalArgumentException expected) { check(true, "fractional value refused"); }

        // Signatures: GET keeps the old empty-body hash; POST hashes the exact body.
        check(CloudReader.sha256("").equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"), "sha256 of empty body");
        String get = CloudReader.sign("id", "tok", "1", "n", "/v1.0/devices/d", "secret");
        check(get.equals(CloudReader.sign("id", "tok", "1", "n", "GET", "/v1.0/devices/d", "", "secret")), "GET signature unchanged");
        String post = CloudReader.sign("id", "tok", "1", "n", "POST", "/p", "{}", "secret");
        check(!post.equals(CloudReader.sign("id", "tok", "1", "n", "POST", "/p", "{ }", "secret")), "body is part of the POST signature");
        check(post.matches("[0-9A-F]{64}"), "uppercase hex HMAC");

        // Codes come only from the shadow; a dp with two codes is dropped.
        JSONArray props = new JSONArray().put(prop(124, "work_state", "x")).put(prop(114, "charge_cur_set", 16))
                .put(prop(115, "a", 1)).put(prop(115, "b", 1)).put(new JSONObject().put("dp_id", 101).put("code", JSONObject.NULL));
        Map<String, String> codes = CloudControl.codes(props);
        check("work_state".equals(codes.get("124")) && "charge_cur_set".equals(codes.get("114")), "codes by dp");
        check(!codes.containsKey("115") && !codes.containsKey("101"), "conflicting or missing codes are not guessed");

        // Ramp: lowering while charging goes 1 A per write; raising or idle is one write.
        check(Arrays.equals(CloudControl.steps(16, 12, true, 8, 16), new int[] {15, 14, 13, 12}), "16 -> 12 while charging");
        check(Arrays.equals(CloudControl.steps(16, 12, false, 8, 16), new int[] {12}), "idle: one write");
        check(Arrays.equals(CloudControl.steps(10, 14, true, 8, 16), new int[] {14}), "raising: one write");
        check(CloudControl.steps(12, 12, true, 8, 16).length == 0, "nothing to do");
        check(Arrays.equals(CloudControl.steps(32, 14, true, 8, 16), new int[] {16, 15, 14}), "never above the cap");
        int[] down = CloudControl.steps(16, 4, true, 8, 16);
        check(down.length == 8 && down[7] == 8, "clamped to the minimum");
        check(CloudControl.steps(0, 12, true, 8, 16) == null, "unknown setting: refuse");

        // Read-back: only the station's own newer report confirms.
        long sent = 1000000;
        TelemetrySnapshot before = snap(sent - 60000, "114", 16, sent - 600000L, "101", "charing", sent - 600000L, "105", 160, sent - 10000L);
        TelemetrySnapshot same = snap(sent + 5000, "114", 16, sent - 600000L, "101", "charing", sent - 600000L, "105", 160, sent - 10000L);
        TelemetrySnapshot set15 = snap(sent + 5000, "114", 15, sent + 3000L, "101", "charing", sent - 600000L, "105", 160, sent - 10000L);
        check(CloudControl.verify(CloudControl.Kind.VALUE, "114", 15, before, same, sent, "101", "105", 10, 3) == CloudControl.Verdict.PENDING,
                "no new report: pending");
        check(CloudControl.verify(CloudControl.Kind.VALUE, "114", 15, before, set15, sent, "101", "105", 10, 3) == CloudControl.Verdict.CONFIRMED,
                "new report with the value: confirmed");
        check(CloudControl.verify(CloudControl.Kind.VALUE, "114", 14, before, set15, sent, "101", "105", 10, 3) == CloudControl.Verdict.PENDING,
                "new report with another value: pending");
        TelemetrySnapshot stale = snap(sent + 5000, "114", 15, sent - 120000L, "101", "charing", sent - 600000L);
        check(CloudControl.verify(CloudControl.Kind.VALUE, "114", 15, null, stale, sent, "101", "105", 10, 3) == CloudControl.Verdict.PENDING,
                "a report older than the write is not a confirmation");
        TelemetrySnapshot stopped = snap(sent + 15000, "101", "connect", sent + 9000L, "105", 160, sent - 10000L);
        check(CloudControl.verify(CloudControl.Kind.STOP, "124", "CloseCharging", before, stopped, sent, "101", "105", 10, 3)
                == CloudControl.Verdict.CONFIRMED, "stop: state left charging");
        TelemetrySnapshot noCurrent = snap(sent + 15000, "101", "charing", sent - 600000L, "105", 0, sent + 8000L);
        check(CloudControl.verify(CloudControl.Kind.STOP, "124", "CloseCharging", before, noCurrent, sent, "101", "105", 10, 3)
                == CloudControl.Verdict.CONFIRMED, "stop: current below the threshold");
        TelemetrySnapshot started = snap(sent + 15000, "101", "charing", sent + 7000L);
        TelemetrySnapshot idle = snap(sent - 60000, "101", "connect", sent - 600000L);
        check(CloudControl.verify(CloudControl.Kind.START, "124", "OpenCharging", idle, started, sent, "101", "105", 10, 3)
                == CloudControl.Verdict.CONFIRMED, "start: state became charging");
        check(CloudControl.verify(CloudControl.Kind.START, "124", "OpenCharging", idle, idle, sent, "101", "105", 10, 3)
                == CloudControl.Verdict.PENDING, "start: no change is pending");
        check(CloudControl.kind("124", "OpenCharging") == CloudControl.Kind.START && CloudControl.kind("124", "CloseCharging") == CloudControl.Kind.STOP
                && CloudControl.kind("114", 12) == CloudControl.Kind.VALUE, "kinds");

        // Before sending: Tuya must say online now and return properties.
        check(CloudControl.offlineRefusal(false, before) != null && CloudControl.offlineRefusal(null, before) != null
                && CloudControl.offlineRefusal(true, null) != null && CloudControl.offlineRefusal(true, before) == null, "online check");
        check(CloudControl.charging(before, "101", "105", 10, 3) && !CloudControl.notCharging(before, "101", "105", 10, 3), "charging by state");
        check(CloudControl.errorText(1106).contains("права"), "permission error explains what to do");
        check(CloudControl.VERIFY_AT[CloudControl.VERIFY_AT.length - 1] == 45000 && CloudControl.STEP_MS == 8000, "timings");
        System.out.println("Cloud control tests passed: " + count);
    }
}

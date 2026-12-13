package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;

public class CloudReaderTest {
    static int count;
    static void check(boolean ok) {
        if (!ok) throw new AssertionError("Test " + (count+1));
        count++;
    }
    static JSONObject dp(int id, long time, Object value) throws Exception {
        return new JSONObject().put("dp_id", id).put("time", time).put("value", value);
    }
    public static void main(String[] args) throws Exception {
        check(CloudReader.sign("id", "token", "123", "nonce", "/path", "test-secret")
                .equals("ED3DE3B9D841FD2203C119C7DC04407A4C00D36A5056638E142025FEDB266298"));
        long now = 1700000000000L;
        JSONArray response = new JSONArray().put(dp(105, now-10000, 162)).put(dp(105, now-20000, 0))
                .put(dp(102, now-60000, 2300)).put(dp(109, now+100, 999)).put(dp(110, now, 315));
        TelemetrySnapshot r = CloudReader.parse(response, "105", now);
        check(r.receivedAt == now-10000);
        check(r.number("105", 10, now) == 16.2);
        check(Double.isNaN(r.number("102", 10, now)));
        check(Double.isNaN(r.number("109", 10, now)));
        check(r.number("110", 10, now) == 31.5);
        check(!CloudReader.parse(response, "105", now+50000).isFresh(now+50000));
        try { CloudReader.parse(response, "999", now); throw new AssertionError(); }
        catch (CloudReader.Failure expected) { count++; }
        try { new CloudReader("id", "secret", "../devices", false); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { count++; }
        CurrentDrop drop = new CurrentDrop(6000, 60000);
        drop.measure(r.receivedAt, 16.2, 3);
        check(drop.measure(now, 0, 3) == CurrentDrop.Event.FIRST_LOW);
        check(drop.measure(now, 0, 3) == CurrentDrop.Event.NONE);
        check(drop.measure(now+10000, 0, 3) == CurrentDrop.Event.LOW_WITH_REPLIES);
        CloudSchedule scheduler = new CloudSchedule();
        int polls = 0;
        for (long tick=0; tick<86400000; tick+=1000) {
            if (scheduler.begin(tick)) { polls++; scheduler.result(tick, true); }
        }
        check(polls == 144);
        scheduler = new CloudSchedule();
        check(scheduler.begin(0));
        scheduler.refresh();
        check(!scheduler.begin(9999) && scheduler.begin(10000));
        check(!scheduler.begin(20000));
        scheduler.confirm(21000);
        check(!scheduler.begin(30999) && scheduler.begin(31000));
        check(!scheduler.result(31100, false));
        check(!scheduler.begin(41000) && scheduler.begin(41100));
        check(scheduler.result(41200, false));
        check(!scheduler.begin(52000));
        check(!scheduler.begin(71199) && scheduler.begin(71200));
        check(!scheduler.result(71300, false));
        check(!scheduler.begin(131299) && scheduler.begin(131300));
        check(!scheduler.result(131350, true));
        check(!scheduler.begin(731299) && scheduler.begin(731300));
        check(!scheduler.result(731400, false));
        check(scheduler.begin(741400) && scheduler.result(741500, false));
        scheduler.local();
        check(scheduler.begin(752000));
        check(!scheduler.result(752100, false));
        System.out.println("Cloud tests passed: " + count);
    }
}

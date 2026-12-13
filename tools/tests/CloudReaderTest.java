package com.chargewatch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.List;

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
        check(polls == 48);                                            // every 30 minutes
        long P = CloudSchedule.PERIOD;
        check(P == 1800000L);
        scheduler = new CloudSchedule();
        check(scheduler.begin(0));
        scheduler.refresh();
        check(!scheduler.begin(9999) && scheduler.begin(10000));
        check(!scheduler.begin(20000));
        check(scheduler.next() == 10000 + P);
        scheduler.confirm(21000);
        check(!scheduler.begin(30999) && scheduler.begin(31000));
        check(!scheduler.result(31100, false));                       // first failure: one quick retry
        check(!scheduler.begin(41000) && scheduler.begin(41100));
        check(scheduler.result(41200, false));                        // second failure: report once
        check(!scheduler.begin(52000));
        long t = 41200 + P;
        check(!scheduler.begin(t - 1) && scheduler.begin(t));          // then the normal 30 minutes
        check(!scheduler.result(t + 100, false));                     // no second report for the same gap
        t += 100 + P;
        check(!scheduler.begin(t - 1) && scheduler.begin(t));
        check(!scheduler.result(t + 50, true));
        check(!scheduler.begin(t + P - 1) && scheduler.begin(t + P));  // success keeps the 30-minute rhythm
        t += P;
        check(!scheduler.result(t + 100, false));
        check(scheduler.begin(t + 10100) && scheduler.result(t + 10200, false));
        scheduler.local();
        check(scheduler.begin(t + 20800));
        check(!scheduler.result(t + 20900, false));
        // A station that stays down all day costs ~48 polls, not a burst of retries.
        scheduler = new CloudSchedule();
        polls = 0;
        for (long tick=0; tick<86400000; tick+=1000) {
            if (scheduler.begin(tick)) { polls++; scheduler.result(tick, false); }
        }
        check(polls >= 48 && polls <= 50);
        // Idle station: current reported an hour ago still parses, with no current freshness.
        JSONArray idle = new JSONArray().put(dp(105, now-3600000L, 0)).put(dp(101, now-3600000L, "connect"));
        TelemetrySnapshot quiet = CloudReader.snapshot(idle, "105", now);
        check(quiet.receivedAt == now-3600000L && Double.isNaN(quiet.number("105", 10, now)));
        check(CloudReader.snapshot(new JSONArray(), "105", now).receivedAt == 0);
        // A fault reported 5 minutes ago is still news if we have not seen it.
        JSONArray faulty = new JSONArray().put(dp(10, now-300000, 4)).put(dp(101, now-300000, "error"));
        TelemetrySnapshot f = CloudReader.snapshot(faulty, "105", now);
        long horizon = now - 6*3600000L;
        check(CloudReader.newProblem(f, "10", 0, horizon, null));
        check(!CloudReader.newProblem(f, "10", now-300000, horizon, null));       // already seen
        check(CloudReader.newProblem(f, "101", 0, horizon, "error"));
        check(!CloudReader.newProblem(f, "101", 0, horizon, "charing"));
        JSONArray old = new JSONArray().put(dp(10, now-7*3600000L, 4));
        check(!CloudReader.newProblem(CloudReader.snapshot(old, "105", now), "10", 0, horizon, null)); // days-old fault on first start
        JSONArray cleared = new JSONArray().put(dp(10, now-1000, 0));
        check(!CloudReader.newProblem(CloudReader.snapshot(cleared, "105", now), "10", 0, horizon, null));
        check(CloudReader.newProblem(f, "101", 0, horizon, " Error "));            // owner's error state: trimmed, any case
        // A confirmation poll comes sooner than the 30 minutes, never later.
        scheduler = new CloudSchedule();
        check(scheduler.begin(0) && !scheduler.result(100, true));
        scheduler.delay(100, 240000);
        check(!scheduler.begin(240099) && scheduler.begin(240100));
        scheduler.delay(240100, 2400000);                               // 40 min is later than the period: ignored
        check(!scheduler.begin(240100 + P - 1) && scheduler.begin(240100 + P));
        // Online flag: either key, booleans or strings; anything else is unknown.
        check(Boolean.TRUE.equals(CloudReader.online(new JSONObject().put("online", true))));
        check(Boolean.FALSE.equals(CloudReader.online(new JSONObject().put("is_online", "false"))));
        check(CloudReader.online(new JSONObject().put("online", JSONObject.NULL)) == null);
        check(CloudReader.online(new JSONObject()) == null);
        // Device log: only online, offline and restart events with a time.
        JSONObject logs = new JSONObject().put("logs", new JSONArray()
                .put(new JSONObject().put("event_id", 2).put("event_time", 1000))
                .put(new JSONObject().put("event_id", 7).put("event_time", 2000))
                .put(new JSONObject().put("event_id", 9).put("event_time", 3000))
                .put(new JSONObject().put("event_id", 1)));
        List<long[]> events = CloudReader.logEvents(logs);
        check(events.size() == 2 && events.get(0)[0] == 2 && events.get(1)[1] == 3000);
        check(CloudReader.logEvents(new JSONObject()).isEmpty());
        System.out.println("Cloud tests passed: " + count);
    }
}

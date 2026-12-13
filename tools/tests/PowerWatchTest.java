package com.chargewatch;

import java.util.*;

public class PowerWatchTest {
    static int count;
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Test " + (count+1) + ": " + what);
        count++;
    }
    static final long MIN = 60000, H = 3600000;
    static List<Long> at(long... t) { List<Long> l = new ArrayList<>(); for (long x : t) l.add(x); return l; }

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Kiev"));
        long t0 = 1765620000000L; // 2025-12-13 12:00 Kyiv
        PowerWatch w = new PowerWatch();

        check(w.update(t0, true, at(t0 - MIN)) == PowerWatch.Event.NONE, "first online is not news");
        check(w.update(t0 + 10*MIN, true, at()) == PowerWatch.Event.NONE, "still online");

        // Power off at ~12:13; Tuya flags it ~2.5 min later; our poll at 12:20 sees it.
        check(w.update(t0 + 20*MIN, false, at()) == PowerWatch.Event.LOST, "offline -> LOST");
        PowerWatch.Outage o = w.current;
        check(o.lostFrom == t0 + 10*MIN && o.lostTo == t0 + 20*MIN - PowerWatch.TUYA_OFFLINE_DELAY, "loss window");
        check(w.lostText(t0 + 20*MIN).contains("между 12:10 и 12:17"), w.lostText(t0 + 20*MIN));
        check(w.update(t0 + 30*MIN, false, at()) == PowerWatch.Event.NONE, "no repeat while out");

        // Power back ~14:28; station reports all DPs at 14:29:30; poll at 14:30 sees it online.
        long report = t0 + 2*H + 29*MIN + 30000;
        check(w.update(t0 + 2*H + 30*MIN, true, at(t0 - MIN, report, report + 5000)) == PowerWatch.Event.BACK, "online -> BACK");
        PowerWatch.Outage done = w.log.get(0);
        check(done.backTo == report, "back upper bound is the first new report");
        check(done.backFrom == report - PowerWatch.BOOT_DELAY, "back lower bound is boot time before it");
        long d = done.duration();
        check(d > 2*H && d < 2*H + 20*MIN, "duration about 2 h 15 min: " + d);
        check(w.backText().startsWith("Свет вернулся около 14:29") && w.backText().contains("Без света около 2 ч"), w.backText());
        check(w.typicalOutage() == 0 && w.typicalUptime() == 0, "no averages from one outage");

        // Two more outages, ~5 h apart, ~1 h long, seen over the LAN on return.
        long t = t0 + 2*H + 30*MIN;
        for (int i = 0; i < 2; i++) {
            t += 5*H;
            check(w.update(t - 10*MIN, true, at()) == PowerWatch.Event.NONE, "online before outage " + i);
            check(w.update(t, false, at()) == PowerWatch.Event.LOST, "outage " + i);
            t += H;
            check(w.update(t, true, Collections.singletonList(t)) == PowerWatch.Event.BACK, "LAN return " + i);
        }
        check(w.log.size() == 3, "three outages logged");
        long typical = w.typicalOutage(), up = w.typicalUptime();
        check(typical > 50*MIN && typical < 2*H, "typical outage " + typical);
        check(up > 4*H && up < 6*H, "typical uptime " + up);
        check(w.backText().contains("следующее отключение ориентировочно около"), w.backText());
        w.update(t + 5*H, false, at());
        check(w.lostText(t + 5*H).contains("ориентировочно свет вернётся около") && w.lostText(t + 5*H).contains("Свет был"), w.lostText(t + 5*H));

        // Survives a restart mid-outage.
        PowerWatch r = PowerWatch.load(w.save());
        check(r.state == -1 && r.current != null && r.log.size() == 3, "restored mid-outage");
        check(r.update(t + 6*H, true, at(t + 6*H - MIN)) == PowerWatch.Event.BACK, "restored watch reports BACK");
        check(PowerWatch.load("garbage").state == 0 && PowerWatch.load("").log.isEmpty(), "bad saved state is ignored");

        // App started during an outage: loss time unknown, said honestly.
        PowerWatch cold = new PowerWatch();
        check(cold.update(t0, false, at()) == PowerWatch.Event.LOST, "cold start offline");
        check(cold.lostText(t0).contains("Свет пропал до"), cold.lostText(t0));

        // Log is bounded.
        PowerWatch many = new PowerWatch(); long x = t0;
        for (int i = 0; i < 60; i++) { many.update(x, true, at()); x += H; many.update(x, false, at()); x += H; many.update(x, true, at(x)); }
        check(many.log.size() == PowerWatch.KEEP, "log keeps " + PowerWatch.KEEP);

        System.out.println("Power watch tests passed: " + count);
    }
}

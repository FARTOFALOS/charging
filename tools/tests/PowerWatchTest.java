package com.chargewatch;

import java.util.*;

public class PowerWatchTest {
    static int count;
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Test " + (count+1) + ": " + what);
        count++;
    }
    static final long S = 1000, MIN = 60000, H = 3600000;
    static List<Long> at(long... t) { List<Long> l = new ArrayList<>(); for (long x : t) l.add(x); return l; }
    static List<long[]> log(long[]... e) { return Arrays.asList(e); }
    static final PowerWatch.Event NONE = PowerWatch.Event.NONE, SUSPECT = PowerWatch.Event.SUSPECT,
            LOST = PowerWatch.Event.LOST, BACK = PowerWatch.Event.BACK;

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Kiev"));
        long t0 = 1765620000000L; // 2025-12-13 12:00 Kyiv
        PowerWatch w = new PowerWatch();

        check(w.update(t0, true, at(t0 - MIN), true) == NONE, "first online is not news");
        check(w.lastOnline == t0 - MIN, "a fresh report proves it was alive then");
        check(w.update(t0 + 10*MIN, true, at(), true) == NONE, "still online");
        check(w.lastOnline == t0 + 10*MIN - PowerWatch.TUYA_OFFLINE_MAX, "cloud 'online' only proves alive 225 s earlier");

        // A modem blip: one offline poll, then online again. No outage.
        check(w.update(t0 + 20*MIN, false, at(), true) == SUSPECT, "first offline is only a suspicion");
        check(w.current == null, "no outage on a suspicion");
        check(w.update(t0 + 24*MIN, true, at(), true) == NONE, "back online after a blip is not news");
        check(w.log.isEmpty() && w.state == 1, "blip leaves no trace");

        // Power off ~12:30; polls at 12:40 and 12:44 confirm.
        check(w.update(t0 + 34*MIN, true, at(), true) == NONE, "online at 12:34");
        check(w.update(t0 + 40*MIN, false, at(), true) == SUSPECT, "offline at 12:40");
        check(w.update(t0 + 44*MIN, false, at(), true) == LOST, "confirmed at 12:44");
        PowerWatch.Outage o = w.current;
        check(o.lostFrom == t0 + 34*MIN - PowerWatch.TUYA_OFFLINE_MAX, "loss not before the last proof of life");
        check(o.lostTo == t0 + 40*MIN - PowerWatch.TUYA_OFFLINE_MIN, "loss at least 90 s before Tuya said offline");
        check(w.lostText(t0 + 44*MIN).contains("между 12:30 и 12:38"), w.lostText(t0 + 44*MIN));
        check(w.update(t0 + 54*MIN, false, at(), true) == NONE, "no repeat while out");

        // Offline polls until 14:24; power back ~14:28, first report 14:29:30, poll at 14:34.
        for (long m = 64; m <= 144; m += 10) w.update(t0 + m*MIN, false, at(), true);
        long report = t0 + 2*H + 29*MIN + 30*S;
        check(w.update(t0 + 2*H + 34*MIN, true, at(t0 - MIN, report, report + 5*S), true) == BACK, "online -> BACK");
        PowerWatch.Outage done = w.log.get(0);
        check(done.backTo == report, "back no later than the first new report");
        check(done.backFrom == t0 + 2*H + 24*MIN - PowerWatch.BOOT_DELAY, "back no earlier than boot time before the last offline poll");
        check(w.backText(t0 + 3*H).startsWith("Свет вернулся между 14:21 и 14:29"), w.backText(t0 + 3*H));

        // Tuya's device log narrows both windows and shows a restart.
        w.refine(done, log(new long[] {2, t0 + 38*MIN}, new long[] {9, t0 + 2*H + 28*MIN + 50*S},
                new long[] {1, t0 + 2*H + 29*MIN}, new long[] {1, t0 + 10*MIN}));
        check(done.lostFrom == t0 + 38*MIN - PowerWatch.TUYA_OFFLINE_MAX && done.lostTo == t0 + 38*MIN - PowerWatch.TUYA_OFFLINE_MIN,
                "offline event narrows the loss to 90-225 s before it");
        check(done.backTo == t0 + 2*H + 29*MIN && done.backFrom == t0 + 2*H + 29*MIN - PowerWatch.BOOT_DELAY, "online event narrows the return");
        check(done.restart == 1 && w.backText(t0 + 3*H).contains("перезагружалась"), w.backText(t0 + 3*H));
        check(done.precise(), "narrowed outage counts for averages");
        long d = done.duration();
        check(d > 1*H + 50*MIN && d < 1*H + 56*MIN, "duration about 1 h 53 min: " + d);
        PowerWatch.Outage copy = PowerWatch.Outage.of(jsonOf(done));
        w.refine(copy, log(new long[] {2, t0 - 5*H}, new long[] {1, t0 + 5*H}));
        check(copy.lostTo == done.lostTo && copy.backTo == done.backTo && copy.restart == 0, "events outside the outage are ignored");
        check(w.typicalOutage() == 0 && w.typicalUptime() == 0, "no averages from one outage");

        // Two more outages, ~5 h apart, ~1 h long, seen over the LAN on return (exact times).
        long t = t0 + 2*H + 34*MIN;
        for (int i = 0; i < 2; i++) {
            t += 5*H;
            check(w.update(t - 10*MIN, true, at(), true) == NONE, "online before outage " + i);
            check(w.update(t - 5*MIN, false, at(), true) == SUSPECT && w.update(t, false, at(), true) == LOST, "outage " + i);
            t += H;
            check(w.update(t - 10*MIN, false, at(), true) == NONE, "still out " + i);
            check(w.update(t, true, at(), false) == BACK, "LAN return " + i);
            check(w.log.get(w.log.size() - 1).backTo == t, "LAN return is exact at the top");
        }
        check(w.log.size() == 3, "three outages logged");
        long typical = w.typicalOutage(), up = w.typicalUptime();
        check(typical > 50*MIN && typical < 2*H, "typical outage " + typical);
        check(up > 4*H && up < 6*H, "typical uptime " + up);
        check(w.backText(t).contains("следующее отключение ориентировочно около"), w.backText(t));
        w.update(t + 5*H, false, at(), true);
        check(w.update(t + 5*H + 4*MIN, false, at(), true) == LOST, "fourth outage");
        String lost = w.lostText(t + 5*H + 4*MIN);
        check(lost.contains("ориентировочно свет вернётся около") && lost.contains("Свет был"), lost);

        // Overdue: once, after max(6 h, twice the usual).
        check(!w.overdue(t + 7*H), "not overdue after 2 h");
        check(w.overdue(t + 12*H), "overdue after 7 h");
        check(!w.overdue(t + 13*H), "overdue said only once");
        check(w.overdueText(t + 13*H).contains("модем"), w.overdueText(t + 13*H));

        // Survives a restart mid-outage, with the overdue flag.
        PowerWatch r = PowerWatch.load(w.save());
        check(r.state == -1 && r.current != null && r.log.size() == 3 && r.current.overdueSent, "restored mid-outage");
        check(r.log.get(0).restart == 1, "restart flag restored");
        check(r.update(t + 14*H, true, at(t + 14*H - MIN), true) == BACK, "restored watch reports BACK");
        check(PowerWatch.load("garbage").state == 0 && PowerWatch.load("").log.isEmpty(), "bad saved state is ignored");
        PowerWatch s = new PowerWatch(); s.update(t0, true, at(), true); s.update(t0 + 10*MIN, false, at(), true);
        check(PowerWatch.load(s.save()).update(t0 + 14*MIN, false, at(), true) == LOST, "a suspicion survives a restart");

        // Imprecise outages (app started mid-outage, or wide windows) stay out of the averages.
        PowerWatch cold = new PowerWatch();
        check(cold.update(t0, false, at(), true) == SUSPECT && cold.update(t0 + 4*MIN, false, at(), true) == LOST, "cold start offline");
        check(cold.current.lostFrom == 0 && cold.lostText(t0 + 4*MIN).contains("Свет пропал до"), cold.lostText(t0 + 4*MIN));
        cold.update(t0 + H, true, at(), false);
        check(!cold.log.get(0).precise() && !cold.backText(t0 + H).contains("Без света"), "unknown start: no duration claimed");
        PowerWatch med = new PowerWatch(); long m = t0;
        long[] lens = {60, 62, 64, 600};  // one 10 h outage must not drag the typical length
        for (long len : lens) {
            med.update(m, true, at(), false); med.update(m + MIN, false, at(), true); med.update(m + 5*MIN, false, at(), true);
            m += len*MIN; med.update(m - 5*MIN, false, at(), true); med.update(m, true, at(), false); m += 5*H;
        }
        long typ = med.typicalOutage();
        check(typ > 55*MIN && typ < 70*MIN, "median ignores one long outage: " + typ);

        // Log is bounded.
        PowerWatch many = new PowerWatch(); long x = t0;
        for (int i = 0; i < 60; i++) {
            many.update(x, true, at(), false); x += H; many.update(x, false, at(), true); many.update(x + 4*MIN, false, at(), true);
            x += H; many.update(x, true, at(), false);
        }
        check(many.log.size() == PowerWatch.KEEP, "log keeps " + PowerWatch.KEEP);

        System.out.println("Power watch tests passed: " + count);
    }

    static org.json.JSONObject jsonOf(PowerWatch.Outage o) {
        try { return o.json(); } catch (Exception e) { throw new RuntimeException(e); }
    }
}

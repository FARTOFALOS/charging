package com.chargewatch;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * «Постоянная мощность» (ConstantPower): a simulated station and grid, 1-second ticks, a voltage reading every 5 s,
 * a command applied by the station 2 s after it is queued. Run by tools/tests/test-cloud.sh.
 */
public class ConstantPowerTest {
    static int checks, failures;
    static void check(boolean ok, String what) {
        checks++;
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) failures++;
    }

    /** Station, car and grid: U = u0 - r * I (+ noise); the car takes what is set unless follow is false. */
    static final class Sim {
        final ConstantPower cp = new ConstantPower();
        final ConstantPower.Input in = base();
        final Random rnd;
        long t = 10_000_000L;
        double u0 = 198, r, noise;
        boolean follow = true, feed = true, apply = true;
        double gap;   // the car takes the setpoint minus this many amps (owner 18.12: set 28 A, the car follows with a gap)
        Car car;      // when set: the car's current from the setpoint and time, every second
        int pending = -1;
        long applyAt;
        final List<long[]> cmds = new ArrayList<>();   // {time, from, to}
        ConstantPower.Decision last;
        int deepCuts; // cuts that put the setpoint more than 2 A below the car's current (31.12: the station trips)
        Sim(long seed) { rnd = new Random(seed); }
        Sim() { this(1); }
        double volts() { return u0 - r * (follow ? in.set : in.amps) + (noise > 0 ? (rnd.nextDouble() * 2 - 1) * noise : 0); }
        void run(long ms) {
            long end = t + ms;
            while (t < end) {
                t += 1000;
                if (pending >= 0 && t >= applyAt) {
                    in.set = pending;
                    if (follow) in.amps = Math.max(0, pending - gap);
                    pending = -1;
                    in.busy = false;
                }
                if (car != null) in.amps = car.amps(t, in.set);
                if (feed && (t / 1000) % 5 == 0) cp.voltage(t, volts());
                last = cp.decide(t, in);
                if (last.amps >= 0) {
                    cmds.add(new long[]{t, in.set, last.amps});
                    if (in.charging && last.amps < in.set && last.amps < in.amps - 2 - 1e-6) deepCuts++;
                    cp.sent(t);
                    if (apply) { pending = last.amps; applyAt = t + 2000; in.busy = true; }
                }
            }
        }
        int commandsSince(int from) { return cmds.size() - from; }
        long minInterval(int from) {
            long min = Long.MAX_VALUE;
            for (int i = Math.max(1, from + 1); i < cmds.size(); i++) min = Math.min(min, cmds.get(i)[0] - cmds.get(i - 1)[0]);
            return min;
        }
        boolean singleSteps() { return stepsWithin(1); }
        /** Every command raises the setpoint by 1 A, or lowers it (by any amount: the whole excess at once). */
        boolean stepsWithin(int down) {
            for (long[] c : cmds) {
                long d = c[2] - c[1];
                if (d != 1 && !(d < 0 && d >= -down)) return false;
            }
            return true;
        }
        int maxSet() { int m = in.set; for (long[] c : cmds) m = (int) Math.max(m, c[2]); return m; }
        int minSet() { int m = in.set; for (long[] c : cmds) m = (int) Math.min(m, c[2]); return m; }
    }

    /**
     * 31.12 16:42: the car limits itself at set - 6 A, at unlockAt takes set + 0.7 A, and then follows a new setpoint 5 s
     * later. The station trips when its setpoint stands 3 A or more below the current (a model of the two logged faults).
     */
    static final class TripCar implements Car {
        final long unlockAt, lag; int held = -1, seen = -1; long seenAt; boolean tripped;
        TripCar(long unlockAt, long lag) { this.unlockAt = unlockAt; this.lag = lag; }
        public double amps(long t, int set) {
            if (held < 0) held = seen = set;
            if (set != seen) { seen = set; seenAt = t; }
            if (t - seenAt >= lag) held = seen;
            double a = t < unlockAt ? held - 6.1 : held + 0.7;
            if (a - set >= 3) tripped = true;
            return a;
        }
    }

    interface Car { double amps(long t, int set); }

    /**
     * The owner's car on a sagging grid (18.12 and 27.12): from the start of a charge it takes 14 A whatever the setpoint,
     * until the setpoint stands `respond` A or more above the setpoint it started with; from then on it follows the setpoint
     * minus `gap` (log 27.12: set 28 → 21.7 A, set 27 → 20.8 A). After `unlockMs` it lifts its limit and takes the whole
     * setpoint (19.12 13:42: 20.9 → 27.8 A at once).
     */
    static final class LimitedCar implements Car {
        final long start, unlockMs; final int s0, respond; final double gap;
        boolean released;
        LimitedCar(long start, int s0, int respond, double gap, long unlockMs) {
            this.start = start; this.s0 = s0; this.respond = respond; this.gap = gap; this.unlockMs = unlockMs;
        }
        public double amps(long t, int set) {
            if (t - start >= unlockMs) return set;
            if (set >= s0 + respond) released = true;
            return released ? Math.max(0, set - gap) : Math.min(14, set);
        }
    }

    /** Minutes until the car takes the need (±0.6 A), -1 if never within the run; plus what the regulator said. */
    static final class Run {
        double minutesToTarget = -1; boolean saidLimited; int maxSet; int commands; double jumpA; int cutTo = -1; double maxKwAfterUnlock; long cutAfterMs = -1; double finalA; int deepCuts;
    }

    static Run limitedRun(int respond, long unlockMs, long runMs) {
        Sim s = warm(195, 20, 4.2);                       // idle preset left 20 A (≈ 4.2 kW at 195 V): the car starts there
        LimitedCar car = new LimitedCar(s.t, 20, respond, 6, unlockMs);
        s.follow = false; s.car = car; s.in.amps = 14;
        Run r = new Run();
        double need = 4200 / 195.0;
        long start = s.t;
        double before = Double.NaN;
        while (s.t - start < runMs) {
            s.run(1000);
            if (r.minutesToTarget < 0 && Math.abs(s.in.amps - need) < 0.6) r.minutesToTarget = (s.t - start) / 60000.0;
            if (s.last.reason == ConstantPower.Reason.CAR_LIMITED) r.saidLimited = true;
            if (s.t - start == unlockMs - 1000) before = s.in.amps;
            if (s.t - start == unlockMs && Double.isFinite(before)) r.jumpA = s.in.amps - before;
            if (s.t - start > unlockMs) r.maxKwAfterUnlock = Math.max(r.maxKwAfterUnlock, s.in.amps * 195 / 1000);
            if (s.t - start >= unlockMs && r.cutTo < 0 && !s.cmds.isEmpty() && s.cmds.get(s.cmds.size() - 1)[0] >= start + unlockMs)
                { r.cutTo = (int) s.cmds.get(s.cmds.size() - 1)[2]; r.cutAfterMs = s.cmds.get(s.cmds.size() - 1)[0] - start - unlockMs; }
        }
        r.maxSet = s.maxSet(); r.commands = s.cmds.size(); r.finalA = s.in.amps; r.deepCuts = s.deepCuts;
        return r;
    }

    static String describe(Run r) {
        return String.format(java.util.Locale.US, "to target %.0f min, said «не берёт» %s, max set %d A, %d commands, unlock jump +%.1f A, max %.1f kW after unlock, first cut after unlock to %d A, %d s after the jump",
                r.minutesToTarget, r.saidLimited, r.maxSet, r.commands, r.jumpA, r.maxKwAfterUnlock, r.cutTo, r.cutAfterMs / 1000);
    }

    static ConstantPower.Input base() {
        ConstantPower.Input in = new ConstantPower.Input();
        in.on = true; in.targetKw = 4.0; in.lineLimit = 32; in.control = true;
        in.min = 8; in.max = 32; in.fresh = true; in.set = 18; in.amps = 18; in.charging = true;
        return in;
    }

    /** A regulator that has seen a minute of readings at u0 and holds set: one decision away from acting. */
    static Sim warm(double u0, int set, double kw) {
        Sim s = new Sim();
        s.u0 = u0; s.in.set = set; s.in.amps = set; s.in.targetKw = kw;
        s.in.on = false;
        s.run(60000);
        s.in.on = true;
        return s;
    }

    static ConstantPower.Reason once(Sim s) {
        int before = s.cmds.size();
        s.run(1000);
        return s.cmds.size() == before ? s.last.reason : ConstantPower.Reason.STEP;
    }

    public static void main(String[] args) {
        if (args.length > 0 && "car".equals(args[0])) {
            for (int respond : new int[]{4, 8, 10, 12})
                System.out.println("respond +" + respond + " A: " + describe(limitedRun(respond, 40 * 60000L, 60 * 60000L)));
            return;
        }
        check("Цель 4,0 кВт".equals(ConstantPower.head(4.0)), "head: «Цель 4,0 кВт»");
        check(ConstantPower.amps(4.0, 198, 8, 32) == 20 && ConstantPower.amps(4.0, 230, 8, 32) == 17, "estimate: 4 kW = 20 A at 198 V, 17 A at 230 V");

        // --- the owner's rule (19.12): once a minute, ONE command straight to what is needed, up or down
        Sim up = warm(198, 16, 4.0);
        up.run(1000);
        check(up.cmds.size() == 1 && up.cmds.get(0)[2] == 20, "16 A, need 20.2 A: one command straight to 20 A (got " + up.in.set + ")");
        up.run(10 * 60000);
        check(up.cmds.size() == 1 && up.last.reason == ConstantPower.Reason.ON_TARGET, "then holds");

        Sim hand = warm(190, 25, 4.1);
        hand.follow = false; hand.in.amps = 25.8;   // a manual 25 A, the car takes 0.8 A more than set
        hand.run(1000);
        check(hand.cmds.size() == 1 && hand.cmds.get(0)[2] == 24, "25 A by hand, car 25.8 A, need 21.6 A at 190 V: first step to 24 A (got " + hand.cmds.get(0)[2] + ")");

        hand.run(5 * 60000);
        check(hand.cmds.size() == 1 && hand.last.reason == ConstantPower.Reason.WAIT, "the car stays at 25.8 A: no further step until it follows (" + hand.last.text + ")");

        Sim climate = warm(213, 20, 4.2);
        climate.run(61000);
        int before = climate.cmds.size();
        climate.in.set = 32; climate.in.amps = 32;   // the car takes the whole setpoint
        climate.run(90000);
        check(climate.cmds.size() == before + 6 && climate.in.set == 20 && climate.deepCuts == 0, "the car jumps to 32 A: 2 A steps back to 20 A within 90 s (set " + climate.in.set + ", " + climate.last.reason + " " + climate.last.text + ")");

        // 19.12 13:42: set 27 A, the car limits itself at 20.9 A, then jumps to 27.8 A; a cut 6 s later tripped the station
        Sim jump = warm(209, 27, 4.35);
        jump.follow = false; jump.in.amps = 20.9;
        jump.run(2 * 60000);
        int beforeJump = jump.cmds.size();
        jump.in.amps = 27.8;
        jump.run(5000);
        check(jump.cmds.size() == beforeJump + 1 && jump.cmds.get(beforeJump)[2] == 26, "the car jumps 20.9 → 27.8 A: the first step, 27 → 26 A, at once");

        // 31.12 16:42 from the phone's log: set 28 A, car 21.9 A, jump to 28.7 A, target 4.2 kW at 194 V
        for (long lag : new long[]{5000, 8000, 20000}) {
            Sim trip = warm(194, 28, 4.2);
            TripCar tc = new TripCar(trip.t + 2 * 60000, lag);
            trip.follow = false; trip.car = tc; trip.in.amps = 21.9;
            trip.run(2 * 60000 - 1000);
            int pre = trip.cmds.size();
            long jumpT = trip.t;
            trip.run(5 * 60000);
            long lastCut = trip.cmds.isEmpty() ? 0 : trip.cmds.get(trip.cmds.size() - 1)[0] - jumpT;
            check(!tc.tripped && trip.deepCuts == 0 && Math.abs(trip.in.amps - 4200 / 194.0) < 0.6,
                    "31.12 case, car follows in " + lag / 1000 + " s: comes down to " + trip.in.amps + " A in " + (trip.cmds.size() - pre)
                            + " steps, " + lastCut / 1000 + " s, the station does not trip");
        }

        // a raise still waits 30 s after a jump: the car drops 20 → 15 A by itself
        Sim drop = warm(200, 20, 4.0);
        drop.run(2 * 60000);
        drop.follow = false; drop.in.amps = 15;
        drop.run(29000);
        check(drop.cmds.isEmpty() && drop.last.reason == ConstantPower.Reason.WAIT, "the car drops 20 → 15 A: no raise for 30 s");
        drop.run(3000);
        check(drop.cmds.size() == 1, "then the raise");

        // the owner lowers «Максимальный ток» below the setpoint: a step above the limit would be refused
        Sim lowered = warm(200, 30, 4.0);
        lowered.in.lineLimit = 24;
        lowered.run(1000);
        check(lowered.cmds.size() == 1 && lowered.cmds.get(0)[2] == 24, "line limit 24 A under a setpoint of 30 A: straight to the limit");

        // 13:34–13:42: the need between two setpoints (car = set − 6 A, need ≈ 21.4 A): no 27 ↔ 28 every minute
        Sim flip = warm(200, 27, 4.28);
        flip.gap = 6; flip.in.amps = 21; flip.noise = 3;
        flip.run(30 * 60000);
        check(flip.cmds.size() <= 2, "need between two setpoints: at most a step and no back-and-forth in 30 min (" + flip.cmds.size() + " commands)");

        Sim recover = warm(198, 20, 4.0);
        recover.u0 = 222;
        recover.run(5 * 60000);
        check(recover.in.set == 18, "voltage 198 → 222 V: comes down to 18 A (got " + recover.in.set + ")");
        check(recover.cmds.size() <= 2 && recover.minInterval(0) >= 10000, "in two steps at most, 10 s apart (" + recover.cmds.size() + ")");

        Sim low = warm(180, 18, 4.1);
        low.run(3 * 60000);
        check(low.in.set == 23, "180 V, 4.1 kW: raises to 23 A, nothing blocks it at low voltage (got " + low.in.set + ")");

        // --- the car takes less than set (a gap): it is raised until the real current fits
        Sim gap = warm(203, 25, 4.2);
        gap.gap = 7.7; gap.in.amps = 17.3;
        gap.run(6 * 60000);
        check(Math.abs(gap.in.amps - 4200 / 203.0) < 0.6, "gap 7.7 A: the real current reaches the need (" + gap.in.amps + " A at set " + gap.in.set + ")");

        // --- dead band: no chatter
        Sim noisy = new Sim(7);
        noisy.u0 = 200; noisy.noise = 3; noisy.in.set = 20; noisy.in.amps = 20;
        noisy.run(30 * 60000);
        check(noisy.cmds.isEmpty(), "200 V ± 3 V at 20 A, 4.0 kW: no command in 30 min (got " + noisy.cmds.size() + ")");

        // --- a car that does not respond (owner 27.12): probe +2 A a minute up to the line limit, only there «сама берёт»
        Sim stuck = warm(200, 16, 4.6);
        stuck.follow = false; stuck.in.amps = 14;
        stuck.run(6 * 60000);
        check(stuck.in.set == 32 && stuck.last.reason == ConstantPower.Reason.CAR_LIMITED,
                "car stays at 14 A: raises on to the line limit 32 A, then «машина сама берёт» (" + stuck.in.set + ", " + stuck.last.reason + ")");
        boolean probeSteps = true;
        for (int i = 1; i < stuck.cmds.size(); i++) probeSteps &= stuck.cmds.get(i)[2] - stuck.cmds.get(i)[1] <= ConstantPower.PROBE_STEP_A;
        check(probeSteps && stuck.minInterval(0) >= 60000, "after the first unanswered raise: +2 A at most, one a minute (" + stuck.cmds.size() + " commands)");
        int atCap = stuck.cmds.size();
        stuck.run(20 * 60000);
        check(stuck.cmds.size() == atCap, "at the limit: no more commands while the car limits itself");
        ConstantPowerTest.Run late = limitedRun(10, 40 * 60000L, 60 * 60000L);
        check(late.minutesToTarget > 0 && late.minutesToTarget <= 5 && !late.saidLimited && late.maxSet <= 30,
                "car at 14 A answers only at +10 A over its start: target in " + late.minutesToTarget + " min, set at most " + late.maxSet + " A (was 13 min and 32 A)");
        check(late.cutTo > 0 && late.cutAfterMs <= 5000 && late.finalA < 4200 / 195.0 + 0.6 && late.deepCuts == 0,
                "the car lifts its limit and takes the whole setpoint: the first step after " + late.cutAfterMs / 1000 + " s, down to " + late.finalA + " A, never over 2 A below the car");
        ConstantPowerTest.Run never = limitedRun(20, 40 * 60000L, 30 * 60000L);
        check(never.saidLimited && never.maxSet == 32, "a car that answers nothing up to 32 A: «сама берёт» at the line limit");
        Sim full = warm(200, 22, 4.4);
        full.follow = false; full.in.amps = 15; full.in.taper = true;
        full.run(5 * 60000);
        check(full.cmds.isEmpty() && full.last.reason == ConstantPower.Reason.TAPER, "end of charge: no raises");

        // --- end of charge detector (Taper)
        Taper tp = new Taper(); boolean seen = false;
        for (int t = 0; t <= 1200; t += 5) if (tp.feed(t * 1000L, 20 - 0.3 * t / 60.0, 25, true)) seen = true;
        check(seen, "slow fall 0.3 A/min: end of charge recognised");
        Taper cut = new Taper(); boolean cutSeen = false;
        for (int t = 0; t <= 1200; t += 5) if (cut.feed(t * 1000L, t < 120 ? 20 : 14, 22, true)) cutSeen = true;
        check(!cutSeen, "sharp cut 20 → 14 A: not an end of charge");

        // 26.12: false «Battery almost full» at 53 %. The car's own drops that are not an end of charge must stay silent.
        check(!taperSeen(new double[][]{{0, 27}, {600, 27}, {605, 25.6}, {610, 24.2}, {615, 22.8}, {620, 21.4}, {625, 21}, {3600, 21}}, 28),
                "drop 27 → 21 A spread over 4 readings, then flat for an hour: silent");
        check(!taperSeen(new double[][]{{0, 27}, {600, 27}, {720, 21}, {3600, 21}}, 28),
                "drop 27 → 21 A over 2 minutes, then flat: silent");
        check(!taperSeen(new double[][]{{0, 30}, {600, 30}, {660, 28}, {720, 26}, {780, 26}, {3600, 26}}, 31),
                "two 2 A minute steps, then flat: silent");
        check(!taperSeen(new double[][]{{0, 27}, {900, 27}, {960, 25}, {3600, 25}}, 28),
                "one 2 A step after 15 flat minutes, then flat: silent");
        check(!taperSeen(new double[][]{{0, 26}, {300, 24}, {600, 26}, {900, 24}, {1200, 26}, {1500, 24}, {3600, 24}}, 28),
                "car current wandering 24-26 A: silent");
        Taper known = new Taper(); boolean knownSeen = false;
        for (int t = 0; t <= 1800; t += 5) if (known.feed(t * 1000L, 25 - 0.3 * t / 60.0, 28, true, 53)) knownSeen = true;
        check(!knownSeen, "a steady fall while the app estimates 53 %: silent");
        Taper knownFull = new Taper(); boolean knownFullSeen = false;
        for (int t = 0; t <= 1800; t += 5) if (knownFull.feed(t * 1000L, 25 - 0.3 * t / 60.0, 28, true, 92)) knownFullSeen = true;
        check(knownFullSeen, "the same fall at an estimated 92 %: end of charge");
        // A real end of charge still speaks: smooth, and in 1 A stairs.
        check(taperSeenBy(new double[][]{{0, 30}, {300, 30}, {2700, 18}}, 32, 1500),
                "smooth 0.3 A/min from 30 A: recognised within 20 minutes of the fall");
        check(taperSeenBy(stairs(30, 1, 150, 3600), 32, 1800), "1 A stairs every 2.5 minutes: recognised within 30 minutes");
        // The real case 26.12 (logcat of build 31, times from 10:41:04): two cuts 21.8 → 19.7 → 17.9 A in 4 s at 183 V,
        // then flat 17.9-17.7 A; the old Taper said «Battery almost full» at 10:47:06 (and does here). Readings held between reports.
        double[][] real26 = {{0, 19.8}, {23, 20.6}, {27, 21.7}, {88, 21.8}, {101, 19.7}, {105, 17.9}, {400, 17.8}, {700, 17.7},
                {900, 17.9}, {1108, 17.8}, {1149, 23.3}, {1182, 21.7}};
        Taper case26 = new Taper(); boolean case26Seen = false;
        java.util.TreeSet<Integer> times26 = new java.util.TreeSet<>();
        for (int t = 0; t <= 1300; t += 5) times26.add(t);
        for (double[] p : real26) times26.add((int) p[0]);    // each report as it came, between the 5 s polls
        for (int t : times26) {
            double a = real26[0][1];
            for (double[] p : real26) if (p[0] <= t) a = p[1];
            int set = t < 101 ? 21 : t < 1180 ? 23 : 21;
            if (case26.feed(t * 1000L, a, set, true)) case26Seen = true;
        }
        check(!case26Seen, "26.12 10:41-11:03 from the phone's log: cuts 21.8 → 19.7 → 17.9 A, then flat: silent");

        // Two falls, not one (owner 26.12): one steady fall that ends on a shelf stays silent.
        double[][] shelf = {{0, 28}, {300, 28}, {900, 25}, {4200, 25}};
        Taper sh = new Taper(); java.util.Random rs = new java.util.Random(3); boolean shSeen = false, shCandidate = false;
        for (int t = 0; t <= 4200; t += 5) { if (sh.feed(t * 1000L, ampsAt(shelf, t, rs), 29, true)) shSeen = true; shCandidate |= sh.candidate(); }
        check(shCandidate && !shSeen, "one slow fall 28 → 25 A, then a shelf for 55 minutes: candidate only, silent");
        check(!sh.candidate(), "the shelf drops the candidate");
        check(taperSeen(new double[][]{{0, 28}, {300, 28}, {900, 25}, {1200, 25}, {1500, 23.5}, {2400, 20}}, 29),
                "slow fall, a 5-minute shelf, then it keeps falling: end of charge");
        check(!taperSeen(new double[][]{{0, 28}, {300, 28}, {900, 25}, {1080, 25}, {1100, 22}, {3600, 22}}, 29),
                "slow fall, then a sharp cut, then flat: silent");
        Taper early = new Taper(); java.util.Random re = new java.util.Random(5); double announcedAt = Double.NaN;
        double[][] real = {{0, 31}, {600, 31}, {600 + 60 * 70, 3}};
        for (int t = 0; t <= 600 + 60 * 70; t += 5) {
            double a = ampsAt(real, t, re);
            if (early.feed(t * 1000L, a, 32, a >= 3) && Double.isNaN(announcedAt)) announcedAt = a;
        }
        check(announcedAt >= 20, "real end of charge 31 → 3 A over 70 minutes: announced while the car still takes " + announcedAt + " A");
        Taper once = new Taper(); int times = 0;
        for (int t = 0; t <= 3600; t += 5) if (once.feed(t * 1000L, Math.max(3, 30 - 0.4 * t / 60.0), 32, true)) times++;
        check(times == 1, "one notice per end of charge (" + times + ")");

        // --- idle preset
        Sim pre = warm(224, 28, 4.2);
        pre.in.charging = false; pre.in.readVolts = 224;
        pre.run(3000);
        check(pre.in.set == 19, "idle, 28 A left: preset to 19 A (got " + pre.in.set + ")");

        // --- limits and holds
        Sim line = warm(200, 20, 8.0);
        line.in.lineLimit = 25;
        line.run(3 * 60000);
        check(line.maxSet() == 25 && line.last.reason == ConstantPower.Reason.AT_MAX, "line limit 25 A: never above it");
        Sim off = warm(198, 18, 4.0); off.in.on = false; off.run(60000);
        check(off.cmds.isEmpty() && off.last.reason == ConstantPower.Reason.OFF, "mode off: nothing");
        Sim away = warm(198, 18, 4.0); away.in.remote = true;
        check(once(away) == ConstantPower.Reason.REMOTE, "away from home: does not regulate");
        Sim stale = warm(198, 18, 4.0); stale.in.fresh = false;
        check(once(stale) == ConstantPower.Reason.STALE, "stale data: holds");
        Sim busy = warm(198, 18, 4.0); busy.in.busy = true;
        check(once(busy) == ConstantPower.Reason.BUSY, "a manual command in flight: waits");

        // --- random grids: every command within [min, limit] and a minute apart
        int bad = 0, sent = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random g = new Random(1000 + trial);
            Sim f = new Sim(trial);
            f.u0 = 175 + g.nextDouble() * 70; f.r = g.nextDouble() * 1.5; f.noise = g.nextDouble() * 4;
            f.in.targetKw = 1 + g.nextDouble() * 6; f.in.lineLimit = 10 + g.nextInt(23);
            f.in.set = 8 + g.nextInt(25); f.in.amps = f.in.set;
            int cap = (int) Math.min(32, f.in.lineLimit);
            for (int k = 0; k < 6; k++) { if (g.nextInt(3) == 0) f.u0 = 175 + g.nextDouble() * 70; f.run(5 * 60000); }
            sent += f.cmds.size();
            for (long[] c : f.cmds) if (c[2] < 8 || c[2] > cap) bad++;
            if (f.minInterval(0) < 10000 || f.deepCuts > 0 && f.in.lineLimit >= 32) bad++;
            for (int i = 1; i < f.cmds.size(); i++) if (f.cmds.get(i)[2] > f.cmds.get(i)[1] && f.cmds.get(i)[0] - f.cmds.get(i - 1)[0] < 60000) bad++;
        }
        check(bad == 0 && sent > 100, "300 random runs: commands within [8 A, limit], raises a minute apart, steps down 10 s apart (bad " + bad + ", sent " + sent + ")");

        System.out.println(failures == 0 ? "ConstantPowerTest: all " + checks + " checks passed"
                : "ConstantPowerTest: " + failures + " of " + checks + " checks failed");
        if (failures != 0) System.exit(1);
    }

    /** Piecewise-linear current through the given {second, amps} points, sampled every 5 s with ±0.1 A noise. */
    static double ampsAt(double[][] pts, int t, java.util.Random r) {
        double a = pts[pts.length - 1][1];
        for (int i = 1; i < pts.length; i++) if (t <= pts[i][0]) {
            double f = (t - pts[i - 1][0]) / (pts[i][0] - pts[i - 1][0]);
            a = pts[i - 1][1] + f * (pts[i][1] - pts[i - 1][1]); break;
        }
        return Math.round((a + (r.nextDouble() - 0.5) * 0.2) * 10) / 10.0;
    }

    static boolean taperSeen(double[][] pts, int set) { return taperSeenBy(pts, set, (int) pts[pts.length - 1][0]); }

    static boolean taperSeenBy(double[][] pts, int set, int bySecond) {
        Taper tp = new Taper(); java.util.Random r = new java.util.Random(7);
        for (int t = 0; t <= bySecond; t += 5) if (tp.feed(t * 1000L, ampsAt(pts, t, r), set, true)) return true;
        return false;
    }

    /** From start amps, down `step` A every `every` seconds, until `until`. */
    static double[][] stairs(double start, double step, int every, int until) {
        java.util.List<double[]> p = new java.util.ArrayList<>();
        double a = start;
        p.add(new double[]{0, a});
        for (int t = 600; t <= until; t += every) { p.add(new double[]{t - 1, a}); a -= step; p.add(new double[]{t, a}); }
        return p.toArray(new double[0][]);
    }
}

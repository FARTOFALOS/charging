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
        int pending = -1;
        long applyAt;
        final List<long[]> cmds = new ArrayList<>();   // {time, from, to}
        ConstantPower.Decision last;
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
                if (feed && (t / 1000) % 5 == 0) cp.voltage(t, volts());
                last = cp.decide(t, in);
                if (last.amps >= 0) {
                    cmds.add(new long[]{t, in.set, last.amps});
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

    static ConstantPower.Input base() {
        ConstantPower.Input in = new ConstantPower.Input();
        in.on = true; in.targetKw = 4.0; in.lineLimit = 32; in.control = true;
        in.min = 8; in.max = 32; in.fresh = true; in.set = 18; in.amps = 18; in.charging = true; in.sagV = 195;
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
        // --- formatting and the helper the dialog uses
        check("Цель 4,0 кВт".equals(ConstantPower.head(4.0)), "head: «Цель 4,0 кВт»");
        check("Цель — кВт".equals(ConstantPower.head(Double.NaN)), "head without a target");
        check(ConstantPower.amps(4.0, 198, 8, 32) == 20 && ConstantPower.amps(4.0, 230, 8, 32) == 17,
                "dialog estimate: 4 kW = 20 A at 198 V, 17 A at 230 V");
        check(ConstantPower.amps(9.0, 200, 8, 32) == 32 && ConstantPower.amps(1.0, 230, 8, 32) == 8
                && ConstantPower.amps(4.0, 200, 8, 25) == 20 && ConstantPower.amps(6.0, 200, 8, 25) == 25,
                "dialog estimate stays inside [min, limit]");
        check(ConstantPower.amps(4.0, Double.NaN, 8, 32) == -1 && ConstantPower.amps(4.0, 200, 8, 6) == -1,
                "dialog estimate unknown without voltage or with a limit below the minimum");

        // --- the owner's case: 18 A at 198 V gives ~3.5 kW; he wants 4.0 kW
        Sim sag = new Sim();
        sag.run(25000);
        check(sag.cmds.isEmpty() && sag.last.reason == ConstantPower.Reason.FILTERING
                && sag.last.text.endsWith("измеряю сеть"), "fewer than 6 readings: no command, «измеряю сеть»");
        sag.run(10 * 60000);
        check(sag.in.set == 20, "sag 198 V, target 4.0 kW: 18 A goes up to 20 A (got " + sag.in.set + ")");
        check(sag.cmds.size() == 2 && sag.singleSteps(), "two commands, 1 A each (got " + sag.cmds.size() + ")");
        check(sag.cmds.get(1)[0] - sag.cmds.get(0)[0] >= 60000, "the second, fine step waits a minute");
        check(sag.last.reason == ConstantPower.Reason.ON_TARGET && "Цель 4,0 кВт · держу 20 А".equals(sag.last.text),
                "on target: «Цель 4,0 кВт · держу 20 А»");
        check(Math.abs(198 * sag.in.set - 4000) <= ConstantPower.DEADBAND_A * 198, "power within the dead band of the target");

        // --- the voltage recovers: the current comes down
        int mark = sag.cmds.size();
        sag.u0 = 222;
        sag.run(10 * 60000);
        check(sag.in.set == 18, "voltage 198 → 222 V: 20 A comes down to 18 A (got " + sag.in.set + ")");
        check(sag.commandsSince(mark) <= 2 && sag.in.set == 18, "down in at most two steps as the voltage median rises");
        check(sag.minInterval(mark) >= 60000, "fine steps down at most once a minute");

        // --- a far target: one step per minute (owner 18.12), never above the station
        Sim max = new Sim();
        max.u0 = 200; max.in.targetKw = 8.0;
        max.run(20 * 60000);
        check(max.in.set == 32 && max.maxSet() == 32, "8 kW at 200 V: ramps to the station's 32 A and no further");
        check(max.singleSteps() && max.minInterval(0) >= 60000, "ramp: 1 A per command, at least a minute apart");
        check(max.cmds.size() == 14, "18 → 32 A takes 14 commands (got " + max.cmds.size() + ")");
        check(max.last.reason == ConstantPower.Reason.AT_MAX && "Цель 8,0 кВт · упор 32 А".equals(max.last.text)
                && max.last.level == ConstantPower.WARN, "at the ceiling: «Цель 8,0 кВт · упор 32 А», highlighted");

        Sim line = new Sim();
        line.u0 = 200; line.in.targetKw = 8.0; line.in.lineLimit = 25;
        line.run(15 * 60000);
        check(line.in.set == 25 && line.maxSet() == 25, "line limit 25 A: never above 25 A");
        check(line.last.reason == ConstantPower.Reason.AT_MAX && line.last.text.endsWith("упор 25 А (предел линии)"),
                "the screen says the line limit is the ceiling");
        Sim fraction = new Sim();
        fraction.u0 = 200; fraction.in.targetKw = 8.0; fraction.in.lineLimit = 20.7;
        fraction.run(10 * 60000);
        check(fraction.maxSet() == 20, "a fractional line limit 20.7 A is floored to 20 A");

        // --- a target below the station's minimum
        Sim min = new Sim();
        min.u0 = 230; min.in.targetKw = 1.2;
        min.run(15 * 60000);
        check(min.in.set == 8 && min.minSet() == 8, "1.2 kW at 230 V: down to the station's 8 A and no lower");
        check(min.last.reason == ConstantPower.Reason.AT_MIN && min.last.text.endsWith("минимум станции 8 А"),
                "at the floor: «минимум станции 8 А»");

        // --- hysteresis: noise and an edge do not toggle the current
        Sim noisy = new Sim(7);
        noisy.u0 = 200; noisy.noise = 5; noisy.in.set = 20; noisy.in.amps = 20;
        noisy.run(30 * 60000);
        check(noisy.cmds.isEmpty(), "200 V ± 5 V noise at 20 A for 30 min: no command (got " + noisy.cmds.size() + ")");
        Sim edge = new Sim(3);
        edge.u0 = 210; edge.noise = 1; edge.in.set = 20; edge.in.amps = 20; edge.in.targetKw = 20.5 * 210 / 1000;
        edge.run(30 * 60000);
        check(edge.cmds.isEmpty(), "need 0.5 A above the setpoint (inside the 1 A dead band): no command");
        Sim under = new Sim(3);
        under.u0 = 210; under.noise = 1; under.in.set = 20; under.in.amps = 20; under.in.targetKw = 19.5 * 210 / 1000;
        under.run(30 * 60000);
        check(under.cmds.isEmpty() && under.in.set == 20, "need 19.5 A with 20 A set: inside the band, holds (got " + under.cmds.size() + ")");
        Sim over = new Sim(3);
        over.u0 = 210; over.noise = 1; over.in.set = 20; over.in.amps = 20; over.in.targetKw = 21.3 * 210 / 1000;
        over.run(30 * 60000);
        check(over.cmds.size() == 1 && over.in.set == 21, "need 1.3 A above (outside the 1 A dead band): exactly one step up, then holds (no flip back)");
        Sim dips = new Sim();
        dips.in.set = 20; dips.in.amps = 20;
        for (int i = 0; i < 360; i++) { dips.u0 = i % 4 == 0 ? 180 : 200; dips.run(5000); }
        check(dips.cmds.isEmpty(), "every 4th reading a dip to 180 V (motor starts): the median holds, no command");
        Sim spike = warm(200, 20, 4.0);
        spike.cp.voltage(spike.t + 1, 150); spike.cp.voltage(spike.t + 2, 262);
        spike.run(5 * 60000);
        check(spike.cmds.isEmpty(), "single readings of 150 V and 262 V: no command");

        // --- command rate on a slow drift: never more than one per minute near the target
        Sim drift = new Sim();
        drift.u0 = 230; drift.in.set = 17; drift.in.amps = 17;
        for (int i = 0; i <= 240; i++) { drift.u0 = 230 - 34.0 * i / 240; drift.run(5000); }
        drift.run(5 * 60000);
        check(drift.in.set == 20, "drift 230 → 196 V over 20 min: 17 A follows to 20 A (got " + drift.in.set + ")");
        check(drift.minInterval(0) >= 60000 && drift.singleSteps(),
                "drift: single steps at least 60 s apart (min " + drift.minInterval(0) / 1000 + " s)");

        // --- a weak line: U = 225 - 1.0 Ω × I converges without hunting
        Sim weak = new Sim();
        weak.u0 = 225; weak.r = 1.0; weak.in.set = 16; weak.in.amps = 16; weak.in.targetKw = 4.5;
        weak.run(20 * 60000);
        int settled = weak.cmds.size();
        weak.run(30 * 60000);
        double p = (225 - weak.in.set) * weak.in.set;
        check(weak.in.set == 22 && weak.commandsSince(settled) == 0, "line drop 1 V/A, 4.5 kW: settles at 22 A and stays");
        check(Math.abs(p - 4500) <= ConstantPower.DEADBAND_A * (225 - weak.in.set), "weak line: power within the dead band");
        Sim weaker = new Sim();
        weaker.u0 = 240; weaker.r = 3.0; weaker.in.set = 10; weaker.in.amps = 10; weaker.in.targetKw = 4.5;
        weaker.run(30 * 60000);
        check(weaker.maxSet() <= 32 && weaker.maxSet() > 16, "very weak line (3 V/A): keeps raising below 195 V, within the station (max " + weaker.maxSet() + ")");

        // --- stale data stops the regulator and forgets the readings
        Sim stale = warm(198, 18, 4.0);
        stale.in.fresh = false;
        stale.run(60000);
        check(stale.cmds.isEmpty() && stale.last.reason == ConstantPower.Reason.STALE
                && stale.last.text.endsWith("нет свежих данных"), "stale data: no command, «нет свежих данных»");
        stale.in.fresh = true;
        stale.run(20000);
        check(stale.cmds.isEmpty() && stale.last.reason == ConstantPower.Reason.FILTERING,
                "fresh again: measures anew before acting");
        stale.run(30000);
        check(stale.cmds.size() == 1, "and then acts");
        Sim gap = warm(200, 20, 4.0);
        gap.feed = false;
        gap.run(25000);
        check(gap.last.reason == ConstantPower.Reason.FILTERING && gap.cmds.isEmpty(),
                "no voltage for 20 s: the window is dropped, no command");
        // --- idle preset: a high setpoint left on the station comes down to what gives the target, before the car starts
        Sim pre = warm(224, 28, 4.2);
        pre.in.charging = false; pre.in.readVolts = 224;
        pre.run(3000);
        check(pre.cmds.size() == 1 && pre.cmds.get(0)[2] == 19 && pre.in.set == 19,
                "idle, 28 A left on the station, 4.2 kW at 224 V: preset to 19 A (got " + pre.in.set + ")");
        pre.run(5 * 60000);
        check(pre.cmds.size() == 1 && pre.last.reason == ConstantPower.Reason.IDLE, "then waits for the charge");
        Sim under16 = warm(224, 16, 4.2);
        under16.in.charging = false; under16.in.readVolts = 224;
        under16.run(3 * 60000);
        check(under16.cmds.isEmpty(), "idle with a setpoint already below the preset: no command");
        Sim idle = warm(198, 18, 4.0);
        idle.in.charging = false;
        check(once(idle) == ConstantPower.Reason.IDLE && idle.last.text.endsWith("ждёт зарядки"), "not charging: waits");
        idle.in.charging = true;
        check(once(idle) == ConstantPower.Reason.FILTERING, "charging again: readings taken idle are not used");

        // --- the owner's hand comes first
        Sim hand = warm(198, 18, 4.0);
        hand.in.paused = true;
        hand.run(5 * 60000);
        check(hand.cmds.isEmpty() && hand.last.reason == ConstantPower.Reason.PAUSED
                && hand.last.text.endsWith("пауза: ток задан вручную"), "current set by hand: paused, no command");
        hand.in.paused = false;
        check(once(hand) == ConstantPower.Reason.STEP, "resumed: acts again");
        Sim busy = warm(198, 18, 4.0);
        busy.in.busy = true;
        check(once(busy) == ConstantPower.Reason.BUSY && busy.cmds.isEmpty(), "manual priority or a command in flight: waits");
        Sim outside = warm(198, 20, 4.0);
        outside.in.set = 10; outside.in.amps = 10;   // the sag protection or the Tuya app changed it
        check(once(outside) == ConstantPower.Reason.WAIT, "a setpoint changed by someone else restarts the step interval");
        outside.run(60000);
        check(outside.cmds.size() == 1 && outside.cmds.get(0)[2] == 11, "then climbs back 1 A at a time");

        // --- switched off, no line limit, other holds
        Sim off = warm(230, 18, 1.2);
        off.in.on = false;
        off.run(10 * 60000);
        check(off.cmds.isEmpty() && off.last.reason == ConstantPower.Reason.OFF && off.last.text.isEmpty(),
                "mode off: no command, nothing on the screen");
        off.in.on = true;
        check(once(off) == ConstantPower.Reason.STEP, "switched on: acts on the readings it kept");
        Sim nolimit = warm(198, 18, 4.0);
        nolimit.in.lineLimit = Double.NaN;
        nolimit.run(5 * 60000);
        check(nolimit.cmds.isEmpty() && nolimit.last.reason == ConstantPower.Reason.NO_LIMIT
                && nolimit.last.text.endsWith("задайте предел линии в настройках") && nolimit.last.level == ConstantPower.WARN,
                "no line limit: refuses, asks for it");
        nolimit.in.lineLimit = 0;
        check(once(nolimit) == ConstantPower.Reason.NO_LIMIT, "line limit 0 counts as not set");
        nolimit.in.lineLimit = 6;
        check(once(nolimit) == ConstantPower.Reason.LIMIT_BELOW_MIN, "line limit below the station minimum: refuses");
        Sim held = warm(198, 18, 4.0);
        held.in.remote = true;
        check(once(held) == ConstantPower.Reason.REMOTE && held.last.text.contains("только по Wi-Fi"),
                "away from home (cloud): does not regulate");
        held.in.remote = false; held.in.observeOnly = true;
        check(once(held) == ConstantPower.Reason.OBSERVE_ONLY, "read-only mode: does not regulate");
        held.in.observeOnly = false; held.in.control = false;
        check(once(held) == ConstantPower.Reason.NO_CONTROL, "no LAN control: does not regulate");
        held.in.control = true; held.in.min = 0;
        check(once(held) == ConstantPower.Reason.NO_RANGE, "station nominal unknown: does not regulate");
        held = warm(198, 18, 4.0);
        held.in.sag = true;
        check(once(held) == ConstantPower.Reason.SAG && held.last.text.endsWith("уступает защите от просадки"),
                "sag protection acting: yields");
        held.in.sag = false; held.in.limitReached = true;
        check(once(held) == ConstantPower.Reason.LIMIT_STOP, "energy or percent limit reached: holds");
        held.in.limitReached = false; held.in.fault = true;
        check(once(held) == ConstantPower.Reason.FAULT, "station fault: holds");
        held.in.fault = false; held.in.schedule = true;
        check(once(held) == ConstantPower.Reason.SCHEDULE, "a scheduled start or stop within a minute: keeps the queue free");
        held.in.schedule = false;
        held.in.targetKw = 0;
        check(once(held) == ConstantPower.Reason.NO_TARGET, "no target: holds");
        held.in.targetKw = 4.0;
        check(held.cmds.isEmpty(), "none of the holds sent a command");
        check(once(held) == ConstantPower.Reason.STEP, "all clear: acts");

        Sim above = warm(198, 30, 4.0);
        above.in.lineLimit = 25;
        above.run(2 * 60000);
        check(above.cmds.isEmpty() && above.last.reason == ConstantPower.Reason.ABOVE_LIMIT
                && above.last.text.endsWith("выше предела линии 25 А"), "setpoint above the line limit: no jump, says so");
        Sim range = warm(198, 6, 4.0);
        check(once(range) == ConstantPower.Reason.OUT_OF_RANGE && range.cmds.isEmpty(), "setpoint outside the station range: holds");

        // --- below the sag threshold the mode still raises (owner 19.12): 4.0 kW at 193 V needs 20.7 A, ceiling 20 A
        Sim low = warm(193, 18, 4.0);
        low.run(5 * 60000);
        check(low.in.set == 21, "193 V: raises 18 → 21 A, the nearest to 20.7 A (got " + low.in.set + ")");
        Sim lowDown = warm(193, 18, 3.0);
        check(once(lowDown) == ConstantPower.Reason.STEP && lowDown.cmds.get(0)[2] == 16, "193 V and a lower target (need 15.5 A, 18 set): drops at once by the excess, to 16 A");

        // --- the car takes less than set, and follows a higher setpoint with a gap (owner 18.12, screenshot 13:30:
        // set 25 A, the car 17.3 A, 203 V, target 4.2 kW; by hand 28 A gives more): the setpoint goes up until the real current fits
        Sim gp = warm(203, 25, 4.2);
        gp.gap = 7.7; gp.in.amps = 17.3;
        gp.run(15 * 60000);
        // Hard kW ceiling (owner 18.12): the setpoint never stands above the current that gives the target, so a gap is not pierced.
        check(gp.in.set == 21 && gp.maxSet() <= 25 && gp.last.reason == ConstantPower.Reason.KW_CAP,
                "gap 7.7 A, 25 A set, 4.2 kW at 203 V (need 20.7 A): setpoint brought to the ceiling 21 A and kept (got " + gp.in.set + ", «" + gp.last.text + "»)");
        check(gp.last.text.contains("больше цели не дам"), "says it gives no more than the target");
        gp.u0 = 225;   // the grid recovers: the car would take more than the target
        gp.run(15 * 60000);
        check(gp.in.set <= 19, "grid 225 V (need 18.7 A): setpoint at most 19 A (got " + gp.in.set + ")");
        Sim startup = warm(203, 25, 4.2);
        startup.in.amps = 3;   // the car is still ramping up after a start: an early reading never exceeds a step per minute
        startup.gap = 7.7;
        startup.run(60000);
        check(startup.cmds.size() <= 1, "a reading far below the need still moves one step per minute");

        // --- the grid recovers and the car takes everything it is given (owner 18.12): comes down, 2 A while far, then 1 A
        Sim jumpFull = warm(203, 28, 4.2);
        jumpFull.gap = 7.7; jumpFull.in.amps = 20.3;
        jumpFull.gap = 0; jumpFull.in.amps = 28;   // the car lets go of its limit: the real current jumps to the setpoint
        jumpFull.run(10 * 60000);
        check(jumpFull.in.set == 21 && jumpFull.cmds.size() == 1 && jumpFull.cmds.get(0)[2] == 21,
                "car jumps 20 → 28 A, need 20.7 A: one command, 28 → 21 A at once (got " + jumpFull.in.set + ", " + jumpFull.cmds.size() + " commands)");

        // --- end of charge (Taper): a slow fall is recognised, a sharp cut to 14 A is not
        Taper tp = new Taper();
        boolean seen = false; long at = -1;
        for (int s = 0; s <= 20 * 60; s += 5) {
            double a = 20 - 0.3 * s / 60.0;   // 0.3 A a minute
            if (tp.feed(s * 1000L, a, 25, true)) { seen = true; at = s; }
        }
        check(seen && at >= 360 && at <= 600, "taper 0.3 A/min under 25 A set: recognised after 6-10 min (at " + at + " s)");
        Taper cut = new Taper();
        boolean cutSeen = false;
        for (int s = 0; s <= 20 * 60; s += 5) if (cut.feed(s * 1000L, s < 120 ? 20 : 14, 22, true)) cutSeen = true;
        check(!cutSeen, "a sharp cut 20 → 14 A that then holds: not an end of charge");
        Taper own = new Taper();
        boolean ownSeen = false; int set = 28;
        for (int s = 0; s <= 20 * 60; s += 5) { if (s % 60 == 0 && set > 20) set--; if (own.feed(s * 1000L, set - 0.5, set, true)) ownSeen = true; }
        check(!ownSeen, "the current falls because we lower the setpoint: not an end of charge");
        Sim full = warm(200, 22, 4.4);
        full.follow = false; full.in.amps = 15; full.in.taper = true;
        full.run(5 * 60000);
        check(full.cmds.size() == 1 && full.in.set == 17 && full.last.reason == ConstantPower.Reason.TAPER
                && full.last.text.contains("машина почти заряжена"),
                "taper, car 15 A at 22 A set: setpoint down to 17 A (car + 2 A), no raises, «машина почти заряжена» (set " + full.in.set + ")");

        // --- a manual 25 A over a 4.1 kW target at 190 V, the car taking 0.8 A over the setpoint: one cut, straight to 21 A
        Sim hand25 = warm(190, 25, 4.1);
        hand25.follow = false; hand25.in.amps = 25.8;
        hand25.run(1000);
        check(hand25.cmds.size() == 1 && hand25.cmds.get(0)[2] == 21, "25 A by hand, car 25.8 A, need 21.6 A: one command straight to 21 A (got " + hand25.cmds.get(0)[2] + ")");

        // --- a car that stays at 14 A: raised by 1 A a minute up to its current + 10 A, no further (owner 18.12)
        Sim car = warm(200, 16, 4.6);
        car.follow = false; car.in.amps = 14;
        car.run(16 * 60000);
        check(car.cmds.size() == 7 && car.in.set == 23 && car.last.reason == ConstantPower.Reason.KW_CAP,
                "car stays at 14 A, 4.6 kW at 200 V: raised to the kW ceiling 23 A and no further (got " + car.cmds.size() + ", «" + car.last.text + "»)");
        car.run(20 * 60000);
        check(car.cmds.size() == 7, "and stays there");
        Sim room = warm(200, 16, 9.0);
        room.follow = false; room.in.amps = 14;
        room.run(16 * 60000);
        check(room.in.set == 24 && room.last.reason == ConstantPower.Reason.HEADROOM, "a far target: still no more than the car + 10 A (set " + room.in.set + ")");
        Sim climate = warm(213, 32, 4.2);
        climate.follow = false; climate.in.amps = 16;
        climate.run(61000);
        check(climate.in.set == 20 && climate.cmds.size() == 1, "32 A set, 4.2 kW at 213 V: brought down to the kW ceiling 20 A at once (set " + climate.in.set + ")");
        Sim wakes = warm(200, 16, 4.6);
        wakes.follow = false; wakes.in.amps = 14;
        wakes.run(16 * 60000);
        wakes.follow = true; wakes.in.amps = 23;
        wakes.run(20 * 60000);
        check(wakes.cmds.size() == 7 && wakes.in.set == 23 && wakes.last.reason == ConstantPower.Reason.ON_TARGET,
                "the car takes 23 A again (need 23 A): regulation holds (set " + wakes.in.set + ", " + wakes.cmds.size() + " commands)");

        // --- a refused command: waits 5 minutes before trying again
        Sim refused = warm(198, 18, 4.0);
        refused.apply = false;
        refused.run(1000);
        check(refused.cmds.size() == 1, "first step queued");
        refused.cp.failed(refused.t, 19);
        refused.run(4 * 60000);
        check(refused.cmds.size() == 1 && refused.last.reason == ConstantPower.Reason.RETRY
                && refused.last.text.contains("повтор через 1 мин"), "refused: no retry within 5 minutes, says so");
        refused.run(61000);
        check(refused.cmds.size() == 2, "retries after 5 minutes");

        // --- random grids, targets and limits: every command is 1 A and inside [minimum, limit]
        int sent = 0, bad = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random g = new Random(1000 + trial);
            Sim f = new Sim(trial);
            f.u0 = 185 + g.nextDouble() * 60; f.r = g.nextDouble() * 1.5; f.noise = g.nextDouble() * 4;
            f.in.targetKw = 1 + g.nextDouble() * 8;
            double[] limits = {Double.NaN, 0, 6, 10, 16, 20, 25, 32, 40};
            f.in.lineLimit = limits[g.nextInt(limits.length)];
            f.in.set = 8 + g.nextInt(25); f.in.amps = f.in.set;
            int cap = (int) Math.min(32, Double.isFinite(f.in.lineLimit) ? Math.floor(f.in.lineLimit) : 0);
            boolean startInside = f.in.set <= cap;
            for (int k = 0; k < 6; k++) {
                if (g.nextInt(3) == 0) f.u0 = 185 + g.nextDouble() * 60;
                f.run(5 * 60000);
            }
            sent += f.cmds.size();
            if (!f.stepsWithin(100)) bad++;
            for (long[] c : f.cmds) if (c[2] < 8 || c[2] > cap || !startInside) bad++;
            if (f.minInterval(0) < 60000) bad++;
        }
        check(bad == 0, "300 random runs: every command is +1 A or a drop, within [8 A, line limit], a minute or more apart (bad " + bad + ")");
        check(sent > 300, "random runs did regulate (" + sent + " commands)");

        System.out.println(failures == 0 ? "ConstantPowerTest: all " + checks + " checks passed"
                : "ConstantPowerTest: " + failures + " of " + checks + " checks failed");
        if (failures != 0) System.exit(1);
    }
}

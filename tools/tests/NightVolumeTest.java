package com.chargewatch;

/** Night voice: the 00:00-10:00 window, the 30 % level, putting the owner's volume back. Run by tools/tests/test-cloud.sh. */
public class NightVolumeTest {
    static int failures, checks;
    static void check(boolean ok, String what) {
        checks++;
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) failures++;
    }
    static int m(int h, int min) { return h * 60 + min; }

    public static void main(String[] args) {
        check(!NightVolume.night(m(23, 59)), "23:59: day volume");
        check(NightVolume.night(m(0, 0)), "00:00: night, 30 %");
        check(NightVolume.night(m(3, 30)), "03:30: night");
        check(NightVolume.night(m(9, 59)), "09:59: night");
        check(!NightVolume.night(m(10, 0)), "10:00: day volume");
        check(!NightVolume.night(m(15, 0)), "15:00: day volume");
        check(NightVolume.level(15) == 5, "alarm max 15: night level 5 (" + NightVolume.level(15) + ")");
        check(NightVolume.level(7) == 2, "alarm max 7: night level 2");
        check(NightVolume.level(1) == 1 && NightVolume.level(0) == 1, "never 0: a night alarm is not silent");
        check(NightVolume.restoreTo(12, 5, 5) == 12, "after the phrase: the owner's 12 comes back");
        check(NightVolume.restoreTo(2, 5, 5) == 2, "a lower volume of his comes back too");
        check(NightVolume.restoreTo(12, 5, 9) == -1, "he moved the volume while it played: his choice stays");
        check(NightVolume.restoreTo(-1, 5, 5) == -1 && NightVolume.restoreTo(12, -1, 5) == -1, "nothing saved: nothing to put back");
        System.out.println(failures == 0 ? "NightVolumeTest: all " + checks + " checks passed" : "NightVolumeTest: " + failures + " of " + checks + " failed");
        if (failures != 0) System.exit(1);
    }
}

package com.chargewatch;

import android.content.Context;

import java.util.Calendar;

/**
 * Household electricity price by time of day. Ukraine's two-zone meter: night 23:00-07:00 costs half of the day price
 * (defaults 4.32 / 2.16 UAH per kWh). Prices and the night window are editable in Settings.
 */
final class Tariff {
    private Tariff() { }

    /** Minutes since midnight of an "HH:MM" string, or -1 when it cannot be read. */
    static int minutes(String hhmm) {
        try {
            String[] p = hhmm.trim().split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) {
            return -1;
        }
    }

    static boolean twoZone(Context c) {
        return Prefs.flag(c, Prefs.NIGHT_ON) && minutes(Prefs.str(c, Prefs.NIGHT_START)) >= 0 && minutes(Prefs.str(c, Prefs.NIGHT_END)) >= 0;
    }

    /** True when the local time of t falls into the night zone (the zone may wrap over midnight). */
    static boolean nightAt(Context c, long t) {
        if (!twoZone(c)) return false;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(t);
        int m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        int a = minutes(Prefs.str(c, Prefs.NIGHT_START)), b = minutes(Prefs.str(c, Prefs.NIGHT_END));
        return a <= b ? (m >= a && m < b) : (m >= a || m < b);
    }

    static double dayPrice(Context c) { return Prefs.num(c, Prefs.TARIFF); }

    static double nightPrice(Context c) { return twoZone(c) ? Prefs.num(c, Prefs.TARIFF_NIGHT) : dayPrice(c); }

    static double priceAt(Context c, long t) { return nightAt(c, t) ? nightPrice(c) : dayPrice(c); }

    /** Money for a session: energy per zone times the price that applied when it was recorded (or today's price if none was stored). */
    static double cost(Context c, History.Session s) {
        double pd = s.pDay > 0 ? s.pDay : dayPrice(c);
        double pn = s.pNight > 0 ? s.pNight : nightPrice(c);
        return s.kwhDay * pd + s.kwhNight * pn;
    }
}

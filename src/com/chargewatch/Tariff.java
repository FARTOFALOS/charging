package com.chargewatch;

import android.content.Context;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Household electricity price by time of day. Ukraine's two-zone meter: night 23:00-07:00 costs half of the day price
 * (defaults 4.32 / 2.16 UAH per kWh). Prices and the night window are editable in Settings.
 */
final class Tariff {
    private Tariff() { }

    /** Minutes since midnight of an "HH:MM" string, or -1 when it cannot be read. */
    static int minutes(String hhmm) {
        return ChargeLogic.minutes(hhmm == null ? "" : hhmm.trim());
    }

    static ZoneId zone(Context c) {
        try { return ZoneId.of(Prefs.str(c, Prefs.ZONE)); }
        catch (java.time.DateTimeException e) {
            try { return ZoneId.of("Europe/Kyiv"); }
            catch (java.time.DateTimeException oldTzData) { return ZoneId.of("Europe/Kiev"); }
        }
    }

    static boolean twoZone(Context c) {
        return Prefs.flag(c, Prefs.NIGHT_ON) && minutes(Prefs.str(c, Prefs.NIGHT_START)) >= 0 && minutes(Prefs.str(c, Prefs.NIGHT_END)) >= 0;
    }

    /** True when the local time of t falls into the night zone (the zone may wrap over midnight). */
    static boolean nightAt(Context c, long t) {
        if (!twoZone(c)) return false;
        ZonedDateTime time = Instant.ofEpochMilli(t).atZone(zone(c));
        return ChargeLogic.inWindow(time.getHour() * 60 + time.getMinute(),
                minutes(Prefs.str(c, Prefs.NIGHT_START)), minutes(Prefs.str(c, Prefs.NIGHT_END)));
    }

    static double dayPrice(Context c) { return Math.max(0, Prefs.num(c, Prefs.TARIFF)); }

    static double nightPrice(Context c) { return twoZone(c) ? Math.max(0, Prefs.num(c, Prefs.TARIFF_NIGHT)) : dayPrice(c); }

    static double priceAt(Context c, long t) { return nightAt(c, t) ? nightPrice(c) : dayPrice(c); }

    /** Money for a session: energy per zone times the price that applied when it was recorded (or today's price if none was stored). */
    static double cost(Context c, History.Session s) {
        if (Double.isFinite(s.costKnown)) return s.costKnown;
        double pd = s.pDay > 0 ? s.pDay : dayPrice(c);
        double pn = s.pNight > 0 ? s.pNight : nightPrice(c);
        return s.kwhDay * pd + s.kwhNight * pn;
    }
}

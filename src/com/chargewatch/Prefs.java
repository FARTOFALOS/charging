package com.chargewatch;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    // connection
    static final String IP = "ip";
    static final String DEV_ID = "dev_id";
    static final String KEY = "local_key";
    static final String VERSION = "version";
    // data points
    static final String DP_CURRENT = "dp_current";
    static final String CURRENT_SCALE = "current_scale";
    static final String DP_STATE = "dp_state";
    static final String STATE_ERROR = "state_error";
    static final String DP_VOLTAGE = "dp_voltage";
    static final String DP_FAULT = "dp_fault";
    // alerts
    static final String THRESHOLD = "threshold";
    static final String LOW_V = "low_v";            // warn below this voltage (0 = off)
    static final String HIGH_V = "high_v";          // warn above this voltage (0 = off)
    static final String PLUGGED_MIN = "plugged_min";// car plugged but not charging for N minutes (0 = off)
    static final String TEMP_MAX = "temp_max";      // charger temperature warning, °C (0 = off)
    /** "voice" = speak what happened once (default); "melody" = loop an alarm until switched off. */
    static final String ALARM_MODE = "alarm_mode";
    static final String CONTROL_HAPTICS = "control_haptics";
    // remote
    static final String TG_TOKEN = "tg_token";
    static final String TG_CHAT = "tg_chat";
    // safety + money + car
    static final String MAX_AMPS = "max_amps";      // hard cap for any current this app may set
    static final String TARIFF = "tariff";          // day price per kWh
    static final String TARIFF_NIGHT = "tariff_night";
    static final String NIGHT_ON = "night_on";      // two-zone meter: cheaper night price
    static final String NIGHT_START = "night_start";
    static final String NIGHT_END = "night_end";
    static final String CURRENCY = "currency";
    static final String HISTORY_DAYS = "history_days"; // screen window; SQLite retains the full archive
    static final String CAR_KWH = "car_kwh";        // usable battery capacity, kWh
    static final String START_PCT = "start_pct";    // battery % when this session was plugged in
    static final String TARGET_PCT = "target_pct";  // wanted battery %
    static final String EFF = "eff";                // charging efficiency, %
    // automations (all off by default)
    static final String AUTO_SAG = "auto_sag";      // lower the current when the grid sags
    static final String SAG_V = "sag_v";
    static final String SAG_A = "sag_a";
    static final String AUTO_KWH = "auto_kwh";      // stop at this many kWh per session (0 = off)
    static final String AUTO_PCT = "auto_pct";      // stop at the target % (estimated)
    static final String SCHED_ON = "sched_on";
    static final String SCHED_START = "sched_start";
    static final String SCHED_STOP = "sched_stop";
    /** «Постоянная мощность» (ConstantPower, owner 18.12.2026): off by default; target kW; paused by a manual current. */
    static final String CP_ON = "cp_on";
    static final String CP_KW = "cp_kw";
    static final String CP_PAUSED = "cp_paused";
    static final String CAR_CONFIRMED = "car_estimate_confirmed";
    static final String CAR_SESSION = "car_estimate_session";
    static final String CAR_ENTERED = "car_estimate_entered";
    static final String CONTROL_VERIFIED = "control_124_verified";
    static final String MANUAL_HOLD = "manual_hold";
    static final String DEPARTURE = "departure_time";
    static final String ZONE = "time_zone";

    static final String[] STRING_KEYS = {IP, DEV_ID, VERSION, DP_CURRENT, CURRENT_SCALE, DP_STATE, STATE_ERROR,
            DP_VOLTAGE, DP_FAULT, THRESHOLD, LOW_V, HIGH_V, PLUGGED_MIN, TEMP_MAX, ALARM_MODE, TG_TOKEN, TG_CHAT,
            MAX_AMPS, TARIFF, TARIFF_NIGHT, NIGHT_ON, NIGHT_START, NIGHT_END, CURRENCY, HISTORY_DAYS, CAR_KWH, START_PCT,
            TARGET_PCT, EFF, AUTO_SAG, SAG_V, SAG_A, AUTO_KWH, AUTO_PCT, SCHED_ON, SCHED_START, SCHED_STOP,
            CP_ON, CP_KW, CP_PAUSED};

    /** Mark the legacy migration complete without replacing any user settings. */
    static void migrate(Context c) {
        SharedPreferences p = get(c);
        if (p.getBoolean("mig_v3", false)) return;
        SharedPreferences.Editor e = p.edit();
        // Never infer that a saved safety limit or a zero price was merely a default.
        e.putBoolean("mig_v3", true).apply();
    }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("chargewatch", Context.MODE_PRIVATE);
    }

    static boolean melodyMode(Context c) {
        return "melody".equals(get(c).getString(ALARM_MODE, "voice"));
    }

    private static String def(String key) {
        switch (key) {
            case MAX_AMPS: return "";
            case CONTROL_HAPTICS: return "1";
            case Feed.ON: return "1";
            case TARIFF: return "4.32";
            case TARIFF_NIGHT: return "2.16";
            case NIGHT_ON: return "1";
            case NIGHT_START: return "23:00";
            case NIGHT_END: return "07:00";
            case HISTORY_DAYS: return "90";
            case CURRENCY: return "грн";
            case LOW_V: return "200";
            case HIGH_V: return "250";
            case PLUGGED_MIN: return "10";
            case TEMP_MAX: return "60";
            case SAG_V: return "195";
            case SAG_A: return "10";
            case CP_ON: return "0";
            case CP_KW: return "";
            case CP_PAUSED: return "0";
            case AUTO_KWH: return "0";
            case AUTO_PCT: return "0";
            case CAR_KWH: return "";
            case START_PCT: return "";
            case ZONE: return "Europe/Kyiv";
            case TARGET_PCT: return "80";
            case EFF: return "90";
            case SCHED_START: return "23:00";
            case SCHED_STOP: return "07:00";
            case THRESHOLD: return "3";
            case DP_VOLTAGE: return "102";
            case DP_FAULT: return "10";
            case DP_STATE: return "101";
            case DP_CURRENT: return "105";
            case CURRENT_SCALE: return "10";
            default: return "";
        }
    }

    static String str(Context c, String key) {
        return get(c).getString(key, def(key));
    }

    static double num(Context c, String key) {
        try {
            double number = Double.parseDouble(str(c, key).trim().replace(',', '.'));
            if (Double.isFinite(number)) return number;
            throw new NumberFormatException("non-finite");
        }
        catch (Exception e) {
            try { return Double.parseDouble(def(key)); } catch (Exception e2) { return 0; }
        }
    }

    static boolean flag(Context c, String key) {
        return "1".equals(str(c, key)); // str() applies the per-key default (the two-zone tariff is on by default)
    }

    private Prefs() { }
}

package com.chargewatch;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static final String IP = "ip";
    static final String DEV_ID = "dev_id";
    static final String KEY = "local_key";
    static final String VERSION = "version";
    static final String DP_CURRENT = "dp_current";
    static final String CURRENT_SCALE = "current_scale";
    static final String THRESHOLD = "threshold";
    static final String DP_STATE = "dp_state";
    static final String STATE_ERROR = "state_error";
    static final String DP_VOLTAGE = "dp_voltage";
    static final String DP_FAULT = "dp_fault";
    /** "voice" = speak what happened once (default); "melody" = loop an alarm until switched off. */
    static final String ALARM_MODE = "alarm_mode";

    static boolean melodyMode(Context c) {
        return "melody".equals(get(c).getString(ALARM_MODE, "voice"));
    }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("chargewatch", Context.MODE_PRIVATE);
    }

    private Prefs() { }
}

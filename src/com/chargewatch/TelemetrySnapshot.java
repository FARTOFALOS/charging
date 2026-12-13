package com.chargewatch;

import org.json.JSONObject;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Coherent immutable snapshot. Per-field timestamps do not advance on unrelated delta frames. */
final class TelemetrySnapshot {
    final long receivedAt, maxAge;
    final Map<String, Object> values;
    final Map<String, Long> observedAt;
    TelemetrySnapshot(long receivedAt, Map<String, Object> values, Map<String, Long> observedAt) {
        this(receivedAt, values, observedAt, 15000);
    }
    TelemetrySnapshot(long receivedAt, Map<String, Object> values, Map<String, Long> observedAt, long maxAge) {
        this.maxAge = maxAge;
        this.receivedAt = receivedAt;
        this.values = Collections.unmodifiableMap(new TreeMap<>(values));
        this.observedAt = Collections.unmodifiableMap(new TreeMap<>(observedAt));
    }
    boolean isFresh(long now) { return receivedAt > 0 && now >= receivedAt && now - receivedAt < maxAge; }
    boolean fresh(String dp, long now) {
        Long t = observedAt.get(dp);
        return t != null && now >= t && now - t < maxAge;
    }
    double number(String dp, double scale, long now) {
        if (!fresh(dp, now) || !Double.isFinite(scale) || scale <= 0) return Double.NaN;
        try { double v = Double.parseDouble(String.valueOf(values.get(dp))) / scale;
            return Double.isFinite(v) ? v : Double.NaN;
        } catch (Exception ignored) { return Double.NaN; }
    }
    JSONObject json() { return new JSONObject(values); }
}

package com.chargewatch;

/** Device-derived limits only; no guessed 32A capability. Pure Java for deterministic tests. */
final class ChargerCapabilities {
    static int[] currentSpec(String nominal) {
        if (nominal == null) return null;
        switch (nominal) {
            case "Max16A": return new int[]{114, 8, 16};
            case "Max32A": return new int[]{115, 8, 32};
            case "Max40A": return new int[]{116, 8, 40};
            case "Max50A": return new int[]{117, 8, 50};
            case "Max80A": return new int[]{126, 24, 80};
            default: return null;
        }
    }
    static boolean validCurrent(int[] spec, double cap, double requested) {
        return spec != null && Double.isFinite(cap) && Double.isFinite(requested)
            && requested == Math.floor(requested) && requested >= spec[1]
            && requested <= Math.min(spec[2], cap);
    }
}

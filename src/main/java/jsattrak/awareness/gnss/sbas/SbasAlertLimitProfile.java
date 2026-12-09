package jsattrak.awareness.gnss.sbas;

import java.util.Locale;

/**
 * Aviation SBAS Alert Limit profiles and DO-229 integrity multiplier constants (K_H, K_V).
 */
public enum SbasAlertLimitProfile {
    NPA("NPA (Non-Precision Approach)", 556.0, Double.NaN, 6.18, Double.NaN),
    APV_I("APV-I", 40.0, 50.0, 6.0, 5.33),
    LPV_200("LPV-200", 40.0, 35.0, 6.0, 5.33),
    CAT_I("CAT-I", 40.0, 10.0, 6.0, 5.33);

    private final String displayName;
    private final double halMeters;
    private final double valMeters;
    private final double kh;
    private final double kv;

    SbasAlertLimitProfile(
            String displayName,
            double halMeters,
            double valMeters,
            double kh,
            double kv) {
        this.displayName = displayName;
        this.halMeters = halMeters;
        this.valMeters = valMeters;
        this.kh = kh;
        this.kv = kv;
    }

    public String displayName() {
        return displayName;
    }

    public double halMeters() {
        return halMeters;
    }

    public double valMeters() {
        return valMeters;
    }

    public double kh() {
        return kh;
    }

    public double kv() {
        return kv;
    }

    /**
     * Returns {@code true} when finite protection levels fall within this profile's HAL (and VAL
     * when defined; {@link #NPA} has no vertical alert limit).
     */
    public boolean isSatisfiedBy(double hplM, double vplM) {
        if (!Double.isFinite(hplM) || hplM < 0.0 || hplM > halMeters) {
            return false;
        }
        if (Double.isNaN(valMeters)) {
            return true;
        }
        return Double.isFinite(vplM) && vplM >= 0.0 && vplM <= valMeters;
    }

    /**
     * Parses a profile name (accepting enum names or hyphenated labels like {@code "LPV-200"}),
     * returning {@code fallback} when null, blank, or unrecognized.
     */
    public static SbasAlertLimitProfile fromNameOrDefault(String name, SbasAlertLimitProfile fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String norm = name.trim().toUpperCase(Locale.US).replace('-', '_').replace(' ', '_');
        if (norm.startsWith("NPA")) {
            return NPA;
        }
        for (SbasAlertLimitProfile profile : values()) {
            if (profile.name().equals(norm)) {
                return profile;
            }
        }
        return fallback;
    }
}

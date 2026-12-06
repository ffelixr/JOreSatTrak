package jsattrak.awareness.gnss.ionosphere;

import java.util.Locale;

/**
 * GNSS carrier frequency bands used for first-order ionospheric group delay conversion.
 */
public enum IonosphereBand {
    L1_E1("L1 / E1 (1575.42 MHz)", "L1/E1", 1575.42e6),
    L2("L2 (1227.60 MHz)", "L2", 1227.60e6),
    L5_E5A("L5 / E5a (1176.45 MHz)", "L5/E5a", 1176.45e6),
    B1I("B1I (1561.098 MHz)", "B1I", 1561.098e6);

    private static final double K_IONO_M3_PER_TECU_S2 = 40.308e16;

    private final String displayName;
    private final String shortLabel;
    private final double frequencyHz;

    IonosphereBand(String displayName, String shortLabel, double frequencyHz) {
        this.displayName = displayName;
        this.shortLabel = shortLabel;
        this.frequencyHz = frequencyHz;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getShortLabel() {
        return shortLabel;
    }

    public double getFrequencyHz() {
        return frequencyHz;
    }

    /**
     * Vertical or slant single-frequency ionospheric group delay factor in meters per TECU.
     */
    public double delayMetersPerTecu() {
        return K_IONO_M3_PER_TECU_S2 / (frequencyHz * frequencyHz);
    }

    /**
     * First-order ionospheric group delay in meters for the given TEC in TECU.
     */
    public double delayMetersForTecu(double tecu) {
        if (!Double.isFinite(tecu)) {
            return Double.NaN;
        }
        return delayMetersPerTecu() * tecu;
    }

    public static IonosphereBand fromString(String value) {
        if (value == null || value.isBlank()) {
            return L1_E1;
        }
        String normalized = value.trim().toUpperCase(Locale.US);
        for (IonosphereBand band : values()) {
            if (band.name().equals(normalized)) {
                return band;
            }
        }
        return L1_E1;
    }
}

package jsattrak.awareness.gnss.sbas;

import java.util.Locale;

/**
 * Active integrity calculation source driving Layer 5 HPL/VPL outputs.
 */
public enum SbasIntegrityMode {
    NOMINAL_SDD("Nominal SDD"),
    EMS_DECODED("EMS File (DO-229)"),
    NMEA_RECEIVER("NMEA Receiver Log"),
    TRAINING_SCENARIO("Training Scenario");

    private final String displayName;

    SbasIntegrityMode(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public static SbasIntegrityMode fromNameOrDefault(String name, SbasIntegrityMode fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String norm = name.trim().toUpperCase(Locale.US).replace('-', '_').replace(' ', '_');
        for (SbasIntegrityMode mode : values()) {
            if (mode.name().equals(norm)) {
                return mode;
            }
        }
        return fallback;
    }
}

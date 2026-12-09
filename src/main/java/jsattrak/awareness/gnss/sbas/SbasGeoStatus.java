package jsattrak.awareness.gnss.sbas;

import java.util.Locale;

/**
 * Operational / integrity status of an SBAS GEO satellite.
 */
public enum SbasGeoStatus {
    OPERATIONAL("Operational"),
    DEGRADED("Degraded"),
    TEST_DO_NOT_USE("Test / Do Not Use"),
    UNHEALTHY("Unhealthy"),
    UNKNOWN("Unknown");

    private final String displayName;

    SbasGeoStatus(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public boolean isUsable() {
        return this == OPERATIONAL || this == DEGRADED;
    }

    public static SbasGeoStatus fromNameOrDefault(String name, SbasGeoStatus fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String norm = name.trim().toUpperCase(Locale.US).replace('-', '_').replace(' ', '_');
        for (SbasGeoStatus status : values()) {
            if (status.name().equals(norm)) {
                return status;
            }
        }
        return fallback;
    }
}

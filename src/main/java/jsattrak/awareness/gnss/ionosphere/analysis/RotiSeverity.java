package jsattrak.awareness.gnss.ionosphere.analysis;

/**
 * Ionospheric scintillation / Rate-of-TEC Index (ROTI) severity tiers per Spec §6.4.
 */
public enum RotiSeverity {
    QUIET("Quiet"),
    MODERATE("Moderate"),
    STRONG("Strong"),
    SEVERE("Severe");

    private final String displayName;

    RotiSeverity(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    /**
     * Classifies ROTI in {@code TECU/min}:
     * {@code < 0.25 -> QUIET}, {@code < 0.50 -> MODERATE}, {@code < 1.00 -> STRONG}, {@code >= 1.00 -> SEVERE}.
     */
    public static RotiSeverity fromRoti(double rotiTecuPerMin) {
        if (!Double.isFinite(rotiTecuPerMin) || rotiTecuPerMin < 0.25) {
            return QUIET;
        }
        if (rotiTecuPerMin < 0.50) {
            return MODERATE;
        }
        if (rotiTecuPerMin < 1.00) {
            return STRONG;
        }
        return SEVERE;
    }
}

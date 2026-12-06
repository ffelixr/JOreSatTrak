package jsattrak.awareness.gnss.ionosphere;

import java.util.Locale;

/**
 * Selectable Layer-4 ionospheric map metric for 2D, Polar, and 3D heatmap overlays.
 */
public enum IonosphereMapMetric {
    VTEC_TECU("Vertical TEC", "TECU"),
    SINGLE_FREQ_DELAY_M("Single-Freq Delay", "m"),
    TEC_ANOMALY_TECU("TEC Anomaly (\u0394TEC)", "TECU"),
    VTEC_RMS_TECU("VTEC Uncertainty (RMS)", "TECU"),
    IGS_ROTI_MAP("IGS Polar ROTI", "TECU/min");

    private final String displayName;
    private final String unit;

    IonosphereMapMetric(String displayName, String unit) {
        this.displayName = displayName;
        this.unit = unit;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getUnit() {
        return unit;
    }

    public static IonosphereMapMetric fromString(String value) {
        if (value == null || value.isBlank()) {
            return VTEC_TECU;
        }
        String normalized = value.trim().toUpperCase(Locale.US);
        for (IonosphereMapMetric metric : values()) {
            if (metric.name().equals(normalized)) {
                return metric;
            }
        }
        return VTEC_TECU;
    }
}

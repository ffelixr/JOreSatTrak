package jsattrak.awareness.gnss.ionosphere;

import jsattrak.awareness.gnss.geometry.GnssObserverPosition;

/**
 * Educational latitude presets for Layer-4 observer slant-TEC and IPP exploration across the
 * Equatorial Ionization Anomaly (EIA), mid-latitudes, and the auroral oval.
 */
public enum IonosphereObserverPreset {
    EQUATORIAL_EIA("Equatorial EIA (15\u00b0N, 0\u00b0E)", 15.0, 0.0, 100.0),
    MID_LATITUDE("Mid-Latitude (40.4\u00b0N, 3.7\u00b0W)", 40.4168, -3.7038, 650.0),
    AURORAL_OVAL("Auroral Oval (69.6\u00b0N, 18.9\u00b0E)", 69.6492, 18.9553, 100.0);

    private final String displayName;
    private final double latDeg;
    private final double lonDeg;
    private final double altMeters;

    IonosphereObserverPreset(String displayName, double latDeg, double lonDeg, double altMeters) {
        this.displayName = displayName;
        this.latDeg = latDeg;
        this.lonDeg = lonDeg;
        this.altMeters = altMeters;
    }

    public String getDisplayName() {
        return displayName;
    }

    public double getLatDeg() {
        return latDeg;
    }

    public double getLonDeg() {
        return lonDeg;
    }

    public double getAltMeters() {
        return altMeters;
    }

    public GnssObserverPosition toObserverPosition() {
        return new GnssObserverPosition(displayName, latDeg, lonDeg, altMeters);
    }

    @Override
    public String toString() {
        return displayName;
    }
}

package jsattrak.awareness.gnss.ionosphere.analysis;

import jsattrak.awareness.gnss.GnssConstellation;

/**
 * Single dual-frequency carrier-phase Rate-of-TEC (ROT) and 5-minute ROTI sample for a PRN.
 */
public record RotiEpochPoint(
        long epochMillis,
        String prnId,
        GnssConstellation constellation,
        double rotTecuPerMin,
        double rotiTecuPerMin,
        double elevationDeg,
        double azimuthDeg,
        double ippLatDeg,
        double ippLonDeg) {
}

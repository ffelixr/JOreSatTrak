package jsattrak.awareness.gnss.sbas.analysis;

import jsattrak.awareness.gnss.GnssConstellation;

/**
 * Immutable per-satellite RTCA DO-229 error variance budget and eligibility record.
 */
public record SbasSatelliteVarianceEntry(
        String prnId,
        GnssConstellation constellation,
        double azimuthDeg,
        double elevationDeg,
        double ippLatDeg,
        double ippLonDeg,
        int udrei,
        int givei,
        double sigmaFltMeters,
        double sigmaUireMeters,
        double sigmaAirMeters,
        double sigmaTropoMeters,
        double sigmaTotalMeters,
        boolean included,
        String exclusionReason) {

    public SbasSatelliteVarianceEntry {
        prnId = prnId != null ? prnId : "";
        exclusionReason = included ? "" : (exclusionReason != null ? exclusionReason : "Excluded");
    }
}

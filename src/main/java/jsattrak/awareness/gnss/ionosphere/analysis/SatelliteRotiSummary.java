package jsattrak.awareness.gnss.ionosphere.analysis;

import jsattrak.awareness.gnss.GnssConstellation;

/**
 * Per-satellite ROTI summary statistics, cycle-slip arc split count, and peak IPP location.
 */
public record SatelliteRotiSummary(
        String prnId,
        GnssConstellation constellation,
        int validRotSamples,
        int validRotiSamples,
        int arcSplits,
        double meanRotiTecuPerMin,
        double p95RotiTecuPerMin,
        double maxRotiTecuPerMin,
        double peakIppLatDeg,
        double peakIppLonDeg,
        double peakElevationDeg,
        RotiSeverity severity,
        RotiSeverity peakSeverity) {

    public SatelliteRotiSummary {
        severity = severity != null ? severity : RotiSeverity.QUIET;
        peakSeverity = peakSeverity != null ? peakSeverity : RotiSeverity.QUIET;
    }
}

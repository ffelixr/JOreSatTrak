package jsattrak.awareness.gnss.ionosphere.analysis;

import java.util.List;

/**
 * Station-level dual-frequency RINEX ROTI analysis with explicit source and elevation-filter provenance.
 */
public record StationRotiAnalysis(
        String stationId,
        String obsSourceLabel,
        long firstEpochMillis,
        long lastEpochMillis,
        double elevationMaskDeg,
        double shellHeightKm,
        boolean elevationFiltered,
        String elevationFilterNote,
        int totalArcSplits,
        int dualFreqSatelliteCount,
        double p95RotiTecuPerMin,
        double maxRotiTecuPerMin,
        RotiSeverity severity,
        RotiSeverity peakSeverity,
        List<SatelliteRotiSummary> satelliteSummaries,
        List<RotiEpochPoint> epochSeries) {

    public StationRotiAnalysis {
        stationId = stationId != null ? stationId : "";
        obsSourceLabel = obsSourceLabel != null ? obsSourceLabel : "";
        elevationFilterNote = elevationFilterNote != null ? elevationFilterNote : "";
        severity = severity != null ? severity : RotiSeverity.QUIET;
        peakSeverity = peakSeverity != null ? peakSeverity : RotiSeverity.QUIET;
        satelliteSummaries = satelliteSummaries != null ? List.copyOf(satelliteSummaries) : List.of();
        epochSeries = epochSeries != null ? List.copyOf(epochSeries) : List.of();
    }
}

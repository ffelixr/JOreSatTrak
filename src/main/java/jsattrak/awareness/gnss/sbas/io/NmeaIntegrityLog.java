package jsattrak.awareness.gnss.sbas.io;

import java.util.List;
import java.util.Map;

/**
 * Immutable parsed summary of an NMEA-0183 GNSS receiver integrity log ({@code GGA}, {@code GSA},
 * {@code GBS}, {@code GST}).
 */
public record NmeaIntegrityLog(
        String sourceName,
        int validSentences,
        int rejectedSentences,
        Map<String, Integer> sentenceTypeCounts,
        int fixQuality,
        String diffStationId,
        double diffAgeSec,
        int numSatellitesUsed,
        double latDeg,
        double lonDeg,
        double altMeters,
        double hdop,
        double vdop,
        double pdop,
        double gstRmsMeters,
        double gstStdMajorMeters,
        double gstStdMinorMeters,
        double gstSigmaLatMeters,
        double gstSigmaLonMeters,
        double gstSigmaAltMeters,
        double gbsErrLatMeters,
        double gbsErrLonMeters,
        double gbsErrAltMeters,
        String gbsFailedPrn,
        double sigmaHorizMeters,
        double sigmaVertMeters,
        double estimatedHplMeters,
        double estimatedVplMeters,
        List<String> usedPrns) {

    public NmeaIntegrityLog {
        sourceName = sourceName != null ? sourceName : "";
        sentenceTypeCounts = sentenceTypeCounts != null ? Map.copyOf(sentenceTypeCounts) : Map.of();
        diffStationId = diffStationId != null ? diffStationId : "";
        gbsFailedPrn = gbsFailedPrn != null ? gbsFailedPrn : "";
        usedPrns = usedPrns != null ? List.copyOf(usedPrns) : List.of();
    }

    /**
     * Returns {@code true} when {@code GGA} fix quality equals {@code 2} (DGPS / SBAS).
     */
    public boolean isSbasFixActive() {
        return fixQuality == 2;
    }

    /**
     * Returns {@code true} when finite receiver protection bounds were derived from {@code GST}/{@code GBS}.
     */
    public boolean hasIntegrityBounds() {
        return Double.isFinite(estimatedHplMeters) && Double.isFinite(estimatedVplMeters);
    }
}

package jsattrak.awareness.gnss.sbas.net;

import java.util.Map;

/**
 * Result of parsing an operator GEO status feed, including explicit SPA/JS shell detection.
 */
public record ParseStatusResult(
        Map<Integer, GeoOperatorUpdate> updatesByPrn,
        boolean htmlShellDetected) {

    public ParseStatusResult {
        updatesByPrn = updatesByPrn != null ? Map.copyOf(updatesByPrn) : Map.of();
    }
}

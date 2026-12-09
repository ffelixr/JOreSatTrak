package jsattrak.awareness.gnss.sbas.net;

import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasSystem;

/**
 * Operator-published operational/integrity status update for an SBAS GEO PRN.
 */
public record GeoOperatorUpdate(
        int prn,
        SbasSystem system,
        SbasGeoStatus status,
        String statusDetail,
        String sourceName,
        long fetchedAtMillis) {

    public GeoOperatorUpdate {
        if (system == null) {
            system = SbasSystem.fromPrn(prn).orElse(null);
        }
        status = status != null ? status : SbasGeoStatus.UNKNOWN;
        statusDetail = statusDetail != null ? statusDetail : "";
        sourceName = sourceName != null ? sourceName : "";
    }
}

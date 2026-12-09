package jsattrak.awareness.gnss.sbas;

/**
 * Immutable propagated and operator-status snapshot for an SBAS GEO satellite.
 */
public record SbasGeoSatellite(
        int prn,
        SbasSystem system,
        String name,
        String noradId,
        double subSatelliteLonDeg,
        double geodeticLatDeg,
        double geodeticLonDeg,
        double altMeters,
        double azimuthDeg,
        double elevationDeg,
        boolean visibleAtObserver,
        boolean mt0TestMode,
        SbasGeoStatus status,
        String statusDetail,
        String tleSourceLabel) {

    public SbasGeoSatellite {
        name = name != null ? name : "";
        noradId = noradId != null ? noradId : "";
        status = status != null ? status : SbasGeoStatus.UNKNOWN;
        statusDetail = statusDetail != null ? statusDetail : "";
        tleSourceLabel = tleSourceLabel != null ? tleSourceLabel : "";
    }
}

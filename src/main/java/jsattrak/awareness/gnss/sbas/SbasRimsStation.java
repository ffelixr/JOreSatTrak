package jsattrak.awareness.gnss.sbas;

/**
 * Immutable ground monitoring / reference station record (EGNOS RIMS/MCC, WAAS WRS, MSAS MCS/MRS,
 * GAGAN INRES, SDCM).
 */
public record SbasRimsStation(
        String code,
        String name,
        SbasSystem system,
        String country,
        double latDeg,
        double lonDeg,
        String role) {

    public SbasRimsStation {
        code = code != null ? code : "";
        name = name != null ? name : "";
        country = country != null ? country : "";
        role = role != null ? role : "";
    }
}

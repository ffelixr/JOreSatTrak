package jsattrak.awareness.gnss.sbas.io;

/**
 * Immutable RTCA DO-229 long-term satellite orbit and clock error correction (MT 24 / MT 25).
 */
public record SbasLongTermCorrection(
        String prnId,
        double dxMeters,
        double dyMeters,
        double dzMeters,
        double daf0Sec,
        double daf1SecPerSec,
        int iode,
        long tocEpochMillis) {

    public SbasLongTermCorrection {
        prnId = prnId != null ? prnId : "";
    }
}

package jsattrak.awareness.gnss.sbas.io;

import java.util.List;
import java.util.Map;
import jsattrak.awareness.gnss.sbas.SbasSystem;

/**
 * Immutable decoded RTCA DO-229 SBAS correction and integrity snapshot for one SBAS GEO PRN.
 */
public record SbasCorrectionSnapshot(
        int sbasPrn,
        SbasSystem system,
        long epochMillis,
        boolean mt0TestMode,
        int iodp,
        int iodi,
        Map<String, SbasFastCorrection> fastCorrections,
        Map<String, SbasLongTermCorrection> longTermCorrections,
        List<SbasIgpPoint> igpPoints,
        Map<Integer, Integer> messageTypeCounts,
        int crcValidFrames,
        int crcRejectedFrames,
        String sourceName) {

    public SbasCorrectionSnapshot {
        fastCorrections = fastCorrections != null ? Map.copyOf(fastCorrections) : Map.of();
        longTermCorrections = longTermCorrections != null ? Map.copyOf(longTermCorrections) : Map.of();
        igpPoints = igpPoints != null ? List.copyOf(igpPoints) : List.of();
        messageTypeCounts = messageTypeCounts != null ? Map.copyOf(messageTypeCounts) : Map.of();
        sourceName = sourceName != null ? sourceName : "";
    }

    /**
     * Returns {@code true} when this GEO has at least one CRC-valid decoded frame and is not in
     * {@code MT 0} Test / Do Not Use mode.
     */
    public boolean isOperational() {
        return !mt0TestMode && crcValidFrames > 0;
    }

    /**
     * Returns {@code true} when this GEO is operational and {@code prnId} has an active fast
     * correction with {@code 0 <= udrei <= 13}.
     */
    public boolean isPrnEligible(String prnId) {
        if (mt0TestMode || crcValidFrames <= 0 || prnId == null || prnId.isBlank()) {
            return false;
        }
        SbasFastCorrection fc = fastCorrections.get(prnId);
        return fc != null && fc.isEligible();
    }
}

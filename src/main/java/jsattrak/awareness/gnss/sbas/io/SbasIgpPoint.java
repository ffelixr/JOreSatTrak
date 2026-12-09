package jsattrak.awareness.gnss.sbas.io;

/**
 * Immutable RTCA DO-229 Ionospheric Grid Point (IGP) vertical delay and GIVEI bound (MT 18 + MT 26).
 */
public record SbasIgpPoint(
        int band,
        int igpIndex,
        double latDeg,
        double lonDeg,
        double verticalDelayMeters,
        int givei,
        long epochMillis) {

    /**
     * Returns {@code true} when this IGP is monitored ({@code 0 <= givei <= 14}) with a finite
     * vertical delay; {@code 15} or non-finite delay means Not Monitored per RTCA DO-229 Table A-29.
     */
    public boolean isMonitored() {
        return givei >= 0 && givei <= 14 && Double.isFinite(verticalDelayMeters);
    }
}

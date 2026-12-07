package jsattrak.awareness.gnss.sbas.io;

/**
 * Immutable RTCA DO-229 fast pseudorange correction and integrity indicator (UDREI) for one GNSS PRN.
 */
public record SbasFastCorrection(
        String prnId,
        double fcMeters,
        int udrei,
        int iodf,
        long epochMillis) {

    public SbasFastCorrection {
        prnId = prnId != null ? prnId : "";
    }

    /**
     * Returns {@code true} when {@code udrei} is monitored and usable ({@code 0 <= udrei <= 13}).
     * Values {@code 14} (Not Monitored) and {@code 15} (Do Not Use) are strictly ineligible.
     */
    public boolean isEligible() {
        return udrei >= 0 && udrei <= 13;
    }

    public boolean isNotMonitored() {
        return udrei == 14;
    }

    public boolean isDoNotUse() {
        return udrei == 15;
    }
}

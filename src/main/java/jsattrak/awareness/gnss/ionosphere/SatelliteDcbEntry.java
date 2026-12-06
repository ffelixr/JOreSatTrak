package jsattrak.awareness.gnss.ionosphere;

import java.util.Objects;
import jsattrak.awareness.gnss.GnssConstellation;

/**
 * Immutable IONEX satellite differential code bias (P1-P2) entry.
 */
public record SatelliteDcbEntry(
        String prnId,
        GnssConstellation constellation,
        double biasNs,
        double rmsNs) {

    private static final double SPEED_OF_LIGHT_M_PER_NS = 0.299792458;
    private static final double L1_L2_NS_PER_TECU = 0.351;

    public SatelliteDcbEntry {
        Objects.requireNonNull(prnId, "prnId");
        prnId = prnId.trim();
        if (constellation == null && !prnId.isEmpty()) {
            constellation = GnssConstellation.fromPrefix(prnId.charAt(0));
        }
    }

    public double biasMeters() {
        return biasNs * SPEED_OF_LIGHT_M_PER_NS;
    }

    public double equivalentTecuL1L2() {
        return biasNs / L1_L2_NS_PER_TECU;
    }
}

package jsattrak.awareness.gnss.ionosphere.analysis;

import java.util.List;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;

/**
 * Immutable observer-centric ionospheric VTEC, zenith delay, per-satellite IPP slant TEC,
 * and explicit sky/dataset provenance snapshot at a single epoch.
 */
public record ObserverIonosphereAnalysis(
        long requestedEpochMillis,
        long effectiveEpochMillis,
        GnssObserverPosition observer,
        IonosphereBand band,
        double shellHeightKm,
        double observerVtecTecu,
        double observerAnomalyTecu,
        double observerRmsTecu,
        double observerZenithDelayM,
        double observerL1DelayM,
        double observerL2DelayM,
        double observerL5DelayM,
        double maxSlantTecTecu,
        double maxSlantDelayM,
        List<SatelliteIppSample> ippSamples,
        String skySourceLabel,
        boolean illustrativeSky,
        String epochModeLabel,
        String datasetSourceLabel,
        String anomalyBaselineLabel,
        String statusNote) {

    public ObserverIonosphereAnalysis {
        band = band != null ? band : IonosphereBand.L1_E1;
        ippSamples = ippSamples != null ? List.copyOf(ippSamples) : List.of();
        skySourceLabel = skySourceLabel != null ? skySourceLabel : "";
        epochModeLabel = epochModeLabel != null ? epochModeLabel : "";
        datasetSourceLabel = datasetSourceLabel != null ? datasetSourceLabel : "";
        anomalyBaselineLabel = anomalyBaselineLabel != null ? anomalyBaselineLabel : "";
        statusNote = statusNote != null ? statusNote : "";
    }
}

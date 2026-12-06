package jsattrak.awareness.gnss.ionosphere.analysis;

/**
 * Single epoch point along an observer's ionospheric VTEC, anomaly, and delay time-series.
 */
public record ObserverTimeSeriesPoint(
        long epochMillis,
        double observerVtecTecu,
        double observerAnomalyTecu,
        double observerRmsTecu,
        double observerZenithDelayM,
        double maxVisibleSlantDelayM) {
}

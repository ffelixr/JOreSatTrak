package jsattrak.awareness.gnss.ionosphere.analysis;

import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;
import jsattrak.awareness.gnss.geometry.GnssOrbitSource;

/**
 * Per-satellite Modified Single-Layer Model (MSLM) ionospheric pierce point (IPP), slant TEC,
 * and multi-band first-order ionospheric range delay relative to an observer.
 */
public record SatelliteIppSample(
        String prnId,
        GnssConstellation constellation,
        GnssDisplayStatus status,
        double azimuthDeg,
        double elevationDeg,
        double ippLatDeg,
        double ippLonDeg,
        double mappingFactor,
        double vtecAtIppTecu,
        double anomalyAtIppTecu,
        double slantTecTecu,
        double selectedBandDelayM,
        double l1DelayM,
        double l2DelayM,
        double l5DelayM,
        GnssOrbitSource orbitSource) {
}

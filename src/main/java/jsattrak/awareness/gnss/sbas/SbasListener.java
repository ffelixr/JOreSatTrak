package jsattrak.awareness.gnss.sbas;

/**
 * Listener notified when Layer-5 SBAS GEO status/orbits, service notices, decoded corrections,
 * protection level ({@code HPL}/{@code VPL}) solutions, provenance, map visibility, or status
 * messages change.
 */
public interface SbasListener {

    default void onSbasDataChanged() {
    }

    default void onMapOverlayStateChanged(boolean enabled) {
    }

    default void onSbasStatusMessage(String message, boolean isWarning) {
    }
}

package jsattrak.awareness.gnss.ionosphere;

/**
 * Listener notified when Layer-4 ionosphere datasets, sampled grids, space-weather snapshots,
 * ROTI analyses, observer IPPs, map visibility, or status messages change.
 */
public interface IonosphereListener {

    default void onIonosphereDataChanged() {
    }

    default void onMapOverlayStateChanged(boolean enabled) {
    }

    default void onIonosphereStatusMessage(String message, boolean isWarning) {
    }
}

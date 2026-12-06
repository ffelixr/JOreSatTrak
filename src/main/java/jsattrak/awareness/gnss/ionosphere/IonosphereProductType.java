package jsattrak.awareness.gnss.ionosphere;

/**
 * Origin and product classification for loaded ionosphere TEC or ROTI datasets.
 */
public enum IonosphereProductType {
    GLOTEC_LIVE("NOAA GloTEC Live"),
    IONEX_RAPID("IONEX Rapid"),
    IONEX_PREDICTED("IONEX Predicted"),
    IONEX_FINAL("IONEX Final"),
    LOCAL_IONEX("Local IONEX"),
    IGS_ROTI("IGS ROTI"),
    TRAINING_QUIET("Training: Quiet Solar Day"),
    TRAINING_STORM("Training: G4 Geomagnetic Storm");

    private final String displayName;

    IonosphereProductType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isTraining() {
        return this == TRAINING_QUIET || this == TRAINING_STORM;
    }
}

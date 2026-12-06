package jsattrak.awareness.gnss.ionosphere;

/**
 * Selectable Layer-4 ionosphere dataset source modes exposed by {@link GnssIonosphereService}.
 */
public enum IonosphereDatasetChoice {
    LIVE_GLOTEC("Live: NOAA GloTEC (Real-Time + Anomaly)"),
    LIVE_PUBLIC_IONEX("Live: IGS/CODE IONEX (Rapid/Pred + DCBs)"),
    LIVE_CDDIS_IONEX("Live: CDDIS IGS IONEX"),
    LOCAL_FILE("Local File"),
    TRAINING_QUIET_DAY("Training: Quiet Solar Day"),
    TRAINING_G4_STORM("Training: G4 Geomagnetic Storm");

    private final String displayName;

    IonosphereDatasetChoice(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isTraining() {
        return this == TRAINING_QUIET_DAY || this == TRAINING_G4_STORM;
    }

    public boolean isLive() {
        return this == LIVE_GLOTEC || this == LIVE_PUBLIC_IONEX || this == LIVE_CDDIS_IONEX;
    }

    @Override
    public String toString() {
        return displayName;
    }
}

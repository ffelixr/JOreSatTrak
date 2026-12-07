package jsattrak.awareness.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;

/**
 * Top-level configuration model for launch, TLE, and GNSS awareness feeds.
 */
public class AwarenessSettings {

    public static final int CURRENT_SCHEMA_VERSION = 5;

    private int schemaVersion;
    private boolean autoFetchOnStartup;
    private int defaultHorizonDays = 7;
    private Boolean gnssFeedEnabled = Boolean.TRUE;
    private Boolean gnssShowOrbitRings3d = Boolean.TRUE;
    private Map<String, Boolean> gnssConstellationEnabled = defaultConstellationMap();
    private Map<String, Boolean> gnssStatusFilter = defaultStatusFilterMap();
    private Double gnssElevationMaskDeg = 10.0;
    private Boolean gnssIncludeNonOperationalInDop = Boolean.FALSE;
    private String gnssDopHeatmapMetric = "PDOP";
    private Double gnssDopHeatmapResolutionDeg = 5.0;
    private Double gnssDopHeatmapOpacity = 0.45;
    private Double gnssObserverLatDeg = 40.4168;
    private Double gnssObserverLonDeg = -3.7038;
    private Double gnssObserverAltMeters = 650.0;
    private Map<String, Boolean> gnssStationNetworksEnabled = defaultStationNetworksMap();
    private Double gnssRegionalScanRadiusKm = 250.0;
    private Integer gnssRegionalScanMaxStations = 6;
    private Double gnssStationMaskDeg = 10.0;
    private String ionosphereMapMetric = "VTEC_TECU";
    private String ionosphereBand = "L1_E1";
    private Double ionosphereHeatmapOpacity = 0.45;
    private Boolean ionosphereSyncSimClock = Boolean.FALSE;
    private Boolean ionosphereShowIpps = Boolean.FALSE;
    private Double ionosphereRotiElevMaskDeg = 15.0;
    private String sbasSelectedSystem = "EGNOS";
    private String sbasAlertLimitProfile = "LPV_200";
    private String sbasIntegrityMode = "NOMINAL_SDD";
    private Boolean sbasShowCoverageFootprints = Boolean.TRUE;
    private Boolean sbasShowRimsStations = Boolean.TRUE;
    private Boolean sbasShowIgpGrid = Boolean.FALSE;
    private Double sbasOverlayOpacity = 0.35;
    private List<DataSourceConfig> sources = new ArrayList<>();

    public AwarenessSettings() {
    }

    /**
     * Builds the default offline-first settings with public LL2, CelesTrak, and GNSS endpoints.
     */
    public static AwarenessSettings createDefaults() {
        AwarenessSettings settings = new AwarenessSettings();
        settings.setSchemaVersion(CURRENT_SCHEMA_VERSION);
        settings.setAutoFetchOnStartup(false);
        settings.setDefaultHorizonDays(7);
        settings.setGnssFeedEnabled(true);
        settings.setGnssShowOrbitRings3d(true);
        settings.setGnssConstellationEnabled(defaultConstellationMap());
        settings.setGnssStatusFilter(defaultStatusFilterMap());

        List<DataSourceConfig> defaults = new ArrayList<>();
        defaults.add(new DataSourceConfig(
                "ll2-public",
                DataSourceConfig.FeedCategory.LAUNCH,
                "Launch Library 2 (Public)",
                "https://ll.thespacedevs.com/2.2.0/launch/",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                true
        ));
        defaults.add(new DataSourceConfig(
                "celestrak-tle-new",
                DataSourceConfig.FeedCategory.TLE,
                "CelesTrak Last 30 Days",
                "https://celestrak.org/NORAD/elements/gp.php?GROUP=last-30-days&FORMAT=csv",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        defaults.add(new DataSourceConfig(
                "celestrak-supgp",
                DataSourceConfig.FeedCategory.TLE,
                "CelesTrak SupGP (SpaceX-E)",
                "https://celestrak.org/NORAD/elements/supplemental/sup-gp.php?SOURCE=SpaceX-E&FORMAT=tle",
                true,
                2,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        defaults.addAll(createDefaultGnssSources());
        defaults.addAll(createDefaultGnssStationSources());
        defaults.addAll(createDefaultIonosphereSources());
        defaults.addAll(createDefaultSbasSources());
        settings.setSources(defaults);
        return settings;
    }

    /**
     * Builds the default Layer-5 SBAS GEO TLE, operator status/notice, and EMS archive sources.
     * Live GEO TLEs and EGNOS/WAAS operator status feeds default to zero-login public access;
     * {@code sbas-ems-archive} defaults to disabled.
     */
    public static List<DataSourceConfig> createDefaultSbasSources() {
        List<DataSourceConfig> sbas = new ArrayList<>();
        sbas.add(new DataSourceConfig(
                "celestrak-sbas-tle",
                DataSourceConfig.FeedCategory.SBAS_ORBITS_TLE,
                "CELESTRAK",
                "CelesTrak SBAS GEO TLEs",
                "https://celestrak.org/NORAD/elements/gp.php?GROUP=sbas&FORMAT=csv",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        sbas.add(new DataSourceConfig(
                "egnos-gsc-status",
                DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS,
                "EGNOS",
                "EGNOS Service Centre (Status)",
                "https://egnos.gsc-europa.eu/",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                30,
                false
        ));
        sbas.add(new DataSourceConfig(
                "egnos-gsc-notices",
                DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS,
                "EGNOS_NOTICES",
                "EGNOS Service Centre Notices",
                "https://egnos.gsc-europa.eu/documents/service-notices",
                true,
                2,
                AuthMode.NONE,
                "",
                "",
                "",
                60,
                false
        ));
        sbas.add(new DataSourceConfig(
                "faa-waas-status",
                DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS,
                "WAAS",
                "FAA WAAS NSTB Satellite Status",
                "https://www.nstb.tc.faa.gov/RT_WaasSatelliteStatus.htm",
                true,
                3,
                AuthMode.NONE,
                "",
                "",
                "",
                30,
                false
        ));
        sbas.add(new DataSourceConfig(
                "sbas-ems-archive",
                DataSourceConfig.FeedCategory.SBAS_MESSAGE_ARCHIVE,
                "EMS",
                "EGNOS / SBAS EMS Message Archive",
                "https://egnos.gsc-europa.eu/ems/",
                false,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                60,
                false
        ));
        return sbas;
    }

    /**
     * Builds the default Layer-4 ionosphere TEC, IONEX archive, and space-weather index sources.
     * All live feeds default to zero-login public access; NASA CDDIS defaults to disabled.
     */
    public static List<DataSourceConfig> createDefaultIonosphereSources() {
        List<DataSourceConfig> iono = new ArrayList<>();
        iono.add(new DataSourceConfig(
                "noaa-glotec-live",
                DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME,
                "NOAA",
                "NOAA SWPC GloTEC (Live + Anomaly)",
                "https://services.swpc.noaa.gov/products/glotec/",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                30,
                false
        ));
        iono.add(new DataSourceConfig(
                "code-ionex-rapid",
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                "CODE",
                "CODE / AIUB IONEX (Rapid / Pred + DCBs)",
                "https://www.aiub.unibe.ch/download/CODE/",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                360,
                false
        ));
        iono.add(new DataSourceConfig(
                "bkg-igs-ionex",
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                "BKG",
                "BKG IGS/CODE IONEX Mirror",
                "https://igs.bkg.bund.de/root_ftp/IGS/products/",
                true,
                2,
                AuthMode.NONE,
                "",
                "",
                "",
                360,
                false
        ));
        iono.add(new DataSourceConfig(
                "cddis-igs-ionex",
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                "CDDIS",
                "NASA CDDIS IONEX & IGS ROTI (Earthdata)",
                "https://cddis.nasa.gov/archive/gnss/products/ionex/",
                false,
                3,
                AuthMode.BEARER_TOKEN,
                "",
                "",
                "",
                360,
                false
        ));
        iono.add(new DataSourceConfig(
                "noaa-swpc-kp",
                DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES,
                "KP",
                "NOAA SWPC Planetary Kp Index",
                "https://services.swpc.noaa.gov/products/noaa-planetary-k-index.json",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                30,
                false
        ));
        iono.add(new DataSourceConfig(
                "noaa-swpc-dst",
                DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES,
                "DST",
                "NOAA SWPC / Kyoto Dst Index",
                "https://services.swpc.noaa.gov/products/kyoto-dst.json",
                true,
                2,
                AuthMode.NONE,
                "",
                "",
                "",
                30,
                false
        ));
        iono.add(new DataSourceConfig(
                "noaa-swpc-f107",
                DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES,
                "F107",
                "NOAA SWPC 10.7 cm Solar Flux (F10.7)",
                "https://services.swpc.noaa.gov/products/10cm-flux-30-day.json",
                true,
                3,
                AuthMode.NONE,
                "",
                "",
                "",
                30,
                false
        ));
        return iono;
    }

    /**
     * Builds the default public, no-auth Layer-3 GNSS reference station catalogs and observation archives.
     */
    public static List<DataSourceConfig> createDefaultGnssStationSources() {
        List<DataSourceConfig> list = new ArrayList<>();
        list.add(new DataSourceConfig(
                "m3g-epn-stations",
                DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG,
                "EUREF",
                "EUREF Permanent Network (M3G)",
                "https://gnss-metadata.eu/v1/sitelog/gnss-metadata?network=EPN&format=metadata-json",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        list.add(new DataSourceConfig(
                "m3g-igs-stations",
                DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG,
                "IGS",
                "IGS Station Metadata (M3G)",
                "https://gnss-metadata.eu/v1/sitelog/gnss-metadata?network=IGS&format=metadata-json",
                true,
                2,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        list.add(new DataSourceConfig(
                "noaa-ufcors-stations",
                DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG,
                "NOAA_CORS",
                "NOAA CORS Site List (UFCORS)",
                "https://geodesy.noaa.gov/CORS/UFCORS_site_list.txt",
                true,
                3,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        list.add(new DataSourceConfig(
                "noaa-cors-s3-coords",
                DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG,
                "NOAA_CORS",
                "NOAA CORS ITRF2020 Coordinates (AWS S3)",
                "https://noaa-cors-pds.s3.amazonaws.com/coord/coord_20/itrf2020_geo.comp.txt",
                true,
                4,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        list.add(new DataSourceConfig(
                "bkg-igs-nrt-obs",
                DataSourceConfig.FeedCategory.GNSS_OBSERVATION_ARCHIVE,
                "IGS",
                "BKG IGS NRT RINEX Archive",
                "https://igs.bkg.bund.de/root_ftp/IGS/nrt/",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        list.add(new DataSourceConfig(
                "bkg-euref-nrt-obs",
                DataSourceConfig.FeedCategory.GNSS_OBSERVATION_ARCHIVE,
                "EUREF",
                "BKG EUREF NRT RINEX Archive",
                "https://igs.bkg.bund.de/root_ftp/EUREF/nrt/",
                true,
                2,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        list.add(new DataSourceConfig(
                "noaa-cors-s3-obs",
                DataSourceConfig.FeedCategory.GNSS_OBSERVATION_ARCHIVE,
                "NOAA_CORS",
                "NOAA CORS S3 RINEX Archive",
                "https://noaa-cors-pds.s3.amazonaws.com/",
                true,
                3,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        return list;
    }

    public static Map<String, Boolean> defaultStationNetworksMap() {
        Map<String, Boolean> map = new LinkedHashMap<>();
        map.put("IGS", Boolean.TRUE);
        map.put("EUREF", Boolean.TRUE);
        map.put("NOAA_CORS", Boolean.TRUE);
        return map;
    }

    /**
     * Builds the default public, no-auth GNSS data sources for Layer 1.
     */
    public static List<DataSourceConfig> createDefaultGnssSources() {
        List<DataSourceConfig> gnss = new ArrayList<>();
        gnss.add(new DataSourceConfig(
                "igs-sat-metadata",
                DataSourceConfig.FeedCategory.GNSS_CATALOG,
                "",
                "IGS Satellite Metadata (SINEX)",
                "https://files.igs.org/pub/station/general/igs_satellite_metadata.snx",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        gnss.add(new DataSourceConfig(
                "celestrak-gnss-tle",
                DataSourceConfig.FeedCategory.GNSS_ORBITS_TLE,
                "",
                "CelesTrak GNSS Combined",
                "https://celestrak.org/NORAD/elements/gp.php?GROUP=gnss&FORMAT=tle",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                1440,
                false
        ));
        gnss.add(new DataSourceConfig(
                "bkg-brdc-nav",
                DataSourceConfig.FeedCategory.GNSS_BROADCAST_NAV,
                "",
                "BKG Multi-GNSS Broadcast Nav (BRDC)",
                "https://igs.bkg.bund.de/root_ftp/NTRIP/BRDC/",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        gnss.add(new DataSourceConfig(
                "navcen-gps-status",
                DataSourceConfig.FeedCategory.GNSS_OPERATOR_STATUS,
                "GPS_STATUS",
                "NAVCEN GPS Constellation Status",
                "https://www.navcen.uscg.gov/gps-constellation",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        gnss.add(new DataSourceConfig(
                "navcen-gps-nanu",
                DataSourceConfig.FeedCategory.GNSS_OPERATOR_STATUS,
                "GPS_NANU",
                "NAVCEN GPS NANU Archive",
                "https://www.navcen.uscg.gov/gps-constellation",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        gnss.add(new DataSourceConfig(
                "gsc-galileo-status",
                DataSourceConfig.FeedCategory.GNSS_OPERATOR_STATUS,
                "GALILEO_STATUS",
                "GSC Galileo Constellation Status",
                "https://www.gsc-europa.eu/system-service-status/constellation-information",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        gnss.add(new DataSourceConfig(
                "gsc-galileo-nagu",
                DataSourceConfig.FeedCategory.GNSS_OPERATOR_STATUS,
                "GALILEO_NAGU",
                "GSC Galileo NAGU Feed",
                "https://www.gsc-europa.eu/system-status/user-notifications",
                true,
                1,
                AuthMode.NONE,
                "",
                "",
                "",
                15,
                false
        ));
        return gnss;
    }

    public static Map<String, Boolean> defaultConstellationMap() {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (GnssConstellation c : GnssConstellation.layer1ActiveValues()) {
            map.put(c.name(), Boolean.TRUE);
        }
        return map;
    }

    public static Map<String, Boolean> defaultStatusFilterMap() {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (GnssDisplayStatus s : GnssDisplayStatus.values()) {
            map.put(s.name(), Boolean.TRUE);
        }
        return map;
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public boolean isGnssFeedEnabled() {
        return gnssFeedEnabled == null || gnssFeedEnabled.booleanValue();
    }

    public void setGnssFeedEnabled(boolean gnssFeedEnabled) {
        this.gnssFeedEnabled = gnssFeedEnabled;
    }

    public boolean isGnssShowOrbitRings3d() {
        return gnssShowOrbitRings3d == null || gnssShowOrbitRings3d.booleanValue();
    }

    public void setGnssShowOrbitRings3d(boolean gnssShowOrbitRings3d) {
        this.gnssShowOrbitRings3d = gnssShowOrbitRings3d;
    }

    public Map<String, Boolean> getGnssConstellationEnabled() {
        if (gnssConstellationEnabled == null) {
            gnssConstellationEnabled = defaultConstellationMap();
        }
        return gnssConstellationEnabled;
    }

    public void setGnssConstellationEnabled(Map<String, Boolean> gnssConstellationEnabled) {
        this.gnssConstellationEnabled = gnssConstellationEnabled != null
                ? new LinkedHashMap<>(gnssConstellationEnabled)
                : defaultConstellationMap();
    }

    public Map<String, Boolean> getGnssStatusFilter() {
        if (gnssStatusFilter == null) {
            gnssStatusFilter = defaultStatusFilterMap();
        }
        return gnssStatusFilter;
    }

    public void setGnssStatusFilter(Map<String, Boolean> gnssStatusFilter) {
        this.gnssStatusFilter = gnssStatusFilter != null
                ? new LinkedHashMap<>(gnssStatusFilter)
                : defaultStatusFilterMap();
    }

    public boolean isAutoFetchOnStartup() {
        return autoFetchOnStartup;
    }

    public void setAutoFetchOnStartup(boolean autoFetchOnStartup) {
        this.autoFetchOnStartup = autoFetchOnStartup;
    }

    public int getDefaultHorizonDays() {
        return defaultHorizonDays;
    }

    public void setDefaultHorizonDays(int defaultHorizonDays) {
        this.defaultHorizonDays = defaultHorizonDays;
    }

    public List<DataSourceConfig> getSources() {
        return sources;
    }

    public void setSources(List<DataSourceConfig> sources) {
        this.sources = sources;
    }

    public double getGnssElevationMaskDeg() {
        return gnssElevationMaskDeg != null ? gnssElevationMaskDeg : 10.0;
    }

    public void setGnssElevationMaskDeg(double gnssElevationMaskDeg) {
        this.gnssElevationMaskDeg = gnssElevationMaskDeg;
    }

    public boolean isGnssIncludeNonOperationalInDop() {
        return gnssIncludeNonOperationalInDop != null && gnssIncludeNonOperationalInDop.booleanValue();
    }

    public void setGnssIncludeNonOperationalInDop(boolean gnssIncludeNonOperationalInDop) {
        this.gnssIncludeNonOperationalInDop = gnssIncludeNonOperationalInDop;
    }

    public String getGnssDopHeatmapMetric() {
        return (gnssDopHeatmapMetric != null && !gnssDopHeatmapMetric.isBlank()) ? gnssDopHeatmapMetric : "PDOP";
    }

    public void setGnssDopHeatmapMetric(String gnssDopHeatmapMetric) {
        this.gnssDopHeatmapMetric = (gnssDopHeatmapMetric != null && !gnssDopHeatmapMetric.isBlank())
                ? gnssDopHeatmapMetric : "PDOP";
    }

    public double getGnssDopHeatmapResolutionDeg() {
        return (gnssDopHeatmapResolutionDeg != null && gnssDopHeatmapResolutionDeg > 0.0)
                ? gnssDopHeatmapResolutionDeg : 5.0;
    }

    public void setGnssDopHeatmapResolutionDeg(double gnssDopHeatmapResolutionDeg) {
        this.gnssDopHeatmapResolutionDeg = gnssDopHeatmapResolutionDeg;
    }

    public double getGnssDopHeatmapOpacity() {
        return gnssDopHeatmapOpacity != null ? gnssDopHeatmapOpacity : 0.45;
    }

    public void setGnssDopHeatmapOpacity(double gnssDopHeatmapOpacity) {
        this.gnssDopHeatmapOpacity = gnssDopHeatmapOpacity;
    }

    public double getGnssObserverLatDeg() {
        return gnssObserverLatDeg != null ? gnssObserverLatDeg : 40.4168;
    }

    public void setGnssObserverLatDeg(double gnssObserverLatDeg) {
        this.gnssObserverLatDeg = gnssObserverLatDeg;
    }

    public double getGnssObserverLonDeg() {
        return gnssObserverLonDeg != null ? gnssObserverLonDeg : -3.7038;
    }

    public void setGnssObserverLonDeg(double gnssObserverLonDeg) {
        this.gnssObserverLonDeg = gnssObserverLonDeg;
    }

    public double getGnssObserverAltMeters() {
        return gnssObserverAltMeters != null ? gnssObserverAltMeters : 650.0;
    }

    public void setGnssObserverAltMeters(double gnssObserverAltMeters) {
        this.gnssObserverAltMeters = gnssObserverAltMeters;
    }

    public Map<String, Boolean> getGnssStationNetworksEnabled() {
        if (gnssStationNetworksEnabled == null) {
            gnssStationNetworksEnabled = defaultStationNetworksMap();
        }
        return gnssStationNetworksEnabled;
    }

    public void setGnssStationNetworksEnabled(Map<String, Boolean> gnssStationNetworksEnabled) {
        this.gnssStationNetworksEnabled = gnssStationNetworksEnabled != null
                ? new LinkedHashMap<>(gnssStationNetworksEnabled)
                : defaultStationNetworksMap();
    }

    public double getGnssRegionalScanRadiusKm() {
        return (gnssRegionalScanRadiusKm != null && gnssRegionalScanRadiusKm > 0.0)
                ? gnssRegionalScanRadiusKm : 250.0;
    }

    public void setGnssRegionalScanRadiusKm(double gnssRegionalScanRadiusKm) {
        this.gnssRegionalScanRadiusKm = gnssRegionalScanRadiusKm;
    }

    public int getGnssRegionalScanMaxStations() {
        return (gnssRegionalScanMaxStations != null && gnssRegionalScanMaxStations > 0)
                ? gnssRegionalScanMaxStations : 6;
    }

    public void setGnssRegionalScanMaxStations(int gnssRegionalScanMaxStations) {
        this.gnssRegionalScanMaxStations = gnssRegionalScanMaxStations;
    }

    public double getGnssStationMaskDeg() {
        return gnssStationMaskDeg != null ? gnssStationMaskDeg : 10.0;
    }

    public void setGnssStationMaskDeg(double gnssStationMaskDeg) {
        this.gnssStationMaskDeg = gnssStationMaskDeg;
    }

    public String getIonosphereMapMetric() {
        return (ionosphereMapMetric != null && !ionosphereMapMetric.isBlank())
                ? ionosphereMapMetric : "VTEC_TECU";
    }

    public void setIonosphereMapMetric(String ionosphereMapMetric) {
        this.ionosphereMapMetric = (ionosphereMapMetric != null && !ionosphereMapMetric.isBlank())
                ? ionosphereMapMetric : "VTEC_TECU";
    }

    public String getIonosphereBand() {
        return (ionosphereBand != null && !ionosphereBand.isBlank())
                ? ionosphereBand : "L1_E1";
    }

    public void setIonosphereBand(String ionosphereBand) {
        this.ionosphereBand = (ionosphereBand != null && !ionosphereBand.isBlank())
                ? ionosphereBand : "L1_E1";
    }

    public double getIonosphereHeatmapOpacity() {
        return (ionosphereHeatmapOpacity != null && Double.isFinite(ionosphereHeatmapOpacity))
                ? Math.max(0.0, Math.min(1.0, ionosphereHeatmapOpacity)) : 0.45;
    }

    public void setIonosphereHeatmapOpacity(double ionosphereHeatmapOpacity) {
        this.ionosphereHeatmapOpacity = ionosphereHeatmapOpacity;
    }

    public boolean isIonosphereSyncSimClock() {
        return ionosphereSyncSimClock != null && ionosphereSyncSimClock.booleanValue();
    }

    public void setIonosphereSyncSimClock(boolean ionosphereSyncSimClock) {
        this.ionosphereSyncSimClock = ionosphereSyncSimClock;
    }

    public boolean isIonosphereShowIpps() {
        return ionosphereShowIpps != null && ionosphereShowIpps.booleanValue();
    }

    public void setIonosphereShowIpps(boolean ionosphereShowIpps) {
        this.ionosphereShowIpps = ionosphereShowIpps;
    }

    public double getIonosphereRotiElevMaskDeg() {
        return (ionosphereRotiElevMaskDeg != null && Double.isFinite(ionosphereRotiElevMaskDeg))
                ? ionosphereRotiElevMaskDeg : 15.0;
    }

    public void setIonosphereRotiElevMaskDeg(double ionosphereRotiElevMaskDeg) {
        this.ionosphereRotiElevMaskDeg = ionosphereRotiElevMaskDeg;
    }

    public String getSbasSelectedSystem() {
        return (sbasSelectedSystem != null && !sbasSelectedSystem.isBlank())
                ? sbasSelectedSystem : "EGNOS";
    }

    public void setSbasSelectedSystem(String sbasSelectedSystem) {
        this.sbasSelectedSystem = (sbasSelectedSystem != null && !sbasSelectedSystem.isBlank())
                ? sbasSelectedSystem : "EGNOS";
    }

    public String getSbasAlertLimitProfile() {
        return (sbasAlertLimitProfile != null && !sbasAlertLimitProfile.isBlank())
                ? sbasAlertLimitProfile : "LPV_200";
    }

    public void setSbasAlertLimitProfile(String sbasAlertLimitProfile) {
        this.sbasAlertLimitProfile = (sbasAlertLimitProfile != null && !sbasAlertLimitProfile.isBlank())
                ? sbasAlertLimitProfile : "LPV_200";
    }

    public String getSbasIntegrityMode() {
        return (sbasIntegrityMode != null && !sbasIntegrityMode.isBlank())
                ? sbasIntegrityMode : "NOMINAL_SDD";
    }

    public void setSbasIntegrityMode(String sbasIntegrityMode) {
        this.sbasIntegrityMode = (sbasIntegrityMode != null && !sbasIntegrityMode.isBlank())
                ? sbasIntegrityMode : "NOMINAL_SDD";
    }

    public boolean isSbasShowCoverageFootprints() {
        return sbasShowCoverageFootprints == null || sbasShowCoverageFootprints.booleanValue();
    }

    public void setSbasShowCoverageFootprints(boolean sbasShowCoverageFootprints) {
        this.sbasShowCoverageFootprints = sbasShowCoverageFootprints;
    }

    public boolean isSbasShowRimsStations() {
        return sbasShowRimsStations == null || sbasShowRimsStations.booleanValue();
    }

    public void setSbasShowRimsStations(boolean sbasShowRimsStations) {
        this.sbasShowRimsStations = sbasShowRimsStations;
    }

    public boolean isSbasShowIgpGrid() {
        return sbasShowIgpGrid != null && sbasShowIgpGrid.booleanValue();
    }

    public void setSbasShowIgpGrid(boolean sbasShowIgpGrid) {
        this.sbasShowIgpGrid = sbasShowIgpGrid;
    }

    public double getSbasOverlayOpacity() {
        return (sbasOverlayOpacity != null && Double.isFinite(sbasOverlayOpacity))
                ? Math.max(0.0, Math.min(1.0, sbasOverlayOpacity)) : 0.35;
    }

    public void setSbasOverlayOpacity(double sbasOverlayOpacity) {
        this.sbasOverlayOpacity = Double.isFinite(sbasOverlayOpacity)
                ? Math.max(0.0, Math.min(1.0, sbasOverlayOpacity)) : 0.35;
    }

    /**
     * Returns enabled sources for the given category sorted ascending by priority.
     */
    public List<DataSourceConfig> getEnabledSourcesByCategory(DataSourceConfig.FeedCategory category) {
        if (category == null || sources == null) {
            return List.of();
        }
        return sources.stream()
                .filter(Objects::nonNull)
                .filter(DataSourceConfig::isEnabled)
                .filter(source -> source.getFeedCategory() == category)
                .sorted(Comparator.comparingInt(DataSourceConfig::getPriority))
                .toList();
    }

    /**
     * Returns enabled sources for {@code category} grouped by {@code providerScope}, preserving
     * first-seen scope order and sorting each scope ascending by priority.
     */
    public Map<String, List<DataSourceConfig>> getEnabledSourcesGroupedByScope(
            DataSourceConfig.FeedCategory category) {
        Map<String, List<DataSourceConfig>> grouped = new LinkedHashMap<>();
        for (DataSourceConfig source : getEnabledSourcesByCategory(category)) {
            String scope = source.getProviderScope();
            grouped.computeIfAbsent(scope, k -> new ArrayList<>()).add(source);
        }
        return grouped;
    }
}

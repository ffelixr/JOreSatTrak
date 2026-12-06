package jsattrak.awareness.gnss.ionosphere;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import jsattrak.awareness.AwarenessFeed;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;
import jsattrak.awareness.gnss.GnssStateListener;
import jsattrak.awareness.gnss.geometry.GnssDopSolution;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.geometry.GnssOrbitSource;
import jsattrak.awareness.gnss.geometry.SatelliteSkyPoint;
import jsattrak.awareness.gnss.ionosphere.analysis.IppSlantTecCalculator;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverIonosphereAnalysis;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverTimeSeriesPoint;
import jsattrak.awareness.gnss.ionosphere.analysis.RinexRotiCalculator;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiEpochPoint;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiSeverity;
import jsattrak.awareness.gnss.ionosphere.analysis.SatelliteRotiSummary;
import jsattrak.awareness.gnss.ionosphere.analysis.StationRotiAnalysis;
import jsattrak.awareness.gnss.ionosphere.io.GloTecGeoJsonParser;
import jsattrak.awareness.gnss.ionosphere.io.IgsRotiParser;
import jsattrak.awareness.gnss.ionosphere.io.IonexParser;
import jsattrak.awareness.gnss.ionosphere.io.IonosphereTrainingScenarios;
import jsattrak.awareness.gnss.ionosphere.io.SpaceWeatherJsonParser;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.stations.GnssReferenceStation;
import jsattrak.awareness.gnss.stations.GnssStationListener;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.gnss.stations.analysis.GnssStationAnalysis;
import jsattrak.awareness.gnss.stations.obs.RinexObservationData;
import jsattrak.awareness.gnss.stations.obs.RinexObservationLoader;

/**
 * Central Layer-4 coordinator ({@link AwarenessFeed}) for live/cached/local/training ionospheric
 * TEC, anomaly, space-weather, DCB, observer IPP slant-delay, and dual-frequency RINEX ROTI
 * analytics with atomic {@link IonosphereProvenance} tracking.
 */
public class GnssIonosphereService implements AwarenessFeed {

    public static final String FEED_ID = "gnss-ionosphere";
    public static final String DISPLAY_NAME = "Ionosphere";

    private static final long PERIODIC_SYNC_MINUTES = 30L;
    private static final long ORBIT_RECOMPUTE_THRESHOLD_MILLIS = 30_000L;
    private static final long SIM_TICK_REBUILD_THRESHOLD_MILLIS = 1_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;

    private record DerivedState(
            IonosphereDataset activeDataset,
            long activeEpochMillis,
            SampledIonosphereGrid sampledGrid,
            SpaceWeatherSnapshot spaceWeather,
            IgsRotiMap polarRotiMap,
            StationRotiAnalysis stationRoti,
            ObserverIonosphereAnalysis observerAnalysis,
            List<ObserverTimeSeriesPoint> observerSeries,
            List<SatelliteDcbEntry> dcbs,
            IonosphereProvenance provenance) {
    }

    private final GnssGeometryService geometryService;
    private final GnssStationService stationService;
    private final AwarenessSettingsStore settingsStore;
    private final IonosphereDataClient dataClient;
    private final IonosphereDiskCache diskCache;
    private final Clock clock;

    private final CopyOnWriteArrayList<IonosphereListener> listeners = new CopyOnWriteArrayList<>();
    private final Object lifecycleLock = new Object();
    private final Object stateLock = new Object();

    private final AtomicLong syncGeneration = new AtomicLong(0L);
    private final AtomicLong fileLoadGeneration = new AtomicLong(0L);
    private final AtomicLong observerGeneration = new AtomicLong(0L);
    private final AtomicLong rotiGeneration = new AtomicLong(0L);
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private ScheduledExecutorService syncScheduler;
    private ScheduledFuture<?> periodicFuture;
    private ExecutorService workerPool;
    private boolean activationRequested;
    private boolean activated;
    private boolean hasSyncedInSession;
    private volatile boolean shutdown;

    private final GnssGeometryListener geometryListener;
    private final GnssStationListener stationListener;
    private final GnssStateListener awarenessListener;

    // Master overlay gate defaults to OFF on startup
    private volatile boolean mapOverlayEnabled = false;

    // User preferences & controls (protected by stateLock on write)
    private IonosphereMapMetric mapMetric = IonosphereMapMetric.VTEC_TECU;
    private IonosphereBand band = IonosphereBand.L1_E1;
    private double heatmapOpacity = 0.45;
    private boolean showIpps = false;
    private boolean syncSimClock = false;
    private boolean useIllustrativeSky = false;
    private double rotiElevMaskDeg = 15.0;
    private IonosphereDatasetChoice selectedDatasetChoice = IonosphereDatasetChoice.LIVE_GLOTEC;

    private long sliderEpochMillis;
    private boolean sliderManuallySet = false;
    private long lastSimEpochMillis;
    private boolean lastRealTimeMode = true;
    private long lastRebuiltEpochMillis = Long.MIN_VALUE;

    private boolean observerSyncedToLayer2 = true;
    private GnssObserverPosition customObserver;

    // Live / cached data slots
    private IonosphereDataset liveGlotecDataset;
    private IonosphereDataset livePublicIonexDataset;
    private IonosphereDataset liveCddisIonexDataset;
    private IgsRotiMap livePolarRotiMap;
    private SpaceWeatherSnapshot liveSpaceWeather;

    private boolean liveGlotecFromCache;
    private boolean livePublicIonexFromCache;
    private boolean liveCddisIonexFromCache;
    private boolean livePolarRotiFromCache;
    private boolean liveSpaceWeatherFromCache;

    private boolean liveSyncAttempted;
    private boolean glotecSyncFailed;
    private boolean publicIonexSyncFailed;
    private boolean cddisSyncFailed;
    private boolean spaceWeatherSyncFailed;

    // Local file slots
    private IonosphereDataset localIonexDataset;
    private String localIonexFileName = "";
    private IgsRotiMap localPolarRotiMap;
    private String localRotiFileName = "";

    // Training scenario bundles
    private IonosphereTrainingScenarios.TrainingScenarioBundle quietTrainingBundle;
    private StationRotiAnalysis quietTrainingStationRoti;
    private IonosphereTrainingScenarios.TrainingScenarioBundle stormTrainingBundle;
    private StationRotiAnalysis stormTrainingStationRoti;

    // Station ROTI (Layer 3 or direct local RINEX)
    private RinexObservationData localRinexObs;
    private String localRinexLabel = "";
    private RinexObservationData lastSeenLayer3Obs;
    private StationRotiAnalysis computedStationRoti;

    // Orbit propagation memoization for fast sim ticks
    private long lastOrbitQueryEpochMillis = Long.MIN_VALUE;
    private GnssObserverPosition lastOrbitQueryObserver;
    private boolean lastOrbitQueryIllustrative;
    private boolean lastOrbitQueryIncludeNonOp = false;
    private double lastOrbitQueryElevMask = Double.NaN;
    private List<SatelliteSkyPoint> lastSkyPoints = List.of();
    private String lastSkySourceLabel = "None";
    private boolean lastSkyIllustrative = false;

    // Sync metadata
    private volatile long lastSuccessfulSyncMillis = 0L;
    private volatile String lastStatusMessage = "Ready (offline)";
    private volatile boolean lastStatusWarning = false;
    private volatile List<String> lastSyncWarnings = List.of();

    // Atomic published snapshot
    private volatile DerivedState derivedState;

    public GnssIonosphereService(
            GnssGeometryService geometryService,
            GnssStationService stationService,
            AwarenessSettingsStore settingsStore) {
        this(geometryService, stationService, settingsStore, new IonosphereDataClient(), null, Clock.systemUTC());
    }

    public GnssIonosphereService(
            GnssGeometryService geometryService,
            GnssStationService stationService,
            AwarenessSettingsStore settingsStore,
            IonosphereDataClient dataClient,
            IonosphereDiskCache diskCache) {
        this(geometryService, stationService, settingsStore, dataClient, diskCache, Clock.systemUTC());
    }

    public GnssIonosphereService(
            GnssGeometryService geometryService,
            GnssStationService stationService,
            AwarenessSettingsStore settingsStore,
            IonosphereDataClient dataClient,
            IonosphereDiskCache diskCache,
            Clock clock) {
        this.geometryService = Objects.requireNonNull(geometryService, "geometryService");
        this.stationService = Objects.requireNonNull(stationService, "stationService");
        this.settingsStore = settingsStore;
        this.clock = clock != null ? clock : Clock.systemUTC();
        if (dataClient != null) {
            this.dataClient = dataClient;
            this.diskCache = diskCache != null ? diskCache : dataClient.getDiskCache();
        } else {
            IonosphereDiskCache resolvedCache = diskCache != null ? diskCache : new IonosphereDiskCache();
            this.diskCache = resolvedCache;
            this.dataClient = new IonosphereDataClient(
                    HttpClient.newBuilder()
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .connectTimeout(Duration.ofSeconds(10))
                            .build(),
                    Duration.ofSeconds(20),
                    resolvedCache,
                    null);
        }

        long now = this.clock.millis();
        this.sliderEpochMillis = now;
        this.lastSimEpochMillis = now;
        this.customObserver = this.geometryService.getObserver();

        loadSettingsFromAwareness();
        loadFromDiskCacheQuietly();
        rebuildDerivedStateLocked();

        this.geometryListener = new GnssGeometryListener() {
            @Override
            public void onGeometryDataChanged() {
                scheduleObserverAndRotiRecomputeOnLayerChange();
            }

            @Override
            public void onObserverChanged(GnssObserverPosition observer) {
                boolean synced;
                synchronized (stateLock) {
                    synced = observerSyncedToLayer2;
                }
                if (synced) {
                    scheduleObserverRecompute();
                }
            }
        };
        this.geometryService.addListener(this.geometryListener);

        this.stationListener = new GnssStationListener() {
            @Override
            public void onInspectionUpdated(GnssStationAnalysis analysis) {
                onLayer3ObservationUpdated();
            }
        };
        this.stationService.addListener(this.stationListener);

        GnssAwarenessService awareness = this.geometryService.getAwarenessService();
        this.awarenessListener = new GnssStateListener() {
            @Override
            public void onGnssDataChanged() {
                boolean shouldActivate;
                synchronized (lifecycleLock) {
                    shouldActivate = activationRequested && !activated && !shutdown;
                }
                if (shouldActivate) {
                    activate();
                }
                scheduleObserverAndRotiRecomputeOnLayerChange();
            }

            @Override
            public void onGnssSelectionChanged(String selectedPrnId) {
            }

            @Override
            public void onGnssStatusMessage(String message, boolean isWarning) {
            }
        };
        if (awareness != null) {
            awareness.addListener(this.awarenessListener);
        }

        if (this.stationService.getLoadedObservationData() != null) {
            onLayer3ObservationUpdated();
        }
    }

    // ---- AwarenessFeed ----

    @Override
    public String getFeedId() {
        return FEED_ID;
    }

    @Override
    public String getDisplayName() {
        return DISPLAY_NAME;
    }

    @Override
    public int getActiveItemCount() {
        DerivedState state = this.derivedState;
        if (state == null) {
            return 0;
        }
        if (state.observerAnalysis() != null && !state.observerAnalysis().ippSamples().isEmpty()) {
            return state.observerAnalysis().ippSamples().size();
        }
        return state.activeDataset() != null ? state.activeDataset().getEpochCount() : 0;
    }

    @Override
    public boolean isMapOverlayEnabled() {
        return mapOverlayEnabled;
    }

    @Override
    public void setMapOverlayEnabled(boolean enabled) {
        if (this.mapOverlayEnabled != enabled) {
            this.mapOverlayEnabled = enabled;
            dispatchCallbacks(l -> l.onMapOverlayStateChanged(enabled));
            dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
        }
    }

    // ---- Lifecycle ----

    public void initializeAtStartup() {
        AwarenessSettings s = getAwarenessSettings();
        if (s == null || !s.isAutoFetchOnStartup() || !s.isGnssFeedEnabled()) {
            return;
        }
        activate();
    }

    public boolean isActivated() {
        synchronized (lifecycleLock) {
            return activated;
        }
    }

    public void activate() {
        activate(true);
    }

    public void activate(boolean refreshIfUnsynced) {
        synchronized (lifecycleLock) {
            if (shutdown) {
                return;
            }
            activationRequested = true;
        }
        AwarenessSettings s = getAwarenessSettings();
        if (s != null && !s.isGnssFeedEnabled()) {
            return;
        }
        boolean shouldRefresh = false;
        synchronized (lifecycleLock) {
            if (shutdown) {
                return;
            }
            activated = true;
            if (periodicFuture == null || periodicFuture.isCancelled()) {
                ScheduledExecutorService sched = ensureSyncSchedulerLocked();
                periodicFuture = sched.scheduleAtFixedRate(
                        this::refreshNowAsync, PERIODIC_SYNC_MINUTES, PERIODIC_SYNC_MINUTES, TimeUnit.MINUTES);
            }
            if (refreshIfUnsynced && !hasSyncedInSession && !refreshing.get()) {
                shouldRefresh = true;
            }
        }
        if (shouldRefresh) {
            refreshNowAsync();
        }
    }

    public void refreshNowAsync() {
        AwarenessSettings s = getAwarenessSettings();
        if (s != null && !s.isGnssFeedEnabled()) {
            updateStatus("GNSS feed disabled in Live Data Sources", true);
            return;
        }
        if (shutdown) {
            return;
        }
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            refreshing.set(false);
            return;
        }
        final long gen = syncGeneration.incrementAndGet();
        final List<DataSourceConfig> sources = s != null && s.getSources() != null
                ? List.copyOf(s.getSources()) : List.of();
        final boolean glotecEnabled = hasEnabledSource(sources,
                DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME, src -> true);
        final boolean publicIonexEnabled = hasEnabledSource(sources,
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                src -> !"CDDIS".equalsIgnoreCase(src.getProviderScope()));
        final boolean cddisEnabled = hasEnabledSource(sources,
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                src -> "CDDIS".equalsIgnoreCase(src.getProviderScope()));
        final boolean swEnabled = hasEnabledSource(sources,
                DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, src -> true);

        updateStatus("Syncing ionosphere & space-weather feeds...", false);
        try {
            pool.execute(() -> {
                try {
                    long syncMillis = clock.millis();
                    IonosphereDataClient.LiveSyncResult result = dataClient.fetchAllEnabled(sources, syncMillis);
                    if (shutdown || gen != syncGeneration.get()) {
                        return;
                    }
                    synchronized (stateLock) {
                        liveSyncAttempted = true;
                        if (result.glotecDataset() != null) {
                            liveGlotecDataset = result.glotecDataset();
                            liveGlotecFromCache = false;
                            glotecSyncFailed = false;
                        } else if (glotecEnabled) {
                            glotecSyncFailed = true;
                        }

                        if (result.publicIonexDataset() != null) {
                            livePublicIonexDataset = result.publicIonexDataset();
                            livePublicIonexFromCache = false;
                            publicIonexSyncFailed = false;
                        } else if (publicIonexEnabled) {
                            publicIonexSyncFailed = true;
                        }

                        if (result.cddisIonexDataset() != null) {
                            liveCddisIonexDataset = result.cddisIonexDataset();
                            liveCddisIonexFromCache = false;
                            cddisSyncFailed = false;
                        } else if (cddisEnabled) {
                            cddisSyncFailed = true;
                        }

                        if (result.cddisRotiMap() != null) {
                            livePolarRotiMap = result.cddisRotiMap();
                            livePolarRotiFromCache = false;
                        }

                        if (result.spaceWeather() != null) {
                            liveSpaceWeather = result.spaceWeather();
                            liveSpaceWeatherFromCache = false;
                            spaceWeatherSyncFailed = false;
                        } else if (swEnabled) {
                            spaceWeatherSyncFailed = true;
                        }

                        if (!sliderManuallySet && !syncSimClock && !selectedDatasetChoice.isTraining()) {
                            IonosphereDataset active = resolveActiveDatasetLocked();
                            if (active != null) {
                                sliderEpochMillis = active.getLastEpochMillis();
                            }
                        }

                        rebuildDerivedStateLocked();
                    }

                    lastSyncWarnings = result.warnings();
                    if (result.anySucceeded()) {
                        lastSuccessfulSyncMillis = syncMillis;
                        synchronized (lifecycleLock) {
                            hasSyncedInSession = true;
                        }
                    }

                    if (!result.warnings().isEmpty()) {
                        String summary = result.anySucceeded()
                                ? "Partial ionosphere sync: " + String.join("; ", result.warnings())
                                : "Ionosphere sync failed: " + String.join("; ", result.warnings());
                        updateStatus(summary, true);
                    } else if (result.anySucceeded()) {
                        updateStatus("Ionosphere feeds synced", false);
                    } else {
                        updateStatus("No ionosphere feeds returned data", true);
                    }
                    dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
                } catch (RuntimeException e) {
                    if (!shutdown && gen == syncGeneration.get()) {
                        updateStatus("Ionosphere sync error: " + nonBlankError(e), true);
                    }
                } finally {
                    refreshing.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            refreshing.set(false);
        }
    }

    public void shutdown() {
        ScheduledExecutorService schedToStop;
        ExecutorService poolToStop;
        synchronized (lifecycleLock) {
            shutdown = true;
            if (periodicFuture != null) {
                periodicFuture.cancel(true);
                periodicFuture = null;
            }
            schedToStop = syncScheduler;
            syncScheduler = null;
            poolToStop = workerPool;
            workerPool = null;
        }
        if (schedToStop != null) {
            schedToStop.shutdownNow();
        }
        if (poolToStop != null) {
            poolToStop.shutdownNow();
        }
        geometryService.removeListener(geometryListener);
        stationService.removeListener(stationListener);
        GnssAwarenessService awareness = geometryService.getAwarenessService();
        if (awareness != null) {
            awareness.removeListener(awarenessListener);
        }
    }

    public boolean isShutdown() {
        return shutdown;
    }

    // ---- Listeners ----

    public void addListener(IonosphereListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(IonosphereListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    // ---- Controls & Preferences ----

    public IonosphereMapMetric getMapMetric() {
        synchronized (stateLock) {
            return mapMetric;
        }
    }

    public void setMapMetric(IonosphereMapMetric metric) {
        if (metric == null) {
            return;
        }
        synchronized (stateLock) {
            if (this.mapMetric == metric) {
                return;
            }
            this.mapMetric = metric;
            rebuildDerivedStateLocked();
        }
        persistLayer4Settings();
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public IonosphereBand getBand() {
        synchronized (stateLock) {
            return band;
        }
    }

    public void setBand(IonosphereBand newBand) {
        if (newBand == null) {
            return;
        }
        synchronized (stateLock) {
            if (this.band == newBand) {
                return;
            }
            this.band = newBand;
            rebuildDerivedStateLocked();
        }
        persistLayer4Settings();
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public double getHeatmapOpacity() {
        synchronized (stateLock) {
            return heatmapOpacity;
        }
    }

    public void setHeatmapOpacity(double opacity) {
        double clamped = clampOpacity(opacity);
        synchronized (stateLock) {
            if (Double.compare(this.heatmapOpacity, clamped) == 0) {
                return;
            }
            this.heatmapOpacity = clamped;
        }
        persistLayer4Settings();
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public boolean isShowIpps() {
        synchronized (stateLock) {
            return showIpps;
        }
    }

    public void setShowIpps(boolean showIpps) {
        synchronized (stateLock) {
            if (this.showIpps == showIpps) {
                return;
            }
            this.showIpps = showIpps;
        }
        persistLayer4Settings();
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public boolean isSyncSimClock() {
        synchronized (stateLock) {
            return syncSimClock;
        }
    }

    public void setSyncSimClock(boolean syncSimClock) {
        synchronized (stateLock) {
            if (this.syncSimClock == syncSimClock) {
                return;
            }
            this.syncSimClock = syncSimClock;
            rebuildDerivedStateLocked();
        }
        persistLayer4Settings();
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public boolean isUseIllustrativeSky() {
        synchronized (stateLock) {
            return useIllustrativeSky;
        }
    }

    public void setUseIllustrativeSky(boolean useIllustrativeSky) {
        synchronized (stateLock) {
            if (this.useIllustrativeSky == useIllustrativeSky) {
                return;
            }
            this.useIllustrativeSky = useIllustrativeSky;
            invalidateOrbitCacheLocked();
            rebuildDerivedStateLocked();
        }
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public double getRotiElevMaskDeg() {
        synchronized (stateLock) {
            return rotiElevMaskDeg;
        }
    }

    public void setRotiElevMaskDeg(double maskDeg) {
        double clamped = clampElevMask(maskDeg);
        boolean shouldRecompute = false;
        synchronized (stateLock) {
            if (Double.compare(this.rotiElevMaskDeg, clamped) == 0) {
                return;
            }
            this.rotiElevMaskDeg = clamped;
            shouldRecompute = (localRinexObs != null || stationService.getLoadedObservationData() != null);
        }
        persistLayer4Settings();
        if (shouldRecompute) {
            recomputeStationRotiInBackground();
        } else {
            dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
        }
    }

    public IonosphereDatasetChoice getSelectedDatasetChoice() {
        synchronized (stateLock) {
            return selectedDatasetChoice;
        }
    }

    public void setSelectedDatasetChoice(IonosphereDatasetChoice choice) {
        if (choice == null) {
            return;
        }
        synchronized (stateLock) {
            if (this.selectedDatasetChoice == choice) {
                return;
            }
            this.selectedDatasetChoice = choice;
            if (choice.isTraining()) {
                ensureTrainingBundleLoadedLocked(choice);
            }
            if (!sliderManuallySet && !syncSimClock) {
                IonosphereDataset active = resolveActiveDatasetLocked();
                if (active != null && (sliderEpochMillis < active.getFirstEpochMillis()
                        || sliderEpochMillis > active.getLastEpochMillis())) {
                    sliderEpochMillis = active.getLastEpochMillis();
                }
            }
            invalidateOrbitCacheLocked();
            rebuildDerivedStateLocked();
        }
        if (choice == IonosphereDatasetChoice.TRAINING_QUIET_DAY) {
            updateStatus("Loaded offline scenario: Training Quiet Day", false);
        } else if (choice == IonosphereDatasetChoice.TRAINING_G4_STORM) {
            updateStatus("Loaded offline scenario: Training G4 Storm", false);
        }
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public List<IonosphereDatasetChoice> getAvailableDatasetChoices() {
        synchronized (stateLock) {
            List<IonosphereDatasetChoice> list = new ArrayList<>();
            list.add(IonosphereDatasetChoice.LIVE_GLOTEC);
            if (livePublicIonexDataset != null) {
                list.add(IonosphereDatasetChoice.LIVE_PUBLIC_IONEX);
            }
            if (liveCddisIonexDataset != null) {
                list.add(IonosphereDatasetChoice.LIVE_CDDIS_IONEX);
            }
            if (localIonexDataset != null) {
                list.add(IonosphereDatasetChoice.LOCAL_FILE);
            }
            list.add(IonosphereDatasetChoice.TRAINING_QUIET_DAY);
            list.add(IonosphereDatasetChoice.TRAINING_G4_STORM);
            return List.copyOf(list);
        }
    }

    // ---- Time Control ----

    public long getActiveEpochMillis() {
        synchronized (stateLock) {
            return resolveActiveEpochLocked();
        }
    }

    public void setSliderEpochMillis(long epochMillis) {
        synchronized (stateLock) {
            this.sliderManuallySet = true;
            this.sliderEpochMillis = epochMillis;
            if (!this.syncSimClock) {
                rebuildDerivedStateLocked();
            }
        }
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public void updateSimEpochMillis(long simEpochMillis, boolean realTimeMode) {
        boolean notify = false;
        synchronized (stateLock) {
            this.lastSimEpochMillis = simEpochMillis;
            this.lastRealTimeMode = realTimeMode;
            if (this.syncSimClock) {
                if (lastRebuiltEpochMillis == Long.MIN_VALUE
                        || Math.abs(simEpochMillis - lastRebuiltEpochMillis) >= SIM_TICK_REBUILD_THRESHOLD_MILLIS) {
                    rebuildDerivedStateLocked();
                    notify = true;
                }
            }
        }
        if (notify) {
            dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
        }
    }

    // ---- Active Derived State Getters ----

    public IonosphereDataset getActiveDataset() {
        DerivedState state = this.derivedState;
        return state != null ? state.activeDataset() : null;
    }

    public SampledIonosphereGrid getCurrentSampledGrid() {
        DerivedState state = this.derivedState;
        return state != null ? state.sampledGrid() : null;
    }

    public SpaceWeatherSnapshot getActiveSpaceWeather() {
        DerivedState state = this.derivedState;
        return state != null ? state.spaceWeather() : null;
    }

    public IgsRotiMap getActivePolarRotiMap() {
        DerivedState state = this.derivedState;
        return state != null ? state.polarRotiMap() : null;
    }

    public StationRotiAnalysis getActiveStationRoti() {
        DerivedState state = this.derivedState;
        return state != null ? state.stationRoti() : null;
    }

    public ObserverIonosphereAnalysis getActiveObserverAnalysis() {
        DerivedState state = this.derivedState;
        return state != null ? state.observerAnalysis() : null;
    }

    public List<ObserverTimeSeriesPoint> getActiveObserverSeries() {
        DerivedState state = this.derivedState;
        return state != null ? state.observerSeries() : List.of();
    }

    public List<SatelliteDcbEntry> getActiveDcbs() {
        DerivedState state = this.derivedState;
        return state != null ? state.dcbs() : List.of();
    }

    public IonosphereProvenance getCurrentProvenance() {
        DerivedState state = this.derivedState;
        return state != null ? state.provenance() : IonosphereProvenance.offline();
    }

    // ---- Observer Management ----

    public GnssObserverPosition getActiveObserver() {
        synchronized (stateLock) {
            return resolveEffectiveObserverLocked();
        }
    }

    public boolean isObserverSyncedToLayer2() {
        synchronized (stateLock) {
            return observerSyncedToLayer2;
        }
    }

    public void setObserverOverride(GnssObserverPosition custom, String label) {
        if (custom == null) {
            return;
        }
        GnssObserverPosition effective = (label != null && !label.isBlank())
                ? new GnssObserverPosition(label.trim(), custom.latDeg(), custom.lonDeg(), custom.altMeters())
                : custom;
        synchronized (stateLock) {
            this.observerSyncedToLayer2 = false;
            this.customObserver = effective;
            invalidateOrbitCacheLocked();
            rebuildDerivedStateLocked();
        }
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public void useSyncedLayer2Observer() {
        synchronized (stateLock) {
            this.observerSyncedToLayer2 = true;
            this.customObserver = geometryService.getObserver();
            invalidateOrbitCacheLocked();
            rebuildDerivedStateLocked();
        }
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public void pushObserverToLayer2() {
        GnssObserverPosition current;
        synchronized (stateLock) {
            current = resolveEffectiveObserverLocked();
            this.observerSyncedToLayer2 = true;
            this.customObserver = current;
        }
        if (current != null) {
            geometryService.setObserver(current);
        }
        synchronized (stateLock) {
            rebuildDerivedStateLocked();
        }
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    // ---- Local File Imports ----

    public void loadLocalIonosphereFile(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        final long gen = fileLoadGeneration.incrementAndGet();
        loadLocalIonosphereFileInternal(file, gen);
    }

    private void loadLocalIonosphereFileInternal(Path file, long expectedGen) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        if (shutdown || expectedGen != fileLoadGeneration.get()) {
            return;
        }
        String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
        String sourceName = "Local: " + fileName;
        String uri = file.toUri().toString();

        if (IgsRotiParser.isRotiFile(raw, fileName)) {
            IgsRotiMap roti = IgsRotiParser.parse(raw, fileName, sourceName, uri);
            if (shutdown || expectedGen != fileLoadGeneration.get()) {
                return;
            }
            synchronized (stateLock) {
                if (shutdown || expectedGen != fileLoadGeneration.get()) {
                    return;
                }
                this.localPolarRotiMap = roti;
                this.localRotiFileName = fileName;
                if (this.selectedDatasetChoice.isTraining()) {
                    this.selectedDatasetChoice = (this.localIonexDataset != null)
                            ? IonosphereDatasetChoice.LOCAL_FILE
                            : IonosphereDatasetChoice.LIVE_GLOTEC;
                }
                if (this.localIonexDataset == null && resolveActiveDatasetLocked() == null) {
                    this.mapMetric = IonosphereMapMetric.IGS_ROTI_MAP;
                }
                rebuildDerivedStateLocked();
            }
            updateStatus("Loaded local IGS ROTI: " + fileName, false);
            dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
            return;
        }

        IonosphereDataset ds = IonexParser.parse(
                raw, fileName, IonosphereProductType.LOCAL_IONEX, sourceName, uri, clock.millis());
        if (shutdown || expectedGen != fileLoadGeneration.get()) {
            return;
        }
        synchronized (stateLock) {
            if (shutdown || expectedGen != fileLoadGeneration.get()) {
                return;
            }
            this.localIonexDataset = ds;
            this.localIonexFileName = fileName;
            this.selectedDatasetChoice = IonosphereDatasetChoice.LOCAL_FILE;
            if (!this.sliderManuallySet && !this.syncSimClock) {
                this.sliderEpochMillis = ds.getFirstEpochMillis();
            }
            invalidateOrbitCacheLocked();
            rebuildDerivedStateLocked();
        }
        updateStatus("Loaded local IONEX: " + fileName + " (" + ds.getEpochCount() + " epochs)", false);
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
    }

    public void loadLocalIonosphereFileAsync(Path file) {
        if (file == null || shutdown) {
            return;
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            return;
        }
        final long gen = fileLoadGeneration.incrementAndGet();
        try {
            pool.execute(() -> {
                if (shutdown || gen != fileLoadGeneration.get()) {
                    return;
                }
                try {
                    loadLocalIonosphereFileInternal(file, gen);
                } catch (IOException | RuntimeException e) {
                    if (!shutdown && gen == fileLoadGeneration.get()) {
                        updateStatus("Local ionosphere import failed: " + nonBlankError(e), true);
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    public StationRotiAnalysis loadLocalRinexForRoti(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        final long gen = rotiGeneration.incrementAndGet();
        return loadLocalRinexForRotiInternal(file, gen);
    }

    private StationRotiAnalysis loadLocalRinexForRotiInternal(Path file, long expectedGen) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        if (shutdown || expectedGen != rotiGeneration.get()) {
            return null;
        }
        String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
        RinexObservationData obs = RinexObservationLoader.parse(raw, fileName);
        if (shutdown || expectedGen != rotiGeneration.get()) {
            return null;
        }
        String sourceLabel = "Local: " + fileName;

        double elevMask;
        double shellKm;
        synchronized (stateLock) {
            elevMask = this.rotiElevMaskDeg;
            shellKm = resolveShellHeightKmLocked();
        }
        StationRotiAnalysis analysis = RinexRotiCalculator.compute(
                obs, null, sourceLabel, geometryService.getEphemerisProvider(), elevMask, shellKm);
        if (shutdown || expectedGen != rotiGeneration.get()) {
            return null;
        }
        synchronized (stateLock) {
            if (shutdown || expectedGen != rotiGeneration.get()) {
                return null;
            }
            this.localRinexObs = obs;
            this.localRinexLabel = sourceLabel;
            this.computedStationRoti = analysis;
            if (this.selectedDatasetChoice.isTraining()) {
                this.selectedDatasetChoice = (this.localIonexDataset != null)
                        ? IonosphereDatasetChoice.LOCAL_FILE
                        : IonosphereDatasetChoice.LIVE_GLOTEC;
            }
            rebuildDerivedStateLocked();
        }
        updateStatus("Computed RINEX ROTI for " + analysis.stationId()
                + " (" + analysis.dualFreqSatelliteCount() + " SVs)", false);
        dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
        return analysis;
    }

    public void loadLocalRinexForRotiAsync(Path file) {
        if (file == null || shutdown) {
            return;
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            return;
        }
        final long gen = rotiGeneration.incrementAndGet();
        try {
            pool.execute(() -> {
                if (shutdown || gen != rotiGeneration.get()) {
                    return;
                }
                try {
                    loadLocalRinexForRotiInternal(file, gen);
                } catch (IOException | RuntimeException e) {
                    if (!shutdown && gen == rotiGeneration.get()) {
                        updateStatus("RINEX ROTI import failed: " + nonBlankError(e), true);
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    // ---- Status & Helpers ----

    public boolean isRefreshing() {
        return refreshing.get();
    }

    public long getLastSuccessfulSyncMillis() {
        return lastSuccessfulSyncMillis;
    }

    public String getLastStatusMessage() {
        return lastStatusMessage;
    }

    public boolean isLastStatusWarning() {
        return lastStatusWarning;
    }

    public List<String> getLastSyncWarnings() {
        return lastSyncWarnings;
    }

    public GnssGeometryService getGeometryService() {
        return geometryService;
    }

    public GnssStationService getStationService() {
        return stationService;
    }

    public boolean hasLiveGlotec() {
        synchronized (stateLock) {
            return liveGlotecDataset != null;
        }
    }

    public boolean hasLivePublicIonex() {
        synchronized (stateLock) {
            return livePublicIonexDataset != null;
        }
    }

    public boolean hasLiveCddisIonex() {
        synchronized (stateLock) {
            return liveCddisIonexDataset != null;
        }
    }

    public String getLocalIonexFileName() {
        synchronized (stateLock) {
            return localIonexFileName;
        }
    }

    public String getLocalRotiFileName() {
        synchronized (stateLock) {
            return localRotiFileName;
        }
    }

    // ---- Internal State & Async Coordination ----

    private void onLayer3ObservationUpdated() {
        RinexObservationData obs = stationService.getLoadedObservationData();
        if (obs == null) {
            return;
        }
        synchronized (stateLock) {
            if (obs != lastSeenLayer3Obs) {
                lastSeenLayer3Obs = obs;
                localRinexObs = null;
                localRinexLabel = "";
            }
        }
        recomputeStationRotiInBackground();
    }

    private void scheduleObserverAndRotiRecomputeOnLayerChange() {
        scheduleObserverRecompute();
        boolean hasObs;
        synchronized (stateLock) {
            hasObs = (localRinexObs != null || stationService.getLoadedObservationData() != null);
        }
        if (hasObs) {
            recomputeStationRotiInBackground();
        }
    }

    private void scheduleObserverRecompute() {
        if (shutdown) {
            return;
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            return;
        }
        final long gen = observerGeneration.incrementAndGet();
        try {
            pool.execute(() -> {
                if (shutdown || gen != observerGeneration.get()) {
                    return;
                }
                synchronized (stateLock) {
                    if (shutdown || gen != observerGeneration.get()) {
                        return;
                    }
                    invalidateOrbitCacheLocked();
                    rebuildDerivedStateLocked();
                }
                dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void recomputeStationRotiInBackground() {
        if (shutdown) {
            return;
        }
        final RinexObservationData obs;
        final GnssReferenceStation station;
        final String sourceLabel;
        final double elevMask;
        final double shellKm;
        final long gen;
        synchronized (stateLock) {
            if (localRinexObs != null) {
                obs = localRinexObs;
                station = null;
                sourceLabel = localRinexLabel;
            } else {
                obs = stationService.getLoadedObservationData();
                station = stationService.getLoadedObservationStation();
                String rawSrc = stationService.getLoadedObsSourceName();
                sourceLabel = (rawSrc != null && !rawSrc.isBlank()) ? "Layer 3: " + rawSrc : "Layer 3 RINEX";
            }
            if (obs == null) {
                return;
            }
            elevMask = this.rotiElevMaskDeg;
            shellKm = resolveShellHeightKmLocked();
            gen = rotiGeneration.incrementAndGet();
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            return;
        }
        try {
            pool.execute(() -> {
                if (shutdown || gen != rotiGeneration.get()) {
                    return;
                }
                StationRotiAnalysis analysis = RinexRotiCalculator.compute(
                        obs, station, sourceLabel, geometryService.getEphemerisProvider(), elevMask, shellKm);
                if (shutdown || gen != rotiGeneration.get()) {
                    return;
                }
                synchronized (stateLock) {
                    if (shutdown || gen != rotiGeneration.get()) {
                        return;
                    }
                    this.computedStationRoti = analysis;
                    rebuildDerivedStateLocked();
                }
                dispatchCallbacks(IonosphereListener::onIonosphereDataChanged);
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void rebuildDerivedStateLocked() {
        IonosphereDataset activeDataset = resolveActiveDatasetLocked();
        long epochMillis = resolveActiveEpochLocked();
        SampledIonosphereGrid sampledGrid = activeDataset != null ? activeDataset.sampleAt(epochMillis) : null;
        GnssObserverPosition observer = resolveEffectiveObserverLocked();

        SpaceWeatherSnapshot spaceWeather = resolveActiveSpaceWeatherLocked();
        IgsRotiMap polarRoti = resolveActivePolarRotiLocked();
        StationRotiAnalysis stationRoti = resolveActiveStationRotiLocked();
        List<SatelliteDcbEntry> dcbs = resolveActiveDcbsLocked();

        ObserverIonosphereAnalysis observerAnalysis = computeObserverAnalysisLocked(
                activeDataset, epochMillis, observer);
        List<ObserverTimeSeriesPoint> observerSeries = (activeDataset != null && observer != null)
                ? IppSlantTecCalculator.computeSeries(activeDataset, observer, this.band)
                : List.of();

        IonosphereProvenance provenance = buildProvenanceLocked(
                activeDataset, sampledGrid, spaceWeather, polarRoti, stationRoti, observerAnalysis, dcbs);

        this.lastRebuiltEpochMillis = epochMillis;
        this.derivedState = new DerivedState(
                activeDataset,
                epochMillis,
                sampledGrid,
                spaceWeather,
                polarRoti,
                stationRoti,
                observerAnalysis,
                observerSeries,
                dcbs,
                provenance);
    }

    private ObserverIonosphereAnalysis computeObserverAnalysisLocked(
            IonosphereDataset activeDataset,
            long epochMillis,
            GnssObserverPosition observer) {
        if (observer == null) {
            return IppSlantTecCalculator.analyze(
                    activeDataset, epochMillis, null, this.band, List.of(), "None", false);
        }

        double currentElevMask = geometryService.getElevationMaskDeg();
        boolean currentIncludeNonOp = geometryService.isIncludeNonOperational();
        boolean needOrbitRefresh = lastOrbitQueryEpochMillis == Long.MIN_VALUE
                || Math.abs(epochMillis - lastOrbitQueryEpochMillis) >= ORBIT_RECOMPUTE_THRESHOLD_MILLIS
                || !Objects.equals(observer, lastOrbitQueryObserver)
                || lastOrbitQueryIllustrative != this.useIllustrativeSky
                || lastOrbitQueryIncludeNonOp != currentIncludeNonOp
                || Double.compare(lastOrbitQueryElevMask, currentElevMask) != 0;

        List<SatelliteSkyPoint> skyPoints;
        String skySourceLabel;
        boolean illustrative;

        if (!needOrbitRefresh) {
            skyPoints = lastSkyPoints;
            skySourceLabel = lastSkySourceLabel;
            illustrative = lastSkyIllustrative;
        } else {
            GnssDopSolution sol = geometryService.computePointSolutionForObserver(observer, epochMillis);
            if (sol != null && !sol.skyPoints().isEmpty()) {
                skyPoints = sol.skyPoints();
                skySourceLabel = sol.orbitSource() != null
                        ? sol.orbitSource().getBadgeText()
                        : GnssOrbitSource.TLE_FALLBACK.getDisplayLabel();
                illustrative = false;
            } else if (activeDataset != null && activeDataset.isTrainingScenario()) {
                IonosphereTrainingScenarios.TrainingScenarioBundle bundle = activeTrainingBundleLocked();
                if (bundle != null && !bundle.fallbackSkyPoints().isEmpty()) {
                    skyPoints = adaptFallbackSkyPoints(bundle.fallbackSkyPoints());
                    skySourceLabel = "Synthetic training sky";
                    illustrative = false;
                } else {
                    skyPoints = List.of();
                    skySourceLabel = "No ephemeris at epoch";
                    illustrative = false;
                }
            } else if (this.useIllustrativeSky) {
                long nowMillis = clock.millis();
                GnssDopSolution currentSol = geometryService.computePointSolutionForObserver(observer, nowMillis);
                if ((currentSol == null || currentSol.skyPoints().isEmpty())
                        && Math.abs(lastSimEpochMillis - nowMillis) > 1000L) {
                    currentSol = geometryService.computePointSolutionForObserver(observer, lastSimEpochMillis);
                }
                if (currentSol != null && !currentSol.skyPoints().isEmpty()) {
                    skyPoints = currentSol.skyPoints();
                    String badge = currentSol.orbitSource() != null
                            ? currentSol.orbitSource().getBadgeText() : "Current sky";
                    skySourceLabel = "Illustrative current sky (" + badge + ")";
                    illustrative = true;
                } else {
                    skyPoints = List.of();
                    skySourceLabel = "No ephemeris at epoch";
                    illustrative = false;
                }
            } else {
                skyPoints = List.of();
                skySourceLabel = "No ephemeris at epoch";
                illustrative = false;
            }

            lastOrbitQueryEpochMillis = epochMillis;
            lastOrbitQueryObserver = observer;
            lastOrbitQueryIllustrative = this.useIllustrativeSky;
            lastOrbitQueryIncludeNonOp = currentIncludeNonOp;
            lastOrbitQueryElevMask = currentElevMask;
            lastSkyPoints = skyPoints;
            lastSkySourceLabel = skySourceLabel;
            lastSkyIllustrative = illustrative;
        }

        // In training mode, even if cached empty from non-training, use Synthetic training sky when Layer 2 has 0 SVs
        if (skyPoints.isEmpty() && activeDataset != null && activeDataset.isTrainingScenario()) {
            IonosphereTrainingScenarios.TrainingScenarioBundle bundle = activeTrainingBundleLocked();
            if (bundle != null && !bundle.fallbackSkyPoints().isEmpty()) {
                skyPoints = adaptFallbackSkyPoints(bundle.fallbackSkyPoints());
                skySourceLabel = "Synthetic training sky";
                illustrative = false;
            }
        }

        return IppSlantTecCalculator.analyze(
                activeDataset, epochMillis, observer, this.band, skyPoints, skySourceLabel, illustrative);
    }

    private IonosphereProvenance buildProvenanceLocked(
            IonosphereDataset activeDataset,
            SampledIonosphereGrid sampledGrid,
            SpaceWeatherSnapshot spaceWeather,
            IgsRotiMap polarRoti,
            StationRotiAnalysis stationRoti,
            ObserverIonosphereAnalysis observerAnalysis,
            List<SatelliteDcbEntry> dcbs) {
        boolean training = selectedDatasetChoice.isTraining();
        if (training) {
            IonosphereTrainingScenarios.TrainingScenarioBundle bundle = activeTrainingBundleLocked();
            String dsName = activeDataset != null ? activeDataset.getSourceName() : selectedDatasetChoice.getDisplayName();
            String mapMode = sampledGrid != null ? sampledGrid.epochModeLabel() : "Exact";
            String baseline = activeDataset != null && !activeDataset.getAnomalyBaselineLabel().isBlank()
                    ? activeDataset.getAnomalyBaselineLabel() : "30-day quiet median (Training)";
            String swLabel = spaceWeather != null && !spaceWeather.sourceSummary().isBlank()
                    ? spaceWeather.sourceSummary() : dsName;
            String dcbLabel = !dcbs.isEmpty() ? dsName : "None";
            String stRotiLabel = stationRoti != null
                    ? dsName + " (" + stationRoti.stationId() + ")"
                    : "None";
            String polRotiLabel = polarRoti != null && !polarRoti.getSourceName().isBlank()
                    ? polarRoti.getSourceName()
                    : (bundle != null && bundle.polarRotiMap() != null ? bundle.polarRotiMap().getSourceName() : "None");
            String skyLabel = observerAnalysis != null && !observerAnalysis.skySourceLabel().isBlank()
                    ? observerAnalysis.skySourceLabel() : "Synthetic training sky";
            return new IonosphereProvenance(
                    dsName, mapMode, baseline, swLabel, dcbLabel, stRotiLabel, polRotiLabel, skyLabel, true, false);
        }

        String mapSource;
        String mapMode;
        String baseline;
        boolean mapCached = false;

        if (activeDataset != null) {
            mapSource = activeDataset.getSourceName();
            mapMode = sampledGrid != null ? sampledGrid.epochModeLabel() : "Exact";
            baseline = !activeDataset.getAnomalyBaselineLabel().isBlank()
                    ? activeDataset.getAnomalyBaselineLabel() : "None";
            mapCached = (mapMetric == IonosphereMapMetric.IGS_ROTI_MAP)
                    ? (polarRoti != null && polarRoti == livePolarRotiMap && livePolarRotiFromCache)
                    : isDatasetFromCacheLocked(activeDataset);
        } else if (mapMetric == IonosphereMapMetric.IGS_ROTI_MAP && polarRoti != null) {
            mapSource = polarRoti.getSourceName();
            mapMode = "Exact";
            baseline = "None";
            mapCached = (polarRoti == livePolarRotiMap) && livePolarRotiFromCache;
        } else if (liveSyncAttempted && (glotecSyncFailed || publicIonexSyncFailed || cddisSyncFailed)) {
            mapSource = "Unavailable (sync failed)";
            mapMode = "Offline";
            baseline = "None";
        } else {
            mapSource = "Offline (no map loaded)";
            mapMode = "Offline";
            baseline = "None";
        }

        String swLabel;
        if (spaceWeather != null && !spaceWeather.sourceSummary().isBlank()) {
            swLabel = spaceWeather.sourceSummary();
        } else if (liveSyncAttempted && spaceWeatherSyncFailed) {
            swLabel = "Unavailable (SWPC sync failed)";
        } else {
            swLabel = "Offline";
        }

        String dcbLabel;
        if (selectedDatasetChoice == IonosphereDatasetChoice.LOCAL_FILE && localIonexDataset != null) {
            dcbLabel = !dcbs.isEmpty() ? localIonexDataset.getSourceName() : "None in " + localIonexDataset.getSourceName();
        } else if (!dcbs.isEmpty()) {
            IonosphereDataset dcbDataset = resolveDcbSourceDatasetLocked();
            dcbLabel = dcbDataset != null ? dcbDataset.getSourceName() : "IONEX";
        } else if (livePublicIonexDataset != null || liveCddisIonexDataset != null) {
            dcbLabel = "None in IONEX";
        } else if (liveSyncAttempted && (publicIonexSyncFailed || cddisSyncFailed)) {
            dcbLabel = "Unavailable (IONEX sync failed)";
        } else {
            dcbLabel = "None";
        }

        String stRotiLabel = stationRoti != null
                ? stationRoti.stationId() + " (" + stationRoti.obsSourceLabel() + ")"
                : "None";
        String polRotiLabel = polarRoti != null && !polarRoti.getSourceName().isBlank()
                ? polarRoti.getSourceName()
                : "None";
        String skyLabel = observerAnalysis != null && !observerAnalysis.skySourceLabel().isBlank()
                ? observerAnalysis.skySourceLabel()
                : "None";

        boolean anyCached = mapCached
                || (activeDataset == null && mapMetric != IonosphereMapMetric.IGS_ROTI_MAP
                        && spaceWeather != null && liveSpaceWeatherFromCache);
        return new IonosphereProvenance(
                mapSource, mapMode, baseline, swLabel, dcbLabel, stRotiLabel, polRotiLabel, skyLabel,
                false, anyCached);
    }

    private IonosphereDataset resolveActiveDatasetLocked() {
        return switch (selectedDatasetChoice) {
            case TRAINING_QUIET_DAY -> {
                ensureTrainingBundleLoadedLocked(IonosphereDatasetChoice.TRAINING_QUIET_DAY);
                yield quietTrainingBundle != null ? quietTrainingBundle.dataset() : null;
            }
            case TRAINING_G4_STORM -> {
                ensureTrainingBundleLoadedLocked(IonosphereDatasetChoice.TRAINING_G4_STORM);
                yield stormTrainingBundle != null ? stormTrainingBundle.dataset() : null;
            }
            case LOCAL_FILE -> localIonexDataset;
            case LIVE_PUBLIC_IONEX -> livePublicIonexDataset != null
                    ? livePublicIonexDataset
                    : (liveGlotecDataset != null ? liveGlotecDataset : liveCddisIonexDataset);
            case LIVE_CDDIS_IONEX -> liveCddisIonexDataset != null
                    ? liveCddisIonexDataset
                    : (livePublicIonexDataset != null ? livePublicIonexDataset : liveGlotecDataset);
            case LIVE_GLOTEC -> liveGlotecDataset != null
                    ? liveGlotecDataset
                    : (livePublicIonexDataset != null ? livePublicIonexDataset : liveCddisIonexDataset);
        };
    }

    private SpaceWeatherSnapshot resolveActiveSpaceWeatherLocked() {
        if (selectedDatasetChoice.isTraining()) {
            IonosphereTrainingScenarios.TrainingScenarioBundle bundle = activeTrainingBundleLocked();
            return bundle != null ? bundle.spaceWeather() : null;
        }
        return liveSpaceWeather;
    }

    private IgsRotiMap resolveActivePolarRotiLocked() {
        if (selectedDatasetChoice.isTraining()) {
            IonosphereTrainingScenarios.TrainingScenarioBundle bundle = activeTrainingBundleLocked();
            return bundle != null ? bundle.polarRotiMap() : null;
        }
        return localPolarRotiMap != null ? localPolarRotiMap : livePolarRotiMap;
    }

    private StationRotiAnalysis resolveActiveStationRotiLocked() {
        if (selectedDatasetChoice == IonosphereDatasetChoice.TRAINING_QUIET_DAY) {
            ensureTrainingBundleLoadedLocked(IonosphereDatasetChoice.TRAINING_QUIET_DAY);
            return quietTrainingStationRoti;
        }
        if (selectedDatasetChoice == IonosphereDatasetChoice.TRAINING_G4_STORM) {
            ensureTrainingBundleLoadedLocked(IonosphereDatasetChoice.TRAINING_G4_STORM);
            return stormTrainingStationRoti;
        }
        return computedStationRoti;
    }

    private List<SatelliteDcbEntry> resolveActiveDcbsLocked() {
        if (selectedDatasetChoice.isTraining()) {
            IonosphereTrainingScenarios.TrainingScenarioBundle bundle = activeTrainingBundleLocked();
            return bundle != null && bundle.dataset() != null ? bundle.dataset().getSatelliteDcbs() : List.of();
        }
        if (selectedDatasetChoice == IonosphereDatasetChoice.LOCAL_FILE && localIonexDataset != null) {
            return localIonexDataset.getSatelliteDcbs();
        }
        IonosphereDataset source = resolveDcbSourceDatasetLocked();
        return source != null ? source.getSatelliteDcbs() : List.of();
    }

    private IonosphereDataset resolveDcbSourceDatasetLocked() {
        if (selectedDatasetChoice == IonosphereDatasetChoice.LIVE_CDDIS_IONEX
                && liveCddisIonexDataset != null && !liveCddisIonexDataset.getSatelliteDcbs().isEmpty()) {
            return liveCddisIonexDataset;
        }
        if (livePublicIonexDataset != null && !livePublicIonexDataset.getSatelliteDcbs().isEmpty()) {
            return livePublicIonexDataset;
        }
        if (liveCddisIonexDataset != null && !liveCddisIonexDataset.getSatelliteDcbs().isEmpty()) {
            return liveCddisIonexDataset;
        }
        if (livePublicIonexDataset != null) {
            return livePublicIonexDataset;
        }
        return liveCddisIonexDataset;
    }

    private boolean isDatasetFromCacheLocked(IonosphereDataset ds) {
        if (ds == null) {
            return false;
        }
        if (ds == liveGlotecDataset) {
            return liveGlotecFromCache;
        }
        if (ds == livePublicIonexDataset) {
            return livePublicIonexFromCache;
        }
        if (ds == liveCddisIonexDataset) {
            return liveCddisIonexFromCache;
        }
        return false;
    }

    private void ensureTrainingBundleLoadedLocked(IonosphereDatasetChoice choice) {
        long anchor = syncSimClock ? lastSimEpochMillis
                : (sliderManuallySet ? sliderEpochMillis : lastSimEpochMillis);
        long anchorDay = Math.floorDiv(anchor, MILLIS_PER_DAY);
        try {
            if (choice == IonosphereDatasetChoice.TRAINING_QUIET_DAY) {
                if (quietTrainingBundle == null
                        || Math.floorDiv(quietTrainingBundle.dataset().getFirstEpochMillis(), MILLIS_PER_DAY) != anchorDay) {
                    quietTrainingBundle = IonosphereTrainingScenarios.loadQuietDay(anchor);
                    quietTrainingStationRoti = adaptTrainingStationRoti(
                            quietTrainingBundle, rotiElevMaskDeg);
                }
            } else if (choice == IonosphereDatasetChoice.TRAINING_G4_STORM) {
                if (stormTrainingBundle == null
                        || Math.floorDiv(stormTrainingBundle.dataset().getFirstEpochMillis(), MILLIS_PER_DAY) != anchorDay) {
                    stormTrainingBundle = IonosphereTrainingScenarios.loadG4Storm(anchor);
                    stormTrainingStationRoti = adaptTrainingStationRoti(
                            stormTrainingBundle, rotiElevMaskDeg);
                }
            }
        } catch (IOException e) {
            updateStatus("Failed to load training scenario: " + nonBlankError(e), true);
        }
    }

    private IonosphereTrainingScenarios.TrainingScenarioBundle activeTrainingBundleLocked() {
        return switch (selectedDatasetChoice) {
            case TRAINING_QUIET_DAY -> quietTrainingBundle;
            case TRAINING_G4_STORM -> stormTrainingBundle;
            default -> null;
        };
    }

    private long resolveActiveEpochLocked() {
        return syncSimClock ? lastSimEpochMillis : sliderEpochMillis;
    }

    private GnssObserverPosition resolveEffectiveObserverLocked() {
        if (observerSyncedToLayer2) {
            return geometryService.getObserver();
        }
        return customObserver != null ? customObserver : geometryService.getObserver();
    }

    private double resolveShellHeightKmLocked() {
        IonosphereDataset ds = resolveActiveDatasetLocked();
        return ds != null ? ds.getShellHeightKm() : IppSlantTecCalculator.DEFAULT_SHELL_HEIGHT_KM;
    }

    private void invalidateOrbitCacheLocked() {
        this.lastOrbitQueryEpochMillis = Long.MIN_VALUE;
    }

    // ---- Training Adapters ----

    private static List<SatelliteSkyPoint> adaptFallbackSkyPoints(
            List<IonosphereTrainingScenarios.FallbackSkyPoint> fallbackPoints) {
        List<SatelliteSkyPoint> out = new ArrayList<>(fallbackPoints.size());
        for (IonosphereTrainingScenarios.FallbackSkyPoint fp : fallbackPoints) {
            if (fp == null) {
                continue;
            }
            GnssConstellation sys = fp.constellation();
            if (sys == null && fp.prnId() != null && !fp.prnId().isBlank()) {
                sys = GnssConstellation.fromPrefix(fp.prnId().charAt(0));
            }
            out.add(new SatelliteSkyPoint(
                    fp.prnId(),
                    sys,
                    GnssDisplayStatus.OPERATIONAL,
                    fp.azimuthDeg(),
                    fp.elevationDeg(),
                    true,
                    true,
                    GnssOrbitSource.NONE));
        }
        return List.copyOf(out);
    }

    private static StationRotiAnalysis adaptTrainingStationRoti(
            IonosphereTrainingScenarios.TrainingScenarioBundle bundle,
            double elevMaskDeg) {
        if (bundle == null || bundle.sampleStationRoti() == null) {
            return null;
        }
        IonosphereTrainingScenarios.SampleStationRotiTrace trace = bundle.sampleStationRoti();
        IonosphereDataset ds = bundle.dataset();
        String sourceLabel = ds != null ? ds.getSourceName() : "TRAINING";
        double shellKm = ds != null ? ds.getShellHeightKm() : IppSlantTecCalculator.DEFAULT_SHELL_HEIGHT_KM;

        List<RotiEpochPoint> epochSeries = new ArrayList<>(trace.points().size());
        Map<String, List<Double>> rotisByPrn = new LinkedHashMap<>();
        long minEpoch = Long.MAX_VALUE;
        long maxEpoch = Long.MIN_VALUE;

        for (IonosphereTrainingScenarios.SampleRotiPoint pt : trace.points()) {
            if (pt == null || pt.prnId() == null) {
                continue;
            }
            minEpoch = Math.min(minEpoch, pt.epochMillis());
            maxEpoch = Math.max(maxEpoch, pt.epochMillis());
            GnssConstellation sys = !pt.prnId().isBlank()
                    ? GnssConstellation.fromPrefix(pt.prnId().charAt(0)) : null;
            epochSeries.add(new RotiEpochPoint(
                    pt.epochMillis(),
                    pt.prnId(),
                    sys,
                    Double.NaN,
                    pt.rotiTecuPerMin(),
                    Double.NaN,
                    Double.NaN,
                    trace.latDeg(),
                    trace.lonDeg()));
            if (Double.isFinite(pt.rotiTecuPerMin())) {
                rotisByPrn.computeIfAbsent(pt.prnId(), k -> new ArrayList<>()).add(pt.rotiTecuPerMin());
            }
        }

        if (minEpoch == Long.MAX_VALUE && ds != null) {
            minEpoch = ds.getFirstEpochMillis();
            maxEpoch = ds.getLastEpochMillis();
        } else if (minEpoch == Long.MAX_VALUE) {
            minEpoch = 0L;
            maxEpoch = 0L;
        }

        List<SatelliteRotiSummary> summaries = new ArrayList<>(rotisByPrn.size());
        for (Map.Entry<String, List<Double>> e : rotisByPrn.entrySet()) {
            String prn = e.getKey();
            List<Double> vals = e.getValue();
            GnssConstellation sys = !prn.isBlank() ? GnssConstellation.fromPrefix(prn.charAt(0)) : null;
            double sum = 0.0;
            double maxVal = Double.NEGATIVE_INFINITY;
            for (double v : vals) {
                sum += v;
                maxVal = Math.max(maxVal, v);
            }
            double mean = vals.isEmpty() ? Double.NaN : sum / vals.size();
            double p95 = percentile(vals, 95.0);
            double max = Double.isFinite(maxVal) ? maxVal : Double.NaN;
            summaries.add(new SatelliteRotiSummary(
                    prn,
                    sys,
                    vals.size(),
                    vals.size(),
                    0,
                    mean,
                    p95,
                    max,
                    trace.latDeg(),
                    trace.lonDeg(),
                    Double.NaN,
                    RotiSeverity.fromRoti(p95),
                    RotiSeverity.fromRoti(max)));
        }
        summaries.sort(Comparator.comparing(SatelliteRotiSummary::prnId));
        epochSeries.sort(Comparator.comparingLong(RotiEpochPoint::epochMillis)
                .thenComparing(RotiEpochPoint::prnId));

        return new StationRotiAnalysis(
                trace.stationCode(),
                sourceLabel,
                minEpoch,
                maxEpoch,
                elevMaskDeg,
                shellKm,
                false,
                "Training sample trace (" + trace.stationName() + ")",
                0,
                summaries.size(),
                trace.p95Roti(),
                trace.maxRoti(),
                RotiSeverity.fromRoti(trace.p95Roti()),
                RotiSeverity.fromRoti(trace.maxRoti()),
                summaries,
                epochSeries);
    }

    private static double percentile(List<Double> values, double pct) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        double[] arr = new double[values.size()];
        for (int i = 0; i < values.size(); i++) {
            arr[i] = values.get(i);
        }
        java.util.Arrays.sort(arr);
        double rank = (pct / 100.0) * (arr.length - 1);
        int lo = (int) Math.floor(rank);
        int hi = Math.min(arr.length - 1, lo + 1);
        double frac = rank - lo;
        return arr[lo] * (1.0 - frac) + arr[hi] * frac;
    }

    // ---- Disk Cache & Settings Persistence ----

    private void loadFromDiskCacheQuietly() {
        if (diskCache == null) {
            return;
        }
        long now = clock.millis();
        synchronized (stateLock) {
            Optional<IonosphereDiskCache.CachedBlob> glotecBlob =
                    diskCache.getBytes(IonosphereDiskCache.KEY_GLOTEC, now);
            if (glotecBlob.isPresent()) {
                try {
                    IonosphereDataset ds = parseCachedGlotec(glotecBlob.get());
                    if (ds != null) {
                        this.liveGlotecDataset = ds;
                        this.liveGlotecFromCache = true;
                    }
                } catch (IOException | RuntimeException ignored) {
                }
            }

            Optional<IonosphereDiskCache.CachedBlob> pubIonexBlob =
                    diskCache.getBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX, now);
            if (pubIonexBlob.isPresent()) {
                try {
                    IonosphereDiskCache.CachedBlob b = pubIonexBlob.get();
                    this.livePublicIonexDataset = IonexParser.parse(
                            b.data(),
                            IonosphereDiskCache.KEY_PUBLIC_IONEX,
                            IonosphereProductType.IONEX_RAPID,
                            "CODE / BKG IONEX",
                            "cache:" + IonosphereDiskCache.KEY_PUBLIC_IONEX,
                            b.lastModifiedMillis());
                    this.livePublicIonexFromCache = true;
                } catch (IOException | RuntimeException ignored) {
                }
            }

            Optional<IonosphereDiskCache.CachedBlob> cddisIonexBlob =
                    diskCache.getBytes(IonosphereDiskCache.KEY_CDDIS_IONEX, now);
            if (cddisIonexBlob.isPresent()) {
                try {
                    IonosphereDiskCache.CachedBlob b = cddisIonexBlob.get();
                    this.liveCddisIonexDataset = IonexParser.parse(
                            b.data(),
                            IonosphereDiskCache.KEY_CDDIS_IONEX,
                            IonosphereProductType.IONEX_RAPID,
                            "CDDIS IGS IONEX",
                            "cache:" + IonosphereDiskCache.KEY_CDDIS_IONEX,
                            b.lastModifiedMillis());
                    this.liveCddisIonexFromCache = true;
                } catch (IOException | RuntimeException ignored) {
                }
            }

            Optional<IonosphereDiskCache.CachedBlob> cddisRotiBlob =
                    diskCache.getBytes(IonosphereDiskCache.KEY_CDDIS_ROTI, now);
            if (cddisRotiBlob.isPresent()) {
                try {
                    IonosphereDiskCache.CachedBlob b = cddisRotiBlob.get();
                    this.livePolarRotiMap = IgsRotiParser.parse(
                            b.data(),
                            "cached-roti.26f",
                            "CDDIS IGS ROTI",
                            "cache:" + IonosphereDiskCache.KEY_CDDIS_ROTI);
                    this.livePolarRotiFromCache = true;
                } catch (IOException | RuntimeException ignored) {
                }
            }

            Optional<IonosphereDiskCache.CachedBlob> swBlob =
                    diskCache.getBytes(IonosphereDiskCache.KEY_SPACE_WEATHER, now);
            if (swBlob.isPresent()) {
                try {
                    SpaceWeatherSnapshot sw = parseCachedSpaceWeather(swBlob.get());
                    if (sw != null) {
                        this.liveSpaceWeather = sw;
                        this.liveSpaceWeatherFromCache = true;
                    }
                } catch (IOException | RuntimeException ignored) {
                }
            }

            IonosphereDataset initial = resolveActiveDatasetLocked();
            if (initial != null) {
                this.sliderEpochMillis = initial.getLastEpochMillis();
                this.lastStatusMessage = "Loaded cached ionosphere data";
            }
        }
    }

    private static IonosphereDataset parseCachedGlotec(IonosphereDiskCache.CachedBlob blob) throws IOException {
        String text = new String(blob.data(), StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return null;
        }
        List<String> frames = new ArrayList<>();
        if (text.startsWith("[")) {
            JsonElement parsed = JsonParser.parseString(text);
            if (parsed.isJsonArray()) {
                JsonArray arr = parsed.getAsJsonArray();
                for (JsonElement el : arr) {
                    if (el != null && el.isJsonObject()) {
                        frames.add(el.toString());
                    }
                }
            }
        } else if (text.startsWith("{")) {
            frames.add(text);
        }
        if (frames.isEmpty()) {
            return null;
        }
        return GloTecGeoJsonParser.parseSeries(
                frames,
                "NOAA SWPC GloTEC (Live + Anomaly)",
                "cache:" + IonosphereDiskCache.KEY_GLOTEC,
                blob.lastModifiedMillis());
    }

    private static SpaceWeatherSnapshot parseCachedSpaceWeather(IonosphereDiskCache.CachedBlob blob) throws IOException {
        String text = new String(blob.data(), StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return null;
        }
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) {
            return null;
        }
        JsonObject obj = parsed.getAsJsonObject();
        String kpJson = jsonFieldAsString(obj, "kp");
        String dstJson = jsonFieldAsString(obj, "dst");
        String f107Json = jsonFieldAsString(obj, "f107");
        if (kpJson == null && dstJson == null && f107Json == null) {
            return null;
        }
        return SpaceWeatherJsonParser.parseCombined(kpJson, dstJson, f107Json, blob.lastModifiedMillis());
    }

    private static String jsonFieldAsString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement elem = obj.get(key);
        return elem.isJsonPrimitive() ? elem.getAsString() : elem.toString();
    }

    private AwarenessSettings getAwarenessSettings() {
        GnssAwarenessService awareness = geometryService.getAwarenessService();
        AwarenessSettings s = awareness != null ? awareness.getSettings() : null;
        if (s == null && settingsStore != null) {
            s = settingsStore.load();
        }
        return s;
    }

    private void loadSettingsFromAwareness() {
        AwarenessSettings s = getAwarenessSettings();
        if (s == null) {
            return;
        }
        synchronized (stateLock) {
            this.mapMetric = IonosphereMapMetric.fromString(s.getIonosphereMapMetric());
            this.band = IonosphereBand.fromString(s.getIonosphereBand());
            this.heatmapOpacity = clampOpacity(s.getIonosphereHeatmapOpacity());
            this.syncSimClock = s.isIonosphereSyncSimClock();
            this.showIpps = s.isIonosphereShowIpps();
            this.rotiElevMaskDeg = clampElevMask(s.getIonosphereRotiElevMaskDeg());
        }
    }

    private void persistLayer4Settings() {
        GnssAwarenessService awareness = geometryService.getAwarenessService();
        AwarenessSettings current = awareness != null ? awareness.getSettings() : null;
        if (current == null && settingsStore != null) {
            current = settingsStore.load();
        }
        if (current == null) {
            current = AwarenessSettings.createDefaults();
        }
        synchronized (stateLock) {
            current.setIonosphereMapMetric(this.mapMetric.name());
            current.setIonosphereBand(this.band.name());
            current.setIonosphereHeatmapOpacity(this.heatmapOpacity);
            current.setIonosphereSyncSimClock(this.syncSimClock);
            current.setIonosphereShowIpps(this.showIpps);
            current.setIonosphereRotiElevMaskDeg(this.rotiElevMaskDeg);
        }
        try {
            if (settingsStore != null) {
                settingsStore.save(current);
            }
            if (awareness != null) {
                awareness.syncSettingsSilently(current);
            }
        } catch (IOException ignored) {
        }
    }

    private void updateStatus(String message, boolean warning) {
        this.lastStatusMessage = message != null ? message : "";
        this.lastStatusWarning = warning;
        dispatchCallbacks(l -> l.onIonosphereStatusMessage(this.lastStatusMessage, warning));
    }

    private void dispatchCallbacks(Consumer<IonosphereListener> call) {
        if (shutdown || call == null) {
            return;
        }
        Runnable fire = () -> {
            if (shutdown) {
                return;
            }
            for (IonosphereListener l : listeners) {
                try {
                    call.accept(l);
                } catch (RuntimeException ignored) {
                }
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            fire.run();
        } else {
            SwingUtilities.invokeLater(fire);
        }
    }

    private ScheduledExecutorService ensureSyncSchedulerLocked() {
        if (syncScheduler == null || syncScheduler.isShutdown()) {
            syncScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "gnss-ionosphere-sync");
                t.setDaemon(true);
                return t;
            });
        }
        return syncScheduler;
    }

    private ExecutorService ensureWorkerPool() {
        synchronized (lifecycleLock) {
            if (shutdown) {
                return null;
            }
            if (workerPool == null || workerPool.isShutdown()) {
                final AtomicInteger seq = new AtomicInteger(1);
                workerPool = Executors.newFixedThreadPool(2, r -> {
                    Thread t = new Thread(r, "gnss-ionosphere-worker-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
            }
            return workerPool;
        }
    }

    private static boolean hasEnabledSource(
            List<DataSourceConfig> sources,
            DataSourceConfig.FeedCategory category,
            Predicate<DataSourceConfig> extraFilter) {
        for (DataSourceConfig s : sources) {
            if (s != null && s.isEnabled() && s.getFeedCategory() == category && extraFilter.test(s)) {
                return true;
            }
        }
        return false;
    }

    private static double clampOpacity(double opacity) {
        return Double.isFinite(opacity) ? Math.max(0.0, Math.min(1.0, opacity)) : 0.45;
    }

    private static double clampElevMask(double deg) {
        return Double.isFinite(deg) ? Math.max(0.0, Math.min(45.0, deg)) : 15.0;
    }

    private static String nonBlankError(Throwable t) {
        if (t == null) {
            return "Unknown error";
        }
        String msg = t.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : t.getClass().getSimpleName();
    }
}

package jsattrak.awareness.gnss.sbas;

import java.io.IOException;
import java.io.StringReader;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import jsattrak.awareness.AwarenessFeed;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;
import jsattrak.awareness.gnss.GnssOrbitPropagator;
import jsattrak.awareness.gnss.GnssStateListener;
import jsattrak.awareness.gnss.geometry.GnssDopCalculator;
import jsattrak.awareness.gnss.geometry.GnssDopSolution;
import jsattrak.awareness.gnss.geometry.GnssEphemerisProvider;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.geometry.GnssOrbitSource;
import jsattrak.awareness.gnss.geometry.SatelliteSkyPoint;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot.DisturbanceLevel;
import jsattrak.awareness.gnss.sbas.analysis.SbasAvailabilityGrid;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelCalculator;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelSolution;
import jsattrak.awareness.gnss.sbas.analysis.SbasTimelineSample;
import jsattrak.awareness.gnss.sbas.io.NmeaIntegrityLog;
import jsattrak.awareness.gnss.sbas.io.NmeaReceiverIntegrityParser;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasEmsParser;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.EgnosGscParser;
import jsattrak.awareness.gnss.sbas.net.FaaWaasStatusParser;
import jsattrak.awareness.gnss.sbas.net.GeoOperatorUpdate;
import jsattrak.awareness.gnss.sbas.net.ParseNoticeResult;
import jsattrak.awareness.gnss.sbas.net.ParseStatusResult;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.utilities.OmmDataLoader;
import jsattrak.utilities.TLE;

/**
 * Central Layer-5 coordinator ({@link AwarenessFeed}) for global 5-system SBAS awareness (EGNOS,
 * WAAS, MSAS, GAGAN, SDCM), live CelesTrak GEO tracking, EGNOS/WAAS operator status &amp; notices,
 * RTCA DO-229 protection levels ({@code HPL}/{@code VPL}), EMS/NMEA import, bundled training
 * scenarios, Layer 2/4 coupling, and atomic {@link SbasProvenance} publishing.
 */
public class GnssSbasService implements AwarenessFeed {

    public static final String FEED_ID = "gnss-sbas";
    public static final String DISPLAY_NAME = "SBAS";

    private static final long PERIODIC_SYNC_MINUTES = 30L;
    private static final long ORBIT_RECOMPUTE_THRESHOLD_MILLIS = 30_000L;
    private static final long SIM_TICK_REBUILD_THRESHOLD_MILLIS = 1_000L;
    private static final long ANALYTICS_RECOMPUTE_THRESHOLD_MILLIS = 60_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final String SYSTEM_ALL_PERSISTED = "ALL";
    private static final double DEFAULT_GEO_ALT_METERS = 35_786_000.0;
    private static final Pattern EXPLICIT_PRN_PATTERN =
            Pattern.compile("\\b(?:PRN\\s*[-:]?\\s*|S)(1[2-5]\\d)\\b", Pattern.CASE_INSENSITIVE);
    private static final Map<String, Integer> NAME_TO_PRN = buildNameToPrnMap();

    private record DerivedState(
            long activeEpochMillis,
            GnssObserverPosition observer,
            List<SbasGeoSatellite> geoSatellites,
            List<SbasServiceNotice> activeNotices,
            Map<Integer, SbasCorrectionSnapshot> correctionSnapshotsByPrn,
            SbasCorrectionSnapshot activeCorrections,
            NmeaIntegrityLog activeNmeaLog,
            SbasProtectionLevelSolution protectionSolution,
            List<SbasTimelineSample> timeline24h,
            SbasAvailabilityGrid availabilityGrid,
            SbasProvenance provenance) {
    }

    private record AnalyticsKey(
            long epochBucket,
            SbasSystem selectedSystem,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            GnssObserverPosition observer,
            SbasCorrectionSnapshot corrections,
            DisturbanceLevel stormLevel,
            double elevMaskDeg,
            boolean useIllustrativeSky,
            long geometryVersion,
            SbasTrainingScenarios.ScenarioId trainingScenarioId) {
    }

    private record AnalyticsTaskSpec(
            long generation,
            AnalyticsKey key,
            long epochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            DisturbanceLevel stormLevel,
            double elevMaskDeg,
            boolean allowIllustrativeSky,
            List<SatelliteSkyPoint> fallbackSkyPoints) {
    }

    private record SkyResolution(
            List<SatelliteSkyPoint> skyPoints,
            String sourceLabel) {
    }

    private final GnssAwarenessService awarenessService;
    private final GnssGeometryService geometryService;
    private final GnssIonosphereService ionosphereService;
    private final AwarenessSettingsStore settingsStore;
    private final SbasDataClient dataClient;
    private final SbasDiskCache diskCache;
    private final Clock clock;
    private final Path sbasTleFallbackPath;
    private final SbasCatalogSeed catalogSeed;
    private final Map<Integer, SbasGeoSatellite> seedGeosByPrn;
    private final Map<Integer, Integer> noradToPrnMap;

    private final CopyOnWriteArrayList<SbasListener> listeners = new CopyOnWriteArrayList<>();
    private final Object lifecycleLock = new Object();
    private final Object stateLock = new Object();

    private final AtomicLong syncGeneration = new AtomicLong(0L);
    private final AtomicLong fileLoadGeneration = new AtomicLong(0L);
    private final AtomicLong analyticsGeneration = new AtomicLong(0L);
    private final AtomicLong recomputeGeneration = new AtomicLong(0L);
    private final AtomicLong geometryVersion = new AtomicLong(1L);
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private ScheduledExecutorService syncScheduler;
    private ScheduledFuture<?> periodicFuture;
    private ExecutorService workerPool;
    private boolean activationRequested;
    private boolean activated;
    private boolean hasSyncedInSession;
    private volatile boolean shutdown;

    private final GnssGeometryListener geometryListener;
    private final GnssStateListener awarenessListener;
    private final IonosphereListener ionosphereListener;

    // Master map overlay gate always starts OFF
    private volatile boolean mapOverlayEnabled = false;
    private volatile AwarenessSettings settingsSnapshot;

    // User preferences & runtime state (guarded by stateLock)
    private SbasSystem selectedSystem = SbasSystem.EGNOS;
    private SbasAlertLimitProfile alertLimitProfile = SbasAlertLimitProfile.LPV_200;
    private SbasIntegrityMode integrityMode = SbasIntegrityMode.NOMINAL_SDD;
    private boolean showCoverageFootprints = true;
    private boolean showRimsStations = true;
    private boolean showIgpGrid = false;
    private double overlayOpacity = 0.35;
    private double elevationMaskDeg = SbasProtectionLevelCalculator.DEFAULT_ELEVATION_MASK_DEG;
    private boolean useIllustrativeSky = false;

    private long activeEpochMillis;
    private long lastSimEpochMillis;
    private boolean lastRealTimeMode = true;
    private long lastRebuiltEpochMillis = Long.MIN_VALUE;

    // GEO TLE & operator status/notice layers
    private Map<Integer, SbasDataClient.TleEntry> bundledTles = Map.of();
    private Map<Integer, SbasDataClient.TleEntry> cachedTles = Map.of();
    private Map<Integer, SbasDataClient.TleEntry> liveTles = Map.of();
    private String liveTleSourceLabel = "";
    private boolean tlesFromCache = false;

    private Map<Integer, GeoOperatorUpdate> cachedOperatorUpdates = Map.of();
    private Map<Integer, GeoOperatorUpdate> liveOperatorUpdates = Map.of();
    private String liveStatusSourceLabel = "";
    private boolean statusFromCache = false;

    private List<SbasServiceNotice> cachedNotices = null;
    private List<SbasServiceNotice> liveNotices = null;
    private boolean noticesFromCache = false;

    // EMS / NMEA / Training state
    private Map<Integer, SbasCorrectionSnapshot> liveEmsSnapshots = Map.of();
    private String liveEmsSourceLabel = "";
    private Map<Integer, SbasCorrectionSnapshot> localEmsSnapshots = Map.of();
    private String localEmsSourceLabel = "";

    private NmeaIntegrityLog activeNmeaLog;

    private SbasTrainingScenarios.ScenarioId activeTrainingId;
    private SbasTrainingScenarios.TrainingScenarioBundle activeTrainingBundle;
    private SbasIntegrityMode preTrainingIntegrityMode = SbasIntegrityMode.NOMINAL_SDD;
    private SbasSystem preTrainingSystem = SbasSystem.EGNOS;
    private boolean hasPreTrainingSystem;

    // Layer 2 orbit memoization for fast sim ticks
    private long lastOrbitQueryEpochMillis = Long.MIN_VALUE;
    private GnssObserverPosition lastOrbitQueryObserver;
    private boolean lastOrbitQueryIncludeNonOp = false;
    private double lastOrbitQueryElevMask = Double.NaN;
    private List<SatelliteSkyPoint> lastLayer2SkyPoints = List.of();
    private String lastLayer2SkyLabel = "None";

    // Layer 4 change tracking
    private DisturbanceLevel lastKnownStormLevel = DisturbanceLevel.QUIET;
    private String lastKnownSpaceWeatherSummary = "";

    // Analytics cache (24h timeline + 5 deg availability grid)
    private AnalyticsKey pendingAnalyticsKey;
    private AnalyticsKey completedAnalyticsKey;
    private List<SbasTimelineSample> cachedTimeline24h = List.of();
    private SbasAvailabilityGrid cachedAvailabilityGrid;

    // Sync status metadata
    private volatile long lastSuccessfulSyncMillis = 0L;
    private volatile String lastStatusMessage = "Ready (offline)";
    private volatile boolean lastStatusWarning = false;
    private volatile List<String> lastSyncWarnings = List.of();

    // Atomic published snapshot
    private volatile DerivedState derivedState;

    public GnssSbasService(
            GnssAwarenessService awarenessService,
            GnssGeometryService geometryService,
            GnssIonosphereService ionosphereService,
            AwarenessSettingsStore settingsStore) {
        this(
                awarenessService,
                geometryService,
                ionosphereService,
                settingsStore,
                null,
                null,
                Clock.systemUTC(),
                Path.of("data", "tle", "sbas.txt"));
    }

    public GnssSbasService(
            GnssAwarenessService awarenessService,
            GnssGeometryService geometryService,
            GnssIonosphereService ionosphereService,
            AwarenessSettingsStore settingsStore,
            SbasDataClient dataClient,
            SbasDiskCache diskCache) {
        this(
                awarenessService,
                geometryService,
                ionosphereService,
                settingsStore,
                dataClient,
                diskCache,
                Clock.systemUTC(),
                Path.of("data", "tle", "sbas.txt"));
    }

    public GnssSbasService(
            GnssAwarenessService awarenessService,
            GnssGeometryService geometryService,
            GnssIonosphereService ionosphereService,
            AwarenessSettingsStore settingsStore,
            SbasDataClient dataClient,
            SbasDiskCache diskCache,
            Clock clock,
            Path sbasTleFallbackPath) {
        this.geometryService = Objects.requireNonNull(geometryService, "geometryService");
        this.awarenessService = awarenessService != null ? awarenessService : geometryService.getAwarenessService();
        this.ionosphereService = ionosphereService;
        this.settingsStore = settingsStore;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.sbasTleFallbackPath = sbasTleFallbackPath;

        if (dataClient != null) {
            this.dataClient = dataClient;
            this.diskCache = diskCache != null ? diskCache : dataClient.getDiskCache();
        } else {
            SbasDiskCache resolvedCache = diskCache != null ? diskCache : new SbasDiskCache();
            this.diskCache = resolvedCache;
            this.dataClient = new SbasDataClient(
                    HttpClient.newBuilder()
                            .followRedirects(HttpClient.Redirect.NORMAL)
                            .connectTimeout(Duration.ofSeconds(10))
                            .build(),
                    Duration.ofSeconds(20),
                    resolvedCache);
        }

        this.catalogSeed = SbasCatalogSeed.loadDefault();
        this.seedGeosByPrn = indexSeedGeos(this.catalogSeed);
        this.noradToPrnMap = buildNoradToPrnMap(this.catalogSeed);

        long now = this.clock.millis();
        this.activeEpochMillis = now;
        this.lastSimEpochMillis = now;

        loadSettingsFromAwareness();
        loadBundledTlesQuietly();
        loadFromDiskCacheQuietly();
        captureIonosphereState();

        AnalyticsTaskSpec initialAnalytics;
        synchronized (stateLock) {
            initialAnalytics = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(initialAnalytics);

        this.geometryListener = new GnssGeometryListener() {
            @Override
            public void onGeometryDataChanged() {
                geometryVersion.incrementAndGet();
                scheduleLayerRecompute();
            }

            @Override
            public void onObserverChanged(GnssObserverPosition observer) {
                geometryVersion.incrementAndGet();
                scheduleLayerRecompute();
            }
        };
        this.geometryService.addListener(this.geometryListener);

        if (this.awarenessService != null) {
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
                    geometryVersion.incrementAndGet();
                    scheduleLayerRecompute();
                }

                @Override
                public void onGnssSelectionChanged(String selectedPrnId) {
                }

                @Override
                public void onGnssStatusMessage(String message, boolean isWarning) {
                }
            };
            this.awarenessService.addListener(this.awarenessListener);
        } else {
            this.awarenessListener = null;
        }

        if (this.ionosphereService != null) {
            this.ionosphereListener = new IonosphereListener() {
                @Override
                public void onIonosphereDataChanged() {
                    onLayer4IonosphereChanged();
                }
            };
            this.ionosphereService.addListener(this.ionosphereListener);
        } else {
            this.ionosphereListener = null;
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
        SbasSystem system = getSelectedSystem();
        return getGeoSatellites(system).size();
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
            dispatchCallbacks(SbasListener::onSbasDataChanged);
        }
    }

    // ---- Lifecycle & Sync ----

    public void initializeAtStartup() {
        if (derivedState == null) {
            AnalyticsTaskSpec task;
            synchronized (stateLock) {
                task = rebuildDerivedStateLocked();
            }
            submitAnalyticsTask(task);
        }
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

        updateStatus("Syncing SBAS GEO TLEs, EGNOS GSC & FAA WAAS feeds...", false);
        try {
            pool.execute(() -> {
                try {
                    long syncMillis = clock.millis();
                    SbasDataClient.SbasSyncResult result = dataClient.fetchAllEnabled(sources, syncMillis);
                    if (shutdown || gen != syncGeneration.get()) {
                        return;
                    }
                    AnalyticsTaskSpec analyticsTask;
                    synchronized (stateLock) {
                        if (shutdown || gen != syncGeneration.get()) {
                            return;
                        }
                        applySyncResultLocked(result);
                        analyticsTask = rebuildDerivedStateLocked();
                    }
                    submitAnalyticsTask(analyticsTask);

                    lastSyncWarnings = result.warnings();
                    if (result.anySucceeded()) {
                        lastSuccessfulSyncMillis = syncMillis;
                        synchronized (lifecycleLock) {
                            hasSyncedInSession = true;
                        }
                    }

                    if (!result.warnings().isEmpty()) {
                        String summary = result.anySucceeded()
                                ? "Partial SBAS sync: " + String.join("; ", result.warnings())
                                : "SBAS sync warning: " + String.join("; ", result.warnings());
                        updateStatus(summary, true);
                    } else if (result.anySucceeded()) {
                        updateStatus("SBAS feeds synced", false);
                    } else {
                        updateStatus("No SBAS feeds returned data", true);
                    }
                    dispatchCallbacks(SbasListener::onSbasDataChanged);
                } catch (RuntimeException e) {
                    if (!shutdown && gen == syncGeneration.get()) {
                        updateStatus("SBAS sync error: " + nonBlankError(e), true);
                    }
                } finally {
                    refreshing.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            refreshing.set(false);
        }
    }

    public void applySettingsSnapshotWithoutSaving(AwarenessSettings updated) {
        if (updated == null) {
            return;
        }
        this.settingsSnapshot = updated;
        boolean triggerImmediateFetch = false;
        synchronized (lifecycleLock) {
            if (periodicFuture != null) {
                periodicFuture.cancel(false);
                periodicFuture = null;
            }
            if ((activated || activationRequested) && !shutdown && updated.isGnssFeedEnabled()) {
                activated = true;
                ScheduledExecutorService sched = ensureSyncSchedulerLocked();
                periodicFuture = sched.scheduleAtFixedRate(
                        this::refreshNowAsync, PERIODIC_SYNC_MINUTES, PERIODIC_SYNC_MINUTES, TimeUnit.MINUTES);
                if (!hasSyncedInSession && !refreshing.get()) {
                    triggerImmediateFetch = true;
                }
            }
        }
        if (triggerImmediateFetch) {
            refreshNowAsync();
        }
        dispatchCallbacks(SbasListener::onSbasDataChanged);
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
        if (awarenessService != null && awarenessListener != null) {
            awarenessService.removeListener(awarenessListener);
        }
        if (ionosphereService != null && ionosphereListener != null) {
            ionosphereService.removeListener(ionosphereListener);
        }
    }

    public boolean isShutdown() {
        return shutdown;
    }

    // ---- Listeners ----

    public void addListener(SbasListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(SbasListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    // ---- Preferences & Controls ----

    public SbasSystem getSelectedSystem() {
        synchronized (stateLock) {
            return selectedSystem;
        }
    }

    public void setSelectedSystem(SbasSystem system) {
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (this.selectedSystem == system) {
                return;
            }
            this.selectedSystem = system;
            task = rebuildDerivedStateLocked();
        }
        persistLayer5Settings();
        submitAnalyticsTask(task);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public SbasAlertLimitProfile getAlertLimitProfile() {
        synchronized (stateLock) {
            return alertLimitProfile;
        }
    }

    public void setAlertLimitProfile(SbasAlertLimitProfile profile) {
        if (profile == null) {
            return;
        }
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (this.alertLimitProfile == profile) {
                return;
            }
            this.alertLimitProfile = profile;
            task = rebuildDerivedStateLocked();
        }
        persistLayer5Settings();
        submitAnalyticsTask(task);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public SbasIntegrityMode getIntegrityMode() {
        synchronized (stateLock) {
            return integrityMode;
        }
    }

    public void setIntegrityMode(SbasIntegrityMode mode) {
        if (mode == null) {
            return;
        }
        if (mode == SbasIntegrityMode.TRAINING_SCENARIO) {
            SbasTrainingScenarios.ScenarioId target;
            synchronized (stateLock) {
                target = activeTrainingId != null
                        ? activeTrainingId
                        : SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE;
            }
            activateTrainingScenario(target);
            return;
        }
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (this.integrityMode == mode && this.activeTrainingBundle == null) {
                return;
            }
            this.activeTrainingId = null;
            this.activeTrainingBundle = null;
            this.hasPreTrainingSystem = false;
            this.integrityMode = mode;
            invalidateOrbitCacheLocked();
            task = rebuildDerivedStateLocked();
        }
        persistLayer5Settings();
        submitAnalyticsTask(task);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public boolean isShowCoverageFootprints() {
        synchronized (stateLock) {
            return showCoverageFootprints;
        }
    }

    public void setShowCoverageFootprints(boolean show) {
        synchronized (stateLock) {
            if (this.showCoverageFootprints == show) {
                return;
            }
            this.showCoverageFootprints = show;
        }
        persistLayer5Settings();
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public boolean isShowRimsStations() {
        synchronized (stateLock) {
            return showRimsStations;
        }
    }

    public void setShowRimsStations(boolean show) {
        synchronized (stateLock) {
            if (this.showRimsStations == show) {
                return;
            }
            this.showRimsStations = show;
        }
        persistLayer5Settings();
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public boolean isShowIgpGrid() {
        synchronized (stateLock) {
            return showIgpGrid;
        }
    }

    public void setShowIgpGrid(boolean show) {
        synchronized (stateLock) {
            if (this.showIgpGrid == show) {
                return;
            }
            this.showIgpGrid = show;
        }
        persistLayer5Settings();
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public double getOverlayOpacity() {
        synchronized (stateLock) {
            return overlayOpacity;
        }
    }

    public void setOverlayOpacity(double opacity) {
        double clamped = clampOpacity(opacity);
        synchronized (stateLock) {
            if (Double.compare(this.overlayOpacity, clamped) == 0) {
                return;
            }
            this.overlayOpacity = clamped;
        }
        persistLayer5Settings();
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public double getElevationMaskDeg() {
        synchronized (stateLock) {
            return elevationMaskDeg;
        }
    }

    public void setElevationMaskDeg(double maskDeg) {
        double clamped = clampElevMask(maskDeg);
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (Double.compare(this.elevationMaskDeg, clamped) == 0) {
                return;
            }
            this.elevationMaskDeg = clamped;
            task = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(task);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public boolean isUseIllustrativeSky() {
        synchronized (stateLock) {
            return useIllustrativeSky;
        }
    }

    public void setUseIllustrativeSky(boolean useIllustrativeSky) {
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (this.useIllustrativeSky == useIllustrativeSky) {
                return;
            }
            this.useIllustrativeSky = useIllustrativeSky;
            task = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(task);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    // ---- Simulation Clock ----

    public long getActiveEpochMillis() {
        DerivedState state = this.derivedState;
        if (state != null) {
            return state.activeEpochMillis();
        }
        synchronized (stateLock) {
            return activeEpochMillis;
        }
    }

    public void updateSimEpochMillis(long simEpochMillis, boolean realTimeMode) {
        boolean rebuilt = false;
        AnalyticsTaskSpec analyticsTask = null;
        synchronized (stateLock) {
            this.lastSimEpochMillis = simEpochMillis;
            this.lastRealTimeMode = realTimeMode;
            this.activeEpochMillis = simEpochMillis;
            if (this.integrityMode == SbasIntegrityMode.TRAINING_SCENARIO && this.activeTrainingId != null) {
                ensureTrainingBundleDayLocked(simEpochMillis);
            }
            if (lastRebuiltEpochMillis == Long.MIN_VALUE
                    || Math.abs(simEpochMillis - lastRebuiltEpochMillis) >= SIM_TICK_REBUILD_THRESHOLD_MILLIS) {
                analyticsTask = rebuildDerivedStateLocked();
                rebuilt = true;
            }
        }
        if (analyticsTask != null) {
            submitAnalyticsTask(analyticsTask);
        }
        if (rebuilt) {
            dispatchCallbacks(SbasListener::onSbasDataChanged);
        }
    }

    // ---- Local EMS / NMEA Import & Training Scenarios ----

    public void loadEmsFile(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        final long gen = fileLoadGeneration.incrementAndGet();
        byte[] raw = Files.readAllBytes(file);
        if (shutdown || gen != fileLoadGeneration.get()) {
            return;
        }
        String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
        loadEmsBytesInternal(raw, fileName, "Local EMS: " + fileName, gen);
    }

    public void loadEmsFileAsync(Path file) {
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
                    byte[] raw = Files.readAllBytes(file);
                    if (shutdown || gen != fileLoadGeneration.get()) {
                        return;
                    }
                    String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
                    loadEmsBytesInternal(raw, fileName, "Local EMS: " + fileName, gen);
                } catch (IOException | RuntimeException e) {
                    if (!shutdown && gen == fileLoadGeneration.get()) {
                        updateStatus("EMS import failed: " + nonBlankError(e), true);
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    public void loadEmsBytes(byte[] rawBytes, String fileName, String sourceName) throws IOException {
        Objects.requireNonNull(rawBytes, "rawBytes");
        final long gen = fileLoadGeneration.incrementAndGet();
        String safeFile = (fileName != null && !fileName.isBlank()) ? fileName.trim() : "import.ems";
        String safeSource = (sourceName != null && !sourceName.isBlank())
                ? sourceName.trim()
                : ("Local EMS: " + safeFile);
        loadEmsBytesInternal(rawBytes, safeFile, safeSource, gen);
    }

    private void loadEmsBytesInternal(
            byte[] rawBytes, String fileName, String sourceName, long expectedGen) throws IOException {
        List<SbasCorrectionSnapshot> snapshots = SbasEmsParser.parse(rawBytes, fileName, sourceName);
        if (shutdown || expectedGen != fileLoadGeneration.get()) {
            return;
        }
        Map<Integer, SbasCorrectionSnapshot> byPrn = new TreeMap<>();
        int validTotal = 0;
        for (SbasCorrectionSnapshot snap : snapshots) {
            byPrn.put(snap.sbasPrn(), snap);
            validTotal += snap.crcValidFrames();
        }
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (shutdown || expectedGen != fileLoadGeneration.get()) {
                return;
            }
            this.activeTrainingId = null;
            this.activeTrainingBundle = null;
            this.hasPreTrainingSystem = false;
            this.localEmsSnapshots = Map.copyOf(byPrn);
            this.localEmsSourceLabel = sourceName;
            this.integrityMode = SbasIntegrityMode.EMS_DECODED;
            if (this.selectedSystem != null) {
                boolean hasMatchingSystem = byPrn.values().stream()
                        .anyMatch(s -> s.system() == this.selectedSystem);
                if (!hasMatchingSystem) {
                    byPrn.values().stream()
                            .map(SbasCorrectionSnapshot::system)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .ifPresent(sys -> this.selectedSystem = sys);
                }
            }
            invalidateOrbitCacheLocked();
            task = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(task);
        updateStatus("Decoded EMS: " + fileName + " (" + validTotal + " valid frames)", false);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public void loadNmeaLogFile(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        final long gen = fileLoadGeneration.incrementAndGet();
        byte[] raw = Files.readAllBytes(file);
        if (shutdown || gen != fileLoadGeneration.get()) {
            return;
        }
        String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
        loadNmeaBytesInternal(raw, fileName, "Local NMEA: " + fileName, gen);
    }

    public void loadNmeaLogFileAsync(Path file) {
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
                    byte[] raw = Files.readAllBytes(file);
                    if (shutdown || gen != fileLoadGeneration.get()) {
                        return;
                    }
                    String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
                    loadNmeaBytesInternal(raw, fileName, "Local NMEA: " + fileName, gen);
                } catch (IOException | RuntimeException e) {
                    if (!shutdown && gen == fileLoadGeneration.get()) {
                        updateStatus("NMEA log import failed: " + nonBlankError(e), true);
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    public void loadNmeaBytes(byte[] rawBytes, String fileName, String sourceName) throws IOException {
        Objects.requireNonNull(rawBytes, "rawBytes");
        final long gen = fileLoadGeneration.incrementAndGet();
        String safeFile = (fileName != null && !fileName.isBlank()) ? fileName.trim() : "receiver.nmea";
        String safeSource = (sourceName != null && !sourceName.isBlank())
                ? sourceName.trim()
                : ("Local NMEA: " + safeFile);
        loadNmeaBytesInternal(rawBytes, safeFile, safeSource, gen);
    }

    private void loadNmeaBytesInternal(
            byte[] rawBytes, String fileName, String sourceName, long expectedGen) throws IOException {
        NmeaIntegrityLog parsed = NmeaReceiverIntegrityParser.parse(rawBytes, sourceName);
        if (shutdown || expectedGen != fileLoadGeneration.get()) {
            return;
        }
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (shutdown || expectedGen != fileLoadGeneration.get()) {
                return;
            }
            this.activeTrainingId = null;
            this.activeTrainingBundle = null;
            this.hasPreTrainingSystem = false;
            this.activeNmeaLog = parsed;
            this.integrityMode = SbasIntegrityMode.NMEA_RECEIVER;
            invalidateOrbitCacheLocked();
            task = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(task);
        updateStatus("Loaded NMEA log: " + fileName + " (" + parsed.validSentences() + " sentences)", false);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public void activateTrainingScenario(SbasTrainingScenarios.ScenarioId id) {
        if (id == null) {
            clearTrainingScenario();
            return;
        }
        long anchorMillis;
        synchronized (stateLock) {
            anchorMillis = this.activeEpochMillis;
        }
        SbasTrainingScenarios.TrainingScenarioBundle bundle;
        try {
            bundle = SbasTrainingScenarios.loadScenario(id, anchorMillis);
        } catch (IOException e) {
            updateStatus("Failed to load training scenario: " + nonBlankError(e), true);
            return;
        }

        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (this.integrityMode != SbasIntegrityMode.TRAINING_SCENARIO) {
                this.preTrainingIntegrityMode = this.integrityMode;
                this.preTrainingSystem = this.selectedSystem;
                this.hasPreTrainingSystem = true;
            }
            this.activeTrainingId = id;
            this.activeTrainingBundle = bundle;
            this.integrityMode = SbasIntegrityMode.TRAINING_SCENARIO;
            if (bundle.system() != null) {
                this.selectedSystem = bundle.system();
            }
            invalidateOrbitCacheLocked();
            task = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(task);
        updateStatus("Loaded offline scenario: " + bundle.title(), false);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    public void clearTrainingScenario() {
        AnalyticsTaskSpec task;
        synchronized (stateLock) {
            if (this.integrityMode != SbasIntegrityMode.TRAINING_SCENARIO && this.activeTrainingBundle == null) {
                return;
            }
            this.activeTrainingId = null;
            this.activeTrainingBundle = null;
            this.integrityMode = (this.preTrainingIntegrityMode != null
                    && this.preTrainingIntegrityMode != SbasIntegrityMode.TRAINING_SCENARIO)
                    ? this.preTrainingIntegrityMode
                    : SbasIntegrityMode.NOMINAL_SDD;
            if (this.hasPreTrainingSystem) {
                this.selectedSystem = this.preTrainingSystem;
                this.hasPreTrainingSystem = false;
            }
            invalidateOrbitCacheLocked();
            task = rebuildDerivedStateLocked();
        }
        submitAnalyticsTask(task);
        updateStatus("Training scenario cleared", false);
        dispatchCallbacks(SbasListener::onSbasDataChanged);
    }

    // ---- Atomic Derived State Getters ----

    public List<SbasGeoSatellite> getGeoSatellites() {
        DerivedState state = this.derivedState;
        return state != null ? state.geoSatellites() : List.of();
    }

    public List<SbasGeoSatellite> getGeoSatellites(SbasSystem system) {
        List<SbasGeoSatellite> all = getGeoSatellites();
        if (system == null) {
            return all;
        }
        return all.stream().filter(g -> g.system() == system).toList();
    }

    public List<SbasCoverageRegion> getCoverageRegions() {
        return catalogSeed.getCoverageRegions(getSelectedSystem());
    }

    public List<SbasCoverageRegion> getCoverageRegions(SbasSystem system) {
        return catalogSeed.getCoverageRegions(system);
    }

    public List<SbasCoverageRegion> getAllCoverageRegions() {
        return catalogSeed.getCoverageRegions();
    }

    public List<SbasRimsStation> getRimsStations() {
        return catalogSeed.getRimsStations(getSelectedSystem());
    }

    public List<SbasRimsStation> getRimsStations(SbasSystem system) {
        return catalogSeed.getRimsStations(system);
    }

    public List<SbasRimsStation> getAllRimsStations() {
        return catalogSeed.getRimsStations();
    }

    public List<SbasServiceNotice> getActiveNotices() {
        DerivedState state = this.derivedState;
        return state != null ? state.activeNotices() : List.of();
    }

    public List<SbasServiceNotice> getActiveNotices(SbasSystem system) {
        List<SbasServiceNotice> all = getActiveNotices();
        if (system == null) {
            return all;
        }
        return all.stream().filter(n -> n.system() == system).toList();
    }

    public SbasCorrectionSnapshot getActiveCorrections() {
        DerivedState state = this.derivedState;
        return state != null ? state.activeCorrections() : null;
    }

    public Map<Integer, SbasCorrectionSnapshot> getActiveCorrectionSnapshotsByPrn() {
        DerivedState state = this.derivedState;
        return state != null ? state.correctionSnapshotsByPrn() : Map.of();
    }

    public NmeaIntegrityLog getActiveNmeaLog() {
        DerivedState state = this.derivedState;
        return state != null ? state.activeNmeaLog() : null;
    }

    public SbasProtectionLevelSolution getCurrentProtectionSolution() {
        DerivedState state = this.derivedState;
        return state != null ? state.protectionSolution() : null;
    }

    public List<SbasTimelineSample> get24hTimeline() {
        DerivedState state = this.derivedState;
        return state != null ? state.timeline24h() : List.of();
    }

    public SbasAvailabilityGrid getAvailabilityGrid() {
        DerivedState state = this.derivedState;
        return state != null ? state.availabilityGrid() : null;
    }

    public SbasProvenance getCurrentProvenance() {
        DerivedState state = this.derivedState;
        return state != null ? state.provenance() : SbasProvenance.offline();
    }

    public List<SatelliteSkyPoint> getFallbackSkyPoints() {
        SbasTrainingScenarios.TrainingScenarioBundle bundle;
        synchronized (stateLock) {
            bundle = this.integrityMode == SbasIntegrityMode.TRAINING_SCENARIO ? this.activeTrainingBundle : null;
        }
        return bundle != null ? adaptFallbackSkyPoints(bundle.fallbackSkyPoints()) : List.of();
    }

    public SbasTrainingScenarios.ScenarioId getActiveTrainingScenarioId() {
        synchronized (stateLock) {
            return this.integrityMode == SbasIntegrityMode.TRAINING_SCENARIO ? this.activeTrainingId : null;
        }
    }

    public SbasTrainingScenarios.TrainingScenarioBundle getActiveTrainingBundle() {
        synchronized (stateLock) {
            return this.integrityMode == SbasIntegrityMode.TRAINING_SCENARIO ? this.activeTrainingBundle : null;
        }
    }

    public GnssObserverPosition getActiveObserver() {
        DerivedState state = this.derivedState;
        if (state != null && state.observer() != null) {
            return state.observer();
        }
        return geometryService.getObserver();
    }

    public SbasCatalogSeed getCatalogSeed() {
        return catalogSeed;
    }

    public GnssGeometryService getGeometryService() {
        return geometryService;
    }

    public GnssIonosphereService getIonosphereService() {
        return ionosphereService;
    }

    // ---- Sync Status Getters ----

    public boolean isRefreshing() {
        return refreshing.get();
    }

    public long getLastSuccessfulSyncMillis() {
        return lastSuccessfulSyncMillis;
    }

    public String getLastStatusMessage() {
        return lastStatusMessage;
    }

    public String getLastSyncStatusMessage() {
        return lastStatusMessage;
    }

    public boolean isLastStatusWarning() {
        return lastStatusWarning;
    }

    public List<String> getLastSyncWarnings() {
        return lastSyncWarnings;
    }

    /**
     * Synchronously computes and publishes the 24-hour timeline and availability grid for the
     * current derived state. Intended for deterministic integration/unit tests.
     */
    public void computeTimelineAndGridBlockingForTest() {
        AnalyticsTaskSpec spec;
        synchronized (stateLock) {
            spec = rebuildDerivedStateLocked();
            if (spec == null) {
                spec = createAnalyticsSpecLocked(
                        analyticsGeneration.incrementAndGet(), this.currentAnalyticsKeyFromStateLocked());
            }
        }
        executeAnalyticsTask(spec, false);
    }

    // ---- Internal Atomic State Builder ----

    private AnalyticsKey currentAnalyticsKeyFromStateLocked() {
        DerivedState st = this.derivedState;
        long epoch = st != null ? st.activeEpochMillis() : this.activeEpochMillis;
        long bucket = Math.floorDiv(epoch, ANALYTICS_RECOMPUTE_THRESHOLD_MILLIS);
        GnssObserverPosition obs = st != null ? st.observer() : geometryService.getObserver();
        SbasCorrectionSnapshot corr = st != null ? st.activeCorrections() : null;
        DisturbanceLevel storm = resolveStormLevelForModeLocked();
        return new AnalyticsKey(
                bucket,
                this.selectedSystem,
                this.alertLimitProfile,
                this.integrityMode,
                obs,
                corr,
                storm,
                this.elevationMaskDeg,
                this.useIllustrativeSky,
                geometryVersion.get(),
                this.integrityMode == SbasIntegrityMode.TRAINING_SCENARIO ? this.activeTrainingId : null);
    }

    private AnalyticsTaskSpec rebuildDerivedStateLocked() {
        long epochMillis = this.activeEpochMillis;
        SbasIntegrityMode mode = this.integrityMode;
        SbasSystem system = this.selectedSystem;
        SbasAlertLimitProfile profile = this.alertLimitProfile;

        boolean training = (mode == SbasIntegrityMode.TRAINING_SCENARIO && activeTrainingBundle != null);
        if (mode == SbasIntegrityMode.TRAINING_SCENARIO && activeTrainingBundle == null) {
            mode = SbasIntegrityMode.NOMINAL_SDD;
            this.integrityMode = mode;
        }

        GnssObserverPosition observer = training
                ? activeTrainingBundle.observer()
                : geometryService.getObserver();

        Map<Integer, SbasCorrectionSnapshot> modeSnapshots;
        boolean localEmsActive = false;
        if (training) {
            modeSnapshots = activeTrainingBundle.snapshotsByPrn();
        } else if (mode == SbasIntegrityMode.EMS_DECODED) {
            if (!localEmsSnapshots.isEmpty()) {
                modeSnapshots = localEmsSnapshots;
                localEmsActive = true;
            } else {
                modeSnapshots = liveEmsSnapshots;
            }
        } else {
            modeSnapshots = Map.of();
        }

        SbasCorrectionSnapshot activeCorrections = selectActiveSnapshot(modeSnapshots, system);
        NmeaIntegrityLog nmeaLog = (mode == SbasIntegrityMode.NMEA_RECEIVER) ? activeNmeaLog : null;

        List<SbasGeoSatellite> geos = buildGeoSatellitesLocked(
                epochMillis, observer, modeSnapshots, training, localEmsActive);

        List<SbasServiceNotice> notices;
        if (training) {
            notices = activeTrainingBundle.notices();
        } else if (localEmsActive || mode == SbasIntegrityMode.NMEA_RECEIVER) {
            notices = List.of();
        } else if (liveNotices != null) {
            notices = liveNotices;
        } else if (cachedNotices != null) {
            notices = cachedNotices;
        } else {
            notices = catalogSeed.getSeedNotices();
        }

        DisturbanceLevel stormLevel = (mode == SbasIntegrityMode.NOMINAL_SDD)
                ? resolveStormLevelForModeLocked()
                : DisturbanceLevel.QUIET;

        SkyResolution sky = resolveObserverSkyLocked(mode, training, observer, epochMillis);

        SbasProtectionLevelSolution solution;
        if (mode == SbasIntegrityMode.NMEA_RECEIVER) {
            solution = buildNmeaProtectionSolution(epochMillis, observer, system, profile, nmeaLog);
        } else {
            boolean allowIllustrative = (mode != SbasIntegrityMode.TRAINING_SCENARIO)
                    ? this.useIllustrativeSky
                    : sky.skyPoints().isEmpty();
            solution = SbasProtectionLevelCalculator.computePointSolution(
                    epochMillis,
                    observer,
                    system,
                    profile,
                    mode,
                    activeCorrections,
                    sky.skyPoints(),
                    catalogSeed,
                    stormLevel,
                    this.elevationMaskDeg,
                    allowIllustrative);
        }

        SbasProvenance provenance = buildProvenanceLocked(
                epochMillis,
                mode,
                training,
                localEmsActive,
                modeSnapshots,
                nmeaLog,
                sky.sourceLabel(),
                solution,
                stormLevel);

        AnalyticsKey nextKey = new AnalyticsKey(
                Math.floorDiv(epochMillis, ANALYTICS_RECOMPUTE_THRESHOLD_MILLIS),
                system,
                profile,
                mode,
                observer,
                activeCorrections,
                stormLevel,
                this.elevationMaskDeg,
                this.useIllustrativeSky,
                geometryVersion.get(),
                training ? activeTrainingId : null);

        List<SbasTimelineSample> timeline = List.of();
        SbasAvailabilityGrid grid = null;
        AnalyticsTaskSpec taskToSchedule = null;
        if (Objects.equals(nextKey, this.completedAnalyticsKey)) {
            timeline = this.cachedTimeline24h;
            grid = this.cachedAvailabilityGrid;
        } else {
            // Preserve existing timeline/grid only when merely moving along the same mode/system/corrections
            // within the same analytics configuration; on mode/system/corrections/training switches, clear
            // immediately so stale analytics from another mode never leak.
            boolean compatiblePrevious = this.completedAnalyticsKey != null
                    && this.completedAnalyticsKey.mode() == nextKey.mode()
                    && this.completedAnalyticsKey.selectedSystem() == nextKey.selectedSystem()
                    && Objects.equals(this.completedAnalyticsKey.corrections(), nextKey.corrections())
                    && Objects.equals(this.completedAnalyticsKey.trainingScenarioId(), nextKey.trainingScenarioId())
                    && Objects.equals(this.completedAnalyticsKey.observer(), nextKey.observer())
                    && this.completedAnalyticsKey.stormLevel() == nextKey.stormLevel();
            if (compatiblePrevious) {
                timeline = this.cachedTimeline24h;
                grid = this.cachedAvailabilityGrid;
            } else {
                this.cachedTimeline24h = List.of();
                this.cachedAvailabilityGrid = null;
            }
            if (!Objects.equals(nextKey, this.pendingAnalyticsKey)) {
                this.pendingAnalyticsKey = nextKey;
                long gen = analyticsGeneration.incrementAndGet();
                taskToSchedule = new AnalyticsTaskSpec(
                        gen,
                        nextKey,
                        epochMillis,
                        observer,
                        system,
                        profile,
                        mode,
                        activeCorrections,
                        stormLevel,
                        this.elevationMaskDeg,
                        training || this.useIllustrativeSky,
                        training && activeTrainingBundle != null
                                ? adaptFallbackSkyPoints(activeTrainingBundle.fallbackSkyPoints())
                                : List.of());
            }
        }

        this.lastRebuiltEpochMillis = epochMillis;
        this.derivedState = new DerivedState(
                epochMillis,
                observer,
                List.copyOf(geos),
                List.copyOf(notices),
                Map.copyOf(modeSnapshots),
                activeCorrections,
                nmeaLog,
                solution,
                timeline,
                grid,
                provenance);
        return taskToSchedule;
    }

    private AnalyticsTaskSpec createAnalyticsSpecLocked(long gen, AnalyticsKey key) {
        boolean training = (key.mode() == SbasIntegrityMode.TRAINING_SCENARIO && activeTrainingBundle != null);
        return new AnalyticsTaskSpec(
                gen,
                key,
                this.activeEpochMillis,
                key.observer(),
                key.selectedSystem(),
                key.profile(),
                key.mode(),
                key.corrections(),
                key.stormLevel(),
                key.elevMaskDeg(),
                training || key.useIllustrativeSky(),
                training && activeTrainingBundle != null
                        ? adaptFallbackSkyPoints(activeTrainingBundle.fallbackSkyPoints())
                        : List.of());
    }

    private List<SbasGeoSatellite> buildGeoSatellitesLocked(
            long epochMillis,
            GnssObserverPosition observer,
            Map<Integer, SbasCorrectionSnapshot> modeSnapshots,
            boolean training,
            boolean localEmsActive) {
        Map<Integer, SbasDataClient.TleEntry> tles = resolveActiveTlesLocked(training);
        String defaultOrbitLabel = resolveGeoOrbitSourceLabelLocked(training);

        Map<Integer, GeoOperatorUpdate> opUpdates = (!training && !localEmsActive)
                ? (!liveOperatorUpdates.isEmpty() ? liveOperatorUpdates : cachedOperatorUpdates)
                : Map.of();

        Set<Integer> prns = new TreeSet<>(seedGeosByPrn.keySet());
        prns.addAll(tles.keySet());
        prns.addAll(modeSnapshots.keySet());
        prns.addAll(opUpdates.keySet());

        List<SbasGeoSatellite> out = new ArrayList<>(prns.size());
        for (int prn : prns) {
            Optional<SbasSystem> sysOpt = SbasSystem.fromPrn(prn);
            SbasGeoSatellite seed = seedGeosByPrn.get(prn);
            SbasSystem sys = seed != null && seed.system() != null
                    ? seed.system()
                    : sysOpt.orElse(null);
            if (sys == null) {
                continue;
            }

            SbasDataClient.TleEntry tleEntry = tles.get(prn);
            String name = tleEntry != null && !tleEntry.name().isBlank()
                    ? tleEntry.name()
                    : (seed != null && !seed.name().isBlank() ? seed.name() : (sys.displayName() + " PRN " + prn));
            String noradId = tleEntry != null && !tleEntry.noradId().isBlank()
                    ? tleEntry.noradId()
                    : (seed != null ? seed.noradId() : "");
            String tleLabel = tleEntry != null && !tleEntry.sourceLabel().isBlank()
                    ? tleEntry.sourceLabel()
                    : (seed != null && !seed.tleSourceLabel().isBlank() ? seed.tleSourceLabel() : defaultOrbitLabel);

            double latDeg = seed != null ? seed.geodeticLatDeg() : 0.0;
            double lonDeg = seed != null ? seed.geodeticLonDeg() : 0.0;
            double altMeters = seed != null ? seed.altMeters() : DEFAULT_GEO_ALT_METERS;
            double subLonDeg = seed != null ? seed.subSatelliteLonDeg() : lonDeg;

            if (tleEntry != null && tleEntry.tle() != null) {
                Optional<GnssOrbitPropagator.GeodeticPosition> propagated =
                        GnssOrbitPropagator.propagateGeodetic(tleEntry.tle(), epochMillis);
                if (propagated.isPresent()) {
                    GnssOrbitPropagator.GeodeticPosition gp = propagated.get();
                    latDeg = gp.latDeg();
                    lonDeg = gp.lonDeg();
                    altMeters = gp.altMeters();
                    subLonDeg = gp.lonDeg();
                }
            }

            double azDeg = Double.NaN;
            double elDeg = Double.NaN;
            boolean visible = false;
            if (observer != null && Double.isFinite(latDeg) && Double.isFinite(lonDeg) && Double.isFinite(altMeters)) {
                double[] satEcef = GnssDopCalculator.geodeticToEcef(latDeg, lonDeg, altMeters);
                double[] azEl = GnssDopCalculator.computeAzEl(
                        observer.latDeg(), observer.lonDeg(), observer.altMeters(),
                        satEcef[0], satEcef[1], satEcef[2]);
                azDeg = azEl[0];
                elDeg = azEl[1];
                visible = Double.isFinite(elDeg) && elDeg >= SbasProtectionLevelCalculator.DEFAULT_ELEVATION_MASK_DEG;
            }

            boolean mt0 = seed != null && seed.mt0TestMode();
            SbasGeoStatus status = seed != null ? seed.status() : SbasGeoStatus.UNKNOWN;
            String statusDetail = seed != null ? seed.statusDetail() : "";

            if (!training && !localEmsActive) {
                GeoOperatorUpdate update = opUpdates.get(prn);
                if (update != null) {
                    status = update.status();
                    mt0 = status == SbasGeoStatus.TEST_DO_NOT_USE;
                    statusDetail = !update.statusDetail().isBlank() ? update.statusDetail() : status.displayName();
                }
            }

            SbasCorrectionSnapshot snap = modeSnapshots.get(prn);
            if (snap != null) {
                if (snap.mt0TestMode()) {
                    mt0 = true;
                    status = SbasGeoStatus.TEST_DO_NOT_USE;
                    statusDetail = training ? "MT 0 Test / Do Not Use (Training)" : "MT 0 Test / Do Not Use (EMS)";
                } else if (training || localEmsActive) {
                    mt0 = false;
                    status = SbasGeoStatus.OPERATIONAL;
                    statusDetail = training ? "Operational (Training EMS)" : "Operational (Local EMS)";
                }
            }

            out.add(new SbasGeoSatellite(
                    prn,
                    sys,
                    name,
                    noradId,
                    subLonDeg,
                    latDeg,
                    lonDeg,
                    altMeters,
                    azDeg,
                    elDeg,
                    visible,
                    mt0,
                    status,
                    statusDetail,
                    tleLabel));
        }
        return out;
    }

    private SkyResolution resolveObserverSkyLocked(
            SbasIntegrityMode mode,
            boolean training,
            GnssObserverPosition observer,
            long epochMillis) {
        if (mode == SbasIntegrityMode.NMEA_RECEIVER) {
            if (activeNmeaLog != null) {
                int svs = activeNmeaLog.numSatellitesUsed() > 0
                        ? activeNmeaLog.numSatellitesUsed()
                        : activeNmeaLog.usedPrns().size();
                return new SkyResolution(List.of(), "NMEA Receiver (" + svs + " SVs)");
            }
            return new SkyResolution(List.of(), "None");
        }
        if (observer == null) {
            return new SkyResolution(List.of(), "None");
        }

        double currentElevMask = geometryService.getElevationMaskDeg();
        boolean currentIncludeNonOp = geometryService.isIncludeNonOperational();
        boolean needOrbitRefresh = lastOrbitQueryEpochMillis == Long.MIN_VALUE
                || Math.abs(epochMillis - lastOrbitQueryEpochMillis) >= ORBIT_RECOMPUTE_THRESHOLD_MILLIS
                || !Objects.equals(observer, lastOrbitQueryObserver)
                || lastOrbitQueryIncludeNonOp != currentIncludeNonOp
                || Double.compare(lastOrbitQueryElevMask, currentElevMask) != 0;

        List<SatelliteSkyPoint> layer2Sky;
        String layer2Label;
        if (!needOrbitRefresh) {
            layer2Sky = lastLayer2SkyPoints;
            layer2Label = lastLayer2SkyLabel;
        } else {
            GnssDopSolution sol = geometryService.computePointSolutionForObserver(observer, epochMillis);
            if (sol != null && !sol.skyPoints().isEmpty()) {
                layer2Sky = sol.skyPoints();
                String badge = sol.orbitSource() != null
                        ? sol.orbitSource().getBadgeText()
                        : GnssOrbitSource.TLE_FALLBACK.getDisplayLabel();
                layer2Label = "Layer 2 (" + badge + ")";
            } else {
                layer2Sky = List.of();
                layer2Label = "No ephemeris at epoch";
            }
            lastOrbitQueryEpochMillis = epochMillis;
            lastOrbitQueryObserver = observer;
            lastOrbitQueryIncludeNonOp = currentIncludeNonOp;
            lastOrbitQueryElevMask = currentElevMask;
            lastLayer2SkyPoints = layer2Sky;
            lastLayer2SkyLabel = layer2Label;
        }

        if (!layer2Sky.isEmpty()) {
            return new SkyResolution(layer2Sky, layer2Label);
        }
        if (training && activeTrainingBundle != null && !activeTrainingBundle.fallbackSkyPoints().isEmpty()) {
            return new SkyResolution(
                    adaptFallbackSkyPoints(activeTrainingBundle.fallbackSkyPoints()),
                    "Synthetic training sky");
        }
        if (!training && this.useIllustrativeSky) {
            return new SkyResolution(List.of(), "Illustrative GPS sky");
        }
        return new SkyResolution(List.of(), layer2Label);
    }

    private SbasProtectionLevelSolution buildNmeaProtectionSolution(
            long epochMillis,
            GnssObserverPosition fallbackObserver,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            NmeaIntegrityLog log) {
        SbasAlertLimitProfile effectiveProfile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        if (log == null) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, fallbackObserver, system, effectiveProfile, SbasIntegrityMode.NMEA_RECEIVER,
                    "No NMEA receiver log loaded", 0, 0, false, "NMEA", List.of());
        }

        GnssObserverPosition nmeaObs = (Double.isFinite(log.latDeg()) && Double.isFinite(log.lonDeg()))
                ? new GnssObserverPosition(
                        "NMEA Receiver",
                        log.latDeg(),
                        log.lonDeg(),
                        Double.isFinite(log.altMeters()) ? log.altMeters() : 0.0)
                : fallbackObserver;

        String tier = log.isSbasFixActive()
                ? "NMEA SBAS Fix (Q=2)"
                : ("NMEA Fix (Q=" + log.fixQuality() + ")");
        int validSvs = log.numSatellitesUsed() > 0 ? log.numSatellitesUsed() : log.usedPrns().size();
        int totalSvs = Math.max(validSvs, log.usedPrns().size());

        boolean hasHoriz = Double.isFinite(log.estimatedHplMeters());
        if (!hasHoriz) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, nmeaObs, system, effectiveProfile, SbasIntegrityMode.NMEA_RECEIVER,
                    "NMEA log lacks GST/GBS error bounds", validSvs, totalSvs, false, tier, List.of());
        }

        double lpvHpl = log.estimatedHplMeters();
        double lpvVpl = log.estimatedVplMeters();
        double hplForProfile = nmeaHplForProfile(log, effectiveProfile);
        double vplForProfile = Double.isNaN(effectiveProfile.kv()) ? Double.NaN : lpvVpl;

        EnumMap<SbasAlertLimitProfile, Boolean> perProfile = new EnumMap<>(SbasAlertLimitProfile.class);
        for (SbasAlertLimitProfile p : SbasAlertLimitProfile.values()) {
            double pHpl = nmeaHplForProfile(log, p);
            double pVpl = Double.isNaN(p.kv()) ? Double.NaN : lpvVpl;
            perProfile.put(p, p.isSatisfiedBy(pHpl, pVpl));
        }

        return new SbasProtectionLevelSolution(
                epochMillis,
                nmeaObs,
                system,
                effectiveProfile,
                SbasIntegrityMode.NMEA_RECEIVER,
                true,
                "",
                hplForProfile,
                vplForProfile,
                lpvHpl,
                lpvVpl,
                validSvs,
                totalSvs,
                false,
                tier,
                perProfile,
                List.of());
    }

    private static double nmeaHplForProfile(NmeaIntegrityLog log, SbasAlertLimitProfile profile) {
        if (Double.isFinite(log.sigmaHorizMeters())) {
            return profile.kh() * log.sigmaHorizMeters();
        }
        return log.estimatedHplMeters();
    }

    private SbasProvenance buildProvenanceLocked(
            long epochMillis,
            SbasIntegrityMode mode,
            boolean training,
            boolean localEmsActive,
            Map<Integer, SbasCorrectionSnapshot> modeSnapshots,
            NmeaIntegrityLog nmeaLog,
            String skySourceLabel,
            SbasProtectionLevelSolution solution,
            DisturbanceLevel stormLevel) {
        String geoLabel = resolveGeoOrbitSourceLabelLocked(training);

        if (training && activeTrainingBundle != null) {
            int[] crcCounts = sumCrcFrames(modeSnapshots);
            return new SbasProvenance(
                    geoLabel,
                    activeTrainingBundle.title(),
                    "Training Scenario (DO-229)",
                    activeTrainingBundle.title(),
                    skySourceLabel,
                    "None",
                    epochMillis,
                    false,
                    true,
                    crcCounts[0],
                    crcCounts[1]);
        }

        if (mode == SbasIntegrityMode.NMEA_RECEIVER) {
            String corrLabel = (nmeaLog != null && !nmeaLog.sourceName().isBlank())
                    ? nmeaLog.sourceName() : "None";
            return new SbasProvenance(
                    geoLabel,
                    "NMEA Receiver Log",
                    SbasIntegrityMode.NMEA_RECEIVER.displayName(),
                    corrLabel,
                    skySourceLabel,
                    "None",
                    epochMillis,
                    false,
                    false,
                    0,
                    0);
        }

        if (mode == SbasIntegrityMode.EMS_DECODED) {
            int[] crcCounts = sumCrcFrames(modeSnapshots);
            String opLabel = localEmsActive
                    ? "Local EMS File"
                    : (modeSnapshots.isEmpty() ? "None" : resolveOperatorStatusLabelLocked());
            String engineLabel = (localEmsActive || modeSnapshots.isEmpty())
                    ? SbasIntegrityMode.EMS_DECODED.displayName()
                    : "EMS Archive (DO-229)";
            String corrLabel;
            if (localEmsActive && !localEmsSourceLabel.isBlank()) {
                corrLabel = localEmsSourceLabel;
            } else if (!modeSnapshots.isEmpty()) {
                corrLabel = !liveEmsSourceLabel.isBlank() ? liveEmsSourceLabel : "Live EMS Archive";
            } else {
                corrLabel = "None (no EMS loaded)";
            }
            boolean isCached = !localEmsActive && !modeSnapshots.isEmpty()
                    && (isGeoFromCacheLocked() || isOperatorStatusFromCacheLocked());
            return new SbasProvenance(
                    geoLabel,
                    opLabel,
                    engineLabel,
                    corrLabel,
                    skySourceLabel,
                    "None",
                    epochMillis,
                    isCached,
                    false,
                    crcCounts[0],
                    crcCounts[1]);
        }

        // NOMINAL_SDD
        int stormSteps = SbasProtectionLevelCalculator.stormGiveiInflation(stormLevel);
        String ionoLabel = (stormSteps > 0 && solution != null && solution.stormCoupled())
                ? ("Layer 4 " + stormLevel.getDisplayName() + " (+" + stormSteps + " GIVEI)")
                : "None";
        String opLabel = resolveOperatorStatusLabelLocked();
        boolean isCached = isGeoFromCacheLocked() || isOperatorStatusFromCacheLocked();
        return new SbasProvenance(
                geoLabel,
                opLabel,
                SbasIntegrityMode.NOMINAL_SDD.displayName(),
                "None",
                skySourceLabel,
                ionoLabel,
                epochMillis,
                isCached,
                false,
                0,
                0);
    }

    private Map<Integer, SbasDataClient.TleEntry> resolveActiveTlesLocked(boolean training) {
        if (training) {
            return !bundledTles.isEmpty() ? bundledTles : Map.of();
        }
        if (!liveTles.isEmpty()) {
            return mergeFallbackTles(liveTles, bundledTles);
        }
        if (!cachedTles.isEmpty()) {
            return mergeFallbackTles(cachedTles, bundledTles);
        }
        return bundledTles;
    }

    private static Map<Integer, SbasDataClient.TleEntry> mergeFallbackTles(
            Map<Integer, SbasDataClient.TleEntry> primary,
            Map<Integer, SbasDataClient.TleEntry> fallback) {
        if (fallback == null || fallback.isEmpty()) {
            return primary;
        }
        Map<Integer, SbasDataClient.TleEntry> merged = new TreeMap<>(fallback);
        merged.putAll(primary);
        return merged;
    }

    private String resolveGeoOrbitSourceLabelLocked(boolean training) {
        if (training) {
            return !bundledTles.isEmpty() ? "Bundled SBAS TLE (sbas.txt)" : "Bundled Seed Catalog";
        }
        if (!liveTles.isEmpty()) {
            return !liveTleSourceLabel.isBlank() ? liveTleSourceLabel : "CelesTrak SBAS GEO TLEs";
        }
        if (!cachedTles.isEmpty()) {
            return "Cached SBAS TLEs";
        }
        if (!bundledTles.isEmpty()) {
            return "Bundled SBAS TLE (sbas.txt)";
        }
        return "Bundled Seed Catalog";
    }

    private boolean isGeoFromCacheLocked() {
        return liveTles.isEmpty() && !cachedTles.isEmpty();
    }

    private String resolveOperatorStatusLabelLocked() {
        if (!liveOperatorUpdates.isEmpty() || liveNotices != null) {
            if (!statusFromCache && !noticesFromCache) {
                return !liveStatusSourceLabel.isBlank() ? liveStatusSourceLabel : "Live EGNOS/WAAS Status";
            }
            if (!liveStatusSourceLabel.isBlank()) {
                return liveStatusSourceLabel + " + Cache";
            }
            return "Cached Operator Status";
        }
        if (!cachedOperatorUpdates.isEmpty() || cachedNotices != null) {
            return "Cached Operator Status";
        }
        return "Offline Seed";
    }

    private boolean isOperatorStatusFromCacheLocked() {
        if (!liveOperatorUpdates.isEmpty() || liveNotices != null) {
            return statusFromCache || noticesFromCache;
        }
        return !cachedOperatorUpdates.isEmpty() || cachedNotices != null;
    }

    private static SbasCorrectionSnapshot selectActiveSnapshot(
            Map<Integer, SbasCorrectionSnapshot> snapshots, SbasSystem system) {
        if (snapshots == null || snapshots.isEmpty()) {
            return null;
        }
        List<SbasCorrectionSnapshot> candidates = snapshots.values().stream()
                .filter(Objects::nonNull)
                .filter(s -> system == null || s.system() == system)
                .toList();
        if (candidates.isEmpty()) {
            candidates = List.copyOf(snapshots.values());
        }
        SbasCorrectionSnapshot best = null;
        for (SbasCorrectionSnapshot s : candidates) {
            if (best == null) {
                best = s;
                continue;
            }
            // Prefer operational (!mt0TestMode) snapshots over MT 0 test snapshots
            if (s.isOperational() != best.isOperational()) {
                if (s.isOperational()) {
                    best = s;
                }
                continue;
            }
            int sRichness = s.igpPoints().size() + s.fastCorrections().size();
            int bRichness = best.igpPoints().size() + best.fastCorrections().size();
            if (sRichness != bRichness) {
                if (sRichness > bRichness) {
                    best = s;
                }
                continue;
            }
            if (s.epochMillis() != best.epochMillis()) {
                if (s.epochMillis() > best.epochMillis()) {
                    best = s;
                }
                continue;
            }
            if (s.sbasPrn() < best.sbasPrn()) {
                best = s;
            }
        }
        return best;
    }

    private static int[] sumCrcFrames(Map<Integer, SbasCorrectionSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return new int[]{0, 0};
        }
        int valid = 0;
        int rejected = 0;
        for (SbasCorrectionSnapshot snap : snapshots.values()) {
            if (snap != null) {
                valid += Math.max(0, snap.crcValidFrames());
                rejected += Math.max(0, snap.crcRejectedFrames());
            }
        }
        return new int[]{valid, rejected};
    }

    private DisturbanceLevel resolveStormLevelForModeLocked() {
        if (ionosphereService == null) {
            return DisturbanceLevel.QUIET;
        }
        SpaceWeatherSnapshot sw = ionosphereService.getActiveSpaceWeather();
        return (sw != null && sw.globalLevel() != null) ? sw.globalLevel() : DisturbanceLevel.QUIET;
    }

    private void captureIonosphereState() {
        if (ionosphereService == null) {
            return;
        }
        SpaceWeatherSnapshot sw = ionosphereService.getActiveSpaceWeather();
        DisturbanceLevel level = (sw != null && sw.globalLevel() != null) ? sw.globalLevel() : DisturbanceLevel.QUIET;
        String summary = sw != null ? sw.sourceSummary() : "";
        synchronized (stateLock) {
            this.lastKnownStormLevel = level;
            this.lastKnownSpaceWeatherSummary = summary;
        }
    }

    private void onLayer4IonosphereChanged() {
        if (ionosphereService == null || shutdown) {
            return;
        }
        SpaceWeatherSnapshot sw = ionosphereService.getActiveSpaceWeather();
        DisturbanceLevel level = (sw != null && sw.globalLevel() != null) ? sw.globalLevel() : DisturbanceLevel.QUIET;
        String summary = sw != null ? sw.sourceSummary() : "";
        boolean changed;
        boolean nominalActive;
        synchronized (stateLock) {
            changed = level != this.lastKnownStormLevel || !Objects.equals(summary, this.lastKnownSpaceWeatherSummary);
            this.lastKnownStormLevel = level;
            this.lastKnownSpaceWeatherSummary = summary;
            nominalActive = this.integrityMode == SbasIntegrityMode.NOMINAL_SDD;
        }
        if (changed && nominalActive) {
            scheduleLayerRecompute();
        }
    }

    private void scheduleLayerRecompute() {
        if (shutdown) {
            return;
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            return;
        }
        final long gen = recomputeGeneration.incrementAndGet();
        try {
            pool.execute(() -> {
                if (shutdown || gen != recomputeGeneration.get()) {
                    return;
                }
                AnalyticsTaskSpec analyticsTask;
                synchronized (stateLock) {
                    if (shutdown || gen != recomputeGeneration.get()) {
                        return;
                    }
                    invalidateOrbitCacheLocked();
                    analyticsTask = rebuildDerivedStateLocked();
                }
                if (analyticsTask != null) {
                    executeAnalyticsTask(analyticsTask, false);
                }
                dispatchCallbacks(SbasListener::onSbasDataChanged);
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void submitAnalyticsTask(AnalyticsTaskSpec spec) {
        if (spec == null || shutdown) {
            return;
        }
        ExecutorService pool = ensureWorkerPool();
        if (pool == null) {
            return;
        }
        try {
            pool.execute(() -> executeAnalyticsTask(spec, true));
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void executeAnalyticsTask(AnalyticsTaskSpec spec, boolean notifyOnComplete) {
        if (spec == null || shutdown || spec.generation() != analyticsGeneration.get()) {
            return;
        }

        List<SbasTimelineSample> timeline;
        SbasAvailabilityGrid grid;
        if (spec.mode() == SbasIntegrityMode.NMEA_RECEIVER || spec.observer() == null) {
            timeline = List.of();
            grid = null;
        } else {
            GnssEphemerisProvider eph = geometryService.getEphemerisProvider();
            GnssEphemerisProvider.ResolvedEpochSnapshot snap =
                    eph.resolveSatellitesAtEpoch(spec.epochMillis(), awarenessService);
            List<GnssDopCalculator.CandidateSatellite> candidates =
                    snap != null && snap.candidates() != null ? snap.candidates() : List.of();

            boolean useTrainingSkyForTimeline = spec.mode() == SbasIntegrityMode.TRAINING_SCENARIO
                    && candidates.isEmpty()
                    && !spec.fallbackSkyPoints().isEmpty();

            timeline = SbasProtectionLevelCalculator.compute24hTimeline(
                    spec.epochMillis(),
                    spec.observer(),
                    spec.system(),
                    spec.profile(),
                    spec.mode(),
                    spec.corrections(),
                    epoch -> {
                        if (shutdown || spec.generation() != analyticsGeneration.get()) {
                            return List.of();
                        }
                        if (useTrainingSkyForTimeline) {
                            return spec.fallbackSkyPoints();
                        }
                        GnssDopSolution sol = geometryService.computePointSolutionForObserver(spec.observer(), epoch);
                        return sol != null ? sol.skyPoints() : List.of();
                    },
                    catalogSeed,
                    spec.stormLevel(),
                    spec.elevMaskDeg(),
                    spec.allowIllustrativeSky());

            if (shutdown || spec.generation() != analyticsGeneration.get()) {
                return;
            }

            grid = SbasProtectionLevelCalculator.computeAvailabilityGrid(
                    spec.epochMillis(),
                    spec.system(),
                    spec.profile(),
                    spec.mode(),
                    spec.corrections(),
                    candidates,
                    catalogSeed,
                    spec.stormLevel(),
                    spec.elevMaskDeg(),
                    spec.allowIllustrativeSky());
        }

        if (shutdown || spec.generation() != analyticsGeneration.get()) {
            return;
        }

        synchronized (stateLock) {
            if (shutdown || spec.generation() != analyticsGeneration.get()) {
                return;
            }
            this.cachedTimeline24h = timeline;
            this.cachedAvailabilityGrid = grid;
            this.completedAnalyticsKey = spec.key();
            DerivedState cur = this.derivedState;
            if (cur != null) {
                this.derivedState = new DerivedState(
                        cur.activeEpochMillis(),
                        cur.observer(),
                        cur.geoSatellites(),
                        cur.activeNotices(),
                        cur.correctionSnapshotsByPrn(),
                        cur.activeCorrections(),
                        cur.activeNmeaLog(),
                        cur.protectionSolution(),
                        timeline,
                        grid,
                        cur.provenance());
            }
        }
        if (notifyOnComplete) {
            dispatchCallbacks(SbasListener::onSbasDataChanged);
        }
    }

    // ---- Sync Result, Cache & TLE Parsing ----

    private void applySyncResultLocked(SbasDataClient.SbasSyncResult result) {
        if (!result.sbasTles().isEmpty()) {
            boolean cacheFallback = result.tleSourceLabel().startsWith("Cached");
            if (cacheFallback) {
                this.cachedTles = result.sbasTles();
                if (this.liveTles.isEmpty()) {
                    this.tlesFromCache = true;
                }
            } else {
                this.liveTles = result.sbasTles();
                this.liveTleSourceLabel = result.tleSourceLabel();
                this.tlesFromCache = false;
            }
        }

        boolean statusWarnedCache = result.warnings().stream()
                .anyMatch(w -> w != null && w.contains("preserving cached status"));
        boolean noticesWarnedCache = result.warnings().stream()
                .anyMatch(w -> w != null && w.contains("preserving cached notices"));

        if (!result.operatorUpdates().isEmpty()) {
            this.liveOperatorUpdates = result.operatorUpdates();
            this.statusFromCache = statusWarnedCache || result.statusSourceLabel().isBlank();
        }
        if (!result.statusSourceLabel().isBlank()) {
            this.liveStatusSourceLabel = result.statusSourceLabel();
        }

        boolean hasLiveNoticesUpdate = !result.notices().isEmpty()
                || (result.statusSourceLabel() != null && result.statusSourceLabel().toLowerCase(Locale.US).contains("notice"));
        if (hasLiveNoticesUpdate || noticesWarnedCache) {
            this.liveNotices = result.notices();
            this.noticesFromCache = noticesWarnedCache;
        }

        if (!result.emsSnapshots().isEmpty()) {
            Map<Integer, SbasCorrectionSnapshot> emsMap = new TreeMap<>();
            String label = "";
            for (SbasCorrectionSnapshot snap : result.emsSnapshots()) {
                emsMap.put(snap.sbasPrn(), snap);
                if (label.isEmpty() && !snap.sourceName().isBlank()) {
                    label = snap.sourceName();
                }
            }
            this.liveEmsSnapshots = Map.copyOf(emsMap);
            this.liveEmsSourceLabel = label;
        }
    }

    private void loadBundledTlesQuietly() {
        if (sbasTleFallbackPath == null || !Files.isRegularFile(sbasTleFallbackPath)) {
            return;
        }
        try {
            String content = Files.readString(sbasTleFallbackPath, StandardCharsets.UTF_8);
            Map<Integer, SbasDataClient.TleEntry> parsed = parseSbasTles(content, "Bundled SBAS TLE (sbas.txt)");
            if (!parsed.isEmpty()) {
                synchronized (stateLock) {
                    this.bundledTles = parsed;
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void loadFromDiskCacheQuietly() {
        if (diskCache == null) {
            return;
        }
        long now = clock.millis();
        synchronized (stateLock) {
            Optional<SbasDiskCache.CachedEntry> tleEntry = diskCache.getString(SbasDiskCache.KEY_SBAS_TLES, now);
            if (tleEntry.isPresent()) {
                try {
                    Map<Integer, SbasDataClient.TleEntry> parsed =
                            parseSbasTles(tleEntry.get().data(), "Cached SBAS TLEs");
                    if (!parsed.isEmpty()) {
                        this.cachedTles = parsed;
                        this.tlesFromCache = true;
                    }
                } catch (IOException | RuntimeException ignored) {
                }
            }

            Map<Integer, GeoOperatorUpdate> mergedCachedOps = new TreeMap<>();
            Optional<SbasDiskCache.CachedEntry> egnosStatus =
                    diskCache.getString(SbasDiskCache.KEY_EGNOS_STATUS, now);
            if (egnosStatus.isPresent()) {
                ParseStatusResult res = EgnosGscParser.parseStatus(
                        egnosStatus.get().data(), egnosStatus.get().lastModifiedMillis());
                if (!res.htmlShellDetected()) {
                    mergedCachedOps.putAll(res.updatesByPrn());
                }
            }
            Optional<SbasDiskCache.CachedEntry> waasStatus =
                    diskCache.getString(SbasDiskCache.KEY_WAAS_STATUS, now);
            if (waasStatus.isPresent()) {
                ParseStatusResult res = FaaWaasStatusParser.parseSatelliteStatus(
                        waasStatus.get().data(), waasStatus.get().lastModifiedMillis());
                if (!res.htmlShellDetected()) {
                    mergedCachedOps.putAll(res.updatesByPrn());
                }
            }
            if (!mergedCachedOps.isEmpty()) {
                this.cachedOperatorUpdates = Map.copyOf(mergedCachedOps);
                this.statusFromCache = true;
            }

            Optional<SbasDiskCache.CachedEntry> egnosNotices =
                    diskCache.getString(SbasDiskCache.KEY_EGNOS_NOTICES, now);
            if (egnosNotices.isPresent()) {
                ParseNoticeResult res = EgnosGscParser.parseNotices(
                        egnosNotices.get().data(), "", egnosNotices.get().lastModifiedMillis());
                if (!res.htmlShellDetected() && !res.notices().isEmpty()) {
                    this.cachedNotices = res.notices();
                    this.noticesFromCache = true;
                }
            }

            if (!cachedTles.isEmpty() || !cachedOperatorUpdates.isEmpty() || cachedNotices != null) {
                this.lastStatusMessage = "Loaded cached SBAS data";
            }
        }
    }

    private Map<Integer, SbasDataClient.TleEntry> parseSbasTles(String body, String sourceLabel) throws IOException {
        if (body == null || body.isBlank()) {
            return Map.of();
        }
        String cleaned = (!body.isEmpty() && body.charAt(0) == '\uFEFF') ? body.substring(1) : body;
        String firstLine = firstNonEmptyLine(cleaned);
        List<TLE> rawTles;
        if (isOmmCsvHeader(firstLine)) {
            try {
                rawTles = OmmDataLoader.parseOmmCsv(new StringReader(cleaned));
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Failed to parse SBAS OMM CSV: " + e.getMessage(), e);
            }
        } else {
            rawTles = PayloadTleMatcher.parseThreeLineTles(cleaned);
        }

        Map<Integer, SbasDataClient.TleEntry> byPrn = new TreeMap<>();
        for (TLE tle : rawTles) {
            if (tle == null) {
                continue;
            }
            Integer prn = resolvePrnFromTle(tle);
            if (prn == null || SbasSystem.fromPrn(prn).isEmpty()) {
                continue;
            }
            int noradInt = PayloadTleMatcher.extractNoradId(tle);
            String noradId = noradInt > 0 ? Integer.toString(noradInt) : "";
            String name = tle.getSatName() != null ? tle.getSatName().trim() : ("PRN " + prn);
            byPrn.putIfAbsent(prn, new SbasDataClient.TleEntry(
                    prn,
                    SbasSystem.fromPrn(prn).orElse(null),
                    noradId,
                    name,
                    tle,
                    sourceLabel));
        }
        return Map.copyOf(byPrn);
    }

    private Integer resolvePrnFromTle(TLE tle) {
        String name = tle.getSatName() != null ? tle.getSatName() : "";
        Matcher m = EXPLICIT_PRN_PATTERN.matcher(name);
        if (m.find()) {
            int prn = Integer.parseInt(m.group(1));
            if (SbasSystem.fromPrn(prn).isPresent()) {
                return prn;
            }
        }
        int norad = PayloadTleMatcher.extractNoradId(tle);
        if (norad > 0 && noradToPrnMap.containsKey(norad)) {
            return noradToPrnMap.get(norad);
        }
        String upper = name.toUpperCase(Locale.ROOT);
        for (Map.Entry<String, Integer> entry : NAME_TO_PRN.entrySet()) {
            if (upper.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Map<String, Integer> buildNameToPrnMap() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("EUTELSAT 5 WEST B", 121);
        map.put("ASTRA 5B", 123);
        map.put("SES-5", 136);
        map.put("SES 5", 136);
        map.put("EUTELSAT 117 WEST B", 131);
        map.put("SES-15", 133);
        map.put("SES 15", 133);
        map.put("GALAXY 30", 135);
        map.put("ANIK F1R", 138);
        map.put("QZS-3", 129);
        map.put("MICHIBIKI-3", 129);
        map.put("GSAT-8", 127);
        map.put("GSAT-10", 128);
        map.put("GSAT-15", 139);
        map.put("LUCH 5B", 125);
        map.put("LUCH 5A", 140);
        map.put("LUCH 5V", 141);
        return Map.copyOf(map);
    }

    private static Map<Integer, SbasGeoSatellite> indexSeedGeos(SbasCatalogSeed seed) {
        Map<Integer, SbasGeoSatellite> map = new TreeMap<>();
        for (SbasGeoSatellite geo : seed.getSeedGeos()) {
            map.putIfAbsent(geo.prn(), geo);
        }
        return Map.copyOf(map);
    }

    private static Map<Integer, Integer> buildNoradToPrnMap(SbasCatalogSeed seed) {
        Map<Integer, Integer> map = new LinkedHashMap<>();
        for (SbasGeoSatellite geo : seed.getSeedGeos()) {
            if (geo.noradId() != null && !geo.noradId().isBlank()) {
                try {
                    map.put(Integer.parseInt(geo.noradId().trim()), geo.prn());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        map.putIfAbsent(24307, 120); // INMARSAT 3-F2
        map.putIfAbsent(26863, 124); // ARTEMIS
        map.putIfAbsent(28899, 126); // INMARSAT 4-F2
        map.putIfAbsent(28868, 138); // ANIK F1R
        map.putIfAbsent(28937, 137); // MTSAT-2
        return Map.copyOf(map);
    }

    private void ensureTrainingBundleDayLocked(long simEpochMillis) {
        if (activeTrainingId == null) {
            return;
        }
        long targetDay = Math.floorDiv(simEpochMillis, MILLIS_PER_DAY);
        if (activeTrainingBundle != null) {
            long bundleDay = activeTrainingBundle.snapshotsByPrn().values().stream()
                    .mapToLong(SbasCorrectionSnapshot::epochMillis)
                    .findFirst()
                    .orElse(Long.MIN_VALUE);
            if (bundleDay != Long.MIN_VALUE && Math.floorDiv(bundleDay, MILLIS_PER_DAY) == targetDay) {
                return;
            }
        }
        try {
            activeTrainingBundle = SbasTrainingScenarios.loadScenario(activeTrainingId, simEpochMillis);
            invalidateOrbitCacheLocked();
        } catch (IOException ignored) {
        }
    }

    private void invalidateOrbitCacheLocked() {
        this.lastOrbitQueryEpochMillis = Long.MIN_VALUE;
    }

    // ---- Settings Persistence ----

    private AwarenessSettings getAwarenessSettings() {
        AwarenessSettings s = awarenessService != null ? awarenessService.getSettings() : null;
        if (s == null) {
            s = this.settingsSnapshot;
        }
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
            String rawSys = s.getSbasSelectedSystem();
            if (SYSTEM_ALL_PERSISTED.equalsIgnoreCase(rawSys.trim())) {
                this.selectedSystem = null;
            } else {
                this.selectedSystem = SbasSystem.fromNameOrDefault(rawSys, SbasSystem.EGNOS);
            }
            this.alertLimitProfile = SbasAlertLimitProfile.fromNameOrDefault(
                    s.getSbasAlertLimitProfile(), SbasAlertLimitProfile.LPV_200);
            SbasIntegrityMode loadedMode = SbasIntegrityMode.fromNameOrDefault(
                    s.getSbasIntegrityMode(), SbasIntegrityMode.NOMINAL_SDD);
            this.integrityMode = loadedMode == SbasIntegrityMode.TRAINING_SCENARIO
                    ? SbasIntegrityMode.NOMINAL_SDD
                    : loadedMode;
            this.showCoverageFootprints = s.isSbasShowCoverageFootprints();
            this.showRimsStations = s.isSbasShowRimsStations();
            this.showIgpGrid = s.isSbasShowIgpGrid();
            this.overlayOpacity = clampOpacity(s.getSbasOverlayOpacity());
        }
    }

    private void persistLayer5Settings() {
        AwarenessSettings current = awarenessService != null ? awarenessService.getSettings() : null;
        if (current == null) {
            current = this.settingsSnapshot;
        }
        if (current == null && settingsStore != null) {
            current = settingsStore.load();
        }
        if (current == null) {
            current = AwarenessSettings.createDefaults();
        }
        synchronized (stateLock) {
            current.setSbasSelectedSystem(
                    this.selectedSystem != null ? this.selectedSystem.name() : SYSTEM_ALL_PERSISTED);
            current.setSbasAlertLimitProfile(this.alertLimitProfile.name());
            if (this.integrityMode != SbasIntegrityMode.TRAINING_SCENARIO) {
                current.setSbasIntegrityMode(this.integrityMode.name());
            }
            current.setSbasShowCoverageFootprints(this.showCoverageFootprints);
            current.setSbasShowRimsStations(this.showRimsStations);
            current.setSbasShowIgpGrid(this.showIgpGrid);
            current.setSbasOverlayOpacity(this.overlayOpacity);
        }
        this.settingsSnapshot = current;
        try {
            if (settingsStore != null) {
                settingsStore.save(current);
            }
            if (awarenessService != null) {
                awarenessService.syncSettingsSilently(current);
            }
        } catch (IOException ignored) {
        }
    }

    // ---- Training Adapter & Utilities ----

    private static List<SatelliteSkyPoint> adaptFallbackSkyPoints(
            List<SbasTrainingScenarios.FallbackSkyPoint> fallbackPoints) {
        if (fallbackPoints == null || fallbackPoints.isEmpty()) {
            return List.of();
        }
        List<SatelliteSkyPoint> out = new ArrayList<>(fallbackPoints.size());
        for (SbasTrainingScenarios.FallbackSkyPoint fp : fallbackPoints) {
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

    private void updateStatus(String message, boolean warning) {
        this.lastStatusMessage = message != null ? message : "";
        this.lastStatusWarning = warning;
        dispatchCallbacks(l -> l.onSbasStatusMessage(this.lastStatusMessage, warning));
    }

    private void dispatchCallbacks(Consumer<SbasListener> call) {
        if (shutdown || call == null) {
            return;
        }
        Runnable fire = () -> {
            if (shutdown) {
                return;
            }
            for (SbasListener l : listeners) {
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
                Thread t = new Thread(r, "gnss-sbas-sync");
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
                    Thread t = new Thread(r, "gnss-sbas-worker-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
            }
            return workerPool;
        }
    }

    private static boolean isOmmCsvHeader(String line) {
        if (line == null || line.isEmpty()) {
            return false;
        }
        String upper = line.toUpperCase(Locale.ROOT);
        return upper.startsWith("OBJECT_NAME,")
                || (upper.contains("OBJECT_NAME") && upper.contains("NORAD_CAT_ID") && upper.contains(","));
    }

    private static String firstNonEmptyLine(String text) {
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "";
    }

    private static double clampOpacity(double opacity) {
        return Double.isFinite(opacity) ? Math.max(0.0, Math.min(1.0, opacity)) : 0.35;
    }

    private static double clampElevMask(double deg) {
        return Double.isFinite(deg) ? Math.max(0.0, Math.min(45.0, deg))
                : SbasProtectionLevelCalculator.DEFAULT_ELEVATION_MASK_DEG;
    }

    private static String nonBlankError(Throwable t) {
        if (t == null) {
            return "Unknown error";
        }
        String msg = t.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : t.getClass().getSimpleName();
    }
}

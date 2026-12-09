package jsattrak.awareness.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.io.NmeaReceiverIntegrityParser;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.gnss.stations.obs.GnssObservationSource;
import jsattrak.gui.JSatTrak;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveAwarenessInternalFrameSbasTest {

    private static final Instant T0 = Instant.parse("2026-12-07T15:00:00Z");

    @BeforeAll
    static void setupHeadless() {
        System.setProperty("java.awt.headless", "true");
        JSatTrak.initOrekitData();
    }

    @Test
    void registersSixthSbasTabRoutesRefreshAndShowsProvenanceStatus(@TempDir Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        LiveAwarenessService launchSvc = LiveAwarenessService.createForTestWithLaunches(tmpDir, List.of());
        GnssAwarenessService gnssSvc = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), T0.toEpochMilli());
        gnssSvc.syncSettingsSilently(settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        GnssStationService stationSvc = new GnssStationService(
                gnssSvc, geometrySvc, store, tmpDir.resolve("stations-cache.json"),
                null, List.<GnssObservationSource>of(), Clock.fixed(T0, ZoneOffset.UTC));
        IonosphereDiskCache ionoCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, ionoCache, Clock.fixed(T0, ZoneOffset.UTC));

        AtomicInteger sbasRefreshCalls = new AtomicInteger(0);
        SbasDiskCache sbasCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        GnssSbasService sbasSvc = new GnssSbasService(
                gnssSvc,
                geometrySvc,
                ionoSvc,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), sbasCache),
                sbasCache,
                Clock.fixed(T0, ZoneOffset.UTC),
                Path.of("data", "tle", "sbas.txt")) {
            @Override
            public void refreshNowAsync() {
                sbasRefreshCalls.incrementAndGet();
            }
        };

        try {
            SwingUtilities.invokeAndWait(() -> {
                LiveAwarenessInternalFrame frame = new LiveAwarenessInternalFrame(
                        launchSvc,
                        gnssSvc,
                        geometrySvc,
                        stationSvc,
                        ionoSvc,
                        sbasSvc,
                        null,
                        epoch -> {},
                        (lat, lon) -> {},
                        r -> {},
                        () -> {},
                        () -> {},
                        s -> {},
                        s -> false);
                try {
                    assertEquals(6, frame.getFeedTabbedPane().getTabCount());
                    assertTrue(frame.getFeedTabbedPane().getTitleAt(5).startsWith("SBAS"),
                            "Expected 6th tab 'SBAS', got " + frame.getFeedTabbedPane().getTitleAt(5));
                    assertNotNull(frame.getSbasTab());

                    // Select 6th tab by FEED_ID
                    frame.selectFeedTab(GnssSbasService.FEED_ID);
                    assertEquals(5, frame.getFeedTabbedPane().getSelectedIndex());

                    // Offline provenance reflected in header badge
                    String offlineHeader = frame.getSyncStatusLabel().getText();
                    assertTrue(offlineHeader.contains("Nominal SDD") || offlineHeader.contains("sbas.txt"),
                            "Expected SBAS status/provenance in header badge, got: " + offlineHeader);

                    // Refresh routes to sbasService.refreshNowAsync()
                    frame.getRefreshButton().doClick();
                    assertEquals(1, sbasRefreshCalls.get());

                    // Training scenario reflects in header status badge
                    sbasSvc.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED);
                    frame.refreshDisplay(T0.toEpochMilli(), false, TimeZone.getTimeZone("UTC"));
                    String trainingHeader = frame.getSyncStatusLabel().getText();
                    assertTrue(trainingHeader.contains("Training") || trainingHeader.contains("TRAINING"),
                            "Expected training status in header badge, got: " + trainingHeader);

                    // Local NMEA log reflects in header status badge
                    sbasSvc.clearTrainingScenario();
                    String nmea = NmeaReceiverIntegrityParser.appendChecksum(
                            "GNGGA,120000.00,4025.0080,N,00342.2280,W,2,9,0.9,650.0,M,51.2,M,2.0,0123")
                            + "\n"
                            + NmeaReceiverIntegrityParser.appendChecksum(
                            "GPGST,120000.00,1.2,1.1,0.7,15.0,0.8,0.9,1.5") + "\n";
                    try {
                        sbasSvc.loadNmeaBytes(nmea.getBytes(StandardCharsets.UTF_8),
                                "sample_receiver.nmea", "Local NMEA: sample_receiver.nmea");
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                    frame.refreshDisplay(T0.toEpochMilli(), false, TimeZone.getTimeZone("UTC"));
                    String nmeaHeader = frame.getSyncStatusLabel().getText();
                    assertTrue(nmeaHeader.contains("sample_receiver.nmea"),
                            "Expected local NMEA provenance in header badge, got: " + nmeaHeader);
                } finally {
                    frame.dispose();
                }
            });
        } finally {
            sbasSvc.shutdown();
            ionoSvc.shutdown();
            stationSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
            launchSvc.shutdown();
        }
    }

    @Test
    void preservesLegacyConstructorWithoutSbasService(@TempDir Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        store.save(settings);

        LiveAwarenessService launchSvc = LiveAwarenessService.createForTestWithLaunches(tmpDir, List.of());
        GnssAwarenessService gnssSvc = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of());
        gnssSvc.syncSettingsSilently(settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        GnssStationService stationSvc = new GnssStationService(
                gnssSvc, geometrySvc, store, tmpDir.resolve("stations-cache.json"),
                null, List.<GnssObservationSource>of(), Clock.fixed(T0, ZoneOffset.UTC));
        IonosphereDiskCache ionoCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, ionoCache, Clock.fixed(T0, ZoneOffset.UTC));

        try {
            SwingUtilities.invokeAndWait(() -> {
                LiveAwarenessInternalFrame frame = new LiveAwarenessInternalFrame(
                        launchSvc, gnssSvc, geometrySvc, stationSvc, ionoSvc,
                        null, epoch -> {}, (lat, lon) -> {}, r -> {}, () -> {}, () -> {}, s -> {}, s -> false);
                try {
                    assertEquals(5, frame.getFeedTabbedPane().getTabCount());
                    assertNull(frame.getSbasTab());
                } finally {
                    frame.dispose();
                }
            });
        } finally {
            ionoSvc.shutdown();
            stationSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
            launchSvc.shutdown();
        }
    }
}

package jsattrak.awareness.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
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
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.gnss.stations.obs.GnssObservationSource;
import jsattrak.gui.JSatTrak;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveAwarenessInternalFrameIonosphereTest {

    private static final Instant T0 = Instant.parse("2026-12-06T12:00:00Z");

    @BeforeAll
    static void setupHeadless() {
        System.setProperty("java.awt.headless", "true");
        JSatTrak.initOrekitData();
    }

    @Test
    void registersFifthIonosphereTabRoutesRefreshAndShowsProvenanceStatus(@TempDir Path tmpDir) throws Exception {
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

        AtomicInteger ionoRefreshCalls = new AtomicInteger(0);
        IonosphereDiskCache cache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, cache,
                Clock.fixed(T0, ZoneOffset.UTC)) {
            @Override
            public void refreshNowAsync() {
                ionoRefreshCalls.incrementAndGet();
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
                        null,
                        epoch -> {},
                        (lat, lon) -> {},
                        r -> {},
                        () -> {},
                        () -> {},
                        s -> {},
                        s -> false);
                try {
                    assertEquals(5, frame.getFeedTabbedPane().getTabCount());
                    assertTrue(frame.getFeedTabbedPane().getTitleAt(4).startsWith("Ionosphere"),
                            "Expected 5th tab 'Ionosphere', got " + frame.getFeedTabbedPane().getTitleAt(4));
                    assertNotNull(frame.getIonosphereTab());

                    // Select 5th tab by FEED_ID
                    frame.selectFeedTab(GnssIonosphereService.FEED_ID);
                    assertEquals(4, frame.getFeedTabbedPane().getSelectedIndex());

                    // Refresh routes to ionosphereService.refreshNowAsync()
                    frame.getRefreshButton().doClick();
                    assertEquals(1, ionoRefreshCalls.get());

                    // Training scenario reflects in header status badge
                    ionoSvc.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
                    frame.refreshDisplay(T0.toEpochMilli(), false, TimeZone.getTimeZone("UTC"));
                    String headerText = frame.getSyncStatusLabel().getText();
                    assertTrue(headerText.contains("Training") || headerText.contains("TRAINING"),
                            "Expected training status in header badge, got: " + headerText);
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

    @Test
    void headerStatusShowsLocalPrefixForUnsyncedLocalIonexAndLocalRotiFiles(@TempDir Path tmpDir)
            throws Exception {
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
        IonosphereDiskCache cache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, cache, Clock.fixed(T0, ZoneOffset.UTC));

        Path localIonex = tmpDir.resolve("sample_local.inx");
        Files.writeString(localIonex, """
                     1.0            IONOSPHERE MAPS     GPS                 IONEX VERSION / TYPE
                  2026    12     6    12     0     0                        EPOCH OF FIRST MAP
                  2026    12     6    12     0     0                        EPOCH OF LAST MAP
                     1                                                      # OF MAPS IN FILE
                  6371.0                                                    BASE RADIUS
                   450.0 450.0   0.0                                        HGT1 / HGT2 / DHGT
                     5.0  -5.0  -5.0                                        LAT1 / LAT2 / DLAT
                   -10.0  10.0  10.0                                        LON1 / LON2 / DLON
                    -1                                                      EXPONENT
                                                                            END OF HEADER
                     1                                                      START OF TEC MAP
                  2026    12     6    12     0     0                        EPOCH OF CURRENT MAP
                   5.0 -10.0  10.0  10.0 450.0                              LAT/LON1/LON2/DLON/H
                  100  100  100
                   0.0 -10.0  10.0  10.0 450.0                              LAT/LON1/LON2/DLON/H
                  100  100  100
                  -5.0 -10.0  10.0  10.0 450.0                              LAT/LON1/LON2/DLON/H
                  100  100  100
                     1                                                      END OF TEC MAP
                                                                            END OF FILE
                """.replaceAll("(?m)^ {16}", ""), StandardCharsets.UTF_8);

        Path localRoti = tmpDir.resolve("roti3400.26f");
        Files.writeString(localRoti, """
                     1.0            ROTI MAPS           GPS                 IONEX VERSION / TYPE
                  2026    12     6    12     0     0                        EPOCH OF FIRST MAP
                    60.0  70.0   5.0                                        MLAT1 / MLAT2 / DMLAT
                     0.0  24.0  12.0                                        MLT1 / MLT2 / DMLT
                    -2                                                      EXPONENT
                                                                            END OF HEADER
                     1                                                      START OF ROTI MAP
                  2026    12     6    12     0     0                        EPOCH OF CURRENT MAP
                  60.0   0.0  24.0  12.0                                    MLAT/MLT1/MLT2/DMLT
                  120  120  120
                  65.0   0.0  24.0  12.0                                    MLAT/MLT1/MLT2/DMLT
                  120  120  120
                  70.0   0.0  24.0  12.0                                    MLAT/MLT1/MLT2/DMLT
                  120  120  120
                     1                                                      END OF ROTI MAP
                                                                            END OF FILE
                """.replaceAll("(?m)^ {16}", ""), StandardCharsets.UTF_8);

        try {
            SwingUtilities.invokeAndWait(() -> {
                LiveAwarenessInternalFrame frame = new LiveAwarenessInternalFrame(
                        launchSvc, gnssSvc, geometrySvc, stationSvc, ionoSvc,
                        null, epoch -> {}, (lat, lon) -> {}, r -> {}, () -> {}, () -> {}, s -> {}, s -> false);
                try {
                    frame.selectFeedTab(GnssIonosphereService.FEED_ID);
                    try {
                        ionoSvc.loadLocalIonosphereFile(localIonex);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                    frame.refreshDisplay(T0.toEpochMilli(), false, TimeZone.getTimeZone("UTC"));
                    String ionexHeader = frame.getSyncStatusLabel().getText();
                    assertTrue(ionexHeader.contains("Local \u00B7") && ionexHeader.contains("sample_local.inx"),
                            "Expected 'Local · ...sample_local.inx' in header, got: " + ionexHeader);

                    // Also verify local ROTI when switching back off LOCAL_FILE or loading ROTI alone
                    try {
                        ionoSvc.loadLocalIonosphereFile(localRoti);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                    ionoSvc.setSelectedDatasetChoice(IonosphereDatasetChoice.LIVE_GLOTEC);
                    frame.refreshDisplay(T0.toEpochMilli(), false, TimeZone.getTimeZone("UTC"));
                    String rotiHeader = frame.getSyncStatusLabel().getText();
                    assertTrue(rotiHeader.contains("Local \u00B7") && rotiHeader.contains("roti3400.26f"),
                            "Expected 'Local · ...roti3400.26f' in header, got: " + rotiHeader);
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

package jsattrak.awareness.gui;

import static org.junit.jupiter.api.Assertions.*;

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
}

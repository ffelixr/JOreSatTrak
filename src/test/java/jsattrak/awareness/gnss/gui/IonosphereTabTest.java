package jsattrak.awareness.gnss.gui;

import static org.junit.jupiter.api.Assertions.*;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComboBox;
import javax.swing.JSlider;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.LookAndFeel;
import javax.swing.SortOrder;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.ionosphere.IonosphereObserverPreset;
import jsattrak.awareness.gnss.ionosphere.IonosphereProvenance;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherPoint;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverTimeSeriesPoint;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiSeverity;
import jsattrak.awareness.gnss.ionosphere.analysis.SatelliteRotiSummary;
import jsattrak.awareness.gnss.ionosphere.analysis.StationRotiAnalysis;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.gnss.stations.obs.GnssObservationSource;
import jsattrak.gui.JSatTrak;
import jsattrak.objects.GroundStation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IonosphereTabTest {

    private static final Instant T0 = Instant.parse("2026-12-06T12:00:00Z");

    @BeforeAll
    static void setupHeadless() {
        System.setProperty("java.awt.headless", "true");
        JSatTrak.initOrekitData();
    }

    @Test
    void ionosphereTabInitialStateTrainingG4StormSyncSimClockAndDispose(
            @TempDir Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        store.save(settings);

        GnssAwarenessService gnssSvc = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), java.util.Map.of(), java.util.Map.of(), List.of());
        gnssSvc.syncSettingsSilently(settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        geometrySvc.setObserver(new GnssObserverPosition("Madrid", 40.4168, -3.7038, 650.0));
        GnssStationService stationSvc = new GnssStationService(
                gnssSvc, geometrySvc, store, tmpDir.resolve("stations-cache.json"),
                null, List.<GnssObservationSource>of(), Clock.fixed(T0, ZoneOffset.UTC));

        AtomicInteger activeIonosphereListeners = new AtomicInteger(0);
        IonosphereDiskCache cache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, cache,
                Clock.fixed(T0, ZoneOffset.UTC)) {
            @Override
            public void addListener(IonosphereListener listener) {
                super.addListener(listener);
                if (listener != null) {
                    activeIonosphereListeners.incrementAndGet();
                }
            }

            @Override
            public void removeListener(IonosphereListener listener) {
                super.removeListener(listener);
                if (listener != null) {
                    activeIonosphereListeners.decrementAndGet();
                }
            }
        };

        List<GroundStation> stations = List.of(new GroundStation("TestGS", new double[]{45.0, 10.0, 200.0}, 10.0));

        LookAndFeel prevLaf = UIManager.getLookAndFeel();
        try {
            SwingUtilities.invokeAndWait(() -> {
                IonosphereTab tab = new IonosphereTab(ionoSvc, geometrySvc, stationSvc, () -> stations);
                try {
                    assertTrue(activeIonosphereListeners.get() >= 1);

                    // 1. Master Show on maps defaults to unchecked
                    assertFalse(tab.getShowOnMapsCheckBox().isSelected());
                    assertFalse(ionoSvc.isMapOverlayEnabled());
                    assertFalse(tab.getUseIllustrativeSkyCheckBox().isSelected());

                    // 2. Three sub-tabs exist with expected titles
                    JTabbedPane subTabs = tab.getSubTabbedPane();
                    assertEquals(3, subTabs.getTabCount());
                    assertEquals("Global & Observer", subTabs.getTitleAt(0));
                    assertEquals("ROTI & Scintillation", subTabs.getTitleAt(1));
                    assertEquals("DCBs & Learn", subTabs.getTitleAt(2));

                    // 3. Observer selector contains Layer 2 Observer (Synced) + 3 latitude presets
                    JComboBox<Object> obsCombo = tab.getObserverCombo();
                    List<String> obsItems = new ArrayList<>();
                    for (int i = 0; i < obsCombo.getItemCount(); i++) {
                        obsItems.add(String.valueOf(obsCombo.getItemAt(i)));
                    }
                    assertTrue(obsItems.stream().anyMatch(s -> s.contains("Layer 2 Observer (Synced)")),
                            "Missing Layer 2 Observer (Synced) in " + obsItems);
                    assertTrue(obsItems.stream().anyMatch(s -> s.contains("Equatorial EIA")),
                            "Missing Equatorial EIA preset in " + obsItems);
                    assertTrue(obsItems.stream().anyMatch(s -> s.contains("Mid-Latitude")),
                            "Missing Mid-Latitude preset in " + obsItems);
                    assertTrue(obsItems.stream().anyMatch(s -> s.contains("Auroral Oval")),
                            "Missing Auroral Oval preset in " + obsItems);

                    // 4. Training banner initially hidden in offline/live mode
                    assertFalse(tab.getTrainingBannerLabel().isVisible());

                    // 5. Switch to Training: G4 Storm
                    tab.getDatasetCombo().setSelectedItem(IonosphereDatasetChoice.TRAINING_G4_STORM);
                    assertEquals(IonosphereDatasetChoice.TRAINING_G4_STORM, ionoSvc.getSelectedDatasetChoice());

                    assertTrue(tab.getTrainingBannerLabel().isVisible());
                    assertTrue(tab.getTrainingBannerLabel().getText().contains("TRAINING SCENARIO"));

                    String provText = tab.getProvenanceSummaryText();
                    assertTrue(provText.contains("TRAINING: G4 Storm"),
                            "Expected TRAINING: G4 Storm in provenance strip: " + provText);
                    assertTrue(provText.contains("Map:") && provText.contains("SW:")
                            && provText.contains("DCB:") && provText.contains("ROTI:"),
                            "Expected all source slots in provenance strip: " + provText);

                    // KPI badges show G4
                    assertTrue(tab.getStormKpiLabel().getText().contains("G4"),
                            "Expected G4 in storm KPI: " + tab.getStormKpiLabel().getText());

                    // IPP table and DCB table populated
                    assertTrue(tab.getIppTable().getRowCount() > 0, "Expected populated IPP table");
                    assertTrue(tab.getDcbPanel().getDcbTable().getRowCount() > 0, "Expected populated DCB table");
                    assertTrue(tab.getRotiTable().getRowCount() > 0, "Expected populated ROTI table");

                    // 6. Time slider advances across all 24 epochs
                    JSlider slider = tab.getTimeSlider();
                    assertEquals(0, slider.getMinimum());
                    assertEquals(23, slider.getMaximum());
                    slider.setValue(0);
                    long firstEpoch = ionoSvc.getActiveEpochMillis();
                    slider.setValue(23);
                    long lastEpoch = ionoSvc.getActiveEpochMillis();
                    assertTrue(lastEpoch > firstEpoch);

                    // 7. Coexistence note appears only when both Layer 2 and Layer 4 overlays are enabled
                    assertFalse(tab.getCoexistenceNoteLabel().isVisible());
                    tab.getShowOnMapsCheckBox().doClick();
                    assertTrue(ionoSvc.isMapOverlayEnabled());
                    assertFalse(tab.getCoexistenceNoteLabel().isVisible());
                    geometrySvc.setMapOverlayEnabled(true);
                    assertTrue(tab.getCoexistenceNoteLabel().isVisible());
                    tab.getShowOnMapsCheckBox().doClick();
                    assertFalse(tab.getCoexistenceNoteLabel().isVisible());

                    // 8. Playback timer starts and stops cleanly on Sync with Sim Clock
                    tab.getPlayButton().doClick();
                    assertTrue(tab.isPlaybackRunning());

                    tab.getSyncSimClockCheckBox().doClick();
                    assertTrue(ionoSvc.isSyncSimClock());
                    assertFalse(tab.getPlayButton().isEnabled());
                    assertFalse(tab.isPlaybackRunning());
                    assertFalse(slider.isEnabled());

                    long targetSim = firstEpoch + 12L * 3600_000L;
                    tab.updateSimulationClock(targetSim, false, TimeZone.getTimeZone("UTC"));
                    assertEquals(targetSim, ionoSvc.getActiveEpochMillis());
                    assertEquals(12, slider.getValue());

                    // Unsync and restart playback to verify dispose() stops Timer and removes listeners
                    tab.getSyncSimClockCheckBox().doClick();
                    assertTrue(tab.getPlayButton().isEnabled());
                    tab.getPlayButton().doClick();
                    assertTrue(tab.isPlaybackRunning());

                    // Select preset and push to DOP
                    tab.getObserverCombo().setSelectedItem(IonosphereObserverPreset.AURORAL_OVAL);
                    assertFalse(ionoSvc.isObserverSyncedToLayer2());
                    tab.getPushToDopButton().doClick();
                    assertTrue(ionoSvc.isObserverSyncedToLayer2());
                    assertEquals(IonosphereObserverPreset.AURORAL_OVAL.getLatDeg(),
                            geometrySvc.getObserver().latDeg(), 1e-4);

                    // Exercise FlatLaf Light & Dark rendering of all custom panels
                    for (LookAndFeel laf : List.of(new FlatLightLaf(), new FlatDarkLaf())) {
                        try {
                            UIManager.setLookAndFeel(laf);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                        SwingUtilities.updateComponentTreeUI(tab);
                        assertPaintedNonEmpty(tab.getTimeSeriesPanel());
                        assertPaintedNonEmpty(tab.getRotiTimeSeriesPanel());
                        assertPaintedNonEmpty(tab.getPolarRotiPanel());
                        assertPaintedNonEmpty(tab.getDcbPanel());
                        assertPaintedNonEmpty(tab.getLearnPanel());
                    }
                } finally {
                    tab.dispose();
                    assertFalse(tab.isPlaybackRunning());
                    assertEquals(0, activeIonosphereListeners.get());
                }
            });
        } finally {
            if (prevLaf != null) {
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        UIManager.setLookAndFeel(prevLaf);
                    } catch (Exception ignored) {
                    }
                });
            }
            ionoSvc.shutdown();
            stationSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
        }
    }

    @Test
    void rotiTableSortsNumericColumnsNumericallyAndHandlesNonFiniteValues(@TempDir Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        store.save(settings);

        GnssAwarenessService gnssSvc = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), java.util.Map.of(), java.util.Map.of(), List.of());
        gnssSvc.syncSettingsSilently(settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        GnssStationService stationSvc = new GnssStationService(
                gnssSvc, geometrySvc, store, tmpDir.resolve("stations-cache.json"),
                null, List.<GnssObservationSource>of(), Clock.fixed(T0, ZoneOffset.UTC));

        StationRotiAnalysis customRoti = new StationRotiAnalysis(
                "TEST00", "Mock RINEX", T0.toEpochMilli(), T0.toEpochMilli() + 600_000L,
                15.0, 450.0, true, "El >= 15 deg", 13, 3,
                10.0, 10.0, RotiSeverity.SEVERE, RotiSeverity.SEVERE,
                List.of(
                        new SatelliteRotiSummary("G10", GnssConstellation.GPS, 10, 10, 10,
                                10.0, 10.0, 10.0, 50.0, 10.0, 10.0, RotiSeverity.SEVERE, RotiSeverity.SEVERE),
                        new SatelliteRotiSummary("G02", GnssConstellation.GPS, 10, 10, 2,
                                2.0, 2.0, 2.0, 50.0, 10.0, 2.0, RotiSeverity.SEVERE, RotiSeverity.SEVERE),
                        new SatelliteRotiSummary("G01", GnssConstellation.GPS, 10, 0, 1,
                                Double.NaN, Double.NaN, Double.NaN, 50.0, 10.0, Double.NaN, RotiSeverity.QUIET, RotiSeverity.QUIET)),
                List.of());

        IonosphereDiskCache cache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, cache, Clock.fixed(T0, ZoneOffset.UTC)) {
            @Override
            public StationRotiAnalysis getActiveStationRoti() {
                return customRoti;
            }
        };

        try {
            SwingUtilities.invokeAndWait(() -> {
                IonosphereTab tab = new IonosphereTab(ionoSvc, geometrySvc, stationSvc, List::of);
                try {
                    JTable rotiTable = tab.getRotiTable();
                    assertEquals(3, rotiTable.getRowCount());
                    assertEquals(Double.class, rotiTable.getModel().getColumnClass(2));
                    assertEquals(Double.class, rotiTable.getModel().getColumnClass(3));
                    assertEquals(Double.class, rotiTable.getModel().getColumnClass(4));
                    assertEquals(Double.class, rotiTable.getModel().getColumnClass(6));
                    assertEquals(Integer.class, rotiTable.getModel().getColumnClass(7));

                    // Verify numeric sort ascending on Max (col 4): NaN (ordered first), then 2.0, then 10.0
                    rotiTable.getRowSorter().setSortKeys(
                            List.of(new javax.swing.RowSorter.SortKey(4, SortOrder.ASCENDING)));
                    assertEquals("G01", rotiTable.getValueAt(0, 0));
                    assertEquals("G02", rotiTable.getValueAt(1, 0));
                    assertEquals("G10", rotiTable.getValueAt(2, 0));

                    // Verify numeric sort ascending on Peak El° (col 6): NaN, then 2.0, then 10.0
                    rotiTable.getRowSorter().setSortKeys(
                            List.of(new javax.swing.RowSorter.SortKey(6, SortOrder.ASCENDING)));
                    assertEquals("G01", rotiTable.getValueAt(0, 0));
                    assertEquals("G02", rotiTable.getValueAt(1, 0));
                    assertEquals("G10", rotiTable.getValueAt(2, 0));

                    // Verify integer sort ascending on Arcs (col 7): 1, then 2, then 10 (not "1", "10", "2")
                    rotiTable.getRowSorter().setSortKeys(
                            List.of(new javax.swing.RowSorter.SortKey(7, SortOrder.ASCENDING)));
                    assertEquals("G01", rotiTable.getValueAt(0, 0));
                    assertEquals("G02", rotiTable.getValueAt(1, 0));
                    assertEquals("G10", rotiTable.getValueAt(2, 0));

                    // Verify DoubleFormatRenderer formats finite & NaN values cleanly
                    javax.swing.JLabel nanCell = (javax.swing.JLabel) rotiTable.prepareRenderer(
                            rotiTable.getCellRenderer(0, 4), 0, 4);
                    assertEquals("—", nanCell.getText());
                    javax.swing.JLabel tenCell = (javax.swing.JLabel) rotiTable.prepareRenderer(
                            rotiTable.getCellRenderer(2, 4), 2, 4);
                    assertEquals("10.000", tenCell.getText());
                } finally {
                    tab.dispose();
                }
            });
        } finally {
            ionoSvc.shutdown();
            stationSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
        }
    }

    private static void assertPaintedNonEmpty(javax.swing.JComponent comp) {
        comp.setSize(480, 320);
        comp.doLayout();
        BufferedImage img = new BufferedImage(480, 320, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        try {
            comp.paint(g2);
        } finally {
            g2.dispose();
        }
        int first = img.getRGB(0, 0);
        boolean differs = false;
        for (int y = 0; y < img.getHeight() && !differs; y += 2) {
            for (int x = 0; x < img.getWidth(); x += 2) {
                if (img.getRGB(x, y) != first) {
                    differs = true;
                    break;
                }
            }
        }
        assertTrue(differs, "Expected non-empty paint output for " + comp.getClass().getSimpleName());
    }

    @Test
    void timeSeriesPanelHandlesOneEpochDatasetWithoutOverflowOrKpBarFlood() throws Exception {
        long t0 = T0.toEpochMilli();
        ObserverTimeSeriesPoint onePt = new ObserverTimeSeriesPoint(t0, 22.0, 2.0, 1.0, 3.6, 8.2);
        SpaceWeatherSnapshot sw = new SpaceWeatherSnapshot(
                t0, 8.0, 4, -120.0, 180.0,
                List.of(new SpaceWeatherPoint(t0, 8.0)),
                List.of(),
                SpaceWeatherSnapshot.DisturbanceLevel.SEVERE_STORM,
                "NOAA SWPC Kp 8.0", "NOAA SWPC Kp", "SWPC Dst", "SWPC F10.7");

        SwingUtilities.invokeAndWait(() -> {
            IonosphereTimeSeriesPanel panel = new IonosphereTimeSeriesPanel();
            panel.setSize(300, 240);
            panel.doLayout();

            // Render 1-epoch dataset with Kp bars OFF
            panel.setShowKpBars(false);
            panel.setData(List.of(onePt), sw, IonosphereBand.L1_E1, t0,
                    TimeZone.getTimeZone("UTC"), IonosphereProvenance.offline());
            BufferedImage withoutKp = new BufferedImage(300, 240, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gNoKp = withoutKp.createGraphics();
            panel.paint(gNoKp);
            gNoKp.dispose();

            // Render 1-epoch dataset with Kp bars ON (span == 1L)
            panel.setShowKpBars(true);
            panel.setData(List.of(onePt), sw, IonosphereBand.L1_E1, t0,
                    TimeZone.getTimeZone("UTC"), IonosphereProvenance.offline());
            BufferedImage withKp = new BufferedImage(300, 240, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gKp = withKp.createGraphics();
            panel.paint(gKp);
            gKp.dispose();

            // Count columns inside the plot area where Kp bar painted differences
            int plotX = 46;
            int plotW = 300 - 46 - 44; // 210
            int maxAllowedHalfW = Math.max(4, plotW / 6); // 35
            int kpPaintedColumns = 0;
            for (int x = plotX; x < plotX + plotW; x++) {
                boolean colDiffers = false;
                for (int y = 40; y < 210; y++) {
                    if (withKp.getRGB(x, y) != withoutKp.getRGB(x, y)) {
                        colDiffers = true;
                        break;
                    }
                }
                if (colDiffers) {
                    kpPaintedColumns++;
                }
            }
            assertTrue(kpPaintedColumns > 0, "Expected Kp bar to paint for 1-epoch dataset");
            assertTrue(kpPaintedColumns <= maxAllowedHalfW + 2,
                    "Kp bar must be clamped and not flood the plot width; painted "
                            + kpPaintedColumns + " of " + plotW + " columns");
        });
    }

    @Test
    void updateSimulationClockDoesNotDoubleRefreshWhenServiceListenerAlreadyFired(@TempDir Path tmpDir)
            throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        store.save(settings);

        GnssAwarenessService gnssSvc = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), java.util.Map.of(), java.util.Map.of(), List.of());
        gnssSvc.syncSettingsSilently(settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        GnssStationService stationSvc = new GnssStationService(
                gnssSvc, geometrySvc, store, tmpDir.resolve("stations-cache.json"),
                null, List.<GnssObservationSource>of(), Clock.fixed(T0, ZoneOffset.UTC));

        AtomicInteger refreshChoicesReads = new AtomicInteger(0);
        IonosphereDiskCache cache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometrySvc, stationSvc, store, null, cache, Clock.fixed(T0, ZoneOffset.UTC)) {
            @Override
            public List<IonosphereDatasetChoice> getAvailableDatasetChoices() {
                refreshChoicesReads.incrementAndGet();
                return super.getAvailableDatasetChoices();
            }
        };

        try {
            SwingUtilities.invokeAndWait(() -> {
                IonosphereTab tab = new IonosphereTab(ionoSvc, geometrySvc, stationSvc, List::of);
                try {
                    tab.getDatasetCombo().setSelectedItem(IonosphereDatasetChoice.TRAINING_G4_STORM);
                    tab.getSyncSimClockCheckBox().doClick();
                    assertTrue(ionoSvc.isSyncSimClock());

                    long baseSim = T0.toEpochMilli() + 60_000L;
                    tab.updateSimulationClock(baseSim, false, TimeZone.getTimeZone("UTC"));

                    // Advance >= 5s threshold: listener triggers 1 refreshFromService(), not 2
                    refreshChoicesReads.set(0);
                    tab.updateSimulationClock(baseSim + 30_000L, false, TimeZone.getTimeZone("UTC"));
                    assertEquals(1, refreshChoicesReads.get(),
                            "Expected exactly 1 refreshFromService() via listener, not duplicate refresh");

                    // Advance < 1s threshold with unchanged timezone: 0 redundant refreshes
                    refreshChoicesReads.set(0);
                    tab.updateSimulationClock(baseSim + 30_500L, false, TimeZone.getTimeZone("UTC"));
                    assertEquals(0, refreshChoicesReads.get(),
                            "Expected 0 refreshes when simulation tick is below rebuild threshold");
                } finally {
                    tab.dispose();
                }
            });
        } finally {
            ionoSvc.shutdown();
            stationSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
        }
    }
}

package jsattrak.awareness.gnss.map;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.analysis.SbasAvailabilityGrid;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.gui.J2DEarthPanel;
import jsattrak.gui.J2DPolarEarthPanel;
import jsattrak.gui.J2dPolarEarthLabel;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import name.gano.astro.bodies.Sun;
import name.gano.astro.time.Time;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SbasOverlay2DRendererTest {

    private static final long FIXED_NOW = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli();
    private static final Path BUNDLED_SBAS_TLES = Path.of("data", "tle", "sbas.txt");

    @Test
    void drawsEquirectangularAndPolarOverlaysAndRespectsMasterAndPerWindowGates(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.setSelectedSystem(SbasSystem.EGNOS);
            sbas.setShowCoverageFootprints(true);
            sbas.setShowRimsStations(true);
            sbas.computeTimelineAndGridBlockingForTest();

            SbasAvailabilityGrid grid = sbas.getAvailabilityGrid();
            assertNotNull(grid, "Expected computed SbasAvailabilityGrid");

            BufferedImage sharedRgba = SbasOverlay2DRenderer.renderAvailabilityRgba(
                    grid, SbasAlertLimitProfile.LPV_200, 0.5);
            assertNotNull(sharedRgba);
            assertTrue(countNonZeroAlphaPixels(sharedRgba) > 10,
                    "Expected non-zero availability pixels in shared RGBA image");

            SbasOverlay2DRenderer renderer = new SbasOverlay2DRenderer();
            Rectangle mapRect = new Rectangle(0, 0, 720, 360);

            // 1. Master gate OFF -> 0 painted pixels
            assertFalse(sbas.isMapOverlayEnabled());
            BufferedImage eqGateOff = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gGateOff = eqGateOff.createGraphics();
            assertEquals(0, renderer.paintEquirectangular(
                    gGateOff, sbas, true, mapRect, -180.0, 180.0, -90.0, 90.0));
            gGateOff.dispose();
            assertEquals(0, countNonZeroAlphaPixels(eqGateOff));

            // 2. Enable master gate, per-window OFF -> 0 painted pixels
            sbas.setMapOverlayEnabled(true);
            BufferedImage eqWinOff = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gWinOff = eqWinOff.createGraphics();
            assertEquals(0, renderer.paintEquirectangular(
                    gWinOff, sbas, false, mapRect, -180.0, 180.0, -90.0, 90.0));
            gWinOff.dispose();
            assertEquals(0, countNonZeroAlphaPixels(eqWinOff));

            // 3. Both ON -> equirectangular paints EGNOS footprints, GEOs, RIMS, and availability grid
            BufferedImage eqOn = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gEq = eqOn.createGraphics();
            int eqCount = renderer.paintEquirectangular(
                    gEq, sbas, true, mapRect, -180.0, 180.0, -90.0, 90.0);
            gEq.dispose();
            assertTrue(eqCount > 0, "Expected non-zero equirectangular rendered items");
            assertTrue(countNonZeroAlphaPixels(eqOn) > 500,
                    "Expected substantial painted pixels for EGNOS footprints, GEOs, RIMS, and availability");

            // 4. Polar North disc paints non-zero pixels
            BufferedImage polarOn = new BufferedImage(360, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gPolar = polarOn.createGraphics();
            int polarCount = renderer.paintPolar(
                    gPolar, sbas, true, +1, 180, 180, 150, 180, 180, 90.0);
            gPolar.dispose();
            assertTrue(polarCount > 0, "Expected non-zero polar rendered items");
            assertTrue(countNonZeroAlphaPixels(polarOn) > 300,
                    "Expected non-zero polar pixels for EGNOS footprints, GEOs, RIMS, and availability");

            // 5. Antimeridian-crossing SDCM footprint paints across both +/-180 edges
            sbas.setSelectedSystem(SbasSystem.SDCM);
            BufferedImage sdcmImg = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gSdcm = sdcmImg.createGraphics();
            renderer.paintEquirectangular(gSdcm, sbas, true, mapRect, -180.0, 180.0, -90.0, 90.0);
            gSdcm.dispose();
            assertTrue(hasNonZeroPixelsInRect(sdcmImg, 0, 15, 25, 110),
                    "Expected antimeridian-wrapped SDCM footprint on west (-180..-170) map edge");
            assertTrue(hasNonZeroPixelsInRect(sdcmImg, 695, 15, 25, 110),
                    "Expected SDCM footprint on east (+170..+180) map edge");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void legendShiftsDownwardWithExtraTopOffsetAndDisplaysTrainingBadgeWithoutOverlappingOtherLegends(
            @TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE);
            sbas.setMapOverlayEnabled(true);
            assertTrue(sbas.getCurrentProvenance().trainingScenario());

            SbasOverlay2DRenderer sbasRenderer = new SbasOverlay2DRenderer();
            Rectangle bounds = new Rectangle(0, 0, 900, 450);

            BufferedImage imgZero = new BufferedImage(900, 450, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gZero = imgZero.createGraphics();
            sbasRenderer.paintProvenanceLegend(gZero, sbas, true, 0, bounds);
            Rectangle boxZero = sbasRenderer.getLastLegendBounds();
            gZero.dispose();
            assertNotNull(boxZero);
            assertTrue(countNonZeroAlphaPixels(imgZero) > 100);

            int extraOffset = 44;
            BufferedImage imgShifted = new BufferedImage(900, 450, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gShifted = imgShifted.createGraphics();
            sbasRenderer.paintProvenanceLegend(gShifted, sbas, true, extraOffset, bounds);
            Rectangle boxShifted = sbasRenderer.getLastLegendBounds();
            gShifted.dispose();
            assertNotNull(boxShifted);
            assertEquals(boxZero.y + extraOffset, boxShifted.y, 2,
                    "Expected provenance legend to shift downward cleanly by extraTopOffsetPx");
            assertTrue(sbasRenderer.getLastLegendText().contains("TRAINING"),
                    "Expected TRAINING badge text in legend: " + sbasRenderer.getLastLegendText());

            // Verify zero pixel overlap with DOP + Ionosphere legends when all 3 are visible
            harness.geometry().setMapOverlayEnabled(true);
            harness.iono().setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            harness.iono().setMapOverlayEnabled(true);

            BufferedImage dopAndIono = new BufferedImage(900, 450, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gOthers = dopAndIono.createGraphics();
            new GnssDopHeatmap2DRenderer().paintColorScaleLegend(gOthers, harness.geometry(), true, bounds);
            new IonosphereHeatmap2DRenderer().paintColorScaleAndProvenanceLegend(
                    gOthers, harness.iono(), true, true, bounds);
            gOthers.dispose();

            int overlap = 0;
            for (int y = 0; y < 450; y++) {
                for (int x = 0; x < 900; x++) {
                    if ((dopAndIono.getRGB(x, y) >>> 24) > 0 && (imgShifted.getRGB(x, y) >>> 24) > 0) {
                        overlap++;
                    }
                }
            }
            assertEquals(0, overlap, "SBAS legend must have zero pixel overlap with DOP and Ionosphere legends");

            // Also verify IGP grid markers paint when showIgpGrid is enabled
            sbas.setShowCoverageFootprints(false);
            sbas.setShowRimsStations(false);
            sbas.setShowIgpGrid(true);
            BufferedImage igpImg = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gIgp = igpImg.createGraphics();
            int igpCount = sbasRenderer.paintEquirectangularMarkers(
                    gIgp, sbas, true, new Rectangle(0, 0, 720, 360), -180.0, 180.0, -90.0, 90.0);
            gIgp.dispose();
            assertTrue(igpCount > sbas.getGeoSatellites(SbasSystem.EGNOS).size(),
                    "Expected IGP grid markers in addition to GEOs, got count=" + igpCount);
            assertTrue(countNonZeroAlphaPixels(igpImg) > 50);
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void hoverTooltipAnd2DAndPolarPanelsRespectGatesAndNoDualDiscGapBleed(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.setSelectedSystem(SbasSystem.EGNOS);
            sbas.computeTimelineAndGridBlockingForTest();

            SbasOverlay2DRenderer renderer = new SbasOverlay2DRenderer();

            // 1. Master gate OFF -> tooltip must be null
            assertNull(renderer.formatHoverTooltip(sbas, true, 40.42, -3.70),
                    "Hover tooltip must be null when master gate is OFF");

            // 2. Master gate ON, per-window OFF -> tooltip must be null
            sbas.setMapOverlayEnabled(true);
            assertNull(renderer.formatHoverTooltip(sbas, false, 40.42, -3.70),
                    "Hover tooltip must be null when per-window toggle is OFF");

            // 3. Enabled at Madrid (40.42, -3.70) -> EGNOS coverage tier & GEO/RIMS summary
            String madridTip = renderer.formatHoverTooltip(sbas, true, 40.42, -3.70);
            assertNotNull(madridTip, "Expected SBAS hover tooltip at Madrid");
            assertTrue(madridTip.contains("EGNOS"), "Expected EGNOS in tooltip: " + madridTip);
            assertTrue(madridTip.contains("LPV-200"), "Expected EGNOS LPV-200 coverage tier in tooltip: " + madridTip);
            assertTrue(madridTip.contains("GEO"), "Expected GEO summary in tooltip: " + madridTip);
            assertTrue(madridTip.contains("RIMS"), "Expected RIMS summary in tooltip: " + madridTip);

            // 4. Wire J2DEarthPanel and hover Madrid
            Time t = new Time();
            t.setTimeInMillis(FIXED_NOW);
            Sun sun = new Sun(t.getMJD());

            J2DEarthPanel panel2d = new J2DEarthPanel(
                    new Hashtable<>(), new Hashtable<>(), null, null, null, t, sun, null);
            assertTrue(panel2d.isShowSbasAugmentation(), "2D per-window SBAS toggle must default to true");
            panel2d.setGnssSbasService(sbas);
            panel2d.setSize(600, 300);
            panel2d.getImageMap().setSize(600, 300);
            panel2d.doLayout();

            BufferedImage rendered2d = panel2d.offScreenRender();
            assertNotNull(rendered2d);
            assertTrue(countNonZeroAlphaPixels(rendered2d) > 0);

            int[] madridXy = panel2d.getImageMap().findXYfromLL(40.42, -3.70, 600, 300, 600, 300);
            MouseEvent madridHover = new MouseEvent(
                    panel2d, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0,
                    madridXy[0], madridXy[1], 0, false);
            for (var mml : panel2d.getMouseMotionListeners()) {
                mml.mouseMoved(madridHover);
            }
            String panelTip = panel2d.getToolTipText();
            assertNotNull(panelTip, "Expected SBAS hover tooltip on J2DEarthPanel at Madrid");
            assertTrue(panelTip.contains("EGNOS"), "Expected EGNOS in 2D panel tooltip: " + panelTip);

            // 5. Wire J2DPolarEarthPanel in MODE_DUAL and verify no underlay bleed into inter-disc gap
            J2DPolarEarthPanel polarPanel = new J2DPolarEarthPanel(
                    new Hashtable<>(), new Hashtable<>(), null, null, null, t, sun, null);
            assertTrue(polarPanel.isShowSbasAugmentation(), "Polar per-window SBAS toggle must default to true");
            polarPanel.setGnssSbasService(sbas);
            polarPanel.getPolarLabel().setPolarMode(J2dPolarEarthLabel.MODE_DUAL);
            polarPanel.getPolarLabel().setSize(450, 470);

            polarPanel.setShowSbasAugmentation(false);
            BufferedImage basePolar = new BufferedImage(450, 470, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gBase = basePolar.createGraphics();
            polarPanel.getPolarLabel().paint(gBase);
            gBase.dispose();

            polarPanel.setShowSbasAugmentation(true);
            BufferedImage onPolar = new BufferedImage(450, 470, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gOn = onPolar.createGraphics();
            polarPanel.getPolarLabel().paint(gOn);
            gOn.dispose();

            boolean sawDiff = false;
            for (int y = 0; y < 470; y++) {
                for (int x = 0; x < 450; x++) {
                    if (onPolar.getRGB(x, y) != basePolar.getRGB(x, y)) {
                        if (y >= 212 && y <= 258) {
                            fail("SBAS overlay leaked into inter-disc gap at (" + x + "," + y + ")");
                        }
                        sawDiff = true;
                    }
                }
            }
            assertTrue(sawDiff, "Expected SBAS pixels inside polar disc");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void mt0TestModeGeoBadgeDrawsRedSlash(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.setSelectedSystem(SbasSystem.SDCM);
            sbas.setShowCoverageFootprints(false);
            sbas.setShowRimsStations(false);
            sbas.setShowIgpGrid(false);
            sbas.setMapOverlayEnabled(true);

            List<SbasGeoSatellite> mt0Geos = sbas.getGeoSatellites(SbasSystem.SDCM).stream()
                    .filter(SbasGeoSatellite::mt0TestMode)
                    .toList();
            assertFalse(mt0Geos.isEmpty(), "Expected SDCM seed GEO in MT0 test mode");
            SbasGeoSatellite geo = mt0Geos.get(0);

            SbasOverlay2DRenderer renderer = new SbasOverlay2DRenderer();
            BufferedImage img = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = img.createGraphics();
            renderer.paintEquirectangularMarkers(
                    g2, sbas, true, new Rectangle(0, 0, 720, 360), -180.0, 180.0, -90.0, 90.0);
            g2.dispose();

            int gx = (int) Math.round((geo.geodeticLonDeg() + 180.0) / 360.0 * 720.0);
            int gy = (int) Math.round((90.0 - geo.geodeticLatDeg()) / 180.0 * 360.0);
            assertTrue(hasReddishPixelNear(img, gx, gy, 10),
                    "Expected red MT0 slash / badge pixels near GEO (" + gx + "," + gy + ")");
        } finally {
            harness.shutdown();
        }
    }

    private static boolean hasReddishPixelNear(BufferedImage img, int cx, int cy, int r) {
        for (int y = Math.max(0, cy - r); y <= Math.min(img.getHeight() - 1, cy + r); y++) {
            for (int x = Math.max(0, cx - r); x <= Math.min(img.getWidth() - 1, cx + r); x++) {
                Color c = new Color(img.getRGB(x, y), true);
                if (c.getAlpha() > 120 && c.getRed() >= 200 && c.getGreen() <= 95 && c.getBlue() <= 95) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasNonZeroPixelsInRect(BufferedImage img, int rx, int ry, int rw, int rh) {
        int xEnd = Math.min(img.getWidth(), rx + rw);
        int yEnd = Math.min(img.getHeight(), ry + rh);
        for (int y = Math.max(0, ry); y < yEnd; y++) {
            for (int x = Math.max(0, rx); x < xEnd; x++) {
                if ((img.getRGB(x, y) >>> 24) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int countNonZeroAlphaPixels(BufferedImage img) {
        int count = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if ((img.getRGB(x, y) >>> 24) > 0) {
                    count++;
                }
            }
        }
        return count;
    }

    private record SbasHarness(
            GnssAwarenessService awareness,
            GnssGeometryService geometry,
            GnssStationService stations,
            GnssIonosphereService iono,
            GnssSbasService sbas) {
        void shutdown() {
            sbas.shutdown();
            iono.shutdown();
            stations.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    private static SbasHarness createHarness(Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.42);
        settings.setGnssObserverLonDeg(-3.70);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        List<TLE> gpsTles = PayloadTleMatcher.parseThreeLineTles(
                Files.readString(Path.of("data", "tle", "gps-ops.txt"), StandardCharsets.UTF_8));
        List<GnssCatalogEntry> gpsCatalog = new ArrayList<>();
        for (TLE tle : gpsTles) {
            String name = tle.getSatName();
            int idx = name.toUpperCase(Locale.US).indexOf("PRN ");
            if (idx < 0) {
                continue;
            }
            String digits = name.substring(idx + 4).replaceAll("\\D.*", "");
            if (digits.isEmpty()) {
                continue;
            }
            int prn = Integer.parseInt(digits);
            String prnId = String.format(Locale.US, "G%02d", prn);
            int norad = PayloadTleMatcher.extractNoradId(tle);
            gpsCatalog.add(new GnssCatalogEntry(
                    prnId, GnssConstellation.GPS, prn, name, norad, "", prnId, GnssOrbitClass.MEO, "", "", ""));
        }

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, gpsCatalog, gpsTles, Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));
        IonosphereDiskCache ionoCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        IonosphereDataClient ionoClient = new IonosphereDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                ionoCache,
                host -> false) {
            @Override
            public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new LiveSyncResult(null, null, null, null, null, List.of(), false);
            }
        };
        GnssIonosphereService iono = new GnssIonosphereService(geometry, stations, store, ionoClient, ionoCache);

        SbasDiskCache sbasCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        SbasDataClient sbasClient = new SbasDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                sbasCache) {
            @Override
            public SbasSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new SbasSyncResult(Map.of(), Map.of(), List.of(), List.of(), "", "", List.of(), false);
            }
        };
        GnssSbasService sbas = new GnssSbasService(
                awareness,
                geometry,
                iono,
                store,
                sbasClient,
                sbasCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);
        return new SbasHarness(awareness, geometry, stations, iono, sbas);
    }
}

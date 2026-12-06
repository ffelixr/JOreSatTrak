package jsattrak.awareness.gnss.map;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Hashtable;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereMapMetric;
import jsattrak.awareness.gnss.ionosphere.SampledIonosphereGrid;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.stations.GnssReferenceStation;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.gui.J2DEarthPanel;
import jsattrak.gui.J2DPolarEarthPanel;
import jsattrak.gui.J2dPolarEarthLabel;
import jsattrak.gui.JSatTrak;
import name.gano.astro.bodies.Sun;
import name.gano.astro.time.Time;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IonosphereHeatmap2DRendererTest {

    private static final long FIXED_NOW = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();

    @Test
    void tecAnomalyPaletteMapsZeroTransparentPlus40CrimsonMinus30DeepBlue() {
        int argbZero = IonosphereHeatmap2DRenderer.argbForMetric(
                IonosphereMapMetric.TEC_ANOMALY_TECU, 0.0, 200);
        assertEquals(0, argbZero >>> 24, "0.0 TECU anomaly must map to alpha 0");

        int argbPlus40 = IonosphereHeatmap2DRenderer.argbForMetric(
                IonosphereMapMetric.TEC_ANOMALY_TECU, 40.0, 200);
        Color cPlus40 = new Color(argbPlus40, true);
        assertTrue(cPlus40.getAlpha() >= 190, "Expected opaque alpha for +40 TECU, got " + cPlus40.getAlpha());
        assertTrue(cPlus40.getRed() >= 180 && cPlus40.getGreen() <= 60 && cPlus40.getBlue() <= 70,
                "Expected crimson for +40 TECU, got " + cPlus40);

        int argbMinus30 = IonosphereHeatmap2DRenderer.argbForMetric(
                IonosphereMapMetric.TEC_ANOMALY_TECU, -30.0, 200);
        Color cMinus30 = new Color(argbMinus30, true);
        assertTrue(cMinus30.getAlpha() >= 190, "Expected opaque alpha for -30 TECU, got " + cMinus30.getAlpha());
        assertTrue(cMinus30.getBlue() >= 170 && cMinus30.getRed() <= 60 && cMinus30.getGreen() <= 80,
                "Expected deep blue for -30 TECU, got " + cMinus30);

        // Verify via renderGlobalRgbaImage with +40 north band, 0 equatorial band [-18..+18], -30 south band
        // Grid rows: +90, +54, +18, -18, -54, -90 (dlat = -36)
        float[][] vtec = new float[6][4];
        float[][] anom = new float[][]{
                {40f, 40f, 40f, 40f},
                {40f, 40f, 40f, 40f},
                {0f, 0f, 0f, 0f},
                {0f, 0f, 0f, 0f},
                {-30f, -30f, -30f, -30f},
                {-30f, -30f, -30f, -30f}
        };
        IonosphereGridEpoch epoch = new IonosphereGridEpoch(
                FIXED_NOW, 90.0, -90.0, -36.0, -180.0, 180.0, 120.0, 450.0, vtec, null, anom);
        SampledIonosphereGrid sampled = new SampledIonosphereGrid(
                epoch, FIXED_NOW, FIXED_NOW, true, false, false, "Test", "Test Baseline");

        BufferedImage img = IonosphereHeatmap2DRenderer.renderGlobalRgbaImage(
                sampled, null, IonosphereMapMetric.TEC_ANOMALY_TECU, IonosphereBand.L1_E1, 0.8, FIXED_NOW);
        assertNotNull(img);

        int midX = img.getWidth() / 2;
        int eqY = img.getHeight() / 2;
        int northY = 2;
        int southY = img.getHeight() - 3;

        Color eqColor = new Color(img.getRGB(midX, eqY), true);
        assertEquals(0, eqColor.getAlpha(), "Equator (0.0 anomaly) must be transparent");

        Color northColor = new Color(img.getRGB(midX, northY), true);
        assertTrue(northColor.getAlpha() > 0 && northColor.getRed() >= 180 && northColor.getBlue() <= 70,
                "North (+40 anomaly) must be crimson, got " + northColor);

        Color southColor = new Color(img.getRGB(midX, southY), true);
        assertTrue(southColor.getAlpha() > 0 && southColor.getBlue() >= 170 && southColor.getRed() <= 60,
                "South (-30 anomaly) must be deep blue, got " + southColor);
    }

    @Test
    void rendersVtecAndDelayAcrossEquirectangularAndPolarDiscsAndHitsPolarDiscCache(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            iono.setMapOverlayEnabled(true);

            IonosphereHeatmap2DRenderer renderer = new IonosphereHeatmap2DRenderer();

            // VTEC_TECU equirectangular
            iono.setMapMetric(IonosphereMapMetric.VTEC_TECU);
            BufferedImage eqVtec = new BufferedImage(360, 180, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gEq = eqVtec.createGraphics();
            int drawnEq = renderer.paintEquirectangularHeatmap(
                    gEq, iono, true, FIXED_NOW, new Rectangle(0, 0, 360, 180), -180.0, 180.0, -90.0, 90.0);
            gEq.dispose();
            assertTrue(drawnEq > 0, "Expected equirectangular VTEC draw");
            assertTrue(countNonZeroAlphaPixels(eqVtec) > 1000, "Expected non-zero VTEC pixels");

            // SINGLE_FREQ_DELAY_M equirectangular & polar disc + cache hit check
            iono.setMapMetric(IonosphereMapMetric.SINGLE_FREQ_DELAY_M);
            iono.setBand(IonosphereBand.L5_E5A);
            BufferedImage eqDelay = new BufferedImage(360, 180, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gDelay = eqDelay.createGraphics();
            int drawnDelay = renderer.paintEquirectangularHeatmap(
                    gDelay, iono, true, FIXED_NOW, new Rectangle(0, 0, 360, 180), -180.0, 180.0, -90.0, 90.0);
            gDelay.dispose();
            assertTrue(drawnDelay > 0);
            assertTrue(countNonZeroAlphaPixels(eqDelay) > 1000, "Expected non-zero delay pixels");

            BufferedImage polarImg = new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gPolar = polarImg.createGraphics();
            int painted1 = renderer.paintPolarDiscHeatmap(
                    gPolar, iono, true, FIXED_NOW, +1, 150, 150, 120, 150, 150, 90.0);
            assertTrue(painted1 > 0, "Expected non-zero polar pixels");
            assertEquals(0, renderer.getPolarDiscCacheHits(), "First draw should be cache miss");

            int painted2 = renderer.paintPolarDiscHeatmap(
                    gPolar, iono, true, FIXED_NOW, +1, 150, 150, 120, 150, 150, 90.0);
            gPolar.dispose();
            assertEquals(painted1, painted2);
            assertEquals(1, renderer.getPolarDiscCacheHits(), "Repeat identical draw must hit PolarDiscCache");

            // Per-window toggle OFF paints 0 pixels
            BufferedImage offImg = new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gOff = offImg.createGraphics();
            assertEquals(0, renderer.paintPolarDiscHeatmap(
                    gOff, iono, false, FIXED_NOW, +1, 150, 150, 120, 150, 150, 90.0));
            gOff.dispose();
            assertEquals(0, countNonZeroAlphaPixels(offImg));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void igsRotiMapProjectsNorthernGeomagneticOvalAndPaintsZeroOnSouthPolarDisc(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            iono.setMapMetric(IonosphereMapMetric.IGS_ROTI_MAP);
            iono.setMapOverlayEnabled(true);

            IgsRotiMap roti = iono.getActivePolarRotiMap();
            assertNotNull(roti);
            assertTrue(roti.isNorthernHemisphere());

            IonosphereHeatmap2DRenderer renderer = new IonosphereHeatmap2DRenderer();

            BufferedImage northImg = new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gN = northImg.createGraphics();
            int northPixels = renderer.paintPolarDiscHeatmap(
                    gN, iono, true, FIXED_NOW, +1, 150, 150, 120, 150, 150, 90.0);
            gN.dispose();
            assertTrue(northPixels > 0, "North Polar disc must paint northern geomagnetic oval ROTI pixels");
            assertTrue(countNonZeroAlphaPixels(northImg) > 0);

            BufferedImage southImg = new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gS = southImg.createGraphics();
            int southPixels = renderer.paintPolarDiscHeatmap(
                    gS, iono, true, FIXED_NOW, -1, 150, 150, 120, 150, 150, 90.0);
            gS.dispose();
            assertEquals(0, southPixels, "South Polar disc must paint 0 pixels for northern-hemisphere ROTI");
            assertEquals(0, countNonZeroAlphaPixels(southImg));
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void legendShiftsUpWhenDopLegendVisibleAndDisplaysTrainingSourceAndHoverTooltip(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            iono.setMapMetric(IonosphereMapMetric.TEC_ANOMALY_TECU);
            iono.setBand(IonosphereBand.L2);

            IonosphereHeatmap2DRenderer renderer = new IonosphereHeatmap2DRenderer();

            // Hover tooltip must return null when master gate is OFF
            assertNull(renderer.formatHoverTooltip(iono, true, 40.4, -3.7),
                    "Tooltip must be null when master gate is OFF");

            iono.setMapOverlayEnabled(true);
            // Hover tooltip must return null when per-window toggle is OFF
            assertNull(renderer.formatHoverTooltip(iono, false, 40.4, -3.7),
                    "Tooltip must be null when per-window toggle is OFF");

            // Hover tooltip when visible includes VTEC, delay (m), ΔTEC, and source name
            String tip = renderer.formatHoverTooltip(iono, true, 40.4, -3.7);
            assertNotNull(tip);
            assertTrue(tip.contains("TECU"), "Expected VTEC/ΔTEC units in tooltip: " + tip);
            assertTrue(tip.contains("L2") && tip.contains(" m"), "Expected L2 delay (m) in tooltip: " + tip);
            assertTrue(tip.contains("\u0394TEC") || tip.contains("Delta"),
                    "Expected ΔTEC in tooltip: " + tip);
            assertTrue(tip.contains("TRAINING: G4 Storm"),
                    "Expected active source name in tooltip: " + tip);

            // Legend Y-shift check when dopLegendAlsoVisible == true vs false
            Rectangle bounds = new Rectangle(0, 0, 900, 450);
            BufferedImage imgSingle = new BufferedImage(900, 450, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gSingle = imgSingle.createGraphics();
            renderer.paintColorScaleAndProvenanceLegend(gSingle, iono, true, false, bounds);
            Rectangle singleBox = renderer.getLastLegendBounds();
            gSingle.dispose();
            assertNotNull(singleBox);

            // Render DOP legend + shifted Ionosphere legend on separate images and verify non-overlap
            harness.geometry().setMapOverlayEnabled(true);
            GnssDopHeatmap2DRenderer dopRenderer = new GnssDopHeatmap2DRenderer();

            BufferedImage dopOnly = new BufferedImage(900, 450, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gDop = dopOnly.createGraphics();
            dopRenderer.paintColorScaleLegend(gDop, harness.geometry(), true, bounds);
            gDop.dispose();

            BufferedImage ionoShiftedOnly = new BufferedImage(900, 450, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gIono = ionoShiftedOnly.createGraphics();
            renderer.paintColorScaleAndProvenanceLegend(gIono, iono, true, true, bounds);
            Rectangle shiftedBox = renderer.getLastLegendBounds();
            gIono.dispose();

            assertNotNull(shiftedBox);
            assertTrue(shiftedBox.y < singleBox.y,
                    "Expected shifted legend (" + shiftedBox + ") to sit higher than unshifted legend ("
                            + singleBox + ")");

            // Verify zero pixel overlap between DOP legend and shifted Ionosphere legend
            int overlapCount = 0;
            for (int y = 0; y < 450; y++) {
                for (int x = 0; x < 900; x++) {
                    if ((dopOnly.getRGB(x, y) >>> 24) > 0 && (ionoShiftedOnly.getRGB(x, y) >>> 24) > 0) {
                        overlapCount++;
                    }
                }
            }
            assertEquals(0, overlapCount, "Ionosphere legend must have zero pixel overlap with DOP legend");
            assertTrue(countNonZeroAlphaPixels(ionoShiftedOnly) > 0);
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void panelsRenderHeatmapIppsAndRespectStationHoverPrecedence(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            iono.setMapMetric(IonosphereMapMetric.VTEC_TECU);
            iono.setShowIpps(true);
            iono.setMapOverlayEnabled(true);

            Time t = new Time();
            t.setTimeInMillis(FIXED_NOW);
            Sun sun = new Sun(t.getMJD());

            J2DEarthPanel panel2d = new J2DEarthPanel(
                    new Hashtable<>(), new Hashtable<>(), null, null, null, t, sun, null);
            assertTrue(panel2d.isShowIonosphereHeatmap(), "2D per-window toggle must default to true");
            panel2d.setGnssIonosphereService(iono);
            panel2d.setGnssStationService(harness.stations());
            panel2d.setSize(600, 300);
            panel2d.getImageMap().setSize(600, 300);
            panel2d.doLayout();

            // IPPs should render without throwing and paint pixels
            BufferedImage img2d = panel2d.offScreenRender();
            assertNotNull(img2d);
            assertTrue(countNonZeroAlphaPixels(img2d) > 0);

            // Hover over empty South Pacific ocean (-30, -140) -> ionosphere tooltip appears
            int[] oceanXy = panel2d.getImageMap().findXYfromLL(-30.0, -140.0, 600, 300, 600, 300);
            MouseEvent oceanHover = new MouseEvent(
                    panel2d, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0,
                    oceanXy[0], oceanXy[1], 0, false);
            for (var mml : panel2d.getMouseMotionListeners()) {
                mml.mouseMoved(oceanHover);
            }
            String tip = panel2d.getToolTipText();
            assertNotNull(tip, "Expected ionosphere hover tooltip on 2D panel");
            assertTrue(tip.contains("TRAINING: G4 Storm"), "Expected source in 2D hover tooltip: " + tip);

            // Hover over a station -> station marker claims hover focus over ionosphere
            harness.stations().setMapOverlayEnabled(true);
            BufferedImage prime = new BufferedImage(600, 300, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gPrime = prime.createGraphics();
            panel2d.getImageMap().paint(gPrime);
            gPrime.dispose();

            List<GnssReferenceStation> stations = harness.stations().getFilteredStations("", null);
            assertFalse(stations.isEmpty(), "Expected bundled stations");
            GnssReferenceStation firstStation = stations.get(0);
            int[] stXy = panel2d.getImageMap().findXYfromLL(
                    firstStation.latDeg(), firstStation.lonDeg(), 600, 300, 600, 300);
            MouseEvent stationHover = new MouseEvent(
                    panel2d, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0,
                    stXy[0], stXy[1], 0, false);
            for (var mml : panel2d.getMouseMotionListeners()) {
                mml.mouseMoved(stationHover);
            }
            String stationTip = panel2d.getToolTipText();
            assertNotNull(stationTip);
            assertTrue(stationTip.contains("GNSS Reference Stations") || stationTip.contains(firstStation.stationId()),
                    "Station marker must retain hover tooltip precedence, got: " + stationTip);

            // Polar panel in MODE_DUAL does not bleed heatmap into inter-disc gap
            J2DPolarEarthPanel polarPanel = new J2DPolarEarthPanel(
                    new Hashtable<>(), new Hashtable<>(), null, null, null, t, sun, null);
            assertTrue(polarPanel.isShowIonosphereHeatmap(), "Polar per-window toggle must default to true");
            polarPanel.setGnssIonosphereService(iono);
            polarPanel.getPolarLabel().setPolarMode(J2dPolarEarthLabel.MODE_DUAL);
            polarPanel.getPolarLabel().setSize(450, 470);

            polarPanel.setShowIonosphereHeatmap(false);
            BufferedImage baseline = new BufferedImage(450, 470, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gBase = baseline.createGraphics();
            polarPanel.getPolarLabel().paint(gBase);
            gBase.dispose();

            polarPanel.setShowIonosphereHeatmap(true);
            BufferedImage polarOn = new BufferedImage(450, 470, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gOn = polarOn.createGraphics();
            polarPanel.getPolarLabel().paint(gOn);
            gOn.dispose();

            boolean sawDiff = false;
            for (int y = 0; y < 470; y++) {
                for (int x = 0; x < 450; x++) {
                    if (polarOn.getRGB(x, y) != baseline.getRGB(x, y)) {
                        if (y >= 212 && y <= 258) {
                            fail("Ionosphere heatmap pixel leaked into inter-disc gap at (" + x + "," + y + ")");
                        }
                        sawDiff = true;
                    }
                }
            }
            assertTrue(sawDiff, "Expected polar ionosphere heatmap pixels inside discs");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void formatHoverTooltipUsesPolarRotiSourceUnconditionallyForIgsRotiMetric(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            // Load cached GloTEC (so mapSourceLabel != "None"), but NO polar ROTI map (rotiMap == null)
            Path localIonex = tmpDir.resolve("local.inx");
            java.nio.file.Files.writeString(localIonex, """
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
                    """.replaceAll("(?m)^ {16}", ""));
            iono.loadLocalIonosphereFile(localIonex);
            iono.setMapMetric(IonosphereMapMetric.IGS_ROTI_MAP);
            iono.setMapOverlayEnabled(true);

            IonosphereHeatmap2DRenderer renderer = new IonosphereHeatmap2DRenderer();
            String tip = renderer.formatHoverTooltip(iono, true, 65.0, 0.0);
            assertNotNull(tip);
            assertFalse(tip.contains("local.inx"),
                    "IGS_ROTI_MAP tooltip with null rotiMap must not show IONEX mapSourceLabel: " + tip);
            assertTrue(tip.contains("Source: None"),
                    "IGS_ROTI_MAP tooltip with null rotiMap must show 'Source: None': " + tip);
        } finally {
            harness.shutdown();
        }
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

    private record ServiceHarness(
            GnssAwarenessService awareness,
            GnssGeometryService geometry,
            GnssStationService stations,
            GnssIonosphereService iono) {
        void shutdown() {
            iono.shutdown();
            stations.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    private static ServiceHarness createHarness(Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));
        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        IonosphereDataClient client = new IonosphereDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache,
                host -> false) {
            @Override
            public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new LiveSyncResult(null, null, null, null, null, List.of(), false);
            }
        };
        GnssIonosphereService iono = new GnssIonosphereService(geometry, stations, store, client, diskCache);
        return new ServiceHarness(awareness, geometry, stations, iono);
    }
}

package jsattrak.awareness.gnss.map;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.BiFunction;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.ionosphere.IonosphereMapMetric;
import jsattrak.awareness.gnss.ionosphere.IonosphereProvenance;
import jsattrak.awareness.gnss.ionosphere.SampledIonosphereGrid;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverIonosphereAnalysis;
import jsattrak.awareness.gnss.ionosphere.analysis.SatelliteIppSample;
import jsattrak.gui.J2dPolarEarthLabel;

/**
 * Shared Java2D renderer for 2D Equirectangular and 2D Polar GNSS ionospheric heatmaps,
 * observer IPP pierce-point rings, compact provenance/color-scale legend, and cursor hover tooltips.
 */
public class IonosphereHeatmap2DRenderer {

    public static final int GLOBAL_IMAGE_WIDTH = 180;
    public static final int GLOBAL_IMAGE_HEIGHT = 90;

    private static final Color LEGEND_BG = new Color(18, 22, 28, 212);
    private static final Color LEGEND_BORDER = new Color(255, 255, 255, 80);
    private static final Color PIN_OUTLINE = new Color(10, 14, 20, 235);
    private static final Color BADGE_TRAINING = new Color(217, 119, 6);
    private static final Color BADGE_CACHED = new Color(37, 99, 235);
    private static final Color BADGE_MODE = new Color(55, 65, 81);
    private static final Color IPP_FALLBACK_COLOR = new Color(0x00, 0xE5, 0xFF, 245);

    private static final DateTimeFormatter UTC_EPOCH_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    // Color ramps (ascending control points)
    private static final double[] VTEC_STOPS = {0.0, 15.0, 30.0, 50.0, 75.0, 100.0, 120.0};
    private static final Color[] VTEC_COLORS = {
        new Color(22, 54, 128),
        new Color(28, 128, 198),
        new Color(40, 188, 165),
        new Color(142, 208, 66),
        new Color(246, 178, 34),
        new Color(225, 68, 42),
        new Color(168, 22, 92)
    };

    private static final double[] DELAY_STOPS = {0.0, 3.0, 6.0, 12.0, 20.0, 30.0};
    private static final Color[] DELAY_COLORS = {
        new Color(22, 54, 128),
        new Color(28, 128, 198),
        new Color(40, 188, 165),
        new Color(246, 178, 34),
        new Color(225, 68, 42),
        new Color(168, 22, 92)
    };

    private static final double[] ANOM_STOPS = {-30.0, -15.0, -2.0, 0.0, 2.0, 15.0, 40.0};
    private static final Color[] ANOM_COLORS = {
        new Color(18, 52, 195),
        new Color(52, 130, 225),
        new Color(135, 200, 245),
        new Color(245, 245, 245),
        new Color(250, 205, 130),
        new Color(240, 120, 40),
        new Color(200, 20, 48)
    };

    private static final double[] RMS_STOPS = {0.0, 2.0, 5.0, 10.0, 15.0};
    private static final Color[] RMS_COLORS = {
        new Color(42, 34, 96),
        new Color(74, 82, 168),
        new Color(140, 92, 180),
        new Color(218, 120, 102),
        new Color(248, 210, 82)
    };

    private static final double[] ROTI_STOPS = {0.0, 0.25, 0.5, 1.0, 2.0};
    private static final Color[] ROTI_COLORS = {
        new Color(26, 78, 148),
        new Color(38, 166, 154),
        new Color(246, 178, 34),
        new Color(229, 72, 42),
        new Color(175, 24, 96)
    };

    private record PolarDiscCache(
            SampledIonosphereGrid grid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            IonosphereBand band,
            long rotiUtcMillis,
            int alpha,
            int poleSign,
            int radius,
            int offsetX,
            int offsetY,
            double maxAng,
            BufferedImage image,
            int paintedPixels) {
        boolean matches(
                SampledIonosphereGrid g,
                IgsRotiMap rm,
                IonosphereMapMetric m,
                IonosphereBand b,
                long utc,
                int a,
                int p,
                int r,
                int ox,
                int oy,
                double ma) {
            return grid == g
                    && rotiMap == rm
                    && metric == m
                    && band == b
                    && rotiUtcMillis == utc
                    && alpha == a
                    && poleSign == p
                    && radius == r
                    && offsetX == ox
                    && offsetY == oy
                    && Double.compare(maxAng, ma) == 0;
        }
    }

    private volatile SampledIonosphereGrid cachedGrid;
    private volatile IgsRotiMap cachedRotiMap;
    private volatile IonosphereMapMetric cachedMetric;
    private volatile IonosphereBand cachedBand;
    private volatile long cachedRotiUtcMillis;
    private volatile double cachedOpacity = -1.0;
    private volatile BufferedImage cachedRgbaImage;

    private volatile PolarDiscCache northPolarCache;
    private volatile PolarDiscCache southPolarCache;
    private volatile int polarDiscCacheHits;
    private volatile Rectangle lastLegendBounds;

    public static IonosphereListener createRepaintListener(JComponent target) {
        return new IonosphereListener() {
            private void trigger() {
                if (target == null) {
                    return;
                }
                if (SwingUtilities.isEventDispatchThread()) {
                    target.repaint();
                } else {
                    SwingUtilities.invokeLater(target::repaint);
                }
            }

            @Override
            public void onIonosphereDataChanged() {
                trigger();
            }

            @Override
            public void onMapOverlayStateChanged(boolean enabled) {
                trigger();
            }
        };
    }

    /**
     * Rasterizes the active global ionosphere grid or geomagnetic ROTI oval into an equirectangular
     * ARGB {@link BufferedImage} ({@code 180 x 90}, row 0 at +90° North, col 0 at -180° West).
     * Shared by 2D equirectangular views and 3D WorldWind surface layers.
     */
    public static BufferedImage renderGlobalRgbaImage(
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            IonosphereBand band,
            double opacity,
            long utcMillis) {
        IonosphereMapMetric effMetric = metric != null ? metric : IonosphereMapMetric.VTEC_TECU;
        IonosphereBand effBand = band != null ? band : IonosphereBand.L1_E1;
        if (effMetric == IonosphereMapMetric.IGS_ROTI_MAP) {
            if (rotiMap == null) {
                return null;
            }
        } else if (sampledGrid == null) {
            return null;
        }

        int maxAlpha = clampAlpha(opacity);
        BufferedImage img = new BufferedImage(GLOBAL_IMAGE_WIDTH, GLOBAL_IMAGE_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        int[] argbRow = new int[GLOBAL_IMAGE_WIDTH];
        double dLat = 180.0 / GLOBAL_IMAGE_HEIGHT;
        double dLon = 360.0 / GLOBAL_IMAGE_WIDTH;

        for (int r = 0; r < GLOBAL_IMAGE_HEIGHT; r++) {
            double lat = 90.0 - (r + 0.5) * dLat;
            for (int c = 0; c < GLOBAL_IMAGE_WIDTH; c++) {
                double lon = -180.0 + (c + 0.5) * dLon;
                double val = (effMetric == IonosphereMapMetric.IGS_ROTI_MAP)
                        ? rotiMap.sampleAtGeo(lat, lon, utcMillis)
                        : sampledGrid.interpolateMetric(effMetric, effBand, lat, lon);
                argbRow[c] = argbForMetric(effMetric, val, maxAlpha);
            }
            img.setRGB(0, r, GLOBAL_IMAGE_WIDTH, 1, argbRow, 0, GLOBAL_IMAGE_WIDTH);
        }
        return img;
    }

    /**
     * Maps a metric sample value to packed ARGB, returning {@code 0} for non-finite values
     * and for quiet {@code TEC_ANOMALY_TECU} values around {@code 0.0}.
     */
    public static int argbForMetric(IonosphereMapMetric metric, double value, int maxAlpha) {
        if (!Double.isFinite(value) || maxAlpha <= 0) {
            return 0;
        }
        IonosphereMapMetric effMetric = metric != null ? metric : IonosphereMapMetric.VTEC_TECU;
        int alpha = Math.max(0, Math.min(255, maxAlpha));

        return switch (effMetric) {
            case VTEC_TECU -> interpolateStopColor(value, VTEC_STOPS, VTEC_COLORS, alpha);
            case SINGLE_FREQ_DELAY_M -> interpolateStopColor(value, DELAY_STOPS, DELAY_COLORS, alpha);
            case TEC_ANOMALY_TECU -> {
                double abs = Math.abs(value);
                if (abs < 0.5) {
                    yield 0;
                }
                int scaledAlpha = abs >= 5.0
                        ? alpha
                        : (int) Math.round(alpha * ((abs - 0.5) / 4.5));
                if (scaledAlpha <= 0) {
                    yield 0;
                }
                yield interpolateStopColor(value, ANOM_STOPS, ANOM_COLORS, scaledAlpha);
            }
            case VTEC_RMS_TECU -> interpolateStopColor(value, RMS_STOPS, RMS_COLORS, alpha);
            case IGS_ROTI_MAP -> interpolateStopColor(value, ROTI_STOPS, ROTI_COLORS, alpha);
        };
    }

    /**
     * Paints the equirectangular global or zoomed ionosphere heatmap underneath satellite/station markers.
     */
    public int paintEquirectangularHeatmap(
            Graphics2D g2,
            GnssIonosphereService service,
            boolean perWindowVisible,
            long simEpochMillis,
            Rectangle mapRect,
            double minLon,
            double maxLon,
            double minLat,
            double maxLat) {
        if (g2 == null || service == null || !perWindowVisible || !service.isMapOverlayEnabled()
                || mapRect == null || mapRect.width <= 0 || mapRect.height <= 0) {
            return 0;
        }

        IonosphereMapMetric metric = service.getMapMetric();
        IonosphereBand band = service.getBand();
        SampledIonosphereGrid sampledGrid = service.getCurrentSampledGrid();
        IgsRotiMap rotiMap = service.getActivePolarRotiMap();
        double opacity = service.getHeatmapOpacity();
        long activeUtc = resolveActiveUtcMillis(service, sampledGrid, rotiMap, metric, simEpochMillis);

        BufferedImage rgba = getOrRenderRgba(sampledGrid, rotiMap, metric, band, opacity, activeUtc);
        if (rgba == null) {
            return 0;
        }

        Shape oldClip = g2.getClip();
        Object oldInterp = g2.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
        g2.clip(mapRect);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        double lonSpan = Math.max(1e-6, maxLon - minLon);
        double latSpan = Math.max(1e-6, maxLat - minLat);

        int dy1 = (int) Math.floor(mapRect.y + (maxLat - 90.0) / latSpan * mapRect.height);
        int dy2 = (int) Math.ceil(mapRect.y + (maxLat - (-90.0)) / latSpan * mapRect.height);

        for (int shift = -360; shift <= 360; shift += 360) {
            double worldMinLon = -180.0 + shift;
            double worldMaxLon = 180.0 + shift;
            if (worldMaxLon < minLon || worldMinLon > maxLon) {
                continue;
            }
            int dx1 = (int) Math.floor(mapRect.x + (worldMinLon - minLon) / lonSpan * mapRect.width);
            int dx2 = (int) Math.ceil(mapRect.x + (worldMaxLon - minLon) / lonSpan * mapRect.width);
            g2.drawImage(rgba, dx1, dy1, dx2, dy2, 0, 0, rgba.getWidth(), rgba.getHeight(), null);
        }

        if (oldInterp != null) {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterp);
        }
        g2.setClip(oldClip);
        return 1;
    }

    /**
     * Paints the ionosphere heatmap inside a single polar disc (called while the disc's circular clip is active).
     */
    public int paintPolarDiscHeatmap(
            Graphics2D g2,
            GnssIonosphereService service,
            boolean perWindowVisible,
            long simEpochMillis,
            int poleSign,
            int discCx,
            int discCy,
            int radius,
            int projCx,
            int projCy,
            double maxAng) {
        if (g2 == null || service == null || !perWindowVisible || !service.isMapOverlayEnabled() || radius <= 2) {
            return 0;
        }

        IonosphereMapMetric metric = service.getMapMetric();
        IonosphereBand band = service.getBand();
        SampledIonosphereGrid sampledGrid = service.getCurrentSampledGrid();
        IgsRotiMap rotiMap = service.getActivePolarRotiMap();
        if (metric == IonosphereMapMetric.IGS_ROTI_MAP) {
            if (rotiMap == null) {
                return 0;
            }
        } else if (sampledGrid == null) {
            return 0;
        }

        long activeUtc = resolveActiveUtcMillis(service, sampledGrid, rotiMap, metric, simEpochMillis);
        int alpha = clampAlpha(service.getHeatmapOpacity());
        int originX = discCx - radius;
        int originY = discCy - radius;
        int relProjX = projCx - discCx;
        int relProjY = projCy - discCy;

        SampledIonosphereGrid keyGrid = metric == IonosphereMapMetric.IGS_ROTI_MAP ? null : sampledGrid;
        IgsRotiMap keyRoti = metric == IonosphereMapMetric.IGS_ROTI_MAP ? rotiMap : null;
        IonosphereBand keyBand = metric == IonosphereMapMetric.SINGLE_FREQ_DELAY_M ? band : null;
        long keyUtc = metric == IonosphereMapMetric.IGS_ROTI_MAP ? activeUtc : 0L;

        PolarDiscCache existing = poleSign >= 0 ? northPolarCache : southPolarCache;
        if (existing != null && existing.matches(
                keyGrid, keyRoti, metric, keyBand, keyUtc, alpha, poleSign, radius, relProjX, relProjY, maxAng)) {
            polarDiscCacheHits++;
            if (existing.paintedPixels() > 0) {
                g2.drawImage(existing.image(), originX, originY, null);
            }
            return existing.paintedPixels();
        }

        int size = radius * 2 + 1;
        BufferedImage discImg = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        int rSq = radius * radius;
        int paintedPixels = 0;

        for (int py = 0; py < size; py++) {
            int dyDisc = py - radius;
            int dySq = dyDisc * dyDisc;
            int screenY = originY + py;
            for (int px = 0; px < size; px++) {
                int dxDisc = px - radius;
                if (dxDisc * dxDisc + dySq > rSq) {
                    continue;
                }
                int screenX = originX + px;
                double[] ll = J2dPolarEarthLabel.polarXYToLatLon(
                        screenX, screenY, poleSign, projCx, projCy, radius, maxAng);
                if (ll == null) {
                    continue;
                }
                double val = (metric == IonosphereMapMetric.IGS_ROTI_MAP)
                        ? rotiMap.sampleAtGeo(ll[0], ll[1], activeUtc)
                        : sampledGrid.interpolateMetric(metric, band, ll[0], ll[1]);
                int argb = argbForMetric(metric, val, alpha);
                if ((argb >>> 24) > 0) {
                    discImg.setRGB(px, py, argb);
                    paintedPixels++;
                }
            }
        }

        PolarDiscCache updated = new PolarDiscCache(
                keyGrid, keyRoti, metric, keyBand, keyUtc,
                alpha, poleSign, radius, relProjX, relProjY, maxAng, discImg, paintedPixels);
        if (poleSign >= 0) {
            northPolarCache = updated;
        } else {
            southPolarCache = updated;
        }
        if (paintedPixels > 0) {
            g2.drawImage(discImg, originX, originY, null);
        }
        return paintedPixels;
    }

    public int getPolarDiscCacheHits() {
        return polarDiscCacheHits;
    }

    /**
     * Paints observer Ionospheric Pierce Point (IPP) rings and PRN labels above the heatmap
     * when {@link GnssIonosphereService#isShowIpps()} is enabled.
     */
    public int paintObserverIpps(
            Graphics2D g2,
            GnssIonosphereService service,
            boolean perWindowVisible,
            Rectangle clipRect,
            BiFunction<Double, Double, int[]> projector) {
        if (g2 == null || service == null || projector == null
                || !perWindowVisible || !service.isMapOverlayEnabled() || !service.isShowIpps()) {
            return 0;
        }
        ObserverIonosphereAnalysis analysis = service.getActiveObserverAnalysis();
        if (analysis == null || analysis.ippSamples().isEmpty()) {
            return 0;
        }

        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Stroke oldStroke = g2.getStroke();
        Font oldFont = g2.getFont();
        Color oldColor = g2.getColor();

        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Font prnFont = oldFont.deriveFont(Font.BOLD, 9.5f);
        g2.setFont(prnFont);

        int painted = 0;
        for (SatelliteIppSample sample : analysis.ippSamples()) {
            if (sample == null || !Double.isFinite(sample.ippLatDeg()) || !Double.isFinite(sample.ippLonDeg())) {
                continue;
            }
            int[] pt = projector.apply(sample.ippLatDeg(), sample.ippLonDeg());
            if (pt == null || pt.length < 2) {
                continue;
            }
            if (clipRect != null && !clipRect.contains(pt[0], pt[1])) {
                continue;
            }

            int cx = pt[0];
            int cy = pt[1];
            Color ringColor = Double.isFinite(sample.vtecAtIppTecu())
                    ? new Color(argbForMetric(IonosphereMapMetric.VTEC_TECU, sample.vtecAtIppTecu(), 245), true)
                    : IPP_FALLBACK_COLOR;

            g2.setStroke(new BasicStroke(2.8f));
            g2.setColor(PIN_OUTLINE);
            g2.drawOval(cx - 5, cy - 5, 10, 10);

            g2.setStroke(new BasicStroke(1.6f));
            g2.setColor(ringColor);
            g2.drawOval(cx - 5, cy - 5, 10, 10);
            g2.fillOval(cx - 1, cy - 1, 3, 3);

            if (sample.prnId() != null && !sample.prnId().isBlank()) {
                String tag = sample.prnId().trim();
                g2.setColor(PIN_OUTLINE);
                g2.drawString(tag, cx + 8, cy + 4);
                g2.setColor(Color.WHITE);
                g2.drawString(tag, cx + 7, cy + 3);
            }
            painted++;
        }

        g2.setColor(oldColor);
        g2.setFont(oldFont);
        g2.setStroke(oldStroke);
        if (oldAA != null) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
        }
        return painted;
    }

    /**
     * Paints a compact color-scale and source-provenance legend, shifting cleanly above the DOP
     * legend when {@code dopLegendAlsoVisible} is {@code true}.
     */
    public void paintColorScaleAndProvenanceLegend(
            Graphics2D g2,
            GnssIonosphereService service,
            boolean perWindowVisible,
            boolean dopLegendAlsoVisible,
            Rectangle clipRect) {
        if (g2 == null || service == null || !perWindowVisible || !service.isMapOverlayEnabled()
                || clipRect == null || clipRect.width < 180 || clipRect.height < 80) {
            this.lastLegendBounds = null;
            return;
        }

        IonosphereMapMetric metric = service.getMapMetric() != null
                ? service.getMapMetric() : IonosphereMapMetric.VTEC_TECU;
        IonosphereBand band = service.getBand() != null
                ? service.getBand() : IonosphereBand.L1_E1;
        SampledIonosphereGrid sampledGrid = service.getCurrentSampledGrid();
        IgsRotiMap rotiMap = service.getActivePolarRotiMap();
        IonosphereProvenance prov = service.getCurrentProvenance();
        if (prov == null) {
            prov = IonosphereProvenance.offline();
        }

        String title = legendTitle(metric, band);
        String[] swatchLabels = legendSwatchLabels(metric);
        Color[] swatchColors = legendSwatchColors(metric);

        String primaryBadge = prov.trainingScenario()
                ? "TRAINING"
                : (prov.cached() ? "Cached" : null);
        Color primaryBadgeColor = prov.trainingScenario() ? BADGE_TRAINING : BADGE_CACHED;

        String modeBadge;
        if (metric == IonosphereMapMetric.IGS_ROTI_MAP) {
            modeBadge = rotiMap != null ? "Exact" : "Offline";
        } else {
            modeBadge = sampledGrid != null ? sampledGrid.epochModeLabel() : prov.mapEpochMode();
        }

        long legendUtc = resolveLegendUtcMillis(service, sampledGrid, rotiMap, metric);
        String utcStr = legendUtc > 0 ? UTC_EPOCH_FMT.format(Instant.ofEpochMilli(legendUtc)) : "No epoch";
        String sourceDetail = buildLegendSourceDetail(metric, prov, utcStr);

        Font oldFont = g2.getFont();
        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Shape oldClip = g2.getClip();
        Color oldColor = g2.getColor();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        Font dopMeasureFont = oldFont.deriveFont(Font.PLAIN, 10f);
        FontMetrics fmDop = g2.getFontMetrics(dopMeasureFont);
        int dopBoxH = fmDop.getHeight() + 8;

        Font titleFont = oldFont.deriveFont(Font.BOLD, 10f);
        Font labelFont = oldFont.deriveFont(Font.PLAIN, 10f);
        Font badgeFont = oldFont.deriveFont(Font.BOLD, 9f);
        Font provFont = oldFont.deriveFont(Font.PLAIN, 9.5f);

        FontMetrics fmTitle = g2.getFontMetrics(titleFont);
        FontMetrics fmLabel = g2.getFontMetrics(labelFont);
        FontMetrics fmBadge = g2.getFontMetrics(badgeFont);
        FontMetrics fmProv = g2.getFontMetrics(provFont);

        int sw = 9;
        int gap = 5;
        int row1W = fmTitle.stringWidth(title + ": ");
        for (String lbl : swatchLabels) {
            row1W += sw + 3 + fmLabel.stringWidth(lbl) + gap;
        }

        int row2W = 0;
        if (primaryBadge != null) {
            row2W += fmBadge.stringWidth(primaryBadge) + 10 + 4;
        }
        row2W += fmBadge.stringWidth(modeBadge) + 10 + 5;
        row2W += fmProv.stringWidth(sourceDetail);

        int boxW = Math.min(clipRect.width - 16, Math.max(row1W, row2W) + 14);
        int row1H = Math.max(fmTitle.getHeight(), sw);
        int row2H = Math.max(fmBadge.getHeight() + 2, fmProv.getHeight());
        int boxH = row1H + row2H + 12;

        int dopTopY = clipRect.y + clipRect.height - dopBoxH - 22;
        int y = dopLegendAlsoVisible
                ? (dopTopY - boxH - 6)
                : (clipRect.y + clipRect.height - boxH - 22);
        y = Math.max(clipRect.y + 6, y);
        int x = Math.max(clipRect.x + 6, clipRect.x + clipRect.width - boxW - 10);

        Rectangle box = new Rectangle(x, y, boxW, boxH);
        this.lastLegendBounds = box;

        g2.setColor(LEGEND_BG);
        g2.fill(new RoundRectangle2D.Double(x, y, boxW, boxH, 8, 8));
        g2.setColor(LEGEND_BORDER);
        g2.draw(new RoundRectangle2D.Double(x, y, boxW, boxH, 8, 8));

        g2.clip(new RoundRectangle2D.Double(x + 1, y + 1, Math.max(1, boxW - 2), Math.max(1, boxH - 2), 7, 7));

        // Row 1: Metric + Units + Color Swatches
        int curX = x + 7;
        int row1Top = y + 4;
        int textY1 = row1Top + fmTitle.getAscent();
        g2.setFont(titleFont);
        g2.setColor(Color.WHITE);
        g2.drawString(title + ":", curX, textY1);
        curX += fmTitle.stringWidth(title + ": ");

        g2.setFont(labelFont);
        for (int i = 0; i < swatchLabels.length; i++) {
            g2.setColor(swatchColors[i]);
            g2.fillRect(curX, row1Top + (row1H - sw) / 2, sw, sw);
            curX += sw + 3;
            g2.setColor(Color.WHITE);
            g2.drawString(swatchLabels[i], curX, textY1);
            curX += fmLabel.stringWidth(swatchLabels[i]) + gap;
        }

        // Row 2: Status Pills + Source + Baseline + UTC Epoch
        curX = x + 7;
        int row2Top = row1Top + row1H + 3;
        int pillH = fmBadge.getHeight() + 2;
        int pillTextY = row2Top + fmBadge.getAscent() + 1;

        if (primaryBadge != null) {
            int pw = fmBadge.stringWidth(primaryBadge) + 8;
            g2.setColor(primaryBadgeColor);
            g2.fill(new RoundRectangle2D.Double(curX, row2Top, pw, pillH, 6, 6));
            g2.setFont(badgeFont);
            g2.setColor(Color.WHITE);
            g2.drawString(primaryBadge, curX + 4, pillTextY);
            curX += pw + 4;
        }

        int mw = fmBadge.stringWidth(modeBadge) + 8;
        g2.setColor(BADGE_MODE);
        g2.fill(new RoundRectangle2D.Double(curX, row2Top, mw, pillH, 6, 6));
        g2.setFont(badgeFont);
        g2.setColor(Color.WHITE);
        g2.drawString(modeBadge, curX + 4, pillTextY);
        curX += mw + 5;

        g2.setFont(provFont);
        g2.setColor(new Color(220, 226, 234));
        g2.drawString(sourceDetail, curX, row2Top + fmProv.getAscent() + 1);

        g2.setClip(oldClip);
        g2.setColor(oldColor);
        g2.setFont(oldFont);
        if (oldAA != null) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
        }
    }

    public Rectangle getLastLegendBounds() {
        return lastLegendBounds != null ? new Rectangle(lastLegendBounds) : null;
    }

    /**
     * Formats an HTML cursor readout tooltip showing interpolated VTEC, selected band delay (m),
     * ΔTEC, and active source provenance, or returns {@code null} when hidden/unavailable.
     */
    public String formatHoverTooltip(
            GnssIonosphereService service,
            boolean perWindowVisible,
            double latDeg,
            double lonDeg) {
        if (service == null || !perWindowVisible || !service.isMapOverlayEnabled()
                || !Double.isFinite(latDeg) || !Double.isFinite(lonDeg)) {
            return null;
        }

        IonosphereMapMetric metric = service.getMapMetric() != null
                ? service.getMapMetric() : IonosphereMapMetric.VTEC_TECU;
        IonosphereBand band = service.getBand() != null
                ? service.getBand() : IonosphereBand.L1_E1;
        SampledIonosphereGrid sampledGrid = service.getCurrentSampledGrid();
        IgsRotiMap rotiMap = service.getActivePolarRotiMap();
        if (sampledGrid == null && rotiMap == null) {
            return null;
        }

        IonosphereProvenance prov = service.getCurrentProvenance();
        if (prov == null) {
            prov = IonosphereProvenance.offline();
        }

        String ns = latDeg >= 0.0 ? "N" : "S";
        String ew = lonDeg >= 0.0 ? "E" : "W";
        StringBuilder sb = new StringBuilder();
        sb.append("<html><b>Ionosphere</b> (")
                .append(String.format(Locale.US, "%.2f\u00B0%s, %.2f\u00B0%s",
                        Math.abs(latDeg), ns, Math.abs(lonDeg), ew))
                .append(")");
        if (prov.trainingScenario()) {
            sb.append(" [TRAINING]");
        } else if (prov.cached()) {
            sb.append(" [Cached]");
        }

        if (sampledGrid != null) {
            double vtec = sampledGrid.interpolateVtec(latDeg, lonDeg);
            double delayM = band.delayMetersForTecu(vtec);
            double anom = sampledGrid.interpolateAnomaly(latDeg, lonDeg);
            double rms = sampledGrid.interpolateRms(latDeg, lonDeg);

            String vtecStr = Double.isFinite(vtec) ? String.format(Locale.US, "%.1f TECU", vtec) : "N/A";
            String delayStr = Double.isFinite(delayM) ? String.format(Locale.US, "%.2f m", delayM) : "N/A";
            String anomStr = Double.isFinite(anom) ? String.format(Locale.US, "%+.1f TECU", anom) : "N/A";

            sb.append("<br/>VTEC: <b>").append(vtecStr).append("</b>")
                    .append(" &middot; ").append(escapeHtml(band.getShortLabel()))
                    .append(" Delay: <b>").append(delayStr).append("</b>");
            sb.append("<br/>\u0394TEC: <b>").append(anomStr).append("</b>");
            if (Double.isFinite(rms)) {
                sb.append(" &middot; RMS: ").append(String.format(Locale.US, "%.1f TECU", rms));
            }
        }

        if (metric == IonosphereMapMetric.IGS_ROTI_MAP && rotiMap != null) {
            long activeUtc = resolveActiveUtcMillis(
                    service, sampledGrid, rotiMap, metric, service.getActiveEpochMillis());
            double roti = rotiMap.sampleAtGeo(latDeg, lonDeg, activeUtc);
            String rotiStr = Double.isFinite(roti)
                    ? String.format(Locale.US, "%.2f TECU/min", roti)
                    : "Outside polar coverage";
            sb.append("<br/>IGS Polar ROTI: <b>").append(rotiStr).append("</b>");
        }

        String activeSource = (metric == IonosphereMapMetric.IGS_ROTI_MAP && rotiMap != null)
                ? prov.polarRotiSourceLabel()
                : prov.mapSourceLabel();
        String modeStr = (metric == IonosphereMapMetric.IGS_ROTI_MAP)
                ? (rotiMap != null ? "Exact" : prov.mapEpochMode())
                : (sampledGrid != null ? sampledGrid.epochModeLabel() : prov.mapEpochMode());
        long utc = resolveLegendUtcMillis(service, sampledGrid, rotiMap, metric);
        String utcStr = utc > 0 ? UTC_EPOCH_FMT.format(Instant.ofEpochMilli(utc)) : "";

        sb.append("<br/>Source: ").append(escapeHtml(activeSource))
                .append(" (").append(escapeHtml(modeStr)).append(")");
        if (!utcStr.isEmpty()) {
            sb.append(" &middot; ").append(utcStr);
        }
        sb.append("</html>");
        return sb.toString();
    }

    private BufferedImage getOrRenderRgba(
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            IonosphereBand band,
            double opacity,
            long activeUtc) {
        SampledIonosphereGrid keyGrid = metric == IonosphereMapMetric.IGS_ROTI_MAP ? null : sampledGrid;
        IgsRotiMap keyRoti = metric == IonosphereMapMetric.IGS_ROTI_MAP ? rotiMap : null;
        IonosphereBand keyBand = metric == IonosphereMapMetric.SINGLE_FREQ_DELAY_M ? band : null;
        long keyUtc = metric == IonosphereMapMetric.IGS_ROTI_MAP ? activeUtc : 0L;

        if (this.cachedGrid == keyGrid
                && this.cachedRotiMap == keyRoti
                && this.cachedMetric == metric
                && this.cachedBand == keyBand
                && this.cachedRotiUtcMillis == keyUtc
                && Math.abs(this.cachedOpacity - opacity) < 1e-4
                && this.cachedRgbaImage != null) {
            return this.cachedRgbaImage;
        }
        BufferedImage rendered = renderGlobalRgbaImage(sampledGrid, rotiMap, metric, band, opacity, activeUtc);
        if (rendered == null) {
            return null;
        }
        this.cachedGrid = keyGrid;
        this.cachedRotiMap = keyRoti;
        this.cachedMetric = metric;
        this.cachedBand = keyBand;
        this.cachedRotiUtcMillis = keyUtc;
        this.cachedOpacity = opacity;
        this.cachedRgbaImage = rendered;
        return rendered;
    }

    private static long resolveActiveUtcMillis(
            GnssIonosphereService service,
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            long simEpochMillis) {
        if (metric == IonosphereMapMetric.IGS_ROTI_MAP) {
            long svcEpoch = service.getActiveEpochMillis();
            if (svcEpoch > 0) {
                return svcEpoch;
            }
            if (simEpochMillis > 0) {
                return simEpochMillis;
            }
            return rotiMap != null ? rotiMap.getEpochMillis() : 0L;
        }
        if (sampledGrid != null) {
            return sampledGrid.effectiveEpochMillis();
        }
        long svcEpoch = service.getActiveEpochMillis();
        return svcEpoch > 0 ? svcEpoch : Math.max(0L, simEpochMillis);
    }

    private static long resolveLegendUtcMillis(
            GnssIonosphereService service,
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric) {
        if (metric == IonosphereMapMetric.IGS_ROTI_MAP && rotiMap != null) {
            return rotiMap.getEpochMillis();
        }
        if (sampledGrid != null) {
            return sampledGrid.effectiveEpochMillis();
        }
        return service.getActiveEpochMillis();
    }

    private static String legendTitle(IonosphereMapMetric metric, IonosphereBand band) {
        return switch (metric) {
            case VTEC_TECU -> "Vertical TEC (TECU)";
            case SINGLE_FREQ_DELAY_M -> band.getShortLabel() + " Delay (m)";
            case TEC_ANOMALY_TECU -> "TEC Anomaly (\u0394TEC) (TECU)";
            case VTEC_RMS_TECU -> "VTEC RMS (TECU)";
            case IGS_ROTI_MAP -> "IGS Polar ROTI (TECU/min)";
        };
    }

    private static String[] legendSwatchLabels(IonosphereMapMetric metric) {
        return switch (metric) {
            case VTEC_TECU -> new String[]{"0", "30", "60", "90", "120+"};
            case SINGLE_FREQ_DELAY_M -> new String[]{"0", "3", "8", "15", "25+"};
            case TEC_ANOMALY_TECU -> new String[]{"-30", "-10", "0", "+15", "+40+"};
            case VTEC_RMS_TECU -> new String[]{"0", "2", "5", "10", "15+"};
            case IGS_ROTI_MAP -> new String[]{"0.0", "0.25", "0.5", "1.0", "2.0+"};
        };
    }

    private static Color[] legendSwatchColors(IonosphereMapMetric metric) {
        return switch (metric) {
            case VTEC_TECU -> new Color[]{
                new Color(argbForMetric(metric, 0.0, 235), true),
                new Color(argbForMetric(metric, 30.0, 235), true),
                new Color(argbForMetric(metric, 60.0, 235), true),
                new Color(argbForMetric(metric, 90.0, 235), true),
                new Color(argbForMetric(metric, 120.0, 235), true)
            };
            case SINGLE_FREQ_DELAY_M -> new Color[]{
                new Color(argbForMetric(metric, 0.0, 235), true),
                new Color(argbForMetric(metric, 3.0, 235), true),
                new Color(argbForMetric(metric, 8.0, 235), true),
                new Color(argbForMetric(metric, 15.0, 235), true),
                new Color(argbForMetric(metric, 25.0, 235), true)
            };
            case TEC_ANOMALY_TECU -> new Color[]{
                new Color(argbForMetric(metric, -30.0, 235), true),
                new Color(argbForMetric(metric, -10.0, 235), true),
                new Color(40, 46, 56, 200),
                new Color(argbForMetric(metric, 15.0, 235), true),
                new Color(argbForMetric(metric, 40.0, 235), true)
            };
            case VTEC_RMS_TECU -> new Color[]{
                new Color(argbForMetric(metric, 0.0, 235), true),
                new Color(argbForMetric(metric, 2.0, 235), true),
                new Color(argbForMetric(metric, 5.0, 235), true),
                new Color(argbForMetric(metric, 10.0, 235), true),
                new Color(argbForMetric(metric, 15.0, 235), true)
            };
            case IGS_ROTI_MAP -> new Color[]{
                new Color(argbForMetric(metric, 0.0, 235), true),
                new Color(argbForMetric(metric, 0.25, 235), true),
                new Color(argbForMetric(metric, 0.5, 235), true),
                new Color(argbForMetric(metric, 1.0, 235), true),
                new Color(argbForMetric(metric, 2.0, 235), true)
            };
        };
    }

    private static String buildLegendSourceDetail(
            IonosphereMapMetric metric,
            IonosphereProvenance prov,
            String utcStr) {
        return switch (metric) {
            case TEC_ANOMALY_TECU -> prov.mapSourceLabel()
                    + " \u2022 Baseline: " + prov.anomalyBaselineLabel()
                    + " \u2022 " + utcStr;
            case IGS_ROTI_MAP -> prov.polarRotiSourceLabel()
                    + " (MLAT/MLT\u2192Geo) \u2022 " + utcStr;
            default -> prov.mapSourceLabel() + " \u2022 " + utcStr;
        };
    }

    private static int interpolateStopColor(double value, double[] stops, Color[] colors, int alpha) {
        if (value <= stops[0]) {
            return packArgb(colors[0], alpha);
        }
        int last = stops.length - 1;
        if (value >= stops[last]) {
            return packArgb(colors[last], alpha);
        }
        for (int i = 0; i < last; i++) {
            if (value <= stops[i + 1]) {
                double t = (value - stops[i]) / Math.max(1e-9, stops[i + 1] - stops[i]);
                int r = (int) Math.round(colors[i].getRed() + t * (colors[i + 1].getRed() - colors[i].getRed()));
                int g = (int) Math.round(colors[i].getGreen() + t * (colors[i + 1].getGreen() - colors[i].getGreen()));
                int b = (int) Math.round(colors[i].getBlue() + t * (colors[i + 1].getBlue() - colors[i].getBlue()));
                return ((alpha & 0xFF) << 24)
                        | ((r & 0xFF) << 16)
                        | ((g & 0xFF) << 8)
                        | (b & 0xFF);
            }
        }
        return packArgb(colors[last], alpha);
    }

    private static int packArgb(Color c, int alpha) {
        return ((alpha & 0xFF) << 24)
                | ((c.getRed() & 0xFF) << 16)
                | ((c.getGreen() & 0xFF) << 8)
                | (c.getBlue() & 0xFF);
    }

    private static int clampAlpha(double opacity) {
        double clamped = Double.isFinite(opacity) ? Math.max(0.0, Math.min(1.0, opacity)) : 0.45;
        return Math.max(0, Math.min(255, (int) Math.round(clamped * 255.0)));
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}

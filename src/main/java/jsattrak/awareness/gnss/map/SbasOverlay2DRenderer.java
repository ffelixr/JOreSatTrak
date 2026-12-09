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
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasCatalogSeed;
import jsattrak.awareness.gnss.sbas.SbasCoverageRegion;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.sbas.SbasProvenance;
import jsattrak.awareness.gnss.sbas.SbasRimsStation;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.analysis.SbasAvailabilityGrid;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasIgpPoint;
import jsattrak.gui.J2dPolarEarthLabel;

/**
 * Shared Java2D renderer for 2D Equirectangular and 2D Polar SBAS overlays:
 * regional coverage footprints, protection-level availability grid, IGP GIVE points,
 * RIMS/WRS ground beacons, GEO open-diamond badges (with MT 0 test slash),
 * stacked top-left provenance legend, and cursor hover tooltips.
 */
public class SbasOverlay2DRenderer {

    private static final Color LEGEND_BG = new Color(18, 22, 28, 212);
    private static final Color LEGEND_BORDER = new Color(255, 255, 255, 80);
    private static final Color PIN_OUTLINE = new Color(10, 14, 20, 235);
    private static final Color LABEL_BG = new Color(18, 22, 28, 195);
    private static final Color BADGE_TRAINING = new Color(217, 119, 6);
    private static final Color BADGE_CACHED = new Color(37, 99, 235);
    private static final Color BADGE_SYSTEM = new Color(55, 65, 81);
    private static final Color COLOR_DEGRADED = new Color(0xFA, 0x8C, 0x16);
    private static final Color COLOR_ALERT_RED = new Color(0xE5, 0x48, 0x4D);
    private static final Color COLOR_IGP_GOOD = new Color(0x3F, 0xBF, 0x6A);
    private static final Color COLOR_IGP_MODERATE = new Color(0xFA, 0xDB, 0x14);
    private static final Color COLOR_IGP_UNMON = new Color(0x8C, 0x95, 0xA6);

    private static final double EARTH_RADIUS_KM = 6371.0088;
    private static final double POLAR_EDGE_SUBDIVIDE_DEG = 5.0;

    private record RenderedMarker(
            int px,
            int py,
            SbasGeoSatellite geo,
            SbasRimsStation rims) {
    }

    private record PolarDiscCache(
            SbasAvailabilityGrid grid,
            SbasAlertLimitProfile profile,
            int alpha,
            int poleSign,
            int radius,
            int offsetX,
            int offsetY,
            double maxAng,
            BufferedImage image,
            int paintedPixels) {
        boolean matches(
                SbasAvailabilityGrid g,
                SbasAlertLimitProfile p,
                int a,
                int ps,
                int r,
                int ox,
                int oy,
                double ma) {
            return grid == g
                    && profile == p
                    && alpha == a
                    && poleSign == ps
                    && radius == r
                    && offsetX == ox
                    && offsetY == oy
                    && Double.compare(maxAng, ma) == 0;
        }
    }

    private record AvailabilityImageCache(
            SbasAvailabilityGrid grid,
            SbasAlertLimitProfile profile,
            double opacity,
            BufferedImage image) {
        boolean matches(SbasAvailabilityGrid g, SbasAlertLimitProfile p, double op) {
            return grid == g
                    && profile == p
                    && Math.abs(opacity - op) < 1e-4
                    && image != null;
        }
    }

    private volatile AvailabilityImageCache availabilityImageCache;

    private volatile PolarDiscCache northPolarCache;
    private volatile PolarDiscCache southPolarCache;

    private volatile List<RenderedMarker> lastEquirectangularMarkers = List.of();
    private volatile List<RenderedMarker> lastPolarMarkers = List.of();
    private volatile Rectangle lastLegendBounds;
    private volatile String lastLegendText = "";

    public static SbasListener createRepaintListener(JComponent target) {
        return new SbasListener() {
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
            public void onSbasDataChanged() {
                trigger();
            }

            @Override
            public void onMapOverlayStateChanged(boolean enabled) {
                trigger();
            }
        };
    }

    /**
     * Rasterizes {@link SbasAvailabilityGrid} against {@code profile} into a global ARGB
     * {@link BufferedImage} ({@code lonCols × latRows}, row 0 at +90° North, col 0 at -180° West).
     * Shared by 2D, 2D Polar, and 3D WorldWind surface layers.
     */
    public static BufferedImage renderAvailabilityRgba(
            SbasAvailabilityGrid grid,
            SbasAlertLimitProfile profile,
            double opacity) {
        if (grid == null) {
            return null;
        }
        SbasAlertLimitProfile effectiveProfile = profile != null ? profile : grid.getProfile();
        return grid.renderRgbaImage(effectiveProfile, opacity);
    }

    public void clearEquirectangular() {
        this.lastEquirectangularMarkers = List.of();
    }

    public void clearPolar() {
        this.lastPolarMarkers = List.of();
    }

    /**
     * Paints the full SBAS equirectangular overlay (availability grid, coverage footprints,
     * IGP grid points, RIMS/WRS beacons, and GEO badges).
     */
    public int paintEquirectangular(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            Rectangle mapRect,
            double minLon,
            double maxLon,
            double minLat,
            double maxLat) {
        if (!isVisible(g2, service, perWindowVisible)
                || mapRect == null || mapRect.width <= 0 || mapRect.height <= 0) {
            clearEquirectangular();
            return 0;
        }
        int count = paintEquirectangularUnderlay(
                g2, service, perWindowVisible, mapRect, minLon, maxLon, minLat, maxLat);
        count += paintEquirectangularMarkers(
                g2, service, perWindowVisible, mapRect, minLon, maxLon, minLat, maxLat);
        return count;
    }

    /**
     * Paints the availability grid heatmap and translucent coverage footprint polygons underneath
     * lat/lon grid lines and satellite ground tracks.
     */
    public int paintEquirectangularUnderlay(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            Rectangle mapRect,
            double minLon,
            double maxLon,
            double minLat,
            double maxLat) {
        if (!isVisible(g2, service, perWindowVisible)
                || mapRect == null || mapRect.width <= 0 || mapRect.height <= 0) {
            return 0;
        }

        Shape oldClip = g2.getClip();
        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Object oldInterp = g2.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
        Stroke oldStroke = g2.getStroke();
        Color oldColor = g2.getColor();

        g2.clip(mapRect);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int count = 0;
        double lonSpan = Math.max(1e-6, maxLon - minLon);
        double latSpan = Math.max(1e-6, maxLat - minLat);

        SbasAvailabilityGrid grid = service.getAvailabilityGrid();
        double opacity = service.getOverlayOpacity();
        if (grid != null && opacity > 0.0) {
            BufferedImage rgba = getOrRenderAvailabilityRgba(grid, service.getAlertLimitProfile(), opacity);
            if (rgba != null) {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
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
                    count++;
                }
            }
        }

        if (service.isShowCoverageFootprints()) {
            boolean gridActive = (grid != null);
            List<SbasCoverageRegion> regions = service.getCoverageRegions();
            for (SbasCoverageRegion region : regions) {
                if (paintEquirectangularRegion(
                        g2, region, opacity, gridActive, mapRect, minLon, maxLon, minLat, maxLat, lonSpan, latSpan)) {
                    count++;
                }
            }
        }

        g2.setColor(oldColor);
        g2.setStroke(oldStroke);
        if (oldInterp != null) {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterp);
        }
        if (oldAA != null) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
        }
        g2.setClip(oldClip);
        return count;
    }

    /**
     * Paints SBAS IGP grid points, RIMS/WRS beacons, and GEO badges onto an equirectangular map.
     */
    public int paintEquirectangularMarkers(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            Rectangle mapRect,
            double minLon,
            double maxLon,
            double minLat,
            double maxLat) {
        if (!isVisible(g2, service, perWindowVisible)
                || mapRect == null || mapRect.width <= 0 || mapRect.height <= 0) {
            clearEquirectangular();
            return 0;
        }

        Shape oldClip = g2.getClip();
        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Stroke oldStroke = g2.getStroke();
        Font oldFont = g2.getFont();
        Color oldColor = g2.getColor();

        g2.clip(mapRect);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        double lonSpan = Math.max(1e-6, maxLon - minLon);
        double latSpan = Math.max(1e-6, maxLat - minLat);
        List<RenderedMarker> hitList = new ArrayList<>();
        int painted = 0;

        if (service.isShowIgpGrid()) {
            for (SbasIgpPoint pt : collectActiveIgpPoints(service)) {
                int[] xy = projectEquirectangular(pt.latDeg(), pt.lonDeg(), mapRect, minLon, maxLon, minLat, maxLat, lonSpan, latSpan);
                if (xy != null) {
                    paintIgpMarker(g2, pt, xy[0], xy[1]);
                    painted++;
                }
            }
        }

        if (service.isShowRimsStations()) {
            for (SbasRimsStation rims : service.getRimsStations()) {
                int[] xy = projectEquirectangular(rims.latDeg(), rims.lonDeg(), mapRect, minLon, maxLon, minLat, maxLat, lonSpan, latSpan);
                if (xy != null) {
                    paintRimsMarker(g2, rims, xy[0], xy[1]);
                    hitList.add(new RenderedMarker(xy[0], xy[1], null, rims));
                    painted++;
                }
            }
        }

        for (SbasGeoSatellite geo : service.getGeoSatellites(service.getSelectedSystem())) {
            int[] xy = projectEquirectangular(geo.geodeticLatDeg(), geo.geodeticLonDeg(), mapRect, minLon, maxLon, minLat, maxLat, lonSpan, latSpan);
            if (xy != null) {
                paintGeoBadge(g2, geo, xy[0], xy[1], oldFont);
                hitList.add(new RenderedMarker(xy[0], xy[1], geo, null));
                painted++;
            }
        }

        this.lastEquirectangularMarkers = List.copyOf(hitList);

        g2.setColor(oldColor);
        g2.setFont(oldFont);
        g2.setStroke(oldStroke);
        if (oldAA != null) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
        }
        g2.setClip(oldClip);
        return painted;
    }

    /**
     * Paints the complete SBAS overlay onto a single polar disc.
     */
    public int paintPolar(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            int poleSign,
            int discCx,
            int discCy,
            int radius,
            int projCx,
            int projCy,
            double maxAng) {
        if (!isVisible(g2, service, perWindowVisible) || radius <= 2) {
            clearPolar();
            return 0;
        }
        Shape oldClip = g2.getClip();
        Ellipse2D.Double discClip = new Ellipse2D.Double(discCx - radius, discCy - radius, 2.0 * radius, 2.0 * radius);
        g2.clip(discClip);
        int count = paintPolarDiscUnderlay(
                g2, service, perWindowVisible, poleSign, discCx, discCy, radius, projCx, projCy, maxAng);
        g2.setClip(oldClip);

        int[][] singleDisc = new int[][] { { poleSign, discCx, discCy, radius } };
        double panXNorm = radius > 0 ? (projCx - discCx) / (double) radius : 0.0;
        double panYNorm = radius > 0 ? (projCy - discCy) / (double) radius : 0.0;
        count += paintPolarMarkers(g2, service, perWindowVisible, singleDisc, maxAng, panXNorm, panYNorm);
        return count;
    }

    /**
     * Paints the availability grid and coverage footprints inside a single polar disc
     * (called while the disc's circular clip is active).
     */
    public int paintPolarDiscUnderlay(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            int poleSign,
            int discCx,
            int discCy,
            int radius,
            int projCx,
            int projCy,
            double maxAng) {
        if (!isVisible(g2, service, perWindowVisible) || radius <= 2) {
            return 0;
        }

        int count = 0;
        SbasAvailabilityGrid grid = service.getAvailabilityGrid();
        double opacity = service.getOverlayOpacity();
        if (grid != null && opacity > 0.0) {
            count += paintPolarDiscAvailability(
                    g2, grid, service.getAlertLimitProfile(), opacity, poleSign, discCx, discCy, radius, projCx, projCy, maxAng);
        }

        if (service.isShowCoverageFootprints()) {
            Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
            Stroke oldStroke = g2.getStroke();
            Color oldColor = g2.getColor();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            boolean gridActive = (grid != null);
            for (SbasCoverageRegion region : service.getCoverageRegions()) {
                if (paintPolarRegion(
                        g2, region, opacity, gridActive, poleSign, projCx, projCy, radius, maxAng)) {
                    count++;
                }
            }

            g2.setColor(oldColor);
            g2.setStroke(oldStroke);
            if (oldAA != null) {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
            }
        }
        return count;
    }

    /**
     * Paints SBAS IGP grid points, RIMS/WRS beacons, and GEO badges across active polar discs.
     */
    public int paintPolarMarkers(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            int[][] discs,
            double maxAng,
            double panXNorm,
            double panYNorm) {
        if (!isVisible(g2, service, perWindowVisible) || discs == null || discs.length == 0) {
            clearPolar();
            return 0;
        }

        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Shape oldClip = g2.getClip();
        Stroke oldStroke = g2.getStroke();
        Font oldFont = g2.getFont();
        Color oldColor = g2.getColor();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        List<RenderedMarker> hitList = new ArrayList<>();
        int painted = 0;

        for (int[] disc : discs) {
            int discCx = disc[1];
            int discCy = disc[2];
            int radius = disc[3];
            if (radius <= 0) {
                continue;
            }
            Shape discClip = new Ellipse2D.Double(
                    discCx - radius - 1.0, discCy - radius - 1.0,
                    2.0 * radius + 2.0, 2.0 * radius + 2.0);
            g2.setClip(oldClip);
            g2.clip(discClip);

            if (service.isShowIgpGrid()) {
                for (SbasIgpPoint pt : collectActiveIgpPoints(service)) {
                    int[] xy = projectToSinglePolarDisc(pt.latDeg(), pt.lonDeg(), disc, discs.length, maxAng, panXNorm, panYNorm);
                    if (xy != null) {
                        paintIgpMarker(g2, pt, xy[0], xy[1]);
                        painted++;
                    }
                }
            }

            if (service.isShowRimsStations()) {
                for (SbasRimsStation rims : service.getRimsStations()) {
                    int[] xy = projectToSinglePolarDisc(rims.latDeg(), rims.lonDeg(), disc, discs.length, maxAng, panXNorm, panYNorm);
                    if (xy != null) {
                        paintRimsMarker(g2, rims, xy[0], xy[1]);
                        hitList.add(new RenderedMarker(xy[0], xy[1], null, rims));
                        painted++;
                    }
                }
            }

            for (SbasGeoSatellite geo : service.getGeoSatellites(service.getSelectedSystem())) {
                int[] xy = projectToSinglePolarDisc(geo.geodeticLatDeg(), geo.geodeticLonDeg(), disc, discs.length, maxAng, panXNorm, panYNorm);
                if (xy != null) {
                    paintGeoBadge(g2, geo, xy[0], xy[1], oldFont);
                    hitList.add(new RenderedMarker(xy[0], xy[1], geo, null));
                    painted++;
                }
            }
        }

        this.lastPolarMarkers = List.copyOf(hitList);

        g2.setClip(oldClip);
        g2.setColor(oldColor);
        g2.setFont(oldFont);
        g2.setStroke(oldStroke);
        if (oldAA != null) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
        }
        return painted;
    }

    /**
     * Paints a compact top-left SBAS status and source-provenance legend, shifting downward by
     * {@code extraTopOffsetPx} so it stacks cleanly below other top-left elements without
     * overlapping DOP (bottom-right), Ionosphere (bottom-right), or Constellation (bottom-left) legends.
     */
    public void paintProvenanceLegend(
            Graphics2D g2,
            GnssSbasService service,
            boolean perWindowVisible,
            int extraTopOffsetPx,
            Rectangle clipRect) {
        if (!isVisible(g2, service, perWindowVisible)
                || clipRect == null || clipRect.width < 180 || clipRect.height < 80) {
            this.lastLegendBounds = null;
            this.lastLegendText = "";
            return;
        }

        SbasProvenance prov = service.getCurrentProvenance();
        if (prov == null) {
            prov = SbasProvenance.offline();
        }
        SbasSystem sys = service.getSelectedSystem();
        SbasAlertLimitProfile profile = service.getAlertLimitProfile() != null
                ? service.getAlertLimitProfile()
                : SbasAlertLimitProfile.LPV_200;

        String sysLabel = sys != null ? sys.displayName() : "All SBAS";
        String title = "SBAS (" + sysLabel + " \u2022 " + profile.displayName() + ")";
        String primaryBadge = prov.trainingScenario()
                ? "TRAINING"
                : (prov.cached() ? "Cached" : null);
        Color primaryBadgeColor = prov.trainingScenario() ? BADGE_TRAINING : BADGE_CACHED;
        String detailLine = prov.mapBadgeSummary();

        Font oldFont = g2.getFont();
        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Shape oldClip = g2.getClip();
        Color oldColor = g2.getColor();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        Font titleFont = oldFont.deriveFont(Font.BOLD, 10f);
        Font labelFont = oldFont.deriveFont(Font.PLAIN, 9.5f);
        Font badgeFont = oldFont.deriveFont(Font.BOLD, 9f);

        FontMetrics fmTitle = g2.getFontMetrics(titleFont);
        FontMetrics fmLabel = g2.getFontMetrics(labelFont);
        FontMetrics fmBadge = g2.getFontMetrics(badgeFont);

        String[] swatchLabels = new String[] { "Pass", "Tight", "Exceed" };
        Color[] swatchColors = new Color[] {
            new Color(0x1B, 0x8A, 0x5A),
            new Color(0xFA, 0xDB, 0x14),
            new Color(0xE5, 0x48, 0x4D)
        };

        int sw = 8;
        int gap = 5;
        int row1W = fmBadge.stringWidth(sysLabel) + 10 + 5 + fmTitle.stringWidth(title + "  ");
        for (String lbl : swatchLabels) {
            row1W += sw + 3 + fmLabel.stringWidth(lbl) + gap;
        }

        int row2W = 0;
        if (primaryBadge != null) {
            row2W += fmBadge.stringWidth(primaryBadge) + 10 + 5;
        }
        row2W += fmLabel.stringWidth(detailLine);

        int boxW = Math.min(clipRect.width - 16, Math.max(row1W, row2W) + 14);
        int row1H = Math.max(fmTitle.getHeight(), fmBadge.getHeight() + 2);
        int row2H = Math.max(fmBadge.getHeight() + 2, fmLabel.getHeight());
        int boxH = row1H + row2H + 12;

        int x = clipRect.x + 8;
        int y = clipRect.y + 8 + Math.max(0, extraTopOffsetPx);
        int maxY = clipRect.y + clipRect.height - boxH - 6;
        if (maxY >= clipRect.y + 4) {
            y = Math.min(y, maxY);
        }

        Rectangle box = new Rectangle(x, y, boxW, boxH);
        this.lastLegendBounds = box;
        this.lastLegendText = (primaryBadge != null ? primaryBadge + " " : "") + title + " " + detailLine;

        g2.setColor(LEGEND_BG);
        g2.fill(new RoundRectangle2D.Double(x, y, boxW, boxH, 8, 8));
        g2.setColor(LEGEND_BORDER);
        g2.draw(new RoundRectangle2D.Double(x, y, boxW, boxH, 8, 8));

        g2.clip(new RoundRectangle2D.Double(x + 1, y + 1, Math.max(1, boxW - 2), Math.max(1, boxH - 2), 7, 7));

        // Row 1: System Pill + Title + Availability Swatches
        int curX = x + 7;
        int row1Top = y + 4;
        int pillH = fmBadge.getHeight() + 2;
        int sysW = fmBadge.stringWidth(sysLabel) + 8;
        Color sysColor = sys != null ? new Color(sys.accentColorRgb()) : BADGE_SYSTEM;
        g2.setColor(sysColor);
        g2.fill(new RoundRectangle2D.Double(curX, row1Top, sysW, pillH, 6, 6));
        g2.setFont(badgeFont);
        g2.setColor(Color.WHITE);
        g2.drawString(sysLabel, curX + 4, row1Top + fmBadge.getAscent() + 1);
        curX += sysW + 5;

        int textY1 = row1Top + fmTitle.getAscent() + 1;
        g2.setFont(titleFont);
        g2.setColor(Color.WHITE);
        g2.drawString(title, curX, textY1);
        curX += fmTitle.stringWidth(title + "  ");

        g2.setFont(labelFont);
        for (int i = 0; i < swatchLabels.length; i++) {
            g2.setColor(swatchColors[i]);
            g2.fillRect(curX, row1Top + (row1H - sw) / 2, sw, sw);
            curX += sw + 3;
            g2.setColor(new Color(225, 231, 239));
            g2.drawString(swatchLabels[i], curX, textY1);
            curX += fmLabel.stringWidth(swatchLabels[i]) + gap;
        }

        // Row 2: Status Badge (TRAINING / Cached) + Provenance Summary
        curX = x + 7;
        int row2Top = row1Top + row1H + 3;
        if (primaryBadge != null) {
            int pw = fmBadge.stringWidth(primaryBadge) + 8;
            g2.setColor(primaryBadgeColor);
            g2.fill(new RoundRectangle2D.Double(curX, row2Top, pw, pillH, 6, 6));
            g2.setFont(badgeFont);
            g2.setColor(Color.WHITE);
            g2.drawString(primaryBadge, curX + 4, row2Top + fmBadge.getAscent() + 1);
            curX += pw + 5;
        }

        g2.setFont(labelFont);
        g2.setColor(new Color(220, 226, 234));
        g2.drawString(detailLine, curX, row2Top + fmLabel.getAscent() + 1);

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

    public String getLastLegendText() {
        return lastLegendText;
    }

    /**
     * Checks whether the cursor is near a rendered GEO or RIMS marker and sets an HTML tooltip.
     */
    public boolean updateHoverTooltip(
            JComponent target,
            int x,
            int y,
            double hitRadiusPx,
            GnssSbasService service,
            boolean perWindowVisible,
            boolean polar) {
        if (target == null || service == null || !perWindowVisible || !service.isMapOverlayEnabled()) {
            return false;
        }
        List<RenderedMarker> candidates = polar ? lastPolarMarkers : lastEquirectangularMarkers;
        RenderedMarker best = null;
        double bestDist = hitRadiusPx;
        for (RenderedMarker m : candidates) {
            double d = Math.hypot(m.px() - x, m.py() - y);
            if (d <= bestDist) {
                bestDist = d;
                best = m;
            }
        }
        if (best == null) {
            return false;
        }
        if (best.geo() != null) {
            SbasGeoSatellite g = best.geo();
            StringBuilder sb = new StringBuilder();
            sb.append("<html><b>SBAS GEO PRN ").append(g.prn()).append("</b> (")
                    .append(escapeHtml(g.system().displayName())).append(")<br/>")
                    .append(escapeHtml(g.name())).append("<br/>Status: <b>")
                    .append(escapeHtml(g.status().displayName())).append("</b>");
            if (g.mt0TestMode()) {
                sb.append(" &middot; <font color='#E5484D'><b>MT 0 Test / Do Not Use</b></font>");
            }
            if (Double.isFinite(g.elevationDeg()) && Double.isFinite(g.azimuthDeg())) {
                sb.append("<br/>Az/El: ").append(String.format(Locale.US, "%.1f\u00B0 / %.1f\u00B0",
                        g.azimuthDeg(), g.elevationDeg()));
            }
            if (!g.statusDetail().isBlank()) {
                sb.append("<br/>").append(escapeHtml(g.statusDetail()));
            }
            sb.append("</html>");
            target.setToolTipText(sb.toString());
            return true;
        }
        if (best.rims() != null) {
            SbasRimsStation r = best.rims();
            String tip = "<html><b>" + escapeHtml(r.code()) + "</b> &middot; "
                    + escapeHtml(r.name()) + "<br/>"
                    + escapeHtml(r.system().displayName()) + " " + escapeHtml(r.role())
                    + " (" + escapeHtml(r.country()) + ")</html>";
            target.setToolTipText(tip);
            return true;
        }
        return false;
    }

    /**
     * Formats an HTML cursor readout tooltip summarizing covering SBAS system(s), service tier,
     * availability HPL/VPL (if computed), GEO count, and nearest RIMS station at {@code (latDeg, lonDeg)},
     * or returns {@code null} when disabled or outside active SBAS coverage.
     */
    public String formatHoverTooltip(
            GnssSbasService service,
            boolean perWindowVisible,
            double latDeg,
            double lonDeg) {
        if (service == null || !perWindowVisible || !service.isMapOverlayEnabled()
                || !Double.isFinite(latDeg) || !Double.isFinite(lonDeg)) {
            return null;
        }

        SbasSystem selected = service.getSelectedSystem();
        SbasCatalogSeed seed = service.getCatalogSeed();
        Map<SbasSystem, String> coveringTiers = new LinkedHashMap<>();
        if (seed != null) {
            if (selected != null) {
                seed.highestTierAt(selected, latDeg, lonDeg)
                        .ifPresent(tier -> coveringTiers.put(selected, tier));
            } else {
                for (SbasSystem sys : SbasSystem.values()) {
                    seed.highestTierAt(sys, latDeg, lonDeg)
                            .ifPresent(tier -> coveringTiers.put(sys, tier));
                }
            }
        }

        SbasAvailabilityGrid grid = service.getAvailabilityGrid();
        boolean hasGridCell = grid != null && grid.isAvailableAt(latDeg, lonDeg);
        if (coveringTiers.isEmpty() && !hasGridCell) {
            return null;
        }

        SbasSystem summarySystem = selected != null
                ? selected
                : (coveringTiers.isEmpty() ? null : coveringTiers.keySet().iterator().next());
        SbasAlertLimitProfile profile = service.getAlertLimitProfile() != null
                ? service.getAlertLimitProfile()
                : SbasAlertLimitProfile.LPV_200;
        SbasProvenance prov = service.getCurrentProvenance();
        if (prov == null) {
            prov = SbasProvenance.offline();
        }

        String ns = latDeg >= 0.0 ? "N" : "S";
        String ew = lonDeg >= 0.0 ? "E" : "W";
        StringBuilder sb = new StringBuilder();
        sb.append("<html><b>SBAS</b> (")
                .append(String.format(Locale.US, "%.2f\u00B0%s, %.2f\u00B0%s",
                        Math.abs(latDeg), ns, Math.abs(lonDeg), ew))
                .append(")");
        if (prov.trainingScenario()) {
            sb.append(" [TRAINING]");
        } else if (prov.cached()) {
            sb.append(" [Cached]");
        }

        if (!coveringTiers.isEmpty()) {
            sb.append("<br/>Coverage: ");
            boolean first = true;
            for (Map.Entry<SbasSystem, String> entry : coveringTiers.entrySet()) {
                if (!first) {
                    sb.append(", ");
                }
                sb.append("<b>").append(escapeHtml(entry.getKey().displayName())).append("</b> ")
                        .append(escapeHtml(entry.getValue()));
                first = false;
            }
        }

        if (hasGridCell) {
            double hpl = grid.getHplAt(latDeg, lonDeg);
            double vpl = grid.getVplAt(latDeg, lonDeg);
            boolean pass = grid.isProfileSatisfiedAt(profile, latDeg, lonDeg);
            sb.append("<br/>HPL: <b>")
                    .append(Double.isFinite(hpl) ? String.format(Locale.US, "%.1f m", hpl) : "N/A")
                    .append("</b>");
            if (Double.isFinite(vpl)) {
                sb.append(" &middot; VPL: <b>").append(String.format(Locale.US, "%.1f m", vpl)).append("</b>");
            }
            sb.append(" (").append(escapeHtml(profile.displayName())).append(": ")
                    .append(pass ? "PASS" : "EXCEEDED").append(")");
        }

        List<SbasGeoSatellite> geos = service.getGeoSatellites(summarySystem);
        long opGeos = geos.stream().filter(g -> g.status().isUsable() && !g.mt0TestMode()).count();
        long mt0Geos = geos.stream().filter(SbasGeoSatellite::mt0TestMode).count();
        sb.append("<br/>GEOs: ").append(opGeos).append(" usable / ").append(geos.size()).append(" tracked");
        if (mt0Geos > 0) {
            sb.append(" (").append(mt0Geos).append(" MT 0)");
        }

        List<SbasRimsStation> rimsList = service.getRimsStations(summarySystem);
        SbasRimsStation nearest = null;
        double nearestKm = Double.POSITIVE_INFINITY;
        for (SbasRimsStation r : rimsList) {
            double d = haversineKm(latDeg, lonDeg, r.latDeg(), r.lonDeg());
            if (d < nearestKm) {
                nearestKm = d;
                nearest = r;
            }
        }
        sb.append("<br/>RIMS: ").append(rimsList.size()).append(" stations");
        if (nearest != null) {
            sb.append(" (nearest: ").append(escapeHtml(nearest.code()))
                    .append(String.format(Locale.US, " %.0f km", nearestKm)).append(")");
        }

        sb.append("<br/>Source: ").append(escapeHtml(prov.mapBadgeSummary()));
        sb.append("</html>");
        return sb.toString();
    }

    // ---- Internal Helpers ----

    private static boolean isVisible(Graphics2D g2, GnssSbasService service, boolean perWindowVisible) {
        return g2 != null && service != null && perWindowVisible && service.isMapOverlayEnabled();
    }

    private BufferedImage getOrRenderAvailabilityRgba(
            SbasAvailabilityGrid grid,
            SbasAlertLimitProfile profile,
            double opacity) {
        SbasAlertLimitProfile effProfile = profile != null ? profile : grid.getProfile();
        AvailabilityImageCache existing = this.availabilityImageCache;
        if (existing != null && existing.matches(grid, effProfile, opacity)) {
            return existing.image();
        }
        BufferedImage rendered = renderAvailabilityRgba(grid, effProfile, opacity);
        this.availabilityImageCache = new AvailabilityImageCache(grid, effProfile, opacity, rendered);
        return rendered;
    }

    private int paintPolarDiscAvailability(
            Graphics2D g2,
            SbasAvailabilityGrid grid,
            SbasAlertLimitProfile profile,
            double opacity,
            int poleSign,
            int discCx,
            int discCy,
            int radius,
            int projCx,
            int projCy,
            double maxAng) {
        SbasAlertLimitProfile effProfile = profile != null ? profile : grid.getProfile();
        int alpha = Math.max(0, Math.min(255, (int) Math.round(Math.max(0.0, Math.min(1.0, opacity)) * 255.0)));
        if (alpha <= 0) {
            return 0;
        }
        int originX = discCx - radius;
        int originY = discCy - radius;
        int relProjX = projCx - discCx;
        int relProjY = projCy - discCy;

        PolarDiscCache existing = poleSign >= 0 ? northPolarCache : southPolarCache;
        if (existing != null && existing.matches(
                grid, effProfile, alpha, poleSign, radius, relProjX, relProjY, maxAng)) {
            if (existing.paintedPixels() > 0) {
                g2.drawImage(existing.image(), originX, originY, null);
            }
            return existing.paintedPixels() > 0 ? 1 : 0;
        }

        BufferedImage rgba = getOrRenderAvailabilityRgba(grid, effProfile, opacity);
        if (rgba == null) {
            return 0;
        }

        int imgW = rgba.getWidth();
        int imgH = rgba.getHeight();
        double dLat = 180.0 / imgH;
        double dLon = 360.0 / imgW;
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
                double[] ll = J2dPolarEarthLabel.polarXYToLatLon(
                        originX + px, screenY, poleSign, projCx, projCy, radius, maxAng);
                if (ll == null) {
                    continue;
                }
                double wLon = normalizeLon180(ll[1]);
                int row = Math.max(0, Math.min(imgH - 1, (int) Math.floor((90.0 - ll[0]) / dLat)));
                int col = Math.max(0, Math.min(imgW - 1, (int) Math.floor((wLon + 180.0) / dLon)));
                int argb = rgba.getRGB(col, row);
                if ((argb >>> 24) > 0) {
                    discImg.setRGB(px, py, argb);
                    paintedPixels++;
                }
            }
        }

        PolarDiscCache updated = new PolarDiscCache(
                grid, effProfile, alpha, poleSign, radius, relProjX, relProjY, maxAng, discImg, paintedPixels);
        if (poleSign >= 0) {
            northPolarCache = updated;
        } else {
            southPolarCache = updated;
        }
        if (paintedPixels > 0) {
            g2.drawImage(discImg, originX, originY, null);
            return 1;
        }
        return 0;
    }

    private static boolean paintEquirectangularRegion(
            Graphics2D g2,
            SbasCoverageRegion region,
            double opacity,
            boolean gridActive,
            Rectangle mapRect,
            double minLon,
            double maxLon,
            double minLat,
            double maxLat,
            double lonSpan,
            double latSpan) {
        List<double[]> ring = unwrapRing(region);
        if (ring.size() < 3) {
            return false;
        }
        double polyMinLat = Double.POSITIVE_INFINITY;
        double polyMaxLat = Double.NEGATIVE_INFINITY;
        double polyMinLon = Double.POSITIVE_INFINITY;
        double polyMaxLon = Double.NEGATIVE_INFINITY;
        for (double[] pt : ring) {
            polyMinLat = Math.min(polyMinLat, pt[0]);
            polyMaxLat = Math.max(polyMaxLat, pt[0]);
            polyMinLon = Math.min(polyMinLon, pt[1]);
            polyMaxLon = Math.max(polyMaxLon, pt[1]);
        }
        if (polyMaxLat < minLat || polyMinLat > maxLat) {
            return false;
        }

        Color[] colors = regionColors(region, opacity, gridActive);
        boolean drawn = false;
        for (int shift = -360; shift <= 360; shift += 360) {
            if (polyMaxLon + shift < minLon || polyMinLon + shift > maxLon) {
                continue;
            }
            Path2D.Double path = new Path2D.Double();
            for (int i = 0; i < ring.size(); i++) {
                double[] pt = ring.get(i);
                double x = mapRect.x + (pt[1] + shift - minLon) / lonSpan * mapRect.width;
                double y = mapRect.y + (maxLat - pt[0]) / latSpan * mapRect.height;
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            path.closePath();
            g2.setColor(colors[0]);
            g2.fill(path);
            g2.setColor(colors[1]);
            g2.setStroke(new BasicStroke(strokeWidthForTier(region.serviceTier())));
            g2.draw(path);
            drawn = true;
        }
        return drawn;
    }

    private static boolean paintPolarRegion(
            Graphics2D g2,
            SbasCoverageRegion region,
            double opacity,
            boolean gridActive,
            int poleSign,
            int projCx,
            int projCy,
            int radius,
            double maxAng) {
        List<double[]> ring = unwrapRing(region);
        if (ring.size() < 3) {
            return false;
        }
        double cullColat = Math.min(165.0, maxAng * 1.45 + 25.0);
        boolean anyVisible = false;
        for (double[] pt : ring) {
            if (90.0 - poleSign * pt[0] <= cullColat) {
                anyVisible = true;
                break;
            }
        }
        if (!anyVisible) {
            return false;
        }

        Path2D.Double path = new Path2D.Double();
        boolean started = false;
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            double[] a = ring.get(i);
            double[] b = ring.get((i + 1) % n);
            double dLat = b[0] - a[0];
            double dLon = b[1] - a[1];
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(dLat, dLon) / POLAR_EDGE_SUBDIVIDE_DEG));
            for (int s = 0; s < steps; s++) {
                double t = s / (double) steps;
                double lat = a[0] + t * dLat;
                double lon = a[1] + t * dLon;
                int[] xy = J2dPolarEarthLabel.latLonToPolarXY(lat, lon, poleSign, projCx, projCy, radius, maxAng);
                if (!started) {
                    path.moveTo(xy[0], xy[1]);
                    started = true;
                } else {
                    path.lineTo(xy[0], xy[1]);
                }
            }
        }
        if (!started) {
            return false;
        }
        path.closePath();

        Color[] colors = regionColors(region, opacity, gridActive);
        g2.setColor(colors[0]);
        g2.fill(path);
        g2.setColor(colors[1]);
        g2.setStroke(new BasicStroke(strokeWidthForTier(region.serviceTier())));
        g2.draw(path);
        return true;
    }

    private static Color[] regionColors(SbasCoverageRegion region, double opacity, boolean gridActive) {
        int rgb = region.system() != null ? region.system().accentColorRgb() : 0x1E88E5;
        Color base = new Color(rgb);
        int fillAlphaBase = switch (region.serviceTier()) {
            case "CAT-I", "LPV-200" -> 62;
            case "APV-I", "SoL" -> 46;
            default -> 30;
        };
        if (gridActive) {
            fillAlphaBase = Math.max(14, fillAlphaBase / 2);
        }
        double scale = Math.max(0.15, Math.min(1.0, opacity / 0.35));
        int fillAlpha = Math.max(12, Math.min(115, (int) Math.round(fillAlphaBase * scale)));
        int strokeAlpha = Math.max(110, Math.min(220, (int) Math.round(175 * scale)));
        return new Color[] {
            new Color(base.getRed(), base.getGreen(), base.getBlue(), fillAlpha),
            new Color(base.getRed(), base.getGreen(), base.getBlue(), strokeAlpha)
        };
    }

    private static float strokeWidthForTier(String tier) {
        return switch (tier) {
            case "CAT-I", "LPV-200" -> 1.6f;
            case "APV-I", "SoL" -> 1.25f;
            default -> 1.0f;
        };
    }

    private static List<double[]> unwrapRing(SbasCoverageRegion region) {
        if (region == null || region.polygonLatLonDeg() == null || region.polygonLatLonDeg().size() < 3) {
            return List.of();
        }
        List<double[]> raw = region.polygonLatLonDeg();
        List<double[]> unwrapped = new ArrayList<>(raw.size());
        double prevLon = Double.NaN;
        for (int i = 0; i < raw.size(); i++) {
            double[] pt = raw.get(i);
            double vLat = pt[0];
            double vLon = normalizeLon180(pt[1]);
            if (region.antimeridianCrossing() && i > 0) {
                vLon = prevLon + wrapDelta180(vLon - prevLon);
            }
            unwrapped.add(new double[] { vLat, vLon });
            prevLon = vLon;
        }
        return unwrapped;
    }

    private static List<SbasIgpPoint> collectActiveIgpPoints(GnssSbasService service) {
        SbasSystem selected = service.getSelectedSystem();
        Map<Integer, SbasCorrectionSnapshot> byPrn = service.getActiveCorrectionSnapshotsByPrn();
        Map<String, SbasIgpPoint> merged = new LinkedHashMap<>();
        if (byPrn != null && !byPrn.isEmpty()) {
            for (SbasCorrectionSnapshot snap : byPrn.values()) {
                if (snap == null || (selected != null && snap.system() != selected)) {
                    continue;
                }
                for (SbasIgpPoint pt : snap.igpPoints()) {
                    String key = pt.band() + ":" + pt.igpIndex();
                    merged.putIfAbsent(key, pt);
                }
            }
        }
        if (merged.isEmpty()) {
            SbasCorrectionSnapshot active = service.getActiveCorrections();
            if (active != null && (selected == null || active.system() == selected)) {
                for (SbasIgpPoint pt : active.igpPoints()) {
                    String key = pt.band() + ":" + pt.igpIndex();
                    merged.putIfAbsent(key, pt);
                }
            }
        }
        return List.copyOf(merged.values());
    }

    private static void paintIgpMarker(Graphics2D g2, SbasIgpPoint pt, int px, int py) {
        Color color;
        if (!pt.isMonitored()) {
            color = COLOR_IGP_UNMON;
        } else if (pt.givei() <= 6) {
            color = COLOR_IGP_GOOD;
        } else if (pt.givei() <= 9) {
            color = COLOR_IGP_MODERATE;
        } else {
            color = COLOR_ALERT_RED;
        }
        g2.setColor(PIN_OUTLINE);
        g2.fillRect(px - 3, py - 3, 6, 6);
        g2.setColor(color);
        g2.fillRect(px - 2, py - 2, 4, 4);
    }

    private static void paintRimsMarker(Graphics2D g2, SbasRimsStation rims, int px, int py) {
        Color fill = rims.system() != null ? new Color(rims.system().accentColorRgb()) : Color.LIGHT_GRAY;
        Rectangle2D.Double sq = new Rectangle2D.Double(px - 3.2, py - 3.2, 6.4, 6.4);
        g2.setColor(fill);
        g2.fill(sq);
        g2.setStroke(new BasicStroke(1.2f));
        g2.setColor(PIN_OUTLINE);
        g2.draw(sq);
    }

    private static void paintGeoBadge(Graphics2D g2, SbasGeoSatellite geo, int px, int py, Font baseFont) {
        double r = 7.0;
        Path2D.Double diamond = new Path2D.Double();
        diamond.moveTo(px, py - r);
        diamond.lineTo(px + r, py);
        diamond.lineTo(px, py + r);
        diamond.lineTo(px - r, py);
        diamond.closePath();

        Color ringColor = geoBadgeColor(geo);

        // Open-diamond badge with dark outline halo
        g2.setStroke(new BasicStroke(3.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.setColor(PIN_OUTLINE);
        g2.draw(diamond);

        g2.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.setColor(ringColor);
        g2.draw(diamond);

        // Red diagonal slash when MT 0 Test / Do Not Use is active
        if (geo.mt0TestMode()) {
            g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.setColor(PIN_OUTLINE);
            g2.drawLine((int) Math.round(px - r), (int) Math.round(py + r),
                    (int) Math.round(px + r), (int) Math.round(py - r));
            g2.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.setColor(COLOR_ALERT_RED);
            g2.drawLine((int) Math.round(px - r), (int) Math.round(py + r),
                    (int) Math.round(px + r), (int) Math.round(py - r));
        }

        // Compact PRN tag
        Font tagFont = baseFont.deriveFont(Font.BOLD, 9.5f);
        g2.setFont(tagFont);
        FontMetrics fm = g2.getFontMetrics();
        String tag = "PRN " + geo.prn() + (geo.mt0TestMode() ? " MT0" : "");
        int tw = fm.stringWidth(tag);
        int lx = px + 9;
        int ly = py - fm.getHeight() / 2;
        g2.setColor(LABEL_BG);
        g2.fill(new RoundRectangle2D.Double(lx - 3, ly, tw + 6, fm.getHeight(), 5, 5));
        g2.setColor(geo.mt0TestMode() ? COLOR_ALERT_RED : Color.WHITE);
        g2.drawString(tag, lx, ly + fm.getAscent());
    }

    private static Color geoBadgeColor(SbasGeoSatellite geo) {
        if (geo.mt0TestMode() || geo.status() == SbasGeoStatus.TEST_DO_NOT_USE
                || geo.status() == SbasGeoStatus.UNHEALTHY) {
            return COLOR_ALERT_RED;
        }
        if (geo.status() == SbasGeoStatus.DEGRADED) {
            return COLOR_DEGRADED;
        }
        return geo.system() != null ? new Color(geo.system().accentColorRgb()) : Color.CYAN;
    }

    private static int[] projectEquirectangular(
            double latDeg,
            double lonDeg,
            Rectangle mapRect,
            double minLon,
            double maxLon,
            double minLat,
            double maxLat,
            double lonSpan,
            double latSpan) {
        if (!Double.isFinite(latDeg) || !Double.isFinite(lonDeg)
                || latDeg < minLat || latDeg > maxLat) {
            return null;
        }
        double normLon = normalizeLon180(lonDeg);
        for (int shift = -360; shift <= 360; shift += 360) {
            double candidateLon = normLon + shift;
            if (candidateLon >= minLon && candidateLon <= maxLon) {
                int px = (int) Math.round(mapRect.x + (candidateLon - minLon) / lonSpan * mapRect.width);
                int py = (int) Math.round(mapRect.y + (maxLat - latDeg) / latSpan * mapRect.height);
                return new int[] { px, py };
            }
        }
        return null;
    }

    private static int[] projectToSinglePolarDisc(
            double latDeg,
            double lonDeg,
            int[] disc,
            int totalDiscs,
            double maxAng,
            double panXNorm,
            double panYNorm) {
        if (!Double.isFinite(latDeg) || !Double.isFinite(lonDeg) || disc == null) {
            return null;
        }
        int poleSign = disc[0];
        if (totalDiscs > 1) {
            int targetPole = latDeg >= 0.0 ? +1 : -1;
            if (poleSign != targetPole) {
                return null;
            }
        }
        int discCx = disc[1];
        int discCy = disc[2];
        int radius = disc[3];
        if (radius <= 0) {
            return null;
        }
        double colat = 90.0 - poleSign * latDeg;
        if (colat > 135.0) {
            return null;
        }
        int projCx = discCx + (int) Math.round(panXNorm * radius);
        int projCy = discCy + (int) Math.round(panYNorm * radius);
        int[] xy = J2dPolarEarthLabel.latLonToPolarXY(latDeg, lonDeg, poleSign, projCx, projCy, radius, maxAng);
        if (Math.hypot(xy[0] - discCx, xy[1] - discCy) > radius + 1.0) {
            return null;
        }
        return xy;
    }

    private static double normalizeLon180(double lonDeg) {
        double wrapped = ((lonDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        if (wrapped == -180.0 && lonDeg > 0.0) {
            return 180.0;
        }
        return wrapped;
    }

    private static double wrapDelta180(double deltaDeg) {
        return ((deltaDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
    }

    private static double haversineKm(double lat1Deg, double lon1Deg, double lat2Deg, double lon2Deg) {
        double dLat = Math.toRadians(lat2Deg - lat1Deg);
        double dLon = Math.toRadians(lon2Deg - lon1Deg);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1Deg)) * Math.cos(Math.toRadians(lat2Deg))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        return 2.0 * EARTH_RADIUS_KM * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}

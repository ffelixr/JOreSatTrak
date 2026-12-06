package jsattrak.awareness.gnss.gui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereMapMetric;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiSeverity;
import jsattrak.awareness.gnss.map.IonosphereHeatmap2DRenderer;

/**
 * Custom Java2D geomagnetic polar dial rendering official IGS ROTI grids in native
 * {@code 50°–90° MLAT × 00–24 MLT} coordinates ({@code 00 / 06 / 12 / 18 MLT} labeled),
 * colorbar legend, and source/date provenance subtitle.
 */
public class IgsPolarRotiPanel extends JPanel {

    private static final DateTimeFormatter UTC_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final double OUTER_MLAT_DEG = 50.0;

    private final JLabel sourceSubtitleLabel;
    private final DialCanvas dialCanvas;

    private IgsRotiMap rotiMap;
    private BufferedImage cachedDialImage;
    private IgsRotiMap cachedDialMap;
    private int cachedDialDiameter;

    public IgsPolarRotiPanel() {
        super(new BorderLayout(2, 2));
        setOpaque(true);

        sourceSubtitleLabel = new JLabel("IGS Polar ROTI: Not loaded (50\u00B0\u201390\u00B0 MLAT \u00D7 00\u201324 MLT)");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(mutedForeground());
        sourceSubtitleLabel.setBorder(new EmptyBorder(2, 4, 0, 4));
        add(sourceSubtitleLabel, BorderLayout.NORTH);

        dialCanvas = new DialCanvas();
        add(dialCanvas, BorderLayout.CENTER);
    }

    public void setRotiMap(IgsRotiMap rotiMap) {
        this.rotiMap = rotiMap;
        updateSubtitle();
        dialCanvas.repaint();
    }

    public IgsRotiMap getRotiMap() {
        return rotiMap;
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    private void updateSubtitle() {
        if (rotiMap == null) {
            sourceSubtitleLabel.setText("IGS Polar ROTI: Not loaded (50\u00B0\u201390\u00B0 MLAT \u00D7 00\u201324 MLT)");
            sourceSubtitleLabel.setToolTipText(null);
            return;
        }
        String hemi = rotiMap.isNorthernHemisphere() ? "NH" : "SH";
        String epochStr = rotiMap.getEpochMillis() > 0L
                ? UTC_FMT.format(Instant.ofEpochMilli(rotiMap.getEpochMillis()))
                : "Daily";
        String text = String.format(Locale.US,
                "Source: %s \u2022 %s \u2022 %s 50\u00B0\u201390\u00B0 MLAT (Max %.2f / Mean %.2f TECU/min)",
                rotiMap.getSourceName(), epochStr, hemi, rotiMap.getMaxRoti(), rotiMap.getMeanRoti());
        sourceSubtitleLabel.setText(text);
        String uri = rotiMap.getResolvedUri();
        sourceSubtitleLabel.setToolTipText(uri != null && !uri.isBlank() ? text + " [" + uri + "]" : text);
    }

    private final class DialCanvas extends JPanel {

        private int lastCx;
        private int lastCy;
        private int lastR;

        DialCanvas() {
            setPreferredSize(new Dimension(320, 300));
            setMinimumSize(new Dimension(220, 220));
            setOpaque(true);
            ToolTipManager.sharedInstance().registerComponent(this);
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    updateHoverTooltip(e.getX(), e.getY());
                }
            });
        }

        private void updateHoverTooltip(int x, int y) {
            if (rotiMap == null || lastR <= 0) {
                setToolTipText(null);
                return;
            }
            double dx = x - lastCx;
            double dy = y - lastCy;
            double dist = Math.hypot(dx, dy);
            if (dist > lastR) {
                setToolTipText(null);
                return;
            }
            double absMlat = 90.0 - (dist / lastR) * (90.0 - OUTER_MLAT_DEG);
            double signedMlat = rotiMap.isNorthernHemisphere() ? absMlat : -absMlat;
            double angleRad = Math.atan2(dx, -dy);
            double mlt = (((Math.toDegrees(angleRad) / 15.0) + 12.0) % 24.0 + 24.0) % 24.0;
            double val = rotiMap.sampleAtMlatMlt(signedMlat, mlt);
            if (!Double.isFinite(val)) {
                setToolTipText(String.format(Locale.US, "MLAT %.1f\u00B0, MLT %.1fh (No data)", signedMlat, mlt));
                return;
            }
            RotiSeverity sev = RotiSeverity.fromRoti(val);
            setToolTipText(String.format(Locale.US,
                    "<html><b>MLAT %.1f&deg; &middot; MLT %.2fh</b><br>IGS ROTI: %.3f TECU/min (%s)</html>",
                    signedMlat, mlt, val, sev.getDisplayName()));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                Color panelBg = uiColor("Panel.background", new Color(36, 39, 46));
                Color dialBg = darkerOrLight(panelBg);
                Color fg = uiColor("Label.foreground", new Color(220, 224, 232));
                Color muted = mutedForeground();

                g2.setColor(panelBg);
                g2.fillRect(0, 0, w, h);

                int colorbarReserve = 62;
                int pad = 28;
                int availW = Math.max(80, w - colorbarReserve - pad * 2);
                int availH = Math.max(80, h - pad * 2);
                int diameter = Math.min(availW, availH);
                int radius = Math.max(30, diameter / 2);
                int cx = pad + availW / 2;
                int cy = pad + availH / 2;
                this.lastCx = cx;
                this.lastCy = cy;
                this.lastR = radius;

                // Dial background disc
                Shape disc = new Ellipse2D.Double(cx - radius, cy - radius, radius * 2.0, radius * 2.0);
                g2.setColor(dialBg);
                g2.fill(disc);

                // Rasterized ROTI heatmap inside geomagnetic disc
                if (rotiMap != null) {
                    BufferedImage dialImg = getOrRenderDialImage(rotiMap, radius * 2);
                    if (dialImg != null) {
                        Shape oldClip = g2.getClip();
                        g2.setClip(disc);
                        g2.drawImage(dialImg, cx - radius, cy - radius, null);
                        g2.setClip(oldClip);
                    }
                }

                // Concentric MLAT rings (80, 70, 60, 50)
                g2.setFont(getFont().deriveFont(Font.PLAIN, 9.5f));
                FontMetrics fm = g2.getFontMetrics();
                Color gridColor = new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 135);
                g2.setStroke(new BasicStroke(1.0f));
                for (int mlat : new int[]{80, 70, 60, 50}) {
                    double frac = (90.0 - mlat) / (90.0 - OUTER_MLAT_DEG);
                    int r = (int) Math.round(frac * radius);
                    g2.setColor(mlat == 50 ? new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), 170) : gridColor);
                    g2.drawOval(cx - r, cy - r, r * 2, r * 2);
                    if (mlat < 90) {
                        g2.setColor(muted);
                        g2.drawString(mlat + "\u00B0", cx + 3, cy - r + fm.getAscent());
                    }
                }

                // Radial MLT spokes (00, 06, 12, 18)
                g2.setColor(gridColor);
                g2.drawLine(cx - radius, cy, cx + radius, cy);
                g2.drawLine(cx, cy - radius, cx, cy + radius);

                // MLT cardinal labels (clockwise 24h dial: 12 top, 18 right, 00 bottom, 06 left)
                g2.setColor(fg);
                g2.setFont(getFont().deriveFont(Font.BOLD, 10.5f));
                FontMetrics bfm = g2.getFontMetrics();
                String noonLbl = "12 MLT";
                String duskLbl = "18 MLT";
                String midLbl = "00 MLT";
                String dawnLbl = "06 MLT";
                g2.drawString(noonLbl, cx - bfm.stringWidth(noonLbl) / 2, cy - radius - 6);
                g2.drawString(midLbl, cx - bfm.stringWidth(midLbl) / 2, cy + radius + bfm.getAscent() + 3);
                g2.drawString(dawnLbl, Math.max(2, cx - radius - bfm.stringWidth(dawnLbl) - 5), cy + bfm.getAscent() / 2 - 1);
                g2.drawString(duskLbl, cx + radius + 5, cy + bfm.getAscent() / 2 - 1);

                // Vertical colorbar legend on the right
                drawColorbar(g2, w - colorbarReserve + 12, cy - radius, 12, radius * 2, fg, muted);

                // Empty-state guidance if no IGS ROTI map is loaded
                if (rotiMap == null) {
                    drawEmptyOverlay(g2, cx, cy, radius, fg, muted);
                }
            } finally {
                g2.dispose();
            }
        }

        private void drawColorbar(Graphics2D g2, int x, int y, int bw, int bh, Color fg, Color muted) {
            if (bh < 20) {
                return;
            }
            for (int row = 0; row < bh; row++) {
                double norm = 1.0 - (row / (double) Math.max(1, bh - 1));
                double val = norm * 2.0;
                int argb = IonosphereHeatmap2DRenderer.argbForMetric(IonosphereMapMetric.IGS_ROTI_MAP, val, 235);
                g2.setColor(new Color(argb, true));
                g2.drawLine(x, y + row, x + bw, y + row);
            }
            g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 150));
            g2.drawRect(x, y, bw, bh);

            g2.setFont(getFont().deriveFont(Font.PLAIN, 9.5f));
            g2.setColor(fg);
            FontMetrics fm = g2.getFontMetrics();
            double[] ticks = {2.0, 1.0, 0.50, 0.25, 0.0};
            for (double t : ticks) {
                int ty = y + (int) Math.round((1.0 - t / 2.0) * bh);
                g2.drawString(String.format(Locale.US, "%.2f", t), x + bw + 4, ty + fm.getAscent() / 2 - 1);
            }
            g2.setColor(muted);
            g2.drawString("TECU/m", x - 2, y - 5);
        }

        private void drawEmptyOverlay(Graphics2D g2, int cx, int cy, int radius, Color fg, Color muted) {
            g2.setFont(getFont().deriveFont(Font.BOLD, 10.5f));
            FontMetrics bfm = g2.getFontMetrics();
            String[] lines = {
                    "No IGS Polar ROTI loaded",
                    "Set CDDIS token in Sources,",
                    "load a local .f / .f.Z file,",
                    "or select Training: G4 Storm"
            };
            int lineH = bfm.getHeight() + 2;
            int startY = cy - ((lines.length - 1) * lineH) / 2;
            for (int i = 0; i < lines.length; i++) {
                g2.setColor(i == 0 ? fg : muted);
                g2.setFont(getFont().deriveFont(i == 0 ? Font.BOLD : Font.PLAIN, 10f));
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(lines[i], cx - fm.stringWidth(lines[i]) / 2, startY + i * lineH);
            }
        }
    }

    private BufferedImage getOrRenderDialImage(IgsRotiMap map, int diameter) {
        if (map == null || diameter <= 0) {
            return null;
        }
        if (cachedDialImage != null && cachedDialMap == map && cachedDialDiameter == diameter) {
            return cachedDialImage;
        }
        BufferedImage img = new BufferedImage(diameter, diameter, BufferedImage.TYPE_INT_ARGB);
        double radius = diameter / 2.0;
        double cx = radius;
        double cy = radius;
        int[] rowBuf = new int[diameter];
        for (int py = 0; py < diameter; py++) {
            double dy = py - cy;
            for (int px = 0; px < diameter; px++) {
                double dx = px - cx;
                double dist = Math.hypot(dx, dy);
                if (dist > radius) {
                    rowBuf[px] = 0;
                    continue;
                }
                double absMlat = 90.0 - (dist / radius) * (90.0 - OUTER_MLAT_DEG);
                double signedMlat = map.isNorthernHemisphere() ? absMlat : -absMlat;
                double angleRad = Math.atan2(dx, -dy);
                double mlt = (((Math.toDegrees(angleRad) / 15.0) + 12.0) % 24.0 + 24.0) % 24.0;
                double val = map.sampleAtMlatMlt(signedMlat, mlt);
                rowBuf[px] = IonosphereHeatmap2DRenderer.argbForMetric(
                        IonosphereMapMetric.IGS_ROTI_MAP, val, 235);
            }
            img.setRGB(0, py, diameter, 1, rowBuf, 0, diameter);
        }
        cachedDialMap = map;
        cachedDialDiameter = diameter;
        cachedDialImage = img;
        return img;
    }

    private static Color uiColor(String key, Color fallback) {
        Color c = UIManager.getColor(key);
        return c != null ? c : fallback;
    }

    private static Color mutedForeground() {
        return uiColor("Label.disabledForeground", new Color(145, 152, 165));
    }

    private static Color darkerOrLight(Color bg) {
        int luma = (bg.getRed() * 299 + bg.getGreen() * 587 + bg.getBlue() * 114) / 1000;
        if (luma < 128) {
            return new Color(Math.max(0, bg.getRed() - 10), Math.max(0, bg.getGreen() - 10), Math.max(0, bg.getBlue() - 8));
        }
        return new Color(248, 250, 252);
    }
}

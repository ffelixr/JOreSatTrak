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
import java.awt.Stroke;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiEpochPoint;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiSeverity;
import jsattrak.awareness.gnss.ionosphere.analysis.StationRotiAnalysis;

/**
 * Per-SV dual-frequency RINEX Rate-of-TEC Index (ROTI) time-series chart with
 * {@code 0.25 / 0.50 / 1.00 TECU/min} severity bands and explicit source and elevation-filter subtitle.
 */
public class RotiTimeSeriesPanel extends JPanel {

    private static final Color[] SV_PALETTE = {
            new Color(0x00, 0xD8, 0xF6),
            new Color(0x3F, 0xBF, 0x6A),
            new Color(0xFA, 0x8C, 0x16),
            new Color(0xA3, 0x7A, 0xFF),
            new Color(0xFF, 0x6B, 0x8A),
            new Color(0x6C, 0xA8, 0xFF),
            new Color(0xF5, 0xD0, 0x42),
            new Color(0x2D, 0xD4, 0xBF)
    };
    private static final Color MODERATE_BAND = new Color(234, 179, 8, 22);
    private static final Color STRONG_BAND = new Color(234, 88, 12, 26);
    private static final Color SEVERE_BAND = new Color(220, 38, 38, 30);
    private static final Color MODERATE_LINE = new Color(234, 179, 8, 185);
    private static final Color STRONG_LINE = new Color(234, 88, 12, 200);
    private static final Color SEVERE_LINE = new Color(220, 38, 38, 215);
    private static final Color CURSOR_COLOR = new Color(255, 224, 92, 220);

    private static final long ARC_GAP_BREAK_MS = 10L * 60_000L;
    private static final int PAD_LEFT = 46;
    private static final int PAD_RIGHT = 18;
    private static final int PAD_TOP = 24;
    private static final int PAD_BOTTOM = 28;

    private record HitPoint(int x, int y, String html) {
    }

    private final JLabel sourceSubtitleLabel;
    private final PlotCanvas plotCanvas;

    private StationRotiAnalysis analysis;
    private long activeEpochMillis;
    private TimeZone displayTz = TimeZone.getTimeZone("UTC");
    private String selectedPrn;
    private volatile List<HitPoint> hoverTargets = List.of();

    public RotiTimeSeriesPanel() {
        super(new BorderLayout(2, 2));
        setOpaque(true);

        sourceSubtitleLabel = new JLabel("Station ROTI: No RINEX observation loaded");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(mutedForeground());
        sourceSubtitleLabel.setBorder(new EmptyBorder(2, 4, 0, 4));
        add(sourceSubtitleLabel, BorderLayout.NORTH);

        plotCanvas = new PlotCanvas();
        add(plotCanvas, BorderLayout.CENTER);
    }

    public void setAnalysis(StationRotiAnalysis analysis, long activeEpochMillis, TimeZone displayTz) {
        this.analysis = analysis;
        this.activeEpochMillis = activeEpochMillis;
        this.displayTz = displayTz != null ? displayTz : TimeZone.getTimeZone("UTC");
        updateSubtitle();
        plotCanvas.repaint();
    }

    public void setSelectedPrn(String prnId) {
        this.selectedPrn = (prnId != null && !prnId.isBlank()) ? prnId.trim() : null;
        plotCanvas.repaint();
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    private void updateSubtitle() {
        if (analysis == null) {
            sourceSubtitleLabel.setText("Station ROTI: No RINEX observation loaded");
            sourceSubtitleLabel.setToolTipText(null);
            return;
        }
        String text = String.format(Locale.US,
                "Source: %s | Station: %s | %s",
                analysis.obsSourceLabel(),
                analysis.stationId().isBlank() ? "Unknown" : analysis.stationId(),
                analysis.elevationFilterNote());
        sourceSubtitleLabel.setText(text);
        sourceSubtitleLabel.setToolTipText(text);
    }

    private final class PlotCanvas extends JPanel {

        PlotCanvas() {
            setPreferredSize(new Dimension(420, 220));
            setMinimumSize(new Dimension(240, 160));
            setOpaque(true);
            ToolTipManager.sharedInstance().registerComponent(this);
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    HitPoint best = null;
                    double bestDist = 14.0;
                    for (HitPoint pt : hoverTargets) {
                        double d = Math.hypot(e.getX() - pt.x(), e.getY() - pt.y());
                        if (d <= bestDist) {
                            bestDist = d;
                            best = pt;
                        }
                    }
                    setToolTipText(best != null ? best.html() : null);
                }
            });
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
                Color plotBg = darkerOrLight(panelBg);
                Color fg = uiColor("Label.foreground", new Color(220, 224, 232));
                Color muted = mutedForeground();

                g2.setColor(panelBg);
                g2.fillRect(0, 0, w, h);

                int plotX = PAD_LEFT;
                int plotY = PAD_TOP;
                int plotW = Math.max(20, w - PAD_LEFT - PAD_RIGHT);
                int plotH = Math.max(20, h - PAD_TOP - PAD_BOTTOM);

                g2.setColor(plotBg);
                g2.fillRect(plotX, plotY, plotW, plotH);

                Font labelFont = getFont().deriveFont(Font.PLAIN, 10f);
                g2.setFont(labelFont);
                FontMetrics fm = g2.getFontMetrics();

                if (analysis == null || analysis.epochSeries().isEmpty()) {
                    g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 120));
                    g2.drawRect(plotX, plotY, plotW, plotH);
                    g2.setColor(muted);
                    String empty = "Load a RINEX obs in GNSS Stations, click Load RINEX for ROTI..., or choose a Training Scenario";
                    if (fm.stringWidth(empty) > plotW - 12) {
                        empty = "No ROTI trace loaded (Load RINEX or Training Scenario)";
                    }
                    g2.drawString(empty, plotX + Math.max(6, (plotW - fm.stringWidth(empty)) / 2), plotY + plotH / 2);
                    hoverTargets = List.of();
                    return;
                }

                List<RotiEpochPoint> points = analysis.epochSeries();
                long minT = Long.MAX_VALUE;
                long maxT = Long.MIN_VALUE;
                double maxRoti = 1.25;
                Map<String, List<RotiEpochPoint>> byPrn = new LinkedHashMap<>();
                for (RotiEpochPoint pt : points) {
                    minT = Math.min(minT, pt.epochMillis());
                    maxT = Math.max(maxT, pt.epochMillis());
                    if (Double.isFinite(pt.rotiTecuPerMin())) {
                        maxRoti = Math.max(maxRoti, pt.rotiTecuPerMin());
                    }
                    byPrn.computeIfAbsent(pt.prnId(), k -> new ArrayList<>()).add(pt);
                }
                long span = Math.max(1000L, maxT - minT);
                double yMax = Math.ceil((maxRoti * 1.1) * 2.0) / 2.0;

                // Severity bands
                int y025 = yForRoti(0.25, yMax, plotY, plotH);
                int y050 = yForRoti(0.50, yMax, plotY, plotH);
                int y100 = yForRoti(1.00, yMax, plotY, plotH);

                Shape oldClip = g2.getClip();
                g2.clipRect(plotX, plotY, plotW, plotH);

                g2.setColor(MODERATE_BAND);
                g2.fillRect(plotX, y050, plotW, Math.max(0, y025 - y050));
                g2.setColor(STRONG_BAND);
                g2.fillRect(plotX, y100, plotW, Math.max(0, y050 - y100));
                g2.setColor(SEVERE_BAND);
                g2.fillRect(plotX, plotY, plotW, Math.max(0, y100 - plotY));

                Stroke dashed = new BasicStroke(1.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                        10f, new float[]{4f, 4f}, 0f);
                drawThresholdLine(g2, plotX, plotW, y025, MODERATE_LINE, dashed, "0.25 MOD", fm);
                drawThresholdLine(g2, plotX, plotW, y050, STRONG_LINE, dashed, "0.50 STR", fm);
                drawThresholdLine(g2, plotX, plotW, y100, SEVERE_LINE, dashed, "1.00 SEV", fm);

                // Per-SV ROTI lines
                List<HitPoint> tips = new ArrayList<>();
                SimpleDateFormat tipFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
                tipFmt.setTimeZone(displayTz);
                int colorIdx = 0;
                for (Map.Entry<String, List<RotiEpochPoint>> entry : byPrn.entrySet()) {
                    String prn = entry.getKey();
                    Color baseColor = SV_PALETTE[colorIdx++ % SV_PALETTE.length];
                    boolean dimmed = selectedPrn != null && !selectedPrn.equalsIgnoreCase(prn);
                    Color drawColor = dimmed
                            ? new Color(baseColor.getRed(), baseColor.getGreen(), baseColor.getBlue(), 60)
                            : baseColor;
                    float strokeW = (selectedPrn != null && selectedPrn.equalsIgnoreCase(prn)) ? 2.5f : 1.6f;

                    Path2D.Double path = new Path2D.Double();
                    boolean penDown = false;
                    long prevT = Long.MIN_VALUE;
                    List<RotiEpochPoint> svPts = entry.getValue();
                    for (RotiEpochPoint pt : svPts) {
                        if (!Double.isFinite(pt.rotiTecuPerMin())) {
                            penDown = false;
                            continue;
                        }
                        if (prevT != Long.MIN_VALUE && (pt.epochMillis() - prevT) > ARC_GAP_BREAK_MS) {
                            penDown = false;
                        }
                        int cx = plotX + (int) Math.round(((pt.epochMillis() - minT) / (double) span) * plotW);
                        int cy = yForRoti(pt.rotiTecuPerMin(), yMax, plotY, plotH);
                        if (!penDown) {
                            path.moveTo(cx, cy);
                            penDown = true;
                        } else {
                            path.lineTo(cx, cy);
                        }
                        prevT = pt.epochMillis();

                        if (svPts.size() <= 45) {
                            g2.setColor(drawColor);
                            g2.fillOval(cx - 2, cy - 2, 4, 4);
                        }
                        if (!dimmed) {
                            RotiSeverity sev = RotiSeverity.fromRoti(pt.rotiTecuPerMin());
                            String elStr = Double.isFinite(pt.elevationDeg())
                                    ? String.format(Locale.US, " &middot; El %.1f&deg;", pt.elevationDeg()) : "";
                            tips.add(new HitPoint(cx, cy, String.format(Locale.US,
                                    "<html><b>%s</b> (%s)%s<br>ROTI: %.3f TECU/min (%s)</html>",
                                    prn, tipFmt.format(new Date(pt.epochMillis())), elStr,
                                    pt.rotiTecuPerMin(), sev.getDisplayName())));
                        }
                    }
                    g2.setColor(drawColor);
                    g2.setStroke(new BasicStroke(strokeW, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g2.draw(path);
                }
                hoverTargets = List.copyOf(tips);

                if (activeEpochMillis >= minT && activeEpochMillis <= maxT) {
                    int cx = plotX + (int) Math.round(((activeEpochMillis - minT) / (double) span) * plotW);
                    g2.setColor(CURSOR_COLOR);
                    g2.setStroke(new BasicStroke(1.5f));
                    g2.drawLine(cx, plotY, cx, plotY + plotH);
                }
                g2.setClip(oldClip);

                // Y-axis ticks
                g2.setColor(muted);
                for (int i = 0; i <= 4; i++) {
                    double v = (i / 4.0) * yMax;
                    int y = yForRoti(v, yMax, plotY, plotH);
                    String lbl = String.format(Locale.US, "%.2f", v);
                    g2.drawString(lbl, plotX - fm.stringWidth(lbl) - 5, y + fm.getAscent() / 2 - 1);
                }
                g2.drawString("TECU/m", 2, plotY + 10);

                // Border & X-axis labels
                g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 130));
                g2.setStroke(new BasicStroke(1.0f));
                g2.drawRect(plotX, plotY, plotW, plotH);

                SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);
                timeFmt.setTimeZone(displayTz);
                g2.setColor(muted);
                String sLbl = timeFmt.format(new Date(minT));
                String mLbl = timeFmt.format(new Date(minT + span / 2));
                String eLbl = timeFmt.format(new Date(maxT));
                int yLbl = plotY + plotH + fm.getAscent() + 4;
                g2.drawString(sLbl, plotX, yLbl);
                g2.drawString(mLbl, plotX + (plotW - fm.stringWidth(mLbl)) / 2, yLbl);
                g2.drawString(eLbl, plotX + plotW - fm.stringWidth(eLbl), yLbl);

                g2.setColor(fg);
                g2.setFont(getFont().deriveFont(Font.BOLD, 11f));
                g2.drawString(String.format(Locale.US,
                        "Per-SV ROTI (%d SVs \u2022 P95: %.2f \u2022 Max: %.2f TECU/min)",
                        analysis.dualFreqSatelliteCount(),
                        analysis.p95RotiTecuPerMin(),
                        analysis.maxRotiTecuPerMin()),
                        plotX + 4, plotY - 6);
            } finally {
                g2.dispose();
            }
        }

        private void drawThresholdLine(
                Graphics2D g2, int plotX, int plotW, int y, Color col, Stroke stroke, String label, FontMetrics fm) {
            g2.setColor(col);
            g2.setStroke(stroke);
            g2.drawLine(plotX, y, plotX + plotW, y);
            g2.drawString(label, plotX + plotW - fm.stringWidth(label) - 4, y - 2);
        }

        private int yForRoti(double val, double yMax, int plotY, int plotH) {
            double norm = Math.max(0.0, Math.min(1.0, val / Math.max(0.1, yMax)));
            return plotY + (int) Math.round((1.0 - norm) * plotH);
        }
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

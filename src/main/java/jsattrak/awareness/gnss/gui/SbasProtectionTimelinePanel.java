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
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;
import javax.swing.border.EmptyBorder;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasProvenance;
import jsattrak.awareness.gnss.sbas.analysis.SbasTimelineSample;

/**
 * 24-hour Java2D protection-level timeline chart plotting {@code HPL} and {@code VPL} curves
 * against dashed {@code HAL} / {@code VAL} alert limit thresholds, unavailable/exceedance shading,
 * an active simulation-clock vertical cursor, and an explicit source provenance subtitle.
 */
public class SbasProtectionTimelinePanel extends JPanel {

    private static final Color HPL_COLOR = new Color(0x00, 0xD8, 0xF6);
    private static final Color VPL_COLOR = new Color(0xC0, 0x84, 0xFC);
    private static final Color HAL_COLOR = new Color(0x22, 0xC5, 0x5E);
    private static final Color VAL_COLOR = new Color(0xFB, 0x8C, 0x00);
    private static final Color EXCEED_BAND = new Color(229, 72, 77, 36);
    private static final Color CURSOR_COLOR = new Color(255, 224, 92, 230);

    private static final int PAD_LEFT = 48;
    private static final int PAD_RIGHT = 18;
    private static final int PAD_TOP = 26;
    private static final int PAD_BOTTOM = 28;

    private final JLabel sourceSubtitleLabel;
    private final PlotCanvas plotCanvas;

    private List<SbasTimelineSample> samples = List.of();
    private SbasAlertLimitProfile profile = SbasAlertLimitProfile.LPV_200;
    private long activeEpochMillis;
    private TimeZone displayTz = TimeZone.getTimeZone("UTC");
    private SbasProvenance provenance = SbasProvenance.offline();

    public SbasProtectionTimelinePanel() {
        super(new BorderLayout(2, 2));
        setOpaque(true);

        sourceSubtitleLabel = new JLabel("24h Timeline: Offline");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(SbasTab.mutedForeground());
        sourceSubtitleLabel.setBorder(new EmptyBorder(2, 4, 0, 4));
        add(sourceSubtitleLabel, BorderLayout.NORTH);

        plotCanvas = new PlotCanvas();
        add(plotCanvas, BorderLayout.CENTER);
    }

    public void setData(
            List<SbasTimelineSample> samples,
            SbasAlertLimitProfile profile,
            long activeEpochMillis,
            TimeZone displayTz,
            SbasProvenance provenance) {
        this.samples = samples != null ? List.copyOf(samples) : List.of();
        this.profile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        this.activeEpochMillis = activeEpochMillis;
        this.displayTz = displayTz != null ? displayTz : TimeZone.getTimeZone("UTC");
        this.provenance = provenance != null ? provenance : SbasProvenance.offline();
        updateSubtitle();
        plotCanvas.repaint();
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    private void updateSubtitle() {
        String prefix = provenance.trainingScenario() ? "[TRAINING] " : (provenance.cached() ? "[Cached] " : "");
        StringBuilder sb = new StringBuilder();
        sb.append(prefix)
                .append("24h HPL/VPL (")
                .append(profile.displayName())
                .append(") | Engine: ")
                .append(provenance.integrityEngineLabel())
                .append(" | Sky: ")
                .append(provenance.observerSkySourceLabel())
                .append(" | GEO: ")
                .append(provenance.geoOrbitSourceLabel());
        if (!"None".equalsIgnoreCase(provenance.ionosphereCouplingLabel())) {
            sb.append(" | Iono: ").append(provenance.ionosphereCouplingLabel());
        }
        String text = sb.toString();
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
                    updateHoverTooltip(e.getX());
                }
            });
        }

        private void updateHoverTooltip(int x) {
            if (samples.isEmpty()) {
                setToolTipText(null);
                return;
            }
            long tStart = samples.get(0).epochMillis();
            long tEnd = samples.get(samples.size() - 1).epochMillis();
            long span = Math.max(1L, tEnd - tStart);
            int plotW = Math.max(1, getWidth() - PAD_LEFT - PAD_RIGHT);
            double frac = Math.max(0.0, Math.min(1.0, (x - PAD_LEFT) / (double) plotW));
            long targetEpoch = tStart + Math.round(frac * span);

            SbasTimelineSample nearest = samples.get(0);
            long bestDiff = Math.abs(nearest.epochMillis() - targetEpoch);
            for (SbasTimelineSample pt : samples) {
                long d = Math.abs(pt.epochMillis() - targetEpoch);
                if (d < bestDiff) {
                    bestDiff = d;
                    nearest = pt;
                }
            }

            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            fmt.setTimeZone(displayTz);
            String tzId = "UTC".equalsIgnoreCase(displayTz.getID()) ? "UTC" : displayTz.getID();
            String hplStr = Double.isFinite(nearest.hplMeters())
                    ? String.format(Locale.US, "%.1f m", nearest.hplMeters()) : "UNAVAIL";
            String vplStr = Double.isFinite(nearest.vplMeters())
                    ? String.format(Locale.US, "%.1f m", nearest.vplMeters())
                    : (Double.isNaN(profile.valMeters()) ? "N/A (NPA)" : "UNAVAIL");
            String valLimit = Double.isFinite(profile.valMeters())
                    ? String.format(Locale.US, "%.1f m", profile.valMeters()) : "N/A";
            boolean satisfied = nearest.available()
                    && profile.isSatisfiedBy(nearest.hplMeters(), nearest.vplMeters());

            setToolTipText(String.format(Locale.US,
                    "<html><b>%s %s</b><br>"
                            + "HPL: %s (HAL %.1f m)<br>"
                            + "VPL: %s (VAL %s)<br>"
                            + "%s: <b>%s</b> &nbsp; SVs: %d%s</html>",
                    fmt.format(new Date(nearest.epochMillis())), tzId,
                    hplStr, profile.halMeters(),
                    vplStr, valLimit,
                    profile.displayName(), satisfied ? "AVAILABLE" : "UNAVAILABLE",
                    nearest.validSvCount(),
                    nearest.stormCoupled() ? " &nbsp; [Storm Coupled]" : ""));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                Color panelBg = SbasTab.uiColor("Panel.background", new Color(36, 39, 46));
                Color plotBg = SbasTab.darkerOrLight(panelBg);
                Color fg = SbasTab.uiColor("Label.foreground", new Color(220, 224, 232));
                Color muted = SbasTab.mutedForeground();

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

                drawLegend(g2, plotX, 6, fg);

                boolean anyFinite = false;
                double maxObserved = 0.0;
                for (SbasTimelineSample pt : samples) {
                    if (Double.isFinite(pt.hplMeters())) {
                        anyFinite = true;
                        maxObserved = Math.max(maxObserved, pt.hplMeters());
                    }
                    if (Double.isFinite(pt.vplMeters())) {
                        anyFinite = true;
                        maxObserved = Math.max(maxObserved, pt.vplMeters());
                    }
                }

                if (samples.isEmpty() || !anyFinite) {
                    g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 120));
                    g2.drawRect(plotX, plotY, plotW, plotH);
                    g2.setColor(muted);
                    String empty = "No 24h HPL / VPL timeline data (computing or unavailable in current mode)";
                    if (fm.stringWidth(empty) > plotW - 12) {
                        empty = "No 24h HPL / VPL timeline data";
                    }
                    g2.drawString(empty, plotX + Math.max(6, (plotW - fm.stringWidth(empty)) / 2), plotY + plotH / 2);
                    return;
                }

                long tStart = samples.get(0).epochMillis();
                long tEnd = samples.get(samples.size() - 1).epochMillis();
                long span = Math.max(1L, tEnd - tStart);

                double hal = profile.halMeters();
                double val = profile.valMeters();
                double refLimit = Double.isFinite(val) ? Math.max(hal, val) : hal;
                double maxY;
                if (profile == SbasAlertLimitProfile.NPA) {
                    double capped = Math.min(Math.max(hal * 1.1, maxObserved * 1.15), 1000.0);
                    maxY = Math.ceil(Math.max(600.0, capped) / 100.0) * 100.0;
                } else {
                    double capped = Math.min(Math.max(refLimit * 1.25, maxObserved * 1.15), 250.0);
                    maxY = Math.ceil(Math.max(50.0, capped) / 10.0) * 10.0;
                }

                // Gridlines & Y ticks (meters)
                Color gridLine = new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 60);
                int steps = 4;
                for (int i = 0; i <= steps; i++) {
                    double frac = i / (double) steps;
                    double tickVal = frac * maxY;
                    int y = plotY + (int) Math.round((1.0 - frac) * plotH);
                    g2.setColor(gridLine);
                    g2.drawLine(plotX, y, plotX + plotW, y);
                    g2.setColor(muted);
                    String lbl = String.format(Locale.US, "%.0fm", tickVal);
                    g2.drawString(lbl, plotX - fm.stringWidth(lbl) - 5, y + fm.getAscent() / 2 - 1);
                }

                Shape oldClip = g2.getClip();
                g2.clipRect(plotX, plotY, plotW, plotH);

                // Shade intervals where profile is not satisfied / unavailable
                if (samples.size() >= 2) {
                    int stepPx = Math.max(2, (int) Math.ceil(plotW / (double) samples.size()) + 1);
                    for (SbasTimelineSample pt : samples) {
                        boolean ok = pt.available() && profile.isSatisfiedBy(pt.hplMeters(), pt.vplMeters());
                        if (!ok) {
                            int cx = plotX + (int) Math.round(((pt.epochMillis() - tStart) / (double) span) * plotW);
                            g2.setColor(EXCEED_BAND);
                            g2.fillRect(cx - stepPx / 2, plotY, stepPx, plotH);
                        }
                    }
                }

                // Dashed HAL & VAL threshold lines
                Stroke dashed = new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        10f, new float[]{5f, 4f}, 0f);
                drawLimitLine(g2, plotX, plotY, plotW, plotH, maxY, hal, HAL_COLOR, dashed,
                        String.format(Locale.US, "HAL %.0fm", hal));
                if (Double.isFinite(val)) {
                    drawLimitLine(g2, plotX, plotY, plotW, plotH, maxY, val, VAL_COLOR, dashed,
                            String.format(Locale.US, "VAL %.0fm", val));
                }

                // VPL & HPL traces
                drawTrace(g2, tStart, span, plotX, plotY, plotW, plotH, maxY, VPL_COLOR,
                        new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND),
                        SbasTimelineSample::vplMeters);
                drawTrace(g2, tStart, span, plotX, plotY, plotW, plotH, maxY, HPL_COLOR,
                        new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND),
                        SbasTimelineSample::hplMeters);

                // Active simulation clock cursor
                if (activeEpochMillis >= tStart && activeEpochMillis <= tEnd) {
                    int cx = plotX + (int) Math.round(((activeEpochMillis - tStart) / (double) span) * plotW);
                    g2.setColor(CURSOR_COLOR);
                    g2.setStroke(new BasicStroke(1.8f));
                    g2.drawLine(cx, plotY, cx, plotY + plotH);
                }

                g2.setClip(oldClip);

                // Border & X-axis labels
                g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 130));
                g2.setStroke(new BasicStroke(1.0f));
                g2.drawRect(plotX, plotY, plotW, plotH);

                SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);
                timeFmt.setTimeZone(displayTz);
                g2.setColor(muted);
                String sLbl = timeFmt.format(new Date(tStart));
                String mLbl = timeFmt.format(new Date(tStart + span / 2));
                String eLbl = timeFmt.format(new Date(tEnd));
                int yLbl = plotY + plotH + fm.getAscent() + 4;
                g2.drawString(sLbl, plotX, yLbl);
                g2.drawString(mLbl, plotX + (plotW - fm.stringWidth(mLbl)) / 2, yLbl);
                g2.drawString(eLbl, plotX + plotW - fm.stringWidth(eLbl), yLbl);
            } finally {
                g2.dispose();
            }
        }

        private void drawLimitLine(
                Graphics2D g2,
                int plotX,
                int plotY,
                int plotW,
                int plotH,
                double maxY,
                double limitMeters,
                Color color,
                Stroke stroke,
                String label) {
            if (!Double.isFinite(limitMeters) || limitMeters > maxY) {
                return;
            }
            double norm = Math.max(0.0, Math.min(1.0, limitMeters / maxY));
            int y = plotY + (int) Math.round((1.0 - norm) * plotH);
            g2.setColor(color);
            g2.setStroke(stroke);
            g2.drawLine(plotX, y, plotX + plotW, y);
            FontMetrics fm = g2.getFontMetrics();
            int ly = (y - 3 > plotY + fm.getAscent()) ? y - 3 : y + fm.getAscent() + 2;
            g2.drawString(label, plotX + plotW - fm.stringWidth(label) - 4, ly);
        }

        private void drawTrace(
                Graphics2D g2,
                long tStart,
                long span,
                int plotX,
                int plotY,
                int plotW,
                int plotH,
                double maxY,
                Color color,
                Stroke stroke,
                java.util.function.ToDoubleFunction<SbasTimelineSample> extractor) {
            g2.setColor(color);
            g2.setStroke(stroke);
            Path2D.Double path = new Path2D.Double();
            boolean penDown = false;
            int finiteCount = 0;
            double lastX = 0.0;
            double lastY = 0.0;
            for (SbasTimelineSample pt : samples) {
                double val = extractor.applyAsDouble(pt);
                if (!Double.isFinite(val)) {
                    penDown = false;
                    continue;
                }
                double norm = Math.max(0.0, Math.min(1.0, val / maxY));
                double x = plotX + ((pt.epochMillis() - tStart) / (double) span) * plotW;
                double y = plotY + (1.0 - norm) * plotH;
                if (!penDown) {
                    path.moveTo(x, y);
                    penDown = true;
                } else {
                    path.lineTo(x, y);
                }
                finiteCount++;
                lastX = x;
                lastY = y;
            }
            if (finiteCount == 1) {
                g2.fillOval((int) Math.round(lastX) - 3, (int) Math.round(lastY) - 3, 6, 6);
            } else if (penDown) {
                g2.draw(path);
            }
        }

        private void drawLegend(Graphics2D g2, int x, int y, Color fg) {
            g2.setFont(getFont().deriveFont(Font.BOLD, 10f));
            FontMetrics fm = g2.getFontMetrics();
            int curX = x;
            String[] names = {"HPL", "VPL", "HAL", "VAL", "Cursor"};
            Color[] cols = {HPL_COLOR, VPL_COLOR, HAL_COLOR, VAL_COLOR, CURSOR_COLOR};
            for (int i = 0; i < names.length; i++) {
                if (i == 3 && Double.isNaN(profile.valMeters())) {
                    continue;
                }
                g2.setColor(cols[i]);
                g2.fillRect(curX, y + 3, 10, 8);
                curX += 13;
                g2.setColor(fg);
                g2.drawString(names[i], curX, y + fm.getAscent());
                curX += fm.stringWidth(names[i]) + 10;
            }
        }
    }
}

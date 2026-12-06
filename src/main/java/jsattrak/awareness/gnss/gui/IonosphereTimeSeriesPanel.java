package jsattrak.awareness.gnss.gui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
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
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereProvenance;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherPoint;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverTimeSeriesPoint;

/**
 * Dual-axis Java2D time-series chart showing observer VTEC, {@code ΔTEC} anomaly bars,
 * single-frequency zenith/slant delay, optional 3-hour {@code Kp} storm bars, and an active
 * epoch cursor with explicit source and baseline provenance subtitle.
 */
public class IonosphereTimeSeriesPanel extends JPanel {

    private static final Color VTEC_COLOR = new Color(0x00, 0xD8, 0xF6);
    private static final Color DELAY_COLOR = new Color(0x52, 0xC4, 0x1A);
    private static final Color SLANT_COLOR = new Color(0xC0, 0x84, 0xFC);
    private static final Color ANOM_POS_FILL = new Color(245, 130, 32, 125);
    private static final Color ANOM_NEG_FILL = new Color(56, 132, 244, 125);
    private static final Color CURSOR_COLOR = new Color(255, 224, 92, 230);

    private static final int PAD_LEFT = 46;
    private static final int PAD_RIGHT = 44;
    private static final int PAD_TOP = 26;
    private static final int PAD_BOTTOM = 28;

    private final JLabel sourceSubtitleLabel;
    private final JCheckBox showKpCheckBox;
    private final PlotCanvas plotCanvas;

    private List<ObserverTimeSeriesPoint> series = List.of();
    private SpaceWeatherSnapshot spaceWeather;
    private IonosphereBand band = IonosphereBand.L1_E1;
    private long activeEpochMillis;
    private TimeZone displayTz = TimeZone.getTimeZone("UTC");
    private IonosphereProvenance provenance = IonosphereProvenance.offline();
    private boolean showKpBars = true;

    public IonosphereTimeSeriesPanel() {
        this(null);
    }

    public IonosphereTimeSeriesPanel(Consumer<Long> onJumpToEpoch) {
        super(new BorderLayout(2, 2));
        setOpaque(true);

        JPanel topBar = new JPanel(new BorderLayout(6, 0));
        topBar.setOpaque(false);
        topBar.setBorder(new EmptyBorder(2, 4, 0, 4));

        sourceSubtitleLabel = new JLabel("Source: Offline");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(mutedForeground());

        showKpCheckBox = new JCheckBox("Kp bars", true);
        showKpCheckBox.setFont(showKpCheckBox.getFont().deriveFont(10.5f));
        showKpCheckBox.setOpaque(false);
        showKpCheckBox.setToolTipText("Overlay 3-hour planetary Kp storm bars (0..9)");

        JPanel rightWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        rightWrap.setOpaque(false);
        rightWrap.add(showKpCheckBox);

        topBar.add(sourceSubtitleLabel, BorderLayout.CENTER);
        topBar.add(rightWrap, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        plotCanvas = new PlotCanvas(onJumpToEpoch);
        add(plotCanvas, BorderLayout.CENTER);

        showKpCheckBox.addActionListener(e -> {
            this.showKpBars = showKpCheckBox.isSelected();
            plotCanvas.repaint();
        });
    }

    public void setData(
            List<ObserverTimeSeriesPoint> series,
            SpaceWeatherSnapshot spaceWeather,
            IonosphereBand band,
            long activeEpochMillis,
            TimeZone displayTz,
            IonosphereProvenance provenance) {
        this.series = series != null ? List.copyOf(series) : List.of();
        this.spaceWeather = spaceWeather;
        this.band = band != null ? band : IonosphereBand.L1_E1;
        this.activeEpochMillis = activeEpochMillis;
        this.displayTz = displayTz != null ? displayTz : TimeZone.getTimeZone("UTC");
        this.provenance = provenance != null ? provenance : IonosphereProvenance.offline();
        updateSubtitle();
        plotCanvas.repaint();
    }

    public void setShowKpBars(boolean showKpBars) {
        this.showKpBars = showKpBars;
        showKpCheckBox.setSelected(showKpBars);
        plotCanvas.repaint();
    }

    public boolean isShowKpBars() {
        return showKpBars;
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    public JCheckBox getShowKpCheckBox() {
        return showKpCheckBox;
    }

    private void updateSubtitle() {
        String prefix = provenance.trainingScenario() ? "[TRAINING] " : (provenance.cached() ? "[Cached] " : "");
        String text = String.format(Locale.US,
                "%sMap: %s (%s) | \u0394TEC: %s | SW: %s",
                prefix,
                provenance.mapSourceLabel(),
                provenance.mapEpochMode(),
                provenance.anomalyBaselineLabel(),
                provenance.spaceWeatherSourceLabel());
        sourceSubtitleLabel.setText(text);
        sourceSubtitleLabel.setToolTipText(text);
    }

    private final class PlotCanvas extends JPanel {

        private final Consumer<Long> onJumpToEpoch;

        PlotCanvas(Consumer<Long> onJumpToEpoch) {
            this.onJumpToEpoch = onJumpToEpoch;
            setPreferredSize(new Dimension(420, 250));
            setMinimumSize(new Dimension(240, 170));
            setOpaque(true);
            if (onJumpToEpoch != null) {
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            }
            ToolTipManager.sharedInstance().registerComponent(this);

            MouseAdapter mouseAdapter = new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1 && PlotCanvas.this.onJumpToEpoch != null
                            && series.size() >= 2) {
                        long ep = epochAtX(e.getX());
                        if (ep > 0L) {
                            PlotCanvas.this.onJumpToEpoch.accept(ep);
                        }
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    updateHoverTooltip(e.getX());
                }
            };
            addMouseListener(mouseAdapter);
            addMouseMotionListener(mouseAdapter);
        }

        private long epochAtX(int x) {
            if (series.isEmpty()) {
                return 0L;
            }
            long tStart = series.get(0).epochMillis();
            long tEnd = series.get(series.size() - 1).epochMillis();
            if (tEnd <= tStart) {
                return tStart;
            }
            int plotW = Math.max(1, getWidth() - PAD_LEFT - PAD_RIGHT);
            double frac = Math.max(0.0, Math.min(1.0, (x - PAD_LEFT) / (double) plotW));
            return tStart + Math.round(frac * (tEnd - tStart));
        }

        private void updateHoverTooltip(int x) {
            if (series.isEmpty()) {
                setToolTipText(null);
                return;
            }
            long ep = epochAtX(x);
            ObserverTimeSeriesPoint nearest = series.get(0);
            long bestDiff = Math.abs(nearest.epochMillis() - ep);
            for (ObserverTimeSeriesPoint pt : series) {
                long diff = Math.abs(pt.epochMillis() - ep);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    nearest = pt;
                }
            }
            double kp = nearestKpAt(nearest.epochMillis());
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            fmt.setTimeZone(displayTz);
            String tzId = "UTC".equalsIgnoreCase(displayTz.getID()) ? "UTC" : displayTz.getID();
            String vtecStr = Double.isFinite(nearest.observerVtecTecu())
                    ? String.format(Locale.US, "%.1f TECU", nearest.observerVtecTecu()) : "N/A";
            String anomStr = Double.isFinite(nearest.observerAnomalyTecu())
                    ? String.format(Locale.US, "%+.1f TECU", nearest.observerAnomalyTecu()) : "N/A";
            String zStr = Double.isFinite(nearest.observerZenithDelayM())
                    ? String.format(Locale.US, "%.2f m", nearest.observerZenithDelayM()) : "N/A";
            String sStr = Double.isFinite(nearest.maxVisibleSlantDelayM())
                    ? String.format(Locale.US, "%.2f m", nearest.maxVisibleSlantDelayM()) : "N/A";
            String kpStr = Double.isFinite(kp) ? String.format(Locale.US, "%.1f", kp) : "N/A";
            setToolTipText(String.format(Locale.US,
                    "<html><b>%s %s</b><br>VTEC: %s &nbsp; \u0394TEC: %s<br>%s Zenith: %s &nbsp; 15\u00B0 Slant: %s<br>Kp: %s</html>",
                    fmt.format(new Date(nearest.epochMillis())), tzId,
                    vtecStr, anomStr, band.getShortLabel(), zStr, sStr, kpStr));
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

                drawLegend(g2, plotX, 6, fg);

                if (series.isEmpty()) {
                    g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 120));
                    g2.drawRect(plotX, plotY, plotW, plotH);
                    g2.setColor(muted);
                    String empty = "Select a live, local, or training dataset to view VTEC & delay series";
                    g2.drawString(empty, plotX + Math.max(6, (plotW - fm.stringWidth(empty)) / 2), plotY + plotH / 2);
                    return;
                }

                long tStart = series.get(0).epochMillis();
                long tEnd = series.get(series.size() - 1).epochMillis();
                long span = Math.max(1L, tEnd - tStart);

                double minTecu = 0.0;
                double maxTecu = 40.0;
                double maxDelayM = 10.0;
                for (ObserverTimeSeriesPoint pt : series) {
                    if (Double.isFinite(pt.observerVtecTecu())) {
                        maxTecu = Math.max(maxTecu, pt.observerVtecTecu());
                    }
                    if (Double.isFinite(pt.observerAnomalyTecu())) {
                        minTecu = Math.min(minTecu, pt.observerAnomalyTecu());
                        maxTecu = Math.max(maxTecu, pt.observerAnomalyTecu());
                    }
                    if (Double.isFinite(pt.observerZenithDelayM())) {
                        maxDelayM = Math.max(maxDelayM, pt.observerZenithDelayM());
                    }
                    if (Double.isFinite(pt.maxVisibleSlantDelayM())) {
                        maxDelayM = Math.max(maxDelayM, pt.maxVisibleSlantDelayM());
                    }
                }
                double niceMaxTecu = Math.ceil(maxTecu / 20.0) * 20.0;
                double niceMinTecu = minTecu < -0.5 ? -Math.ceil(Math.abs(minTecu) / 10.0) * 10.0 : 0.0;
                double tecuSpan = Math.max(10.0, niceMaxTecu - niceMinTecu);
                double niceMaxDelay = Math.ceil(maxDelayM / 5.0) * 5.0;

                // Gridlines & left Y ticks (TECU)
                Color gridLine = new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 60);
                int steps = 4;
                for (int i = 0; i <= steps; i++) {
                    double frac = i / (double) steps;
                    double val = niceMinTecu + frac * tecuSpan;
                    int y = plotY + (int) Math.round((1.0 - frac) * plotH);
                    g2.setColor(gridLine);
                    g2.drawLine(plotX, y, plotX + plotW, y);
                    g2.setColor(muted);
                    String lbl = String.format(Locale.US, "%.0f", val);
                    g2.drawString(lbl, plotX - fm.stringWidth(lbl) - 5, y + fm.getAscent() / 2 - 1);

                    double delayTick = frac * niceMaxDelay;
                    String dLbl = String.format(Locale.US, "%.0fm", delayTick);
                    g2.drawString(dLbl, plotX + plotW + 5, y + fm.getAscent() / 2 - 1);
                }

                // Unit labels
                g2.setColor(muted);
                g2.drawString("TECU", 4, plotY + 10);
                g2.drawString(band.getShortLabel(), plotX + plotW + 4, plotY - 6);

                Shape oldClip = g2.getClip();
                g2.clipRect(plotX, plotY, plotW, plotH);

                // 1. Optional Kp 3-hour storm bars along bottom 40% of plot
                if (showKpBars && spaceWeather != null && !spaceWeather.kpSeries().isEmpty()) {
                    List<SpaceWeatherPoint> kpPts = spaceWeather.kpSeries();
                    int maxHalfW = Math.max(4, plotW / 6);
                    int barHalfW = (int) Math.max(2L,
                            Math.min(maxHalfW, Math.round((3L * 3600_000L / (double) span) * plotW * 0.42)));
                    for (SpaceWeatherPoint pt : kpPts) {
                        if (pt.epochMillis() < tStart - 3L * 3600_000L || pt.epochMillis() > tEnd + 3L * 3600_000L
                                || !Double.isFinite(pt.value())) {
                            continue;
                        }
                        long cxLong = plotX + Math.round(((pt.epochMillis() - tStart) / (double) span) * plotW);
                        if (cxLong + barHalfW < plotX || cxLong - barHalfW > plotX + plotW) {
                            continue;
                        }
                        int cx = (int) cxLong;
                        double kpNorm = Math.max(0.0, Math.min(9.0, pt.value())) / 9.0;
                        int barH = Math.max(2, (int) Math.round(kpNorm * (plotH * 0.36)));
                        g2.setColor(colorForKp(pt.value()));
                        g2.fillRect(cx - barHalfW, plotY + plotH - barH, barHalfW * 2, barH);
                    }
                }

                // 2. Zero TECU baseline + ΔTEC bars
                int zeroY = plotY + (int) Math.round((1.0 - (0.0 - niceMinTecu) / tecuSpan) * plotH);
                if (niceMinTecu < 0.0) {
                    g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 110));
                    g2.drawLine(plotX, zeroY, plotX + plotW, zeroY);
                }
                int anomBarW = Math.max(3, Math.min(12, plotW / Math.max(1, series.size() * 2)));
                for (ObserverTimeSeriesPoint pt : series) {
                    if (!Double.isFinite(pt.observerAnomalyTecu())) {
                        continue;
                    }
                    int cx = plotX + (int) Math.round(((pt.epochMillis() - tStart) / (double) span) * plotW);
                    int valY = plotY + (int) Math.round((1.0 - (pt.observerAnomalyTecu() - niceMinTecu) / tecuSpan) * plotH);
                    int top = Math.min(zeroY, valY);
                    int barH = Math.max(1, Math.abs(valY - zeroY));
                    g2.setColor(pt.observerAnomalyTecu() >= 0.0 ? ANOM_POS_FILL : ANOM_NEG_FILL);
                    g2.fillRect(cx - anomBarW / 2, top, anomBarW, barH);
                }

                // 3. 15° Slant Delay dashed trace (right Y axis)
                Stroke dashed = new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        10f, new float[]{4f, 4f}, 0f);
                drawTrace(g2, tStart, span, plotX, plotY, plotW, plotH, 0.0, niceMaxDelay,
                        SLANT_COLOR, dashed, ObserverTimeSeriesPoint::maxVisibleSlantDelayM);

                // 4. Zenith Delay solid trace (right Y axis)
                drawTrace(g2, tStart, span, plotX, plotY, plotW, plotH, 0.0, niceMaxDelay,
                        DELAY_COLOR, new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND),
                        ObserverTimeSeriesPoint::observerZenithDelayM);

                // 5. VTEC primary line (left Y axis)
                drawTrace(g2, tStart, span, plotX, plotY, plotW, plotH, niceMinTecu, niceMaxTecu,
                        VTEC_COLOR, new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND),
                        ObserverTimeSeriesPoint::observerVtecTecu);

                // 6. Active epoch vertical cursor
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

        private void drawTrace(
                Graphics2D g2,
                long tStart,
                long span,
                int plotX,
                int plotY,
                int plotW,
                int plotH,
                double minY,
                double maxY,
                Color color,
                Stroke stroke,
                java.util.function.ToDoubleFunction<ObserverTimeSeriesPoint> extractor) {
            double yRange = Math.max(1e-6, maxY - minY);
            g2.setColor(color);
            g2.setStroke(stroke);
            Path2D.Double path = new Path2D.Double();
            boolean penDown = false;
            for (ObserverTimeSeriesPoint pt : series) {
                double val = extractor.applyAsDouble(pt);
                if (!Double.isFinite(val)) {
                    penDown = false;
                    continue;
                }
                double norm = Math.max(0.0, Math.min(1.0, (val - minY) / yRange));
                double x = plotX + ((pt.epochMillis() - tStart) / (double) span) * plotW;
                double y = plotY + (1.0 - norm) * plotH;
                if (!penDown) {
                    path.moveTo(x, y);
                    penDown = true;
                } else {
                    path.lineTo(x, y);
                }
            }
            if (penDown) {
                g2.draw(path);
            }
        }

        private void drawLegend(Graphics2D g2, int x, int y, Color fg) {
            g2.setFont(getFont().deriveFont(Font.BOLD, 10f));
            FontMetrics fm = g2.getFontMetrics();
            int curX = x;
            String[] names = {"VTEC", "\u0394TEC", "Zenith (m)", "15\u00B0 Slant (m)"};
            Color[] cols = {VTEC_COLOR, ANOM_POS_FILL, DELAY_COLOR, SLANT_COLOR};
            for (int i = 0; i < names.length; i++) {
                g2.setColor(cols[i]);
                g2.fillRect(curX, y + 3, 10, 8);
                curX += 13;
                g2.setColor(fg);
                g2.drawString(names[i], curX, y + fm.getAscent());
                curX += fm.stringWidth(names[i]) + 10;
            }
        }

        private double nearestKpAt(long epochMillis) {
            if (spaceWeather == null || spaceWeather.kpSeries().isEmpty()) {
                return Double.NaN;
            }
            SpaceWeatherPoint best = null;
            long bestDiff = Long.MAX_VALUE;
            for (SpaceWeatherPoint pt : spaceWeather.kpSeries()) {
                long d = Math.abs(pt.epochMillis() - epochMillis);
                if (d < bestDiff) {
                    bestDiff = d;
                    best = pt;
                }
            }
            return best != null ? best.value() : Double.NaN;
        }
    }

    private static Color colorForKp(double kp) {
        if (kp >= 7.0) {
            return new Color(220, 38, 38, 78);
        }
        if (kp >= 5.0) {
            return new Color(234, 88, 12, 72);
        }
        if (kp >= 4.0) {
            return new Color(234, 179, 8, 65);
        }
        return new Color(34, 197, 94, 48);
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

package jsattrak.awareness.gnss.gui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.border.EmptyBorder;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasProvenance;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelSolution;

/**
 * Instantaneous SBAS integrity gauges displaying {@code HPL / HAL} and {@code VPL / VAL} bar
 * indicators plus a 4-profile {@code NPA / APV-I / LPV-200 / CAT-I} availability matrix and
 * explicit source provenance subtitle.
 */
public class SbasIntegrityGaugePanel extends JPanel {

    private static final Color PASS_GREEN = new Color(0x3F, 0xBF, 0x6A);
    private static final Color WARN_AMBER = new Color(0xFA, 0x8C, 0x16);
    private static final Color FAIL_RED = new Color(0xE5, 0x48, 0x4D);

    private final JLabel sourceSubtitleLabel;
    private final GaugeCanvas gaugeCanvas;
    private final Map<SbasAlertLimitProfile, JPanel> profileCards = new EnumMap<>(SbasAlertLimitProfile.class);
    private final Map<SbasAlertLimitProfile, JLabel> profileStatusLabels = new EnumMap<>(SbasAlertLimitProfile.class);

    private SbasProtectionLevelSolution solution;
    private SbasAlertLimitProfile selectedProfile = SbasAlertLimitProfile.LPV_200;
    private SbasProvenance provenance = SbasProvenance.offline();

    public SbasIntegrityGaugePanel() {
        super(new BorderLayout(4, 4));
        setOpaque(true);
        setBorder(new EmptyBorder(2, 4, 4, 4));

        sourceSubtitleLabel = new JLabel("Integrity Gauge: Offline");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(SbasTab.mutedForeground());
        add(sourceSubtitleLabel, BorderLayout.NORTH);

        gaugeCanvas = new GaugeCanvas();
        add(gaugeCanvas, BorderLayout.CENTER);

        JPanel matrixPanel = new JPanel(new GridLayout(1, 4, 6, 0));
        matrixPanel.setOpaque(false);
        for (SbasAlertLimitProfile p : SbasAlertLimitProfile.values()) {
            JPanel card = new JPanel(new BorderLayout(0, 2));
            card.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(SbasTab.borderColor()),
                    new EmptyBorder(4, 6, 4, 6)));
            String limits = Double.isFinite(p.valMeters())
                    ? String.format(Locale.US, "%s (%.0f/%.0fm)", shortProfileName(p), p.halMeters(), p.valMeters())
                    : String.format(Locale.US, "%s (%.0fm/—)", shortProfileName(p), p.halMeters());
            JLabel titleLbl = new JLabel(limits, SwingConstants.CENTER);
            titleLbl.setFont(titleLbl.getFont().deriveFont(10f));
            titleLbl.setForeground(SbasTab.mutedForeground());

            JLabel statusLbl = new JLabel("UNAVAILABLE", SwingConstants.CENTER);
            statusLbl.setFont(statusLbl.getFont().deriveFont(Font.BOLD, 11f));
            statusLbl.setForeground(FAIL_RED);

            card.add(titleLbl, BorderLayout.NORTH);
            card.add(statusLbl, BorderLayout.CENTER);
            matrixPanel.add(card);
            profileCards.put(p, card);
            profileStatusLabels.put(p, statusLbl);
        }
        add(matrixPanel, BorderLayout.SOUTH);
    }

    public void setData(
            SbasProtectionLevelSolution solution,
            SbasAlertLimitProfile selectedProfile,
            SbasProvenance provenance) {
        this.solution = solution;
        this.selectedProfile = selectedProfile != null ? selectedProfile : SbasAlertLimitProfile.LPV_200;
        this.provenance = provenance != null ? provenance : SbasProvenance.offline();
        updateSubtitleAndMatrix();
        gaugeCanvas.repaint();
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    public String getProfileStatusText(SbasAlertLimitProfile profile) {
        JLabel lbl = profile != null ? profileStatusLabels.get(profile) : null;
        return lbl != null ? lbl.getText() : "";
    }

    private void updateSubtitleAndMatrix() {
        String prefix = provenance.trainingScenario() ? "[TRAINING] " : (provenance.cached() ? "[Cached] " : "");
        String obsName = (solution != null && solution.observer() != null && !solution.observer().label().isBlank())
                ? solution.observer().label() : "Observer";
        int valid = solution != null ? solution.validSvCount() : 0;
        int total = solution != null ? solution.totalSvCount() : 0;
        String tier = (solution != null && !solution.coverageTier().isBlank()) ? solution.coverageTier() : "--";

        String sub = String.format(Locale.US,
                "%sEngine: %s | %s (%s) | Sky: %s (%d/%d SVs)",
                prefix,
                provenance.integrityEngineLabel(),
                obsName,
                tier,
                provenance.observerSkySourceLabel(),
                valid,
                total);
        sourceSubtitleLabel.setText(sub);
        sourceSubtitleLabel.setToolTipText(sub);

        for (SbasAlertLimitProfile p : SbasAlertLimitProfile.values()) {
            JPanel card = profileCards.get(p);
            JLabel statusLbl = profileStatusLabels.get(p);
            boolean satisfied = solution != null && solution.isProfileSatisfied(p);
            statusLbl.setText(satisfied ? "AVAILABLE" : "UNAVAILABLE");
            statusLbl.setForeground(satisfied ? PASS_GREEN : FAIL_RED);

            Color borderCol = (p == selectedProfile)
                    ? SbasTab.uiColor("Component.focusColor", new Color(0x3B, 0x82, 0xF6))
                    : SbasTab.borderColor();
            int thickness = (p == selectedProfile) ? 2 : 1;
            card.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(borderCol, thickness),
                    new EmptyBorder(4, 6, 4, 6)));

            if (solution != null && !solution.available() && !solution.unavailableReason().isBlank()) {
                card.setToolTipText(solution.unavailableReason());
            } else {
                card.setToolTipText(p.displayName() + ": " + (satisfied ? "AVAILABLE" : "UNAVAILABLE"));
            }
        }
    }

    private static String shortProfileName(SbasAlertLimitProfile p) {
        return p == SbasAlertLimitProfile.NPA ? "NPA" : p.displayName();
    }

    private final class GaugeCanvas extends JPanel {

        GaugeCanvas() {
            setPreferredSize(new Dimension(320, 150));
            setMinimumSize(new Dimension(220, 110));
            setOpaque(true);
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

                g2.setColor(plotBg);
                g2.fillRect(4, 4, Math.max(20, w - 8), Math.max(20, h - 8));
                g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 95));
                g2.drawRect(4, 4, Math.max(20, w - 8), Math.max(20, h - 8));

                int padX = 14;
                int barW = Math.max(40, w - padX * 2);
                int barH = Math.max(16, Math.min(24, (h - 70) / 3));

                double hpl = solution != null && solution.available() ? solution.hplMeters() : Double.NaN;
                double vpl = solution != null && solution.available() ? solution.vplMeters() : Double.NaN;
                double hal = selectedProfile.halMeters();
                double val = selectedProfile.valMeters();

                int y1 = Math.max(26, h / 4 - 4);
                drawGaugeRow(g2, padX, y1, barW, barH, "HPL vs HAL", hpl, hal, false, fg, muted);

                int y2 = Math.max(y1 + barH + 34, (h * 2) / 3 - 8);
                drawGaugeRow(g2, padX, y2, barW, barH, "VPL vs VAL", vpl, val,
                        Double.isNaN(val), fg, muted);

                if (solution == null || !solution.available()) {
                    String reason = (solution != null && !solution.unavailableReason().isBlank())
                            ? solution.unavailableReason()
                            : "Protection levels unavailable";
                    g2.setFont(getFont().deriveFont(Font.ITALIC, 10.5f));
                    g2.setColor(FAIL_RED);
                    FontMetrics fm = g2.getFontMetrics();
                    if (fm.stringWidth(reason) > barW) {
                        reason = reason.substring(0, Math.max(12, Math.min(reason.length(), 48))) + "...";
                    }
                    g2.drawString(reason, padX, h - 10);
                }
            } finally {
                g2.dispose();
            }
        }

        private void drawGaugeRow(
                Graphics2D g2,
                int x,
                int y,
                int width,
                int barH,
                String label,
                double plMeters,
                double limitMeters,
                boolean verticalNotApplicable,
                Color fg,
                Color muted) {
            g2.setFont(getFont().deriveFont(Font.BOLD, 11f));
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(fg);
            g2.drawString(label, x, y - 6);

            String readout;
            Color fillCol;
            if (verticalNotApplicable) {
                readout = Double.isFinite(plMeters)
                        ? String.format(Locale.US, "%.1f m (VAL N/A for NPA)", plMeters)
                        : "N/A (Horizontal-only NPA profile)";
                fillCol = muted;
            } else if (!Double.isFinite(plMeters)) {
                readout = String.format(Locale.US, "UNAVAILABLE / %.1f m", limitMeters);
                fillCol = FAIL_RED;
            } else {
                double pct = (plMeters / Math.max(1e-6, limitMeters)) * 100.0;
                String statusTag = plMeters <= limitMeters ? "OK" : "EXCEEDED";
                readout = String.format(Locale.US, "%.1f m / %.1f m (%.0f%% %s)",
                        plMeters, limitMeters, pct, statusTag);
                if (plMeters > limitMeters) {
                    fillCol = FAIL_RED;
                } else if (pct >= 75.0) {
                    fillCol = WARN_AMBER;
                } else {
                    fillCol = PASS_GREEN;
                }
            }

            g2.setFont(getFont().deriveFont(Font.BOLD, 10.5f));
            FontMetrics rfm = g2.getFontMetrics();
            g2.setColor(verticalNotApplicable ? muted : fillCol);
            g2.drawString(readout, x + width - rfm.stringWidth(readout), y - 6);

            // Track background
            g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 42));
            g2.fillRoundRect(x, y, width, barH, 6, 6);

            if (!verticalNotApplicable && Double.isFinite(limitMeters)) {
                double scaleMax = Double.isFinite(plMeters)
                        ? Math.max(limitMeters * 1.4, plMeters * 1.15)
                        : limitMeters * 1.4;
                if (Double.isFinite(plMeters)) {
                    double fillFrac = Math.max(0.0, Math.min(1.0, plMeters / scaleMax));
                    int fillW = Math.max(3, (int) Math.round(fillFrac * width));
                    g2.setColor(new Color(fillCol.getRed(), fillCol.getGreen(), fillCol.getBlue(), 195));
                    g2.fillRoundRect(x, y, fillW, barH, 6, 6);
                }

                // Limit threshold marker
                double limitFrac = Math.max(0.0, Math.min(1.0, limitMeters / scaleMax));
                int lx = x + (int) Math.round(limitFrac * width);
                Stroke oldStroke = g2.getStroke();
                g2.setColor(fg);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        10f, new float[]{4f, 3f}, 0f));
                g2.drawLine(lx, y - 2, lx, y + barH + 2);
                g2.setStroke(oldStroke);
            } else if (!verticalNotApplicable) {
                g2.setColor(new Color(FAIL_RED.getRed(), FAIL_RED.getGreen(), FAIL_RED.getBlue(), 95));
                g2.fillRoundRect(x, y, width, barH, 6, 6);
            }

            g2.setColor(new Color(muted.getRed(), muted.getGreen(), muted.getBlue(), 110));
            g2.drawRoundRect(x, y, width, barH, 6, 6);
        }
    }
}

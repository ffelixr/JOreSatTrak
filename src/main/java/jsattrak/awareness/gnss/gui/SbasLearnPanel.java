package jsattrak.awareness.gnss.gui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.LayoutManager2;
import java.awt.Rectangle;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios.ScenarioId;

/**
 * Structured SBAS educational reference panel covering EGNOS/WAAS architecture, DO-229
 * {@code HPL}/{@code VPL} vs accuracy, {@code UDRE}/{@code GIVE} error bounds, a comparison of all
 * 5 regional SBAS constellations, and 1-click offline training scenario launchers.
 */
public class SbasLearnPanel extends JPanel {

    private final Map<ScenarioId, JButton> scenarioButtons = new EnumMap<>(ScenarioId.class);
    private final JScrollPane cardsScrollPane;

    public SbasLearnPanel(Consumer<ScenarioId> onActivateScenario) {
        super(new BorderLayout(6, 6));
        setBorder(new EmptyBorder(4, 4, 4, 4));

        JPanel actionBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        actionBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, SbasTab.borderColor()),
                new EmptyBorder(2, 2, 4, 2)));

        JLabel prompt = new JLabel("Offline Training Scenarios:");
        prompt.setFont(prompt.getFont().deriveFont(Font.BOLD, 11f));
        actionBar.add(prompt);

        addScenarioButton(actionBar, ScenarioId.EGNOS_NOMINAL_EUROPE, "EGNOS Nominal",
                "Load offline EGNOS Nominal Europe scenario (Madrid, LPV-200 AVAILABLE)", onActivateScenario);
        addScenarioButton(actionBar, ScenarioId.EGNOS_STORM_DEGRADED, "EGNOS Storm / VPL",
                "Load offline EGNOS Storm scenario (PRN 121 MT 0, GIVEI 12-13, VPL > 35 m LPV-200 UNAVAILABLE)",
                onActivateScenario);
        addScenarioButton(actionBar, ScenarioId.WAAS_NOMINAL_NORTH_AMERICA, "WAAS Nominal",
                "Load offline WAAS Nominal North America scenario (Kansas City, LPV-200 AVAILABLE)",
                onActivateScenario);
        add(actionBar, BorderLayout.NORTH);

        ScrollableCardsPanel cardsStack = new ScrollableCardsPanel();
        cardsStack.setLayout(new BoxLayout(cardsStack, BoxLayout.Y_AXIS));
        cardsStack.setBorder(new EmptyBorder(4, 4, 6, 4));

        addCard(cardsStack,
                "1. How SBAS Works",
                "Satellite-Based Augmentation Systems (SBAS) overlay wide-area differential corrections and real-time integrity bounds onto GPS/GNSS L1 (1575.42 MHz). "
                        + "Distributed ground reference stations (RIMS/WRS) track GNSS satellites, Master Control Centers (MCC/WMS) separate clock/orbit and ionospheric delays, "
                        + "and geostationary (GEO) satellites broadcast 250 bps RTCA DO-229 frames protected by 24-bit CRC-24Q: MT 0 (Test / Do Not Use), MT 1 (PRN Mask), "
                        + "MT 2-5 (fast pseudorange corrections & UDREI), MT 18/26 (5\u00B0\u00D75\u00B0 IGP delays & GIVEI), and MT 24/25 (long-term orbit/clock).");

        addCard(cardsStack,
                "2. HPL / VPL vs Accuracy",
                "SBAS certifies integrity, not merely average accuracy. Horizontal and Vertical Protection Levels (HPL, VPL) bound true position error with missed-integrity probability "
                        + "10\u207B\u2077 per approach via DO-229 fault-free (H0) projection matrix S: HPL = K_H \u00B7 d_major and VPL = K_V \u00B7 \u03C3_U. "
                        + "An approach profile is AVAILABLE only when HPL \u2264 HAL and VPL \u2264 VAL: "
                        + "NPA (HAL 556 m, K_H 6.18), APV-I (HAL 40 m, VAL 50 m), LPV-200 (HAL 40 m, VAL 35 m, K_H 6.0, K_V 5.33), and CAT-I (HAL 40 m, VAL 10 m).");

        addCard(cardsStack,
                "3. UDRE & GIVE Error Bounds",
                "Each ranged satellite's variance is \u03C3\u00B2 = \u03C3_flt\u00B2(UDREI) + \u03C3_UIRE\u00B2 + \u03C3_air\u00B2(el) + \u03C3_tropo\u00B2(el). "
                        + "UDREI (0\u201313, Table A-25; 14 = Not Monitored, 15 = Do Not Use) bounds satellite clock/ephemeris error. "
                        + "GIVEI (0\u201314, Table A-29; 15 = Not Monitored) bounds vertical ionospheric grid error at the 350 km Ionospheric Pierce Point (IPP), interpolated across "
                        + "4 or 3 surrounding IGPs and scaled by obliquity F_pp(el). Severe ionospheric storms inflate GIVEI and drive VPL above VAL even with healthy GPS DOP.");

        addCard(cardsStack,
                "4. 5 Regional Systems Compared",
                "\u2022 EGNOS (Europe \u2014 EU / EUSPA / ESSP): PRNs 120, 121, 123, 124, 126, 136; OS, SoL, LPV-200 across Europe & Mediterranean.\n"
                        + "\u2022 WAAS (North America \u2014 FAA): PRNs 131, 133, 135, 138; NPA, APV-I, LPV-200 across CONUS, Canada, Alaska, Mexico.\n"
                        + "\u2022 MSAS (Japan \u2014 JCAB): PRNs 129, 137; NPA and APV-I over the Japanese FIR.\n"
                        + "\u2022 GAGAN (India \u2014 ISRO / AAI): PRNs 127, 128, 132, 139; NPA and APV-I over the Indian subcontinent.\n"
                        + "\u2022 SDCM (Russia \u2014 Roscosmos): PRNs 125, 140, 141; Open Service / Test augmentation over Eurasia.");

        cardsScrollPane = new JScrollPane(
                cardsStack,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        cardsScrollPane.getVerticalScrollBar().setUnitIncrement(14);
        cardsScrollPane.setPreferredSize(new Dimension(360, 260));
        add(cardsScrollPane, BorderLayout.CENTER);
    }

    public JButton getScenarioButton(ScenarioId id) {
        return id != null ? scenarioButtons.get(id) : null;
    }

    public JScrollPane getCardsScrollPane() {
        return cardsScrollPane;
    }

    private void addScenarioButton(
            JPanel parent,
            ScenarioId id,
            String label,
            String tooltip,
            Consumer<ScenarioId> onActivateScenario) {
        JButton btn = new JButton(label);
        btn.setToolTipText(tooltip);
        btn.addActionListener(e -> {
            if (onActivateScenario != null) {
                onActivateScenario.accept(id);
            }
        });
        parent.add(btn);
        scenarioButtons.put(id, btn);
    }

    private static void addCard(JPanel parent, String title, String body) {
        JPanel card = new JPanel(new BorderLayout(2, 4)) {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, pref.height);
            }
        };
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(SbasTab.borderColor()),
                new EmptyBorder(6, 8, 6, 8)));

        JLabel titleLabel = new JLabel(title);
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 11.5f));

        JTextArea area = new JTextArea(body);
        area.setWrapStyleWord(true);
        area.setLineWrap(true);
        area.setEditable(false);
        area.setFocusable(false);
        area.setOpaque(false);
        area.setBorder(null);
        area.setFont(UIManager.getFont("Label.font") != null
                ? UIManager.getFont("Label.font").deriveFont(11f)
                : titleLabel.getFont().deriveFont(Font.PLAIN, 11f));

        card.add(titleLabel, BorderLayout.NORTH);
        card.add(area, BorderLayout.CENTER);
        parent.add(card);
        parent.add(Box.createVerticalStrut(6));
    }

    private static final class ScrollableCardsPanel extends JPanel implements Scrollable {

        @Override
        public void setBounds(int x, int y, int width, int height) {
            boolean widthChanged = width != getWidth();
            super.setBounds(x, y, width, height);
            if (widthChanged && width > 0) {
                super.doLayout();
                for (Component child : getComponents()) {
                    if (child instanceof Container c) {
                        c.doLayout();
                    }
                }
                invalidateNestedLayouts();
                revalidate();
            }
        }

        private void invalidateNestedLayouts() {
            if (getLayout() instanceof LayoutManager2 lm) {
                lm.invalidateLayout(this);
            }
            for (Component child : getComponents()) {
                if (child instanceof Container c) {
                    if (c.getLayout() instanceof LayoutManager2 lm) {
                        lm.invalidateLayout(c);
                    }
                    c.invalidate();
                }
            }
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            int span = (orientation == SwingConstants.VERTICAL)
                    ? visibleRect.height
                    : visibleRect.width;
            return Math.max(24, span - 16);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }
}

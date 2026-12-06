package jsattrak.awareness.gnss.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;

/**
 * Structured educational reference panel covering ionospheric GNSS physics, disturbance indices,
 * ROTI scintillation, and Differential Code Biases with 1-click offline training scenario loaders.
 */
public class IonosphereLearnPanel extends JPanel {

    private final JButton loadQuietScenarioButton;
    private final JButton loadStormScenarioButton;

    public IonosphereLearnPanel(Runnable onLoadQuietScenario, Runnable onLoadStormScenario) {
        super(new BorderLayout(6, 6));
        setBorder(new EmptyBorder(4, 4, 4, 4));

        JPanel actionBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        actionBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, borderColor()),
                new EmptyBorder(2, 2, 4, 2)));

        JLabel prompt = new JLabel("Offline Training Scenarios:");
        prompt.setFont(prompt.getFont().deriveFont(Font.BOLD, 11f));

        loadQuietScenarioButton = new JButton("Load Quiet Day Scenario");
        loadQuietScenarioButton.setToolTipText("Load bundled offline Quiet Solar Day ionosphere scenario (G0, Kp ~1.7)");
        loadQuietScenarioButton.addActionListener(e -> {
            if (onLoadQuietScenario != null) {
                onLoadQuietScenario.run();
            }
        });

        loadStormScenarioButton = new JButton("Load G4 Storm Scenario");
        loadStormScenarioButton.setToolTipText("Load bundled offline G4 Geomagnetic Storm scenario (Kp 8.3, Dst -220 nT, high ROTI)");
        loadStormScenarioButton.addActionListener(e -> {
            if (onLoadStormScenario != null) {
                onLoadStormScenario.run();
            }
        });

        actionBar.add(prompt);
        actionBar.add(loadQuietScenarioButton);
        actionBar.add(loadStormScenarioButton);
        add(actionBar, BorderLayout.NORTH);

        JPanel cardsStack = new JPanel();
        cardsStack.setLayout(new BoxLayout(cardsStack, BoxLayout.Y_AXIS));
        cardsStack.setBorder(new EmptyBorder(4, 4, 6, 4));

        addCard(cardsStack,
                "1. TEC & 1/f\u00B2 Delay",
                "1 TECU = 10\u00B9\u2076 electrons/m\u00B2 along a 1 m\u00B2 column. First-order group delay scales inversely with frequency squared: "
                        + "I_f = 40.308 \u00B7 STEC / f\u00B2 (~0.162 m/TECU at L1/E1, ~0.267 m/TECU at L2, ~0.291 m/TECU at L5/E5a). "
                        + "Dual-frequency Ionosphere-Free (IF) combinations cancel ~99.9% of 1st-order delay; single-frequency receivers rely on Klobuchar, NeQuick-G, SBAS, or IONEX maps.");

        addCard(cardsStack,
                "2. Slant TEC & IPP Mapping",
                "Global TEC maps provide Vertical TEC (VTEC) at a thin shell height H_ion (typically 450 km). A GNSS ray at elevation el pierces that shell at an Ionospheric Pierce Point (IPP) "
                        + "with obliquity mapping factor M(el) = 1 / cos(z') = 1 / sqrt(1 - (R_E \u00B7 cos(el) / (R_E + H_ion))\u00B2). "
                        + "M(90\u00B0) = 1.00, while M(10\u00B0) \u2248 2.86 \u2014 low-elevation satellites suffer nearly 3\u00D7 more range delay.");

        addCard(cardsStack,
                "3. ROTI & Scintillation",
                "Rate of TEC Index (ROTI) is the 5-minute standard deviation of dual-frequency carrier-phase Rate of TEC (ROT = \u0394STEC / \u0394t in TECU/min). "
                        + "Elevated ROTI reveals small-scale plasma irregularities causing rapid phase/amplitude scintillation and cycle slips. "
                        + "Thresholds: < 0.25 Quiet | 0.25\u20130.50 Moderate | 0.50\u20131.00 Strong | \u2265 1.00 Severe TECU/min. IGS polar ROTI maps use geomagnetic (MLAT, MLT) centered on the auroral oval.");

        addCard(cardsStack,
                "4. Geomagnetic Storms: Kp, Dst & \u0394TEC",
                "Planetary Kp (0\u20139) drives NOAA storm scales (G1 at Kp 5, G4 at Kp 8, G5 at Kp 9). Kyoto Dst tracks ring-current depression in nT (extreme storms reach -200 nT or deeper), "
                        + "while F10.7 solar flux (sfu) tracks solar EUV ionization baseline. \u0394TEC highlights storm-time positive/negative phases relative to a quiet baseline "
                        + "(30-day rolling median for NOAA GloTEC vs. diurnal zonal median for IONEX).");

        addCard(cardsStack,
                "5. Differential Code Biases (DCBs)",
                "Satellite and receiver RF front-ends introduce inter-frequency hardware group-delay offsets (e.g., P1\u2013P2 in nanoseconds, where 1 ns \u2248 0.30 m or ~2.85 TECU on L1\u2013L2). "
                        + "IONEX headers publish calibrated P1\u2013P2 satellite DCBs so multi-frequency geometry-free TEC estimation and single-frequency timing remain unbiased.");

        JScrollPane scroll = new JScrollPane(cardsStack);
        scroll.getVerticalScrollBar().setUnitIncrement(14);
        scroll.setPreferredSize(new Dimension(380, 280));
        add(scroll, BorderLayout.CENTER);
    }

    public JButton getLoadQuietScenarioButton() {
        return loadQuietScenarioButton;
    }

    public JButton getLoadStormScenarioButton() {
        return loadStormScenarioButton;
    }

    private static void addCard(JPanel parent, String title, String body) {
        JPanel card = new JPanel(new BorderLayout(2, 4));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor()),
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

    private static Color borderColor() {
        Color c = UIManager.getColor("Component.borderColor");
        return c != null ? c : new Color(128, 128, 128, 90);
    }
}

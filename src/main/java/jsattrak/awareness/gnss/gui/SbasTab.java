package jsattrak.awareness.gnss.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TimeZone;
import java.util.function.BiConsumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.sbas.SbasProvenance;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelSolution;
import jsattrak.awareness.gnss.sbas.analysis.SbasSatelliteVarianceEntry;
import jsattrak.awareness.gnss.sbas.io.NmeaIntegrityLog;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;

/**
 * 6th {@code SBAS} tab inside {@code LiveAwarenessInternalFrame} uniting 5-system GEO constellation
 * tracking, EGNOS/WAAS operator service notices, RTCA DO-229 {@code HPL}/{@code VPL} timeline &amp;
 * integrity gauges, EMS/NMEA import, decoded {@code MT 0..27} / IGP inspection, always-visible
 * Active Sources provenance, training scenario banner, and educational cards.
 */
public class SbasTab extends JPanel {

    private static final DateTimeFormatter UTC_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter NOTICE_DETAIL_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US);
    private static final String ALL_SYSTEMS_LABEL = "All Systems";
    private static final String NO_TRAINING_LABEL = "None (Live / Local)";

    private static final Color PASS_GREEN = new Color(0x3F, 0xBF, 0x6A);
    private static final Color WARN_AMBER = new Color(0xFA, 0x8C, 0x16);
    private static final Color FAIL_RED = new Color(0xE5, 0x48, 0x4D);

    private final GnssSbasService service;
    private final GnssGeometryService geometryService;
    private final BiConsumer<Double, Double> onCenterMaps;

    // Row 1 controls
    private final JComboBox<Object> systemCombo;
    private final JComboBox<SbasAlertLimitProfile> profileCombo;
    private final JComboBox<SbasIntegrityMode> modeCombo;
    private final JCheckBox showOnMapsCheckBox;
    private final JCheckBox showFootprintsCheckBox;
    private final JCheckBox showRimsCheckBox;
    private final JCheckBox showIgpGridCheckBox;
    private final JSlider opacitySlider;
    private final JLabel opacityValueLabel;

    // Row 2 controls
    private final JButton loadEmsButton;
    private final JButton loadNmeaButton;
    private final JComboBox<Object> trainingCombo;
    private final JSpinner elevMaskSpinner;
    private final JCheckBox illustrativeSkyCheckBox;

    // Row 3 banners & provenance
    private final JPanel trainingBannerPanel;
    private final JLabel trainingBannerLabel;
    private final JButton exitTrainingButton;
    private final JLabel coexistenceNoteLabel;
    private final JLabel provenanceStripLabel;

    // Row 4 KPI badges (6 cards)
    private final JLabel systemKpiLabel;
    private final JLabel hplKpiLabel;
    private final JLabel vplKpiLabel;
    private final JLabel profileStatusKpiLabel;
    private final JLabel correctionsKpiLabel;
    private final JLabel observerKpiLabel;

    // Center sub-tabs
    private final JTabbedPane subTabbedPane;

    // Sub-tab 0: Systems & Notices
    private final GeoTableModel geoTableModel = new GeoTableModel();
    private final JTable geoTable;
    private final JLabel geoSummaryLabel;
    private final JButton centerMapButton;
    private final JCheckBox showAllNoticesCheckBox;
    private final NoticesTableModel noticesTableModel = new NoticesTableModel();
    private final JTable noticesTable;
    private final JTextArea noticeDetailArea;

    // Sub-tab 1: Protection Levels (HPL / VPL)
    private final SbasProtectionTimelinePanel timelinePanel;
    private final SbasIntegrityGaugePanel gaugePanel;
    private final JLabel svSummaryLabel;
    private final SvVarianceTableModel svVarianceTableModel = new SvVarianceTableModel();
    private final JTable svVarianceTable;

    // Sub-tab 2: Corrections, IGPs & Learn
    private final SbasCorrectionsIgpPanel correctionsIgpPanel;
    private final SbasLearnPanel learnPanel;

    private final SbasListener sbasListener;
    private final GnssGeometryListener geometryListener;

    private TimeZone displayTz = TimeZone.getTimeZone("UTC");
    private boolean updatingControls;
    private int refreshCount;
    private volatile boolean disposed;

    public SbasTab(GnssSbasService service, GnssGeometryService geometryService) {
        this(service, geometryService, null);
    }

    public SbasTab(
            GnssSbasService service,
            GnssGeometryService geometryService,
            BiConsumer<Double, Double> onCenterMaps) {
        super(new BorderLayout(6, 6));
        this.service = Objects.requireNonNull(service, "service");
        this.geometryService = geometryService != null ? geometryService : service.getGeometryService();
        this.onCenterMaps = onCenterMaps;
        setBorder(new EmptyBorder(6, 6, 6, 6));

        JPanel topStack = new JPanel();
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.setOpaque(false);

        // ---- Row 1: System, Alert Profile, Mode, Map Overlay Gates & Opacity ----
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row1.setOpaque(false);
        row1.setAlignmentX(Component.LEFT_ALIGNMENT);

        row1.add(new JLabel("System:"));
        systemCombo = new JComboBox<>();
        for (SbasSystem sys : SbasSystem.values()) {
            systemCombo.addItem(sys);
        }
        systemCombo.addItem(ALL_SYSTEMS_LABEL);
        systemCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof SbasSystem sys) {
                    setText(sys.displayName() + " (" + sys.region() + ")");
                }
                return this;
            }
        });
        row1.add(systemCombo);

        row1.add(new JLabel("Profile:"));
        profileCombo = new JComboBox<>(SbasAlertLimitProfile.values());
        profileCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof SbasAlertLimitProfile p) {
                    setText(p.displayName());
                }
                return this;
            }
        });
        row1.add(profileCombo);

        row1.add(new JLabel("Mode:"));
        modeCombo = new JComboBox<>(SbasIntegrityMode.values());
        modeCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof SbasIntegrityMode m) {
                    setText(m.displayName());
                }
                return this;
            }
        });
        row1.add(modeCombo);

        showOnMapsCheckBox = new JCheckBox("Show on maps", service.isMapOverlayEnabled());
        showOnMapsCheckBox.setToolTipText("Master switch for SBAS footprints, GEOs, RIMS/WRS, and availability grid on maps");
        row1.add(showOnMapsCheckBox);

        showFootprintsCheckBox = new JCheckBox("Footprints", service.isShowCoverageFootprints());
        showFootprintsCheckBox.setToolTipText("Show SBAS regional coverage footprints on maps");
        row1.add(showFootprintsCheckBox);

        showRimsCheckBox = new JCheckBox("RIMS/WRS", service.isShowRimsStations());
        showRimsCheckBox.setToolTipText("Show SBAS ground reference monitoring stations on maps");
        row1.add(showRimsCheckBox);

        showIgpGridCheckBox = new JCheckBox("IGPs", service.isShowIgpGrid());
        showIgpGridCheckBox.setToolTipText("Show active DO-229 Ionospheric Grid Points (MT 18/26) on maps");
        row1.add(showIgpGridCheckBox);

        row1.add(new JLabel("Opacity:"));
        int initOpacity = (int) Math.round(service.getOverlayOpacity() * 100.0);
        opacitySlider = new JSlider(10, 90, Math.max(10, Math.min(90, initOpacity)));
        opacitySlider.setPreferredSize(new Dimension(80, 22));
        row1.add(opacitySlider);
        opacityValueLabel = new JLabel(opacitySlider.getValue() + "%");
        row1.add(opacityValueLabel);

        topStack.add(row1);

        // ---- Row 2: EMS / NMEA Import, Training Scenarios, Elev Mask, Illustrative Sky ----
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row2.setOpaque(false);
        row2.setAlignmentX(Component.LEFT_ALIGNMENT);

        loadEmsButton = new JButton("Load EMS...");
        loadEmsButton.setToolTipText("Import RTCA DO-229 / EGNOS EMS broadcast file (.ems / .txt / .gz)");
        row2.add(loadEmsButton);

        loadNmeaButton = new JButton("Load NMEA...");
        loadNmeaButton.setToolTipText("Import NMEA-0183 GNSS receiver log (GGA/GSA/GST/GBS)");
        row2.add(loadNmeaButton);

        row2.add(new JLabel("Training:"));
        trainingCombo = new JComboBox<>();
        trainingCombo.addItem(NO_TRAINING_LABEL);
        for (SbasTrainingScenarios.ScenarioId id : SbasTrainingScenarios.ScenarioId.values()) {
            trainingCombo.addItem(id);
        }
        trainingCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof SbasTrainingScenarios.ScenarioId id) {
                    setText(id.displayName());
                }
                return this;
            }
        });
        row2.add(trainingCombo);

        row2.add(new JLabel("Elev Mask:"));
        elevMaskSpinner = new JSpinner(new SpinnerNumberModel(service.getElevationMaskDeg(), 0.0, 45.0, 1.0));
        elevMaskSpinner.setPreferredSize(new Dimension(58, 24));
        row2.add(elevMaskSpinner);

        illustrativeSkyCheckBox = new JCheckBox("Illustrative Sky", service.isUseIllustrativeSky());
        illustrativeSkyCheckBox.setToolTipText(
                "Opt-in fallback when Layer 2 has no GNSS orbits: evaluate protection levels using representative GPS geometry");
        row2.add(illustrativeSkyCheckBox);

        topStack.add(row2);

        // ---- Row 3: Training Banner, Coexistence Note, Active Sources Provenance Strip ----
        trainingBannerPanel = new JPanel(new BorderLayout(8, 0));
        trainingBannerPanel.setOpaque(true);
        trainingBannerPanel.setBackground(new Color(0xB4, 0x53, 0x09));
        trainingBannerPanel.setBorder(new EmptyBorder(3, 6, 3, 6));
        trainingBannerPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        trainingBannerPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));

        trainingBannerLabel = new JLabel(
                "TRAINING SCENARIO \u2014 Synthetic offline SBAS dataset active (not live operator data)");
        trainingBannerLabel.setForeground(Color.WHITE);
        trainingBannerLabel.setFont(trainingBannerLabel.getFont().deriveFont(Font.BOLD, 11.5f));

        exitTrainingButton = new JButton("Exit Training");
        exitTrainingButton.setMargin(new java.awt.Insets(1, 8, 1, 8));
        exitTrainingButton.setToolTipText("Return to live/local SBAS integrity mode");

        trainingBannerPanel.add(trainingBannerLabel, BorderLayout.CENTER);
        trainingBannerPanel.add(exitTrainingButton, BorderLayout.EAST);
        trainingBannerPanel.setVisible(false);
        topStack.add(trainingBannerPanel);

        coexistenceNoteLabel = new JLabel(
                "Note: Layer 2 DOP Heatmap is also enabled on maps \u2014 toggle one overlay off for clearer viewing.");
        coexistenceNoteLabel.setFont(coexistenceNoteLabel.getFont().deriveFont(Font.ITALIC, 10.5f));
        coexistenceNoteLabel.setForeground(WARN_AMBER);
        coexistenceNoteLabel.setBorder(new EmptyBorder(1, 6, 1, 6));
        coexistenceNoteLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        coexistenceNoteLabel.setVisible(false);
        topStack.add(coexistenceNoteLabel);

        JPanel provenanceBar = new JPanel(new BorderLayout(4, 0));
        provenanceBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor()),
                new EmptyBorder(3, 4, 3, 4)));
        provenanceBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        provenanceStripLabel = new JLabel("Sources: Offline");
        provenanceStripLabel.setFont(provenanceStripLabel.getFont().deriveFont(10.5f));
        provenanceStripLabel.setForeground(mutedForeground());
        provenanceBar.add(provenanceStripLabel, BorderLayout.CENTER);
        topStack.add(provenanceBar);

        // ---- Row 4: 6 KPI Badges ----
        JPanel kpiStrip = new JPanel(new GridLayout(1, 6, 6, 0));
        kpiStrip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 1, 0, borderColor()),
                new EmptyBorder(4, 2, 4, 2)));
        kpiStrip.setAlignmentX(Component.LEFT_ALIGNMENT);

        systemKpiLabel = createKpiCard(kpiStrip, "System / GEOs");
        hplKpiLabel = createKpiCard(kpiStrip, "HPL / HAL");
        vplKpiLabel = createKpiCard(kpiStrip, "VPL / VAL");
        profileStatusKpiLabel = createKpiCard(kpiStrip, "Alert Profile Status");
        correctionsKpiLabel = createKpiCard(kpiStrip, "Corrections / CRC");
        observerKpiLabel = createKpiCard(kpiStrip, "Observer / SVs");
        topStack.add(kpiStrip);

        add(topStack, BorderLayout.NORTH);

        // ---- Center: 3 Sub-Tabs ----
        subTabbedPane = new JTabbedPane();

        // Sub-tab 0: Systems & Notices
        JPanel geoPanel = new JPanel(new BorderLayout(4, 4));
        JPanel geoToolbar = new JPanel(new BorderLayout(6, 2));
        geoToolbar.setBorder(new EmptyBorder(2, 4, 2, 4));
        geoSummaryLabel = new JLabel("SBAS GEO Satellites");
        geoSummaryLabel.setFont(geoSummaryLabel.getFont().deriveFont(10.5f));
        geoSummaryLabel.setForeground(mutedForeground());

        centerMapButton = new JButton("Center Map");
        centerMapButton.setEnabled(false);
        centerMapButton.setToolTipText("Center 2D/Polar maps on the selected SBAS GEO sub-satellite longitude");
        geoToolbar.add(geoSummaryLabel, BorderLayout.CENTER);
        geoToolbar.add(centerMapButton, BorderLayout.EAST);

        geoTable = new JTable(geoTableModel);
        geoTable.setRowHeight(20);
        geoTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        TableRowSorter<GeoTableModel> geoSorter = new TableRowSorter<>(geoTableModel);
        installIntComparators(geoSorter, 0);
        installDoubleComparators(geoSorter, 4, 5, 6);
        geoTable.setRowSorter(geoSorter);
        geoTable.getColumnModel().getColumn(4).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        geoTable.getColumnModel().getColumn(5).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        geoTable.getColumnModel().getColumn(6).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        geoTable.getColumnModel().getColumn(8).setCellRenderer(new GeoStatusRenderer());
        geoTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateCenterMapButtonState();
            }
        });

        geoPanel.add(geoToolbar, BorderLayout.NORTH);
        geoPanel.add(new JScrollPane(geoTable), BorderLayout.CENTER);

        JPanel noticesPanel = new JPanel(new BorderLayout(4, 4));
        JPanel noticesHeader = new JPanel(new BorderLayout(6, 2));
        noticesHeader.setBorder(new EmptyBorder(2, 4, 2, 4));
        JLabel noticesTitle = new JLabel("EGNOS / WAAS Service Notices");
        noticesTitle.setFont(noticesTitle.getFont().deriveFont(Font.BOLD, 11f));
        showAllNoticesCheckBox = new JCheckBox("Show all systems", false);
        showAllNoticesCheckBox.setFont(showAllNoticesCheckBox.getFont().deriveFont(10.5f));
        noticesHeader.add(noticesTitle, BorderLayout.CENTER);
        noticesHeader.add(showAllNoticesCheckBox, BorderLayout.EAST);

        noticesTable = new JTable(noticesTableModel);
        noticesTable.setRowHeight(20);
        noticesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        noticesTable.getColumnModel().getColumn(2).setCellRenderer(new NoticeSeverityRenderer());
        noticesTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateSelectedNoticeDetail();
            }
        });

        noticeDetailArea = new JTextArea(5, 32);
        noticeDetailArea.setEditable(false);
        noticeDetailArea.setLineWrap(true);
        noticeDetailArea.setWrapStyleWord(true);
        noticeDetailArea.setBorder(new EmptyBorder(4, 6, 4, 6));

        JSplitPane noticeVerticalSplit = new JSplitPane(
                JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(noticesTable),
                new JScrollPane(noticeDetailArea));
        noticeVerticalSplit.setResizeWeight(0.55);
        noticeVerticalSplit.setContinuousLayout(true);

        noticesPanel.add(noticesHeader, BorderLayout.NORTH);
        noticesPanel.add(noticeVerticalSplit, BorderLayout.CENTER);

        JSplitPane systemsNoticesSplit = new JSplitPane(
                JSplitPane.HORIZONTAL_SPLIT, geoPanel, noticesPanel);
        systemsNoticesSplit.setResizeWeight(0.55);
        systemsNoticesSplit.setContinuousLayout(true);
        subTabbedPane.addTab("Systems & Notices", systemsNoticesSplit);

        // Sub-tab 1: Protection Levels (HPL / VPL)
        timelinePanel = new SbasProtectionTimelinePanel();
        gaugePanel = new SbasIntegrityGaugePanel();
        JSplitPane plTopSplit = new JSplitPane(
                JSplitPane.HORIZONTAL_SPLIT, timelinePanel, gaugePanel);
        plTopSplit.setResizeWeight(0.58);
        plTopSplit.setContinuousLayout(true);

        JPanel svBottomPanel = new JPanel(new BorderLayout(4, 4));
        svSummaryLabel = new JLabel("Per-Satellite DO-229 Error Variance Budget");
        svSummaryLabel.setFont(svSummaryLabel.getFont().deriveFont(10.5f));
        svSummaryLabel.setForeground(mutedForeground());
        svSummaryLabel.setBorder(new EmptyBorder(2, 4, 2, 4));

        svVarianceTable = new JTable(svVarianceTableModel);
        svVarianceTable.setRowHeight(20);
        svVarianceTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        TableRowSorter<SvVarianceTableModel> svSorter = new TableRowSorter<>(svVarianceTableModel);
        installDoubleComparators(svSorter, 2, 3, 4, 5, 8, 9, 10, 11, 12);
        installIntComparators(svSorter, 6, 7);
        svVarianceTable.setRowSorter(svSorter);
        svVarianceTable.getColumnModel().getColumn(2).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        svVarianceTable.getColumnModel().getColumn(3).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        svVarianceTable.getColumnModel().getColumn(4).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        svVarianceTable.getColumnModel().getColumn(5).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        svVarianceTable.getColumnModel().getColumn(6).setCellRenderer(new IntDashRenderer());
        svVarianceTable.getColumnModel().getColumn(7).setCellRenderer(new IntDashRenderer());
        svVarianceTable.getColumnModel().getColumn(8).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        svVarianceTable.getColumnModel().getColumn(9).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        svVarianceTable.getColumnModel().getColumn(10).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        svVarianceTable.getColumnModel().getColumn(11).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        svVarianceTable.getColumnModel().getColumn(12).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        svVarianceTable.getColumnModel().getColumn(13).setCellRenderer(new UsedBooleanRenderer());

        svBottomPanel.add(svSummaryLabel, BorderLayout.NORTH);
        svBottomPanel.add(new JScrollPane(svVarianceTable), BorderLayout.CENTER);

        JSplitPane plSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, plTopSplit, svBottomPanel);
        plSplit.setResizeWeight(0.56);
        plSplit.setContinuousLayout(true);
        subTabbedPane.addTab("Protection Levels (HPL / VPL)", plSplit);

        // Sub-tab 2: Corrections, IGPs & Learn
        correctionsIgpPanel = new SbasCorrectionsIgpPanel();
        learnPanel = new SbasLearnPanel(service::activateTrainingScenario);
        JSplitPane corrLearnSplit = new JSplitPane(
                JSplitPane.HORIZONTAL_SPLIT, correctionsIgpPanel, learnPanel);
        corrLearnSplit.setResizeWeight(0.58);
        corrLearnSplit.setContinuousLayout(true);
        subTabbedPane.addTab("Corrections, IGPs & Learn", corrLearnSplit);

        add(subTabbedPane, BorderLayout.CENTER);

        wireInteractions();

        this.sbasListener = new SbasListener() {
            @Override
            public void onSbasDataChanged() {
                runOnEdt(SbasTab.this::refreshFromService);
            }

            @Override
            public void onMapOverlayStateChanged(boolean enabled) {
                runOnEdt(SbasTab.this::refreshFromService);
            }

            @Override
            public void onSbasStatusMessage(String message, boolean isWarning) {
                runOnEdt(SbasTab.this::refreshFromService);
            }
        };
        this.service.addListener(this.sbasListener);

        if (this.geometryService != null) {
            this.geometryListener = new GnssGeometryListener() {
                @Override
                public void onGeometryDataChanged() {
                    runOnEdt(SbasTab.this::updateCoexistenceNote);
                }

                @Override
                public void onObserverChanged(GnssObserverPosition observer) {
                    runOnEdt(SbasTab.this::refreshFromService);
                }
            };
            this.geometryService.addListener(this.geometryListener);
        } else {
            this.geometryListener = null;
        }

        refreshFromService();
    }

    public void updateSimulationClock(long simEpochMillis, boolean realTimeMode, TimeZone displayTz) {
        boolean tzChanged = displayTz != null && !Objects.equals(this.displayTz, displayTz);
        if (displayTz != null) {
            this.displayTz = displayTz;
        }
        int countBefore = this.refreshCount;
        service.updateSimEpochMillis(simEpochMillis, realTimeMode);
        if (tzChanged && this.refreshCount == countBefore) {
            refreshFromService();
        }
    }

    public String getProvenanceSummaryText() {
        return provenanceStripLabel.getText();
    }

    public void dispose() {
        this.disposed = true;
        this.service.removeListener(this.sbasListener);
        if (this.geometryService != null && this.geometryListener != null) {
            this.geometryService.removeListener(this.geometryListener);
        }
    }

    // ---- Test & Frame Accessors ----

    public JComboBox<Object> getSystemCombo() {
        return systemCombo;
    }

    public JComboBox<SbasAlertLimitProfile> getProfileCombo() {
        return profileCombo;
    }

    public JComboBox<SbasIntegrityMode> getModeCombo() {
        return modeCombo;
    }

    public JCheckBox getShowOnMapsCheckBox() {
        return showOnMapsCheckBox;
    }

    public JCheckBox getShowFootprintsCheckBox() {
        return showFootprintsCheckBox;
    }

    public JCheckBox getShowRimsCheckBox() {
        return showRimsCheckBox;
    }

    public JCheckBox getShowIgpGridCheckBox() {
        return showIgpGridCheckBox;
    }

    public JSlider getOpacitySlider() {
        return opacitySlider;
    }

    public JButton getLoadEmsButton() {
        return loadEmsButton;
    }

    public JButton getLoadNmeaButton() {
        return loadNmeaButton;
    }

    public JComboBox<Object> getTrainingCombo() {
        return trainingCombo;
    }

    public JSpinner getElevMaskSpinner() {
        return elevMaskSpinner;
    }

    public JCheckBox getIllustrativeSkyCheckBox() {
        return illustrativeSkyCheckBox;
    }

    public JPanel getTrainingBannerPanel() {
        return trainingBannerPanel;
    }

    public JLabel getTrainingBannerLabel() {
        return trainingBannerLabel;
    }

    public JButton getExitTrainingButton() {
        return exitTrainingButton;
    }

    public JLabel getCoexistenceNoteLabel() {
        return coexistenceNoteLabel;
    }

    public JLabel getProvenanceStripLabel() {
        return provenanceStripLabel;
    }

    public JLabel getSystemKpiLabel() {
        return systemKpiLabel;
    }

    public JLabel getHplKpiLabel() {
        return hplKpiLabel;
    }

    public JLabel getVplKpiLabel() {
        return vplKpiLabel;
    }

    public JLabel getProfileStatusKpiLabel() {
        return profileStatusKpiLabel;
    }

    public JLabel getCorrectionsKpiLabel() {
        return correctionsKpiLabel;
    }

    public JLabel getObserverKpiLabel() {
        return observerKpiLabel;
    }

    public JTabbedPane getSubTabbedPane() {
        return subTabbedPane;
    }

    public JTable getGeoTable() {
        return geoTable;
    }

    public JTable getNoticesTable() {
        return noticesTable;
    }

    public JTextArea getNoticeDetailArea() {
        return noticeDetailArea;
    }

    public SbasProtectionTimelinePanel getTimelinePanel() {
        return timelinePanel;
    }

    public SbasIntegrityGaugePanel getGaugePanel() {
        return gaugePanel;
    }

    public JTable getSvVarianceTable() {
        return svVarianceTable;
    }

    public SbasCorrectionsIgpPanel getCorrectionsIgpPanel() {
        return correctionsIgpPanel;
    }

    public SbasLearnPanel getLearnPanel() {
        return learnPanel;
    }

    // ---- Control Wiring ----

    private void wireInteractions() {
        systemCombo.addActionListener(e -> {
            if (updatingControls) {
                return;
            }
            Object sel = systemCombo.getSelectedItem();
            if (sel instanceof SbasSystem sys) {
                service.setSelectedSystem(sys);
            } else {
                service.setSelectedSystem(null);
            }
        });

        profileCombo.addActionListener(e -> {
            if (!updatingControls && profileCombo.getSelectedItem() instanceof SbasAlertLimitProfile prof) {
                service.setAlertLimitProfile(prof);
            }
        });

        modeCombo.addActionListener(e -> {
            if (!updatingControls && modeCombo.getSelectedItem() instanceof SbasIntegrityMode mode) {
                service.setIntegrityMode(mode);
            }
        });

        showOnMapsCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setMapOverlayEnabled(showOnMapsCheckBox.isSelected());
                updateCoexistenceNote();
            }
        });

        showFootprintsCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setShowCoverageFootprints(showFootprintsCheckBox.isSelected());
            }
        });

        showRimsCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setShowRimsStations(showRimsCheckBox.isSelected());
            }
        });

        showIgpGridCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setShowIgpGrid(showIgpGridCheckBox.isSelected());
            }
        });

        opacitySlider.addChangeListener(e -> {
            opacityValueLabel.setText(opacitySlider.getValue() + "%");
            if (!updatingControls && !opacitySlider.getValueIsAdjusting()) {
                service.setOverlayOpacity(opacitySlider.getValue() / 100.0);
            }
        });

        loadEmsButton.addActionListener(e -> chooseAndLoadEmsFile());
        loadNmeaButton.addActionListener(e -> chooseAndLoadNmeaFile());

        trainingCombo.addActionListener(e -> {
            if (updatingControls) {
                return;
            }
            Object sel = trainingCombo.getSelectedItem();
            if (sel instanceof SbasTrainingScenarios.ScenarioId id) {
                service.activateTrainingScenario(id);
            } else {
                service.clearTrainingScenario();
            }
        });

        exitTrainingButton.addActionListener(e -> service.clearTrainingScenario());

        elevMaskSpinner.addChangeListener(e -> {
            if (!updatingControls && elevMaskSpinner.getValue() instanceof Number n) {
                service.setElevationMaskDeg(n.doubleValue());
            }
        });

        illustrativeSkyCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setUseIllustrativeSky(illustrativeSkyCheckBox.isSelected());
            }
        });

        showAllNoticesCheckBox.addActionListener(e -> updateSystemsAndNoticesSubTab());

        centerMapButton.addActionListener(e -> {
            if (onCenterMaps == null) {
                return;
            }
            int viewRow = geoTable.getSelectedRow();
            if (viewRow >= 0) {
                int modelRow = geoTable.convertRowIndexToModel(viewRow);
                SbasGeoSatellite geo = geoTableModel.getAt(modelRow);
                if (geo != null && Double.isFinite(geo.geodeticLatDeg()) && Double.isFinite(geo.geodeticLonDeg())) {
                    onCenterMaps.accept(geo.geodeticLatDeg(), geo.geodeticLonDeg());
                }
            }
        });
    }

    private void chooseAndLoadEmsFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select RTCA DO-229 / EGNOS EMS Broadcast File");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "EMS Broadcast Files (*.ems, *.txt, *.gz)", "ems", "txt", "gz"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            if (selected != null) {
                service.loadEmsFileAsync(selected.toPath());
            }
        }
    }

    private void chooseAndLoadNmeaFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select NMEA-0183 Receiver Integrity Log (GGA/GSA/GST/GBS)");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "NMEA Logs (*.nmea, *.txt, *.log)", "nmea", "txt", "log"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            if (selected != null) {
                service.loadNmeaLogFileAsync(selected.toPath());
            }
        }
    }

    // ---- Service State Sync ----

    private void refreshFromService() {
        if (disposed) {
            return;
        }
        refreshCount++;
        updatingControls = true;
        try {
            SbasSystem sys = service.getSelectedSystem();
            systemCombo.setSelectedItem(sys != null ? sys : ALL_SYSTEMS_LABEL);
            profileCombo.setSelectedItem(service.getAlertLimitProfile());
            modeCombo.setSelectedItem(service.getIntegrityMode());
            showOnMapsCheckBox.setSelected(service.isMapOverlayEnabled());
            showFootprintsCheckBox.setSelected(service.isShowCoverageFootprints());
            showRimsCheckBox.setSelected(service.isShowRimsStations());
            showIgpGridCheckBox.setSelected(service.isShowIgpGrid());
            int opPct = (int) Math.round(service.getOverlayOpacity() * 100.0);
            opacitySlider.setValue(Math.max(10, Math.min(90, opPct)));
            opacityValueLabel.setText(opacitySlider.getValue() + "%");

            SbasTrainingScenarios.ScenarioId trainId = service.getActiveTrainingScenarioId();
            trainingCombo.setSelectedItem(trainId != null ? trainId : NO_TRAINING_LABEL);
            elevMaskSpinner.setValue(service.getElevationMaskDeg());
            illustrativeSkyCheckBox.setSelected(service.isUseIllustrativeSky());
        } finally {
            updatingControls = false;
        }

        updateBannersAndProvenance();
        updateKpiStrip();
        updateSystemsAndNoticesSubTab();
        updateProtectionLevelsSubTab();
        updateCorrectionsSubTab();
    }

    private void updateBannersAndProvenance() {
        SbasProvenance prov = service.getCurrentProvenance();
        boolean training = prov.trainingScenario();
        if (training) {
            SbasTrainingScenarios.TrainingScenarioBundle bundle = service.getActiveTrainingBundle();
            String title = bundle != null && !bundle.title().isBlank() ? bundle.title() : "Training Scenario";
            trainingBannerLabel.setText(
                    "TRAINING SCENARIO \u2014 " + title + " (synthetic offline SBAS data, not live operator feed)");
        }
        trainingBannerPanel.setVisible(training);

        updateCoexistenceNote();

        provenanceStripLabel.setText("Sources: " + prov.compactSummary());
        provenanceStripLabel.setToolTipText(buildProvenanceTooltipHtml(prov));
    }

    private void updateCoexistenceNote() {
        boolean both = service.isMapOverlayEnabled()
                && geometryService != null
                && geometryService.isMapOverlayEnabled();
        coexistenceNoteLabel.setVisible(both);
    }

    private String buildProvenanceTooltipHtml(SbasProvenance prov) {
        String epochStr = prov.activeEpochMillis() > 0L
                ? UTC_FMT.format(Instant.ofEpochMilli(prov.activeEpochMillis()))
                : "N/A";
        return String.format(Locale.US,
                "<html><b>Active Layer-5 SBAS Provenance</b><br>"
                        + "<b>Integrity Engine:</b> %s<br>"
                        + "<b>GEO Orbits:</b> %s<br>"
                        + "<b>Operator Status:</b> %s<br>"
                        + "<b>Corrections / Log:</b> %s<br>"
                        + "<b>CRC-24Q Frames:</b> %d valid / %d rejected<br>"
                        + "<b>Observer Sky:</b> %s<br>"
                        + "<b>Layer 4 Iono Coupling:</b> %s<br>"
                        + "<b>Active Epoch:</b> %s</html>",
                escapeHtml(prov.integrityEngineLabel()),
                escapeHtml(prov.geoOrbitSourceLabel()),
                escapeHtml(prov.operatorStatusSourceLabel()),
                escapeHtml(prov.correctionsSourceLabel()),
                prov.crcValidFrames(),
                prov.crcRejectedFrames(),
                escapeHtml(prov.observerSkySourceLabel()),
                escapeHtml(prov.ionosphereCouplingLabel()),
                escapeHtml(epochStr));
    }

    private void updateKpiStrip() {
        SbasSystem sys = service.getSelectedSystem();
        SbasAlertLimitProfile profile = service.getAlertLimitProfile();
        SbasProvenance prov = service.getCurrentProvenance();
        SbasProtectionLevelSolution sol = service.getCurrentProtectionSolution();
        List<SbasGeoSatellite> geos = service.getGeoSatellites(sys);

        int opCount = 0;
        int mt0Count = 0;
        for (SbasGeoSatellite g : geos) {
            if (g.mt0TestMode()) {
                mt0Count++;
            } else if (g.status().isUsable()) {
                opCount++;
            }
        }
        String sysName = sys != null ? sys.displayName() : "All";
        if (mt0Count > 0) {
            systemKpiLabel.setText(String.format(Locale.US, "%s (%d/%d op, %d MT 0)",
                    sysName, opCount, geos.size(), mt0Count));
            systemKpiLabel.setForeground(WARN_AMBER);
        } else {
            systemKpiLabel.setText(String.format(Locale.US, "%s (%d/%d op)",
                    sysName, opCount, geos.size()));
            systemKpiLabel.setForeground(opCount > 0 ? PASS_GREEN : FAIL_RED);
        }
        systemKpiLabel.setToolTipText("GEO Orbits: " + prov.geoOrbitSourceLabel());

        double hal = profile.halMeters();
        double val = profile.valMeters();

        if (sol != null && sol.available() && Double.isFinite(sol.hplMeters())) {
            hplKpiLabel.setText(String.format(Locale.US, "%.1f / %.1f m", sol.hplMeters(), hal));
            hplKpiLabel.setForeground(sol.hplMeters() <= hal ? PASS_GREEN : FAIL_RED);
        } else {
            hplKpiLabel.setText(String.format(Locale.US, "UNAVAILABLE / %.1f m", hal));
            hplKpiLabel.setForeground(FAIL_RED);
        }
        hplKpiLabel.setToolTipText(sol != null && !sol.unavailableReason().isBlank()
                ? sol.unavailableReason()
                : "Horizontal Protection Level vs " + profile.displayName() + " HAL");

        if (Double.isNaN(val)) {
            vplKpiLabel.setText("N/A (NPA)");
            vplKpiLabel.setForeground(mutedForeground());
        } else if (sol != null && sol.available() && Double.isFinite(sol.vplMeters())) {
            vplKpiLabel.setText(String.format(Locale.US, "%.1f / %.1f m", sol.vplMeters(), val));
            vplKpiLabel.setForeground(sol.vplMeters() <= val ? PASS_GREEN : FAIL_RED);
        } else {
            vplKpiLabel.setText(String.format(Locale.US, "UNAVAILABLE / %.1f m", val));
            vplKpiLabel.setForeground(FAIL_RED);
        }
        vplKpiLabel.setToolTipText(sol != null && !sol.unavailableReason().isBlank()
                ? sol.unavailableReason()
                : "Vertical Protection Level vs " + profile.displayName() + " VAL");

        boolean profilePass = sol != null && sol.isProfileSatisfied(profile);
        String profileLabel = profile == SbasAlertLimitProfile.NPA ? "NPA" : profile.displayName();
        profileStatusKpiLabel.setText(profileLabel + ": " + (profilePass ? "AVAILABLE" : "UNAVAILABLE"));
        profileStatusKpiLabel.setForeground(profilePass ? PASS_GREEN : FAIL_RED);
        profileStatusKpiLabel.setToolTipText(profile.displayName() + " integrity availability");

        SbasIntegrityMode mode = service.getIntegrityMode();
        if (mode == SbasIntegrityMode.NMEA_RECEIVER) {
            NmeaIntegrityLog nmea = service.getActiveNmeaLog();
            if (nmea != null) {
                correctionsKpiLabel.setText(String.format(Locale.US, "NMEA Q=%d (%d SVs)",
                        nmea.fixQuality(), nmea.numSatellitesUsed()));
                correctionsKpiLabel.setForeground(nmea.isSbasFixActive() ? PASS_GREEN : WARN_AMBER);
            } else {
                correctionsKpiLabel.setText("No NMEA loaded");
                correctionsKpiLabel.setForeground(mutedForeground());
            }
        } else if (prov.crcValidFrames() > 0 || prov.crcRejectedFrames() > 0) {
            correctionsKpiLabel.setText(String.format(Locale.US, "CRC %d ok (%d rej)",
                    prov.crcValidFrames(), prov.crcRejectedFrames()));
            correctionsKpiLabel.setForeground(prov.crcRejectedFrames() > 0 ? WARN_AMBER : PASS_GREEN);
        } else if (mode == SbasIntegrityMode.EMS_DECODED) {
            correctionsKpiLabel.setText("No EMS loaded");
            correctionsKpiLabel.setForeground(WARN_AMBER);
        } else {
            correctionsKpiLabel.setText(prov.integrityEngineLabel());
            correctionsKpiLabel.setForeground(defaultForeground());
        }
        correctionsKpiLabel.setToolTipText("Corrections: " + prov.correctionsSourceLabel());

        GnssObserverPosition obs = service.getActiveObserver();
        String obsName = (obs != null && !obs.label().isBlank()) ? obs.label() : "Observer";
        int valid = sol != null ? sol.validSvCount() : 0;
        int total = sol != null ? sol.totalSvCount() : 0;
        observerKpiLabel.setText(String.format(Locale.US, "%s (%d/%d SVs)", obsName, valid, total));
        observerKpiLabel.setForeground(valid >= 4 ? defaultForeground() : WARN_AMBER);
        observerKpiLabel.setToolTipText(String.format(Locale.US, "Sky: %s | Coverage: %s | Iono: %s",
                prov.observerSkySourceLabel(),
                sol != null ? sol.coverageTier() : "--",
                prov.ionosphereCouplingLabel()));
    }

    private void updateSystemsAndNoticesSubTab() {
        SbasSystem sys = service.getSelectedSystem();
        List<SbasGeoSatellite> geos = service.getGeoSatellites(sys);
        geoTableModel.setRows(geos);

        int rimsCount = service.getRimsStations(sys).size();
        String tier = service.getCurrentProtectionSolution() != null
                ? service.getCurrentProtectionSolution().coverageTier() : "--";
        geoSummaryLabel.setText(String.format(Locale.US,
                "%s: %d GEOs \u2022 %d Ground RIMS/WRS \u2022 Observer Tier: %s",
                sys != null ? sys.displayName() : "All 5 Systems",
                geos.size(),
                rimsCount,
                tier));
        updateCenterMapButtonState();

        String prevNoticeId = null;
        int prevViewRow = noticesTable.getSelectedRow();
        if (prevViewRow >= 0) {
            int mr = noticesTable.convertRowIndexToModel(prevViewRow);
            SbasServiceNotice prev = noticesTableModel.getAt(mr);
            if (prev != null) {
                prevNoticeId = prev.noticeId();
            }
        }

        List<SbasServiceNotice> notices = showAllNoticesCheckBox.isSelected()
                ? service.getActiveNotices()
                : service.getActiveNotices(sys);
        noticesTableModel.setRows(notices, displayTz);

        if (!notices.isEmpty()) {
            int rowToSelect = 0;
            if (prevNoticeId != null) {
                for (int i = 0; i < notices.size(); i++) {
                    if (prevNoticeId.equals(notices.get(i).noticeId())) {
                        rowToSelect = i;
                        break;
                    }
                }
            }
            int viewIdx = noticesTable.convertRowIndexToView(rowToSelect);
            if (viewIdx >= 0) {
                noticesTable.setRowSelectionInterval(viewIdx, viewIdx);
            }
        }
        updateSelectedNoticeDetail();
    }

    private void updateCenterMapButtonState() {
        boolean enabled = false;
        if (onCenterMaps != null) {
            int viewRow = geoTable.getSelectedRow();
            if (viewRow >= 0) {
                SbasGeoSatellite geo = geoTableModel.getAt(geoTable.convertRowIndexToModel(viewRow));
                enabled = geo != null && Double.isFinite(geo.geodeticLatDeg())
                        && Double.isFinite(geo.geodeticLonDeg());
            }
        }
        centerMapButton.setEnabled(enabled);
    }

    private void updateSelectedNoticeDetail() {
        int viewRow = noticesTable.getSelectedRow();
        if (viewRow < 0) {
            if (noticesTableModel.getRowCount() == 0) {
                noticeDetailArea.setText("No active operator notices for the selected SBAS view.");
            } else {
                noticeDetailArea.setText("Select a notice above to inspect full advisory details.");
            }
            return;
        }
        SbasServiceNotice n = noticesTableModel.getAt(noticesTable.convertRowIndexToModel(viewRow));
        if (n == null) {
            noticeDetailArea.setText("");
            return;
        }
        ZoneId zone = displayTz != null ? displayTz.toZoneId() : ZoneOffset.UTC;
        DateTimeFormatter fmt = NOTICE_DETAIL_FMT.withZone(zone);
        String tzId = "UTC".equalsIgnoreCase(displayTz.getID()) ? "UTC" : displayTz.getID();
        String pub = n.publishedEpochMillis() > 0L
                ? fmt.format(Instant.ofEpochMilli(n.publishedEpochMillis())) + " " + tzId : "--";
        String start = n.effectiveStartMillis() > 0L
                ? fmt.format(Instant.ofEpochMilli(n.effectiveStartMillis())) + " " + tzId : "--";
        String end = n.effectiveEndMillis() > 0L
                ? fmt.format(Instant.ofEpochMilli(n.effectiveEndMillis())) + " " + tzId : "Open";

        StringBuilder sb = new StringBuilder();
        sb.append(n.title()).append('\n');
        sb.append("ID: ").append(n.noticeId())
                .append("  |  System: ").append(n.system() != null ? n.system().displayName() : "--")
                .append("  |  Severity: ").append(n.severity()).append('\n');
        sb.append("Published: ").append(pub)
                .append("  |  Effective: ").append(start).append(" -> ").append(end).append("\n\n");
        sb.append(n.summary());
        if (!n.sourceUrl().isBlank()) {
            sb.append("\n\nSource: ").append(n.sourceUrl());
        }
        noticeDetailArea.setText(sb.toString());
        noticeDetailArea.setCaretPosition(0);
    }

    private void updateProtectionLevelsSubTab() {
        SbasProvenance prov = service.getCurrentProvenance();
        SbasAlertLimitProfile profile = service.getAlertLimitProfile();
        SbasProtectionLevelSolution sol = service.getCurrentProtectionSolution();

        timelinePanel.setData(
                service.get24hTimeline(),
                profile,
                service.getActiveEpochMillis(),
                displayTz,
                prov);
        gaugePanel.setData(sol, profile, prov);

        if (sol == null) {
            svSummaryLabel.setText("No protection level solution available");
            svSummaryLabel.setForeground(mutedForeground());
            svVarianceTableModel.setRows(List.of());
            return;
        }

        String stormTag = sol.stormCoupled() ? " | Layer 4 Storm Coupled" : "";
        if (sol.available()) {
            svSummaryLabel.setText(String.format(Locale.US,
                    "%s \u2022 %s (%s) \u2022 %d/%d SVs included \u2022 HPL %.2f m / VPL %.2f m%s",
                    sol.system() != null ? sol.system().displayName() : "SBAS",
                    sol.observer() != null ? sol.observer().label() : "Observer",
                    sol.coverageTier(),
                    sol.validSvCount(),
                    sol.totalSvCount(),
                    sol.hplMeters(),
                    sol.vplMeters(),
                    stormTag));
            svSummaryLabel.setForeground(sol.isAlertProfileSatisfied() ? defaultForeground() : FAIL_RED);
        } else {
            svSummaryLabel.setText(String.format(Locale.US,
                    "UNAVAILABLE: %s (%d/%d SVs)%s",
                    sol.unavailableReason(),
                    sol.validSvCount(),
                    sol.totalSvCount(),
                    stormTag));
            svSummaryLabel.setForeground(FAIL_RED);
        }
        svVarianceTableModel.setRows(sol.satelliteEntries());
    }

    private void updateCorrectionsSubTab() {
        correctionsIgpPanel.setData(
                service.getIntegrityMode(),
                service.getActiveCorrections(),
                service.getActiveCorrectionSnapshotsByPrn(),
                service.getActiveNmeaLog(),
                service.getCurrentProvenance());
    }

    private void runOnEdt(Runnable task) {
        if (disposed) {
            return;
        }
        Runnable guarded = () -> {
            if (!disposed) {
                task.run();
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            guarded.run();
        } else {
            SwingUtilities.invokeLater(guarded);
        }
    }

    // ---- Shared Package-Private Swing Helpers ----

    static void installDoubleComparators(TableRowSorter<?> sorter, int... cols) {
        Comparator<Double> cmp = Comparator.comparingDouble(
                d -> d != null && Double.isFinite(d) ? d : Double.NEGATIVE_INFINITY);
        for (int c : cols) {
            sorter.setComparator(c, cmp);
        }
    }

    static void installIntComparators(TableRowSorter<?> sorter, int... cols) {
        Comparator<Integer> cmp = Comparator.comparingInt(n -> n != null ? n : Integer.MIN_VALUE);
        for (int c : cols) {
            sorter.setComparator(c, cmp);
        }
    }

    static Color uiColor(String key, Color fallback) {
        Color c = UIManager.getColor(key);
        return c != null ? c : fallback;
    }

    static Color borderColor() {
        return uiColor("Component.borderColor", new Color(128, 128, 128, 90));
    }

    static Color defaultForeground() {
        return uiColor("Label.foreground", Color.DARK_GRAY);
    }

    static Color mutedForeground() {
        return uiColor("Label.disabledForeground", new Color(128, 128, 128));
    }

    static Color darkerOrLight(Color bg) {
        int luma = (bg.getRed() * 299 + bg.getGreen() * 587 + bg.getBlue() * 114) / 1000;
        if (luma < 128) {
            return new Color(
                    Math.max(0, bg.getRed() - 10),
                    Math.max(0, bg.getGreen() - 10),
                    Math.max(0, bg.getBlue() - 8));
        }
        return new Color(248, 250, 252);
    }

    private static JLabel createKpiCard(JPanel parent, String title) {
        JPanel card = new JPanel(new BorderLayout(0, 1));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor()),
                new EmptyBorder(3, 6, 3, 6)));
        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(titleLbl.getFont().deriveFont(10f));
        titleLbl.setForeground(mutedForeground());
        JLabel valLbl = new JLabel("--");
        valLbl.setFont(valLbl.getFont().deriveFont(Font.BOLD, 12f));
        card.add(titleLbl, BorderLayout.NORTH);
        card.add(valLbl, BorderLayout.CENTER);
        parent.add(card);
        return valLbl;
    }

    private static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    // ---- Renderers & Table Models ----

    static final class DoubleFormatRenderer extends DefaultTableCellRenderer {
        private final String pattern;

        DoubleFormatRenderer(String pattern) {
            this.pattern = pattern;
            setHorizontalAlignment(RIGHT);
        }

        @Override
        protected void setValue(Object value) {
            if (value instanceof Number n && Double.isFinite(n.doubleValue())) {
                setText(String.format(Locale.US, pattern, n.doubleValue()));
            } else {
                setText("\u2014");
            }
        }
    }

    static final class IntDashRenderer extends DefaultTableCellRenderer {
        IntDashRenderer() {
            setHorizontalAlignment(RIGHT);
        }

        @Override
        protected void setValue(Object value) {
            if (value instanceof Number n && n.intValue() >= 0) {
                setText(Integer.toString(n.intValue()));
            } else {
                setText("\u2014");
            }
        }
    }

    private static final class GeoStatusRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (!isSelected && value instanceof String s) {
                if (s.contains("MT 0") || s.contains("Do Not Use") || s.contains("Unhealthy")) {
                    setForeground(FAIL_RED);
                } else if (s.contains("Degraded")) {
                    setForeground(WARN_AMBER);
                } else if (s.contains("Operational")) {
                    setForeground(PASS_GREEN);
                } else {
                    setForeground(mutedForeground());
                }
            }
            return this;
        }
    }

    private static final class NoticeSeverityRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (!isSelected && value instanceof String s) {
                String upper = s.toUpperCase(Locale.US);
                if (upper.contains("OUTAGE") || upper.contains("UNAVAILABLE") || upper.contains("CRITICAL")) {
                    setForeground(FAIL_RED);
                } else if (upper.contains("WARN") || upper.contains("DEGRAD")) {
                    setForeground(WARN_AMBER);
                } else {
                    setForeground(defaultForeground());
                }
            }
            return this;
        }
    }

    private static final class UsedBooleanRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (!isSelected && value instanceof String s) {
                setForeground("Yes".equals(s) ? PASS_GREEN : FAIL_RED);
            }
            return this;
        }
    }

    private static final class GeoTableModel extends AbstractTableModel {
        private static final String[] COLS = {
                "PRN", "System", "Name", "NORAD", "Sub-Lon\u00B0", "Az\u00B0", "El\u00B0",
                "Vis", "Status", "Detail", "Orbit Source"
        };
        private List<SbasGeoSatellite> rows = List.of();

        void setRows(List<SbasGeoSatellite> next) {
            this.rows = next != null ? List.copyOf(next) : List.of();
            fireTableDataChanged();
        }

        SbasGeoSatellite getAt(int row) {
            return (row >= 0 && row < rows.size()) ? rows.get(row) : null;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLS.length;
        }

        @Override
        public String getColumnName(int col) {
            return COLS[col];
        }

        @Override
        public Class<?> getColumnClass(int col) {
            return switch (col) {
                case 0 -> Integer.class;
                case 4, 5, 6 -> Double.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            SbasGeoSatellite g = rows.get(row);
            String statusText = g.mt0TestMode()
                    ? "MT 0: Test / Do Not Use"
                    : (g.status() != null ? g.status().displayName() : SbasGeoStatus.UNKNOWN.displayName());
            return switch (col) {
                case 0 -> g.prn();
                case 1 -> g.system() != null ? g.system().displayName() : "\u2014";
                case 2 -> g.name();
                case 3 -> g.noradId();
                case 4 -> g.subSatelliteLonDeg();
                case 5 -> g.azimuthDeg();
                case 6 -> g.elevationDeg();
                case 7 -> g.visibleAtObserver() ? "Yes" : "No";
                case 8 -> statusText;
                case 9 -> g.statusDetail();
                case 10 -> g.tleSourceLabel();
                default -> "";
            };
        }
    }

    private static final class NoticesTableModel extends AbstractTableModel {
        private static final String[] COLS = {"ID", "System", "Severity", "Published", "Window", "Title"};
        private static final DateTimeFormatter NOTICE_TABLE_FMT =
                DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US);
        private List<SbasServiceNotice> rows = List.of();
        private DateTimeFormatter formatter = NOTICE_TABLE_FMT.withZone(ZoneOffset.UTC);

        void setRows(List<SbasServiceNotice> next, TimeZone tz) {
            this.rows = next != null ? List.copyOf(next) : List.of();
            ZoneId zone = tz != null ? tz.toZoneId() : ZoneOffset.UTC;
            this.formatter = NOTICE_TABLE_FMT.withZone(zone);
            fireTableDataChanged();
        }

        SbasServiceNotice getAt(int row) {
            return (row >= 0 && row < rows.size()) ? rows.get(row) : null;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLS.length;
        }

        @Override
        public String getColumnName(int col) {
            return COLS[col];
        }

        @Override
        public Object getValueAt(int row, int col) {
            SbasServiceNotice n = rows.get(row);
            DateTimeFormatter fmt = this.formatter;
            return switch (col) {
                case 0 -> n.noticeId();
                case 1 -> n.system() != null ? n.system().displayName() : "\u2014";
                case 2 -> n.severity();
                case 3 -> n.publishedEpochMillis() > 0L
                        ? fmt.format(Instant.ofEpochMilli(n.publishedEpochMillis())) : "\u2014";
                case 4 -> formatWindow(n, fmt);
                case 5 -> n.title();
                default -> "";
            };
        }

        private static String formatWindow(SbasServiceNotice n, DateTimeFormatter fmt) {
            if (n.effectiveStartMillis() <= 0L) {
                return "Ongoing";
            }
            String s = fmt.format(Instant.ofEpochMilli(n.effectiveStartMillis()));
            String e = n.effectiveEndMillis() > 0L
                    ? fmt.format(Instant.ofEpochMilli(n.effectiveEndMillis())) : "Open";
            return s + " - " + e;
        }
    }

    private static final class SvVarianceTableModel extends AbstractTableModel {
        private static final String[] COLS = {
                "PRN", "Sys", "Az\u00B0", "El\u00B0", "IPP Lat", "IPP Lon",
                "UDREI", "GIVEI", "\u03C3_flt (m)", "\u03C3_UIRE (m)",
                "\u03C3_air (m)", "\u03C3_tropo (m)", "\u03C3_total (m)", "Used", "Note"
        };
        private List<SbasSatelliteVarianceEntry> rows = List.of();

        void setRows(List<SbasSatelliteVarianceEntry> next) {
            this.rows = next != null ? List.copyOf(next) : List.of();
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLS.length;
        }

        @Override
        public String getColumnName(int col) {
            return COLS[col];
        }

        @Override
        public Class<?> getColumnClass(int col) {
            return switch (col) {
                case 2, 3, 4, 5, 8, 9, 10, 11, 12 -> Double.class;
                case 6, 7 -> Integer.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            SbasSatelliteVarianceEntry s = rows.get(row);
            return switch (col) {
                case 0 -> s.prnId();
                case 1 -> s.constellation() != null ? s.constellation().getDisplayName() : "\u2014";
                case 2 -> s.azimuthDeg();
                case 3 -> s.elevationDeg();
                case 4 -> s.ippLatDeg();
                case 5 -> s.ippLonDeg();
                case 6 -> s.udrei();
                case 7 -> s.givei();
                case 8 -> s.sigmaFltMeters();
                case 9 -> s.sigmaUireMeters();
                case 10 -> s.sigmaAirMeters();
                case 11 -> s.sigmaTropoMeters();
                case 12 -> s.sigmaTotalMeters();
                case 13 -> s.included() ? "Yes" : "No";
                case 14 -> s.exclusionReason();
                default -> "";
            };
        }
    }
}

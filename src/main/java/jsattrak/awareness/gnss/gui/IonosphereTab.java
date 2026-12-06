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
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TimeZone;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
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
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.ionosphere.IonosphereMapMetric;
import jsattrak.awareness.gnss.ionosphere.IonosphereObserverPreset;
import jsattrak.awareness.gnss.ionosphere.IonosphereProvenance;
import jsattrak.awareness.gnss.ionosphere.SampledIonosphereGrid;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverIonosphereAnalysis;
import jsattrak.awareness.gnss.ionosphere.analysis.RotiSeverity;
import jsattrak.awareness.gnss.ionosphere.analysis.SatelliteIppSample;
import jsattrak.awareness.gnss.ionosphere.analysis.SatelliteRotiSummary;
import jsattrak.awareness.gnss.ionosphere.analysis.StationRotiAnalysis;
import jsattrak.awareness.gnss.stations.GnssReferenceStation;
import jsattrak.awareness.gnss.stations.GnssStationListener;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.objects.GroundStation;

/**
 * 5th {@code Ionosphere} tab inside {@code LiveAwarenessInternalFrame} uniting live/archive/local/training
 * ionospheric TEC &amp; disturbance maps, time-slider playback, always-visible Active Sources provenance,
 * observer IPP slant delays, RINEX &amp; IGS polar ROTI scintillation, satellite DCBs, and educational cards.
 */
public class IonosphereTab extends JPanel {

    private static final DateTimeFormatter UTC_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final String LAYER2_SYNCED_LABEL = "Layer 2 Observer (Synced)";

    private final GnssIonosphereService service;
    private final GnssGeometryService geometryService;
    private final GnssStationService stationService;
    private final Supplier<Collection<GroundStation>> groundStationsSupplier;

    private final JComboBox<IonosphereDatasetChoice> datasetCombo;
    private final JComboBox<IonosphereMapMetric> metricCombo;
    private final JComboBox<IonosphereBand> bandCombo;
    private final JSlider opacitySlider;
    private final JLabel opacityValueLabel;
    private final JCheckBox showOnMapsCheckBox;
    private final JCheckBox showIppsCheckBox;
    private final JButton loadFileButton;

    private final JButton stepBackButton;
    private final JButton playButton;
    private final JButton stepForwardButton;
    private final JSlider timeSlider;
    private final JLabel epochLabel;
    private final JCheckBox syncSimClockCheckBox;
    private final JComboBox<String> speedCombo;

    private final JLabel trainingBannerLabel;
    private final JLabel coexistenceNoteLabel;
    private final JLabel provenanceStripLabel;

    private final JLabel stormKpiLabel;
    private final JLabel dstKpiLabel;
    private final JLabel f107KpiLabel;
    private final JLabel peakKpiLabel;
    private final JLabel observerKpiLabel;
    private final JLabel rotiKpiLabel;

    private final JTabbedPane subTabbedPane;

    // Global & Observer sub-tab
    private final JComboBox<Object> observerCombo;
    private final JButton pushToDopButton;
    private final IonosphereTimeSeriesPanel timeSeriesPanel;
    private final JLabel skyStatusLabel;
    private final JCheckBox useIllustrativeSkyCheckBox;
    private final IppTableModel ippTableModel = new IppTableModel();
    private final JTable ippTable;
    private final JLabel ippSummaryLabel;

    // ROTI & Scintillation sub-tab
    private final JButton loadRinexRotiButton;
    private final JSpinner rotiElevMaskSpinner;
    private final JLabel rotiSummaryLabel;
    private final RotiTimeSeriesPanel rotiTimeSeriesPanel;
    private final RotiTableModel rotiTableModel = new RotiTableModel();
    private final JTable rotiTable;
    private final IgsPolarRotiPanel polarRotiPanel;

    // DCBs & Learn sub-tab
    private final SatelliteDcbPanel dcbPanel;
    private final IonosphereLearnPanel learnPanel;

    private final Timer playbackTimer;
    private final IonosphereListener ionosphereListener;
    private final GnssGeometryListener geometryListener;
    private final GnssStationListener stationListener;

    private List<IonosphereDatasetChoice> lastDatasetChoices = List.of();
    private List<IonosphereGridEpoch> activeEpochs = List.of();
    private long lastSimEpochMillis = System.currentTimeMillis();
    private boolean lastRealTimeMode = true;
    private TimeZone displayTz = TimeZone.getTimeZone("UTC");
    private boolean updatingControls;
    private int refreshCount;
    private volatile boolean disposed;

    private record Layer3StationOption(GnssReferenceStation station) {
        @Override
        public String toString() {
            return "Layer 3 Station: " + station.stationId();
        }
    }

    private record GroundStationOption(GroundStation station) {
        @Override
        public String toString() {
            return "GS: " + station.getStationName();
        }
    }

    public IonosphereTab(
            GnssIonosphereService service,
            GnssGeometryService geometryService,
            GnssStationService stationService,
            Supplier<Collection<GroundStation>> groundStationsSupplier) {
        super(new BorderLayout(6, 6));
        this.service = Objects.requireNonNull(service, "service");
        this.geometryService = geometryService != null ? geometryService : service.getGeometryService();
        this.stationService = stationService != null ? stationService : service.getStationService();
        this.groundStationsSupplier = groundStationsSupplier;
        setBorder(new EmptyBorder(6, 6, 6, 6));

        JPanel topStack = new JPanel();
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.setOpaque(false);

        // ---- Row 1: Dataset, Metric, Band, Opacity, Map Toggles, Load ----
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row1.setOpaque(false);
        row1.setAlignmentX(Component.LEFT_ALIGNMENT);

        row1.add(new JLabel("Dataset:"));
        datasetCombo = new JComboBox<>();
        datasetCombo.setPreferredSize(new Dimension(210, 24));
        row1.add(datasetCombo);

        row1.add(new JLabel("Metric:"));
        metricCombo = new JComboBox<>(IonosphereMapMetric.values());
        metricCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof IonosphereMapMetric m) {
                    setText(m.getDisplayName());
                }
                return this;
            }
        });
        row1.add(metricCombo);

        row1.add(new JLabel("Band:"));
        bandCombo = new JComboBox<>(IonosphereBand.values());
        bandCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof IonosphereBand b) {
                    setText(b.getShortLabel());
                }
                return this;
            }
        });
        row1.add(bandCombo);

        row1.add(new JLabel("Opacity:"));
        int initOpacity = (int) Math.round(service.getHeatmapOpacity() * 100.0);
        opacitySlider = new JSlider(10, 90, Math.max(10, Math.min(90, initOpacity)));
        opacitySlider.setPreferredSize(new Dimension(85, 22));
        row1.add(opacitySlider);
        opacityValueLabel = new JLabel(opacitySlider.getValue() + "%");
        row1.add(opacityValueLabel);

        showOnMapsCheckBox = new JCheckBox("Show on maps", service.isMapOverlayEnabled());
        showOnMapsCheckBox.setToolTipText("Display active ionosphere overlay on 2D, Polar, and 3D maps");
        row1.add(showOnMapsCheckBox);

        showIppsCheckBox = new JCheckBox("Show IPPs", service.isShowIpps());
        showIppsCheckBox.setToolTipText("Display observer satellite Ionospheric Pierce Points on maps");
        row1.add(showIppsCheckBox);

        loadFileButton = new JButton("Load...");
        loadFileButton.setToolTipText("Import local IONEX (.inx/.ionex/.Z/.gz) or IGS ROTI (.f/.f.Z) file");
        row1.add(loadFileButton);

        topStack.add(row1);

        // ---- Row 2: Time Slider & Playback ----
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row2.setOpaque(false);
        row2.setAlignmentX(Component.LEFT_ALIGNMENT);

        row2.add(new JLabel("Time:"));
        stepBackButton = new JButton("\u25C0");
        stepBackButton.setMargin(new java.awt.Insets(2, 6, 2, 6));
        stepBackButton.setToolTipText("Step back 1 epoch");
        row2.add(stepBackButton);

        playButton = new JButton("\u25B6 Play");
        playButton.setToolTipText("Animate through loaded ionosphere epochs");
        row2.add(playButton);

        stepForwardButton = new JButton("\u25B6");
        stepForwardButton.setMargin(new java.awt.Insets(2, 6, 2, 6));
        stepForwardButton.setToolTipText("Step forward 1 epoch");
        row2.add(stepForwardButton);

        timeSlider = new JSlider(0, 0, 0);
        timeSlider.setPreferredSize(new Dimension(240, 22));
        row2.add(timeSlider);

        epochLabel = new JLabel("--");
        epochLabel.setFont(epochLabel.getFont().deriveFont(Font.BOLD, 11f));
        row2.add(epochLabel);

        syncSimClockCheckBox = new JCheckBox("Sync with Sim Clock", service.isSyncSimClock());
        syncSimClockCheckBox.setToolTipText("Lock ionosphere epoch to JOreSatTrak main simulation clock");
        row2.add(syncSimClockCheckBox);

        row2.add(new JLabel("Speed:"));
        speedCombo = new JComboBox<>(new String[]{"1 fps", "2 fps", "4 fps", "8 fps"});
        speedCombo.setSelectedIndex(1);
        row2.add(speedCombo);

        topStack.add(row2);

        // ---- Row 3: Training Banner, Coexistence Note & Active Sources Provenance Strip ----
        trainingBannerLabel = new JLabel(
                "  TRAINING SCENARIO \u2014 Synthetic offline ionosphere dataset active (not live observations)");
        trainingBannerLabel.setOpaque(true);
        trainingBannerLabel.setBackground(new Color(0xB4, 0x53, 0x09));
        trainingBannerLabel.setForeground(Color.WHITE);
        trainingBannerLabel.setFont(trainingBannerLabel.getFont().deriveFont(Font.BOLD, 11.5f));
        trainingBannerLabel.setBorder(new EmptyBorder(3, 6, 3, 6));
        trainingBannerLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        trainingBannerLabel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
        trainingBannerLabel.setVisible(false);
        topStack.add(trainingBannerLabel);

        coexistenceNoteLabel = new JLabel(
                "Note: Layer 2 DOP Heatmap is also enabled on maps \u2014 toggle one overlay off for clearer viewing.");
        coexistenceNoteLabel.setFont(coexistenceNoteLabel.getFont().deriveFont(Font.ITALIC, 10.5f));
        coexistenceNoteLabel.setForeground(new Color(0xFA, 0x8C, 0x16));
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

        // ---- Row 4: KPI Strip ----
        JPanel kpiStrip = new JPanel(new GridLayout(1, 6, 6, 0));
        kpiStrip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 1, 0, borderColor()),
                new EmptyBorder(4, 2, 4, 2)));
        kpiStrip.setAlignmentX(Component.LEFT_ALIGNMENT);

        stormKpiLabel = createKpiCard(kpiStrip, "Storm / Kp");
        dstKpiLabel = createKpiCard(kpiStrip, "Dst");
        f107KpiLabel = createKpiCard(kpiStrip, "F10.7");
        peakKpiLabel = createKpiCard(kpiStrip, "Global Peak");
        observerKpiLabel = createKpiCard(kpiStrip, "Observer");
        rotiKpiLabel = createKpiCard(kpiStrip, "Station ROTI");
        topStack.add(kpiStrip);

        add(topStack, BorderLayout.NORTH);

        // ---- Center: 3 Sub-Tabs ----
        subTabbedPane = new JTabbedPane();

        // Sub-tab 0: Global & Observer
        JPanel globalObsLeft = new JPanel(new BorderLayout(4, 4));
        JPanel obsBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        obsBar.add(new JLabel("Observer:"));
        observerCombo = new JComboBox<>();
        observerCombo.setPreferredSize(new Dimension(210, 24));
        obsBar.add(observerCombo);

        pushToDopButton = new JButton("\u2192 DOP");
        pushToDopButton.setToolTipText("Push selected observer site to Layer 2 GNSS Geometry");
        obsBar.add(pushToDopButton);

        timeSeriesPanel = new IonosphereTimeSeriesPanel(this::jumpSliderToEpoch);
        globalObsLeft.add(obsBar, BorderLayout.NORTH);
        globalObsLeft.add(timeSeriesPanel, BorderLayout.CENTER);

        JPanel globalObsRight = new JPanel(new BorderLayout(4, 4));
        JPanel skyHeader = new JPanel(new BorderLayout(6, 2));
        skyHeader.setBorder(new EmptyBorder(2, 4, 2, 4));
        skyStatusLabel = new JLabel("Visible Satellite IPPs & Slant Delay");
        skyStatusLabel.setFont(skyStatusLabel.getFont().deriveFont(10.5f));
        skyStatusLabel.setForeground(mutedForeground());

        useIllustrativeSkyCheckBox = new JCheckBox("Use current sky (illustrative)", service.isUseIllustrativeSky());
        useIllustrativeSkyCheckBox.setFont(useIllustrativeSkyCheckBox.getFont().deriveFont(10.5f));
        useIllustrativeSkyCheckBox.setToolTipText(
                "Opt-in fallback when historical IONEX has no matching ephemeris: project current-time sky geometry onto historical TEC");
        skyHeader.add(skyStatusLabel, BorderLayout.CENTER);
        skyHeader.add(useIllustrativeSkyCheckBox, BorderLayout.EAST);

        ippTable = new JTable(ippTableModel);
        ippTable.setRowHeight(20);
        ippTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        TableRowSorter<IppTableModel> ippSorter = new TableRowSorter<>(ippTableModel);
        Comparator<Double> dblCmp = Comparator.comparingDouble(
                d -> d != null && Double.isFinite(d) ? d : Double.NEGATIVE_INFINITY);
        for (int c : new int[]{2, 4, 5, 6, 7, 8, 9}) {
            ippSorter.setComparator(c, dblCmp);
        }
        ippTable.setRowSorter(ippSorter);
        ippTable.getColumnModel().getColumn(2).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        ippTable.getColumnModel().getColumn(4).setCellRenderer(new DoubleFormatRenderer("%.2f"));
        ippTable.getColumnModel().getColumn(5).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        ippTable.getColumnModel().getColumn(6).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        ippTable.getColumnModel().getColumn(7).setCellRenderer(new DoubleFormatRenderer("%.2f"));
        ippTable.getColumnModel().getColumn(8).setCellRenderer(new DoubleFormatRenderer("%.2f"));
        ippTable.getColumnModel().getColumn(9).setCellRenderer(new DoubleFormatRenderer("%.2f"));

        ippSummaryLabel = new JLabel("1st-order Dual-Freq IF residual: ~0.0 m");
        ippSummaryLabel.setFont(ippSummaryLabel.getFont().deriveFont(10.5f));
        ippSummaryLabel.setForeground(mutedForeground());
        ippSummaryLabel.setBorder(new EmptyBorder(2, 4, 2, 4));

        globalObsRight.add(skyHeader, BorderLayout.NORTH);
        globalObsRight.add(new JScrollPane(ippTable), BorderLayout.CENTER);
        globalObsRight.add(ippSummaryLabel, BorderLayout.SOUTH);

        JSplitPane globalObsSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, globalObsLeft, globalObsRight);
        globalObsSplit.setResizeWeight(0.48);
        globalObsSplit.setContinuousLayout(true);
        subTabbedPane.addTab("Global & Observer", globalObsSplit);

        // Sub-tab 1: ROTI & Scintillation
        JPanel rotiLeft = new JPanel(new BorderLayout(4, 4));
        JPanel rotiToolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        loadRinexRotiButton = new JButton("Load RINEX for ROTI...");
        loadRinexRotiButton.setToolTipText("Compute dual-frequency RINEX ROTI directly from a local observation file");
        rotiElevMaskSpinner = new JSpinner(new SpinnerNumberModel(service.getRotiElevMaskDeg(), 0.0, 45.0, 1.0));
        rotiElevMaskSpinner.setPreferredSize(new Dimension(58, 24));
        rotiSummaryLabel = new JLabel("No ROTI computed");
        rotiSummaryLabel.setFont(rotiSummaryLabel.getFont().deriveFont(10.5f));
        rotiSummaryLabel.setForeground(mutedForeground());

        rotiToolbar.add(loadRinexRotiButton);
        rotiToolbar.add(new JLabel("Elev Mask:"));
        rotiToolbar.add(rotiElevMaskSpinner);
        rotiToolbar.add(rotiSummaryLabel);

        rotiTimeSeriesPanel = new RotiTimeSeriesPanel();
        rotiTable = new JTable(rotiTableModel);
        rotiTable.setRowHeight(20);
        rotiTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        TableRowSorter<RotiTableModel> rotiSorter = new TableRowSorter<>(rotiTableModel);
        for (int c : new int[]{2, 3, 4, 6}) {
            rotiSorter.setComparator(c, dblCmp);
        }
        rotiSorter.setComparator(7, Comparator.comparingInt(i -> i instanceof Number n ? n.intValue() : 0));
        rotiTable.setRowSorter(rotiSorter);
        rotiTable.getColumnModel().getColumn(2).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        rotiTable.getColumnModel().getColumn(3).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        rotiTable.getColumnModel().getColumn(4).setCellRenderer(new DoubleFormatRenderer("%.3f"));
        rotiTable.getColumnModel().getColumn(6).setCellRenderer(new DoubleFormatRenderer("%.1f"));
        rotiTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int viewRow = rotiTable.getSelectedRow();
                if (viewRow >= 0) {
                    int modelRow = rotiTable.convertRowIndexToModel(viewRow);
                    SatelliteRotiSummary sum = rotiTableModel.getAt(modelRow);
                    rotiTimeSeriesPanel.setSelectedPrn(sum != null ? sum.prnId() : null);
                } else {
                    rotiTimeSeriesPanel.setSelectedPrn(null);
                }
            }
        });

        JSplitPane rotiLeftSplit = new JSplitPane(
                JSplitPane.VERTICAL_SPLIT, rotiTimeSeriesPanel, new JScrollPane(rotiTable));
        rotiLeftSplit.setResizeWeight(0.56);
        rotiLeftSplit.setContinuousLayout(true);

        rotiLeft.add(rotiToolbar, BorderLayout.NORTH);
        rotiLeft.add(rotiLeftSplit, BorderLayout.CENTER);

        polarRotiPanel = new IgsPolarRotiPanel();
        JSplitPane rotiSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, rotiLeft, polarRotiPanel);
        rotiSplit.setResizeWeight(0.56);
        rotiSplit.setContinuousLayout(true);
        subTabbedPane.addTab("ROTI & Scintillation", rotiSplit);

        // Sub-tab 2: DCBs & Learn
        dcbPanel = new SatelliteDcbPanel();
        learnPanel = new IonosphereLearnPanel(
                () -> service.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_QUIET_DAY),
                () -> service.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM));
        JSplitPane dcbLearnSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, dcbPanel, learnPanel);
        dcbLearnSplit.setResizeWeight(0.48);
        dcbLearnSplit.setContinuousLayout(true);
        subTabbedPane.addTab("DCBs & Learn", dcbLearnSplit);

        add(subTabbedPane, BorderLayout.CENTER);

        // Playback Swing Timer (always stopped on dispose or Sync with Sim Clock)
        playbackTimer = new Timer(500, e -> advancePlaybackEpoch());
        playbackTimer.setRepeats(true);

        // Wire controls and listeners
        wireInteractions();

        this.ionosphereListener = new IonosphereListener() {
            @Override
            public void onIonosphereDataChanged() {
                runOnEdt(IonosphereTab.this::refreshFromService);
            }

            @Override
            public void onMapOverlayStateChanged(boolean enabled) {
                runOnEdt(IonosphereTab.this::refreshFromService);
            }

            @Override
            public void onIonosphereStatusMessage(String message, boolean isWarning) {
                runOnEdt(IonosphereTab.this::refreshFromService);
            }
        };
        this.service.addListener(this.ionosphereListener);

        if (this.geometryService != null) {
            this.geometryListener = new GnssGeometryListener() {
                @Override
                public void onGeometryDataChanged() {
                    runOnEdt(IonosphereTab.this::updateCoexistenceNote);
                }

                @Override
                public void onObserverChanged(GnssObserverPosition observer) {
                    runOnEdt(IonosphereTab.this::rebuildObserverCombo);
                }
            };
            this.geometryService.addListener(this.geometryListener);
        } else {
            this.geometryListener = null;
        }

        if (this.stationService != null) {
            this.stationListener = new GnssStationListener() {
                @Override
                public void onSelectedStationChanged(String selectedStationId) {
                    runOnEdt(IonosphereTab.this::rebuildObserverCombo);
                }
            };
            this.stationService.addListener(this.stationListener);
        } else {
            this.stationListener = null;
        }

        rebuildObserverCombo();
        refreshFromService();
    }

    public void updateSimulationClock(long simEpochMillis, boolean realTimeMode, TimeZone displayTz) {
        this.lastSimEpochMillis = simEpochMillis;
        this.lastRealTimeMode = realTimeMode;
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
        stopPlayback();
        this.service.removeListener(this.ionosphereListener);
        if (this.geometryService != null && this.geometryListener != null) {
            this.geometryService.removeListener(this.geometryListener);
        }
        if (this.stationService != null && this.stationListener != null) {
            this.stationService.removeListener(this.stationListener);
        }
    }

    // ---- Test & Frame Accessors ----

    public JComboBox<IonosphereDatasetChoice> getDatasetCombo() {
        return datasetCombo;
    }

    public JComboBox<IonosphereMapMetric> getMetricCombo() {
        return metricCombo;
    }

    public JComboBox<IonosphereBand> getBandCombo() {
        return bandCombo;
    }

    public JSlider getOpacitySlider() {
        return opacitySlider;
    }

    public JCheckBox getShowOnMapsCheckBox() {
        return showOnMapsCheckBox;
    }

    public JCheckBox getShowIppsCheckBox() {
        return showIppsCheckBox;
    }

    public JButton getLoadFileButton() {
        return loadFileButton;
    }

    public JButton getStepBackButton() {
        return stepBackButton;
    }

    public JButton getPlayButton() {
        return playButton;
    }

    public JButton getStepForwardButton() {
        return stepForwardButton;
    }

    public JSlider getTimeSlider() {
        return timeSlider;
    }

    public JLabel getEpochLabel() {
        return epochLabel;
    }

    public JCheckBox getSyncSimClockCheckBox() {
        return syncSimClockCheckBox;
    }

    public JComboBox<String> getSpeedCombo() {
        return speedCombo;
    }

    public boolean isPlaybackRunning() {
        return playbackTimer.isRunning();
    }

    public JLabel getTrainingBannerLabel() {
        return trainingBannerLabel;
    }

    public JLabel getCoexistenceNoteLabel() {
        return coexistenceNoteLabel;
    }

    public JLabel getProvenanceStripLabel() {
        return provenanceStripLabel;
    }

    public JLabel getStormKpiLabel() {
        return stormKpiLabel;
    }

    public JLabel getDstKpiLabel() {
        return dstKpiLabel;
    }

    public JLabel getF107KpiLabel() {
        return f107KpiLabel;
    }

    public JLabel getPeakKpiLabel() {
        return peakKpiLabel;
    }

    public JLabel getObserverKpiLabel() {
        return observerKpiLabel;
    }

    public JLabel getRotiKpiLabel() {
        return rotiKpiLabel;
    }

    public JTabbedPane getSubTabbedPane() {
        return subTabbedPane;
    }

    public JComboBox<Object> getObserverCombo() {
        return observerCombo;
    }

    public JButton getPushToDopButton() {
        return pushToDopButton;
    }

    public JCheckBox getUseIllustrativeSkyCheckBox() {
        return useIllustrativeSkyCheckBox;
    }

    public JLabel getSkyStatusLabel() {
        return skyStatusLabel;
    }

    public JTable getIppTable() {
        return ippTable;
    }

    public JLabel getIppSummaryLabel() {
        return ippSummaryLabel;
    }

    public JButton getLoadRinexRotiButton() {
        return loadRinexRotiButton;
    }

    public JSpinner getRotiElevMaskSpinner() {
        return rotiElevMaskSpinner;
    }

    public JTable getRotiTable() {
        return rotiTable;
    }

    public JLabel getRotiSummaryLabel() {
        return rotiSummaryLabel;
    }

    public IonosphereTimeSeriesPanel getTimeSeriesPanel() {
        return timeSeriesPanel;
    }

    public RotiTimeSeriesPanel getRotiTimeSeriesPanel() {
        return rotiTimeSeriesPanel;
    }

    public IgsPolarRotiPanel getPolarRotiPanel() {
        return polarRotiPanel;
    }

    public SatelliteDcbPanel getDcbPanel() {
        return dcbPanel;
    }

    public IonosphereLearnPanel getLearnPanel() {
        return learnPanel;
    }

    // ---- Control Wiring ----

    private void wireInteractions() {
        datasetCombo.addActionListener(e -> {
            if (!updatingControls && datasetCombo.getSelectedItem() instanceof IonosphereDatasetChoice choice) {
                service.setSelectedDatasetChoice(choice);
            }
        });

        metricCombo.addActionListener(e -> {
            if (!updatingControls && metricCombo.getSelectedItem() instanceof IonosphereMapMetric metric) {
                service.setMapMetric(metric);
            }
        });

        bandCombo.addActionListener(e -> {
            if (!updatingControls && bandCombo.getSelectedItem() instanceof IonosphereBand band) {
                service.setBand(band);
            }
        });

        opacitySlider.addChangeListener(e -> {
            opacityValueLabel.setText(opacitySlider.getValue() + "%");
            if (!updatingControls && !opacitySlider.getValueIsAdjusting()) {
                service.setHeatmapOpacity(opacitySlider.getValue() / 100.0);
            }
        });

        showOnMapsCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setMapOverlayEnabled(showOnMapsCheckBox.isSelected());
                updateCoexistenceNote();
            }
        });

        showIppsCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setShowIpps(showIppsCheckBox.isSelected());
            }
        });

        loadFileButton.addActionListener(e -> chooseAndLoadLocalIonosphereFile());

        stepBackButton.addActionListener(e -> stepEpoch(-1));
        stepForwardButton.addActionListener(e -> stepEpoch(1));
        playButton.addActionListener(e -> togglePlayback());

        timeSlider.addChangeListener(e -> {
            if (updatingControls || service.isSyncSimClock() || activeEpochs.isEmpty()) {
                return;
            }
            int idx = Math.max(0, Math.min(activeEpochs.size() - 1, timeSlider.getValue()));
            long epochMillis = activeEpochs.get(idx).getEpochMillis();
            if (epochMillis != service.getActiveEpochMillis()) {
                service.setSliderEpochMillis(epochMillis);
            }
        });

        syncSimClockCheckBox.addActionListener(e -> {
            if (updatingControls) {
                return;
            }
            boolean sync = syncSimClockCheckBox.isSelected();
            if (sync) {
                stopPlayback();
            }
            service.setSyncSimClock(sync);
            if (sync) {
                service.updateSimEpochMillis(lastSimEpochMillis, lastRealTimeMode);
            }
            updateTimeControlsState();
        });

        speedCombo.addActionListener(e -> {
            int fps = selectedFps();
            playbackTimer.setDelay(Math.max(50, 1000 / Math.max(1, fps)));
        });

        observerCombo.addActionListener(e -> {
            if (updatingControls) {
                return;
            }
            Object sel = observerCombo.getSelectedItem();
            if (LAYER2_SYNCED_LABEL.equals(sel)) {
                service.useSyncedLayer2Observer();
            } else if (sel instanceof IonosphereObserverPreset preset) {
                service.setObserverOverride(preset.toObserverPosition(), preset.getDisplayName());
            } else if (sel instanceof Layer3StationOption l3) {
                GnssReferenceStation st = l3.station();
                double alt = Double.isFinite(st.altMeters()) ? st.altMeters() : 0.0;
                service.setObserverOverride(
                        new GnssObserverPosition(st.stationId(), st.latDeg(), st.lonDeg(), alt),
                        "Station " + st.stationId());
            } else if (sel instanceof GroundStationOption gsOpt) {
                GroundStation gs = gsOpt.station();
                service.setObserverOverride(
                        new GnssObserverPosition(gs.getStationName(), gs.getLatitude(), gs.getLongitude(), gs.getAltitude()),
                        gs.getStationName());
            }
        });

        pushToDopButton.addActionListener(e -> {
            service.pushObserverToLayer2();
            rebuildObserverCombo();
        });

        useIllustrativeSkyCheckBox.addActionListener(e -> {
            if (!updatingControls) {
                service.setUseIllustrativeSky(useIllustrativeSkyCheckBox.isSelected());
            }
        });

        loadRinexRotiButton.addActionListener(e -> chooseAndLoadRinexForRoti());

        rotiElevMaskSpinner.addChangeListener(e -> {
            if (!updatingControls && rotiElevMaskSpinner.getValue() instanceof Number n) {
                service.setRotiElevMaskDeg(n.doubleValue());
            }
        });
    }

    private void chooseAndLoadLocalIonosphereFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select IONEX (.inx / .ionex / .Z / .gz) or IGS ROTI (.f / .f.Z) File");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "IONEX & IGS ROTI (*.inx, *.ionex, *.roti, *.f, *.Z, *.gz)",
                "inx", "ionex", "roti", "f", "Z", "gz"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            if (selected != null) {
                service.loadLocalIonosphereFileAsync(selected.toPath());
            }
        }
    }

    private void chooseAndLoadRinexForRoti() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select Dual-Frequency RINEX Observation File for ROTI");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "RINEX Observation (*.rnx, *.crx, *.obs, *.gz, *.Z)",
                "rnx", "crx", "obs", "gz", "Z"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            if (selected != null) {
                service.loadLocalRinexForRotiAsync(selected.toPath());
            }
        }
    }

    private void jumpSliderToEpoch(long epochMillis) {
        if (service.isSyncSimClock() || activeEpochs.isEmpty()) {
            return;
        }
        service.setSliderEpochMillis(epochMillis);
    }

    private void stepEpoch(int delta) {
        if (service.isSyncSimClock() || activeEpochs.isEmpty()) {
            return;
        }
        int cur = nearestEpochIndex(activeEpochs, service.getActiveEpochMillis());
        int next = Math.floorMod(cur + delta, activeEpochs.size());
        service.setSliderEpochMillis(activeEpochs.get(next).getEpochMillis());
    }

    private void togglePlayback() {
        if (service.isSyncSimClock() || activeEpochs.size() < 2) {
            stopPlayback();
            return;
        }
        if (playbackTimer.isRunning()) {
            stopPlayback();
        } else {
            int fps = selectedFps();
            playbackTimer.setDelay(Math.max(50, 1000 / Math.max(1, fps)));
            playbackTimer.start();
            playButton.setText("\u23F8 Pause");
        }
    }

    private void stopPlayback() {
        if (playbackTimer.isRunning()) {
            playbackTimer.stop();
        }
        playButton.setText("\u25B6 Play");
    }

    private void advancePlaybackEpoch() {
        if (disposed || service.isSyncSimClock() || activeEpochs.size() < 2) {
            stopPlayback();
            return;
        }
        int cur = nearestEpochIndex(activeEpochs, service.getActiveEpochMillis());
        int next = (cur + 1) % activeEpochs.size();
        service.setSliderEpochMillis(activeEpochs.get(next).getEpochMillis());
    }

    private int selectedFps() {
        Object sel = speedCombo.getSelectedItem();
        if (sel instanceof String s) {
            if (s.startsWith("1")) {
                return 1;
            }
            if (s.startsWith("4")) {
                return 4;
            }
            if (s.startsWith("8")) {
                return 8;
            }
        }
        return 2;
    }

    // ---- Service State Sync ----

    private void refreshFromService() {
        if (disposed) {
            return;
        }
        refreshCount++;
        updatingControls = true;
        try {
            List<IonosphereDatasetChoice> choices = service.getAvailableDatasetChoices();
            if (!choices.equals(lastDatasetChoices)) {
                lastDatasetChoices = choices;
                DefaultComboBoxModel<IonosphereDatasetChoice> model = new DefaultComboBoxModel<>();
                for (IonosphereDatasetChoice c : choices) {
                    model.addElement(c);
                }
                datasetCombo.setModel(model);
            }
            datasetCombo.setSelectedItem(service.getSelectedDatasetChoice());
            metricCombo.setSelectedItem(service.getMapMetric());
            bandCombo.setSelectedItem(service.getBand());
            int opPct = (int) Math.round(service.getHeatmapOpacity() * 100.0);
            opacitySlider.setValue(Math.max(10, Math.min(90, opPct)));
            opacityValueLabel.setText(opacitySlider.getValue() + "%");
            showOnMapsCheckBox.setSelected(service.isMapOverlayEnabled());
            showIppsCheckBox.setSelected(service.isShowIpps());
            syncSimClockCheckBox.setSelected(service.isSyncSimClock());
            useIllustrativeSkyCheckBox.setSelected(service.isUseIllustrativeSky());
            rotiElevMaskSpinner.setValue(service.getRotiElevMaskDeg());

            IonosphereDataset activeDataset = service.getActiveDataset();
            activeEpochs = activeDataset != null ? activeDataset.getEpochs() : List.of();
            if (activeEpochs.size() > 1) {
                timeSlider.setMinimum(0);
                timeSlider.setMaximum(activeEpochs.size() - 1);
                timeSlider.setValue(nearestEpochIndex(activeEpochs, service.getActiveEpochMillis()));
            } else {
                timeSlider.setMinimum(0);
                timeSlider.setMaximum(0);
                timeSlider.setValue(0);
            }
        } finally {
            updatingControls = false;
        }

        if (service.isSyncSimClock() || activeEpochs.size() < 2) {
            stopPlayback();
        }
        updateTimeControlsState();
        updateBannersAndProvenance();
        updateKpiStrip();
        updateObserverSubTab();
        updateRotiSubTab();
        updateDcbSubTab();
    }

    private void updateTimeControlsState() {
        boolean sync = service.isSyncSimClock();
        boolean hasMulti = activeEpochs.size() > 1;
        timeSlider.setEnabled(!sync && hasMulti);
        playButton.setEnabled(!sync && hasMulti);
        stepBackButton.setEnabled(!sync && hasMulti);
        stepForwardButton.setEnabled(!sync && hasMulti);
        speedCombo.setEnabled(!sync && hasMulti);

        long activeEpoch = service.getActiveEpochMillis();
        epochLabel.setText(activeEpochs.isEmpty() && !sync
                ? "--"
                : UTC_FMT.format(Instant.ofEpochMilli(activeEpoch)));
    }

    private void updateBannersAndProvenance() {
        IonosphereProvenance prov = service.getCurrentProvenance();
        trainingBannerLabel.setVisible(prov.trainingScenario());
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

    private String buildProvenanceTooltipHtml(IonosphereProvenance prov) {
        IonosphereDataset ds = service.getActiveDataset();
        SpaceWeatherSnapshot sw = service.getActiveSpaceWeather();
        IgsRotiMap rotiMap = service.getActivePolarRotiMap();
        long now = System.currentTimeMillis();

        String mapUri = ds != null && !ds.getResolvedUri().isBlank() ? ds.getResolvedUri() : "N/A";
        String mapFetched = ds != null && ds.getFetchedAtMillis() > 0L
                ? UTC_FMT.format(Instant.ofEpochMilli(ds.getFetchedAtMillis()))
                + " (" + formatCacheAge(now - ds.getFetchedAtMillis()) + ")"
                : (prov.trainingScenario() ? "Bundled offline scenario" : "Offline");

        String swFetched = sw != null && sw.fetchedAtMillis() > 0L
                ? UTC_FMT.format(Instant.ofEpochMilli(sw.fetchedAtMillis()))
                + " (" + formatCacheAge(now - sw.fetchedAtMillis()) + ")"
                : (prov.trainingScenario() ? "Bundled offline scenario" : "Offline");

        String rotiUri = rotiMap != null && !rotiMap.getResolvedUri().isBlank()
                ? rotiMap.getResolvedUri() : "N/A";

        String baselineNote = prov.anomalyBaselineLabel();
        if (baselineNote.contains("30-day") && !prov.trainingScenario()) {
            baselineNote += " (NOAA GloTEC rolling median)";
        } else if (baselineNote.toLowerCase(Locale.US).contains("zonal")) {
            baselineNote += " (IONEX diurnal zonal median)";
        }

        return String.format(Locale.US,
                "<html><b>Active Layer-4 Provenance</b><br>"
                        + "<b>Map:</b> %s (%s) &mdash; %s<br>"
                        + "<b>Map URI:</b> %s<br>"
                        + "<b>\u0394TEC Baseline:</b> %s<br>"
                        + "<b>Space Weather:</b> %s &mdash; %s<br>"
                        + "<b>Satellite DCBs:</b> %s<br>"
                        + "<b>Station ROTI:</b> %s<br>"
                        + "<b>IGS Polar ROTI:</b> %s (%s)<br>"
                        + "<b>Observer Sky:</b> %s</html>",
                escapeHtml(prov.mapSourceLabel()),
                escapeHtml(prov.mapEpochMode()),
                escapeHtml(mapFetched),
                escapeHtml(mapUri),
                escapeHtml(baselineNote),
                escapeHtml(prov.spaceWeatherSourceLabel()),
                escapeHtml(swFetched),
                escapeHtml(prov.dcbSourceLabel()),
                escapeHtml(prov.stationRotiSourceLabel()),
                escapeHtml(prov.polarRotiSourceLabel()),
                escapeHtml(rotiUri),
                escapeHtml(prov.observerSkySourceLabel()));
    }

    private void updateKpiStrip() {
        IonosphereProvenance prov = service.getCurrentProvenance();
        SpaceWeatherSnapshot sw = service.getActiveSpaceWeather();
        SampledIonosphereGrid grid = service.getCurrentSampledGrid();
        ObserverIonosphereAnalysis obs = service.getActiveObserverAnalysis();
        StationRotiAnalysis stRoti = service.getActiveStationRoti();
        IgsRotiMap polRoti = service.getActivePolarRotiMap();

        if (sw != null && Double.isFinite(sw.latestKp())) {
            int g = sw.noaaGScale();
            stormKpiLabel.setText(String.format(Locale.US, "G%d (Kp %.1f)", g, sw.latestKp()));
            stormKpiLabel.setForeground(colorForGScale(g));
            stormKpiLabel.setToolTipText("Source: " + sw.kpSourceLabel()
                    + " (" + sw.globalLevel().getDisplayName() + ")");
        } else {
            stormKpiLabel.setText("--");
            stormKpiLabel.setForeground(mutedForeground());
            stormKpiLabel.setToolTipText("Space weather offline (" + prov.spaceWeatherSourceLabel() + ")");
        }

        if (sw != null && Double.isFinite(sw.latestDstNt())) {
            dstKpiLabel.setText(String.format(Locale.US, "%.0f nT", sw.latestDstNt()));
            dstKpiLabel.setForeground(sw.latestDstNt() <= -100.0
                    ? new Color(0xE5, 0x48, 0x4D)
                    : (sw.latestDstNt() <= -50.0 ? new Color(0xFA, 0x8C, 0x16) : defaultForeground()));
            dstKpiLabel.setToolTipText("Source: " + sw.dstSourceLabel());
        } else {
            dstKpiLabel.setText("--");
            dstKpiLabel.setForeground(mutedForeground());
            dstKpiLabel.setToolTipText("Source: " + prov.spaceWeatherSourceLabel());
        }

        if (sw != null && Double.isFinite(sw.latestF107Sfu())) {
            f107KpiLabel.setText(String.format(Locale.US, "%.0f sfu", sw.latestF107Sfu()));
            f107KpiLabel.setForeground(defaultForeground());
            f107KpiLabel.setToolTipText("Source: " + sw.f107SourceLabel());
        } else {
            f107KpiLabel.setText("--");
            f107KpiLabel.setForeground(mutedForeground());
            f107KpiLabel.setToolTipText("Source: " + prov.spaceWeatherSourceLabel());
        }

        if (grid != null && Double.isFinite(grid.getGrid().getMaxVtec())) {
            peakKpiLabel.setText(String.format(Locale.US, "%.1f TECU", grid.getGrid().getMaxVtec()));
            peakKpiLabel.setForeground(defaultForeground());
            peakKpiLabel.setToolTipText("Map: " + prov.mapSourceLabel() + " (" + prov.mapEpochMode() + ")");
        } else {
            peakKpiLabel.setText("--");
            peakKpiLabel.setForeground(mutedForeground());
            peakKpiLabel.setToolTipText("Map: " + prov.mapSourceLabel());
        }

        if (obs != null && Double.isFinite(obs.observerVtecTecu())) {
            String bandShort = obs.band().getShortLabel();
            observerKpiLabel.setText(String.format(Locale.US, "%.1f TECU (%.1fm %s)",
                    obs.observerVtecTecu(), obs.observerZenithDelayM(), bandShort));
            observerKpiLabel.setForeground(defaultForeground());
            observerKpiLabel.setToolTipText("Sky: " + prov.observerSkySourceLabel()
                    + " | Baseline: " + prov.anomalyBaselineLabel());
        } else {
            observerKpiLabel.setText("--");
            observerKpiLabel.setForeground(mutedForeground());
            observerKpiLabel.setToolTipText("Observer: " + prov.observerSkySourceLabel());
        }

        if (stRoti != null && Double.isFinite(stRoti.maxRotiTecuPerMin())) {
            rotiKpiLabel.setText(String.format(Locale.US, "%.2f (%s)",
                    stRoti.maxRotiTecuPerMin(), stRoti.peakSeverity().getDisplayName()));
            rotiKpiLabel.setForeground(colorForRotiSeverity(stRoti.peakSeverity()));
            rotiKpiLabel.setToolTipText("Station ROTI: " + prov.stationRotiSourceLabel()
                    + " | Polar: " + prov.polarRotiSourceLabel());
        } else if (polRoti != null && Double.isFinite(polRoti.getMaxRoti())) {
            RotiSeverity sev = RotiSeverity.fromRoti(polRoti.getMaxRoti());
            rotiKpiLabel.setText(String.format(Locale.US, "%.2f Polar (%s)",
                    polRoti.getMaxRoti(), sev.getDisplayName()));
            rotiKpiLabel.setForeground(colorForRotiSeverity(sev));
            rotiKpiLabel.setToolTipText("Polar ROTI: " + prov.polarRotiSourceLabel());
        } else {
            rotiKpiLabel.setText("--");
            rotiKpiLabel.setForeground(mutedForeground());
            rotiKpiLabel.setToolTipText("ROTI: " + prov.stationRotiSourceLabel());
        }
    }

    private void updateObserverSubTab() {
        IonosphereProvenance prov = service.getCurrentProvenance();
        SpaceWeatherSnapshot sw = service.getActiveSpaceWeather();
        ObserverIonosphereAnalysis obs = service.getActiveObserverAnalysis();

        timeSeriesPanel.setData(
                service.getActiveObserverSeries(),
                sw,
                service.getBand(),
                service.getActiveEpochMillis(),
                displayTz,
                prov);

        if (obs == null) {
            skyStatusLabel.setText("No ionosphere dataset loaded");
            skyStatusLabel.setForeground(mutedForeground());
            ippTableModel.setRows(List.of());
            ippSummaryLabel.setText("1st-order Dual-Freq IF residual: ~0.0 m");
            return;
        }

        if (!obs.statusNote().isBlank()) {
            skyStatusLabel.setText(obs.statusNote());
            skyStatusLabel.setForeground(obs.illustrativeSky()
                    ? new Color(0xFA, 0x8C, 0x16)
                    : new Color(0xE5, 0x48, 0x4D));
        } else {
            skyStatusLabel.setText(String.format(Locale.US,
                    "Sky: %s (%d SVs \u2022 Shell %.0f km)",
                    obs.skySourceLabel(), obs.ippSamples().size(), obs.shellHeightKm()));
            skyStatusLabel.setForeground(mutedForeground());
        }

        ippTableModel.setRows(obs.ippSamples());

        if (Double.isFinite(obs.observerZenithDelayM()) && Double.isFinite(obs.maxSlantDelayM())) {
            ippSummaryLabel.setText(String.format(Locale.US,
                    "Single-Freq (%s): Zenith %.2f m | Max Slant %.2f m (%.1f TECU)  \u2022  1st-order Dual-Freq IF residual: ~0.0 m",
                    obs.band().getShortLabel(), obs.observerZenithDelayM(), obs.maxSlantDelayM(),
                    obs.maxSlantTecTecu()));
        } else if (Double.isFinite(obs.observerZenithDelayM())) {
            ippSummaryLabel.setText(String.format(Locale.US,
                    "Single-Freq (%s): Zenith %.2f m  \u2022  1st-order Dual-Freq IF residual: ~0.0 m",
                    obs.band().getShortLabel(), obs.observerZenithDelayM()));
        } else {
            ippSummaryLabel.setText("1st-order Dual-Freq IF residual: ~0.0 m");
        }
    }

    private void updateRotiSubTab() {
        StationRotiAnalysis stRoti = service.getActiveStationRoti();
        IgsRotiMap polRoti = service.getActivePolarRotiMap();

        rotiTimeSeriesPanel.setAnalysis(stRoti, service.getActiveEpochMillis(), displayTz);
        polarRotiPanel.setRotiMap(polRoti);

        if (stRoti == null) {
            rotiSummaryLabel.setText("No ROTI computed");
            rotiSummaryLabel.setForeground(mutedForeground());
            rotiTableModel.setRows(List.of());
            return;
        }

        rotiSummaryLabel.setText(String.format(Locale.US,
                "%s \u2022 P95 %.2f / Max %.2f TECU/min (%s) \u2022 %d arc splits",
                stRoti.stationId().isBlank() ? "Station" : stRoti.stationId(),
                stRoti.p95RotiTecuPerMin(),
                stRoti.maxRotiTecuPerMin(),
                stRoti.peakSeverity().getDisplayName(),
                stRoti.totalArcSplits()));
        rotiSummaryLabel.setForeground(colorForRotiSeverity(stRoti.peakSeverity()));
        rotiTableModel.setRows(stRoti.satelliteSummaries());
    }

    private void updateDcbSubTab() {
        IonosphereProvenance prov = service.getCurrentProvenance();
        dcbPanel.setDcbs(service.getActiveDcbs(), prov.dcbSourceLabel());
    }

    private void rebuildObserverCombo() {
        updatingControls = true;
        try {
            Object prev = observerCombo.getSelectedItem();
            observerCombo.removeAllItems();
            observerCombo.addItem(LAYER2_SYNCED_LABEL);
            for (IonosphereObserverPreset preset : IonosphereObserverPreset.values()) {
                observerCombo.addItem(preset);
            }
            if (stationService != null && stationService.getSelectedStation() != null) {
                observerCombo.addItem(new Layer3StationOption(stationService.getSelectedStation()));
            }
            if (groundStationsSupplier != null) {
                Collection<GroundStation> stations = groundStationsSupplier.get();
                if (stations != null) {
                    for (GroundStation gs : stations) {
                        if (gs != null && gs.getStationName() != null) {
                            observerCombo.addItem(new GroundStationOption(gs));
                        }
                    }
                }
            }

            if (service.isObserverSyncedToLayer2()) {
                observerCombo.setSelectedItem(LAYER2_SYNCED_LABEL);
            } else if (prev != null) {
                for (int i = 0; i < observerCombo.getItemCount(); i++) {
                    if (Objects.equals(String.valueOf(observerCombo.getItemAt(i)), String.valueOf(prev))) {
                        observerCombo.setSelectedIndex(i);
                        break;
                    }
                }
            }
        } finally {
            updatingControls = false;
        }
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

    private static int nearestEpochIndex(List<IonosphereGridEpoch> epochs, long targetMillis) {
        if (epochs.isEmpty()) {
            return 0;
        }
        int bestIdx = 0;
        long bestDiff = Math.abs(epochs.get(0).getEpochMillis() - targetMillis);
        for (int i = 1; i < epochs.size(); i++) {
            long d = Math.abs(epochs.get(i).getEpochMillis() - targetMillis);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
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

    private static String formatCacheAge(long ageMs) {
        if (ageMs < 0L) {
            return "just now";
        }
        long mins = ageMs / 60_000L;
        if (mins < 1L) {
            return "<1m ago";
        }
        if (mins < 60L) {
            return mins + "m ago";
        }
        long hrs = mins / 60L;
        if (hrs < 48L) {
            return hrs + "h ago";
        }
        return (hrs / 24L) + "d ago";
    }

    private static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    private static Color colorForGScale(int g) {
        if (g >= 4) {
            return new Color(0xE5, 0x48, 0x4D);
        }
        if (g >= 2) {
            return new Color(0xFA, 0x8C, 0x16);
        }
        if (g == 1) {
            return new Color(0xCA, 0x8A, 0x04);
        }
        return new Color(0x3F, 0xBF, 0x6A);
    }

    private static Color colorForRotiSeverity(RotiSeverity sev) {
        if (sev == null) {
            return mutedForeground();
        }
        return switch (sev) {
            case SEVERE -> new Color(0xE5, 0x48, 0x4D);
            case STRONG -> new Color(0xFA, 0x8C, 0x16);
            case MODERATE -> new Color(0xCA, 0x8A, 0x04);
            case QUIET -> new Color(0x3F, 0xBF, 0x6A);
        };
    }

    private static Color borderColor() {
        Color c = UIManager.getColor("Component.borderColor");
        return c != null ? c : new Color(128, 128, 128, 90);
    }

    private static Color defaultForeground() {
        Color c = UIManager.getColor("Label.foreground");
        return c != null ? c : Color.DARK_GRAY;
    }

    private static Color mutedForeground() {
        Color c = UIManager.getColor("Label.disabledForeground");
        return c != null ? c : new Color(128, 128, 128);
    }

    private static final class DoubleFormatRenderer extends DefaultTableCellRenderer {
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
                setText("—");
            }
        }
    }

    private static final class IppTableModel extends AbstractTableModel {
        private static final String[] COLS = {
                "PRN", "Sys", "El\u00B0", "IPP Lat/Lon", "M(el)", "VTEC", "STEC", "L1/E1 (m)", "L2 (m)", "L5 (m)"
        };
        private List<SatelliteIppSample> rows = List.of();

        void setRows(List<SatelliteIppSample> next) {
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
                case 2, 4, 5, 6, 7, 8, 9 -> Double.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            SatelliteIppSample s = rows.get(row);
            return switch (col) {
                case 0 -> s.prnId();
                case 1 -> s.constellation() != null ? s.constellation().getDisplayName() : "—";
                case 2 -> s.elevationDeg();
                case 3 -> (Double.isFinite(s.ippLatDeg()) && Double.isFinite(s.ippLonDeg()))
                        ? String.format(Locale.US, "%.1f, %.1f", s.ippLatDeg(), s.ippLonDeg()) : "—";
                case 4 -> s.mappingFactor();
                case 5 -> s.vtecAtIppTecu();
                case 6 -> s.slantTecTecu();
                case 7 -> s.l1DelayM();
                case 8 -> s.l2DelayM();
                case 9 -> s.l5DelayM();
                default -> "";
            };
        }
    }

    private static final class RotiTableModel extends AbstractTableModel {
        private static final String[] COLS = {"PRN", "Sys", "Mean", "P95", "Max", "Severity", "Peak El\u00B0", "Arcs"};
        private List<SatelliteRotiSummary> rows = List.of();

        void setRows(List<SatelliteRotiSummary> next) {
            this.rows = next != null ? List.copyOf(next) : List.of();
            fireTableDataChanged();
        }

        SatelliteRotiSummary getAt(int row) {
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
                case 2, 3, 4, 6 -> Double.class;
                case 7 -> Integer.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            SatelliteRotiSummary s = rows.get(row);
            return switch (col) {
                case 0 -> s.prnId();
                case 1 -> s.constellation() != null ? s.constellation().getDisplayName() : "—";
                case 2 -> s.meanRotiTecuPerMin();
                case 3 -> s.p95RotiTecuPerMin();
                case 4 -> s.maxRotiTecuPerMin();
                case 5 -> s.peakSeverity().getDisplayName();
                case 6 -> s.peakElevationDeg();
                case 7 -> s.arcSplits();
                default -> "";
            };
        }
    }
}

package jsattrak.awareness.gnss.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasProvenance;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelCalculator;
import jsattrak.awareness.gnss.sbas.io.NmeaIntegrityLog;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasFastCorrection;
import jsattrak.awareness.gnss.sbas.io.SbasIgpPoint;
import jsattrak.awareness.gnss.sbas.io.SbasLongTermCorrection;

/**
 * Inspector panel for decoded RTCA DO-229 SBAS messages ({@code MT 0..27}), CRC-24Q frame
 * validation counters, fast/long-term satellite corrections, and Ionospheric Grid Points (IGPs).
 */
public class SbasCorrectionsIgpPanel extends JPanel {

    private final JLabel sourceSubtitleLabel;
    private final JComboBox<Object> prnSelectorCombo;
    private final JLabel crcSummaryLabel;
    private final JLabel mtSummaryLabel;

    private final CorrectionsTableModel correctionsTableModel = new CorrectionsTableModel();
    private final JTable correctionsTable;
    private final IgpTableModel igpTableModel = new IgpTableModel();
    private final JTable igpTable;

    private SbasIntegrityMode currentMode = SbasIntegrityMode.NOMINAL_SDD;
    private SbasCorrectionSnapshot activeCorrections;
    private Map<Integer, SbasCorrectionSnapshot> allSnapshotsByPrn = Map.of();
    private NmeaIntegrityLog nmeaLog;
    private SbasProvenance provenance = SbasProvenance.offline();
    private boolean updatingSelector;

    private record PrnOption(SbasCorrectionSnapshot snapshot) {
        @Override
        public String toString() {
            return String.format(Locale.US, "PRN %d (%s%s)",
                    snapshot.sbasPrn(),
                    snapshot.system() != null ? snapshot.system().displayName() : "SBAS",
                    snapshot.mt0TestMode() ? " - MT 0" : "");
        }
    }

    public SbasCorrectionsIgpPanel() {
        super(new BorderLayout(4, 4));
        setOpaque(true);
        setBorder(new EmptyBorder(4, 4, 4, 4));

        JPanel topStack = new JPanel();
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.setOpaque(false);
        topStack.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, SbasTab.borderColor()),
                new EmptyBorder(0, 0, 3, 0)));

        JPanel row1 = new JPanel(new BorderLayout(6, 0));
        row1.setOpaque(false);
        row1.setAlignmentX(Component.LEFT_ALIGNMENT);
        sourceSubtitleLabel = new JLabel("Corrections & IGPs: Nominal SDD");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(SbasTab.mutedForeground());

        JPanel prnWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        prnWrap.setOpaque(false);
        prnWrap.add(new JLabel("GEO Stream:"));
        prnSelectorCombo = new JComboBox<>();
        prnSelectorCombo.setPreferredSize(new Dimension(170, 22));
        prnSelectorCombo.addActionListener(e -> {
            if (!updatingSelector && prnSelectorCombo.getSelectedItem() instanceof PrnOption opt) {
                populateTablesForSnapshot(opt.snapshot());
            }
        });
        prnWrap.add(prnSelectorCombo);
        row1.add(sourceSubtitleLabel, BorderLayout.CENTER);
        row1.add(prnWrap, BorderLayout.EAST);
        topStack.add(row1);

        crcSummaryLabel = new JLabel("CRC-24Q Valid: 0 | Rejected: 0");
        crcSummaryLabel.setFont(crcSummaryLabel.getFont().deriveFont(Font.BOLD, 10.5f));
        crcSummaryLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        crcSummaryLabel.setBorder(new EmptyBorder(2, 0, 1, 0));
        topStack.add(crcSummaryLabel);

        mtSummaryLabel = new JLabel("Message Types (MT 0..27): None");
        mtSummaryLabel.setFont(mtSummaryLabel.getFont().deriveFont(10.5f));
        mtSummaryLabel.setForeground(SbasTab.mutedForeground());
        mtSummaryLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        mtSummaryLabel.setBorder(new EmptyBorder(1, 0, 3, 0));
        topStack.add(mtSummaryLabel);

        add(topStack, BorderLayout.NORTH);

        correctionsTable = new JTable(correctionsTableModel);
        correctionsTable.setRowHeight(20);
        correctionsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        TableRowSorter<CorrectionsTableModel> corrSorter = new TableRowSorter<>(correctionsTableModel);
        SbasTab.installDoubleComparators(corrSorter, 1, 3, 5, 6, 7, 8);
        SbasTab.installIntComparators(corrSorter, 2, 4, 9);
        correctionsTable.setRowSorter(corrSorter);
        correctionsTable.getColumnModel().getColumn(1).setCellRenderer(new SbasTab.DoubleFormatRenderer("%+.2f"));
        correctionsTable.getColumnModel().getColumn(2).setCellRenderer(new SbasTab.IntDashRenderer());
        correctionsTable.getColumnModel().getColumn(3).setCellRenderer(new SbasTab.DoubleFormatRenderer("%.3f"));
        correctionsTable.getColumnModel().getColumn(4).setCellRenderer(new SbasTab.IntDashRenderer());
        correctionsTable.getColumnModel().getColumn(5).setCellRenderer(new SbasTab.DoubleFormatRenderer("%+.2f"));
        correctionsTable.getColumnModel().getColumn(6).setCellRenderer(new SbasTab.DoubleFormatRenderer("%+.2f"));
        correctionsTable.getColumnModel().getColumn(7).setCellRenderer(new SbasTab.DoubleFormatRenderer("%+.2f"));
        correctionsTable.getColumnModel().getColumn(8).setCellRenderer(new SbasTab.DoubleFormatRenderer("%+.2f"));
        correctionsTable.getColumnModel().getColumn(9).setCellRenderer(new SbasTab.IntDashRenderer());
        correctionsTable.getColumnModel().getColumn(10).setCellRenderer(new EligibilityRenderer());

        JScrollPane corrScroll = new JScrollPane(correctionsTable);
        corrScroll.setBorder(BorderFactory.createTitledBorder("Fast (MT 2-5) & Long-Term (MT 24/25) Corrections"));
        corrScroll.setPreferredSize(new Dimension(420, 150));

        igpTable = new JTable(igpTableModel);
        igpTable.setRowHeight(20);
        igpTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        TableRowSorter<IgpTableModel> igpSorter = new TableRowSorter<>(igpTableModel);
        SbasTab.installIntComparators(igpSorter, 0, 4);
        SbasTab.installDoubleComparators(igpSorter, 1, 2, 3, 5);
        igpTable.setRowSorter(igpSorter);
        igpTable.getColumnModel().getColumn(1).setCellRenderer(new SbasTab.DoubleFormatRenderer("%.1f"));
        igpTable.getColumnModel().getColumn(2).setCellRenderer(new SbasTab.DoubleFormatRenderer("%.1f"));
        igpTable.getColumnModel().getColumn(3).setCellRenderer(new SbasTab.DoubleFormatRenderer("%.2f"));
        igpTable.getColumnModel().getColumn(5).setCellRenderer(new SbasTab.DoubleFormatRenderer("%.3f"));

        JScrollPane igpScroll = new JScrollPane(igpTable);
        igpScroll.setBorder(BorderFactory.createTitledBorder("Ionospheric Grid Points (MT 18 + MT 26)"));
        igpScroll.setPreferredSize(new Dimension(420, 150));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, corrScroll, igpScroll);
        split.setResizeWeight(0.5);
        split.setContinuousLayout(true);
        add(split, BorderLayout.CENTER);
    }

    public void setData(
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot activeCorrections,
            Map<Integer, SbasCorrectionSnapshot> allSnapshotsByPrn,
            NmeaIntegrityLog nmeaLog,
            SbasProvenance provenance) {
        this.currentMode = mode != null ? mode : SbasIntegrityMode.NOMINAL_SDD;
        this.activeCorrections = activeCorrections;
        this.allSnapshotsByPrn = allSnapshotsByPrn != null ? allSnapshotsByPrn : Map.of();
        this.nmeaLog = nmeaLog;
        this.provenance = provenance != null ? provenance : SbasProvenance.offline();

        rebuildPrnSelector();
        updateHeaderSummaries();
        SbasCorrectionSnapshot selected = resolveSelectedSnapshot();
        populateTablesForSnapshot(selected);
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    public JLabel getCrcSummaryLabel() {
        return crcSummaryLabel;
    }

    public JLabel getMtSummaryLabel() {
        return mtSummaryLabel;
    }

    public JTable getCorrectionsTable() {
        return correctionsTable;
    }

    public JTable getIgpTable() {
        return igpTable;
    }

    public JComboBox<Object> getPrnSelectorCombo() {
        return prnSelectorCombo;
    }

    private void rebuildPrnSelector() {
        updatingSelector = true;
        try {
            Object prev = prnSelectorCombo.getSelectedItem();
            Integer prevPrn = (prev instanceof PrnOption opt)
                    ? Integer.valueOf(opt.snapshot().sbasPrn()) : null;
            DefaultComboBoxModel<Object> model = new DefaultComboBoxModel<>();
            for (SbasCorrectionSnapshot snap : allSnapshotsByPrn.values()) {
                if (snap != null) {
                    model.addElement(new PrnOption(snap));
                }
            }
            if (model.getSize() == 0) {
                model.addElement("No EMS stream");
            }
            prnSelectorCombo.setModel(model);
            prnSelectorCombo.setEnabled(!allSnapshotsByPrn.isEmpty());

            Integer targetPrn = (prevPrn != null && allSnapshotsByPrn.containsKey(prevPrn))
                    ? prevPrn
                    : (activeCorrections != null ? Integer.valueOf(activeCorrections.sbasPrn()) : null);
            if (targetPrn != null) {
                for (int i = 0; i < model.getSize(); i++) {
                    if (model.getElementAt(i) instanceof PrnOption opt
                            && opt.snapshot().sbasPrn() == targetPrn) {
                        prnSelectorCombo.setSelectedIndex(i);
                        break;
                    }
                }
            }
        } finally {
            updatingSelector = false;
        }
    }

    private SbasCorrectionSnapshot resolveSelectedSnapshot() {
        if (prnSelectorCombo.getSelectedItem() instanceof PrnOption opt) {
            return opt.snapshot();
        }
        return activeCorrections;
    }

    private void updateHeaderSummaries() {
        String prefix = provenance.trainingScenario() ? "[TRAINING] " : (provenance.cached() ? "[Cached] " : "");
        if (currentMode == SbasIntegrityMode.NMEA_RECEIVER && nmeaLog != null) {
            sourceSubtitleLabel.setText(String.format(Locale.US,
                    "%sNMEA Receiver Log: %s (Q=%d%s)",
                    prefix,
                    nmeaLog.sourceName(),
                    nmeaLog.fixQuality(),
                    nmeaLog.isSbasFixActive() ? " SBAS" : ""));
            crcSummaryLabel.setText(String.format(Locale.US,
                    "NMEA Valid: %d | Rejected: %d | HDOP %.2f | \u03C3H %.2f m | \u03C3V %.2f m",
                    nmeaLog.validSentences(), nmeaLog.rejectedSentences(),
                    nmeaLog.hdop(), nmeaLog.sigmaHorizMeters(), nmeaLog.sigmaVertMeters()));
            crcSummaryLabel.setForeground(nmeaLog.rejectedSentences() > 0
                    ? new Color(0xFA, 0x8C, 0x16) : SbasTab.defaultForeground());

            StringBuilder mt = new StringBuilder("NMEA Sentences: ");
            if (nmeaLog.sentenceTypeCounts().isEmpty()) {
                mt.append("None");
            } else {
                boolean first = true;
                for (Map.Entry<String, Integer> e : nmeaLog.sentenceTypeCounts().entrySet()) {
                    if (!first) {
                        mt.append(" \u2022 ");
                    }
                    mt.append(e.getKey()).append(": ").append(e.getValue());
                    first = false;
                }
            }
            if (!nmeaLog.gbsFailedPrn().isBlank()) {
                mt.append(" \u2022 GBS Failed PRN: ").append(nmeaLog.gbsFailedPrn());
            }
            mtSummaryLabel.setText(mt.toString());
            mtSummaryLabel.setToolTipText(mt.toString());
            return;
        }

        if (allSnapshotsByPrn.isEmpty()) {
            sourceSubtitleLabel.setText(String.format(Locale.US,
                    "%sSource: %s (%s mode \u2014 load an EMS file or Training Scenario for DO-229 frames)",
                    prefix, provenance.correctionsSourceLabel(), currentMode.displayName()));
            crcSummaryLabel.setText("CRC-24Q Valid: 0 | Rejected: 0");
            crcSummaryLabel.setForeground(SbasTab.mutedForeground());
            mtSummaryLabel.setText("Message Types (MT 0..27): None (no decoded EMS stream active)");
            mtSummaryLabel.setToolTipText(null);
            return;
        }

        SbasCorrectionSnapshot sel = resolveSelectedSnapshot();
        int iodp = sel != null ? sel.iodp() : -1;
        int iodi = sel != null ? sel.iodi() : -1;
        sourceSubtitleLabel.setText(String.format(Locale.US,
                "%sSource: %s | GEO PRN %s | IODP %d / IODI %d",
                prefix,
                provenance.correctionsSourceLabel(),
                sel != null ? String.valueOf(sel.sbasPrn()) : "--",
                iodp,
                iodi));

        int valid = provenance.crcValidFrames();
        int rejected = provenance.crcRejectedFrames();
        crcSummaryLabel.setText(String.format(Locale.US,
                "CRC-24Q Valid: %d | Rejected: %d | Streams: %d GEO(s)",
                valid, rejected, allSnapshotsByPrn.size()));
        crcSummaryLabel.setForeground(rejected > 0 ? new Color(0xFA, 0x8C, 0x16) : new Color(0x3F, 0xBF, 0x6A));

        Map<Integer, Integer> combinedMts = new TreeMap<>();
        for (SbasCorrectionSnapshot snap : allSnapshotsByPrn.values()) {
            if (snap == null || snap.messageTypeCounts() == null) {
                continue;
            }
            for (Map.Entry<Integer, Integer> e : snap.messageTypeCounts().entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    combinedMts.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        StringBuilder mt = new StringBuilder("Message Types (MT 0..27): ");
        if (combinedMts.isEmpty()) {
            mt.append("None");
        } else {
            boolean first = true;
            for (Map.Entry<Integer, Integer> e : combinedMts.entrySet()) {
                if (!first) {
                    mt.append(" \u2022 ");
                }
                mt.append("MT ").append(e.getKey()).append(": ").append(e.getValue());
                first = false;
            }
        }
        mtSummaryLabel.setText(mt.toString());
        mtSummaryLabel.setToolTipText(mt.toString());
    }

    private void populateTablesForSnapshot(SbasCorrectionSnapshot snap) {
        if (snap == null) {
            correctionsTableModel.setRows(List.of());
            igpTableModel.setRows(List.of());
            return;
        }
        Set<String> prns = new LinkedHashSet<>();
        prns.addAll(snap.fastCorrections().keySet());
        prns.addAll(snap.longTermCorrections().keySet());

        List<CorrectionRow> rows = new ArrayList<>(prns.size());
        for (String prn : prns) {
            SbasFastCorrection fc = snap.fastCorrections().get(prn);
            SbasLongTermCorrection lt = snap.longTermCorrections().get(prn);
            double fcMeters = fc != null ? fc.fcMeters() : Double.NaN;
            int udrei = fc != null ? fc.udrei() : -1;
            double sigmaUdre = fc != null ? SbasProtectionLevelCalculator.udreSigmaMeters(fc.udrei()) : Double.NaN;
            int iodf = fc != null ? fc.iodf() : -1;

            double dx = lt != null ? lt.dxMeters() : Double.NaN;
            double dy = lt != null ? lt.dyMeters() : Double.NaN;
            double dz = lt != null ? lt.dzMeters() : Double.NaN;
            double daf0Ns = (lt != null && Double.isFinite(lt.daf0Sec())) ? lt.daf0Sec() * 1e9 : Double.NaN;
            int iode = lt != null ? lt.iode() : -1;

            String status;
            if (snap.mt0TestMode()) {
                status = "MT 0 (Excluded)";
            } else if (fc == null) {
                status = "LT only";
            } else if (fc.isDoNotUse()) {
                status = "Do Not Use (15)";
            } else if (fc.isNotMonitored()) {
                status = "Not Monitored (14)";
            } else {
                status = "Eligible";
            }
            rows.add(new CorrectionRow(prn, fcMeters, udrei, sigmaUdre, iodf, dx, dy, dz, daf0Ns, iode, status));
        }
        correctionsTableModel.setRows(rows);
        igpTableModel.setRows(snap.igpPoints());
    }

    private record CorrectionRow(
            String prnId,
            double fcMeters,
            int udrei,
            double sigmaUdreMeters,
            int iodf,
            double dxMeters,
            double dyMeters,
            double dzMeters,
            double daf0Ns,
            int iode,
            String status) {
    }

    private static final class CorrectionsTableModel extends AbstractTableModel {
        private static final String[] COLS = {
                "PRN", "FC (m)", "UDREI", "\u03C3_UDRE (m)", "IODF",
                "\u0394X (m)", "\u0394Y (m)", "\u0394Z (m)", "\u0394af0 (ns)", "IODE", "Status"
        };
        private List<CorrectionRow> rows = List.of();

        void setRows(List<CorrectionRow> next) {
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
                case 1, 3, 5, 6, 7, 8 -> Double.class;
                case 2, 4, 9 -> Integer.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            CorrectionRow r = rows.get(row);
            return switch (col) {
                case 0 -> r.prnId();
                case 1 -> r.fcMeters();
                case 2 -> r.udrei();
                case 3 -> r.sigmaUdreMeters();
                case 4 -> r.iodf();
                case 5 -> r.dxMeters();
                case 6 -> r.dyMeters();
                case 7 -> r.dzMeters();
                case 8 -> r.daf0Ns();
                case 9 -> r.iode();
                case 10 -> r.status();
                default -> "";
            };
        }
    }

    private static final class IgpTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Band", "Lat", "Lon", "Delay m", "GIVEI", "\u03C3_GIVE"};
        private List<SbasIgpPoint> rows = List.of();

        void setRows(List<SbasIgpPoint> next) {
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
                case 0, 4 -> Integer.class;
                case 1, 2, 3, 5 -> Double.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            SbasIgpPoint p = rows.get(row);
            double var = SbasProtectionLevelCalculator.giveVarianceMeters2(p.givei());
            double sigmaGive = Double.isFinite(var) ? Math.sqrt(var) : Double.NaN;
            return switch (col) {
                case 0 -> p.band();
                case 1 -> p.latDeg();
                case 2 -> p.lonDeg();
                case 3 -> p.verticalDelayMeters();
                case 4 -> p.givei();
                case 5 -> sigmaGive;
                default -> "";
            };
        }
    }

    private static final class EligibilityRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (!isSelected && value instanceof String s) {
                if ("Eligible".equals(s)) {
                    setForeground(new Color(0x3F, 0xBF, 0x6A));
                } else if (s.contains("MT 0") || s.contains("Do Not Use")) {
                    setForeground(new Color(0xE5, 0x48, 0x4D));
                } else {
                    setForeground(new Color(0xFA, 0x8C, 0x16));
                }
            }
            return this;
        }
    }
}

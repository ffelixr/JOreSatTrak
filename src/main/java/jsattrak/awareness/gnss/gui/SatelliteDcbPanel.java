package jsattrak.awareness.gnss.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.ionosphere.SatelliteDcbEntry;

/**
 * Filterable IONEX satellite Differential Code Bias ({@code P1-P2}) table with signed horizontal
 * bias bars and explicit DCB source provenance subtitle.
 */
public class SatelliteDcbPanel extends JPanel {

    private final JLabel sourceSubtitleLabel;
    private final JTextField searchField;
    private final JComboBox<String> constellationCombo;
    private final DcbTableModel tableModel = new DcbTableModel();
    private final JTable dcbTable;
    private final JLabel emptyNoteLabel;

    private List<SatelliteDcbEntry> allDcbs = List.of();
    private double maxAbsBiasNs = 10.0;

    public SatelliteDcbPanel() {
        super(new BorderLayout(4, 4));
        setBorder(new EmptyBorder(4, 4, 4, 4));

        JPanel topStack = new JPanel(new BorderLayout(4, 4));
        topStack.setOpaque(false);

        sourceSubtitleLabel = new JLabel("DCB Source: None");
        sourceSubtitleLabel.setFont(sourceSubtitleLabel.getFont().deriveFont(10.5f));
        sourceSubtitleLabel.setForeground(mutedForeground());

        JPanel filterBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        filterBar.setOpaque(false);
        searchField = new JTextField(10);
        searchField.setToolTipText("Filter satellite PRN (e.g., G01, E11)");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) { applyFilter(); }
            @Override
            public void removeUpdate(DocumentEvent e) { applyFilter(); }
            @Override
            public void changedUpdate(DocumentEvent e) { applyFilter(); }
        });

        constellationCombo = new JComboBox<>(new String[]{"All", "GPS", "Galileo", "GLONASS", "BeiDou", "QZSS"});
        constellationCombo.addActionListener(e -> applyFilter());

        filterBar.add(new JLabel("Search PRN:"));
        filterBar.add(searchField);
        filterBar.add(new JLabel("System:"));
        filterBar.add(constellationCombo);

        topStack.add(sourceSubtitleLabel, BorderLayout.NORTH);
        topStack.add(filterBar, BorderLayout.SOUTH);
        add(topStack, BorderLayout.NORTH);

        dcbTable = new JTable(tableModel);
        dcbTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        dcbTable.setRowHeight(21);
        TableRowSorter<DcbTableModel> sorter = new TableRowSorter<>(tableModel);
        Comparator<Double> numCmp = Comparator.comparingDouble(d -> d != null && Double.isFinite(d) ? d : Double.NEGATIVE_INFINITY);
        sorter.setComparator(2, numCmp);
        sorter.setComparator(3, numCmp);
        sorter.setComparator(4, numCmp);
        sorter.setComparator(5, numCmp);
        dcbTable.setRowSorter(sorter);

        dcbTable.getColumnModel().getColumn(2).setCellRenderer(new NumericCellRenderer("%.2f"));
        dcbTable.getColumnModel().getColumn(3).setCellRenderer(new NumericCellRenderer("%+.2f"));
        dcbTable.getColumnModel().getColumn(4).setCellRenderer(new NumericCellRenderer("%.3f"));
        dcbTable.getColumnModel().getColumn(5).setCellRenderer(new SignedBarCellRenderer());

        JScrollPane scroll = new JScrollPane(dcbTable);
        scroll.setPreferredSize(new Dimension(380, 260));
        add(scroll, BorderLayout.CENTER);

        emptyNoteLabel = new JLabel(
                "No satellite DCBs loaded (GloTEC & SWPC omit DCBs — select CODE/IGS IONEX, load local IONEX, or load a Training Scenario)");
        emptyNoteLabel.setFont(emptyNoteLabel.getFont().deriveFont(10.5f));
        emptyNoteLabel.setForeground(mutedForeground());
        add(emptyNoteLabel, BorderLayout.SOUTH);
    }

    public void setDcbs(List<SatelliteDcbEntry> dcbs, String sourceLabel) {
        this.allDcbs = dcbs != null ? List.copyOf(dcbs) : List.of();
        double maxAbs = 1.0;
        for (SatelliteDcbEntry e : this.allDcbs) {
            if (Double.isFinite(e.biasNs())) {
                maxAbs = Math.max(maxAbs, Math.abs(e.biasNs()));
            }
        }
        this.maxAbsBiasNs = maxAbs;

        String safeSrc = (sourceLabel != null && !sourceLabel.isBlank()) ? sourceLabel : "None";
        sourceSubtitleLabel.setText(String.format(Locale.US,
                "DCB Source: %s (%d SVs \u2022 P1\u2013P2 Inter-Frequency Bias)",
                safeSrc, this.allDcbs.size()));
        sourceSubtitleLabel.setToolTipText(sourceSubtitleLabel.getText());
        emptyNoteLabel.setVisible(this.allDcbs.isEmpty());
        applyFilter();
    }

    public JTable getDcbTable() {
        return dcbTable;
    }

    public JTextField getSearchField() {
        return searchField;
    }

    public JComboBox<String> getConstellationCombo() {
        return constellationCombo;
    }

    public JLabel getSourceSubtitleLabel() {
        return sourceSubtitleLabel;
    }

    private void applyFilter() {
        String query = searchField.getText() != null ? searchField.getText().trim().toUpperCase(Locale.US) : "";
        String sysFilter = (String) constellationCombo.getSelectedItem();

        List<SatelliteDcbEntry> filtered = new ArrayList<>();
        for (SatelliteDcbEntry e : allDcbs) {
            if (!query.isEmpty() && !e.prnId().toUpperCase(Locale.US).contains(query)) {
                continue;
            }
            if (sysFilter != null && !"All".equals(sysFilter)) {
                String sysName = e.constellation() != null ? e.constellation().getDisplayName() : "";
                if (!sysFilter.equalsIgnoreCase(sysName)) {
                    continue;
                }
            }
            filtered.add(e);
        }
        tableModel.setRows(filtered);
    }

    private static final class DcbTableModel extends AbstractTableModel {
        private static final String[] COLS = {"PRN", "Sys", "Bias ns", "Range m", "RMS ns", "Signed Bar"};
        private List<SatelliteDcbEntry> rows = List.of();

        void setRows(List<SatelliteDcbEntry> rows) {
            this.rows = rows != null ? List.copyOf(rows) : List.of();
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
                case 2, 3, 4, 5 -> Double.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int col) {
            SatelliteDcbEntry e = rows.get(row);
            return switch (col) {
                case 0 -> e.prnId();
                case 1 -> e.constellation() != null ? e.constellation().getDisplayName() : "—";
                case 2 -> e.biasNs();
                case 3 -> e.biasMeters();
                case 4 -> e.rmsNs();
                case 5 -> e.biasNs();
                default -> "";
            };
        }
    }

    private static final class NumericCellRenderer extends DefaultTableCellRenderer {
        private final String pattern;

        NumericCellRenderer(String pattern) {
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

    private final class SignedBarCellRenderer extends DefaultTableCellRenderer {
        private double value = Double.NaN;

        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object val, boolean isSelected, boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, "", isSelected, hasFocus, row, column);
            this.value = (val instanceof Number n) ? n.doubleValue() : Double.NaN;
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (!Double.isFinite(value)) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                int midX = w / 2;
                Color axis = mutedForeground();
                g2.setColor(new Color(axis.getRed(), axis.getGreen(), axis.getBlue(), 130));
                g2.drawLine(midX, 2, midX, h - 2);

                double norm = Math.max(-1.0, Math.min(1.0, value / Math.max(0.1, maxAbsBiasNs)));
                int barLen = (int) Math.round(Math.abs(norm) * Math.max(4, midX - 4));
                if (barLen > 0) {
                    Color barColor = value >= 0.0
                            ? new Color(245, 130, 32, 200)
                            : new Color(56, 132, 244, 200);
                    g2.setColor(barColor);
                    int bx = value >= 0.0 ? midX : (midX - barLen);
                    g2.fillRect(bx, 4, barLen, Math.max(4, h - 8));
                }
            } finally {
                g2.dispose();
            }
        }
    }

    private static Color mutedForeground() {
        Color c = UIManager.getColor("Label.disabledForeground");
        return c != null ? c : new Color(145, 152, 165);
    }
}

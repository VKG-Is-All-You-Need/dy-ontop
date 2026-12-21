package it.unibz.inf.ontop.studio;

import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.LinkedHashSet;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioKnowledgeReviewPanel extends JPanel {
    private final Set<String> included = new LinkedHashSet<>();

    StudioKnowledgeReviewPanel(StudioKnowledgeReview.Plan plan, ResourceBundle words, boolean graph) {
        setLayout(new BorderLayout(0, 9));
        background(this, PANEL);
        plan.choices.forEach(item -> included.add(item.id));
        var instructions = paragraph(String.format(words.getString(graph ? "knowledge.graph.summary" : "knowledge.document.summary"),
                plan.sourceSize, plan.choices.size())
                + (plan.limited ? "\n" + words.getString("knowledge.limited") : ""), MUTED);
        add(instructions, BorderLayout.NORTH);

        var labels = new String[]{words.getString("knowledge.include"), words.getString("knowledge.item"),
                words.getString("knowledge.alignment")};
        var proposals = new JTable(new AbstractTableModel() {
            @Override public int getRowCount() { return plan.choices.size(); }
            @Override public int getColumnCount() { return labels.length; }
            @Override public String getColumnName(int column) { return labels[column]; }
            @Override public Class<?> getColumnClass(int column) { return column == 0 ? Boolean.class : String.class; }
            @Override public boolean isCellEditable(int row, int column) { return column == 0; }
            @Override public Object getValueAt(int row, int column) {
                var item = plan.choices.get(row);
                if (column == 0) return included.contains(item.id);
                return column == 1 ? item.item : item.alignment;
            }
            @Override public void setValueAt(Object value, int row, int column) {
                var item = plan.choices.get(row);
                if (Boolean.TRUE.equals(value)) {
                    included.addAll(item.requires);
                    included.add(item.id);
                } else {
                    included.remove(item.id);
                    plan.choices.stream().filter(dependent -> dependent.requires.contains(item.id))
                            .forEach(dependent -> included.remove(dependent.id));
                }
                fireTableRowsUpdated(0, plan.choices.size() - 1);
            }
        });
        proposals.setName("studio.knowledge.choices");
        proposals.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        proposals.setRowHeight(28);
        proposals.getColumnModel().getColumn(0).setMaxWidth(64);
        proposals.getColumnModel().getColumn(1).setPreferredWidth(240);
        proposals.getColumnModel().getColumn(2).setPreferredWidth(340);
        proposals.getTableHeader().setReorderingAllowed(false);
        var quote = text();
        quote.setName("studio.knowledge.evidence");
        proposals.getSelectionModel().addListSelectionListener(event -> {
            int selected = proposals.getSelectedRow();
            if (selected >= 0) {
                quote.setText(plan.choices.get(selected).evidence);
                quote.setCaretPosition(0);
            }
        });

        var excerpts = text();
        excerpts.setText(plan.evidence.stream().map(section -> section.source + " · " + section.location + "\n" + section.text)
                .collect(Collectors.joining("\n\n")));
        excerpts.setCaretPosition(0);
        var tabs = new JTabbedPane();
        if (plan.choices.isEmpty()) {
            add(paragraph(words.getString("knowledge.noMatches"), MUTED), BorderLayout.SOUTH);
        } else {
            proposals.setRowSelectionInterval(0, 0);
            var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, scroll(proposals), scroll(quote));
            split.setResizeWeight(0.67);
            tabs.addTab(words.getString("knowledge.proposals"), split);
        }
        tabs.addTab(words.getString("knowledge.sources"), scroll(excerpts));
        tabs.setPreferredSize(new Dimension(780, 400));
        add(tabs, BorderLayout.CENTER);
    }

    Set<String> selected() { return Set.copyOf(included); }

    private static JTextArea text() {
        var area = new JTextArea();
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(pad(9, 12));
        background(area, INSET);
        foreground(area, TEXT);
        return area;
    }
}

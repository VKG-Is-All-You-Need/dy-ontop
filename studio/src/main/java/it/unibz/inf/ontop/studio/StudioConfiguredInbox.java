package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;

import javax.swing.JButton;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.ResourceBundle;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioConfiguredInbox extends JPanel {
    private final StudioWorkspaceSession owner;
    private final StudioBusinessClient client;
    private final StudioBusinessAction action;
    private final ResourceBundle words;
    private final JLabel heading = label("", 27f, Font.BOLD, TEXT);
    private final JLabel subtitle = label("", 14f, Font.PLAIN, MUTED);
    private final JLabel count = label("", 12f, Font.BOLD, ACCENT);
    private final JLabel selectedTitle = label("", 20f, Font.BOLD, TEXT);
    private final JTextArea selectionStatus = paragraph("", MUTED);
    private final JTextArea receipt = paragraph("", ACCENT);
    private final JTextArea queueStatus = paragraph("", MUTED);
    private final JPanel fields = new DetailFields();
    private final CardLayout contentLayout = new CardLayout();
    private final JPanel content = panel(contentLayout, BASE);
    private final JTable table;
    private final DefaultTableModel model;
    private final JComboBox<String> filter;
    private final JButton refresh;
    private final JButton previous;
    private final JButton next;
    private final JButton setup;
    private final JButton openAction;
    private final JButton connect;
    private final JLabel startTitle;
    private final JTextArea startGuide;
    private final List<JsonNode> rows = new ArrayList<>();
    private final List<JsonNode> visible = new ArrayList<>();
    private StudioProject project;
    private int page;
    private boolean hasNext;
    private boolean drawing;
    private boolean detailReady;
    private boolean queueReady;
    private boolean queueFailed;
    private boolean serviceUnavailable;

    StudioConfiguredInbox(StudioWorkspaceSession owner, StudioBusinessClient client) {
        super(new BorderLayout(0, 13));
        this.owner = owner;
        this.client = client;
        action = new StudioBusinessAction(owner, client);
        words = ResourceBundle.getBundle("dyontop.studio.configured-inbox", owner.text.locale(),
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        filter = new JComboBox<>(new String[]{t("filter.available"), t("filter.all")});
        refresh = button("studio.business.refresh", t("refresh"), false);
        previous = button("studio.business.previous", t("previous"), false);
        next = button("studio.business.next", t("next"), false);
        setup = button("studio.business.setup", t("setup"), false);
        openAction = button("studio.business.openAction", t("action"), true);
        connect = button("studio.business.start", t("start.connect"), true);
        startTitle = label(t("start.title"), 23f, Font.BOLD, TEXT);
        startGuide = paragraph(t("start.guide"), MUTED);
        model = new DefaultTableModel(new String[]{t("object"), t("availability")}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        table = new JTable(model);
        table.setName("studio.business.queue");
        table.setRowHeight(31);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(300);
        table.getColumnModel().getColumn(1).setPreferredWidth(145);
        filter.setName("studio.business.filter");
        filter.getAccessibleContext().setAccessibleName(t("filter"));
        selectionStatus.setName("studio.business.selectionStatus");
        queueStatus.setName("studio.business.queueStatus");
        receipt.setName("studio.business.receipt");
        receipt.setFocusable(true);

        background(this, BASE);
        setBorder(pad(16, 18));
        var header = panel(new BorderLayout(12, 0), BASE);
        var titles = vertical(BASE);
        stacked(titles, heading, 5);
        stacked(titles, subtitle, 0);
        header.add(titles, BorderLayout.CENTER);
        var setupBar = panel(new FlowLayout(FlowLayout.TRAILING, 0, 0), BASE);
        setupBar.add(setup);
        header.add(setupBar, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        var queue = queuePanel();
        queue.setMinimumSize(new Dimension(185, 0));
        var detail = detailPanel();
        detail.setMinimumSize(new Dimension(155, 0));
        var body = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, queue, detail);
        body.setName("studio.business.split");
        body.setResizeWeight(.64);
        body.setDividerSize(9);
        body.setContinuousLayout(true);
        body.setBorder(null);
        content.add(body, "queue");
        content.add(startPanel(), "start");
        add(content, BorderLayout.CENTER);

        setup.addActionListener(event -> owner.navigate("setup"));
        refresh.addActionListener(event -> load(page, selectedIri()));
        previous.addActionListener(event -> load(page - 1, ""));
        next.addActionListener(event -> load(page + 1, ""));
        filter.addActionListener(event -> drawRows(selectedIri()));
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!drawing && !event.getValueIsAdjusting()) loadDetails();
        });
        openAction.addActionListener(event -> openAction());
        drawRows("");
    }

    private JPanel startPanel() {
        var shell = panel(new java.awt.GridBagLayout(), BASE);
        var card = vertical(PANEL);
        card.setPreferredSize(new Dimension(400, 204));
        card.setBorder(outline(23, 24));
        stacked(card, startTitle, 12);
        startGuide.setRows(3);
        stacked(card, startGuide, 14);
        var actions = panel(new FlowLayout(FlowLayout.LEADING, 8, 0), PANEL);
        connect.addActionListener(event -> owner.connectOrConfigure());
        var sample = button("studio.business.sample", t("start.sample"), false);
        sample.addActionListener(event -> owner.navigate("orders"));
        actions.add(connect);
        actions.add(sample);
        stacked(card, actions, 0);
        shell.add(card);
        return shell;
    }

    private JPanel queuePanel() {
        var queue = panel(new BorderLayout(0, 7), PANEL);
        queue.setBorder(outline(10, 12));
        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0), PANEL);
        controls.add(filter);
        controls.add(refresh);
        queue.add(controls, BorderLayout.NORTH);
        queue.add(scroll(table), BorderLayout.CENTER);

        var footer = panel(new BorderLayout(6, 4), PANEL);
        var paging = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0), PANEL);
        paging.add(previous);
        paging.add(next);
        footer.add(queueStatus, BorderLayout.NORTH);
        footer.add(count, BorderLayout.CENTER);
        footer.add(paging, BorderLayout.EAST);
        queue.add(footer, BorderLayout.SOUTH);
        return queue;
    }

    private JPanel detailPanel() {
        var detail = panel(new BorderLayout(0, 7), PANEL);
        detail.setName("studio.business.detail");
        detail.setPreferredSize(new Dimension(338, 0));
        detail.setBorder(outline(10, 12));
        var header = vertical(PANEL);
        stacked(header, selectedTitle, 5);
        stacked(header, selectionStatus, 0);
        detail.add(header, BorderLayout.NORTH);
        fields.setBorder(pad(12, 12));
        detail.add(scroll(fields), BorderLayout.CENTER);
        var footer = vertical(PANEL);
        stacked(footer, openAction, 10);
        stacked(footer, receipt, 0);
        detail.add(footer, BorderLayout.SOUTH);
        return detail;
    }

    void open(StudioProject configuration) {
        boolean changed = !Objects.equals(project, configuration);
        project = configuration;
        heading.setText(project == null ? t("title") : project.name());
        subtitle.setText(project == null ? t("setup.required") : t("subtitle", project.objectLabel(), project.actionLabel()));
        subtitle.setVisible(project != null);
        setup.setVisible(project != null);
        contentLayout.show(content, project == null ? "start" : "queue");
        openAction.setText(project == null ? t("action") : project.actionLabel());
        if (changed) {
            page = 0;
            rows.clear();
            hasNext = false;
            queueReady = false;
            queueFailed = false;
            serviceUnavailable = false;
            receipt.setText("");
            drawRows("");
        }
        if (project != null && (!queueReady || queueFailed || serviceUnavailable)) load(page, selectedIri());
    }

    void updateControls() {
        boolean idle = !owner.busy();
        boolean configured = project != null;
        setup.setEnabled(idle);
        connect.setEnabled(idle);
        refresh.setEnabled(idle && configured);
        previous.setEnabled(idle && configured && page > 0);
        next.setEnabled(idle && configured && hasNext);
        table.setEnabled(idle && configured);
        filter.setEnabled(idle && configured);
        JsonNode row = selected();
        openAction.setEnabled(idle && queueReady && !queueFailed && detailReady && row != null && available(row));
    }

    boolean canClose() { return action.canClose(); }

    void requireConnection(boolean saved) {
        startTitle.setText(saved ? t("start.reconnectTitle") : t("start.title"));
        startGuide.setText(saved ? t("start.reconnectGuide") : t("start.guide"));
        connect.setText(saved ? t("start.reconnect") : t("start.connect"));
    }

    void refresh() { if (project != null) load(page, selectedIri()); }

    void showAll(boolean all) { filter.setSelectedIndex(all ? 1 : 0); }

    private void load(int targetPage, String selection) {
        if (project == null || owner.busy()) return;
        owner.work(t("loading"), trace -> client.queue(project, targetPage, trace), false, result -> {
            if (!result.path("ok").asBoolean()) {
                queueFailed = true;
                queueStatus.setText(t("load.failed"));
                queueStatus.setVisible(true);
                owner.message(t("load.failed"), true);
                updateControls();
                return;
            }
            if (targetPage > 0 && result.path("rows").isEmpty()) {
                load(targetPage - 1, selection);
                return;
            }
            page = targetPage;
            rows.clear();
            result.path("rows").forEach(rows::add);
            hasNext = result.path("hasNext").asBoolean();
            queueReady = true;
            queueFailed = false;
            serviceUnavailable = result.path("serviceUnavailable").asBoolean();
            drawRows(selection);
        });
    }

    private void drawRows(String selection) {
        drawing = true;
        table.clearSelection();
        model.setRowCount(0);
        visible.clear();
        for (JsonNode row : rows) {
            if (filter.getSelectedIndex() == 0 && !available(row)) continue;
            visible.add(row);
            model.addRow(new String[]{title(row), availability(row)});
            if (row.path("iri").asText().equals(selection))
                table.setRowSelectionInterval(visible.size() - 1, visible.size() - 1);
        }
        drawing = false;
        count.setText(queueReady ? t("page", page + 1, visible.size(), rows.size()) : "");
        count.setToolTipText(count.getText());
        if (project == null) queueStatus.setText("");
        else if (queueFailed) queueStatus.setText(t("load.failed"));
        else if (!queueReady) queueStatus.setText(t("loading"));
        else if (serviceUnavailable) queueStatus.setText(t("service.unavailable"));
        else if (rows.isEmpty()) queueStatus.setText(t("empty"));
        else if (visible.isEmpty()) queueStatus.setText(t("empty.available"));
        else queueStatus.setText("");
        queueStatus.setVisible(!queueStatus.getText().isEmpty());
        loadDetails();
    }

    private void loadDetails() {
        JsonNode row = selected();
        fields.removeAll();
        detailReady = false;
        selectedTitle.setText(row == null ? t("detail") : title(row));
        selectedTitle.setToolTipText(row == null ? null : title(row));
        selectionStatus.setText(row == null ? t("detail.prompt") : detailAvailability(row));
        updateFields();
        updateControls();
        if (row == null) {
            if (queueReady && !queueFailed) owner.message(t(serviceUnavailable ? "service.unavailable" : "loaded"), serviceUnavailable);
            return;
        }
        owner.work(t("detail.loading"), trace -> client.details(project, row.path("iri").asText(), trace), false, result -> {
            if (!result.path("ok").asBoolean()) {
                selectionStatus.setText(t("detail.failed"));
                owner.message(t("detail.failed"), true);
                return;
            }
            String title = result.path("title").asText("");
            if (!title.isBlank()) {
                selectedTitle.setText(title);
                selectedTitle.setToolTipText(title);
            }
            for (JsonNode field : result.path("fields")) {
                String caption = field.path("label").asText("");
                if (caption.isBlank()) caption = localName(field.path("iri").asText());
                if (caption.isBlank()) caption = t("attribute");
                var property = label(caption, 12f, Font.BOLD, MUTED);
                var value = paragraph(fieldValue(field.path("value"), field.path("kind").asText()), TEXT);
                value.setFocusable(true);
                property.setLabelFor(value);
                stacked(fields, property, 3);
                stacked(fields, value, 12);
            }
            if (result.path("fields").isEmpty()) stacked(fields, paragraph(t("detail.empty"), MUTED), 0);
            detailReady = true;
            updateFields();
            SwingUtilities.invokeLater(() -> fields.scrollRectToVisible(new Rectangle(0, 0, 1, 1)));
            updateControls();
            if (!queueFailed)
                owner.message(t(serviceUnavailable ? "service.unavailable" : "loaded"), serviceUnavailable);
        });
    }

    private void updateFields() {
        fields.revalidate();
        fields.repaint();
    }

    private String fieldValue(JsonNode value, String kind) {
        if (value.isMissingNode() || value.isNull()) return t("unknown");
        if (value.isArray()) {
            var items = new ArrayList<String>();
            value.forEach(item -> items.add(fieldValue(item, kind)));
            return String.join(", ", items);
        }
        if (value.isObject()) {
            String display = value.path("label").asText("");
            return display.isBlank() ? fieldValue(value.path("value"), value.path("kind").asText(kind)) : display;
        }
        String display = value.asText();
        if (kind.equalsIgnoreCase("iri") || kind.equalsIgnoreCase("uri")) return localName(display);
        return display;
    }

    private void openAction() {
        JsonNode row = selected();
        if (row == null || !openAction.isEnabled()) return;
        action.open(project, row.path("iri").asText(), selectedTitle.getText(), row.path("suggestion"), result -> {
            if (result.path("ok").asBoolean()) {
                String id = result.path("executionId").asText("");
                receipt.setText(id.isBlank() ? t("receipt.success", title(row)) : t("receipt.id", title(row), id));
            } else {
                receipt.setText(result.path("stale").asBoolean() ? t("receipt.stale") : t("receipt.rejected"));
            }
            load(page, row.path("iri").asText());
        });
    }

    private JsonNode selected() {
        int index = table.getSelectedRow();
        return index < 0 || index >= visible.size() ? null : visible.get(index);
    }

    private String selectedIri() {
        JsonNode row = selected();
        return row == null ? "" : row.path("iri").asText();
    }

    private boolean available(JsonNode row) {
        String status = row.path("availability").asText();
        return status.equals("READY") || status.equals("INPUT_REQUIRED");
    }

    private String availability(JsonNode row) {
        switch (row.path("availability").asText()) {
            case "READY": return t("status.ready");
            case "INPUT_REQUIRED": return t("status.input");
            case "BLOCKED": return t("status.blocked");
            default: return t("status.unavailable");
        }
    }

    private String detailAvailability(JsonNode row) {
        if (row.path("availability").asText().equals("BLOCKED")) {
            String message = row.path("suggestion").path("message").asText();
            String prefix = "Action precondition failed: ";
            if (message.startsWith(prefix)) {
                String rule = message.substring(prefix.length()).strip();
                if (rule.matches("[\\p{L}\\p{N} _-]{1,100}")) return t("status.rule", rule);
            }
        }
        return availability(row);
    }

    private String title(JsonNode row) {
        String title = row.path("title").asText("");
        if (title.isBlank()) title = localName(row.path("iri").asText());
        return title.isBlank() ? t("object") : title;
    }

    private String localName(String iri) {
        int separator = Math.max(iri.lastIndexOf('#'), Math.max(iri.lastIndexOf('/'), iri.lastIndexOf(':')));
        return iri.substring(separator + 1);
    }

    private String t(String key, Object... values) {
        return String.format(owner.text.locale(), words.getString(key), values);
    }

    private static final class DetailFields extends JPanel implements Scrollable {
        private DetailFields() {
            background(this, INSET);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 20; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(20, visible.height - 20);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}

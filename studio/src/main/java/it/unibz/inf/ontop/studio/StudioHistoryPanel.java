package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.ButtonGroup;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JToggleButton;
import javax.swing.ListSelectionModel;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ResourceBundle;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Native timeline for local configuration versions and authorized Action receipts. */
final class StudioHistoryPanel extends JPanel {
    private static final int PAGE_SIZE = 25;
    static final Pattern EXECUTION = Pattern.compile("[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}");
    private final StudioWorkspaceSession owner;
    private final ResourceBundle words;
    private final DefaultListModel<JsonNode> rows = new DefaultListModel<>();
    private final JList<JsonNode> timeline = new JList<>(rows);
    private final JTextPane detail = new JTextPane();
    private final JTextField lookup = new JTextField(19);
    private final JToggleButton versions;
    private final JToggleButton audit;
    private final JButton refresh;
    private final JButton previous;
    private final JButton next;
    private final JButton save;
    private final JButton restore;
    private final JButton create;
    private final JButton open;
    private final JButton find;
    private boolean showingAudit;
    private boolean hasMore;
    private int offset;
    private String requestedId = "";
    private StudioProject authorizedSource;
    private StudioActions auditClient;

    StudioHistoryPanel(StudioWorkspaceSession owner) {
        super(new BorderLayout(0, 12));
        this.owner = owner;
        words = ResourceBundle.getBundle("dyontop.studio.history", owner.text.locale());
        setName("studio.history");
        setBorder(pad(16, 18));
        background(this, BASE);

        var heading = panel(new BorderLayout(0, 8), BASE);
        heading.add(label(t("title"), 25, Font.BOLD, TEXT), BorderLayout.NORTH);
        var switcher = panel(new FlowLayout(FlowLayout.LEADING, 5, 0), BASE);
        versions = toggle("versions", switcher);
        audit = toggle("audit", switcher);
        var modes = new ButtonGroup();
        modes.add(versions);
        modes.add(audit);
        versions.setSelected(true);
        versions.addActionListener(event -> select(false, ""));
        audit.addActionListener(event -> select(true, ""));
        heading.add(switcher, BorderLayout.CENTER);
        add(heading, BorderLayout.NORTH);

        timeline.setName("studio.history.timeline");
        timeline.getAccessibleContext().setAccessibleName(t("timeline"));
        timeline.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        timeline.setFixedCellHeight(54);
        timeline.setToolTipText("");
        var rowView = vertical(PANEL);
        var rowTitle = label("", 14f, Font.BOLD, TEXT);
        var rowSubtitle = label("", 12f, Font.PLAIN, MUTED);
        stacked(rowView, rowTitle, 2);
        stacked(rowView, rowSubtitle, 0);
        timeline.setCellRenderer((list, row, index, selected, focused) -> {
            rowTitle.setText(showingAudit ? auditTitle(row) : eventName(row));
            String time = when(row.path("recordedAt").asText());
            rowSubtitle.setText(showingAudit ? time + "  ·  " + auditStatus(row) : time);
            rowView.setToolTipText(rowTitle.getText() + "  ·  " + rowSubtitle.getText());
            background(rowView, selected ? ACTIVE : PANEL);
            foreground(rowTitle, TEXT);
            foreground(rowSubtitle, MUTED);
            rowView.setBorder(outline(6, 11, focused ? BLUE : selected ? ACTIVE : PANEL));
            return rowView;
        });
        timeline.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && timeline.getSelectedValue() != null) inspectSelection();
            updateControls();
        });
        detail.setName("studio.history.detail");
        detail.getAccessibleContext().setAccessibleName(t("detail"));
        detail.setEditable(false);
        detail.setFocusable(true);
        background(detail, PANEL);
        foreground(detail, TEXT);
        detail.setBorder(pad(15, 16));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scroll(timeline), scroll(detail));
        split.setBorder(outline(0, 0));
        split.getLeftComponent().setMinimumSize(new Dimension(152, 0));
        split.getRightComponent().setMinimumSize(new Dimension(185, 0));
        split.setDividerLocation(303);
        add(split, BorderLayout.CENTER);

        var toolbar = panel(new FlowLayout(FlowLayout.LEADING, 6, 6), PANEL);
        refresh = addButton(toolbar, "refresh", () -> load(offset));
        previous = addButton(toolbar, "previous", () -> load(Math.max(0, offset - PAGE_SIZE)));
        next = addButton(toolbar, "next", () -> load(offset + PAGE_SIZE));
        save = addButton(toolbar, "save", owner::saveProjectVersion);
        restore = addButton(toolbar, "restore", () -> {
            var selected = timeline.getSelectedValue();
            if (selected != null) owner.restoreProjectVersion(selected.path("revision").asText());
        });
        create = addButton(toolbar, "create", owner::createHistoryProject);
        open = addButton(toolbar, "open", owner::openHistoryProject);
        lookup.setName("studio.history.executionId");
        lookup.putClientProperty("JTextField.placeholderText", t("lookup"));
        lookup.getAccessibleContext().setAccessibleName(t("lookup"));
        lookup.addActionListener(event -> findReceipt());
        toolbar.add(lookup);
        find = addButton(toolbar, "find", this::findReceipt);
        // Keep controls visible when this workspace is docked in a narrow split.
        var strip = scroll(toolbar);
        strip.setVerticalScrollBarPolicy(javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        strip.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        add(strip, BorderLayout.SOUTH);
        updateControls();
    }

    private JToggleButton toggle(String key, JPanel parent) {
        var control = new JToggleButton(t(key));
        control.setName("studio.history." + key);
        parent.add(control);
        return control;
    }

    private JButton addButton(JPanel parent, String key, Runnable work) {
        var control = button("studio.history." + key, t(key), false);
        control.addActionListener(event -> work.run());
        parent.add(control);
        return control;
    }

    void select(boolean audits, String id) {
        showingAudit = audits;
        requestedId = id;
        lookup.setText(id);
        (audits ? audit : versions).setSelected(true);
        if (owner.window().isVisible(owner.id, "history") && !owner.busy()) shown();
    }

    void reset() {
        authorizedSource = null;
        auditClient = null;
        requestedId = "";
        lookup.setText("");
        rows.clear();
        hasMore = false;
        offset = 0;
        showDetail("");
        updateControls();
    }

    void shown() { load(0); }

    void versionChanged() {
        if (!showingAudit && owner.window().isVisible(owner.id, "history")) load(0);
    }

    void updateControls() {
        boolean ready = !owner.busy();
        boolean attached = owner.historyProject() != null;
        for (JComponent control : new JComponent[]{audit, versions, refresh, timeline, lookup, find, open, create}) {
            control.setEnabled(ready);
        }
        previous.setEnabled(ready && offset > 0);
        next.setEnabled(ready && hasMore);
        save.setVisible(!showingAudit && attached);
        restore.setVisible(!showingAudit && attached);
        save.setEnabled(ready && attached);
        restore.setEnabled(ready && timeline.getSelectedValue() != null);
        create.setVisible(!showingAudit && !attached);
        open.setVisible(!showingAudit && !attached);
        lookup.setVisible(showingAudit);
        find.setVisible(showingAudit);
    }

    private void load(int start) {
        offset = start;
        rows.clear();
        hasMore = false;
        showDetail(t("loading"));
        if (!showingAudit) {
            var project = owner.historyProject();
            if (project == null) { showDetail(t("noProject")); return; }
            owner.work(t("loading"), () -> project.history(PAGE_SIZE, start), false, result -> {
                if (received(result)) fill(result.path("versions"), result.path("hasMore").asBoolean());
            });
            return;
        }
        var service = service();
        if (service == null) return;
        String id = requestedId;
        requestedId = "";
        owner.work(t("loading"), () -> service.inspect("history", JSON.createObjectNode().put("limit", PAGE_SIZE)
                .put("offset", start)), false, result -> {
            if (result.path("ok").asBoolean()) {
                received(result);
                var entries = result.path("response");
                fill(entries, entries.size() == PAGE_SIZE, id);
            } else if (id.isBlank()) received(result);
            if (!id.isBlank() && receiptIndex(id) < 0) readReceipt(service, id);
        });
    }

    private void fill(JsonNode entries, boolean more) {
        fill(entries, more, "");
    }

    private void fill(JsonNode entries, boolean more, String id) {
        hasMore = more;
        entries.forEach(rows::addElement);
        if (id.isBlank()) {
            if (rows.isEmpty()) showDetail(t("empty"));
            else timeline.setSelectedIndex(0);
        } else {
            int index = receiptIndex(id);
            if (index >= 0) {
                timeline.setSelectedIndex(index);
                timeline.ensureIndexIsVisible(index);
            }
        }
        updateControls();
    }

    private void inspectSelection() {
        var item = timeline.getSelectedValue();
        if (showingAudit) {
            showRecord(auditText(item));
        } else {
            var project = owner.historyProject();
            if (project == null) return;
            owner.work(t("loading"), () -> project.version(item.path("revision").asText()), false, result -> {
                if (received(result)) showRecord(versionText(result));
            });
        }
    }

    private StudioActions service() {
        try {
            var source = owner.auditSource();
            if (source == null || source.readOnly()) {
                showDetail(t("noService"));
                return null;
            }
            if (source != authorizedSource) {
                var token = owner.auditToken(source);
                if (token == null) { showDetail(t("noServiceAccess")); return null; }
                auditClient = owner.runtime.actionClient(source.endpoint(), token);
                authorizedSource = source;
            }
            return auditClient;
        } catch (IllegalArgumentException failure) {
            showDetail(StudioAgentCli.message(failure));
            return null;
        }
    }

    private void findReceipt() {
        String id = lookup.getText().strip();
        if (!EXECUTION.matcher(id).matches()) { showDetail(t("invalidExecution")); return; }
        var service = service();
        if (service != null) readReceipt(service, id);
    }

    private void readReceipt(StudioActions service, String id) {
        owner.work(t("loading"), () -> service.inspect("receipt", JSON.createObjectNode().put("id", id)), false, result -> {
            if (!received(result)) return;
            var receipt = result.path("response");
            int index = receiptIndex(id);
            if (index < 0) {
                index = 0;
                rows.add(0, receipt);
            } else rows.set(index, receipt);
            timeline.setSelectedIndex(index);
            timeline.ensureIndexIsVisible(index);
            showRecord(auditText(receipt));
        });
    }

    private int receiptIndex(String id) {
        for (int index = 0; index < rows.size(); index++) {
            if (id.equalsIgnoreCase(rows.get(index).path("executionId").asText())) return index;
        }
        return -1;
    }

    private boolean received(ObjectNode result) {
        if (result.path("ok").asBoolean()) {
            owner.message(t("ready"), false);
            return true;
        }
        String reason = result.path("message").asText(result.path("response").path("message").asText(t("failure")));
        showDetail(reason);
        owner.message(reason, true);
        return false;
    }

    private String versionText(JsonNode result) {
        var lines = new StringBuilder(eventName(result)).append('\n').append(when(result.path("recordedAt").asText())).append("\n\n");
        lines.append(t("versionScope")).append("\n\n").append(t("changes")).append('\n');
        var changes = result.path("changes");
        if (changes.isEmpty()) lines.append(t("unchanged")).append('\n');
        changes.fields().forEachRemaining(entry -> lines.append("• ").append(t("part." + entry.getKey())).append("  ·  ")
                .append(t(entry.getValue().asText())).append('\n'));
        lines.append('\n');
        field(lines, "revision", result.path("revision").asText());
        field(lines, "restoredFrom", result.path("restoredFrom").asText());
        return lines.toString();
    }

    private String auditText(JsonNode receipt) {
        var display = new StringBuilder(auditTitle(receipt)).append("\n\n");
        field(display, "status", auditStatus(receipt));
        field(display, "time", when(receipt.path("recordedAt").asText()));
        field(display, "actor", receipt.path("actorId").asText());
        field(display, "target", receipt.path("targetIri").asText());
        field(display, "actionType", shortName(receipt.path("actionIri").asText()));
        field(display, "actionVersion", receipt.path("actionVersion").asText());
        field(display, "errorCode", receipt.path("errorCode").asText());
        var result = receipt.path("result");
        field(display, "oldRow", result.path("previousVersion").asText(""));
        field(display, "newRow", result.path("rowVersion").asText(""));
        var counts = result.path("affectedRows");
        if (counts.isObject()) field(display, "affectedRows", String.valueOf(java.util.stream.StreamSupport
                .stream(counts.spliterator(), false).mapToLong(JsonNode::asLong).sum()));
        display.append('\n');
        field(display, "execution", receipt.path("executionId").asText());
        return display.toString();
    }

    private String auditStatus(JsonNode receipt) {
        String status = receipt.path("status").asText();
        return words.containsKey("status." + status) ? t("status." + status) : status;
    }

    private String auditTitle(JsonNode receipt) {
        String actionIri = receipt.path("actionIri").asText();
        String name = shortName(actionIri);
        return authorizedSource != null && authorizedSource.action().equals(name)
                ? authorizedSource.actionLabel() : StudioObjectReader.humanize(actionIri);
    }

    private String eventName(JsonNode version) {
        String event = version.path("event").asText();
        return words.containsKey("event." + event) ? t("event." + event) : event;
    }

    private void field(StringBuilder line, String key, String value) {
        if (!value.isBlank()) line.append(t(key)).append("  ·  ").append(value).append('\n');
    }

    private static String shortName(String iri) {
        return iri.substring(Math.max(Math.max(iri.lastIndexOf('/'), iri.lastIndexOf('#')), iri.lastIndexOf(':')) + 1);
    }

    private static String when(String value) {
        if (value.isBlank()) return value;
        try {
            return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.parse(value));
        } catch (java.time.DateTimeException invalidTime) { return value; }
    }

    private void showDetail(String value) {
        detail.setText(value);
        detail.setCaretPosition(0);
        updateControls();
    }

    private void showRecord(String value) {
        showDetail(value);
        var heading = new SimpleAttributeSet();
        StyleConstants.setBold(heading, true);
        StyleConstants.setFontSize(heading, 20);
        detail.getStyledDocument().setCharacterAttributes(0, value.indexOf('\n'), heading, false);
    }

    private String t(String key) { return words.getString(key); }
}

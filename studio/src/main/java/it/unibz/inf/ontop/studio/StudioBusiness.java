package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.UUID;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.*;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static it.unibz.inf.ontop.studio.StudioRuntime.Operation.*;

final class StudioBusiness {
    private static final String PENDING = "PENDING";
    private static final String APPROVED = "APPROVED";
    private final StudioWorkspaceSession window;
    private final Locale locale = Locale.getDefault();
    private final ResourceBundle words = ResourceBundle.getBundle("dyontop.studio.business", locale,
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
    private final JPanel inbox;
    private final JPanel inventory;
    private final JPanel automation;
    private final JTable orders = table("studio.orders.table", "order.id", "order.tenant", "order.status",
            "order.subject", "order.supplier", "order.amount");
    private final JTable stock = table("studio.inventory.table", "stock.product", "stock.warehouse",
            "stock.units", "stock.threshold", "stock.shortfall");
    private final JComboBox<String> filter = new JComboBox<>(new String[]{t("filter.all"), t("status.PENDING"), t("status.APPROVED"), t("status.CANCELLED")});
    private final JLabel counts = label("", 15f, Font.BOLD, ACCENT);
    private final JLabel selection = label("", 18f, Font.BOLD, TEXT);
    private final JTextArea context = paragraph("", TEXT);
    private final JTextArea review = paragraph("", MUTED);
    private final JTextArea receipt = paragraph("", ACCENT);
    private final JTextArea automationReceipt = paragraph("", ACCENT);
    private final JTextField note = new JTextField();
    private final JButton refresh = button("studio.orders.refresh", t("refresh"), false);
    private final JButton approve = button("studio.orders.approve", t("approve"), true);
    private final JButton stockRefresh = button("studio.inventory.refresh", t("refresh"), false);
    private final JButton trigger = button("studio.automation.run", t("automation.run"), true);
    private final JLabel stockSummary = label("", 15f, Font.BOLD, ACCENT);
    private final List<Order> all = new ArrayList<>();
    private final List<Order> visible = new ArrayList<>();
    private ObjectNode orderWorkspace;
    private ObjectNode stockWorkspace;
    private boolean automationReady;
    private boolean drawing;
    private ObjectNode pending;
    private Order selected;
    private JsonNode suggestion;

    StudioBusiness(StudioWorkspaceSession window) {
        this.window = window;
        inbox = inboxPage();
        inventory = inventoryPage();
        automation = automationPage();
        updateControls();
    }

    JPanel inbox() { return inbox; }
    JPanel inventory() { return inventory; }
    JPanel automation() { return automation; }

    void open(String page) {
        switch (page) {
            case "orders": if (pending == null) loadOrders(null, null); break;
            case "inventory": loadStock(); break;
            case "automation":
                if (!window.runtime.hasLocalOrders()) automationReceipt.setText(t("desktop.required"));
                break;
            default: break;
        }
    }

    void updateControls() {
        boolean idle = !window.busy();
        boolean local = window.runtime.hasLocalOrders();
        refresh.setEnabled(idle && local && pending == null);
        filter.setEnabled(idle && pending == null);
        orders.setEnabled(idle && pending == null);
        stockRefresh.setEnabled(idle);
        trigger.setEnabled(idle && local);
        note.setEnabled(idle && pending == null && suggestion != null);
        approve.setEnabled(idle && (pending != null || suggestion != null));
        approve.setText(t(pending == null ? "approve" : "retry"));
    }

    boolean canClose() {
        return pending == null || window.confirm(t("uncertain.title"), paragraph(t("uncertain.close"), AMBER),
                "studio.orders.close", t("close"));
    }

    private JPanel inboxPage() {
        var page = page("inbox.title", "inbox.lead");
        var center = panel(new BorderLayout(16, 0), BASE);
        var queue = panel(new BorderLayout(0, 10), PANEL);
        queue.setBorder(outline(16, 16));
        var bar = panel(new BorderLayout(8, 8), PANEL);
        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
        filter.setName("studio.orders.filter");
        filter.setSelectedIndex(1);
        controls.add(filter);
        controls.add(refresh);
        bar.add(counts, BorderLayout.CENTER);
        bar.add(controls, BorderLayout.EAST);
        queue.add(bar, BorderLayout.NORTH);
        var columns = orders.getColumnModel();
        columns.getColumn(0).setPreferredWidth(55);
        columns.getColumn(1).setPreferredWidth(65);
        columns.getColumn(2).setPreferredWidth(85);
        columns.getColumn(3).setPreferredWidth(190);
        columns.getColumn(4).setPreferredWidth(135);
        columns.getColumn(5).setPreferredWidth(90);
        queue.add(scroll(orders), BorderLayout.CENTER);
        center.add(queue, BorderLayout.CENTER);

        var details = vertical(PANEL);
        details.setPreferredSize(new Dimension(330, 0));
        details.setBorder(outline(18, 17));
        selection.setText(t("selection.empty"));
        review.setText(t("selection.prompt"));
        review.setRows(3);
        review.setMaximumSize(new Dimension(Integer.MAX_VALUE, 65));
        context.setRows(5);
        context.setMaximumSize(new Dimension(Integer.MAX_VALUE, 115));
        note.setName("studio.orders.note");
        note.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        var noteLabel = label(t("note"), 13f, Font.PLAIN, MUTED);
        noteLabel.setLabelFor(note);
        receipt.setName("studio.orders.receipt");
        receipt.setFocusable(true);
        receipt.setRows(7);
        stacked(details, selection, 10);
        stacked(details, context, 8);
        stacked(details, review, 12);
        stacked(details, noteLabel, 5);
        stacked(details, note, 15);
        stacked(details, approve, 17);
        stacked(details, receipt, 0);
        center.add(details, BorderLayout.EAST);
        page.add(center, BorderLayout.CENTER);

        refresh.addActionListener(event -> loadOrders(selected, null));
        filter.addActionListener(event -> drawOrderRows(selected, true));
        orders.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !drawing) selectOrder(true);
        });
        approve.addActionListener(event -> approve());
        return page;
    }

    private JPanel inventoryPage() {
        var page = page("stock.title", "stock.lead");
        var content = panel(new BorderLayout(0, 12), PANEL);
        content.setBorder(outline(16, 16));
        var bar = panel(new BorderLayout(), PANEL);
        bar.add(stockSummary, BorderLayout.CENTER);
        bar.add(stockRefresh, BorderLayout.EAST);
        content.add(bar, BorderLayout.NORTH);
        content.add(scroll(stock), BorderLayout.CENTER);
        page.add(content, BorderLayout.CENTER);
        stockRefresh.addActionListener(event -> loadStock());
        return page;
    }

    private JPanel automationPage() {
        var page = page("automation.title", "automation.lead");
        var top = vertical(PANEL);
        top.setBorder(outline(20, 20));
        stacked(top, label(t("automation.rule"), 19f, Font.BOLD, TEXT), 8);
        stacked(top, label(t("automation.condition"), 14f, Font.PLAIN, MUTED), 16);
        stacked(top, trigger, 18);
        automationReceipt.setName("studio.automation.receipt");
        automationReceipt.setFocusable(true);
        automationReceipt.setRows(6);
        stacked(top, automationReceipt, 0);
        var body = panel(new BorderLayout(), BASE);
        body.add(top, BorderLayout.NORTH);
        page.add(body, BorderLayout.CENTER);
        trigger.addActionListener(event -> {
            if (automationReady) runAutomation();
            else example("automation", workspace -> {
                if (workspace.path("ok").asBoolean()) {
                    automationReady = true;
                    runAutomation();
                } else {
                    automationReceipt.setText(t("automation.failed"));
                    window.message(t("automation.failed"), true);
                }
            });
        });
        return page;
    }

    private JPanel page(String title, String lead) {
        var page = panel(new BorderLayout(0, 20), BASE);
        page.setBorder(pad(24, 25));
        var heading = vertical(BASE);
        stacked(heading, label(t(title), 32f, Font.BOLD, TEXT), 5);
        stacked(heading, label(t(lead), 14f, Font.PLAIN, MUTED), 0);
        page.add(heading, BorderLayout.NORTH);
        return page;
    }

    private JTable table(String id, String... keys) {
        var headers = java.util.Arrays.stream(keys).map(this::t).toArray(String[]::new);
        var table = new JTable(new DefaultTableModel(headers, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        });
        table.setName(id);
        table.setRowHeight(39);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        return table;
    }

    private void loadOrders(Order keep, Consumer<Order> finished) {
        if (!window.runtime.hasLocalOrders()) {
            review.setText(t("desktop.required"));
            return;
        }
        suggestion = null;
        updateControls();
        if (orderWorkspace == null) {
            example("inbox", result -> {
                if (!result.path("ok").asBoolean()) {
                    orderLoadFailed();
                    return;
                }
                orderWorkspace = result;
                loadOrders(keep, finished);
            });
            return;
        }
        query(orderWorkspace, "orders.loading", result -> {
            if (!result.path("ok").asBoolean()) {
                orderLoadFailed();
                return;
            }
            all.clear();
            result.path("rows").forEach(row -> all.add(new Order(cell(row, 0), cell(row, 1),
                    cell(row, 2), cell(row, 3), cell(row, 4), binding(result, row, "subject"),
                    binding(result, row, "supplier"), binding(result, row, "amount"),
                    binding(result, row, "requester"), binding(result, row, "purpose"))));
            long pendingCount = all.stream().filter(order -> PENDING.equals(order.status)).count();
            long approvedCount = all.stream().filter(order -> APPROVED.equals(order.status)).count();
            long cancelledCount = all.size() - pendingCount - approvedCount;
            counts.setText(t("counts", pendingCount, approvedCount, cancelledCount));
            window.message(t("orders.loaded"), false);
            drawOrderRows(keep, finished == null);
            if (finished != null) finished.accept(selected);
        });
    }

    private void orderLoadFailed() {
        review.setText(t("orders.failed"));
        window.message(t("orders.failed"), true);
    }

    private void drawOrderRows(Order keep, boolean preflight) {
        drawing = true;
        var model = (DefaultTableModel) orders.getModel();
        model.setRowCount(0);
        visible.clear();
        int filterIndex = filter.getSelectedIndex();
        String status = List.of("", PENDING, APPROVED, "CANCELLED").get(filterIndex);
        int previousRow = -1;
        for (Order order : all) {
            if (!status.isEmpty() && !status.equals(order.status)) continue;
            if (keep != null && keep.iri.equals(order.iri)) previousRow = visible.size();
            visible.add(order);
            model.addRow(new Object[]{order.id, order.tenant, t("status." + order.status),
                    order.subject, order.supplier, order.amount});
        }
        if (keep == null && !visible.isEmpty()) {
            previousRow = 0;
            for (int i = 0; i < visible.size(); i++) {
                if (PENDING.equals(visible.get(i).status)) {
                    previousRow = i;
                    break;
                }
            }
        }
        if (previousRow >= 0) orders.setRowSelectionInterval(previousRow, previousRow);
        drawing = false;
        selectOrder(preflight);
    }

    private void selectOrder(boolean preflight) {
        int row = orders.getSelectedRow();
        var order = row < 0 ? null : visible.get(row);
        if (selected == null || order == null || !order.iri.equals(selected.iri)) note.setText("");
        selected = order;
        suggestion = null;
        updateControls();
        if (order == null) {
            selection.setText(t("selection.empty"));
            context.setText("");
            review.setText(t("selection.prompt"));
            return;
        }
        selection.setText(t("selection.order", order.id));
        var summary = new ArrayList<String>();
        if (!order.subject.isBlank()) summary.add(order.subject);
        if (!order.supplier.isBlank()) summary.add(t("context.supplier", order.supplier));
        if (!order.amount.isBlank()) summary.add(t("context.amount", order.amount));
        if (!order.requester.isBlank()) summary.add(t("context.requester", order.requester));
        if (!order.purpose.isBlank()) summary.add(order.purpose);
        context.setText(String.join("\n", summary));
        context.setCaretPosition(0);
        if (!PENDING.equals(order.status)) {
            review.setText(t(APPROVED.equals(order.status) ? "selection.approved" : "selection.cancelled"));
        } else if (preflight) {
            reviewOrder(order);
        }
    }

    private void reviewOrder(Order order) {
        review.setText(t("review.checking"));
        window.run(t("review.checking"), ACTION, local().put("suggestTarget", order.iri), false, result -> {
            suggestion = null;
            if (result.path("ok").asBoolean()) {
                for (JsonNode proposal : result.path("response").path("suggestions")) {
                    if (proposal.path("actionType").path("apiName").asText().equals("approveOrder")
                            && proposal.path("status").asText().equals("READY")
                            && proposal.path("reviewedVersion").asText().equals(order.version)
                            && proposal.hasNonNull("actionRevision") && proposal.path("parameters").isObject()) {
                        suggestion = proposal;
                        break;
                    }
                }
            }
            String message = t(suggestion == null ? "review.blocked" : "review.ready");
            review.setText(message);
            window.message(message, suggestion == null);
            updateControls();
        });
    }

    private void approve() {
        if (pending != null) {
            execute();
            return;
        }
        var order = selected;
        var proposal = suggestion;
        String message = note.getText().strip();
        if (message.length() > 500) {
            window.message(t("note.long"), true);
            return;
        }
        loadOrders(order, current -> {
            if (current == null || !PENDING.equals(current.status) || !current.version.equals(order.version)) {
                review.setText(t("review.changed"));
                window.message(t("review.changed"), true);
                if (current != null && PENDING.equals(current.status)) reviewOrder(current);
                return;
            }
            reviewSubmission(current, proposal, message);
        });
    }

    private void reviewSubmission(Order order, JsonNode proposal, String noteValue) {
        var request = local().put("ontology", "orders").put("action", "approveOrder");
        var parameters = (ObjectNode) proposal.path("parameters").deepCopy();
        if (noteValue.isEmpty()) parameters.remove("note"); else parameters.put("note", noteValue);
        request.set("parameters", parameters);
        review.setText(t("review.checking"));
        window.run(t("review.checking"), ACTION, request, false, result -> {
            if (!result.path("ok").asBoolean() || !result.hasNonNull("actionRevision")) {
                review.setText(t("review.blocked"));
                window.message(t("review.blocked"), true);
                return;
            }
            if (!order.version.equals(result.path("reviewedVersion").asText())) {
                review.setText(t("review.changed"));
                window.message(t("review.changed"), true);
                loadOrders(order, null);
                return;
            }
            var details = paragraph(t("confirm.body", order.id, order.tenant,
                    noteValue.isEmpty() ? t("note.empty") : noteValue), TEXT);
            details.setColumns(38);
            review.setText(t("review.ready"));
            if (!window.confirm(t("confirm.title"), details, "studio.orders.confirm", t("approve"))) {
                suggestion = proposal;
                updateControls();
                return;
            }
            pending = request.put("execute", true).put("key", UUID.randomUUID().toString())
                    .put("actionRevision", result.path("actionRevision").asText())
                    .put("reviewedVersion", result.path("reviewedVersion").asText());
            execute();
        });
    }

    private void execute() {
        window.run(t("approval.saving"), ACTION, pending, false, result -> {
            if (!result.path("ok").asBoolean()) {
                boolean uncertain = !result.has("status") || result.path("status").asInt() >= 500;
                if (!uncertain) pending = null;
                var message = t(uncertain ? "approval.uncertain" : "approval.rejected");
                receipt.setText(message);
                window.message(message, true);
                suggestion = null;
                updateControls();
                if (!uncertain) loadOrders(selected, null);
                return;
            }
            pending = null;
            note.setText("");
            receipt.setText(t("approval.success", selected.id, result.path("executionId").asText()));
            loadOrders(null, null);
        });
    }

    private void loadStock() {
        if (stockWorkspace == null) {
            example("inventory", result -> {
                if (!result.path("ok").asBoolean()) {
                    stockFailed();
                    return;
                }
                stockWorkspace = result;
                loadStock();
            });
            return;
        }
        query(stockWorkspace, "stock.loading", result -> {
            if (!result.path("ok").asBoolean()) {
                stockFailed();
                return;
            }
            var model = (DefaultTableModel) stock.getModel();
            model.setRowCount(0);
            result.path("rows").forEach(row -> {
                int deficit = row.path(3).path("value").asInt() - row.path(2).path("value").asInt();
                model.addRow(new Object[]{cell(row, 0), cell(row, 1), cell(row, 2), cell(row, 3), deficit});
            });
            stockSummary.setText(t("stock.count", model.getRowCount()));
            window.message(t("stock.loaded"), false);
        });
    }

    private void stockFailed() {
        stockSummary.setText(t("stock.failed"));
        window.message(t("stock.failed"), true);
    }

    private void runAutomation() {
        automationReceipt.setText(t("automation.loading"));
        window.run(t("automation.loading"), ACTION, local().put("automationExample", true), false, result -> {
            var run = result.path("run");
            boolean ok = result.path("ok").asBoolean();
            String message = ok ? t("automation.success", "1001", run.path("sourceExecutionId").asText(),
                    run.path("effectExecutionId").asText()) : t("automation.failed");
            automationReceipt.setText(message);
            window.message(t(ok ? "automation.saved" : "automation.failed"), !ok);
            if (ok) trigger.setText(t("automation.retrieve"));
        });
    }

    private void example(String name, Consumer<ObjectNode> finished) {
        window.run(t("example.loading"), EXAMPLE, JSON.createObjectNode().put("id", name), false, finished);
    }

    private void query(ObjectNode workspace, String title, Consumer<ObjectNode> finished) {
        window.run(t(title), QUERY, workspace.deepCopy().put("mode", "query"), false, finished);
    }

    private static ObjectNode local() { return JSON.createObjectNode().put("localExample", true); }

    private static String cell(JsonNode row, int position) { return row.path(position).path("value").asText(); }

    private static String binding(JsonNode result, JsonNode row, String name) {
        var columns = result.path("columns");
        for (int i = 0; i < columns.size(); i++) {
            if (name.equals(columns.path(i).asText())) return cell(row, i);
        }
        return "";
    }

    private String t(String key, Object... arguments) {
        var message = words.getString(key);
        return arguments.length == 0 ? message : String.format(locale, message, arguments);
    }

    private static final class Order {
        final String tenant;
        final String id;
        final String status;
        final String version;
        final String iri;
        final String subject;
        final String supplier;
        final String amount;
        final String requester;
        final String purpose;

        Order(String tenant, String id, String status, String version, String iri,
              String subject, String supplier, String amount, String requester, String purpose) {
            this.tenant = tenant;
            this.id = id;
            this.status = status;
            this.version = version;
            this.iri = iri;
            this.subject = subject;
            this.supplier = supplier;
            this.amount = amount;
            this.requester = requester;
            this.purpose = purpose;
        }
    }
}

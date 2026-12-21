package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.formdev.flatlaf.FlatClientProperties;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioOntologyPanel extends JPanel {
    private final StudioWorkspaceSession owner;
    private final StudioOntologyData data;
    private final StudioBusinessAction action;
    private final ResourceBundle words;
    private final StudioGraphCanvas canvas;
    private final JPanel inspector = new ScrollColumn(PANEL);
    private final JLabel workspace = label("", 14f, Font.PLAIN, MUTED);
    private final JLabel totals = label("", 12f, Font.PLAIN, MUTED);
    private final JLabel notice = label("", 12f, Font.PLAIN, MUTED);
    private final JComboBox<TypeChoice> types = new JComboBox<>();
    private final JTextField search = new JTextField(15);
    private final JToggleButton live;
    private final JToggleButton model;
    private final JButton connect;
    private final JButton reload;
    private final JButton find;
    private final List<AbstractButton> actionButtons = new ArrayList<>();
    private StudioProject project;
    private StudioProject example;
    private JsonNode schema;
    private JsonNode scene;
    private JsonNode selected;
    private JsonNode details;
    private JsonNode queuedSelection;
    private boolean selectionScheduled;
    private String selection = "";
    private String type = "";
    private String keywords = "";
    private boolean modelView;
    private boolean configuringTypes;
    private boolean exampleAttempted;
    private boolean receiptExpanded = true;
    private Receipt receipt;
    private final Set<String> changed = new LinkedHashSet<>();

    StudioOntologyPanel(StudioWorkspaceSession owner, StudioOntologyData data, StudioBusinessClient client) {
        super(new BorderLayout(0, 10));
        this.owner = owner;
        this.data = data;
        this.action = new StudioBusinessAction(owner, client);
        words = ResourceBundle.getBundle("dyontop.studio.ontology", owner.text.locale());
        canvas = new StudioGraphCanvas(this::select);
        setName("studio.ontology");
        inspector.setName("studio.ontology.details");
        setBorder(pad(14, 16));
        background(this, BASE);
        live = new JToggleButton(t("live"), true);
        live.setName("studio.ontology.live");
        model = new JToggleButton(t("model"));
        model.setName("studio.ontology.model");
        var modes = new ButtonGroup();
        modes.add(live);
        modes.add(model);
        connect = quietButton("studio.ontology.connect", t("connect"));
        connect.setIcon(StudioIcon.DATABASE.icon(15, PRIMARY));
        reload = iconButton("studio.ontology.reload", StudioIcon.REFRESH, t("refresh"));
        find = quietButton("studio.ontology.find", t("find"));
        live.addActionListener(e -> mode(false));
        model.addActionListener(e -> mode(true));
        connect.addActionListener(e -> owner.connectOrConfigure("ontology"));
        reload.addActionListener(e -> refresh());
        find.addActionListener(e -> searchObjects());

        var top = vertical(BASE);
        var title = panel(new BorderLayout(12, 4), BASE);
        var titles = vertical(BASE);
        stacked(titles, label(t("title"), 29f, Font.BOLD, TEXT), 4);
        stacked(titles, workspace, 0);
        title.add(titles, BorderLayout.CENTER);
        var navigation = panel(new FlowLayout(FlowLayout.TRAILING, 5, 0), BASE);
        navigation.add(live);
        navigation.add(model);
        navigation.add(connect);
        placeTools(title, navigation, 600);
        stacked(top, title, 12);
        stacked(top, toolbar(), 0);
        add(top, BorderLayout.NORTH);

        inspector.setBorder(pad(16, 16));
        var side = scroll(inspector);
        side.setMinimumSize(new Dimension(220, 80));
        side.setPreferredSize(new Dimension(344, 0));
        canvas.setMinimumSize(new Dimension(200, 80));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, side);
        split.setResizeWeight(1);
        split.setContinuousLayout(true);
        split.setDividerSize(7);
        split.setBorder(null);
        split.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) {
                if (split.getWidth() < 640) return;
                split.setDividerLocation(split.getWidth() - 351);
                SwingUtilities.invokeLater(canvas::fit);
                split.removeComponentListener(this);
            }
        });
        add(split, BorderLayout.CENTER);

        var status = panel(new BorderLayout(10, 0), BASE);
        notice.setName("studio.ontology.notice");
        totals.setName("studio.ontology.totals");
        status.add(notice, BorderLayout.CENTER);
        status.add(totals, BorderLayout.EAST);
        add(status, BorderLayout.SOUTH);
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "ontologyAction");
        getActionMap().put("ontologyAction", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                actionButtons.stream().filter(AbstractButton::isEnabled).findFirst().ifPresent(AbstractButton::doClick);
            }
        });
        inspector();
    }

    private JPanel toolbar() {
        var row = panel(new BorderLayout(10, 5), PANEL);
        surface(row, 5, 7, LINE);
        var filters = panel(new BorderLayout(6, 0), PANEL);
        types.setName("studio.ontology.types");
        types.getAccessibleContext().setAccessibleName(t("types"));
        types.setPreferredSize(new Dimension(136, 26));
        types.addActionListener(e -> {
            if (!configuringTypes && types.getSelectedItem() instanceof TypeChoice) {
                type = ((TypeChoice) types.getSelectedItem()).iri;
                types.setToolTipText(types.getSelectedItem().toString());
                keywords = search.getText().strip();
                load(false);
            }
        });
        search.setName("studio.ontology.search");
        search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, t("search"));
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON, StudioIcon.SEARCH.icon(14, MUTED));
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_CLEAR_CALLBACK, (Runnable) () -> {
            search.setText("");
            searchObjects();
        });
        search.getAccessibleContext().setAccessibleName(t("search"));
        search.addActionListener(e -> searchObjects());
        filters.add(types, BorderLayout.WEST);
        filters.add(search, BorderLayout.CENTER);
        filters.add(find, BorderLayout.EAST);
        row.add(filters, BorderLayout.CENTER);
        var zoom = panel(new FlowLayout(FlowLayout.TRAILING, 4, 0), PANEL);
        zoom.add(reload);
        zoom.add(tool("out", StudioIcon.MINUS, canvas::zoomOut));
        zoom.add(tool("fit", StudioIcon.FIT, canvas::fit));
        zoom.add(tool("in", StudioIcon.ADD, canvas::zoomIn));
        placeTools(row, zoom, 475);
        return row;
    }

    private static void placeTools(JPanel band, JPanel tools, int breakpoint) {
        band.add(tools, BorderLayout.EAST);
        band.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                var layout = (BorderLayout) band.getLayout();
                String position = band.getWidth() < breakpoint ? BorderLayout.SOUTH : BorderLayout.EAST;
                if (!position.equals(layout.getConstraints(tools))) {
                    band.add(tools, position);
                    band.revalidate();
                    band.repaint();
                }
            }
        });
    }

    private void searchObjects() {
        keywords = search.getText().strip();
        load(false);
    }

    private JButton tool(String name, StudioIcon icon, Runnable task) {
        var control = iconButton("studio.ontology.zoom." + name, icon, t("zoom." + name));
        control.addActionListener(e -> task.run());
        return control;
    }

    void open(StudioProject connected, boolean requiresCredentials) {
        connect.setText(t(requiresCredentials ? "reconnect" : "connect"));
        if (requiresCredentials) {
            if (project != null) clear();
            project = null;
            workspace.setText(t("connect.prompt"));
            notice.setText(t("connect.prompt"));
            updateControls();
            return;
        }
        if (connected != null) {
            if (project != connected) activate(connected);
            return;
        }
        if (example != null) {
            if (project != example) activate(example);
            return;
        }
        workspace.setText(owner.runtime.hasLocalOrders() ? t("sample") : t("connect.prompt"));
        if (owner.runtime.hasLocalOrders() && !exampleAttempted) startExample();
        updateControls();
    }

    private void startExample() {
        if (owner.busy()) return;
        exampleAttempted = true;
        notice.setText(t("sample.start"));
        StudioProject[] ready = {null};
        owner.work(t("sample.start"), trace -> {
            ready[0] = owner.runtime.graphExample(t("sample"), trace);
            return JSON.createObjectNode().put("ok", true);
        }, false, result -> {
            if (result.path("ok").asBoolean()) {
                example = ready[0];
                owner.window().changed(owner);
                activate(example);
            } else failure(t("sample.error"));
        });
    }

    private void activate(StudioProject next) {
        clear();
        project = next;
        workspace.setText(next.name());
        load(true);
    }

    private void clear() {
        selection = "";
        selected = null;
        details = null;
        queuedSelection = null;
        type = "";
        keywords = "";
        search.setText("");
        schema = null;
        scene = null;
        receipt = null;
        receiptExpanded = true;
        changed.clear();
        canvas.draw(JSON.createObjectNode(), false, "", Set.of());
        inspector();
    }

    void refresh() {
        if (project != null) {
            keywords = search.getText().strip();
            load(true);
        } else if (owner.profile() == null && owner.runtime.hasLocalOrders()) startExample();
    }

    StudioProject example() { return example; }
    String exampleName() { return t("sample.workspace"); }

    void preview(StudioProject updated) {
        example = updated;
        activate(updated);
    }

    private void mode(boolean schemaMode) {
        if (modelView == schemaMode || schema == null) return;
        modelView = schemaMode;
        if (modelView) {
            selectModel(schema.path("nodes").path(0));
            draw();
        } else {
            selected = find(scene, selection);
            draw();
            if (selected != null) inspect(selected);
        }
        updateControls();
    }

    private void load(boolean withSchema) {
        if (project == null || owner.busy()) return;
        var source = project;
        var previousSchema = schema;
        var filter = type;
        var query = keywords;
        notice.setText(t("loading"));
        owner.work(t("loading"), trace -> {
            var definition = withSchema || previousSchema == null ? data.schema(source.workspace(), trace) : previousSchema;
            var graph = data.graph(source, definition.path("nodes"), filter, query, trace);
            var result = JSON.createObjectNode().put("ok", true);
            result.set("schema", definition);
            result.set("scene", graph);
            return result;
        }, false, result -> {
            if (!result.path("ok").asBoolean()) { failure(t("load.error")); return; }
            schema = result.path("schema");
            scene = result.path("scene");
            refreshTypes();
            if (modelView) {
                selectModel(schema.path("nodes").path(0));
                draw();
            } else {
                var match = find(scene, selection);
                var first = scene.path("nodes").path(0);
                selectObject(match != null ? match : first);
            }
            updateControls();
        });
    }

    private void refreshTypes() {
        configuringTypes = true;
        types.removeAllItems();
        types.addItem(new TypeChoice("", t("types")));
        for (var node : schema.path("nodes")) {
            var value = new TypeChoice(node.path("iri").asText(), node.path("label").asText());
            types.addItem(value);
            if (value.iri.equals(type)) types.setSelectedItem(value);
        }
        configuringTypes = false;
    }

    private void selectObject(JsonNode node) {
        selected = node.isObject() ? node : null;
        selection = node.path("iri").asText();
        details = null;
        draw();
        if (selected != null) inspect(selected); else inspector();
    }

    private void draw() {
        var displayed = modelView ? schema : scene;
        if (displayed == null) return;
        canvas.draw(displayed, modelView, selected == null ? "" : selected.path("iri").asText(), changed);
        totals.setText(t(modelView ? "model.totals" : "live.totals", displayed.path("nodes").size(), displayed.path("edges").size()));
        notice.setText(t(modelView ? "model.hint" : displayed.path("limited").asBoolean() ? "live.limited" : "live.hint"));
    }

    private void select(JsonNode node) {
        if (owner.busy()) { queuedSelection = node; return; }
        if (modelView) selectModel(node);
        else {
            selected = node;
            if (!selection.equals(node.path("iri").asText())) receiptExpanded = false;
            selection = node.path("iri").asText();
            inspect(node);
        }
    }

    private void selectModel(JsonNode node) {
        selected = node.isObject() ? node : null;
        details = null;
        inspector();
    }

    private void inspect(JsonNode node) {
        details = null;
        inspector();
        var source = project;
        owner.work(t("checking"), trace -> data.inspect(source, node, trace), false, result -> {
            details = result;
            inspector();
            owner.message(t(result.path("ok").asBoolean() ? "ready" : "detail.error"), !result.path("ok").asBoolean());
        });
    }

    private void expand() {
        var source = project;
        var target = selected;
        if (target == null || source == null) return;
        notice.setText(t("expanding"));
        owner.work(t("expanding"), trace -> data.neighborhood(source, target, trace), false, result -> {
            if (!result.path("ok").asBoolean()) { failure(t("load.error")); return; }
            scene = result;
            selected = find(scene, selection);
            draw();
            inspector();
        });
    }

    private void review(JsonNode suggestion) {
        if (project == null || selected == null || owner.busy()) return;
        var source = project;
        var target = selected;
        var before = details;
        String iri = target.path("iri").asText();
        String apiName = suggestion.path("actionType").path("apiName").asText();
        String actionName = actionName(apiName);
        var workspaceAction = source.forObjectAction(target.path("type").asText(), target.path("typeLabel").asText(), apiName, actionName);
        var neighbors = related(iri).stream().limit(4).collect(java.util.stream.Collectors.toList());
        owner.work(t("checking.related"), trace -> data.relatedActions(source, neighbors, trace), false, baseline ->
                action.open(workspaceAction, iri, target.path("label").asText(), suggestion,
                        result -> finished(source, target, actionName, before, neighbors, baseline, result)));
    }

    private void finished(StudioProject source, JsonNode target, String verb, JsonNode before, List<String> neighbors,
                          JsonNode baseline, ObjectNode result) {
        if (!result.path("ok").asBoolean()) {
            receiptExpanded = true;
            receipt = new Receipt("", t("execution.rejected"), target.path("label").asText(), List.of(), List.of());
            inspect(target);
            return;
        }
        String id = result.path("executionId").asText();
        String heading = t("execution.success", verb);
        String label = target.path("label").asText();
        receiptExpanded = true;
        receipt = new Receipt(id, heading, label, List.of(t("execution.reading")), List.of());
        inspector();
        var priorScene = scene;
        var currentType = type;
        var currentSearch = keywords;
        var currentSchema = schema;
        owner.work(t("execution.reading"), trace -> {
            var proof = JSON.createObjectNode().put("ok", true);
            try {
                proof.set("after", data.inspect(source, target, trace));
            } catch (IllegalArgumentException e) {
                proof.put("unavailable", true);
            }
            proof.set("scene", data.graph(source, currentSchema.path("nodes"), currentType, currentSearch, trace));
            proof.set("neighbors", data.relatedActions(source, neighbors, trace));
            return proof;
        }, false, proof -> {
            changed.clear();
            changed.add(target.path("iri").asText());
            var lines = new ArrayList<String>();
            var after = proof.path("after");
            if (after.path("ok").asBoolean()) {
                compareFields(before, after, lines);
                details = after;
            } else {
                lines.add(t("execution.unverified"));
                details = null;
            }
            var impacts = new ArrayList<String>();
            compareActions(priorScene, baseline, proof.path("neighbors"), impacts);
            if (proof.path("scene").isObject()) scene = proof.path("scene");
            selected = find(scene, selection);
            receipt = new Receipt(id, heading, label, lines, impacts);
            draw();
            inspector();
            owner.message(t("ready"), false);
        });
    }

    private void compareFields(JsonNode before, JsonNode after, List<String> lines) {
        var previous = fields(before);
        var current = fields(after);
        var names = new LinkedHashSet<>(current.keySet());
        names.addAll(previous.keySet());
        int initial = lines.size();
        for (String field : names) {
            String a = previous.getOrDefault(field, "—");
            String b = current.getOrDefault(field, "—");
            if (!a.equals(b)) lines.add(t("execution.change", field, a, b));
        }
        if (initial == lines.size()) lines.add(t("execution.noDiff"));
    }

    private void compareActions(JsonNode graph, JsonNode baseline, JsonNode current, List<String> lines) {
        current.fields().forEachRemaining(entry -> {
            var node = find(graph, entry.getKey());
            if (node == null || !baseline.has(entry.getKey())) return;
            var previous = new LinkedHashMap<String, String>();
            baseline.path(entry.getKey()).forEach(value -> previous.put(apiName(value), value.path("status").asText()));
            for (JsonNode availability : entry.getValue()) {
                String name = apiName(availability);
                String first = previous.get(name);
                String second = availability.path("status").asText();
                if (first != null && !first.equals(second)) {
                    changed.add(entry.getKey());
                    lines.add(t("execution.impact", node.path("label").asText(), actionName(name), status(first), status(second)));
                }
            }
        });
    }

    private Map<String, String> fields(JsonNode detail) {
        var values = new LinkedHashMap<String, String>();
        for (var field : detail.path("fields")) {
            String key = field.path("label").asText();
            String value = field.path("value").asText();
            if ("iri".equals(field.path("kind").asText())) value = StudioObjectReader.humanize(value);
            if (value.isBlank() || key.isBlank()) continue;
            String labelKey = "value." + value;
            values.merge(key, words.containsKey(labelKey) ? t(labelKey) : value, (a, b) -> a + ", " + b);
        }
        return values;
    }

    private void inspector() {
        inspector.removeAll();
        actionButtons.clear();
        if (selected != null) {
            if (!modelView) stacked(inspector, label(selected.path("typeLabel").asText(), 12f, Font.BOLD, ACCENT), 5);
            stacked(inspector, titleText(selected.path("label").asText()), 12);
        }
        if (receipt != null) receiptCard();
        if (selected == null) {
            boolean noMatches = !modelView && scene != null && scene.path("nodes").isEmpty();
            stacked(inspector, label(t(noMatches ? "search.empty" : "pick.title"), 20f, Font.BOLD, TEXT), 8);
            stacked(inspector, copy(t(noMatches ? "search.empty.hint" : "pick.guide"), MUTED), 0);
        } else {
            if (modelView) modelInspector(); else objectInspector();
        }
        inspector.revalidate();
        inspector.repaint();
        SwingUtilities.invokeLater(() -> inspector.scrollRectToVisible(new Rectangle(0, 0, 1, 1)));
        updateControls();
    }

    private void modelInspector() {
        String description = selected.path("description").asText();
        if (!description.isBlank()) stacked(inspector, copy(description, MUTED), 12);
        var browse = button("studio.ontology.browseType", t("browse.type"), true);
        browse.addActionListener(event -> {
            modelView = false;
            type = selected.path("iri").asText();
            search.setText("");
            keywords = "";
            load(false);
        });
        stacked(inspector, browse, 14);
        stacked(inspector, label(t("links"), 14f, Font.BOLD, TEXT), 5);
        for (JsonNode edge : schema.path("edges")) {
            var iri = selected.path("iri").asText();
            if (!edge.path("source").asText().equals(iri) && !edge.path("target").asText().equals(iri)) continue;
            var source = find(schema, edge.path("source").asText());
            var target = find(schema, edge.path("target").asText());
            if (source != null && target != null) stacked(inspector, copy(source.path("label").asText() + "  →  "
                    + edge.path("label").asText() + "  →  " + target.path("label").asText(), MUTED), 8);
        }
    }

    private void objectInspector() {
        actionCards();
        var expand = quietButton("studio.ontology.expand", t("expand"));
        expand.setIcon(StudioIcon.GRAPH.icon(15, PRIMARY));
        expand.addActionListener(e -> expand());
        stacked(inspector, expand, 14);
        var links = related(selection);
        if (!links.isEmpty()) {
            stacked(inspector, label(t("links"), 14f, Font.BOLD, TEXT), 6);
            for (String iri : links) {
                var node = find(scene, iri);
                if (node == null) continue;
                var button = quietButton("", node.path("label").asText());
                button.setIcon(StudioIcon.NEXT.icon(13, MUTED));
                button.addActionListener(e -> canvas.focus(iri));
                stacked(inspector, button, 4);
            }
        }
        if (details != null && details.path("ok").asBoolean()) {
            stacked(inspector, label(t("properties"), 14f, Font.BOLD, TEXT), 6);
            fields(details).forEach((key, value) -> stacked(inspector, copy(key + "  ·  " + value, MUTED), 5));
        }
    }

    private void actionCards() {
        stacked(inspector, label(t("actions"), 15f, Font.BOLD, TEXT), 6);
        if (details == null) {
            stacked(inspector, copy(t("checking"), MUTED), 8);
            return;
        }
        if (!details.path("ok").asBoolean()) {
            stacked(inspector, copy(t("detail.error"), AMBER), 8);
            return;
        }
        if (details.path("actionsUnavailable").asBoolean()) stacked(inspector, copy(t("actions.error"), AMBER), 8);
        else if (details.path("actions").isEmpty()) stacked(inspector, copy(t("actions.empty"), MUTED), 8);
        else {
            var ready = new ArrayList<JsonNode>();
            var input = new ArrayList<JsonNode>();
            var blocked = new ArrayList<JsonNode>();
            for (JsonNode item : details.path("actions")) {
                switch (item.path("status").asText()) {
                    case "READY": ready.add(item); break;
                    case "INPUT_REQUIRED": input.add(item); break;
                    default: blocked.add(item);
                }
            }
            for (int i = 0; i < ready.size(); i++) actionCard(ready.get(i), true, i == 0);
            input.forEach(item -> actionCard(item, true, false));
            if (!blocked.isEmpty()) {
                var heading = label(t("actions.blocked"), 13f, Font.BOLD, AMBER);
                heading.setIcon(StudioIcon.ALERT.icon(13, AMBER));
                stacked(inspector, heading, 6);
                blocked.forEach(item -> actionCard(item, false, false));
            }
        }
    }

    private void actionCard(JsonNode item, boolean runnable, boolean primary) {
        String name = apiName(item);
        String title = actionName(name);
        String availability = item.path("status").asText();
        var card = vertical(primary ? BRAND : INSET);
        surface(card, 10, 11, primary ? ACTIVE : LINE);
        if (runnable) {
            boolean ready = "READY".equals(availability);
            var state = label(status(availability), 12f, Font.BOLD, ready ? ACCENT : MUTED);
            state.setIcon((ready ? StudioIcon.SUCCESS : StudioIcon.EDIT).icon(14, ready ? ACCENT : MUTED));
            stacked(card, state, 7);
        }
        var control = button("studio.ontology.action." + name, title, primary);
        control.setToolTipText(title);
        control.putClientProperty("runnable", runnable);
        control.addActionListener(e -> review(item));
        actionButtons.add(control);
        stacked(card, control, runnable ? 0 : 5);
        if (!runnable) stacked(card, copy(blockReason(item), MUTED), 0);
        stacked(inspector, card, 8);
    }

    private String blockReason(JsonNode item) {
        String message = item.path("message").asText();
        String prefix = "Action precondition failed: ";
        if (!message.startsWith(prefix)) return t("blocked.reason");
        String rule = message.substring(prefix.length()).strip();
        if (words.containsKey("rule." + rule)) return t("rule." + rule);
        if (rule.matches("[\\p{L}\\p{N} _-]{1,100}") && (project.token().isEmpty() || !rule.contains(project.token()))) {
            return t("blocked.rule", StudioObjectReader.humanize(rule));
        }
        return t("blocked.reason");
    }

    private void receiptCard() {
        var item = receipt;
        var fill = item.id.isBlank() ? INSET : RECEIPT;
        var card = vertical(fill);
        card.setName("studio.ontology.receipt");
        surface(card, 12, 12, LINE);
        var toggle = iconButton("studio.ontology.receipt.toggle", receiptExpanded ? StudioIcon.MINUS : StudioIcon.ADD,
                t(receiptExpanded ? "execution.collapse" : "execution.expand"));
        toggle.addActionListener(e -> { receiptExpanded = !receiptExpanded; inspector(); });
        var title = copy(item.title, item.id.isBlank() ? AMBER : ACCENT);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        var heading = panel(new BorderLayout(3, 0), fill);
        heading.add(title, BorderLayout.CENTER);
        var collapse = panel(new BorderLayout(), fill);
        collapse.add(toggle, BorderLayout.NORTH);
        heading.add(collapse, BorderLayout.EAST);
        stacked(card, heading, 3);
        stacked(card, copy(item.target, MUTED), 8);
        if (!item.id.isBlank()) {
            var audit = quietButton("studio.ontology.receipt.audit", t("execution.audit"));
            audit.setIcon(StudioIcon.RECEIPT.icon(15, ACCENT));
            audit.addActionListener(e -> owner.showHistory(true, item.id));
            stacked(card, audit, receiptExpanded ? 10 : 0);
        }
        if (receiptExpanded) {
            receiptLines(card, "execution.changes", item.changes);
            receiptLines(card, "execution.impacts", item.impacts);
            if (!item.id.isBlank()) {
                var reference = new JTextField(t("execution.id", item.id), 14);
                reference.setEditable(false);
                reference.setCaretPosition(0);
                reference.setName("studio.ontology.receipt.id");
                reference.setToolTipText(reference.getText());
                var copyId = quietButton("studio.ontology.receipt.copy", t("execution.copyId"));
                copyId.addActionListener(e -> {
                    try {
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(item.id), null);
                        owner.message(t("execution.copied"), false);
                    } catch (IllegalStateException ex) {
                        owner.message(t("execution.copyUnavailable"), true);
                    }
                });
                var trace = panel(new BorderLayout(5, 0), fill);
                trace.add(reference, BorderLayout.CENTER);
                trace.add(copyId, BorderLayout.EAST);
                stacked(card, trace, 0);
            }
        }
        stacked(inspector, card, 13);
    }

    private void receiptLines(JPanel card, String key, List<String> lines) {
        if (lines.isEmpty()) return;
        stacked(card, label(t(key), 13f, Font.BOLD, TEXT), 3);
        lines.forEach(line -> stacked(card, copy(line, TEXT), 6));
    }

    private List<String> related(String iri) {
        var links = new LinkedHashSet<String>();
        if (scene == null) return List.of();
        for (var edge : scene.path("edges")) {
            String source = edge.path("source").asText();
            String target = edge.path("target").asText();
            if (iri.equals(source) && !iri.equals(target)) links.add(target);
            if (iri.equals(target) && !iri.equals(source)) links.add(source);
        }
        return List.copyOf(links);
    }

    private static JsonNode find(JsonNode graph, String iri) {
        if (graph == null) return null;
        for (var node : graph.path("nodes")) if (iri.equals(node.path("iri").asText())) return node;
        return null;
    }

    void updateControls() {
        boolean idle = !owner.busy();
        live.setSelected(!modelView);
        model.setSelected(modelView);
        live.setEnabled(idle && scene != null);
        model.setEnabled(idle && schema != null);
        connect.setEnabled(idle);
        reload.setEnabled(idle);
        types.setEnabled(idle && !modelView && schema != null);
        search.setEnabled(idle && !modelView && schema != null);
        find.setEnabled(search.isEnabled());
        actionButtons.forEach(button -> button.setEnabled(idle && Boolean.TRUE.equals(button.getClientProperty("runnable"))));
        if (idle && queuedSelection != null && !selectionScheduled) {
            selectionScheduled = true;
            SwingUtilities.invokeLater(() -> {
                selectionScheduled = false;
                if (owner.busy() || queuedSelection == null) return;
                var node = find(modelView ? schema : scene, queuedSelection.path("iri").asText());
                queuedSelection = null;
                if (node != null) {
                    canvas.focus(node.path("iri").asText());
                }
            });
        }
    }

    boolean canClose() { return action.canClose(); }

    private void failure(String message) {
        notice.setText(message);
        owner.message(message, true);
    }

    private String actionName(String name) {
        if (project != null && project != example && project.action().equals(name)) return project.actionLabel();
        return project == example && words.containsKey("action." + name) ? t("action." + name) : StudioObjectReader.humanize(name);
    }

    private static String apiName(JsonNode suggestion) { return suggestion.path("actionType").path("apiName").asText(); }

    private String status(String name) { return words.containsKey("availability." + name) ? t("availability." + name) : t("blocked.reason"); }

    private String t(String name, Object... args) { return String.format(owner.text.locale(), words.getString(name), args); }

    private static JTextArea copy(String text, StudioLook.Tone color) {
        var area = paragraph(text, color);
        area.setColumns(24);
        area.setFocusable(true);
        return area;
    }

    private static JTextArea titleText(String text) {
        var area = copy(text, TEXT);
        area.setFont(area.getFont().deriveFont(Font.BOLD, 23));
        return area;
    }

    private static final class TypeChoice {
        final String iri;
        final String title;
        TypeChoice(String iri, String title) { this.iri = iri; this.title = title; }
        @Override public String toString() { return title; }
    }

    private static final class Receipt {
        final String id;
        final String title;
        final String target;
        final List<String> changes;
        final List<String> impacts;

        Receipt(String id, String title, String target, List<String> changes, List<String> impacts) {
            this.id = id;
            this.title = title;
            this.target = target;
            this.changes = List.copyOf(changes);
            this.impacts = List.copyOf(impacts);
        }
    }
}

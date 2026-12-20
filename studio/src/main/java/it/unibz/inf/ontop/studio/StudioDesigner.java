package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.ResourceBundle;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

/** The visual path to existing workspace configuration, OWL authoring, and the published Action catalog. */
final class StudioDesigner extends JPanel {
    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
    private final StudioWorkspaceSession owner;
    private final StudioBusinessClient client;
    private final ResourceBundle words;
    private final List<JButton> tools = new ArrayList<>();
    private final JTabbedPane pages = new JTabbedPane();
    private final JLabel banner = label("", 13f, Font.PLAIN, MUTED);
    private final JComboBox<StudioModelDraft.Kind> kinds = new JComboBox<>(StudioModelDraft.Kind.values());
    private final DefaultListModel<JsonNode> listedEntities = new DefaultListModel<>();
    private final JList<JsonNode> entityList = new JList<>(listedEntities);
    private final DefaultListModel<JsonNode> listedActions = new DefaultListModel<>();
    private final JList<JsonNode> actionList = new JList<>(listedActions);
    private final JPanel description = vertical(PANEL);
    private final JPanel actionInfo = vertical(PANEL);
    private final JButton edit;
    private final JButton choose;
    private JsonNode entities;
    private String loadedOntology;
    private StudioProject catalogProject;

    StudioDesigner(StudioWorkspaceSession owner, StudioBusinessClient client) {
        super(new BorderLayout(0, 14));
        this.owner = owner;
        this.client = client;
        words = ResourceBundle.getBundle("dyontop.studio.designer", owner.text.locale());
        setName("studio.design");
        background(this, BASE);
        setBorder(pad(16, 20));
        var head = panel(new BorderLayout(8, 0), BASE);
        var heading = vertical(BASE);
        stacked(heading, label(t("title"), 28f, Font.BOLD, TEXT), 4);
        banner.setName("studio.design.status");
        stacked(heading, banner, 0);
        head.add(heading, BorderLayout.CENTER);
        var commands = panel(new FlowLayout(FlowLayout.TRAILING, 5, 0), BASE);
        commands.add(tool("save", "save", false, owner::saveDesign));
        commands.add(tool("check", "check", false, this::validateDraft));
        commands.add(tool("preview", "preview", true, this::preview));
        head.add(commands, BorderLayout.EAST);
        add(head, BorderLayout.NORTH);

        edit = tool("edit", "edit", false, () -> {
            var entity = entityList.getSelectedValue();
            if (entity != null) edit(StudioModelDraft.Kind.valueOf(entity.path("kind").asText()), entity);
        });
        choose = tool("useAction", "useAction", true, this::chooseAction);
        pages.setName("studio.design.tabs");
        pages.addTab(t("data"), connection());
        pages.addTab(t("model"), modelPage());
        pages.addTab(t("actions"), actionPage());
        pages.setSelectedIndex(1);
        pages.addChangeListener(e -> open());
        add(pages, BorderLayout.CENTER);
        describeEntity();
        describeAction();
    }

    private JComponent connection() {
        var body = vertical(BASE);
        body.setBorder(pad(21, 14));
        stacked(body, card("data.connection", tool("connectData", "data.connect", true, () -> owner.navigate("setup"))), 12);
        stacked(body, card("data.import", tool("import", "data.open", false, owner::openProject)), 12);
        stacked(body, card("data.example", tool("example", "data.explore", false, () -> owner.navigate("ontology"))), 0);
        return scroll(body);
    }

    private JPanel card(String key, JButton control) {
        var card = vertical(PANEL);
        card.setBorder(pad(15, 16));
        stacked(card, label(t(key), 20f, Font.BOLD, TEXT), 8);
        stacked(card, paragraph(t(key + ".help"), MUTED), 12);
        stacked(card, control, 0);
        return card;
    }

    private JComponent modelPage() {
        var body = panel(new BorderLayout(0, 8), BASE);
        body.setBorder(pad(13, 8));
        var bar = panel(new FlowLayout(FlowLayout.LEADING, 6, 0), PANEL);
        bar.setBorder(pad(4, 7));
        kinds.setName("studio.design.kinds");
        kinds.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object v, int i, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, v instanceof StudioModelDraft.Kind
                        ? t("kind." + ((StudioModelDraft.Kind) v).name()) : "", i, selected, focus);
            }
        });
        kinds.addActionListener(e -> filterEntities());
        bar.add(kinds);
        bar.add(tool("add", "add", true, () -> edit((StudioModelDraft.Kind) kinds.getSelectedItem(), null)));
        bar.add(edit);
        body.add(bar, BorderLayout.NORTH);
        configureList(entityList, "entities", node -> node.path("name").asText());
        entityList.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) describeEntity(); });
        description.setBorder(pad(18, 18));
        body.add(columns(entityList, description), BorderLayout.CENTER);
        return body;
    }

    private JComponent actionPage() {
        var body = panel(new BorderLayout(0, 8), BASE);
        body.setBorder(pad(13, 8));
        var bar = panel(new FlowLayout(FlowLayout.LEADING, 6, 0), PANEL);
        bar.setBorder(pad(4, 7));
        bar.add(tool("catalog", "refreshCatalog", false, this::loadCatalog));
        bar.add(tool("aiAction", "aiAction", false, this::aiAction));
        bar.add(choose);
        var tryOnGraph = tool("testAction", "testAction", false, () -> owner.navigate("ontology"));
        bar.add(tryOnGraph);
        body.add(bar, BorderLayout.NORTH);
        configureList(actionList, "actions", node -> actionTitle(node.path("apiName").asText()));
        actionList.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) describeAction(); });
        actionInfo.setBorder(pad(18, 18));
        body.add(columns(actionList, actionInfo), BorderLayout.CENTER);
        return body;
    }

    private static JSplitPane columns(JList<JsonNode> list, JPanel detail) {
        var pane = scroll(list);
        pane.setPreferredSize(new Dimension(280, 0));
        pane.setMinimumSize(new Dimension(156, 0));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, pane, scroll(detail));
        split.setResizeWeight(0.18);
        split.setBorder(null);
        return split;
    }

    private void configureList(JList<JsonNode> list, String id, java.util.function.Function<JsonNode, String> title) {
        list.setName("studio.design." + id);
        list.setFixedCellHeight(39);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> owner, Object value, int i, boolean selected, boolean focus) {
                setBorder(pad(6, 11));
                return super.getListCellRendererComponent(owner, value instanceof JsonNode ? title.apply((JsonNode) value) : "", i, selected, focus);
            }
        });
    }

    void open() {
        if (owner.busy()) return;
        if (pages.getSelectedIndex() == 1) loadModel();
        if (pages.getSelectedIndex() == 2 && owner.designProject() != catalogProject) loadCatalog();
        updateControls();
    }

    private void loadModel() {
        var draft = owner.workspaceDraft();
        String ontology = draft.path("documents").path("ontology").asText();
        if (ontology.equals(loadedOntology)) return;
        banner.setText(t("readingModel"));
        owner.work(t("readingModel"), () -> StudioModelDraft.describe(draft), false, result -> {
            if (!result.path("ok").asBoolean()) { status(t("readError"), true); return; }
            loadedOntology = ontology;
            entities = result.path("entities");
            filterEntities();
            status(t("modelHelp"), false);
        });
    }

    private void filterEntities() {
        var kind = (StudioModelDraft.Kind) kinds.getSelectedItem();
        listedEntities.clear();
        if (entities != null && kind != null) entities.forEach(node -> {
            if (kind.name().equals(node.path("kind").asText())) listedEntities.addElement(node);
        });
        if (!listedEntities.isEmpty()) entityList.setSelectedIndex(0); else describeEntity();
    }

    private void describeEntity() {
        description.removeAll();
        var entity = entityList.getSelectedValue();
        if (entity == null) {
            stacked(description, label(t("emptyModel"), 20f, Font.BOLD, TEXT), 8);
            stacked(description, paragraph(t("emptyModel.help"), MUTED), 0);
        } else {
            stacked(description, label(t("kind." + entity.path("kind").asText()), 12f, Font.BOLD, ACCENT), 6);
            stacked(description, label(entity.path("name").asText(), 23f, Font.BOLD, TEXT), 12);
            if (entity.has("from")) stacked(description, paragraph(t("from") + "  ·  " + objectName(entity.path("from").asText()), TEXT), 6);
            if (entity.has("to")) stacked(description, paragraph(t("to") + "  ·  " + objectName(entity.path("to").asText()), TEXT), 10);
            String comment = entity.path("comment").asText();
            if (!comment.isBlank()) stacked(description, paragraph(comment, MUTED), 10);
            stacked(description, paragraph(t("modelHelp"), MUTED), 0);
        }
        description.revalidate();
        description.repaint();
        updateControls();
    }

    private void edit(StudioModelDraft.Kind kind, JsonNode prior) {
        if (kind == null || owner.busy()) return;
        var body = vertical(PANEL);
        var name = new JTextField(prior == null ? "" : prior.path("name").asText(), 31);
        name.setName("studio.design.entityName");
        var note = new JTextField(prior == null ? "" : prior.path("comment").asText(), 31);
        note.setName("studio.design.entityDescription");
        input(body, t("name"), name);
        input(body, t("description"), note);
        var from = new JComboBox<>(objectChoices().toArray(new Choice[0]));
        var to = new JComboBox<>(objectChoices().toArray(new Choice[0]));
        var datatype = new JComboBox<>(new Choice[]{new Choice(XSD + "string", t("datatype.text")),
                new Choice(XSD + "integer", t("datatype.integer")), new Choice(XSD + "decimal", t("datatype.decimal")),
                new Choice(XSD + "boolean", t("datatype.boolean")), new Choice(XSD + "date", t("datatype.date"))});
        from.setName("studio.design.relationFrom");
        to.setName("studio.design.relationTo");
        datatype.setName("studio.design.fieldType");
        if (prior == null && kind != StudioModelDraft.Kind.OBJECT) {
            if (from.getItemCount() == 0) { status(t("addObjectsFirst"), true); return; }
            input(body, t("from"), from);
            input(body, t(kind == StudioModelDraft.Kind.LINK ? "to" : "datatype"), kind == StudioModelDraft.Kind.LINK ? to : datatype);
            stacked(body, paragraph(t("mappingNotice"), MUTED), 4);
        }
        if (!owner.confirm(t(prior == null ? "add" : "edit"), body, "studio.design.entitySave", t("saveName"))) return;
        var draft = owner.workspaceDraft();
        String root = prior == null ? "" : prior.path("iri").asText();
        String source = choice(from);
        String target = choice(kind == StudioModelDraft.Kind.FIELD ? datatype : to);
        String label = name.getText().strip();
        String comment = note.getText().strip();
        if (label.isBlank()) { status(t("nameRequired"), true); return; }
        owner.work(t("editing"), () -> StudioModelDraft.edit(draft, kind, root, label, comment, source, target, owner.text.locale()),
                false, result -> {
                    if (!result.path("ok").asBoolean()) { status(t("editError"), true); return; }
                    owner.editOntologyDraft(result.path("ontology").asText());
                    loadModel();
                    status(t("draftChanged"), false);
                });
    }

    private void loadCatalog() {
        var project = owner.designProject();
        if (project == null || project.readOnly()) { status(t("needActionService"), true); return; }
        owner.work(t("readingActions"), trace -> client.catalog(project.endpoint(), project.token(), trace), false, result -> {
            if (!result.path("ok").asBoolean()) { status(t("actionError"), true); return; }
            catalogProject = project;
            listedActions.clear();
            result.path("response").path("actionTypes").forEach(listedActions::addElement);
            if (!listedActions.isEmpty()) actionList.setSelectedIndex(0); else describeAction();
            status(t("actionHelp"), false);
        });
    }

    private void describeAction() {
        actionInfo.removeAll();
        var action = actionList.getSelectedValue();
        if (action == null) {
            stacked(actionInfo, label(t("actions"), 20f, Font.BOLD, TEXT), 8);
            stacked(actionInfo, paragraph(t("needActionService"), MUTED), 0);
        } else {
            String classIri = action.path("targetClassIri").asText();
            stacked(actionInfo, label(actionTitle(action.path("apiName").asText()), 22f, Font.BOLD, TEXT), 8);
            stacked(actionInfo, paragraph(t("target", classIri.isBlank() ? action.path("objectType").asText() : objectName(classIri)), MUTED), 15);
            stacked(actionInfo, label(t("parameters"), 14f, Font.BOLD, ACCENT), 7);
            String target = action.path("targetParameter").asText();
            for (var parameter : action.path("parameters")) {
                String field = parameter.path("name").asText();
                if (field.equals(target)) {
                    stacked(actionInfo, paragraph(t("targetAuto"), MUTED), 7);
                    continue;
                }
                String label = parameter.path("label").asText(StudioObjectReader.humanize(field));
                String type = parameter.path("datatype").asText();
                String datatype = type.substring(type.lastIndexOf('#') + 1);
                String key = "datatype." + datatype;
                stacked(actionInfo, paragraph(label + "  ·  " + (words.containsKey(key) ? t(key) : t("datatype.text"))
                        + "  ·  " + t(parameter.path("required").asBoolean() ? "required" : "optional"), TEXT), 7);
            }
            stacked(actionInfo, paragraph(t("actionHelp"), MUTED), 6);
        }
        actionInfo.revalidate();
        actionInfo.repaint();
        updateControls();
    }

    private void chooseAction() {
        var action = actionList.getSelectedValue();
        var project = owner.designProject();
        if (action == null || project == null || !canUse(action)) return;
        var body = vertical(PANEL);
        var name = new JTextField(actionTitle(action.path("apiName").asText()), 29);
        name.setName("studio.design.actionName");
        input(body, t("name"), name);
        stacked(body, paragraph(t("actionHelp"), MUTED), 4);
        if (!owner.confirm(t("useAction"), body, "studio.design.actionSave", t("saveName"))) return;
        String iri = action.path("targetClassIri").asText(project.classIri());
        if (iri.isBlank()) iri = project.classIri();
        String label = name.getText().strip();
        if (label.isBlank() || label.length() > 100) { status(t("nameRequired"), true); return; }
        owner.applyDesign(project.forObjectAction(iri, objectName(iri), action.path("apiName").asText(), label), "business");
    }

    private void preview() {
        var project = owner.designProject();
        if (project == null) { status(t("needData"), true); return; }
        String draft = owner.workspaceDraft().path("documents").path("ontology").asText();
        if (draft.equals(project.workspace().path("documents").path("ontology").asText())) {
            owner.navigate("ontology");
            return;
        }
        owner.applyDesign(project.withOntology(draft), "ontology");
    }

    private void validateDraft() {
        var draft = owner.workspaceDraft().put("mode", "validate");
        status(t("checkingDraft"), false);
        owner.run(t("checkingDraft"), StudioRuntime.Operation.QUERY, draft, false, result -> {
            boolean ok = result.path("ok").asBoolean();
            status(t(ok ? "draftValid" : "draftInvalid"), !ok);
        });
    }

    void aiAction() { aiAction(""); }

    void aiAction(String request) {
        if (owner.busy()) return;
        var base = owner.workspaceDraft();
        var source = StudioWorkspace.read(base);
        if (!source.has("ontology") || !source.has("mapping") || !source.has("jdbc")) {
            status(t("aiNeedsGraph"), true);
            return;
        }
        status(t("aiPreparing"), false);
        owner.work(t("aiPreparing"), () -> {
            var model = StudioModelDraft.describe(base);
            var jdbc = source.properties("jdbc");
            if (!jdbc.getProperty("jdbc.url", "").startsWith("jdbc:postgresql:")) {
                return StudioRuntime.JSON.createObjectNode().put("ok", false).put("needsPostgres", true);
            }
            var tables = StudioTableImport.tables(owner.runtime, jdbc);
            model.set("tables", tables.path("tables"));
            return model;
        }, false, result -> {
            if (!result.path("ok").asBoolean()) {
                status(t(result.path("needsPostgres").asBoolean() ? "aiNeedsTable" : "aiNeedsGraph"), true);
                return;
            }
            var objects = new JComboBox<Choice>();
            objects.setName("studio.design.ai.object");
            var tables = new JComboBox<Choice>();
            tables.setName("studio.design.ai.table");
            var relation = new java.util.LinkedHashMap<String, JsonNode>();
            for (var table : result.path("tables")) {
                String id = table.path("display").asText();
                if (!id.matches("[a-z_][a-z_0-9]{0,62}\\.[a-z_][a-z_0-9]{0,62}") || id.startsWith("dy_action.")) continue;
                relation.put(id, table);
                tables.addItem(new Choice(id, id));
            }
            for (var entity : result.path("entities")) {
                if (!"OBJECT".equals(entity.path("kind").asText())) continue;
                var option = new Choice(entity.path("iri").asText(), entity.path("name").asText());
                objects.addItem(option);
                var project = owner.designProject();
                if (project != null && option.iri.equals(project.classIri())) objects.setSelectedItem(option);
            }
            if (objects.getItemCount() == 0 || tables.getItemCount() == 0) {
                status(t("aiNeedsTable"), true);
                return;
            }
            Runnable preferMappedTable = () -> {
                var current = (Choice) objects.getSelectedItem();
                for (int i = 0; i < tables.getItemCount(); i++) {
                    String table = tables.getItemAt(i).iri;
                    String tableName = table.substring(table.indexOf('.') + 1).replace("_", "");
                    String objectName = current.name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
                    if (current.iri.equals("https://dyontop.org/studio/generated/" + table)
                            || tableName.equals(objectName) || tableName.equals(objectName + "s")) {
                        tables.setSelectedIndex(i);
                        break;
                    }
                }
            };
            objects.addActionListener(event -> preferMappedTable.run());
            preferMappedTable.run();
            var body = vertical(PANEL);
            stacked(body, paragraph(t("aiScope"), MUTED), 12);
            input(body, t("aiObject"), objects);
            input(body, t("aiTable"), tables);
            if (!owner.confirm(t("aiAction"), body, "studio.design.ai.continue", t("aiContinue"))) return;
            String target = choice(objects);
            var selected = relation.get(choice(tables));
            StudioAiDialog.show(owner, false, request, (command, provider, goal) -> StudioAiDraft.action(command, provider, goal,
                    base, target, StudioTableImport.actionTable(owner.runtime, source.properties("jdbc"), selected), owner.text.locale()),
                    proposal -> {
                        if (!base.equals(owner.workspaceDraft())) { status(t("aiDraftChanged"), true); return; }
                        owner.stageActionDraft(proposal.workspace);
                        status(t("aiStaged", proposal.name), false);
                    });
        });
    }

    private List<Choice> objectChoices() {
        var choices = new ArrayList<Choice>();
        if (entities != null) entities.forEach(entity -> {
            if (StudioModelDraft.Kind.OBJECT.name().equals(entity.path("kind").asText())) {
                choices.add(new Choice(entity.path("iri").asText(), entity.path("name").asText()));
            }
        });
        return choices;
    }

    private String objectName(String iri) {
        if (iri.isBlank()) return t("unspecified");
        for (var choice : objectChoices()) if (iri.equals(choice.iri)) return choice.name;
        String fieldType = iri.replace(XSD, "");
        return words.containsKey("datatype." + fieldType) ? t("datatype." + fieldType) : StudioObjectReader.humanize(iri);
    }

    void updateControls() {
        boolean idle = !owner.busy();
        tools.forEach(control -> control.setEnabled(idle));
        edit.setEnabled(idle && entityList.getSelectedValue() != null);
        choose.setEnabled(idle && owner.profile() != null && canUse(actionList.getSelectedValue()));
    }

    private static boolean canUse(JsonNode action) {
        return action != null && !"CREATE".equals(action.path("targetMode").asText())
                && !action.path("targetParameter").asText().isBlank();
    }

    private static String choice(JComboBox<Choice> combo) {
        return combo.getSelectedItem() instanceof Choice ? ((Choice) combo.getSelectedItem()).iri : "";
    }

    private String actionTitle(String name) {
        return words.containsKey("action." + name) ? t("action." + name) : StudioObjectReader.humanize(name);
    }

    private JButton tool(String id, String key, boolean primary, Runnable run) {
        var control = button("studio.design." + id, t(key), primary);
        control.addActionListener(e -> run.run());
        tools.add(control);
        return control;
    }

    private static void input(JPanel body, String text, JComponent editor) {
        var caption = label(text, 13f, Font.BOLD, TEXT);
        caption.setLabelFor(editor);
        stacked(body, caption, 4);
        stacked(body, editor, 12);
    }

    private void status(String value, boolean error) {
        banner.setText(value);
        foreground(banner, error ? AMBER : MUTED);
        owner.message(value, error);
    }

    private String t(String key, Object... args) { return String.format(owner.text.locale(), words.getString(key), args); }

    private static final class Choice {
        final String iri;
        final String name;
        Choice(String iri, String name) { this.iri = iri; this.name = name; }
        @Override public String toString() { return name; }
    }
}

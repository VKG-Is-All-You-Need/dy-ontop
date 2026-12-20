package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.ResourceBundle;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioProjectSetup extends JPanel {
    private final StudioWorkspaceSession owner;
    private final StudioBusinessClient client;
    private final ResourceBundle words = ResourceBundle.getBundle("dyontop.studio.setup");
    private final List<JComponent> controls = new ArrayList<>();
    private final JTextField name = field("name");
    private final JTextField url = field("jdbcUrl");
    private final JComboBox<Choice> drivers = combo("driver");
    private final JTextField user = field("jdbcUser");
    private final JPasswordField password = track("jdbcPassword", new JPasswordField(30));
    private final JTextField endpoint = field("endpoint");
    private final JPasswordField token = track("token", new JPasswordField(30));
    private final JComboBox<Choice> classes = combo("class");
    private final JComboBox<Choice> actions = combo("action");
    private final JComboBox<Choice> tables = combo("table");
    private final JTextField objectLabel = field("objectLabel");
    private final JTextField actionLabel = field("actionLabel");
    private final JLabel source = label("", 13, Font.PLAIN, MUTED);
    private final JLabel catalogStatus = label("", 13, Font.PLAIN, MUTED);
    private ObjectNode workspace;
    private Properties connection = new Properties();
    private Properties tableConnection;
    private JsonNode catalog = JSON.createObjectNode();
    private String loadedEndpoint = "";
    private String loadedToken = "";
    private String selectedAction = "";
    private String titleProperty = "";

    StudioProjectSetup(StudioWorkspaceSession owner, StudioBusinessClient client) {
        super(new BorderLayout());
        this.owner = owner;
        this.client = client;
        setName("studio.setup");
        source.setName("studio.setup.source");
        background(this, BASE);
        var body = panel(new GridBagLayout(), BASE);
        body.setBorder(pad(12, 18));
        int row = 0;
        wide(body, row++, label(t("title"), 26, Font.BOLD, TEXT));
        wide(body, row++, explanation("intro", 2, 55));
        form(body, row++, "name", name);
        wide(body, row++, line(command("open", false, owner::openProject), command("zip", false, this::importZip),
                command("active", false, () -> loadWorkspace(owner.workspaceDraft(), t("active")))));
        wide(body, row++, label(t("sourceHeading"), 18, Font.BOLD, TEXT));
        wide(body, row++, line(command("ontology", false, () -> importPart("ontology", "owl", "ttl", "rdf", "xml", "ofn", "omn")),
                command("mapping", false, () -> importPart("mapping", "obda", "ttl")),
                command("properties", false, () -> importPart("jdbc", "properties"))));
        wide(body, row++, source);
        form(body, row++, "jdbcUrl", url);
        form(body, row++, "driver", line(drivers, command("install", false, this::installDriver)));
        form(body, row++, "jdbcUser", user);
        form(body, row++, "jdbcPassword", password);
        form(body, row++, "table", line(tables, command("browse", false, this::browseTables),
                command("generate", false, this::generateMapping), command("generateGraph", false, this::generateGraph)));
        wide(body, row++, line(command("aiGraph", false, this::aiGraph)));
        wide(body, row++, explanation("generateHint", 2, 55));
        wide(body, row++, label(t("actionHeading"), 18, Font.BOLD, TEXT));
        form(body, row++, "endpoint", endpoint);
        form(body, row++, "token", token);
        wide(body, row++, line(command("catalog", false, this::loadCatalog), catalogStatus));
        form(body, row++, "class", line(classes, command("discover", false, this::discoverClasses)));
        form(body, row++, "action", actions);
        form(body, row++, "objectLabel", objectLabel);
        form(body, row++, "actionLabel", actionLabel);
        wide(body, row++, line(command("save", true, this::save)));
        var spacer = constraints(0, row, 2);
        spacer.weighty = 1;
        body.add(Box.createVerticalGlue(), spacer);
        var scroll = new JScrollPane(body);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        add(scroll);
        classes.addActionListener(event -> filterActions(choice(classes) == null ? "" : choice(classes).id));
    }

    void open(StudioProject current) {
        tables.removeAllItems();
        classes.removeAllItems();
        actions.removeAllItems();
        catalog = JSON.createObjectNode();
        loadedEndpoint = "";
        loadedToken = "";
        catalogStatus.setText("");
        var settings = current == null ? JSON.createObjectNode() : current.settings();
        name.setText(settings.path("name").asText(""));
        String service = settings.path("endpoint").asText();
        endpoint.setText(service.isBlank() ? "http://127.0.0.1:" + owner.runtime.actionPort() : service);
        token.setText(current == null ? "" : current.token());
        objectLabel.setText(settings.path("objectLabel").asText(""));
        actionLabel.setText(settings.path("actionLabel").asText(""));
        selectedAction = settings.path("action").asText("");
        titleProperty = settings.path("titleProperty").asText("");
        loadWorkspace(current == null ? JSON.createObjectNode().put("format", "obda") : current.workspace(),
                current == null ? t("empty") : current.name());
        String iri = settings.path("classIri").asText("");
        if (!iri.isBlank()) classes.addItem(new Choice(iri, iri, null));
        updateControls();
    }

    void updateControls() {
        controls.forEach(control -> control.setEnabled(!owner.busy()));
    }

    void importedWorkspace(ObjectNode input, String description) {
        loadWorkspace(input, description);
    }

    void useExampleForAi(StudioProject example) {
        if (url.getText().isBlank()) loadWorkspace(example.workspace(), example.name());
    }

    private void loadWorkspace(ObjectNode input, String description) {
        workspace = input.deepCopy();
        documents();
        try {
            connection = StudioWorkspace.read(workspace).properties("jdbc");
        } catch (Exception e) {
            connection = new Properties();
            owner.message(t("badProperties"), true);
        }
        url.setText(connection.getProperty("jdbc.url", ""));
        user.setText(connection.getProperty("jdbc.user", ""));
        password.setText(connection.getProperty("jdbc.password", ""));
        refreshDrivers(connection.getProperty("jdbc.driver", ""));
        clearClasses();
        tables.removeAllItems();
        source.setText(description);
    }

    private void refreshDrivers(String selected) {
        drivers.removeAllItems();
        drivers.addItem(new Choice("", t("automatic"), null));
        owner.runtime.drivers().forEach(driver -> {
            String id = driver.path("driver").asText();
            drivers.addItem(new Choice(id, driver.path("name").asText()
                    + (driver.path("installed").asBoolean() ? "" : t("available")), driver));
        });
        if (!selected.isBlank() && !select(drivers, selected)) {
            drivers.addItem(new Choice(selected, selected, null));
            select(drivers, selected);
        }
    }

    private void installDriver() {
        var selected = choice(drivers);
        JsonNode driver = selected == null ? null : selected.value;
        if (driver == null) {
            for (JsonNode item : owner.runtime.drivers()) {
                if (url.getText().strip().startsWith(item.path("prefix").asText())) driver = item;
            }
        }
        if (driver == null) {
            owner.message(t("chooseDriver"), true);
            return;
        }
        String driverClass = driver.path("driver").asText();
        owner.run(t("install"), StudioRuntime.Operation.DRIVER,
                JSON.createObjectNode().put("id", driver.path("id").asText()), false, result -> {
                    if (succeeded(result)) {
                        refreshDrivers(driverClass);
                        owner.message(t("driverReady"), false);
                    }
                });
    }

    private ObjectNode documents() {
        return workspace.path("documents").isObject() ? (ObjectNode) workspace.get("documents") : workspace.putObject("documents");
    }

    private void clearClasses() {
        classes.removeAllItems();
        filterActions("");
    }

    private void importZip() {
        Path file = choose(t("zip"), "zip");
        if (file == null) return;
        owner.work(t("zip"), () -> StudioWorkspace.openArchive(file).put("ok", true), false, result -> {
            if (succeeded(result)) loadWorkspace(result, file.getFileName().toString());
        });
    }

    private void importPart(String key, String... extensions) {
        Path file = choose(t(key.equals("jdbc") ? "properties" : key), extensions);
        if (file == null) return;
        owner.work(t("importing"), () -> {
            byte[] bytes;
            try (var input = Files.newInputStream(file)) {
                bytes = input.readNBytes(StudioWorkspace.MAX_BYTES + 1);
            }
            if (bytes.length > StudioWorkspace.MAX_BYTES) throw new IllegalArgumentException(t("oversize"));
            String content = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (key.equals("jdbc")) readProperties(content);
            return JSON.createObjectNode().put("ok", true).put("content", content);
        }, false, result -> {
            if (!succeeded(result)) return;
            documents().put(key, result.path("content").asText());
            if (key.equals("mapping")) {
                titleProperty = "";
                workspace.put("format", file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".obda") ? "obda" : "r2rml");
            }
            if (key.equals("jdbc")) loadWorkspace(workspace, file.getFileName().toString());
            else {
                clearClasses();
                source.setText(file.getFileName().toString());
            }
        });
    }

    private ObjectNode snapshot() {
        var draft = workspace.deepCopy();
        var output = new StringWriter();
        try {
            jdbc().store(output, null);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        ((ObjectNode) draft.path("documents")).put("jdbc", output.toString());
        return draft;
    }

    private Properties jdbc() {
        var properties = new Properties();
        properties.putAll(connection);
        properties.setProperty("jdbc.url", url.getText().strip());
        properties.setProperty("jdbc.user", user.getText());
        properties.setProperty("jdbc.password", new String(password.getPassword()));
        properties.remove("jdbc.driver");
        var selected = choice(drivers);
        if (selected != null && !selected.id.isBlank()) properties.setProperty("jdbc.driver", selected.id);
        return properties;
    }

    private boolean hasConnection() {
        if (url.getText().strip().startsWith("jdbc:")) return true;
        owner.message(t("needConnection"), true);
        return false;
    }

    private boolean hasMapping() {
        if (!hasConnection()) return false;
        if (!documents().path("mapping").asText().isBlank()) return true;
        owner.message(t("needMapping"), true);
        return false;
    }

    private void discoverClasses() {
        if (!hasMapping()) return;
        var draft = snapshot();
        owner.work(t("discover"), trace -> client.discover(draft, trace), false, result -> {
            if (!succeeded(result)) return;
            String previous = choice(classes) == null ? "" : choice(classes).id;
            classes.removeAllItems();
            result.path("classes").forEach(item -> {
                String iri = item.path("iri").asText();
                String label = item.path("label").asText("");
                if (!iri.isBlank()) classes.addItem(new Choice(iri, label.isBlank() || label.equals(iri) ? iri : label + "  ·  " + iri, item));
            });
            select(classes, previous);
            autoSelectClass();
            owner.message(classes.getItemCount() == 0 ? t("noClasses") : t("classesReady"), classes.getItemCount() == 0);
        });
    }

    private void loadCatalog() {
        String service = endpoint.getText().strip();
        String credential = new String(token.getPassword());
        owner.work(t("catalog"), trace -> client.catalog(service, credential, trace), false, result -> {
            if (!succeeded(result)) return;
            catalog = result.path("response");
            loadedEndpoint = service;
            loadedToken = credential;
            catalogStatus.setText(catalog.path("ontology").asText(""));
            autoSelectClass();
            var selected = choice(classes);
            filterActions(selected == null ? "" : selected.id);
            if (actions.getItemCount() == 0) owner.message(t("noActions"), true);
        });
    }

    private void autoSelectClass() {
        if (classes.getItemCount() < 2) return;
        String targetClass = "";
        for (JsonNode item : catalog.path("actionTypes")) {
            if (!existingAction(item)) continue;
            String iri = item.path("targetClassIri").asText("");
            if (iri.isBlank()) continue;
            if (!targetClass.isBlank() && !targetClass.equals(iri)) return;
            targetClass = iri;
        }
        if (!targetClass.isBlank()) select(classes, targetClass);
    }

    private boolean existingAction(JsonNode item) {
        return !"CREATE".equalsIgnoreCase(item.path("targetMode").asText())
                && !item.path("targetParameter").asText().isBlank()
                && !item.path("apiName").asText().isBlank();
    }

    private void filterActions(String iri) {
        Choice previous = choice(actions);
        actions.removeAllItems();
        catalog.path("actionTypes").forEach(item -> {
            String expected = item.path("targetClassIri").asText("");
            if (existingAction(item) && (iri.isBlank() || expected.isBlank() || iri.equals(expected))) {
                String apiName = item.path("apiName").asText();
                String target = item.path("objectType").asText("");
                actions.addItem(new Choice(apiName, target.isBlank() ? apiName : apiName + "  ·  " + target, item));
            }
        });
        select(actions, previous == null ? selectedAction : previous.id);
    }

    private void save() {
        if (!hasMapping()) return;
        Choice object = choice(classes);
        Choice action = choice(actions);
        if (object == null || action == null) {
            owner.message(t("needPair"), true);
            return;
        }
        String credential = new String(token.getPassword());
        if (!endpoint.getText().strip().equals(loadedEndpoint) || !credential.equals(loadedToken)) {
            owner.message(t("reloadCatalog"), true);
            return;
        }
        String projectName = name.getText().strip();
        if (projectName.isBlank()) {
            projectName = objectLabel.getText().strip();
            if (projectName.isBlank() && object.value != null) projectName = object.value.path("label").asText("");
            if (projectName.isBlank()) projectName = action.value.path("objectType").asText(action.id);
        }
        String label = objectLabel.getText().strip();
        if (label.isBlank()) label = projectName;
        var settings = JSON.createObjectNode().put("name", projectName).put("classIri", object.id)
                .put("objectLabel", label).put("action", action.id).put("actionLabel", actionLabel.getText().strip())
                .put("endpoint", loadedEndpoint).put("ontology", catalog.path("ontology").asText(""));
        if (!titleProperty.isBlank()) settings.put("titleProperty", titleProperty);
        try {
            owner.useProject(new StudioProject(snapshot(), settings, credential));
        } catch (IllegalArgumentException e) {
            owner.message(e.getMessage(), true);
        }
    }

    private void browseTables() {
        browseTables(() -> {});
    }

    private void browseTables(Runnable ready) {
        if (!hasConnection()) return;
        Properties jdbc = jdbc();
        owner.work(t("browse"), () -> StudioTableImport.tables(owner.runtime, jdbc), false, result -> {
            if (!succeeded(result)) return;
            tableConnection = jdbc;
            tables.removeAllItems();
            result.path("tables").forEach(item -> tables.addItem(new Choice(item.path("display").asText(),
                    item.path("display").asText(), item)));
            if (tables.getItemCount() == 0) owner.message(t("noTables"), true);
            else ready.run();
        });
    }

    private void generateMapping() {
        Choice table = choice(tables);
        if (table == null || !jdbc().equals(tableConnection)) {
            owner.message(t("noTables"), true);
            return;
        }
        Choice action = choice(actions);
        String iri = action == null ? "" : action.value.path("targetClassIri").asText("");
        String template = action == null ? "" : action.value.path("targetIriTemplate").asText("");
        String suggested = action == null ? StudioObjectReader.humanize(table.value.path("name").asText())
                : StudioObjectReader.humanize(action.value.path("objectType").asText());
        var businessName = new JTextField(suggested, 32);
        businessName.setName("studio.setup.import.name");
        var classField = new JTextField(iri, 36);
        classField.setName("studio.setup.import.classIri");
        var pattern = new JTextField(template, 36);
        pattern.setName("studio.setup.import.template");
        var form = panel(new GridBagLayout(), PANEL);
        form(form, 0, "businessName", businessName);
        wide(form, 1, explanation("generateHelp", 2, 42));
        var advanced = new javax.swing.JCheckBox(t("advancedIdentity"));
        advanced.setName("studio.setup.import.advanced");
        wide(form, 2, advanced);
        var identifiers = panel(new GridBagLayout(), PANEL);
        form(identifiers, 0, "classIri", classField);
        form(identifiers, 1, "template", pattern);
        wide(identifiers, 2, explanation("templateHelp", 3, 44));
        identifiers.setVisible(false);
        wide(form, 3, identifiers);
        advanced.addActionListener(e -> {
            identifiers.setVisible(advanced.isSelected());
            javax.swing.SwingUtilities.getWindowAncestor(form).pack();
        });
        if (!owner.confirm(t("generate"), form, "studio.setup.import.confirm", t("generate"))) return;
        Properties jdbc = jdbc();
        String classIri = classField.getText().strip();
        String iriTemplate = pattern.getText().strip();
        String label = businessName.getText().strip();
        owner.work(t("generate"), () -> {
            var generated = StudioTableImport.mapping(owner.runtime, jdbc, table.value, classIri, iriTemplate);
            if (label.isBlank()) return generated;
            var draft = JSON.createObjectNode().put("format", "obda");
            draft.putObject("documents").put("ontology", generated.path("ontology").asText());
            var annotated = StudioModelDraft.edit(draft, StudioModelDraft.Kind.OBJECT,
                    generated.path("classIri").asText(), label, "", "", "", owner.text.locale());
            return generated.put("ontology", annotated.path("ontology").asText());
        }, false, result -> {
            if (!succeeded(result)) return;
            documents().put("ontology", result.path("ontology").asText()).put("mapping", result.path("mapping").asText());
            workspace.put("format", "obda");
            titleProperty = "";
            if (!label.isBlank()) objectLabel.setText(label);
            source.setText(table.label);
            discoverClasses();
        });
    }

    private boolean succeeded(ObjectNode result) {
        if (result.path("ok").asBoolean()) return true;
        owner.message(result.path("message").asText(t("failure")), true);
        return false;
    }

    private void generateGraph() {
        var primary = choice(tables);
        if (primary == null || !jdbc().equals(tableConnection)) {
            owner.message(t("noTables"), true);
            return;
        }
        var selected = chooseGraphTables(primary, false);
        if (selected == null) return;
        if (!selected.contains(primary) || selected.size() < 2 || selected.size() > 8) {
            owner.message(t("chooseGraphTables"), true);
            return;
        }
        var serviceAction = choice(actions);
        String targetClass = serviceAction == null ? "" : serviceAction.value.path("targetClassIri").asText();
        String template = serviceAction == null ? "" : serviceAction.value.path("targetIriTemplate").asText();
        Properties settings = jdbc();
        var selectedTables = selected.stream().map(table -> table.value).collect(java.util.stream.Collectors.toList());
        owner.work(t("generateGraph"), () -> StudioTableImport.graphMapping(owner.runtime, settings,
                selectedTables, primary.value, targetClass, template), false, result -> {
            if (!succeeded(result)) return;
            documents().put("ontology", result.path("ontology").asText()).put("mapping", result.path("mapping").asText());
            workspace.put("format", "obda");
            titleProperty = "";
            source.setText(String.format(owner.text.locale(), t("graphBuilt"), selected.size(), result.path("links").asInt()));
            discoverClasses();
        });
    }

    void aiGraph() {
        if (owner.busy() || !hasConnection()) return;
        if (choice(tables) == null || !jdbc().equals(tableConnection)) browseTables(this::aiGraph);
        else {
            var primary = choice(tables);
            var selected = chooseGraphTables(primary, true);
            if (selected == null) return;
            if (selected.isEmpty() || selected.size() > 8 || !selected.contains(primary)) {
                owner.message(t("aiTables"), true);
                return;
            }
            var jdbc = jdbc();
            var connection = snapshot().path("documents").path("jdbc").asText();
            var selectedTables = selected.stream().map(entry -> entry.value).collect(java.util.stream.Collectors.toList());
            owner.work(t("aiPreparing"), () -> StudioTableImport.graphMapping(owner.runtime, jdbc, selectedTables, primary.value,
                    "", ""), false, mapping -> {
                if (succeeded(mapping)) StudioAiDialog.show(owner, true,
                        (command, provider, request) -> StudioAiDraft.graph(command, provider, request, mapping, connection, owner.text.locale()),
                        draft -> owner.window().openGeneratedGraph(StudioProject.readOnly(draft.workspace, draft.name, draft.primary)));
            });
        }
    }

    private List<Choice> chooseGraphTables(Choice primary, boolean assistant) {
        var options = new DefaultListModel<Choice>();
        for (int index = 0; index < tables.getItemCount(); index++) options.addElement(tables.getItemAt(index));
        var list = new JList<>(options);
        list.setName(assistant ? "studio.setup.ai.tables" : "studio.setup.graph.tables");
        list.setSelectedValue(primary, true);
        list.setVisibleRowCount(9);
        var body = panel(new BorderLayout(0, 10), PANEL);
        body.add(explanation(assistant ? "aiGraphHelp" : "generateGraphHelp", 3, 44), BorderLayout.NORTH);
        body.add(scroll(list), BorderLayout.CENTER);
        String title = t(assistant ? "aiGraph" : "generateGraph");
        return owner.confirm(title, body, assistant ? "studio.setup.ai.confirm" : "studio.setup.graph.confirm", title)
                ? list.getSelectedValuesList() : null;
    }

    private static Properties readProperties(String content) throws java.io.IOException {
        var properties = new Properties();
        properties.load(new StringReader(content));
        return properties;
    }

    private Path choose(String title, String... extensions) {
        var chooser = new JFileChooser();
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter(title, extensions));
        return chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }

    private JTextField field(String key) { return track(key, new JTextField(30)); }

    private JComboBox<Choice> combo(String key) {
        var combo = track(key, new JComboBox<Choice>());
        combo.setPrototypeDisplayValue(new Choice("", "https://example.org/ontology/Object type", null));
        return combo;
    }

    private <C extends JComponent> C track(String key, C component) {
        component.setName("studio.setup." + key);
        controls.add(component);
        return component;
    }

    private JButton command(String key, boolean primary, Runnable run) {
        var control = button("studio.setup." + key, t(key), primary);
        controls.add(control);
        control.addActionListener(event -> run.run());
        return control;
    }

    private static Choice choice(JComboBox<Choice> input) { return (Choice) input.getSelectedItem(); }

    private static boolean select(JComboBox<Choice> input, String id) {
        for (int i = 0; i < input.getItemCount(); i++) {
            if (input.getItemAt(i).id.equals(id)) {
                input.setSelectedIndex(i);
                return true;
            }
        }
        return false;
    }

    private static JPanel line(JComponent... items) {
        var row = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
        row.setOpaque(false);
        for (JComponent item : items) row.add(item);
        return row;
    }

    private static GridBagConstraints constraints(int column, int row, int span) {
        var position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = row;
        position.gridwidth = span;
        position.anchor = GridBagConstraints.LINE_START;
        position.insets = new Insets(4, 5, 4, 5);
        return position;
    }

    private static void wide(JPanel body, int row, JComponent item) {
        var position = constraints(0, row, 2);
        position.weightx = 1;
        position.fill = GridBagConstraints.HORIZONTAL;
        body.add(item, position);
    }

    private void form(JPanel body, int row, String key, JComponent input) {
        var caption = label(t(key), 13, Font.PLAIN, TEXT);
        caption.setLabelFor(input);
        body.add(caption, constraints(0, row, 1));
        body.add(input, constraints(1, row, 1));
    }

    private JTextArea explanation(String key, int rows, int columns) {
        var text = paragraph(t(key), MUTED);
        text.setRows(rows);
        text.setColumns(columns);
        return text;
    }

    private String t(String key) { return words.getString(key); }

    private static final class Choice {
        final String id;
        final String label;
        final JsonNode value;

        Choice(String id, String label, JsonNode value) {
            this.id = id;
            this.label = label;
            this.value = value;
        }

        @Override public String toString() { return label; }
    }
}

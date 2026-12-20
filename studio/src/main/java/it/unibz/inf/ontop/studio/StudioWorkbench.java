package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.fife.ui.rsyntaxtextarea.AbstractTokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioWorkbench extends JPanel {
    private static final List<String> DOCUMENTS = List.of(
            "query", "mapping", "ontology", "jdbc", "definitions", "writes", "workflows", "server");

    private final StudioWorkspaceSession owner;
    private final java.util.ResourceBundle words = java.util.ResourceBundle.getBundle("dyontop.studio.workbench");
    private final List<JComponent> controls = new ArrayList<>();
    private final JList<String> documents = new JList<>(DOCUMENTS.stream().map(key -> words.getString("document." + key)).toArray(String[]::new));
    private final JComboBox<String> format = new JComboBox<>(new String[]{"OBDA", "R2RML"});
    private final JLabel source = label("", 13, Font.PLAIN, MUTED);
    private final JLabel resultStatus = label("", 13, Font.PLAIN, MUTED);
    private final org.fife.ui.rsyntaxtextarea.RSyntaxTextArea editor = editor(true);
    private final org.fife.ui.rsyntaxtextarea.RSyntaxTextArea output = editor(false);
    private final JTextArea trace = new JTextArea();
    private final JTable results = new JTable();
    private final JTabbedPane diagnostics = new JTabbedPane();
    private final Map<String, ObjectNode> steps = new LinkedHashMap<>();
    private ObjectNode workspace;
    private ObjectNode baseline;
    private Path file;
    private String active = "query";
    private boolean loading;
    private JsonNode resultRows;
    private ObjectNode pendingAction;

    StudioWorkbench(StudioWorkspaceSession owner, ObjectNode initialWorkspace, Path initialFile) {
        super(new BorderLayout(0, 10));
        this.owner = owner;
        var tokenFactory = (AbstractTokenMakerFactory) TokenMakerFactory.getDefaultInstance();
        tokenFactory.putMapping("text/dyontop-rdf", StudioWorkbenchRdfLexer.class.getName());
        setName("studio.config");
        background(this, BASE);
        setBorder(pad(16, 20));

        var heading = panel(new BorderLayout(8, 8), BASE);
        var title = panel(new BorderLayout(8, 0), BASE);
        title.add(label(words.getString("title"), 23f, Font.BOLD, TEXT), BorderLayout.WEST);
        title.add(source, BorderLayout.EAST);
        heading.add(title, BorderLayout.NORTH);
        var workspaceTools = panel(new FlowLayout(FlowLayout.LEADING, 5, 0), BASE);
        addButton(workspaceTools, "open", words.getString("open"), false, this::open);
        addButton(workspaceTools, "save", words.getString("save"), false, () -> save(false));
        addButton(workspaceTools, "saveAs", words.getString("saveAs"), false, () -> save(true));
        addButton(workspaceTools, "import", words.getString("import"), false, this::importFile);
        addButton(workspaceTools, "drivers", words.getString("drivers"), false, this::showDrivers);
        addButton(workspaceTools, "connection", words.getString("connection"), false, this::showConnection);
        addButton(workspaceTools, "local", words.getString("local"), false, this::openLocal);
        workspaceTools.getComponent(workspaceTools.getComponentCount() - 1).setVisible(owner.runtime.hasLocalOrders());
        heading.add(toolbar(workspaceTools), BorderLayout.CENTER);
        add(heading, BorderLayout.NORTH);

        var documentPanel = panel(new BorderLayout(0, 7), PANEL);
        documentPanel.setBorder(pad(9, 9));
        documentPanel.add(label(words.getString("files"), 14, Font.BOLD, TEXT), BorderLayout.NORTH);
        documents.setName("studio.config.documents");
        documents.setFixedCellHeight(31);
        documents.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        documents.setSelectedIndex(0);
        documents.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && documents.getSelectedIndex() >= 0) {
                active = DOCUMENTS.get(documents.getSelectedIndex());
                showDocument();
            }
        });
        documentPanel.add(scroll(documents), BorderLayout.CENTER);
        documentPanel.setPreferredSize(new Dimension(172, 0));
        add(documentPanel, BorderLayout.WEST);

        var code = panel(new BorderLayout(0, 6), PANEL);
        var tools = panel(new FlowLayout(FlowLayout.LEADING, 6, 3), PANEL);
        addButton(tools, "query", words.getString("query"), true, () -> query("query", "Running SPARQL"));
        addButton(tools, "validate", words.getString("validate"), false, () -> query("validate", "Validating workspace"));
        addButton(tools, "plan", words.getString("plan"), false, () -> query("plan", "Reformulating SPARQL"));
        addButton(tools, "action", words.getString("action"), false, this::showActions);
        format.setName("studio.config.format");
        format.addActionListener(event -> {
            if (loading) return;
            workspace.put("format", format.getSelectedIndex() == 1 ? "r2rml" : "obda");
            setSyntax();
            updateControls();
        });
        tools.add(format);
        code.add(toolbar(tools), BorderLayout.NORTH);
        editor.setName("studio.config.editor");
        editor.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent event) { edit(); }
            public void removeUpdate(DocumentEvent event) { edit(); }
            public void changedUpdate(DocumentEvent event) { edit(); }
        });
        code.add(new RTextScrollPane(editor, true), BorderLayout.CENTER);

        var runs = panel(new BorderLayout(0, 3), PANEL);
        runs.setBorder(pad(6, 8));
        runs.add(resultStatus, BorderLayout.NORTH);
        results.setName("studio.config.results");
        results.setRowHeight(26);
        results.setAutoCreateRowSorter(true);
        output.setName("studio.config.output");
        trace.setName("studio.config.trace");
        trace.setEditable(false);
        trace.setFont(CODE);
        background(trace, INSET);
        diagnostics.addTab(words.getString("results"), scroll(results));
        diagnostics.addTab(words.getString("output"), scroll(output));
        diagnostics.addTab(words.getString("trace"), scroll(trace));
        runs.add(diagnostics, BorderLayout.CENTER);

        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, code, runs);
        code.setMinimumSize(new Dimension(0, 100));
        runs.setMinimumSize(new Dimension(0, 54));
        split.setResizeWeight(.62);
        split.setBorder(null);
        split.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                if (split.getHeight() < 160) return;
                split.setDividerLocation(.62);
                split.removeComponentListener(this);
            }
        });
        add(split, BorderLayout.CENTER);
        setWorkspace(initialWorkspace, initialFile);
    }

    private static JScrollPane toolbar(JPanel buttons) {
        var strip = scroll(buttons);
        background(strip.getViewport(), BASE);
        strip.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        var bar = strip.getHorizontalScrollBar();
        bar.setUnitIncrement(36);
        bar.setPreferredSize(new Dimension(0, 8));
        var size = buttons.getPreferredSize();
        strip.setPreferredSize(new Dimension(size.width, size.height + 8));
        return strip;
    }

    private JButton addButton(JPanel bar, String id, String title, boolean primary, Runnable action) {
        var control = button("studio.config." + id, title, primary);
        bar.add(control);
        controls.add(control);
        control.addActionListener(event -> action.run());
        return control;
    }

    void importWorkspace(ObjectNode input, Path path) { setWorkspace(input, path); }

    private void setWorkspace(ObjectNode input, Path path) {
        workspace = input.deepCopy();
        var content = workspace.withObjectProperty("documents");
        DOCUMENTS.forEach(key -> {
            if (!content.has(key)) content.put(key, "");
        });
        baseline = workspace.deepCopy();
        file = path;
        loading = true;
        format.setSelectedIndex(workspace.path("format").asText().equals("r2rml") ? 1 : 0);
        loading = false;
        showDocument();
        updateControls();
    }

    ObjectNode snapshot() { return workspace.deepCopy(); }

    void markSaved(ObjectNode snapshot) {
        baseline = snapshot;
        updateControls();
    }

    void editOntology(String content) {
        workspace.withObjectProperty("documents").put("ontology", content);
        if (active.equals("ontology")) showDocument();
        updateControls();
    }

    void adoptProject(ObjectNode workspace) {
        if (this.workspace.equals(baseline)) setWorkspace(workspace, null);
    }

    void stageActionDraft(ObjectNode draft) {
        var current = workspace.withObjectProperty("documents");
        var staged = draft.path("documents");
        current.put("definitions", staged.path("definitions").asText());
        current.put("writes", staged.path("writes").asText());
        if (staged.has("workflows")) current.put("workflows", staged.path("workflows").asText());
        showDocument();
        updateControls();
    }

    private void showDocument() {
        loading = true;
        setSyntax();
        editor.setText(workspace.path("documents").path(active).asText());
        editor.discardAllEdits();
        editor.setCaretPosition(0);
        format.setVisible(active.equals("mapping"));
        loading = false;
    }

    private void setSyntax() {
        String style;
        switch (active) {
            case "query": style = "text/dyontop-rdf"; break;
            case "workflows":
            case "writes": style = "text/yaml"; break;
            case "mapping": style = format.getSelectedIndex() == 1 ? "text/dyontop-rdf" : "text/sql"; break;
            case "ontology":
            case "definitions": style = "text/dyontop-rdf"; break;
            case "jdbc":
            case "server": style = "text/properties"; break;
            default: style = "text/plain";
        }
        editor.setSyntaxEditingStyle(style);
    }

    private void edit() {
        if (loading) return;
        workspace.withObjectProperty("documents").put(active, editor.getText());
        updateControls();
    }

    boolean canChangeProject() {
        if (pendingAction == null) return true;
        owner.message(owner.text.get("project.pendingAction"), true);
        return false;
    }

    boolean mayReplace() {
        if (!canChangeProject()) return false;
        if (workspace.equals(baseline)) return true;
        return owner.confirm("Unsaved workspace", label("Discard changes to the current workspace?", 14f,
                Font.PLAIN, TEXT), "studio.config.discard", "Discard changes");
    }

    void updateControls() {
        boolean enabled = !owner.busy();
        controls.forEach(component -> component.setEnabled(enabled));
        editor.setEditable(enabled);
        format.setEnabled(enabled);
        documents.setEnabled(enabled);
        source.setText((file == null ? words.getString("current") : file.getFileName().toString())
                + (workspace != null && !workspace.equals(baseline) ? "  •  " + words.getString("dirty") : ""));
    }

    private JFileChooser chooser() {
        return file == null ? new JFileChooser() : new JFileChooser(file.toAbsolutePath().getParent().toFile());
    }

    private void open() {
        if (!mayReplace()) return;
        var chooser = chooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Studio workspace ZIP", "zip"));
        if (chooser.showOpenDialog(owner.window()) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        owner.work("Opening workspace", () -> JSON.createObjectNode().put("ok", true)
                .set("workspace", StudioWorkspace.openArchive(path)), true, response -> {
            if (response.path("ok").asBoolean()) setWorkspace((ObjectNode) response.path("workspace"), path);
        });
    }

    void exportProject() { save(true); }

    private void save(boolean choose) {
        if (!choose && owner.historyProject() != null) {
            owner.saveProjectVersion();
            return;
        }
        Path target = file;
        if (target == null || choose) {
            var chooser = chooser();
            chooser.setFileFilter(new FileNameExtensionFilter("Studio workspace ZIP", "zip"));
            if (chooser.showSaveDialog(owner.window()) != JFileChooser.APPROVE_OPTION) return;
            target = chooser.getSelectedFile().toPath();
            if (!target.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                target = target.resolveSibling(target.getFileName() + ".zip");
            }
            if (Files.exists(target) && !owner.confirm("Replace workspace?",
                    label(target.getFileName().toString(), 14f, Font.PLAIN, TEXT),
                    "studio.config.overwrite", "Replace")) return;
        }
        var path = target.toAbsolutePath();
        var snapshot = workspace.deepCopy();
        owner.work("Saving workspace", () -> {
            if (owner.isManagedWorkspace(path)) throw new IllegalArgumentException(owner.text.get("project.managedExport"));
            byte[] archive = StudioWorkspace.read(snapshot).archive();
            StudioWorkspace.readArchive(archive);
            var temp = Files.createTempFile(path.getParent(), ".dyontop-", ".zip");
            try {
                Files.write(temp, archive);
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
            return JSON.createObjectNode().put("ok", true).put("message", "Saved " + path.getFileName());
        }, true, response -> {
            if (response.path("ok").asBoolean()) {
                file = path;
                baseline = snapshot;
                updateControls();
            }
        });
    }

    private void importFile() {
        var chooser = chooser();
        chooser.setDialogTitle("Import into " + words.getString("document." + active));
        if (chooser.showOpenDialog(owner.window()) != JFileChooser.APPROVE_OPTION) return;
        var path = chooser.getSelectedFile().toPath();
        String key = active;
        owner.work("Importing " + path.getFileName(), () -> {
            try (var stream = Files.newInputStream(path)) {
                byte[] data = stream.readNBytes(StudioWorkspace.MAX_BYTES + 1);
                if (data.length > StudioWorkspace.MAX_BYTES) throw new IllegalArgumentException("The file exceeds 1 MiB");
                return JSON.createObjectNode().put("ok", true)
                        .put("content", StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
            }
        }, true, response -> {
            if (!response.path("ok").asBoolean()) return;
            workspace.withObjectProperty("documents").put(key, response.path("content").asText());
            if (key.equals("mapping")) {
                String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                if (name.endsWith(".obda")) format.setSelectedIndex(0);
                if (name.endsWith(".ttl")) format.setSelectedIndex(1);
            }
            showDocument();
            updateControls();
        });
    }

    private void openLocal() {
        if (!mayReplace()) return;
        owner.run("Opening local Orders", StudioRuntime.Operation.EXAMPLE, JSON.createObjectNode().put("id", "approval"),
                true, response -> {
                    if (response.path("ok").asBoolean()) setWorkspace(response, null);
                });
    }

    private void query(String mode, String label) {
        owner.run(label, StudioRuntime.Operation.QUERY, workspace.deepCopy().put("mode", mode), true, response -> {});
    }

    void started(String title) {
        steps.clear();
        trace.setText("");
        resultStatus.setText(title);
    }

    void step(ObjectNode entry) {
        steps.put(entry.path("id").asText(), entry);
        var lines = new StringBuilder();
        steps.forEach((id, event) -> {
            lines.append(owner.text.step(id, event.path("label").asText()))
                 .append("  ·  ").append(event.path("status").asText());
            if (event.has("milliseconds")) lines.append("  ·  ").append(event.path("milliseconds").asLong()).append(" ms");
            if (event.has("detail")) lines.append("\n  ").append(event.path("detail").asText());
            lines.append('\n');
        });
        trace.setText(lines.toString());
        trace.setCaretPosition(0);
    }

    void finished(String title, ObjectNode result) {
        boolean ok = result.path("ok").asBoolean();
        String detail = result.path("message").asText(ok ? "Completed" : "Run failed");
        resultStatus.setText(detail + "  ·  " + result.path("milliseconds").asLong() + " ms");
        owner.message(detail, !ok);
        if (result.path("kind").asText().equals("table")) {
            displayRows(result);
            return;
        }
        String body;
        switch (result.path("kind").asText()) {
            case "plan": body = result.path("plan").asText(); break;
            case "boolean": body = Boolean.toString(result.path("value").asBoolean()); break;
            case "action":
            case "suggestions":
            case "catalog": body = result.toPrettyString(); break;
            default: body = result.has("response") ? result.toPrettyString() : detail;
        }
        output.setText(body);
        output.setCaretPosition(0);
        diagnostics.setSelectedIndex(1);
    }

    private void displayRows(ObjectNode result) {
        JsonNode columns = result.path("columns");
        resultRows = result.path("rows");
        var model = new DefaultTableModel() {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        for (var column : columns) model.addColumn(column.asText());
        for (var row : resultRows) {
            var values = new String[columns.size()];
            for (int i = 0; i < values.length; i++) {
                var term = row.path(i);
                values[i] = term.path("value").asText("");
                if (term.has("language")) values[i] += " @" + term.path("language").asText();
            }
            model.addRow(values);
        }
        results.setModel(model);
        diagnostics.setSelectedIndex(0);
        resultStatus.setText(resultRows.size() + " rows" + (result.path("truncated").asBoolean() ? "  ·  More rows available" : "")
                + "  ·  " + result.path("milliseconds").asLong() + " ms");
    }

    void showDrivers() {
        owner.work("Loading JDBC drivers", () -> JSON.createObjectNode().put("ok", true)
                .set("drivers", owner.runtime.drivers()), true, response -> {
            if (response.path("ok").asBoolean()) driverDialog(response.path("drivers"));
        });
    }

    private void driverDialog(JsonNode entries) {
        var dialog = new JDialog(owner.window(), "JDBC drivers", true);
        dialog.setName("studio.drivers");
        var choice = new JComboBox<DriverChoice>();
        choice.setName("studio.drivers.catalog");
        for (var entry : entries) choice.addItem(new DriverChoice(entry));
        var detail = label("", 13, Font.PLAIN, MUTED);
        var install = button("studio.drivers.install", "Install driver", true);
        var activeInstall = new boolean[1];
        Runnable refresh = () -> {
            var selected = (DriverChoice) choice.getSelectedItem();
            install.setEnabled(!activeInstall[0] && selected != null && !selected.value.path("installed").asBoolean());
            if (selected != null) detail.setText(selected.value.path("driver").asText());
        };
        choice.addActionListener(event -> refresh.run());
        install.addActionListener(event -> {
            var selected = (DriverChoice) choice.getSelectedItem();
            if (selected == null) return;
            int index = choice.getSelectedIndex();
            activeInstall[0] = true;
            choice.setEnabled(false);
            refresh.run();
            detail.setText("Installing " + selected.value.path("name").asText() + "…");
            owner.run("Installing JDBC driver", StudioRuntime.Operation.DRIVER,
                    JSON.createObjectNode().put("id", selected.value.path("id").asText()), true, response -> {
                activeInstall[0] = false;
                choice.setEnabled(true);
                if (response.path("ok").asBoolean()) {
                    choice.removeAllItems();
                    response.path("drivers").forEach(entry -> choice.addItem(new DriverChoice(entry)));
                    choice.setSelectedIndex(index);
                    refresh.run();
                } else {
                    install.setEnabled(true);
                    detail.setText(response.path("message").asText("Could not install the driver"));
                }
                dialog.pack();
            });
        });
        refresh.run();
        var body = panel(new BorderLayout(0, 12), PANEL);
        body.setBorder(pad(18, 20));
        body.setPreferredSize(new Dimension(510, 140));
        body.add(choice, BorderLayout.NORTH);
        body.add(detail, BorderLayout.CENTER);
        var buttons = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0), PANEL);
        var close = button("studio.drivers.close", "Close", false);
        close.addActionListener(event -> dialog.dispose());
        buttons.add(install);
        buttons.add(close);
        body.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(body);
        dialog.pack();
        dialog.setLocationRelativeTo(owner.window());
        dialog.setVisible(true);
    }

    private static final class DriverChoice {
        final JsonNode value;

        DriverChoice(JsonNode value) { this.value = value; }

        @Override public String toString() {
            return value.path("name").asText() + (value.path("installed").asBoolean() ? "  ·  Installed" : "");
        }
    }

    private void showConnection() {
        owner.work("Loading JDBC connection options", () -> JSON.createObjectNode().put("ok", true)
                .set("drivers", owner.runtime.drivers()), true, response -> {
            if (response.path("ok").asBoolean()) connectionDialog(response.path("drivers"));
        });
    }

    private void connectionDialog(JsonNode drivers) {
        final java.util.Properties props;
        try {
            props = StudioWorkspace.read(workspace).properties("jdbc");
        } catch (Exception exception) {
            owner.message(exception.getMessage(), true);
            documents.setSelectedIndex(DOCUMENTS.indexOf("jdbc"));
            return;
        }
        var choice = new JComboBox<DriverChoice>();
        choice.setName("studio.connection.catalog");
        for (var entry : drivers) choice.addItem(new DriverChoice(entry));
        choice.setSelectedIndex(-1);
        var driver = new JTextField(props.getProperty("jdbc.driver", ""), 40);
        var url = new JTextField(props.getProperty("jdbc.url", ""), 40);
        var user = new JTextField(props.getProperty("jdbc.user", ""), 40);
        var password = new JPasswordField(props.getProperty("jdbc.password", ""), 40);
        choice.addActionListener(event -> {
            var selected = (DriverChoice) choice.getSelectedItem();
            if (selected == null) return;
            driver.setText(selected.value.path("driver").asText());
            url.setText(selected.value.path("url").asText());
        });
        var form = panel(new GridLayout(5, 2, 8, 8), PANEL);
        field(form, "Driver template", choice, "studio.connection.catalog");
        field(form, "Driver class", driver, "studio.connection.driver");
        field(form, "JDBC URL", url, "studio.connection.url");
        field(form, "User", user, "studio.connection.user");
        field(form, "Password", password, "studio.connection.password");
        if (!owner.confirm("JDBC connection", form, "studio.connection.apply", "Update JDBC properties")) return;
        props.setProperty("jdbc.driver", driver.getText().strip());
        props.setProperty("jdbc.url", url.getText().strip());
        putOptional(props, "jdbc.user", user.getText());
        putOptional(props, "jdbc.password", new String(password.getPassword()));
        var content = new StringWriter();
        try {
            props.store(content, null);
        } catch (java.io.IOException exception) {
            throw new java.io.UncheckedIOException(exception);
        }
        String properties = content.toString();
        workspace.withObjectProperty("documents").put("jdbc", properties.substring(properties.indexOf('\n') + 1));
        documents.setSelectedIndex(DOCUMENTS.indexOf("jdbc"));
        showDocument();
        updateControls();
    }

    private static void field(JPanel form, String title, JComponent control, String id) {
        var caption = label(title, 13, Font.PLAIN, TEXT);
        caption.setLabelFor(control);
        control.setName(id);
        form.add(caption);
        form.add(control);
    }

    private static void putOptional(java.util.Properties properties, String key, String value) {
        if (value.isEmpty()) properties.remove(key);
        else properties.setProperty(key, value);
    }

    private void showActions() {
        var dialog = new JDialog(owner.window(), "Published Actions", true);
        var form = panel(new GridLayout(5, 2, 8, 8), PANEL);
        var profile = owner.profile();
        var ontology = new JTextField(profile == null ? "orders" : profile.ontology(), 32);
        var action = new JTextField(profile == null ? "" : profile.action(), 32);
        var target = new JTextField(selectedIri(), 32);
        var token = new JPasswordField(32);
        var parameters = new JTextField("{}", 32);
        field(form, "Ontology", ontology, "studio.config.action.ontology");
        field(form, "Action API name", action, "studio.config.action.name");
        field(form, "Target IRI", target, "studio.config.action.target");
        field(form, "Service token", token, "studio.config.action.token");
        field(form, "Parameters (JSON object)", parameters, "studio.config.action.parameters");
        var responseView = editor(false);
        responseView.setRows(12);
        responseView.setColumns(65);
        var body = panel(new BorderLayout(0, 12), PANEL);
        body.setBorder(pad(18, 20));
        body.add(form, BorderLayout.NORTH);
        body.add(scroll(responseView), BorderLayout.CENTER);
        var buttons = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0), PANEL);
        var catalog = button("studio.config.action.catalog", "Published workflows", false);
        var suggest = button("studio.config.action.suggest", "Suggest for target", false);
        var validate = button("studio.config.action.validate", "Validate parameters", true);
        var execute = button("studio.config.action.execute", "Review and submit…", true);
        var close = button("studio.config.action.close", "Close", false);
        close.addActionListener(event -> dialog.dispose());
        var validated = new ObjectNode[1];
        var actionChoices = List.of(catalog, suggest, validate, ontology, action, target, token, parameters);
        Runnable enableActions = () -> {
            actionChoices.forEach(control -> control.setEnabled(pendingAction == null));
            execute.setEnabled(pendingAction != null || validated[0] != null);
            execute.setText(pendingAction == null ? "Review and submit…" : "Retry same submission…");
        };
        enableActions.run();
        java.util.function.Consumer<String> request = operation -> {
            var input = JSON.createObjectNode().put("ontology", ontology.getText().strip())
                    .put("action", action.getText().strip()).put("token", new String(token.getPassword()))
                    .put("localExample", workspace.path("localExample").asBoolean());
            switch (operation) {
                case "catalog": input.put("catalog", true); break;
                case "suggest": input.put("suggestTarget", target.getText().strip()); break;
                default: input.put("parametersText", parameters.getText());
            }
            validated[0] = null;
            actionChoices.forEach(control -> control.setEnabled(false));
            execute.setEnabled(false);
            close.setEnabled(false);
            dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            owner.run("Reviewing published Actions", StudioRuntime.Operation.ACTION, input, true, result -> {
                if (operation.equals("validate") && result.path("ok").asBoolean() && result.hasNonNull("actionRevision")) {
                    validated[0] = input.deepCopy().put("actionRevision", result.path("actionRevision").asText())
                            .put("key", java.util.UUID.randomUUID().toString()).put("execute", true);
                    if (result.hasNonNull("reviewedVersion")) {
                        validated[0].put("reviewedVersion", result.path("reviewedVersion").asText());
                    }
                }
                close.setEnabled(true);
                dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
                enableActions.run();
                responseView.setText(result.toPrettyString());
                responseView.setCaretPosition(0);
            });
        };
        catalog.addActionListener(event -> request.accept("catalog"));
        suggest.addActionListener(event -> request.accept("suggest"));
        validate.addActionListener(event -> request.accept("validate"));
        execute.addActionListener(event -> {
            ObjectNode reviewed = pendingAction == null ? validated[0] : pendingAction;
            if (reviewed == null) return;
            var summary = editor(false);
            summary.setRows(10);
            summary.setColumns(48);
            summary.setText(reviewed.path("ontology").asText() + " / " + reviewed.path("action").asText()
                    + "\nRevision  " + reviewed.path("actionRevision").asText()
                    + "\nReviewed row version  " + reviewed.path("reviewedVersion").asText("—")
                    + "\nSubmission key  " + reviewed.path("key").asText()
                    + "\n\n" + reviewed.path("parametersText").asText());
            summary.setCaretPosition(0);
            if (!owner.confirm("Confirm published Action", scroll(summary), "studio.config.action.confirm",
                    pendingAction == null ? "Submit reviewed Action" : "Retry same submission")) return;
            actionChoices.forEach(control -> control.setEnabled(false));
            close.setEnabled(false);
            execute.setEnabled(false);
            dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            owner.run("Submitting reviewed Action", StudioRuntime.Operation.ACTION, reviewed, true, result -> {
                validated[0] = null;
                boolean uncertain = !result.path("kind").asText().equals("action") || result.path("status").asInt() >= 500;
                pendingAction = uncertain ? reviewed : null;
                responseView.setText((uncertain ? "Outcome uncertain. Retry the same submission to recover its receipt.\n\n" : "")
                        + result.toPrettyString());
                responseView.setCaretPosition(0);
                close.setEnabled(true);
                dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
                enableActions.run();
            });
        });
        for (var control : List.of(catalog, suggest, validate, execute, close)) buttons.add(control);
        body.add(buttons, BorderLayout.SOUTH);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setContentPane(body);
        dialog.pack();
        dialog.setLocationRelativeTo(owner.window());
        dialog.setVisible(true);
    }

    private String selectedIri() {
        if (resultRows == null || results.getSelectedRow() < 0) return "";
        JsonNode row = resultRows.path(results.convertRowIndexToModel(results.getSelectedRow()));
        int selected = results.getSelectedColumn();
        if (selected >= 0) {
            var value = row.path(results.convertColumnIndexToModel(selected));
            if (value.path("kind").asText().equals("iri")) return value.path("value").asText();
        }
        for (var value : row) {
            if (value.path("kind").asText().equals("iri")) return value.path("value").asText();
        }
        return "";
    }
}

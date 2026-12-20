package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.JComponent;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.Font;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** One set of editors, JDBC read cache, and Action credentials, addressed by a persistent workspace ID. */
final class StudioWorkspaceSession {
    final StudioRuntime runtime;
    final StudioText text;
    final UUID id;
    private final StudioDesktopWindow window;
    private final StudioQuery query;
    private final StudioBusinessClient client;
    private final StudioBusiness business;
    private final StudioConfiguredInbox configured;
    private final StudioWorkbench workbench;
    private final StudioProjectSetup setup;
    private final StudioOntologyPanel ontology;
    private final StudioDesigner designer;
    private final StudioAgentCenter agents;
    private final Set<String> deferred = new LinkedHashSet<>();
    private StudioProject profile;
    private StudioProject project;
    private String draftName;
    private boolean setupOpened;
    private boolean exampleDraftOpened;
    private boolean busy;
    private String status;
    private boolean error;

    StudioWorkspaceSession(StudioDesktopWindow window, UUID id) {
        this.window = window;
        this.id = id;
        runtime = window.runtime;
        text = window.text;
        status = text.get("app.local");
        query = runtime.openWorkspaceQuery();
        client = new StudioBusinessClient(runtime, query);
        business = new StudioBusiness(this);
        configured = new StudioConfiguredInbox(this, client);
        workbench = new StudioWorkbench(this, runtime.workspace(), null);
        setup = new StudioProjectSetup(this, client);
        var graphData = new StudioOntologyData(runtime, query, client);
        ontology = new StudioOntologyPanel(this, graphData, client);
        designer = new StudioDesigner(this, client);
        agents = new StudioAgentCenter(this);
        configured.showAll(window.preferences().showAllObjects);
    }

    StudioDesktopWindow window() { return window; }
    boolean busy() { return busy; }
    String name() { return profile == null ? draftName == null ? text.get("project.untitled") : draftName : profile.name(); }
    String status() { return status; }
    boolean error() { return error; }
    StudioProject profile() { return profile; }

    JComponent view(String id) {
        switch (id) {
            case "business": return configured;
            case "setup": return setup;
            case "workbench": return workbench;
            case "ontology": return ontology;
            case "design": return designer;
            case "agent": return agents;
            case "orders": return business.inbox();
            case "inventory": return business.inventory();
            case "automation": return business.automation();
            default: throw new IllegalArgumentException("Unknown desktop view");
        }
    }

    void repaintDetachedViews() {
        for (JComponent view : List.of(configured, setup, workbench, ontology, designer, agents,
                business.inbox(), business.inventory(), business.automation())) {
            if (!SwingUtilities.isDescendingFrom(view, window)) repaintWithTheme(view);
        }
    }

    void shown(String view) {
        if (!window.isVisible(id, view)) return;
        if (busy) {
            deferred.add(view);
            return;
        }
        if ("business".equals(view)) {
            configured.requireConnection(profile != null && project == null);
            configured.open(project != null && !project.readOnly() ? project : null);
        }
        if ("setup".equals(view) && !setupOpened) {
            setup.open(profile);
            setupOpened = true;
        }
        if ("ontology".equals(view)) ontology.open(project, profile != null && project == null);
        if ("design".equals(view)) {
            adoptExampleDraft();
            designer.open();
        }
        if ("agent".equals(view)) {
            adoptExampleDraft();
            agents.shown();
        }
        business.open(view);
    }

    void navigate(String view) { window.navigate(this, view); }
    void aiGraph() {
        navigate("setup");
        SwingUtilities.invokeLater(() -> {
            var example = ontology.example();
            if (profile == null && example != null) setup.useExampleForAi(example);
            setup.aiGraph();
        });
    }

    void aiAction() {
        adoptExampleDraft();
        designer.aiAction();
    }

    private void adoptExampleDraft() {
        if (profile == null && !exampleDraftOpened && ontology.example() != null) {
            workbench.adoptProject(ontology.example().workspace());
            exampleDraftOpened = true;
        }
    }
    void openProject() { window.openProject(); }
    ObjectNode workspaceDraft() { return workbench.snapshot(); }
    void stageActionDraft(ObjectNode draft) { workbench.stageActionDraft(draft); }
    boolean isManagedWorkspace(Path path) throws IOException { return window.isManagedWorkspace(path); }
    void exportWorkspace() { navigate("workbench"); workbench.exportProject(); }
    void showDrivers() { navigate("workbench"); workbench.showDrivers(); }
    void refresh() { configured.refresh(); }
    void refreshOntology() { ontology.refresh(); }
    void showAll(boolean all) { configured.showAll(all); }
    void editOntologyDraft(String document) { workbench.editOntology(document); }
    void saveDesign() { workbench.exportProject(); }
    StudioProject designProject() { return profile == null ? ontology.example() : project; }

    void applyDesign(StudioProject selection, String view) {
        if (profile == null) {
            ontology.preview(selection);
            navigate(view);
        } else useProject(selection, view);
    }

    void restore(ObjectNode workspace) {
        profile = new StudioProject(workspace, (ObjectNode) workspace.path("business"), "");
        project = needsCredentials(profile) ? null : profile;
        workbench.adoptProject(profile.workspace());
    }

    void importDraft(ObjectNode workspace, String name, boolean advanced, Path original) {
        draftName = name;
        workbench.importWorkspace(workspace, original);
        if (!advanced) {
            setup.open(null);
            setup.importedWorkspace(workspace, name);
            setupOpened = true;
        }
    }

    private boolean needsCredentials(StudioProject saved) {
        return saved.needsJdbcPassword() || !saved.readOnly() && saved.token().isBlank() && !runtime.hasTokenFor(saved.endpoint());
    }

    void connectOrConfigure() {
        connectOrConfigure("business");
    }

    void connectOrConfigure(String view) {
        if (busy) return;
        if (profile == null || profile.readOnly() && project != null) {
            navigate("setup");
            return;
        }
        try {
            StudioProject selected = needsCredentials(profile) ? requestCredentials(profile) : profile;
            if (selected != null) useProject(selected, view);
        } catch (Exception e) {
            message(text.get("failure.generic"), true);
        }
    }

    private StudioProject requestCredentials(StudioProject loaded) throws Exception {
        boolean askDatabase = loaded.needsJdbcPassword();
        boolean askToken = !loaded.readOnly() && loaded.token().isBlank() && !runtime.hasTokenFor(loaded.endpoint());
        var database = new JPasswordField(28);
        database.setName("studio.project.databasePassword");
        var token = new JPasswordField(28);
        token.setName("studio.project.actionToken");
        var body = vertical(PANEL);
        stacked(body, label(loaded.name(), 16f, Font.BOLD, TEXT), 10);
        if (askDatabase) {
            stacked(body, label(text.get("project.databasePassword"), 13f, Font.PLAIN, MUTED), 4);
            stacked(body, database, 8);
        }
        if (askToken) {
            stacked(body, label(text.get("project.actionToken", loaded.endpoint()), 13f, Font.PLAIN, MUTED), 4);
            stacked(body, token, 0);
        }
        if (!confirm(text.get("project.connect"), body, "studio.project.connect", text.get("project.connect"))) return null;
        char[] password = database.getPassword();
        char[] secret = token.getPassword();
        try {
            return loaded.withCredentials(askDatabase ? new String(password) : null, askToken ? new String(secret) : loaded.token());
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(secret, '\0');
            database.setText("");
            token.setText("");
        }
    }

    void useProject(StudioProject selection) {
        useProject(selection, "business");
    }

    void useProject(StudioProject selection, String view) {
        if (!configured.canClose() || !ontology.canClose() || !workbench.canChangeProject()) return;
        byte[][] archive = {null};
        work(text.get("project.checking"), trace -> {
            if (selection.needsJdbcPassword()) throw new IllegalArgumentException(text.get("project.databasePassword"));
            var check = client.validate(selection, trace);
            if (!check.path("ok").asBoolean()) return check;
            archive[0] = StudioWorkspace.read(selection.workspace()).archive();
            StudioWorkspace.readArchive(archive[0]);
            return check;
        }, false, result -> {
            if (!result.path("ok").asBoolean()) {
                message(result.path("message").asText(text.get("failure.generic")), true);
                return;
            }
            if (!window.saveProject(this, archive[0])) return;
            profile = selection;
            project = selection;
            setupOpened = false;
            workbench.adoptProject(selection.workspace());
            window.changed(this);
            if ("business".equals(view)) configured.open(selection);
            if (window.isActive(this)) navigate(view);
            if (window.isVisible(id, "ontology")) shown("ontology");
        });
    }

    boolean canClose() {
        return ontology.canClose() && configured.canClose() && business.canClose() && workbench.mayReplace();
    }

    boolean canCloseTab(String page) {
        if (busy) return false;
        if ("business".equals(page)) return configured.canClose();
        if ("ontology".equals(page)) return ontology.canClose();
        if ("workbench".equals(page)) return workbench.canChangeProject();
        return !"orders".equals(page) || business.canClose();
    }

    void message(String message, boolean failed) {
        status = message;
        error = failed;
        window.statusChanged(this);
    }

    boolean confirm(String title, JComponent body, String id, String verb) { return window.confirm(title, body, id, verb); }

    void run(String title, StudioRuntime.Operation operation, ObjectNode input, boolean diagnostics,
             Consumer<ObjectNode> finished) {
        var selected = profile;
        work(title, trace -> {
            if (operation == StudioRuntime.Operation.ACTION && selected != null && !selected.readOnly()
                    && !input.path("localExample").asBoolean()) {
                String token = input.path("token").asText();
                return runtime.actionClient(selected.endpoint(), token.isBlank() ? selected.token() : token).run(input, trace);
            }
            return runtime.run(operation, input, trace, query);
        }, diagnostics, finished);
    }

    void work(String title, StudioRun.Work<ObjectNode> task, boolean diagnostics, Consumer<ObjectNode> finished) {
        work(title, trace -> task.execute(), diagnostics, finished);
    }

    @FunctionalInterface
    interface Task { ObjectNode perform(StudioRun trace) throws Exception; }

    void work(String title, Task task, boolean diagnostics, Consumer<ObjectNode> finished) {
        if (busy) return;
        setBusy(true);
        message(title, false);
        if (diagnostics) workbench.started(title);
        new SwingWorker<ObjectNode, ObjectNode>() {
            @Override protected ObjectNode doInBackground() throws IOException {
                var trace = new StudioRun(event -> {
                    if (event.path("type").asText().equals("step")) publish(event);
                });
                try {
                    ObjectNode result = task.perform(trace);
                    trace.finish(result);
                    return result;
                } catch (Exception e) {
                    return trace.failed(e);
                }
            }

            @Override protected void process(List<ObjectNode> events) {
                if (diagnostics) events.forEach(workbench::step);
            }

            @Override protected void done() {
                ObjectNode result;
                try {
                    result = get();
                } catch (Exception e) {
                    result = JSON.createObjectNode().put("ok", false).put("message", text.get("failure.generic"));
                }
                setBusy(false);
                if (diagnostics) workbench.finished(title, result);
                finished.accept(result);
                while (!busy && !deferred.isEmpty()) {
                    String view = deferred.iterator().next();
                    deferred.remove(view);
                    shown(view);
                }
            }
        }.execute();
    }

    private void setBusy(boolean working) {
        busy = working;
        business.updateControls();
        configured.updateControls();
        setup.updateControls();
        workbench.updateControls();
        ontology.updateControls();
        designer.updateControls();
        agents.updateControls();
        window.statusChanged(this);
    }
}

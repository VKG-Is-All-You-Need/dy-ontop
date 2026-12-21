package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioDesktopWindow extends JFrame {
    final StudioRuntime runtime;
    final StudioText text;
    private final StudioWorkspaceStore store;
    private final Path legacy;
    private final Map<UUID, StudioWorkspaceSession> workspaces = new LinkedHashMap<>();
    private final StudioDock dock;
    private final StudioChrome chrome;
    private final StudioUiControls uiControls;
    private final StudioCoach coach;
    final StudioUpdateUi updates;
    private final JPanel sidebar;
    private final JLabel status = label("", 12f, Font.PLAIN, MUTED);
    private final JProgressBar progress = new JProgressBar();
    private final Timer saveTimer;
    private StudioPreferences preferences;
    private Set<StudioDockLayout.Tab> visible = Set.of();
    private UUID currentWorkspace;
    private boolean writable = true;
    private boolean starting;
    private boolean opening;
    private boolean readingAppearance;
    private StudioUiBridge uiBridge;
    private long uiSelection;
    private StudioDockLayout.Tab uiTab;

    StudioDesktopWindow(StudioRuntime runtime, StudioText text, Path icon, List<Path> initialFiles,
                        StudioPreferences preferences, StudioUpdate installed) {
        super(text.get("app.title"));
        this.runtime = runtime;
        this.text = text;
        this.preferences = preferences;
        updates = new StudioUpdateUi(this, installed);
        store = new StudioWorkspaceStore(runtime.applicationData());
        legacy = runtime.applicationData().resolve("business-workspace.zip");
        dock = new StudioDock(this);
        chrome = new StudioChrome(this);
        uiControls = new StudioUiControls(this, chrome);
        coach = new StudioCoach(this, text.locale());
        saveTimer = new Timer(400, event -> saveLayout());
        saveTimer.setRepeats(false);

        setName("studio.window");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(940, 660));
        var screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1460, screen.width), Math.min(890, screen.height));
        setLocationRelativeTo(null);
        var content = panel(new BorderLayout(), BASE);
        sidebar = chrome.sidebar();
        sidebar.setVisible(preferences.sidebarVisible);
        content.add(sidebar, BorderLayout.WEST);
        var center = panel(new BorderLayout(), BASE);
        center.add(chrome.contextBar(), BorderLayout.NORTH);
        center.add(dock, BorderLayout.CENTER);
        content.add(center, BorderLayout.CENTER);
        content.add(footer(), BorderLayout.SOUTH);
        setContentPane(content);
        setJMenuBar(chrome.menuBar());
        chrome.syncPreferences();
        if (Files.isRegularFile(icon)) setIconImage(new ImageIcon(icon.toString()).getImage());
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent event) {
                start(initialFiles);
                updates.started();
            }
            @Override public void windowClosing(WindowEvent event) { requestClose(); }
            @Override public void windowActivated(WindowEvent event) { followSystemAppearance(); }
        });
    }

    private JPanel footer() {
        var row = panel(new BorderLayout(12, 0), PANEL);
        row.setBorder(javax.swing.BorderFactory.createCompoundBorder(divider(1, 0, 0, 0, LINE), pad(6, 18)));
        status.setName("studio.status");
        status.setText(text.get("app.local"));
        progress.setPreferredSize(new Dimension(124, 7));
        progress.setVisible(false);
        row.add(status, BorderLayout.CENTER);
        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
        controls.add(progress);
        controls.add(uiControls.review);
        controls.add(updates.invite);
        row.add(controls, BorderLayout.EAST);
        return row;
    }

    private void start(List<Path> initialFiles) {
        starting = true;
        StudioDockLayout initial = new StudioDockLayout();
        boolean legacyFound = false;
        try {
            boolean catalogueExists = Files.isRegularFile(store.path());
            ObjectNode saved = store.load();
            for (UUID id : store.savedWorkspaces()) create(id).restore(store.workspace(id));
            legacyFound = !catalogueExists && Files.isRegularFile(legacy);
            if (preferences.reopenWorkspace && saved.has("layout")) {
                saved.path("historyProjects").fields().forEachRemaining(entry -> reopenHistory(entry.getKey(), entry.getValue().asText()));
                var known = new HashSet<>(store.savedWorkspaces());
                saved.path("workspaceIds").forEach(node -> known.add(UUID.fromString(node.asText())));
                initial = StudioDockLayout.load(saved.path("layout"), known);
                for (UUID id : initial.openWorkspaces()) workspaces.computeIfAbsent(id, key -> new StudioWorkspaceSession(this, key));
            }
        } catch (IOException | RuntimeException e) {
            // Keep an unreadable catalogue intact. Existing ZIPs can still be exported or opened for this session.
            writable = false;
        }
        dock.restore(initial);
        starting = false;
        if (!initialFiles.isEmpty()) {
            readArchives(initialFiles, true);
        } else if (legacyFound && preferences.reopenWorkspace) {
            readArchives(List.of(legacy), true);
        } else if (dock.state().selected() == null) {
            newAgentWorkspace();
        }
        if (!writable) message(text.get("project.catalogueReadFailed"), true);
    }

    private StudioWorkspaceSession create(UUID id) {
        var workspace = new StudioWorkspaceSession(this, id);
        workspaces.put(id, workspace);
        return workspace;
    }

    private void reopenHistory(String id, String directory) {
        try {
            var key = UUID.fromString(id);
            var project = StudioAgentHistory.open(Path.of(directory));
            var draft = project.draft("latest");
            workspaces.computeIfAbsent(key, unused -> new StudioWorkspaceSession(this, key)).reopenHistory(project, draft);
        } catch (IOException | IllegalArgumentException unavailable) {
            // A moved project can be reopened by selecting its current folder.
        }
    }

    Collection<StudioWorkspaceSession> workspaces() { return List.copyOf(workspaces.values()); }

    void newWorkspace() { navigate(create(UUID.randomUUID()), "setup"); }
    void newAgentWorkspace() { navigate(create(UUID.randomUUID()), "assistant"); }

    void openKnowledgeExample() {
        var session = create(UUID.randomUUID());
        navigate(session, "assistant");
        session.openKnowledgeExample();
    }

    void openAgentLauncher() {
        if (active() == null) newAgentWorkspace();
        active().openAgentLauncher();
    }

    void showBusinessSkills() {
        if (active() == null) newAgentWorkspace();
        active().showBusinessSkills();
    }
    void openOntologyExample() { navigate(create(UUID.randomUUID()), "ontology"); }

    void openGeneratedGraph(StudioProject project) {
        var created = create(UUID.randomUUID());
        navigate(created, "setup");
        created.useProject(project, "ontology");
    }

    void showCurrentHints() {
        var tab = dock.state().selected();
        var workspace = active();
        if (tab == null || workspace == null) return;
        var topic = StudioTaskHints.topic("", tab.view);
        showHints(workspace, topic, StudioTaskHints.local(topic, text.locale()));
    }

    void showHints(StudioWorkspaceSession workspace, StudioTaskHints.Topic topic, List<StudioTaskHints.Step> steps) {
        if (active() != workspace) return;
        var tab = dock.state().selected();
        if (tab == null || !tab.view.equals(topic.view)) navigate(workspace, topic.view);
        SwingUtilities.invokeLater(() -> {
            if (active() == workspace && !coach.show(workspace.view(topic.view), () -> active() == workspace, steps)) {
                message(text.get("hints.unavailable"), false);
            }
        });
    }

    StudioWorkspaceSession openAssistedDraft(ObjectNode draft, String name) {
        var created = create(UUID.randomUUID());
        if (draft.has("business")) created.restore(draft);
        else created.importDraft(draft, name, false, null);
        navigate(created, "setup");
        return created;
    }

    void openWorkspace(UUID id) {
        var workspace = workspaces.get(id);
        if (workspace != null) navigate(workspace, workspace.historyProject() != null ? "assistant"
                : workspace.profile() == null ? "setup" : "ontology");
    }

    void navigate(String page) {
        var workspace = active();
        if (workspace == null) workspace = create(UUID.randomUUID());
        navigate(workspace, page);
    }

    void navigate(StudioWorkspaceSession workspace, String page) {
        currentWorkspace = workspace.id;
        dock.open(new StudioDockLayout.Tab(workspace.id, page));
    }

    void closeTab() { dock.close(dock.state().selected()); }
    void splitRight() { split(StudioDockLayout.Zone.RIGHT); }
    void splitDown() { split(StudioDockLayout.Zone.DOWN); }

    private void split(StudioDockLayout.Zone zone) {
        var tab = dock.state().selected();
        if (tab == null) return;
        var group = dock.state().group(dock.state().activeGroup());
        if (group.tabs.size() == 1) {
            var companion = List.of("design", "ontology", "business", "setup").stream()
                    .filter(view -> !dock.state().contains(new StudioDockLayout.Tab(tab.workspace, view))).findFirst();
            if (companion.isEmpty()) return;
            navigate(workspaces.get(tab.workspace), companion.get());
        }
        dock.moveSelected(zone);
    }

    JComponent view(StudioDockLayout.Tab tab) { return workspaces.get(tab.workspace).view(tab.view); }

    String tabTitle(StudioDockLayout.Tab tab) {
        String view = text.get(tab.view.equals("workbench") ? "nav.source" : "nav." + tab.view);
        return view + " · " + workspaces.get(tab.workspace).name();
    }

    boolean canClose(StudioDockLayout.Tab tab) { return workspaces.get(tab.workspace).canCloseTab(tab.view); }
    boolean isActive(StudioWorkspaceSession workspace) { return workspace.id.equals(currentWorkspace); }

    boolean isVisible(UUID workspace, String page) { return visible.contains(new StudioDockLayout.Tab(workspace, page)); }

    void dockChanged() {
        var selected = dock.state().selected();
        if (!java.util.Objects.equals(uiTab, selected)) {
            uiSelection++;
            uiTab = selected;
        }
        if (selected != null) currentWorkspace = selected.workspace;
        chrome.active(selected == null ? null : selected.view, active() == null ? "" : active().name());
        chrome.updateWorkspaces(workspaces(), currentWorkspace);
        var next = new HashSet<>(dock.state().visible());
        var shown = new HashSet<>(next);
        shown.removeAll(visible);
        visible = next;
        for (var tab : shown) SwingUtilities.invokeLater(() -> workspaces.get(tab.workspace).shown(tab.view));
        statusChanged(active());
        if (!starting && writable) saveTimer.restart();
    }

    void layoutResized() { if (!starting && writable) saveTimer.restart(); }

    void changed(StudioWorkspaceSession workspace) {
        dock.rename(workspace.id);
        var selected = dock.state().selected();
        if (isActive(workspace)) chrome.active(selected == null ? null : selected.view, workspace.name());
        chrome.updateWorkspaces(workspaces(), currentWorkspace);
        if (!starting && writable && workspace.historyProject() != null) saveTimer.restart();
    }

    StudioWorkspaceSession active() { return workspaces.get(currentWorkspace); }
    boolean busy() { return opening || active() != null && active().busy(); }

    long uiSelection() { return uiSelection; }

    Path agentUiSession(StudioWorkspaceSession workspace) throws IOException {
        if (uiBridge == null) uiBridge = new StudioUiBridge(uiControls);
        return uiBridge.session(workspace);
    }

    void captureForAgent() {
        var workspace = active();
        if (workspace == null || busy()) return;
        var tab = dock.state().selected();
        if (tab != null && tab.view.equals("assistant")) {
            tab = visible.stream().filter(candidate -> candidate.workspace.equals(workspace.id) && canCapture(candidate.view))
                    .sorted(java.util.Comparator.comparing(candidate -> candidate.view)).findFirst().orElse(null);
        }
        if (tab == null || !canCapture(tab.view) || !view(tab).isShowing() || view(tab).getVisibleRect().isEmpty()) {
            message(text.get("ui.captureUnavailable"), true);
            return;
        }
        var image = StudioPaneImage.capture(view(tab));
        workspace.attachAgentImage(image, tabTitle(tab));
        navigate(workspace, "assistant");
    }

    private static boolean canCapture(String view) {
        return Set.of("ontology", "business", "design", "history", "orders", "inventory", "automation", "agent").contains(view);
    }

    boolean saveProject(StudioWorkspaceSession workspace, byte[] archive) {
        if (!writable) {
            message(text.get("project.catalogueReadFailed"), true);
            return false;
        }
        try {
            store.saveProject(workspace.id, archive, dock.state(), historyPaths());
            return true;
        } catch (IOException | RuntimeException e) {
            message(text.get("project.catalogueSaveFailed"), true);
            return false;
        }
    }

    private boolean saveLayout() {
        if (!writable || starting) return false;
        try {
            store.save(dock.state(), historyPaths());
            return true;
        } catch (IOException | RuntimeException e) {
            message(text.get("project.catalogueSaveFailed"), true);
            return false;
        }
    }

    private Map<UUID, Path> historyPaths() {
        var paths = new LinkedHashMap<UUID, Path>();
        for (var workspace : workspaces.values()) {
            var project = workspace.historyProject();
            if (project != null) paths.put(workspace.id, project.project());
        }
        return paths;
    }

    void openProject() {
        if (opening) return;
        var chooser = new JFileChooser();
        chooser.setName("studio.workspace.chooser");
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileFilter(new FileNameExtensionFilter(text.get("project.zip"), "zip"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            var paths = Arrays.stream(chooser.getSelectedFiles()).map(File::toPath).collect(java.util.stream.Collectors.toList());
            readArchives(paths.isEmpty() ? List.of(chooser.getSelectedFile().toPath()) : paths, false);
        }
    }

    private void readArchives(List<Path> files, boolean advancedWhenLegacy) {
        if (opening) return;
        opening = true;
        statusChanged(active());
        message(text.get("project.opening"), false);
        new SwingWorker<List<WorkspaceFile>, Void>() {
            @Override protected List<WorkspaceFile> doInBackground() {
                var archives = new ArrayList<WorkspaceFile>();
                for (Path path : files) {
                    try {
                        var workspace = StudioWorkspace.openArchive(path);
                        byte[] saved = workspace.has("business") ? StudioWorkspace.read(workspace).archive() : null;
                        archives.add(new WorkspaceFile(path, workspace, saved));
                    } catch (IOException | RuntimeException e) {
                        archives.add(new WorkspaceFile(path, null, null));
                    }
                }
                return archives;
            }
            @Override protected void done() {
                opening = false;
                boolean failed = false;
                try {
                    for (var opened : get()) {
                        if (opened.workspace == null) { failed = true; continue; }
                        var session = create(UUID.randomUUID());
                        if (opened.archive != null) {
                            session.restore(opened.workspace);
                            navigate(session, advancedWhenLegacy ? "business" : "ontology");
                            if (!saveProject(session, opened.archive)) failed = true;
                        } else {
                            session.importDraft(opened.workspace, opened.path.getFileName().toString(), advancedWhenLegacy, opened.path);
                            navigate(session, advancedWhenLegacy ? "workbench" : "setup");
                        }
                    }
                } catch (Exception e) {
                    failed = true;
                }
                if (dock.state().selected() == null) navigate(create(UUID.randomUUID()), "ontology");
                statusChanged(active());
                if (failed) message(text.get("project.openFailed"), true);
            }
        }.execute();
    }

    boolean isManagedWorkspace(Path path) throws IOException {
        return samePath(path, legacy) || samePath(path, store.path());
    }

    private static boolean samePath(Path path, Path managed) throws IOException {
        return path.toAbsolutePath().normalize().equals(managed.toAbsolutePath().normalize())
                || Files.exists(path) && Files.exists(managed) && Files.isSameFile(path, managed);
    }

    void exportWorkspace() { if (active() != null) active().exportWorkspace(); }
    void showDrivers() { if (active() != null) active().showDrivers(); }
    void aiGraph() { if (active() != null) active().aiGraph(); }
    void aiAction() { if (active() != null) active().aiAction(); }

    void refreshWorkQueue() {
        var workspace = active();
        if (workspace == null) return;
        var selected = dock.state().selected();
        if (selected != null && selected.view.equals("ontology")) workspace.refreshOntology();
        else if (selected != null && selected.view.equals("business")) workspace.refresh();
        else navigate(workspace, "business");
    }

    StudioPreferences preferences() { return preferences; }

    void saveAssistant(StudioAiCli.Provider provider, String path) {
        if (preferences.aiProvider != provider || !path.equals(preferences.aiPaths.getOrDefault(provider, ""))) {
            updatePreferences(preferences.withAi(provider, path));
        }
    }

    void saveAgentTerminal(StudioAiCli.Provider provider, String path) {
        if (preferences.terminalProvider != provider || !path.equals(preferences.aiPaths.getOrDefault(provider, ""))) {
            updatePreferences(preferences.withTerminal(provider, path));
        }
    }

    void setAppearance(StudioPreferences.Appearance appearance) {
        if (preferences.appearance != appearance) updatePreferences(preferences.withAppearance(appearance));
    }

    void toggleSidebar() { updatePreferences(preferences.withSidebar(!preferences.sidebarVisible)); }

    void savePreferences(StudioPreferences next) {
        boolean languageChanged = preferences.language != next.language;
        if (updatePreferences(next)) message(text.get(languageChanged ? "preferences.savedRestart" : "preferences.saved"), false);
    }

    private boolean updatePreferences(StudioPreferences next) {
        StudioPreferences previous = preferences;
        try {
            next.save(runtime.applicationData());
        } catch (IOException e) {
            chrome.syncPreferences();
            message(text.get("failure.generic"), true);
            return false;
        }
        preferences = next;
        if (previous.appearance != next.appearance) {
            if (next.appearance == StudioPreferences.Appearance.SYSTEM) followSystemAppearance();
            else applyAppearance(next.appearance);
        }
        if (previous.sidebarVisible != next.sidebarVisible) {
            sidebar.setVisible(next.sidebarVisible);
            getContentPane().revalidate();
            getContentPane().repaint();
        }
        if (previous.showAllObjects != next.showAllObjects) workspaces.values().forEach(workspace -> workspace.showAll(next.showAllObjects));
        chrome.syncPreferences();
        return true;
    }

    private void followSystemAppearance() {
        if (preferences.appearance != StudioPreferences.Appearance.SYSTEM || readingAppearance) return;
        readingAppearance = true;
        new SwingWorker<StudioPreferences.Appearance, Void>() {
            @Override protected StudioPreferences.Appearance doInBackground() { return StudioLook.systemAppearance(); }

            @Override protected void done() {
                readingAppearance = false;
                if (preferences.appearance != StudioPreferences.Appearance.SYSTEM || !isDisplayable()) return;
                try { applyAppearance(get()); }
                catch (java.util.concurrent.ExecutionException ignored) {
                    applyAppearance(StudioPreferences.Appearance.LIGHT);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }.execute();
    }

    private void applyAppearance(StudioPreferences.Appearance appearance) {
        if (StudioLook.isDark() == (appearance == StudioPreferences.Appearance.DARK)) return;
        StudioLook.install(appearance);
        repaintWithTheme(this);
        workspaces.values().forEach(StudioWorkspaceSession::repaintDetachedViews);
    }

    void statusChanged(StudioWorkspaceSession workspace) {
        if (workspace != active()) return;
        chrome.updateControls(busy());
        uiControls.contextChanged(dock.state().selected());
        progress.setIndeterminate(busy());
        progress.setVisible(busy());
        if (workspace != null) message(workspace.status(), workspace.error());
    }

    void message(String message, boolean error) {
        status.setText(message);
        foreground(status, error ? RED : MUTED);
        status.setToolTipText(message);
    }

    void requestClose() {
        if (!canExit()) return;
        saveLayout();
        exit();
    }

    void restartForUpdate(StudioUpdate.Prepared update) {
        if (!canExit() || !saveLayout()) return;
        try { update.launch(runtime.applicationData(), runtime.actionPort()); }
        catch (IOException e) { message(text.get("update.installFailed"), true); return; }
        exit();
    }

    private boolean canExit() {
        if (opening || workspaces.values().stream().anyMatch(StudioWorkspaceSession::busy)) {
            message(text.get("wait.end"), false);
            return false;
        }
        return workspaces.values().stream().allMatch(StudioWorkspaceSession::canClose);
    }

    private void exit() {
        saveTimer.stop();
        if (uiBridge != null) uiBridge.close();
        dispose();
        System.exit(0);
    }

    boolean confirm(String title, JComponent content, String id, String verb) {
        var dialog = new javax.swing.JDialog(this, title, true);
        dialog.setName("studio.confirmation");
        final boolean[] accepted = {false};
        var accept = button(id, verb, true);
        var cancel = button("studio.cancel", text.get("cancel"), false);
        accept.addActionListener(event -> {
            accepted[0] = true;
            dialog.dispose();
        });
        cancel.addActionListener(event -> dialog.dispose());
        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
        controls.add(cancel);
        controls.add(accept);
        var body = panel(new BorderLayout(0, 18), PANEL);
        body.setBorder(pad(20, 22));
        body.add(content, BorderLayout.CENTER);
        body.add(controls, BorderLayout.SOUTH);
        dialog.setContentPane(body);
        dialog.getRootPane().setDefaultButton(accept);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        return accepted[0];
    }

    static JPanel vertical(StudioLook.Tone color) {
        var result = panel(null, color);
        result.setLayout(new BoxLayout(result, BoxLayout.Y_AXIS));
        return result;
    }

    static void stacked(JPanel target, JComponent component, int gap) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        target.add(component);
        if (gap > 0) target.add(Box.createVerticalStrut(gap));
    }

    private static final class WorkspaceFile {
        final Path path;
        final ObjectNode workspace;
        final byte[] archive;
        WorkspaceFile(Path path, ObjectNode workspace, byte[] archive) {
            this.path = path;
            this.workspace = workspace;
            this.archive = archive;
        }
    }
}

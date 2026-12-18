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
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioDesktopWindow extends JFrame {
    final StudioRuntime runtime;
    final StudioText text;
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = panel(cards, BASE);
    private final JLabel status = label("", 12f, Font.PLAIN, MUTED);
    private final JProgressBar progress = new JProgressBar();
    private final StudioBusiness business;
    private final StudioWorkbench workbench;
    private final StudioBusinessClient client;
    private final StudioConfiguredInbox configured;
    private final StudioProjectSetup setup;
    private final StudioChrome chrome;
    private final Path rememberedWorkspace;
    private StudioPreferences preferences;
    private StudioProject project;
    private boolean setupOpened;
    private boolean busy;
    private String active;

    StudioDesktopWindow(StudioRuntime runtime, StudioText text, Path icon, Path initialFile, StudioPreferences preferences) {
        super(text.get("app.title"));
        this.runtime = runtime;
        this.text = text;
        this.preferences = preferences;
        setName("studio.window");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(940, 660));
        var screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1336, screen.width), Math.min(866, screen.height));
        setLocationRelativeTo(null);
        business = new StudioBusiness(this);
        client = new StudioBusinessClient(runtime);
        configured = new StudioConfiguredInbox(this, client);
        workbench = new StudioWorkbench(this, runtime.workspace(), initialFile);
        setup = new StudioProjectSetup(this, client);
        chrome = new StudioChrome(this);
        rememberedWorkspace = runtime.applicationData().resolve("business-workspace.zip");
        pages.add(configured, "business");
        pages.add(business.inbox(), "orders");
        pages.add(business.inventory(), "inventory");
        pages.add(business.automation(), "automation");
        pages.add(setup, "setup");
        pages.add(workbench, "workbench");
        configured.showAll(preferences.showAllObjects);
        var content = panel(new BorderLayout(), BASE);
        content.add(chrome.sidebar(), BorderLayout.WEST);
        var center = panel(new BorderLayout(), BASE);
        center.add(chrome.contextBar(), BorderLayout.NORTH);
        center.add(pages, BorderLayout.CENTER);
        content.add(center, BorderLayout.CENTER);
        content.add(footer(), BorderLayout.SOUTH);
        setContentPane(content);
        setJMenuBar(chrome.menuBar());
        if (Files.isRegularFile(icon)) setIconImage(new ImageIcon(icon.toString()).getImage());
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent event) {
                start(initialFile);
            }
            @Override public void windowClosing(WindowEvent event) {
                requestClose();
            }
        });
    }

    void requestClose() {
        if (busy) {
            message(text.get("wait.end"), false);
        } else if (configured.canClose() && business.canClose() && workbench.mayReplace()) {
            dispose();
            System.exit(0);
        }
    }

    private JPanel footer() {
        var row = panel(new BorderLayout(12, 0), PANEL);
        row.setBorder(pad(9, 21));
        status.setName("studio.status");
        status.setText(text.get("app.local"));
        progress.setPreferredSize(new Dimension(124, 7));
        progress.setVisible(false);
        row.add(status, BorderLayout.CENTER);
        row.add(progress, BorderLayout.EAST);
        return row;
    }

    void navigate(String page) {
        if (busy || page.equals(active)) return;
        active = page;
        cards.show(pages, page);
        chrome.active(page, project == null ? "" : project.name());
        message(text.get("app.local"), false);
        if (page.equals("business")) configured.open(project);
        if (page.equals("setup") && !setupOpened) {
            setup.open(project);
            setupOpened = true;
        }
        business.open(page);
    }

    private void start(Path initialFile) {
        var initial = runtime.workspace();
        if (initial.has("business")) {
            loadProject(initial, false);
        } else if (initialFile != null) {
            navigate("workbench");
        } else if (preferences.reopenWorkspace && Files.isRegularFile(rememberedWorkspace)) {
            navigate("business");
            readProject(rememberedWorkspace, false);
        } else {
            navigate("business");
        }
    }

    ObjectNode workspaceDraft() { return workbench.snapshot(); }

    void openProject() {
        if (!workbench.mayReplace()) return;
        var chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter(text.get("project.zip"), "zip"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) readProject(chooser.getSelectedFile().toPath(), true);
    }

    boolean isManagedWorkspace(Path path) throws java.io.IOException {
        return path.toAbsolutePath().normalize().equals(rememberedWorkspace.toAbsolutePath().normalize())
                || Files.exists(path) && Files.exists(rememberedWorkspace) && Files.isSameFile(path, rememberedWorkspace);
    }

    void exportWorkspace() {
        navigate("workbench");
        workbench.exportProject();
    }

    void showDrivers() {
        navigate("workbench");
        workbench.showDrivers();
    }

    void refreshWorkQueue() {
        if ("business".equals(active)) configured.refresh(); else navigate("business");
    }

    StudioPreferences preferences() { return preferences; }

    void savePreferences(StudioPreferences next) {
        work(text.get("preferences.saving"), () -> {
            next.save(runtime.applicationData());
            return JSON.createObjectNode().put("ok", true);
        }, false, result -> {
            if (!result.path("ok").asBoolean()) {
                message(result.path("message").asText(text.get("failure.generic")), true);
                return;
            }
            boolean languageChanged = preferences.language != next.language;
            boolean filterChanged = preferences.showAllObjects != next.showAllObjects;
            preferences = next;
            if (filterChanged) configured.showAll(next.showAllObjects);
            message(text.get(languageChanged ? "preferences.savedRestart" : "preferences.saved"), false);
        });
    }

    private void readProject(Path file, boolean remember) {
        work(text.get("project.opening"), () -> StudioWorkspace.openArchive(file).put("ok", true), false, result -> {
            if (result.path("ok").asBoolean()) {
                if (result.has("business")) loadProject(result, remember);
                else {
                    navigate("setup");
                    setup.importedWorkspace(result, file.getFileName().toString());
                }
            } else {
                message(result.path("message").asText(text.get("failure.generic")), true);
            }
        });
    }

    private void loadProject(ObjectNode workspace, boolean remember) {
        try {
            var initial = new StudioProject(workspace, (ObjectNode) workspace.path("business"), "");
            var loaded = initial;
            if (initial.needsJdbcPassword() || !runtime.hasTokenFor(initial.endpoint())) {
                loaded = requestCredentials(initial);
                if (loaded == null) {
                    navigate("setup");
                    setup.open(initial);
                    return;
                }
            }
            if (remember) useProject(loaded); else activateProject(loaded);
        } catch (Exception e) {
            navigate("setup");
            message(e.getMessage(), true);
        }
    }

    private StudioProject requestCredentials(StudioProject loaded) throws Exception {
        boolean askDatabase = loaded.needsJdbcPassword();
        boolean askToken = !runtime.hasTokenFor(loaded.endpoint());
        var database = new JPasswordField(28);
        database.setName("studio.project.databasePassword");
        var action = new JPasswordField(28);
        action.setName("studio.project.actionToken");
        var body = vertical(PANEL);
        var name = label(loaded.name(), 16f, Font.BOLD, TEXT);
        name.putClientProperty("html.disable", true);
        stacked(body, name, 10);
        if (askDatabase) {
            stacked(body, label(text.get("project.databasePassword"), 13f, Font.PLAIN, MUTED), 4);
            stacked(body, database, 8);
        }
        if (askToken) {
            stacked(body, label(text.get("project.actionToken", loaded.endpoint()), 13f, Font.PLAIN, MUTED), 4);
            stacked(body, action, 0);
        }
        if (!confirm(text.get("project.connect"), body, "studio.project.connect", text.get("project.connect"))) return null;
        char[] databaseValue = database.getPassword();
        char[] tokenValue = action.getPassword();
        try {
            return loaded.withCredentials(askDatabase ? new String(databaseValue) : null, new String(tokenValue));
        } finally {
            Arrays.fill(databaseValue, '\0');
            Arrays.fill(tokenValue, '\0');
            database.setText("");
            action.setText("");
        }
    }

    void useProject(StudioProject selection) {
        if (!configured.canClose()) return;
        work(text.get("project.checking"), trace -> {
            if (selection.needsJdbcPassword()) throw new IllegalArgumentException(text.get("project.databasePassword"));
            var check = client.validate(selection, trace);
            if (!check.path("ok").asBoolean()) return check;
            byte[] archive = StudioWorkspace.read(selection.workspace()).archive();
            StudioWorkspace.readArchive(archive);
            Files.createDirectories(rememberedWorkspace.getParent());
            Path staging = Files.createTempFile(rememberedWorkspace.getParent(), ".business-workspace-", ".zip");
            try {
                Files.write(staging, archive);
                Files.move(staging, rememberedWorkspace, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(staging);
            }
            return check;
        }, false, result -> {
            if (result.path("ok").asBoolean()) activateProject(selection);
            else message(result.path("message").asText(text.get("failure.generic")), true);
        });
    }

    private void activateProject(StudioProject selected) {
        project = selected;
        chrome.active(active, project.name());
        setupOpened = false;
        workbench.adoptProject(selected.workspace());
        if ("business".equals(active)) configured.open(project);
        else navigate("business");
    }

    boolean busy() { return busy; }

    void message(String message, boolean error) {
        status.setText(message);
        status.setForeground(error ? RED : MUTED);
        status.setToolTipText(message);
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

    void run(String title, StudioRuntime.Operation operation, ObjectNode input, boolean diagnostics,
             Consumer<ObjectNode> finished) {
        work(title, trace -> runtime.run(operation, input, trace), diagnostics, finished);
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
            @Override protected ObjectNode doInBackground() throws Exception {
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
            }
        }.execute();
    }

    private void setBusy(boolean working) {
        busy = working;
        chrome.updateControls(working);
        progress.setIndeterminate(working);
        progress.setVisible(working);
        business.updateControls();
        configured.updateControls();
        setup.updateControls();
        workbench.updateControls();
    }

    static JPanel vertical(java.awt.Color color) {
        var result = panel(null, color);
        result.setLayout(new BoxLayout(result, BoxLayout.Y_AXIS));
        return result;
    }

    static void stacked(JPanel target, JComponent component, int gap) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        target.add(component);
        if (gap > 0) target.add(Box.createVerticalStrut(gap));
    }
}

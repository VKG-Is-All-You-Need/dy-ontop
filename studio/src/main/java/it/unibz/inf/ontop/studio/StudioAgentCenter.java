package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.nio.file.Path;
import java.util.List;
import java.util.ResourceBundle;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioAgentCenter extends JPanel {
    private final StudioWorkspaceSession owner;
    private final ResourceBundle words;
    private final JLabel status = label("", 13f, Font.BOLD, TEXT);
    private final JLabel detections = label("", 12f, Font.PLAIN, MUTED);
    private final JTextField directory = new JTextField(18);
    private final JComboBox<String> provider;
    private final JTextArea files = new JTextArea(5, 20);
    private final JButton install;
    private final JButton detach;
    private final JButton choose;
    private final JButton copy;
    private final JButton openFolder;
    private final JButton graph;
    private final JButton action;
    private final JButton codexBot;
    private Path project;
    private boolean attached;
    private boolean installable;
    private boolean existingSnapshot;

    StudioAgentCenter(StudioWorkspaceSession owner) {
        super(new BorderLayout(0, 14));
        this.owner = owner;
        words = ResourceBundle.getBundle("dyontop.studio.agent", owner.text.locale());
        setName("studio.agent");
        background(this, BASE);
        setBorder(pad(16, 18));

        var head = vertical(BASE);
        stacked(head, label(t("title"), 25, Font.BOLD, TEXT), 5);
        stacked(head, paragraph(t("lead"), MUTED), 0);
        add(head, BorderLayout.NORTH);

        choose = button("studio.agent.folder", t("browse"), false);
        choose.addActionListener(event -> choose());
        provider = new JComboBox<>(new String[]{t("shared"), t("claude"), t("both")});
        provider.setName("studio.agent.placement");
        provider.addActionListener(event -> {
            if (!attached) inspect();
        });
        directory.setName("studio.agent.directory");
        directory.setEditable(false);
        directory.putClientProperty("JTextField.placeholderText", t("selectFolder"));
        status.setName("studio.agent.status");
        files.setName("studio.agent.preview");
        files.setEditable(false);
        files.setFont(CODE);
        files.setBorder(pad(7, 9));

        install = button("studio.agent.install", t("install"), true);
        install.addActionListener(event -> install());
        detach = button("studio.agent.detach", t("detach"), false);
        detach.addActionListener(event -> detach());
        openFolder = button("studio.agent.openFolder", t("openFolder"), false);
        openFolder.addActionListener(event -> openFolder());

        var setup = vertical(PANEL);
        setup.setBorder(outline(14, 14));
        stacked(setup, label(t("scope"), 18, Font.BOLD, TEXT), 7);
        stacked(setup, paragraph(t("scope.body"), MUTED), 10);
        var location = panel(new BorderLayout(6, 0), PANEL);
        var pathCaption = label(t("folder"), 13, Font.PLAIN, TEXT);
        pathCaption.setLabelFor(directory);
        location.add(pathCaption, BorderLayout.WEST);
        location.add(directory);
        location.add(choose, BorderLayout.EAST);
        stacked(setup, location, 8);
        var target = label(t("provider"), 13, Font.PLAIN, TEXT);
        target.setLabelFor(provider);
        stacked(setup, target, 4);
        stacked(setup, provider, 8);
        stacked(setup, status, 6);
        stacked(setup, scroll(files), 9);
        stacked(setup, row(install, detach, openFolder), 0);

        var access = vertical(PANEL);
        access.setBorder(outline(14, 14));
        stacked(access, label(t("capabilities"), 18, Font.BOLD, TEXT), 5);
        stacked(access, detections, 11);
        for (String key : List.of("explore", "draft", "review")) {
            stacked(access, label(t(key), 14, Font.BOLD, TEXT), 2);
            stacked(access, paragraph(t(key + ".body"), MUTED), 11);
        }
        var command = new JComboBox<>(new String[]{"workspace info", "workspace capabilities", "workspace schema",
                "workspace graph", "workspace validate", "agent mcp --project ."});
        command.setName("studio.agent.command");
        var caption = label(t("command"), 13, Font.PLAIN, TEXT);
        caption.setLabelFor(command);
        stacked(access, caption, 4);
        stacked(access, command, 5);
        copy = button("studio.agent.copy", t("copy"), false);
        copy.addActionListener(event -> {
            String selected = (String) command.getSelectedItem();
            if (selected.equals("workspace capabilities")) copy(cli() + " " + selected);
            else if (project != null) copy(cli() + " " + selected.replace(" --project .", "") + " --project " + shellArgument(project.toString()));
        });
        graph = button("studio.agent.aiGraph", t("aiGraph"), false);
        graph.addActionListener(event -> owner.aiGraph());
        action = button("studio.agent.aiAction", t("aiAction"), false);
        action.addActionListener(event -> owner.aiAction());
        codexBot = button("studio.agent.codexBot", t("codexBot"), false);
        codexBot.addActionListener(event -> owner.openCodexBot());
        stacked(access, row(codexBot), 9);
        stacked(access, row(copy), 9);
        stacked(access, row(graph, action), 0);

        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, cardScroll(setup), cardScroll(access));
        split.setBorder(null);
        split.setResizeWeight(.55);
        split.setDividerSize(8);
        split.setContinuousLayout(true);
        split.setMinimumSize(new Dimension(350, 225));
        add(split, BorderLayout.CENTER);
        status.setText(t("selectFolder"));
        updateControls();
    }

    private JPanel row(JButton... buttons) {
        var panel = panel(new FlowLayout(FlowLayout.LEADING, 5, 0), PANEL);
        for (var button : buttons) panel.add(button);
        return panel;
    }

    private static JScrollPane cardScroll(JPanel card) {
        var column = panel(new BorderLayout(), BASE);
        column.add(card, BorderLayout.NORTH);
        var scroll = scroll(column);
        background(scroll.getViewport(), BASE);
        return scroll;
    }

    void shown() {
        var prefs = owner.window().preferences();
        var found = new java.util.ArrayList<String>();
        for (var cli : List.of(StudioAiCli.Provider.CODEX, StudioAiCli.Provider.CLAUDE, StudioAiCli.Provider.GEMINI)) {
            if (!StudioAiCli.find(cli, prefs.aiPaths.getOrDefault(cli, "")).isEmpty()) found.add(cli.label);
        }
        if (StudioAiCli.installedOnPath("opencode")) found.add("OpenCode");
        detections.setText(found.isEmpty() ? t("found.none") : t("found", String.join(" · ", found)));
        if (project != null) inspect();
    }

    private void choose() {
        var chooser = new JFileChooser();
        chooser.setName("studio.agent.chooser");
        chooser.setDialogTitle(t("selectFolder"));
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (project != null) chooser.setCurrentDirectory(project.toFile());
        if (chooser.showOpenDialog(owner.window()) == JFileChooser.APPROVE_OPTION) {
            project = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
            directory.setText(project.toString());
            directory.setCaretPosition(directory.getDocument().getLength());
            directory.setToolTipText(project.toString());
            inspect();
        }
    }

    private StudioAgentProject.Placement placement() {
        return StudioAgentProject.Placement.values()[provider.getSelectedIndex()];
    }

    private void inspect() {
        if (project == null || owner.busy()) return;
        var target = project;
        var filter = placement();
        owner.work(t("checking"), () -> StudioAgentProject.preview(target, filter, true), false, this::showPreview);
    }

    private void showPreview(ObjectNode result) {
        attached = result.path("attached").asBoolean();
        if (attached) provider.setSelectedIndex(StudioAgentProject.Placement.valueOf(result.path("placement").asText()).ordinal());
        existingSnapshot = result.path("existingSnapshot").asBoolean();
        installable = result.path("ok").asBoolean() && result.path("conflicts").isEmpty() && !attached;
        var lines = new java.util.ArrayList<String>();
        result.path("files").forEach(file -> lines.add(file.asText()));
        if (result.has("lock")) lines.add(result.path("lock").asText());
        files.setText(String.join("\n", lines));
        files.setCaretPosition(0);
        if (!result.path("ok").asBoolean()) notice(result.path("message").asText(t("failed")), true);
        else if (!result.path("conflicts").isEmpty()) notice(t(attached ? "attached.conflict" : "conflict"), true);
        else notice(t(attached ? "attached" : existingSnapshot ? "reuse" : "ready"), false);
        updateControls();
    }

    private void install() {
        if (!installable || project == null) return;
        var pane = vertical(PANEL);
        stacked(pane, paragraph(t(existingSnapshot ? "confirm.reuse" : "confirm.body", project), TEXT), 9);
        stacked(pane, paragraph(files.getText(), MUTED), 0);
        if (!owner.confirm(t("install"), pane, "studio.agent.install.confirm", t("install"))) return;
        var snapshot = owner.workspaceDraft();
        var root = project;
        var placement = placement();
        owner.work(t("checking"), () -> StudioAgentProject.install(root, placement, null, StudioWorkspaceTools.cleanArchive(snapshot)),
                false, result -> {
                    if (result.path("ok").asBoolean()) inspect();
                    else notice(result.path("message").asText(t("failed")), true);
                });
    }

    private void detach() {
        if (!attached || project == null) return;
        var body = paragraph(t("detach.body"), TEXT);
        if (!owner.confirm(t("detach"), body, "studio.agent.detach.confirm", t("detach"))) return;
        var root = project;
        var placement = placement();
        owner.work(t("checking"), () -> {
            var detached = StudioAgentProject.detach(root);
            var result = StudioAgentProject.preview(root, placement, true);
            result.set("preservedSkills", detached.path("preservedSkills"));
            return result;
        }, false, result -> {
            if (!result.path("ok").asBoolean()) notice(result.path("message").asText(t("failed")), true);
            else {
                showPreview(result);
                notice(t(result.path("preservedSkills").isEmpty() ? "detached" : "preserved"), false);
            }
        });
    }

    void updateControls() {
        boolean idle = !owner.busy();
        choose.setEnabled(idle);
        provider.setEnabled(idle && !attached);
        install.setEnabled(idle && installable);
        detach.setEnabled(idle && attached);
        openFolder.setEnabled(project != null);
        copy.setEnabled(project != null);
        graph.setEnabled(idle);
        action.setEnabled(idle);
        codexBot.setEnabled(idle);
    }

    private void openFolder() {
        try { Desktop.getDesktop().open(project.toFile()); }
        catch (Exception e) { notice(t("failed"), true); }
    }

    private void copy(String value) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(value), null);
            owner.message(t("copied"), false);
        } catch (IllegalStateException e) {
            notice(t("failed"), true);
        }
    }

    private static String cli() {
        Path executable = StudioAgentCli.localLauncher();
        if (executable == null) return "dyontop";
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        return (windows ? "& " : "") + shellArgument(executable.toString());
    }

    private static String shellArgument(String value) {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        return "'" + value.replace("'", windows ? "''" : "'\\''") + "'";
    }

    private void notice(String value, boolean failed) {
        status.setText(value);
        foreground(status, failed ? AMBER : TEXT);
        owner.message(value, failed);
    }

    private String t(String key, Object... values) {
        return String.format(owner.text.locale(), words.getString(key), values);
    }
}

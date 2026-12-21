package it.unibz.inf.ontop.studio;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.ResourceBundle;
import java.util.concurrent.ExecutionException;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

/** Chooses a local interactive Agent for one Studio workspace. */
final class StudioAgentLauncher {
    private final StudioWorkspaceSession owner;
    private final ResourceBundle words;
    private final JDialog dialog;
    private final JComboBox<Provider> providers = new JComboBox<>(Provider.TERMINALS.toArray(new Provider[0]));
    private final EnumMap<Provider, String> overrides = new EnumMap<>(Provider.class);
    private final EnumMap<Provider, List<String>> commands = new EnumMap<>(Provider.class);
    private final JTextField executable = pathField("studio.agentLauncher.executable");
    private final JTextField folder = pathField("studio.agentLauncher.directory");
    private final JLabel status = label("", 13f, Font.PLAIN, MUTED);
    private final Path localDirectory;
    private Path directory;

    StudioAgentLauncher(StudioWorkspaceSession owner, Path projectDirectory) {
        this.owner = owner;
        words = ResourceBundle.getBundle("dyontop.studio.agent-launcher", owner.text.locale());
        localDirectory = owner.runtime.applicationData().resolve("agent-terminals").resolve(owner.id.toString());
        directory = projectDirectory == null ? localDirectory : projectDirectory;
        dialog = new JDialog(owner.window(), t("title"), true);
        dialog.setName("studio.agentLauncher");
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        var prefs = owner.window().preferences();
        overrides.putAll(prefs.aiPaths);
        scan();
        var initial = prefs.terminalProvider;
        if (initial == null) initial = Provider.TERMINALS.stream().filter(this::found).findFirst().orElse(Provider.CLAUDE);
        providers.setSelectedItem(initial);
        providers.setName("studio.agentLauncher.provider");
        providers.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                var provider = (Provider) value;
                String summary = provider == null ? "" : t(found(provider) ? "available" : "missing", name(provider));
                return super.getListCellRendererComponent(list, summary, index, selected, focus);
            }
        });

        var launch = button("studio.agentLauncher.open", t("open"), true);
        var browse = button("studio.agentLauncher.browse", t("browse"), false);
        var detect = quietButton("studio.agentLauncher.detect", t("detect"));
        var docs = quietButton("studio.agentLauncher.docs", t("docs"));
        var chooseFolder = button("studio.agentLauncher.chooseDirectory", t("chooseDirectory"), false);
        var cancel = quietButton("studio.agentLauncher.cancel", owner.text.get("cancel"));
        status.setName("studio.agentLauncher.status");

        Runnable refresh = () -> {
            var provider = provider();
            var command = commands.get(provider);
            String override = overrides.getOrDefault(provider, "");
            showPath(executable, override.isEmpty() && !command.isEmpty() ? command.get(command.size() - 1) : override);
            showPath(folder, directory.toString());
            status.setText(t(command.isEmpty() ? "chooseExecutable" : "ready"));
            foreground(status, command.isEmpty() ? AMBER : MUTED);
            docs.setEnabled(!provider.docs.isEmpty() && Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE));
            detect.setEnabled(!provider.command.isEmpty());
            launch.setEnabled(!command.isEmpty());
        };
        providers.addActionListener(event -> refresh.run());
        detect.addActionListener(event -> {
            overrides.remove(provider());
            scan();
            refresh.run();
        });
        browse.addActionListener(event -> {
            var picker = new JFileChooser();
            picker.setName("studio.agentLauncher.executablePicker");
            picker.setDialogTitle(t("executable"));
            if (picker.showOpenDialog(dialog) != JFileChooser.APPROVE_OPTION) return;
            overrides.put(provider(), picker.getSelectedFile().getAbsolutePath());
            scan();
            refresh.run();
        });
        chooseFolder.addActionListener(event -> {
            var picker = new JFileChooser(directory.toFile());
            picker.setName("studio.agentLauncher.directoryPicker");
            picker.setDialogTitle(t("directory"));
            picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (picker.showOpenDialog(dialog) != JFileChooser.APPROVE_OPTION) return;
            directory = picker.getSelectedFile().toPath().toAbsolutePath().normalize();
            refresh.run();
        });
        docs.addActionListener(event -> {
            try { Desktop.getDesktop().browse(URI.create(provider().docs)); }
            catch (IOException e) { status.setText(t("docs.failed")); }
        });
        cancel.addActionListener(event -> dialog.dispose());

        var content = vertical(PANEL);
        content.setBorder(pad(18, 23));
        var title = label(t("title"), 22f, Font.BOLD, TEXT);
        title.setIcon(StudioIcon.BOT.icon(20, PRIMARY));
        title.setIconTextGap(10);
        stacked(content, title, 6);
        stacked(content, paragraph(t("lead"), MUTED), 14);
        stacked(content, caption("provider", providers), 4);
        stacked(content, providers, 12);
        stacked(content, caption("executable", executable), 4);
        stacked(content, fieldRow(executable, browse), 5);
        stacked(content, buttonRow(FlowLayout.LEADING, detect, docs), 10);
        stacked(content, caption("directory", folder), 4);
        stacked(content, fieldRow(folder, chooseFolder), 12);
        stacked(content, status, 10);
        stacked(content, buttonRow(FlowLayout.TRAILING, cancel, launch), 0);

        var controls = List.of(providers, browse, detect, docs, chooseFolder, cancel, launch);
        launch.addActionListener(event -> {
            var selected = provider();
            var binary = commands.get(selected);
            Path target = directory;
            Path session;
            try { session = owner.window().agentUiSession(owner); }
            catch (java.io.IOException failure) {
                status.setText(t("failed"));
                return;
            }
            String override = overrides.getOrDefault(selected, "");
            controls.forEach(control -> control.setEnabled(false));
            status.setText(t("opening", name(selected)));
            dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            new SwingWorker<Void, Void>() {
                @Override protected Void doInBackground() throws Exception {
                    if (target.equals(localDirectory)) Files.createDirectories(target);
                    StudioAgentTerminal.open(selected, binary, target, owner.runtime.applicationData(), owner.text.locale(), session);
                    return null;
                }

                @Override protected void done() {
                    try {
                        get();
                        owner.message(t("opened", name(selected)), false);
                        owner.window().saveAgentTerminal(selected, override);
                        dialog.dispose();
                    } catch (ExecutionException | InterruptedException failure) {
                        controls.forEach(control -> control.setEnabled(true));
                        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                        scan();
                        refresh.run();
                        status.setText(t(Files.isDirectory(target) ? "failed" : "invalidDirectory"));
                        foreground(status, AMBER);
                        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                    }
                }
            }.execute();
        });
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(launch);
        dialog.getRootPane().registerKeyboardAction(event -> cancel.doClick(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JPanel.WHEN_IN_FOCUSED_WINDOW);
        refresh.run();
        dialog.pack();
        dialog.setLocationRelativeTo(owner.window());
    }

    void show() { dialog.setVisible(true); }

    private void scan() {
        for (var provider : Provider.TERMINALS) commands.put(provider, StudioAiCli.find(provider, overrides.getOrDefault(provider, "")));
        providers.repaint();
    }

    private Provider provider() { return (Provider) providers.getSelectedItem(); }
    private boolean found(Provider provider) { return !commands.getOrDefault(provider, List.of()).isEmpty(); }
    private String name(Provider provider) { return provider == Provider.LOCAL ? t("local") : provider.label; }
    private String t(String key, Object... values) { return String.format(owner.text.locale(), words.getString(key), values); }

    private JLabel caption(String key, Component control) {
        var label = label(t(key), 13f, Font.BOLD, TEXT);
        label.setLabelFor(control);
        return label;
    }

    private static JTextField pathField(String name) {
        var field = new JTextField(34);
        field.setName(name);
        field.setEditable(false);
        return field;
    }

    private static void showPath(JTextField field, String path) {
        field.setText(path);
        field.setCaretPosition(0);
        field.setToolTipText(path);
    }

    private static JPanel fieldRow(JTextField field, Component button) {
        var row = panel(new BorderLayout(6, 0), PANEL);
        row.add(field, BorderLayout.CENTER);
        row.add(button, BorderLayout.EAST);
        return row;
    }

    private static JPanel buttonRow(int alignment, Component... buttons) {
        var row = panel(new FlowLayout(alignment, 6, 0), PANEL);
        for (var button : buttons) row.add(button);
        return row;
    }
}

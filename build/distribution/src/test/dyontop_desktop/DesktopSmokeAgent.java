import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.InputEvent;
import java.awt.event.WindowEvent;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.text.JTextComponent;

public final class DesktopSmokeAgent {
    private DesktopSmokeAgent() {}

    public static void premain(String options, Instrumentation instrumentation) {
        // The Action-service child inherits JAVA_TOOL_OPTIONS. Only the desktop main starts the test.
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain,
                                    byte[] bytecode) {
                if ("it/unibz/inf/ontop/studio/StudioDesktop".equals(name)) {
                    new Thread(DesktopSmokeAgent::run, "desktop-smoke").start();
                }
                return null;
            }
        });
    }

    private static void run() {
        Path report = Path.of(System.getProperty("desktop.smoke.report"));
        try {
            switch (System.getProperty("desktop.smoke.scenario", "sample")) {
                case "booking": verifyBooking(); break;
                case "business-skill": verifySavedBusinessSkill(); break;
                case "business-skill-restart": verifyReusedBusinessSkill(); break;
                case "assistant": verifyAssistant(); break;
                case "codex-bot": verifyCodexBot(); break;
                case "agent-recovery": verifyAgentRecovery(); break;
                case "workspaces": verifyWorkspaces(); break;
                case "workspaces-restart": verifyRestoredWorkspaces(); break;
                case "ontology": verifyOntology(); break;
                case "knowledge": verifyKnowledge(); break;
                case "agent-launcher": verifyAgentLauncher(); break;
                case "project-agent": verifyProjectAgent(); break;
                case "project-agent-restart": verifyProjectHistoryRestart(); break;
                default: verify();
            }
            Files.writeString(report, "OK\n");
            SwingUtilities.invokeLater(() -> {
                Window window = (Window) find("studio.window");
                window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
            });
        } catch (Throwable failure) {
            try {
                var trace = new StringWriter();
                failure.printStackTrace(new PrintWriter(trace));
                Files.writeString(report, trace.toString());
            } catch (Exception writeFailure) {
                failure.addSuppressed(writeFailure);
            }
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verifyAgentRecovery() throws Exception {
        await("Studio menu", () -> find("studio.window") != null);
        click("studio.nav.assistant");
        onEdt(() -> {
            ((javax.swing.JComboBox<?>) find("studio.assistant.mode")).setSelectedIndex(1);
            return null;
        });
        var home = Path.of(System.getenv("CODEX_HOME"));
        var executions = home.resolve("exec-count");
        var state = home.resolve("fixture-state");
        sendAgentGoal("hi");
        await("hello gets a direct answer", () -> text("studio.assistant.reply").contains("你好")
                && find("studio.assistant.next.knowledge") != null);
        sendAgentGoal("Consult the records");
        await("signed out is explained before sending a prompt", () -> text("studio.assistant.reply").contains("codex login")
                && find("studio.assistant.next.openCli") != null);
        if (Files.exists(executions)) throw new AssertionError("Signed out request reached the model CLI");
        Files.writeString(state, "provider-error");
        sendAgentGoal("Consult the records");
        await("signed-in provider exit is distinct from login", () -> text("studio.assistant.reply").contains("退出码 42")
                && !text("studio.assistant.reply").contains("登录") && find("studio.assistant.next.openCli") != null);
        if (text("studio.assistant.reply").contains("Synthetic private diagnostic"))
            throw new AssertionError("The provider's stderr reached the chat");
        Files.writeString(state, "ready");
        sendAgentGoal("Consult the records");
        await("Orca parsed the provider's successful reply", () -> text("studio.assistant.reply").contains("可以让我导入资料"));
        if (Files.readAllLines(executions).size() != 2) throw new AssertionError("Wrong number of CLI executions");
    }

    private static void sendAgentGoal(String request) throws Exception {
        onEdt(() -> {
            ((JTextComponent) find("studio.assistant.goal")).setText(request);
            return null;
        });
        click("studio.assistant.send");
    }

    private static void verifyKnowledge() throws Exception {
        await("Studio menu", () -> find("studio.window") != null);
        click("studio.nav.assistant");
        click("studio.assistant.start.knowledge");
        await("the bundled PDF and Word yield seven reviewed suggestions", () -> {
            var table = (JTable) find("studio.knowledge.choices");
            return table != null && table.getRowCount() == 7 && text("studio.knowledge.evidence").contains("Page 1");
        });
        onEdt(() -> {
            var table = (JTable) find("studio.knowledge.choices");
            for (int row = 0; row < table.getRowCount(); row++) {
                if ("Atlas Services".equals(table.getValueAt(row, 1))) {
                    table.setValueAt(false, row, 0);
                    return null;
                }
            }
            throw new AssertionError("The Word contractor suggestion is absent.");
        });
        click("studio.knowledge.confirm");
        click("studio.assistant.next.graph");
        await("the confirmed documents reach the ontology graph", () -> graphPoint("Pump P-17") != null
                && graphPoint("Cooling Unit C-3") != null && graphPoint("Riverside Plant") != null);
        if (onEdt(() -> graphPoint("Atlas Services") != null)) {
            throw new AssertionError("Studio imported an unchecked suggestion.");
        }
        await("the graph has finished loading before closing Studio", () -> {
            var connect = find("studio.ontology.connect");
            return connect != null && connect.isEnabled();
        });
    }

    private static void verify() throws Exception {
        await("visible desktop window", () -> find("studio.window") != null);
        click("studio.nav.ontology");
        verifyChrome();
        click("studio.nav.orders");
        await("order 42 in the sample inbox", () -> {
            var orders = (JTable) find("studio.orders.table");
            return orders != null && orders.isEnabled() && row("studio.orders.table", "42", "Pending") >= 0;
        });
        onEdt(() -> {
            var orders = (JTable) find("studio.orders.table");
            int order = row("studio.orders.table", "42", "Pending");
            orders.clearSelection();
            orders.changeSelection(order, 0, false, false);
            return null;
        });
        await("approval note enabled", () -> {
            var note = (JTextComponent) find("studio.orders.note");
            return note != null && note.isEnabled();
        });
        onEdt(() -> {
            var note = (JTextComponent) find("studio.orders.note");
            note.setText("Verified the safety equipment purchase");
            return null;
        });
        click("studio.orders.approve");
        click("studio.orders.confirm");
        await("approval receipt", () -> hasReceipt("studio.orders.receipt", "Order #42 approved.\nExecution receipt\n"));
        await("pending inbox updated", () -> {
            var filter = (JComboBox<?>) find("studio.orders.filter");
            return filter != null && filter.isEnabled() && row("studio.orders.table", "42") < 0;
        });
        onEdt(() -> {
            var filter = (JComboBox<?>) find("studio.orders.filter");
            filter.setSelectedIndex(0);
            return null;
        });
        await("order 42 approved", () -> row("studio.orders.table", "42", "Approved") >= 0);

        click("studio.nav.inventory");
        await("DuckDB inventory", () -> row("studio.inventory.table", "USB-C Cable") >= 0
                && row("studio.inventory.table", "Adapter") >= 0);

        click("studio.nav.orders");
        click("studio.orders.refresh");
        await("refreshed order 42 approved", () -> {
            var refresh = (AbstractButton) find("studio.orders.refresh");
            return refresh != null && refresh.isEnabled() && row("studio.orders.table", "42", "Approved") >= 0;
        });

        click("studio.nav.automation");
        click("studio.automation.run");
        await("successful automation receipt", DesktopSmokeAgent::automationSucceeded);
        String receipt = onEdt(() -> text("studio.automation.receipt"));
        click("studio.automation.run");
        await("automation returns the original receipt on replay", () -> {
            var run = (AbstractButton) find("studio.automation.run");
            return run != null && run.isEnabled() && receipt.equals(text("studio.automation.receipt"));
        });
        click("studio.nav.orders");
        await("automated order 1001 approved", () -> row("studio.orders.table", "1001", "Approved") >= 0);

        openSource();
        await("configuration source editor", () -> find("studio.config.editor") != null);
        click("studio.config.query");
        await("workbench query results", () -> {
            var results = (JTable) find("studio.config.results");
            return results != null && results.getRowCount() == 3;
        });
        click("studio.config.plan");
        await("workbench SQL plan", () -> text("studio.config.output").toUpperCase(java.util.Locale.ROOT).contains("SELECT"));
        verifyEditorAppearance();
        if (Boolean.getBoolean("desktop.smoke.drivers")) {
            verifyDrivers();
        }
    }

    private static void verifyChrome() throws Exception {
        await("initial ontology inspector finished", () -> text("studio.status").equals("Live ontology is up to date"));
        click("studio.nav.business");
        await("desktop menus, workspace sidebar and first-run actions", () ->
                find("studio.menu") instanceof JMenuBar && find("studio.sidebar") != null
                        && find("studio.business.start") instanceof AbstractButton);
        click("studio.sidebar.search");
        await("command palette", () -> find("studio.palette.query") instanceof JTextField);
        onEdt(() -> {
            ((JTextField) find("studio.palette.query")).setText("preferences");
            var results = (JList<?>) find("studio.palette.results");
            if (results.getModel().getSize() != 1 || !results.getSelectedValue().toString().contains("Preferences")) {
                throw new AssertionError("Preferences was not discoverable in the command palette");
            }
            SwingUtilities.invokeLater(() -> ((JTextField) find("studio.palette.query")).postActionEvent());
            return null;
        });
        await("search command opened preferences", () -> find("studio.preferences.restore") instanceof JCheckBox);
        onEdt(() -> {
            ((JCheckBox) find("studio.preferences.restore")).setSelected(false);
            ((JCheckBox) find("studio.preferences.all")).setSelected(true);
            ((JComboBox<?>) find("studio.preferences.appearance")).setSelectedItem("Dark");
            return null;
        });
        click("studio.preferences.save");
        await("saved preferences and applied dark theme", () -> darkAppearance()
                && text("studio.status").equals("Preferences saved."));
        var saved = Files.readString(Path.of(System.getProperty("dyontop.data"), "desktop-preferences.properties"));
        if (!saved.contains("reopenWorkspace=false") || !saved.contains("showAllObjects=true")
                || !saved.contains("appearance=DARK")) {
            throw new AssertionError("The selected preferences were not persisted");
        }
    }

    private static void verifyProjectAgent() throws Exception {
        await("configuration fixture opened", () -> find("studio.config.editor") instanceof JTextComponent);
        click("studio.appearance");
        click("studio.appearance.dark");
        await("the toolbar applied dark appearance", DesktopSmokeAgent::darkAppearance);
        click("studio.appearance");
        click("studio.appearance.system");
        Path preferences = Path.of(System.getProperty("dyontop.data"), "desktop-preferences.properties");
        await("follow-system mode saved from the toolbar", () -> Files.readString(preferences).contains("appearance=SYSTEM"));
        click("studio.appearance");
        click("studio.appearance.light");
        await("the toolbar applied light appearance", () -> !darkAppearance()
                && Files.readString(preferences).contains("appearance=LIGHT"));

        Path project = Files.createDirectory(preferences.getParent().getParent().resolve("Ontology project"));
        Path manifest = project.resolve(".dyontop/agent.json");
        Path snapshot = project.resolve(".dyontop/workspace.zip");
        Path shared = project.resolve(".agents/skills/dyontop-workspace/SKILL.md");
        Path claude = project.resolve(".claude/skills/dyontop-workspace/SKILL.md");
        click("studio.nav.agent");
        click("studio.agent.folder");
        await("project folder picker", () -> workspaceChooser() != null);
        SwingUtilities.invokeLater(() -> {
            var picker = workspaceChooser();
            picker.setSelectedFile(project.toFile());
            picker.approveSelection();
        });
        await("project skill paths are previewed", () -> text("studio.agent.preview").contains(".agents/skills/"));
        onEdt(() -> {
            ((JComboBox<?>) find("studio.agent.placement")).setSelectedIndex(2);
            return null;
        });
        await("both requested skill paths are previewed", () -> text("studio.agent.preview").contains(".claude/skills/"));
        onEdt(() -> {
            var choose = find("studio.agent.folder");
            if (choose.getHeight() > choose.getPreferredSize().height * 1.5) {
                throw new AssertionError("The folder control stretched across the project card");
            }
            return null;
        });
        if (Files.exists(manifest) || Files.exists(shared)) throw new AssertionError("Preview wrote project files");
        click("studio.agent.install");
        click("studio.agent.install.confirm");
        await("the project skill is attached", () -> Files.isRegularFile(manifest) && Files.isRegularFile(snapshot)
                && Files.isRegularFile(shared) && Files.isRegularFile(claude)
                && find("studio.agent.detach").isEnabled());
        try (var content = new java.util.zip.ZipFile(snapshot.toFile())) {
            var entry = content.getEntry("orders.properties");
            if (entry == null) throw new AssertionError("The project lost the selected workspace's connection settings");
            try (var properties = content.getInputStream(entry)) {
                if (new String(properties.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains("jdbc.password")) {
                    throw new AssertionError("The snapshot contains a JDBC password");
                }
            }
        }
        Files.writeString(claude, "Keep this user edit");
        click("studio.agent.detach");
        click("studio.agent.detach.confirm");
        await("detach preserves the edited skill and workspace", () -> !Files.exists(manifest) && !Files.exists(shared)
                && Files.isRegularFile(snapshot) && Files.readString(claude).equals("Keep this user edit")
                && text("studio.agent.status").contains("Edited files"));
        verifyTaskImport(project);
    }

    private static void verifyTaskImport(Path project) throws Exception {
        var sources = Files.createDirectory(project.resolve("Inputs"));
        var ontology = Files.writeString(sources.resolve("room.ttl"), "<urn:room> a <http://www.w3.org/2002/07/owl#Class> .");
        Files.writeString(sources.resolve("connection.properties"), "jdbc.url=jdbc:duckdb:\njdbc.driver=org.duckdb.DuckDBDriver\n");
        click("studio.nav.assistant");
        await("goal-first workspace starts in built-in mode", () -> find("studio.assistant.goal") instanceof JTextComponent);
        onEdt(() -> {
            ((JTextComponent) find("studio.assistant.goal")).setText("Create a project “Agent rehearsal”");
            return null;
        });
        click("studio.assistant.send");
        await("the Agent asks where to create the new project", () -> workspaceChooser() != null);
        SwingUtilities.invokeLater(() -> {
            var picker = workspaceChooser();
            picker.setSelectedFile(project.toFile());
            picker.approveSelection();
        });
        Path created = project.resolve("Agent rehearsal/.dyontop/project.json");
        await("the Agent created the project and recorded the first version", () -> Files.isRegularFile(created)
                && text("studio.assistant.reply").contains("Created Agent rehearsal"));
        click("studio.assistant.openCli");
        await("the CLI launcher suggests the current project's folder", () ->
                text("studio.agentLauncher.directory").equals(created.getParent().getParent().toRealPath().toString()));
        click("studio.agentLauncher.cancel");
        click("studio.assistant.next.import");
        await("the next step opens the source picker directly", () -> workspaceChooser() != null);
        SwingUtilities.invokeLater(() -> {
            var picker = workspaceChooser();
            picker.setSelectedFile(sources.toFile());
            picker.approveSelection();
        });
        await("the agent recognizes the ontology and JDBC source", () -> text("studio.assistant.reply").contains("room.ttl")
                && text("studio.assistant.reply").contains("connection.properties"));
        await("the Agent offers a graph build when the database has no read mapping", () -> {
            var build = find("studio.assistant.next.build");
            return build != null && build.isEnabled();
        });
        await("the imported draft is versioned", () -> {
            try (var snapshots = Files.list(created.getParent().resolve("versions"))) {
                return snapshots.filter(path -> Files.isRegularFile(path.resolve("workspace.zip"))).count() == 2L;
            }
        });
        click("studio.appearance");
        click("studio.appearance.dark");
        await("dark theme before displaying an on-screen hint", DesktopSmokeAgent::darkAppearance);
        onEdt(() -> { javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath(); return null; });
        onEdt(() -> {
            ((JTextComponent) find("studio.assistant.goal")).setText("Show me where to import");
            return null;
        });
        click("studio.assistant.send");
        await("the Agent points at the source controls", () -> text("studio.coach.title").equals("Choose inputs"));
        if (!onEdt(() -> find("studio.coach.bubble").getBackground().getRed() < 100)) {
            throw new AssertionError("The guidance bubble retained its original light palette");
        }
        click("studio.coach.next");
        await("the walkthrough points at a second control", () -> text("studio.coach.title").equals("Open the regular workspace"));
        click("studio.coach.close");
        await("the walkthrough closes", () -> find("studio.coach.bubble") == null);
        click("studio.assistant.open");
        await("normal setup receives the assistant's JDBC source", () -> text("studio.setup.jdbcUrl").equals("jdbc:duckdb:"));
        click("studio.nav.history");
        await("the native history shows imported configuration changes", () -> text("studio.history.detail").contains("Sources imported")
                && text("studio.history.detail").contains("Database connection  ·  Added"));
        onEdt(() -> {
            ((JList<?>) find("studio.history.timeline")).setSelectedIndex(1);
            return null;
        });
        await("the timeline can explain the initial project version", () -> text("studio.history.detail").contains("Project created"));
        click("studio.history.restore");
        click("studio.history.confirmRestore");
        await("restoring creates a new version and preserves the source ID", () -> text("studio.history.detail").contains("Version restored")
                && text("studio.history.detail").contains("Restored from version"));
        if (!Files.readString(ontology).contains("urn:room")) throw new AssertionError("Agent import modified its source");
    }

    private static void verifyProjectHistoryRestart() throws Exception {
        await("Studio reopened the versioned project and its selected timeline", () -> {
            String detail = text("studio.history.detail");
            var history = (JList<?>) find("studio.history.timeline");
            return detail.contains("Version restored") && detail.contains("Restored from version")
                    && history != null && history.getModel().getSize() == 3;
        });
    }

    private static void openSource() throws Exception {
        invokeMenu("studio.menu.nav.workbench");
    }

    private static void invokeMenu(String name) throws Exception {
        await(name, () -> menuItem(name) != null && menuItem(name).isEnabled());
        SwingUtilities.invokeLater(() -> menuItem(name).doClick(0));
    }

    private static JMenuItem menuItem(String name) {
        var bar = (JMenuBar) find("studio.menu");
        if (bar == null) return null;
        for (int i = 0; i < bar.getMenuCount(); i++) {
            var match = menuItem(bar.getMenu(i), name);
            if (match != null) return match;
        }
        return null;
    }

    private static JMenuItem menuItem(JMenu menu, String name) {
        for (Component child : menu.getMenuComponents()) {
            if (child instanceof JMenuItem && name.equals(child.getName())) return (JMenuItem) child;
            if (child instanceof JMenu) {
                var match = menuItem((JMenu) child, name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static boolean darkAppearance() {
        return UIManager.getLookAndFeel().getClass().getSimpleName().equals("FlatDarkLaf");
    }

    private static void verifyEditorAppearance() throws Exception {
        var editor = onEdt(() -> (JTextComponent) find("studio.config.editor"));
        var dark = onEdt(editor::getBackground);
        String original = onEdt(editor::getText);
        onEdt(() -> {
            editor.getDocument().insertString(0, "# Unsaved edit\n", null);
            editor.select(2, 13);
            return null;
        });
        invokeMenu("studio.menu.appearance.light");
        await("light theme repaints the current editor", () -> !darkAppearance() && editor.getBackground().getRed() > 200);
        onEdt(() -> {
            if (editor != find("studio.config.editor") || dark.getRed() >= 90
                    || !editor.getText().equals("# Unsaved edit\n" + original)
                    || editor.getSelectionStart() != 2 || editor.getSelectionEnd() != 13) {
                throw new AssertionError("Switching appearance lost the open editor, its draft or its selection");
            }
            editor.getDocument().remove(0, "# Unsaved edit\n".length());
            editor.setCaretPosition(0);
            return null;
        });
    }

    private static void verifyAgentLauncher() throws Exception {
        var fixture = Path.of(System.getenv("DYONTOP_TERMINAL_TEST_FOLDER"));
        var project = fixture.resolve("Owner's project");
        click("studio.assistant.openCli");
        selectAgentCli("Claude Code");
        click("studio.agentLauncher.chooseDirectory");
        selectAgentLaunchFile("studio.agentLauncher.directoryPicker", project);
        click("studio.agentLauncher.open");
        var claude = agentRecord(fixture, "claude");
        String studioCli = fixture.resolve("Dy-Ontop Studio/bin/dyontop").toString();
        if (!claude.equals(List.of(project.toRealPath().toString(), "unset", "unset", "unset", "unset", "fixture-claude-key", studioCli))) {
            throw new AssertionError("The selected directory or terminal environment was not applied");
        }
        if (!Files.readString(fixture.resolve("claude-catalog")).contains("global.nav.ontology")) {
            throw new AssertionError("Studio command discovery did not work from the real Agent terminal");
        }
        verifyCliControls(studioCli, Files.readString(fixture.resolve("claude-session")));

        invokeMenu("studio.menu.openAgentCli");
        await("the last opened provider is remembered", () -> {
            var selection = (JComboBox<?>) find("studio.agentLauncher.provider");
            return selection != null && selection.getSelectedItem().toString().equals("Claude Code");
        });
        selectAgentCli("Codex");
        click("studio.agentLauncher.open");
        var codex = agentRecord(fixture, "codex");
        if (!codex.contains("model_provider=\"openai\"") || codex.contains("exec")
                || !codex.subList(1, 7).equals(List.of("unset", "unset", "unset", "fixture-openai-key", "unset", studioCli))) {
            throw new AssertionError("Codex did not open as an interactive CLI with the official provider");
        }
        if (!Path.of(codex.get(0)).startsWith(Path.of(System.getProperty("dyontop.data")).toRealPath())) {
            throw new AssertionError("A fresh workspace needs its own default directory");
        }

        click("studio.assistant.openCli");
        selectAgentCli("Antigravity (agy)");
        click("studio.agentLauncher.open");
        var agy = agentRecord(fixture, "agy");
        if (!agy.subList(1, agy.size()).equals(List.of("unset", "unset", "unset", "unset", "unset", studioCli))) {
            throw new AssertionError("Antigravity received unexpected arguments or credentials");
        }

        for (String name : List.of("Gemini CLI", "OpenCode")) {
            click("studio.assistant.openCli");
            selectAgentCli(name);
            click("studio.agentLauncher.open");
            agentRecord(fixture, name.equals("Gemini CLI") ? "gemini" : "opencode");
        }

        click("studio.assistant.openCli");
        selectAgentCli("Other local CLI");
        await("a custom CLI requires an executable", () -> !find("studio.agentLauncher.open").isEnabled());
        click("studio.agentLauncher.browse");
        selectAgentLaunchFile("studio.agentLauncher.executablePicker", fixture.resolve("CLI fixtures/local-agent"));
        click("studio.agentLauncher.open");
        agentRecord(fixture, "local-agent");
    }

    private static void verifyCliControls(String executable, String session) throws Exception {
        String catalog = studioCli(executable, session, "ui-commands");
        var token = java.util.regex.Pattern.compile("\"catalog\":\"([a-f0-9-]+)\"").matcher(catalog);
        if (!token.find() || !catalog.contains("view.studio.assistant.wiki")) {
            throw new AssertionError("The external Agent cannot discover commands on its active Studio pane: " + catalog);
        }
        String id = token.group(1);
        String result = studioCli(executable, session, "ui-invoke", "--id", "global.nav.agent", "--catalog", id);
        if (!result.contains("\"state\":\"dispatched\"")) throw new AssertionError("Navigation was not dispatched: " + result);
        await("a global command opens its normal Studio tab", () -> find("studio.agent.codexBot") != null);
        if (!studioCli(executable, session, "ui-invoke", "--id", "global.nav.assistant", "--catalog", id).contains("\"ok\":false")) {
            throw new AssertionError("The old catalog was accepted in a different tab");
        }
        click("studio.nav.assistant");
        await("Agent returns to the selected tab", () -> find("studio.assistant.openCli") != null);
    }

    private static String studioCli(String executable, String session, String... arguments) throws Exception {
        var command = new ArrayList<>(List.of(executable, "agent"));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("DYONTOP_STUDIO_UI_SESSION", session);
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        // A real Agent inherits the CLI adapter's filtered environment, not jpackage's JVM restart marker.
        builder.environment().remove("_JPACKAGE_LAUNCHER");
        var process = builder.start();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("The Studio CLI command timed out");
        }
        return new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void selectAgentCli(String name) throws Exception {
        await("Agent chooser", () -> find("studio.agentLauncher.provider") != null);
        onEdt(() -> {
            var providers = (JComboBox<?>) find("studio.agentLauncher.provider");
            for (int i = 0; i < providers.getItemCount(); i++) {
                if (providers.getItemAt(i).toString().equals(name)) {
                    providers.setSelectedIndex(i);
                    return null;
                }
            }
            throw new AssertionError("Missing CLI " + name);
        });
    }

    private static void selectAgentLaunchFile(String pickerName, Path path) throws Exception {
        await("Agent launch file chooser", () -> find(pickerName) instanceof JFileChooser);
        onEdt(() -> {
            var picker = (JFileChooser) find(pickerName);
            picker.setSelectedFile(path.toFile());
            picker.approveSelection();
            return null;
        });
    }

    private static List<String> agentRecord(Path fixture, String name) throws Exception {
        var record = fixture.resolve(name + ".record");
        await(name + " received a real terminal", () -> Files.isRegularFile(record) && find("studio.agentLauncher") == null);
        return Files.readAllLines(record);
    }

    private static void verifyOntology() throws Exception {
        await("Agent home presents a sample and entry points for your data", () -> find("studio.assistant.start.sample") != null
                && find("studio.assistant.start.project") != null && find("studio.assistant.start.import") != null);
        click("studio.assistant.start.sample");
        await("live procurement graph with labeled links", () -> text("studio.ontology.totals").equals("9 objects · 8 links in view"));
        await("initial object review finished", () -> text("studio.status").equals("Live ontology is up to date"));
        onEdt(() -> {
            ((JTextField) find("studio.ontology.search")).setText("No matching object in this sample");
            return null;
        });
        click("studio.ontology.find");
        await("empty search explains how to clear the filter", () -> text("studio.ontology.totals").startsWith("0 objects")
                && containsText(find("studio.ontology.details"), "No matching objects"));
        onEdt(() -> {
            var field = (JTextField) find("studio.ontology.search");
            ((Runnable) field.getClientProperty("JTextField.clearCallback")).run();
            return null;
        });
        await("clearing the text filter restores the graph and Actions", () -> text("studio.ontology.totals").startsWith("9 objects")
                && text("studio.status").equals("Live ontology is up to date"));
        click("studio.ontology.model");
        await("schema graph contains only the three object types", () -> graphCells().length == 3);
        click("studio.ontology.live");
        await("live graph contains only the nine current objects", () -> graphCells().length == 9);
        click("studio.ontology.zoom.in");
        onEdt(() -> verifyGraphLayout(8));
        verifyNarrowGraphFit();
        selectGraphNode("Northline Supply");
        await("an available Action comes before the blocked Action for the same object", () -> {
            var pause = find("studio.ontology.action.pauseSupplier");
            var resume = find("studio.ontology.action.resumeSupplier");
            return pause != null && resume != null && pause.isEnabled() && !resume.isEnabled()
                    && pause.getLocationOnScreen().y < resume.getLocationOnScreen().y;
        });
        var routes = onEdt(() -> verifyGraphLayout(8));
        submitGraphAction("pauseSupplier");
        await("supplier write and linked purchase approval change", () -> {
            Component receipt = find("studio.ontology.receipt");
            return containsText(receipt, "Changes on this object") && containsText(receipt, "Effect on related Actions")
                    && containsText(receipt, "Supplier status · Active → On hold")
                    && containsText(receipt, "Warehouse safety equipment · Approve purchase order · Ready to review → Blocked")
                    && containsText(receipt, "Receipt · ");
        });
        var id = onEdt(() -> text("studio.ontology.receipt.id").substring("Receipt · ".length()));
        java.util.UUID.fromString(id);
        click("studio.ontology.receipt.copy");
        await("copy the full execution ID", () -> id.equals(
                Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor)));
        invokeMenu("studio.menu.appearance.dark");
        await("updated graph canvas and retained Action receipt", () -> darkAppearance()
                && find("studio.ontology.graphControl").getBackground().getRed() < 90
                && containsText(find("studio.ontology.receipt"), "Supplier status · Active → On hold"));
        invokeMenu("studio.menu.appearance.light");
        await("light graph and current Action selection", () -> !darkAppearance()
                && find("studio.ontology.graphControl").getBackground().getRed() > 200
                && find("studio.ontology.action.resumeSupplier") instanceof AbstractButton);
        if (!routes.equals(onEdt(() -> verifyGraphLayout(8)))) {
            throw new AssertionError("Refreshing supplier status changed the layout of the same eight relationships");
        }
        assertCardText("Northline Supply", "ON HOLD");
        selectGraphNode("Warehouse safety equipment");
        await("linked order shows the published blocker before submission", () -> {
            var approve = (AbstractButton) find("studio.ontology.action.approveOrder");
            return approve != null && !approve.isEnabled()
                    && containsText(find("studio.ontology"), "The linked supplier is on hold");
        });
        selectGraphNode("Northline Supply");
        submitGraphAction("resumeSupplier");
        await("resumption restores the order's eligibility", () -> containsText(find("studio.ontology.receipt"),
                "Warehouse safety equipment · Approve purchase order · Blocked → Ready to review"));
        if (!routes.equals(onEdt(() -> verifyGraphLayout(8)))) {
            throw new AssertionError("Resuming a supplier moved the relationship labels or routes");
        }
        assertCardText("Northline Supply", "ACTIVE");
        selectGraphNode("Warehouse safety equipment");
        submitGraphAction("approveOrder");
        await("order receipt shows the actual change", () -> containsText(find("studio.ontology.receipt"),
                "Order status · Pending → Approved"));
        String orderReceipt = onEdt(() -> text("studio.ontology.receipt.id").substring("Receipt · ".length()));
        click("studio.ontology.receipt.toggle");
        await("collapsed receipt keeps the audit entry available", () -> find("studio.ontology.receipt.id") == null
                && find("studio.ontology.receipt.audit") instanceof AbstractButton);
        click("studio.ontology.receipt.audit");
        await("the graph opens the selected transaction in the audit timeline", () -> {
            var timeline = (JList<?>) find("studio.history.timeline");
            return timeline != null && timeline.getModel().getSize() >= 3 && timeline.getSelectedValue() != null
                    && timeline.getSelectedValue().toString().contains(orderReceipt)
                    && text("studio.history.detail").contains(orderReceipt);
        });

        click("studio.nav.design");
        await("form-based design opens without the source editor", () -> find("studio.design") != null
                && find("studio.config.editor") == null && listContains("studio.design.entities", "Supplier"));
        click("studio.design.add");
        await("business model naming form", () -> find("studio.design.entityName") instanceof JTextField);
        onEdt(() -> {
            ((JTextField) find("studio.design.entityName")).setText("Inspection checkpoint");
            ((JTextField) find("studio.design.entityDescription")).setText("Records a warehouse inspection");
            return null;
        });
        click("studio.design.entitySave");
        await("new business object type in the draft", () -> listContains("studio.design.entities", "Inspection checkpoint"));
        click("studio.design.preview");
        click("studio.ontology.model");
        await("the visually authored type appears in the OWL graph", () -> graphPoint("Inspection checkpoint") != null);
        click("studio.nav.design");
        click("studio.design.save");
        await("workspace export chooser", () -> workspaceChooser() != null);
        Path exported = Path.of(System.getProperty("dyontop.data")).getParent().resolve("Visual ontology draft.zip");
        SwingUtilities.invokeLater(() -> {
            var chooser = workspaceChooser();
            chooser.setSelectedFile(exported.toFile());
            chooser.approveSelection();
        });
        await("visual draft saved", () -> Files.isRegularFile(exported) && find("studio.design.save").isEnabled());
        try (var archive = new java.util.zip.ZipFile(exported.toFile())) {
            try (var ontology = archive.getInputStream(archive.getEntry("orders.ttl"))) {
                if (!new String(ontology.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains("Inspection checkpoint")) {
                    throw new AssertionError("The exported OWL omitted the visually authored object type");
                }
            }
        }
    }

    private static javax.swing.JFileChooser workspaceChooser() {
        for (var window : Window.getWindows()) {
            var chooser = workspaceChooser(window);
            if (chooser != null) return chooser;
        }
        return null;
    }

    private static javax.swing.JFileChooser workspaceChooser(Component component) {
        if (!component.isShowing()) return null;
        if (component instanceof javax.swing.JFileChooser) return (javax.swing.JFileChooser) component;
        if (component instanceof Container) {
            for (var child : ((Container) component).getComponents()) {
                var chooser = workspaceChooser(child);
                if (chooser != null) return chooser;
            }
        }
        return null;
    }

    private static void submitGraphAction(String apiName) throws Exception {
        click("studio.ontology.action." + apiName);
        click("studio.business.action.submit");
        click("studio.business.action.confirm");
    }

    private static boolean listContains(String name, String value) {
        var items = (JList<?>) find(name);
        if (items == null) return false;
        for (int i = 0; i < items.getModel().getSize(); i++) {
            if (items.getModel().getElementAt(i).toString().contains(value)) return true;
        }
        return false;
    }

    private static void selectGraphNode(String label) throws Exception {
        await("visible ontology node " + label, () -> graphPoint(label) != null);
        clickAt(onEdt(() -> graphPoint(label)));
    }

    private static Point graphPoint(String text) throws Exception {
        var canvas = find("studio.ontology.canvas");
        if (canvas == null) return null;
        // Use real mouse input without loading Swing graph classes into the test agent's class path.
        var graph = canvas.getClass().getMethod("getGraph").invoke(canvas);
        var view = graph.getClass().getMethod("getView").invoke(graph);
        for (Object cell : graphCells()) {
            Object caption = cell.getClass().getMethod("getValue").invoke(cell);
            if (!caption.toString().contains(text)) continue;
            var state = graphState(view, cell);
            if (state == null) continue;
            var rectangle = graphRectangle(state);
            var control = find("studio.ontology.graphControl");
            var origin = control.getLocationOnScreen();
            return new Point(origin.x + rectangle.x + rectangle.width / 2, origin.y + rectangle.y + rectangle.height / 2);
        }
        return null;
    }

    private static Object[] graphCells() throws ReflectiveOperationException {
        var canvas = find("studio.ontology.canvas");
        if (canvas == null) return new Object[0];
        var graph = canvas.getClass().getMethod("getGraph").invoke(canvas);
        var parent = graph.getClass().getMethod("getDefaultParent").invoke(graph);
        return (Object[]) graph.getClass().getMethod("getChildVertices", Object.class).invoke(graph, parent);
    }

    private static Object graphState(Object view, Object cell) throws ReflectiveOperationException {
        return view.getClass().getMethod("getState", Object.class).invoke(view, cell);
    }

    private static Rectangle graphRectangle(Object state) throws ReflectiveOperationException {
        var type = state.getClass();
        return new Rectangle(((Number) type.getMethod("getX").invoke(state)).intValue(),
                ((Number) type.getMethod("getY").invoke(state)).intValue(),
                ((Number) type.getMethod("getWidth").invoke(state)).intValue(),
                ((Number) type.getMethod("getHeight").invoke(state)).intValue());
    }

    private static void verifyNarrowGraphFit() throws Exception {
        int previous = onEdt(() -> {
            var split = (JSplitPane) find("studio.ontology.canvas").getParent();
            int divider = split.getDividerLocation();
            split.setDividerLocation(290);
            return divider;
        });
        click("studio.ontology.zoom.fit");
        onEdt(() -> {
            var canvas = (JScrollPane) find("studio.ontology.canvas");
            var graph = canvas.getClass().getMethod("getGraph").invoke(canvas);
            var bounds = graphRectangle(graph.getClass().getMethod("getGraphBounds").invoke(graph));
            if (!canvas.getViewport().getViewRect().contains(bounds)) {
                throw new AssertionError("Fit clipped the graph in a narrow pane: " + bounds);
            }
            verifyGraphLayout(8);
            ((JSplitPane) canvas.getParent()).setDividerLocation(previous);
            return null;
        });
        click("studio.ontology.zoom.fit");
    }

    private static List<List<Object>> verifyGraphLayout(int expectedEdges) throws Exception {
        var canvas = find("studio.ontology.canvas");
        var graph = canvas.getClass().getMethod("getGraph").invoke(canvas);
        var view = graph.getClass().getMethod("getView").invoke(graph);
        var parent = graph.getClass().getMethod("getDefaultParent").invoke(graph);
        var cards = new ArrayList<Rectangle>();
        for (Object cell : graphCells()) {
            var bounds = graphRectangle(graphState(view, cell));
            var previousRows = new ArrayList<Rectangle>();
            var rows = new ArrayList<String>();
            int rowCount = (int) cell.getClass().getMethod("getChildCount").invoke(cell);
            for (int i = 0; i < rowCount; i++) {
                var row = cell.getClass().getMethod("getChildAt", int.class).invoke(cell, i);
                var state = graphState(view, row);
                var rowBounds = graphRectangle(state);
                var textBounds = graphRectangle(state.getClass().getMethod("getLabelBounds").invoke(state));
                if (!bounds.contains(textBounds) || previousRows.stream().anyMatch(rowBounds::intersects)) {
                    throw new AssertionError("Card text extends beyond its space: " + caption(cell));
                }
                previousRows.add(rowBounds);
                rows.add(caption(row));
            }
            String title = caption(cell);
            if (List.of("Harbor Distribution Center", "Warehouse safety equipment", "Barcode scanner replacement").contains(title)
                    && !String.join(" ", rows).contains(title)) {
                throw new AssertionError("The example title should be readable on the card: " + title);
            }
            cards.add(bounds);
        }
        var edges = (Object[]) graph.getClass().getMethod("getChildEdges", Object.class).invoke(graph, parent);
        if (edges.length != expectedEdges) throw new AssertionError("Wrong number of routed links: " + edges.length);
        var labels = new ArrayList<Rectangle>();
        var routes = new ArrayList<List<Object>>();
        for (Object edge : edges) {
            var label = edge.getClass().getMethod("getChildAt", int.class).invoke(edge, 0);
            var bounds = graphRectangle(graphState(view, label));
            if (cards.stream().anyMatch(bounds::intersects) || labels.stream().anyMatch(bounds::intersects)) {
                throw new AssertionError("Relationship label overlaps the graph: " + caption(label) + " at " + bounds);
            }
            labels.add(bounds);
            var state = graphState(view, edge);
            var points = (List<?>) state.getClass().getMethod("getAbsolutePoints").invoke(state);
            var route = new ArrayList<>(List.of(edge, bounds));
            for (Object point : points) route.add(point.getClass().getMethod("getPoint").invoke(point));
            routes.add(route);
        }
        return routes;
    }

    private static String caption(Object cell) throws ReflectiveOperationException {
        return cell.getClass().getMethod("getValue").invoke(cell).toString();
    }

    private static void assertCardText(String title, String text) throws Exception {
        if (onEdt(() -> {
            for (Object cell : graphCells()) {
                if (!caption(cell).equals(title)) continue;
                int count = (int) cell.getClass().getMethod("getChildCount").invoke(cell);
                for (int i = 0; i < count; i++) {
                    var row = cell.getClass().getMethod("getChildAt", int.class).invoke(cell, i);
                    if (text.equals(caption(row))) return true;
                }
            }
            return false;
        })) return;
        throw new AssertionError(title + " did not display " + text + " on the card");
    }

    private static void verifySavedBusinessSkill() throws Exception {
        String queue = "studio.business.queue";
        await("booking to design the business skill", () -> row(queue, "Panel rehearsal") >= 0);
        onEdt(() -> {
            ((JTable) find(queue)).changeSelection(row(queue, "Panel rehearsal"), 0, false, false);
            return null;
        });
        click("studio.business.openAction");
        await("booking form opened", () -> find("studio.business.action.field.duration") instanceof JTextComponent);
        onEdt(() -> { ((JTextComponent) find("studio.business.action.field.duration")).setText("7319"); return null; });
        click("studio.business.action.saveSkill");
        persistSkillDialog("Confirm booking", "Booking review playbook", "Rehearsal Playbooks");
        await("original form input stays in the current session", () -> text("studio.business.action.field.duration").equals("7319"));
        click("studio.business.action.cancel");
    }

    private static void persistSkillDialog(String suggested, String title, String project) throws Exception {
        await("skill title suggested from the Action", () -> text("studio.skills.title").equals(suggested));
        onEdt(() -> { ((JTextComponent) find("studio.skills.title")).setText(title); return null; });
        click("studio.skills.save.confirm");
        await("folder prompt to save the business skill in a project", () -> find("studio.assistant.projectFolder") instanceof JFileChooser);
        onEdt(() -> { ((JTextComponent) find("studio.assistant.projectName")).setText(project); return null; });
        selectAgentLaunchFile("studio.assistant.projectFolder", Path.of(System.getProperty("dyontop.data")).getParent());
        await("business skill saved", () -> text("studio.status").contains(title));
    }

    private static void verifyReusedBusinessSkill() throws Exception {
        invokeMenu("studio.menu.businessSkills");
        await("saved skill visible after restart", () -> selectedChoice("studio.skills.list", "Booking review playbook"));
        click("studio.skills.use");
        await("session credential prompt", () -> find("studio.project.databasePassword") instanceof JTextComponent);
        onEdt(() -> {
            ((JTextComponent) find("studio.project.databasePassword")).setText(System.getenv("STUDIO_TEST_REHEARSAL_PASSWORD"));
            return null;
        });
        click("studio.project.connect");
        chooseSkillObject("Closed rehearsal");
        await("the current rule blocks the cancelled object before the form", () ->
                text("studio.assistant.reply").contains("Action precondition failed: requested")
                        && find("studio.business.action.form") == null);
        invokeMenu("studio.menu.businessSkills");
        click("studio.skills.use");
        chooseSkillObject("Panel rehearsal");
        String duration = "studio.business.action.field.duration";
        await("a current form without the old request value", () -> find(duration) instanceof JTextComponent && text(duration).isEmpty());
        onEdt(() -> { ((JTextComponent) find(duration)).setText("45"); return null; });
        click("studio.business.action.submit");
        click("studio.business.action.confirm");
        await("the reused skill returns a real receipt", () -> find("studio.assistant.receipt.details") instanceof AbstractButton);
        click("studio.assistant.receipt.details");
        await("the matching committed transaction is audited", () -> text("studio.history.detail").contains("confirmBooking")
                && text("studio.history.detail").contains("studio-smoke"));
    }

    private static void chooseSkillObject(String name) throws Exception {
        String picker = "studio.assistant.object";
        await("current object picker", () -> hasChoice(picker, name, true));
        click(picker + ".confirm");
    }

    private static void verifyBooking() throws Exception {
        String queue = "studio.business.queue";
        await("eligible booking in the configured worklist", () -> row(queue, "Panel rehearsal") >= 0);
        await("workspace name in its tab", () -> group("Rehearsal scheduling", "Work queue") != null);
        await("resizable booking details", () -> find("studio.business.split") instanceof JSplitPane);
        click("studio.business.setup");
        click("studio.setup.discover");
        await("Booking class discovered from the mapped data", () -> selectedChoice("studio.setup.class", "Room booking"));
        click("studio.setup.catalog");
        await("booking Action discovered from the deployed service", () -> selectedChoice("studio.setup.action", "confirmBooking"));
        click("studio.setup.browse");
        await("PostgreSQL booking table discovered", () -> hasChoice("studio.setup.table", "app.bookings", false));
        onEdt(() -> {
            if (!hasChoice("studio.setup.table", "app.bookings", true)) {
                throw new AssertionError("The PostgreSQL booking table was unavailable");
            }
            return null;
        });
        click("studio.setup.generate");
        await("friendly object name in the table mapping form", () -> !text("studio.setup.import.name").isBlank()
                && find("studio.setup.import.classIri") == null);
        click("studio.setup.import.advanced");
        await("published class and IRI pattern prefilled from the Action", () ->
                text("studio.setup.import.classIri").equals("https://example.org/bookings/Booking")
                        && text("studio.setup.import.template").equals("https://example.org/bookings/instance/{tenant}/{key}"));
        click("studio.setup.import.confirm");
        await("Booking class discovered in the generated ontology", () ->
                selectedChoice("studio.setup.class", "https://example.org/bookings/Booking")
                        && !selectedChoice("studio.setup.class", "Room booking"));
        click("studio.setup.generateGraph");
        await("table selection for the business graph", () -> listContains("studio.setup.graph.tables", "app.rooms"));
        onEdt(() -> {
            var list = (JList<?>) find("studio.setup.graph.tables");
            for (int i = 0; i < list.getModel().getSize(); i++) {
                if (list.getModel().getElementAt(i).toString().equals("app.rooms")) list.addSelectionInterval(i, i);
            }
            return null;
        });
        click("studio.setup.graph.confirm");
        await("declared foreign key generates an ontology relationship", () ->
                text("studio.setup.source").contains("2 object types · 1 foreign-key relationships")
                        && selectedChoice("studio.setup.class", "https://example.org/bookings/Booking"));
        click("studio.setup.save");
        await("configured worklist reopened", () -> find(queue) instanceof JTable && find(queue).isEnabled()
                && row(queue, "Panel rehearsal") >= 0);
        onEdt(() -> {
            if (row(queue, "Closed rehearsal") >= 0) {
                throw new AssertionError("The available worklist included a cancelled booking");
            }
            var bookings = (JTable) find(queue);
            bookings.changeSelection(row(queue, "Panel rehearsal"), 0, false, false);
            return null;
        });
        await("booking properties loaded from the mapped table", () ->
                containsText(find("studio.business.detail"), "REQUESTED"));
        click("studio.business.openAction");
        String duration = "studio.business.action.field.duration";
        await("published duration input", () -> find(duration) instanceof JTextComponent);
        onEdt(() -> {
            ((JTextComponent) find(duration)).setText("5");
            return null;
        });
        click("studio.business.action.submit");
        await("server rejects a duration below the published minimum", () ->
                text("studio.business.action.feedback").contains("did not meet the action requirements")
                        && find("studio.business.action.confirm") == null);
        onEdt(() -> {
            ((JTextComponent) find(duration)).setText("45");
            return null;
        });
        click("studio.business.action.submit");
        click("studio.business.action.confirm");
        await("confirmed booking receipt", () -> text("studio.business.receipt").matches(
                "Action completed for Panel rehearsal\\. Receipt [0-9a-fA-F-]{36}"));
        String receipt = onEdt(() -> text("studio.business.receipt")).split("Receipt ", 2)[1];
        await("confirmed booking removed from available work", () -> row(queue, "Panel rehearsal") < 0);
        onEdt(() -> {
            ((JComboBox<?>) find("studio.business.filter")).setSelectedIndex(1);
            return null;
        });
        await("all objects shows both blocked bookings", () -> row(queue, "Panel rehearsal", "Requirements not met") >= 0
                && row(queue, "Closed rehearsal", "Requirements not met") >= 0);
        onEdt(() -> {
            ((JTable) find(queue)).changeSelection(row(queue, "Panel rehearsal"), 0, false, false);
            return null;
        });
        await("committed booking status and duration", () -> {
            Component detail = find("studio.business.detail");
            return containsText(detail, "CONFIRMED") && containsText(detail, "45");
        });
        click("studio.nav.ontology");
        await("generated graph joins both PostgreSQL tables", () -> graphPoint("Studio A") != null
                && graphPoint("Panel rehearsal") != null && text("studio.ontology.totals").contains("2 links in view"));
        await("generated graph Action inspection finished", () -> find("studio.ontology.connect").isEnabled());
        click("studio.nav.history");
        click("studio.history.audit");
        await("the authorized native audit shows the real booking transaction", () -> {
            String record = text("studio.history.detail");
            return record.contains("studio-smoke") && record.contains("confirmBooking") && record.contains(receipt)
                    && record.contains("Object version before  ·  0") && record.contains("Object version after  ·  1");
        });
        onEdt(() -> {
            ((JTextField) find("studio.history.executionId")).setText(receipt);
            return null;
        });
        click("studio.history.find");
        await("the native execution ID lookup resolves the same authorized receipt", () -> text("studio.history.detail").contains(receipt)
                && text("studio.status").equals("History is up to date."));
    }

    private static void verifyCodexBot() throws Exception {
        await("existing PostgreSQL work queue", () -> row("studio.business.queue", "Panel rehearsal") >= 0);
        invokeMenu("studio.menu.captureForAgent");
        await("a real business screenshot is attached before sending", () -> {
            var image = (JLabel) find("studio.assistant.image.preview");
            return image != null && image.getIcon() != null && image.getIcon().getIconWidth() > 20;
        });
        click("studio.assistant.wiki");
        click("studio.wiki.createProject");
        await("project directory chooser", () -> find("studio.assistant.projectFolder") instanceof JFileChooser);
        onEdt(() -> {
            ((JTextField) find("studio.assistant.projectName")).setText("Rehearsal Wiki");
            return null;
        });
        selectAgentLaunchFile("studio.assistant.projectFolder", Path.of(System.getProperty("java.io.tmpdir")));
        await("project Wiki opens", () -> find("studio.wiki.markdown") != null);
        editWiki("Booking policy", "Check [[Room policy|Rules for the room]].");
        click("studio.wiki.link");
        await("follow an unresolved link to a new note", () -> text("studio.wiki.title").equals("Room policy"));
        editWiki("Room policy", "Room services open at eight.");
        await("the reverse link is displayed", () -> {
            var link = (AbstractButton) find("studio.wiki.link");
            return link != null && "Booking policy".equals(link.getText());
        });
        click("studio.wiki.mention");
        await("the note link is added to chat", () -> text("studio.assistant.goal").contains("[[Room policy]]"));
        click("studio.nav.agent");
        click("studio.agent.codexBot");
        await("Codex installation and sign-in are recognized automatically", () -> text("studio.assistant.codexStatus")
                .equals("Codex CLI 0.170.0 is ready"));
        onEdt(() -> {
            ((JTextComponent) find("studio.assistant.goal")).setText("Can Panel rehearsal be confirmed for 45 minutes? [[Room policy]]");
            return null;
        });
        click("studio.assistant.send");
        await("Bot returns a decision after actual PostgreSQL tools", () -> text("studio.assistant.reply")
                .contains("Panel rehearsal passed its current booking rules."));
        if (!onEdt(() -> text("studio.assistant.reply").startsWith("Needs your decision"))) {
            throw new AssertionError("The preflight was not presented as a decision for the user");
        }
        await("image upload is cleared and the Agent command awaits review", () ->
                find("studio.assistant.image.preview") == null && find("studio.ui.review") != null && find("studio.wiki") == null);
        click("studio.ui.review");
        click("studio.ui.accept");
        await("an accepted MCP request invokes the current tab button", () -> find("studio.wiki") != null);
        click("studio.wiki.close");
        await("Wiki closes", () -> find("studio.wiki") == null);
        click("studio.assistant.next.review");
        await("the Bot hands off to the existing Action form", () -> containsText(find("studio.business.action.form"), "Panel rehearsal"));
        click("studio.business.action.cancel");
        await("the operator can decline the review", () -> find("studio.business.action.form") == null);
    }

    private static void editWiki(String title, String markdown) throws Exception {
        onEdt(() -> {
            ((JTextField) find("studio.wiki.title")).setText(title);
            ((JTextComponent) find("studio.wiki.markdown")).setText(markdown);
            return null;
        });
        click("studio.wiki.save");
        await("saved note " + title, () -> {
            var editor = (JTextField) find("studio.wiki.title");
            return editor != null && !editor.isEditable() && editor.getText().equals(title);
        });
    }

    private static void verifyAssistant() throws Exception {
        await("existing PostgreSQL work queue", () -> row("studio.business.queue", "Panel rehearsal") >= 0);
        invokeMenu("studio.menu.aiGraph");
        await("AI table selection", () -> find("studio.setup.ai.tables") instanceof JList);
        onEdt(() -> {
            var choices = (JList<?>) find("studio.setup.ai.tables");
            var selected = new ArrayList<Integer>();
            for (int i = 0; i < choices.getModel().getSize(); i++) {
                if (List.of("app.bookings", "app.rooms").contains(choices.getModel().getElementAt(i).toString())) selected.add(i);
            }
            choices.setSelectedIndices(selected.stream().mapToInt(Integer::intValue).toArray());
            return null;
        });
        click("studio.setup.ai.confirm");
        await("assistant CLI selection", () -> find("studio.ai.provider") instanceof JComboBox);
        onEdt(() -> {
            var providers = (JComboBox<?>) find("studio.ai.provider");
            for (int i = 0; i < providers.getItemCount(); i++) {
                if ("JSON stdio".equals(providers.getItemAt(i).toString())) providers.setSelectedIndex(i);
            }
            ((JTextComponent) find("studio.ai.executable")).setText(System.getenv("STUDIO_TEST_AI_CLI"));
            ((JTextComponent) find("studio.ai.request")).setText("unknown ontology term");
            return null;
        });
        click("studio.ai.generate");
        await("invalid VKG suggestion rejected", () -> text("studio.ai.status").startsWith("Studio could not validate")
                && !find("studio.ai.apply").isEnabled());
        assistantRequest("Name the scheduling vocabulary for operators.");
        click("studio.ai.apply");
        await("read-only graph of live joined rows", () -> graphPoint("Panel rehearsal") != null
                && graphPoint("Studio A") != null && text("studio.ontology.totals").contains("2 links in view")
                && group("AI scheduling graph", "Business ontology") != null);
        invokeMenu("studio.menu.aiAction");
        await("select the generated object type and PostgreSQL table", () -> find("studio.design.ai.object") instanceof JComboBox);
        onEdt(() -> {
            var classes = (JComboBox<?>) find("studio.design.ai.object");
            var tables = (JComboBox<?>) find("studio.design.ai.table");
            if (!"Rehearsal booking".equals(classes.getSelectedItem().toString())
                    || !"app.bookings".equals(tables.getSelectedItem().toString())) {
                throw new AssertionError("AI Action did not infer the generated workspace's primary object and table");
            }
            return null;
        });
        click("studio.design.ai.continue");
        await("Action prompt editor", () -> find("studio.ai.request") instanceof JTextComponent);
        onEdt(() -> {
            ((JTextComponent) find("studio.ai.request")).setText("mismatch the selected field");
            return null;
        });
        click("studio.ai.generate");
        await("mismatched Action mapping rejected", () -> text("studio.ai.status").contains("fields do not match")
                && !find("studio.ai.apply").isEnabled());
        assistantRequest("Let booking_editor confirm a rehearsal from REQUESTED to CONFIRMED.");
        await("readable Action review with the chosen role and transition", () ->
                text("studio.ai.summary").contains("REQUESTED  →  CONFIRMED")
                        && text("studio.ai.summary").contains("booking_editor"));
        click("studio.ai.saveSkill");
        persistSkillDialog("Confirm rehearsal", "Draft rehearsal skill", "Draft Playbooks");
        click("studio.ai.apply");
        await("Action staged for export", () -> text("studio.status").contains("Action draft"));
        invokeMenu("studio.menu.export");
        await("generated workspace export chooser", () -> workspaceChooser() != null);
        Path exported = Path.of(System.getProperty("dyontop.data")).getParent().resolve("AI review.zip");
        SwingUtilities.invokeLater(() -> {
            var chooser = workspaceChooser();
            chooser.setSelectedFile(exported.toFile());
            chooser.approveSelection();
        });
        await("generated workspace export", () -> Files.isRegularFile(exported)
                && text("studio.status").startsWith("Saved"));
    }

    private static void assistantRequest(String goal) throws Exception {
        await("assistant prompt editor", () -> find("studio.ai.request") instanceof JTextComponent);
        onEdt(() -> {
            ((JTextComponent) find("studio.ai.request")).setText(goal);
            return null;
        });
        click("studio.ai.generate");
        await("validated assistant proposal", () -> find("studio.ai.apply") != null && find("studio.ai.apply").isEnabled());
    }

    private static final String REHEARSALS = "Rehearsal scheduling";
    private static final String EQUIPMENT = "Equipment desk";
    private static final String QUEUE = "Work queue";
    private static final String CONFIGURATION = "Source and diagnostics";

    private static void verifyWorkspaces() throws Exception {
        await("two workspace tabs in the same group", () -> group(REHEARSALS, QUEUE) != null
                && group(REHEARSALS, QUEUE) == group(EQUIPMENT, QUEUE));
        connectWorkspace(EQUIPMENT, false, true);
        await("equipment rows from its PostgreSQL database", () -> row(table(EQUIPMENT), "Camera kit") >= 0);
        drag(EQUIPMENT, QUEUE, EQUIPMENT, QUEUE, "right");
        await("side-by-side workspaces from different JDBC databases", () -> group(REHEARSALS, QUEUE) != group(EQUIPMENT, QUEUE)
                && row(table(REHEARSALS), "Panel rehearsal") >= 0 && row(table(EQUIPMENT), "Camera kit") >= 0);
        selectTab(REHEARSALS, QUEUE);
        openSource();
        await("same-workspace configuration tab", () -> group(REHEARSALS, CONFIGURATION) != null
                && group(REHEARSALS, CONFIGURATION) == group(REHEARSALS, QUEUE));
        drag(REHEARSALS, CONFIGURATION, REHEARSALS, QUEUE, "before-tab");
        await("reordered configuration tab", () -> group(REHEARSALS, QUEUE).getTitleAt(0).contains(CONFIGURATION));
        drag(REHEARSALS, CONFIGURATION, REHEARSALS, QUEUE, "down");
        await("nested vertical split with both work queues visible", () -> find("studio.dock.split.horizontal") != null
                && find("studio.dock.split.vertical") != null && find("studio.config.editor") != null
                && row(table(REHEARSALS), "Panel rehearsal") >= 0 && row(table(EQUIPMENT), "Camera kit") >= 0);
        submit(REHEARSALS, "Panel rehearsal", "45");
        await("first approval did not modify the second database", () -> row(table(EQUIPMENT), "Camera kit") >= 0);
        submit(EQUIPMENT, "Camera kit", "30");
        var horizontal = onEdt(() -> (JSplitPane) find("studio.dock.split.horizontal"));
        var vertical = onEdt(() -> (JSplitPane) find("studio.dock.split.vertical"));
        int horizontalLocation = onEdt(horizontal::getDividerLocation);
        int verticalLocation = onEdt(vertical::getDividerLocation);
        invokeMenu("studio.menu.appearance.dark");
        await("dark theme retains the nested split", () -> darkAppearance()
                && find("studio.dock.split.horizontal") == horizontal && find("studio.dock.split.vertical") == vertical
                && horizontal.getDividerLocation() == horizontalLocation && vertical.getDividerLocation() == verticalLocation);
        click("studio.sidebar.toggle");
        await("sidebar hidden without closing the workspaces", () -> find("studio.sidebar") == null
                && group(REHEARSALS, QUEUE) != null && group(EQUIPMENT, QUEUE) != null);
    }

    private static void verifyRestoredWorkspaces() throws Exception {
        await("restored two workspaces and three groups after native restart", () -> group(REHEARSALS, QUEUE) != null
                && group(EQUIPMENT, QUEUE) != null && group(REHEARSALS, CONFIGURATION) != null
                && find("studio.dock.split.horizontal") != null && find("studio.dock.split.vertical") != null);
        onEdt(() -> {
            if (!darkAppearance() || find("studio.sidebar") != null) {
                throw new AssertionError("The saved theme or sidebar visibility was not restored");
            }
            return null;
        });
        click("studio.sidebar.toggle");
        await("sidebar can be restored after launch", () -> find("studio.sidebar") != null);
        connectWorkspace(REHEARSALS, true, false);
        await("first workspace reconnected", () -> enabledIn(REHEARSALS, "studio.business.filter"));
        connectWorkspace(EQUIPMENT, true, true);
        await("second workspace reconnected", () -> enabledIn(EQUIPMENT, "studio.business.filter"));
        onEdt(() -> {
            ((JComboBox<?>) inQueue(REHEARSALS, "studio.business.filter")).setSelectedIndex(1);
            ((JComboBox<?>) inQueue(EQUIPMENT, "studio.business.filter")).setSelectedIndex(1);
            return null;
        });
        await("isolated committed objects visible after reconnecting", () ->
                row(table(REHEARSALS), "Panel rehearsal", "Requirements not met") >= 0
                        && row(table(EQUIPMENT), "Camera kit", "Requirements not met") >= 0
                        && row(table(REHEARSALS), "Camera kit") < 0 && row(table(EQUIPMENT), "Panel rehearsal") < 0);
    }

    private static boolean enabledIn(String workspace, String name) {
        var component = inQueue(workspace, name);
        return component != null && component.isEnabled();
    }

    private static void connectWorkspace(String workspace, boolean password, boolean token) throws Exception {
        selectTab(workspace, QUEUE);
        await("reconnect button for " + workspace, () -> inQueue(workspace, "studio.business.start") instanceof AbstractButton);
        SwingUtilities.invokeLater(() -> ((AbstractButton) inQueue(workspace, "studio.business.start")).doClick(0));
        await("workspace-specific credentials", () -> find("studio.project.connect") != null);
        onEdt(() -> {
            if (password) ((JTextComponent) find("studio.project.databasePassword")).setText(System.getenv(
                    EQUIPMENT.equals(workspace) ? "STUDIO_TEST_EQUIPMENT_PASSWORD" : "STUDIO_TEST_REHEARSAL_PASSWORD"));
            if (token) ((JTextComponent) find("studio.project.actionToken")).setText(System.getenv("STUDIO_TEST_EQUIPMENT_TOKEN"));
            return null;
        });
        click("studio.project.connect");
    }

    private static void submit(String workspace, String object, String minutes) throws Exception {
        selectTab(workspace, QUEUE);
        await("work queue ready for " + object, () -> enabledIn(workspace, "studio.business.queue")
                && row(table(workspace), object) >= 0);
        onEdt(() -> {
            var queue = table(workspace);
            queue.changeSelection(row(queue, object), 0, false, false);
            return null;
        });
        await("action enabled for " + object, () -> enabledIn(workspace, "studio.business.openAction"));
        SwingUtilities.invokeLater(() -> ((AbstractButton) inQueue(workspace, "studio.business.openAction")).doClick(0));
        await("duration input for " + object, () -> find("studio.business.action.field.duration") instanceof JTextComponent);
        if (!onEdt(() -> containsText(find("studio.business.action.form"), object))) {
            throw new AssertionError("The Action form lost the configured object title for " + object);
        }
        onEdt(() -> {
            ((JTextComponent) find("studio.business.action.field.duration")).setText(minutes);
            return null;
        });
        click("studio.business.action.submit");
        click("studio.business.action.confirm");
        await("receipt for " + object, () -> ((JTextComponent) inQueue(workspace, "studio.business.receipt"))
                .getText().startsWith("Action completed for " + object));
        await("finished object removed from " + workspace, () -> enabledIn(workspace, "studio.business.queue")
                && row(table(workspace), object) < 0);
    }

    private static void selectTab(String workspace, String view) throws Exception {
        clickAt(onEdt(() -> tabPoint(workspace, view)));
    }

    private static Point tabPoint(String workspace, String view) {
        var group = group(workspace, view);
        int index = tabIndex(group, workspace, view);
        var tab = (Container) group.getTabComponentAt(index);
        var label = tab.getComponent(0);
        var point = label.getLocationOnScreen();
        return new Point(point.x + label.getWidth() / 2, point.y + label.getHeight() / 2);
    }

    private static void clickAt(Point point) throws Exception {
        var robot = new Robot();
        robot.mouseMove(point.x, point.y);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        robot.waitForIdle();
    }

    private static void drag(String fromWorkspace, String fromView, String toWorkspace, String toView, String direction) throws Exception {
        Point source = onEdt(() -> tabPoint(fromWorkspace, fromView));
        Point target = onEdt(() -> {
            var group = group(toWorkspace, toView);
            if ("before-tab".equals(direction)) {
                var tab = group.getTabComponentAt(tabIndex(group, toWorkspace, toView));
                var point = tab.getLocationOnScreen();
                return new Point(point.x + 5, point.y + tab.getHeight() / 2);
            }
            var view = group.getSelectedComponent();
            var top = view.getLocationOnScreen();
            if ("right".equals(direction)) return new Point(top.x + view.getWidth() - 13, top.y + view.getHeight() / 2);
            return new Point(top.x + view.getWidth() / 2, top.y + view.getHeight() - 13);
        });
        var robot = new Robot();
        robot.mouseMove(source.x, source.y);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        for (int step = 1; step <= 20; step++) {
            robot.mouseMove(source.x + (target.x - source.x) * step / 20, source.y + (target.y - source.y) * step / 20);
            robot.delay(17);
        }
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        robot.waitForIdle();
    }

    private static JTabbedPane group(String workspace, String view) {
        return group(find("studio.dock"), workspace, view);
    }

    private static JTabbedPane group(Component component, String workspace, String view) {
        if (component instanceof JTabbedPane && "studio.dock.group".equals(component.getName())) {
            var tabs = (JTabbedPane) component;
            if (tabIndex(tabs, workspace, view) >= 0) return tabs;
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                var result = group(child, workspace, view);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static int tabIndex(JTabbedPane pane, String workspace, String view) {
        for (int index = 0; index < pane.getTabCount(); index++) {
            if ((view + " · " + workspace).equals(pane.getTitleAt(index))) return index;
        }
        return -1;
    }

    private static Component inQueue(String workspace, String name) {
        var pane = group(workspace, QUEUE);
        return pane == null ? null : find(pane.getComponentAt(tabIndex(pane, workspace, QUEUE)), name);
    }

    private static JTable table(String workspace) { return (JTable) inQueue(workspace, "studio.business.queue"); }

    private static boolean hasChoice(String name, String value, boolean select) {
        var choices = (JComboBox<?>) find(name);
        if (choices == null) return false;
        for (int index = 0; index < choices.getItemCount(); index++) {
            if (!value.equals(String.valueOf(choices.getItemAt(index)))) continue;
            if (select) choices.setSelectedIndex(index);
            return true;
        }
        return false;
    }

    private static boolean selectedChoice(String name, String value) {
        var choices = (JComboBox<?>) find(name);
        return choices != null && String.valueOf(choices.getSelectedItem()).contains(value);
    }

    private static boolean containsText(Component component, String value) {
        if (component instanceof JLabel && ((JLabel) component).getText().contains(value)) return true;
        if (component instanceof JTextComponent && ((JTextComponent) component).getText().contains(value)) return true;
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                if (containsText(child, value)) return true;
            }
        }
        return false;
    }

    private static void verifyDrivers() throws Exception {
        click("studio.config.drivers");
        await("driver catalog", () -> find("studio.drivers.catalog") instanceof JComboBox);
        onEdt(() -> {
            var catalog = (JComboBox<?>) find("studio.drivers.catalog");
            for (int i = 0; i < catalog.getItemCount(); i++) {
                if (String.valueOf(catalog.getItemAt(i)).startsWith("H2")) {
                    catalog.setSelectedIndex(i);
                    return null;
                }
            }
            throw new AssertionError("The H2 driver is missing from the catalog");
        });
        click("studio.drivers.install");
        await("H2 driver installed", () -> {
            var catalog = (JComboBox<?>) find("studio.drivers.catalog");
            return catalog != null && catalog.isEnabled()
                    && "H2  ·  Installed".equals(String.valueOf(catalog.getSelectedItem()));
        });
        click("studio.drivers.close");
        await("driver dialog closed", () -> find("studio.drivers") == null);
    }

    private static boolean hasReceipt(String name, String prefix) {
        String value = text(name);
        return value.startsWith(prefix) && !value.substring(prefix.length()).isBlank();
    }

    private static boolean automationSucceeded() {
        String[] lines = text("studio.automation.receipt").split("\\R");
        return lines.length == 5 && lines[0].contains("Order #1001 was created and approved automatically.")
                && lines[1].equals("Creation receipt") && !lines[2].isBlank()
                && lines[3].equals("Approval receipt") && !lines[4].isBlank() && !lines[4].equals(lines[2]);
    }

    private static int row(String tableName, String... values) {
        return row((JTable) find(tableName), values);
    }

    private static int row(JTable table, String... values) {
        if (table == null) return -1;
        for (int row = 0; row < table.getRowCount(); row++) {
            boolean matches = true;
            for (String value : values) {
                boolean found = false;
                for (int col = 0; col < table.getColumnCount(); col++) {
                    found |= value.equals(String.valueOf(table.getValueAt(row, col)));
                }
                matches &= found;
            }
            if (matches) return row;
        }
        return -1;
    }

    private static String text(String name) {
        Component component = find(name);
        if (component instanceof JTextComponent) return ((JTextComponent) component).getText();
        if (component instanceof JLabel) return ((JLabel) component).getText();
        return "";
    }

    private static void click(String name) throws Exception {
        await(name + " enabled", () -> {
            var button = (AbstractButton) find(name);
            return button != null && button.isEnabled();
        });
        // A button may open a modal dialog. Post the event so the test can drive that dialog too.
        SwingUtilities.invokeLater(() -> ((AbstractButton) find(name)).doClick(0));
    }

    private static Component find(String name) {
        for (Window window : Window.getWindows()) {
            Component found = find(window, name);
            if (found != null) return found;
        }
        return null;
    }

    private static Component find(Component component, String name) {
        if (!component.isShowing()) return null;
        if (name.equals(component.getName())) return component;
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                Component found = find(child, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void await(String description, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
        do {
            if (onEdt(condition)) return;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        var failure = new AssertionError("Timed out waiting for " + description + ". Studio status: "
                + onEdt(() -> text("studio.status")));
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (!thread.getName().startsWith("SwingWorker") && !thread.getName().startsWith("AWT-EventQueue")) return;
            var worker = new IllegalStateException(thread.getName() + " is " + thread.getState());
            worker.setStackTrace(stack);
            failure.addSuppressed(worker);
        });
        throw failure;
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
}

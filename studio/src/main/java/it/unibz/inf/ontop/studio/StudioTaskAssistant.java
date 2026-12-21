package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.ui.FlatScrollPaneBorder;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.ImageIcon;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JPasswordField;
import javax.swing.SwingConstants;
import javax.swing.text.DefaultEditorKit;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Goal-first entry point for importing, exploring, and reviewing work in Studio. */
final class StudioTaskAssistant extends JPanel {
    private static final Pattern MINUTES = Pattern.compile("(\\d{1,4})\\s*(?:分钟|minutes?\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUOTED_NAME = Pattern.compile("[「“\\\"]([^」”\\\"]{1,64})[」”\\\"]");
    private static final Pattern REVISION = Pattern.compile("[0-9]{13,17}-[a-f0-9-]{36}");
    private final StudioWorkspaceSession owner;
    private final StudioBusinessAction action;
    private final StudioObjectReader objectReader;
    private final ResourceBundle words;
    private final JTextArea goal = new JTextArea(2, 30);
    private final JPanel messages = new ScrollColumn(BASE);
    private final JScrollPane thread;
    private final JLabel source = label("", 12f, Font.PLAIN, MUTED);
    private final JLabel codexStatus = label("", 12f, Font.PLAIN, MUTED);
    private final JComboBox<String> mode;
    private final JButton choose;
    private final JButton send;
    private final JButton open;
    private final JPanel imageCard;
    private final JLabel imagePreview;
    private BufferedImage image;
    private final List<JButton> startButtons = new ArrayList<>();
    private JPanel start;
    private JButton followUp;
    private Path location;
    private ObjectNode draft;
    private StudioProject prepared;
    private StudioAgentHistory projectHistory;
    private JTextArea latestReply;
    private JPanel latestReplyCard;

    StudioTaskAssistant(StudioWorkspaceSession owner, StudioBusinessClient client) {
        this.owner = owner;
        action = new StudioBusinessAction(owner, client);
        objectReader = client.objectReader();
        words = ResourceBundle.getBundle("dyontop.studio.task-assistant", owner.text.locale());
        setName("studio.assistant");
        background(this, BASE);
        setBorder(pad(16, 18));
        setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
        var main = panel(new BorderLayout(0, 12), BASE);
        main.setMaximumSize(new Dimension(1000, Integer.MAX_VALUE));
        add(Box.createHorizontalGlue());
        add(main);
        add(Box.createHorizontalGlue());

        var title = vertical(BASE);
        stacked(title, label(t("title"), 29, Font.BOLD, TEXT), 4);
        stacked(title, paragraph(t("lead"), MUTED), 0);
        var header = panel(new BorderLayout(12, 0), BASE);
        header.add(title, BorderLayout.CENTER);
        mode = new JComboBox<>(new String[]{t("local"), t("ai"), t("bot.mode")});
        mode.setName("studio.assistant.mode");
        mode.getAccessibleContext().setAccessibleName(t("mode"));
        mode.addActionListener(event -> {
            codexStatus.setVisible(mode.getSelectedIndex() == 2);
            if (codexStatus.isVisible()) checkCodex();
        });
        var headerTools = panel(new FlowLayout(FlowLayout.TRAILING, 6, 3), BASE);
        var launchAgent = quietButton("studio.assistant.openCli", owner.text.get("menu.openAgentCli"));
        launchAgent.setIcon(StudioIcon.BOT.icon(16, PRIMARY));
        launchAgent.addActionListener(event -> owner.openAgentLauncher());
        var wiki = quietButton("studio.assistant.wiki", t("wiki.title"));
        wiki.addActionListener(event -> openWiki(null, null));
        headerTools.add(wiki);
        headerTools.add(launchAgent);
        headerTools.add(mode);
        var modePanel = vertical(BASE);
        stacked(modePanel, headerTools, 0);
        codexStatus.setName("studio.assistant.codexStatus");
        codexStatus.setToolTipText(t("bot.scope"));
        codexStatus.setVisible(false);
        stacked(modePanel, codexStatus, 0);
        header.add(modePanel, BorderLayout.EAST);
        main.add(header, BorderLayout.NORTH);

        thread = scroll(messages);
        thread.setName("studio.assistant.thread");
        background(thread.getViewport(), BASE);
        main.add(thread, BorderLayout.CENTER);

        var composer = vertical(PANEL);
        surface(composer, 11, 13, LINE);
        source.setName("studio.assistant.source");
        source.setText(t("source.none"));
        choose = quietButton("studio.assistant.choose", t("choose"));
        choose.setIcon(StudioIcon.ATTACH.icon(14, MUTED));
        choose.addActionListener(event -> chooseSource());
        open = quietButton("studio.assistant.open", t("normal"));
        open.addActionListener(event -> openNormal());
        goal.setName("studio.assistant.goal");
        goal.setLineWrap(true);
        goal.setWrapStyleWord(true);
        background(goal, INSET);
        foreground(goal, TEXT);
        goal.setBorder(pad(6, 8));
        goal.getAccessibleContext().setAccessibleName(t("goal"));
        goal.getAccessibleContext().setAccessibleDescription(t("keyboard"));
        var prompt = label(t("goal"), 13f, Font.BOLD, TEXT);
        prompt.setLabelFor(goal);
        stacked(composer, prompt, 5);
        var input = scroll(goal);
        input.setBorder(new FlatScrollPaneBorder());
        input.putClientProperty(FlatClientProperties.STYLE, "arc: 12; focusWidth: 1");
        stacked(composer, input, 8);
        imageCard = panel(new FlowLayout(FlowLayout.LEADING, 8, 3), PANEL);
        imageCard.setVisible(false);
        imagePreview = label("", 12f, Font.PLAIN, TEXT);
        imagePreview.setName("studio.assistant.image.preview");
        var copyImage = quietButton("studio.assistant.image.copy", t("image.copy"));
        copyImage.addActionListener(event -> {
            if (image == null) return;
            try {
                StudioPaneImage.copy(image);
                owner.message(t("image.copied"), false);
            } catch (IllegalStateException failure) {
                owner.message(t("image.copyFailed"), true);
            }
        });
        var removeImage = quietButton("studio.assistant.image.remove", t("image.remove"));
        removeImage.addActionListener(event -> attachImage(null, ""));
        imageCard.add(imagePreview);
        imageCard.add(copyImage);
        imageCard.add(removeImage);
        stacked(composer, imageCard, 8);
        var footer = panel(new BorderLayout(8, 0), PANEL);
        footer.add(choose, BorderLayout.WEST);
        footer.add(source, BorderLayout.CENTER);
        send = button("studio.assistant.send", t("send"), true);
        send.setIcon(StudioIcon.SEND.icon(15, PRIMARY_TEXT));
        send.setToolTipText(t("keyboard"));
        send.addActionListener(event -> send());
        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0), PANEL);
        controls.add(open);
        controls.add(send);
        footer.add(controls, BorderLayout.EAST);
        stacked(composer, footer, 0);
        main.add(composer, BorderLayout.SOUTH);
        goal.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "studio.send");
        goal.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("shift ENTER"), DefaultEditorKit.insertBreakAction);
        goal.getActionMap().put("studio.send", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { send(); }
        });
        showStart();
    }

    Path projectDirectory() { return projectHistory == null ? null : projectHistory.project(); }

    void attachImage(BufferedImage attachment, String label) {
        image = attachment;
        imagePreview.setText(attachment == null ? "" : label);
        imagePreview.setIcon(attachment == null ? null : new ImageIcon(StudioPaneImage.thumbnail(attachment)));
        imageCard.setVisible(attachment != null);
        revalidate();
        repaint();
    }

    private void openWiki(String note, String markdown) {
        if (owner.busy()) return;
        var project = projectDirectory();
        if (project == null) {
            if (owner.confirm(t("wiki.title"), paragraph(t("wiki.project"), MUTED), "studio.wiki.createProject", t("createProject"))) {
                createProject("", currentDraft(), () -> openWiki(note, markdown));
            }
            return;
        }
        new StudioWikiDialog(owner.window(), project, words, title -> {
            goal.replaceSelection("[[" + title + "]] ");
            goal.requestFocusInWindow();
        }).open(note, markdown);
    }

    void updateControls() {
        boolean ready = !owner.busy();
        choose.setEnabled(ready);
        open.setEnabled(ready);
        send.setEnabled(ready);
        mode.setEnabled(ready);
        startButtons.forEach(button -> button.setEnabled(ready));
        if (followUp != null) followUp.setEnabled(ready);
    }

    boolean canClose() { return action.canClose(); }

    void selectCodexBot() {
        if (mode.getSelectedIndex() == 2) checkCodex();
        else mode.setSelectedIndex(2);
    }

    private String codexExecutable() {
        return owner.window().preferences().aiPaths.getOrDefault(StudioAiCli.Provider.CODEX, "");
    }

    private void checkCodex() {
        var executable = codexExecutable();
        codexStatus.setText(t("bot.checking"));
        owner.work(t("bot.checking"), () -> StudioCodexCli.inspect(executable), false, result -> {
            String state = result.path("state").asText("unknown");
            codexStatus.setText(t("bot.status." + state, result.path("version").asText()));
            owner.message(codexStatus.getText(), !state.equals("ready"));
        });
    }

    private void showStart() {
        if (start != null) messages.remove(start);
        startButtons.clear();
        start = vertical(BASE);
        if (projectHistory == null) {
            if (owner.runtime.hasLocalOrders()) stacked(start, sampleCard(), 14);
            var cards = panel(new GridLayout(1, 2, 12, 0), BASE);
            cards.add(startCard("project", StudioIcon.NEW_PROJECT, () -> createProject("", null)));
            cards.add(startCard("import", StudioIcon.IMPORT, this::chooseSource));
            stacked(start, cards, 10);
            startButton(start, "knowledge", false, () -> owner.window().openKnowledgeExample())
                    .setIcon(StudioIcon.DOCUMENT.icon(15, MUTED));
            startButton(start, "open", false, this::openProject).setIcon(StudioIcon.OPEN_PROJECT.icon(15, MUTED));
        } else {
            var project = vertical(PANEL);
            surface(project, 16, 18, LINE);
            var title = paragraph(projectHistory.name(), TEXT);
            title.setFont(title.getFont().deriveFont(Font.BOLD, 19f));
            stacked(project, title, 8);
            String key = nextStep(draft);
            stacked(project, paragraph(t("start." + key + ".body"), MUTED), 10);
            startButton(project, key, true, () -> runStep(key));
            stacked(start, project, 10);
            startButton(start, "versions", false, this::versions).setIcon(StudioIcon.HISTORY.icon(15, MUTED));
            startButton(start, "skills", false, this::showSkills).setIcon(StudioIcon.DOCUMENT.icon(15, MUTED));
        }
        startButton(start, "graphSource", false, this::connectGraph)
                .setIcon(StudioIcon.IMPORT.icon(15, MUTED));
        stacked(messages, start, 8);
        updateControls();
        messages.revalidate();
        messages.repaint();
    }

    private JPanel sampleCard() {
        var card = panel(new BorderLayout(22, 0), BRAND);
        card.setName("studio.assistant.sampleCard");
        surface(card, 17, 19, ACTIVE);
        var intro = vertical(BRAND);
        var title = label(t("start.sample.title"), 22f, Font.BOLD, TEXT);
        title.setIcon(StudioIcon.GRAPH.icon(20, PRIMARY));
        title.setIconTextGap(10);
        stacked(intro, title, 6);
        stacked(intro, paragraph(t("start.sample.body"), MUTED), 11);
        var launch = startButton(intro, "sample", true, owner.window()::openOntologyExample);
        launch.setIcon(StudioIcon.ARROW.icon(14, PRIMARY_TEXT));
        launch.setHorizontalTextPosition(SwingConstants.LEADING);
        card.add(intro, BorderLayout.CENTER);

        var diagram = panel(new GridBagLayout(), BRAND);
        diagram.setName("studio.assistant.samplePreview");
        var cell = new GridBagConstraints();
        cell.insets = new Insets(3, 3, 3, 3);
        cell.fill = GridBagConstraints.HORIZONTAL;
        cell.gridx = 0;
        cell.gridy = 0;
        cell.gridheight = 2;
        diagram.add(previewNode("start.sample.order", StudioIcon.DOCUMENT), cell);
        cell.gridx = 1;
        cell.gridheight = 1;
        diagram.add(new JLabel(StudioIcon.ARROW.icon(14, PRIMARY)), cell);
        cell.gridy = 1;
        diagram.add(new JLabel(StudioIcon.ARROW.icon(14, PRIMARY)), cell);
        cell.gridx = 2;
        cell.gridy = 0;
        diagram.add(previewNode("start.sample.supplier", StudioIcon.PACKAGE), cell);
        cell.gridy = 1;
        diagram.add(previewNode("start.sample.warehouse", StudioIcon.BOXES), cell);
        diagram.setVisible(false);
        card.add(diagram, BorderLayout.EAST);
        card.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                diagram.setVisible(card.getWidth() >= 800);
            }
        });
        return card;
    }

    private JPanel previewNode(String key, StudioIcon icon) {
        var node = panel(new BorderLayout(), PANEL);
        surface(node, 7, 8, ACTIVE);
        var caption = label(t(key), 12f, Font.BOLD, TEXT);
        caption.setIcon(icon.icon(14, PRIMARY));
        caption.setIconTextGap(6);
        node.add(caption, BorderLayout.CENTER);
        return node;
    }

    private JPanel startCard(String key, StudioIcon icon, Runnable task) {
        var card = vertical(PANEL);
        surface(card, 10, 13, LINE);
        var action = startButton(card, key, false, task);
        action.setFont(action.getFont().deriveFont(Font.BOLD, 14f));
        action.setIcon(icon.icon(17, PRIMARY));
        action.setIconTextGap(9);
        action.setHorizontalAlignment(SwingConstants.LEADING);
        action.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        var body = paragraph(t("start." + key + ".body"), MUTED);
        body.setMinimumSize(new Dimension());
        body.setBorder(pad(2, 8));
        stacked(card, body, 0);
        return card;
    }

    private JButton startButton(JPanel parent, String key, boolean primary, Runnable task) {
        String id = "studio.assistant.start." + key;
        var control = primary ? button(id, t("start." + key), true) : quietButton(id, t("start." + key));
        control.addActionListener(event -> task.run());
        startButtons.add(control);
        stacked(parent, control, 0);
        return control;
    }

    private void send() {
        if (owner.busy()) return;
        String request = goal.getText().strip();
        if (request.isEmpty()) return;
        if (request.length() > 1600) {
            reply(t("tooLong"), true);
            return;
        }
        if (image != null && mode.getSelectedIndex() != 2) {
            owner.message(t("image.mode"), false);
            return;
        }
        goal.setText("");
        append(t("role.user"), request, false);
        if (image != null) {
            runBot(StudioAgentGoal.UNKNOWN, request);
            return;
        }
        if (StudioAgentGoal.isGreeting(request)) {
            reply(t("greeting"), false);
            offer("knowledge", owner.window()::openKnowledgeExample);
            return;
        }
        var local = StudioAgentGoal.local(request);
        if (local == StudioAgentGoal.SKILLS) { showSkills(); return; }
        if (mode.getSelectedIndex() == 0 || List.of(StudioAgentGoal.GUIDE, StudioAgentGoal.CONNECT_GRAPH,
                StudioAgentGoal.KNOWLEDGE_EXAMPLE).contains(local)) {
            advance(local, request);
            return;
        }
        if (mode.getSelectedIndex() == 2) {
            runBot(local, request);
            return;
        }
        var preferences = owner.window().preferences();
        var provider = preferences.aiProvider;
        var executable = preferences.aiPaths.getOrDefault(provider, "");
        owner.work(t("working"), () -> {
            try {
                return JSON.createObjectNode().put("ok", true)
                        .put("intent", StudioAgentGoal.classify(request, provider, executable).name());
            } catch (StudioAiCli.Failure failure) {
                var result = JSON.createObjectNode().put("ok", false).put("code", failure.reason);
                if (failure.exitCode != null) result.put("exitCode", failure.exitCode);
                return result;
            }
        }, false, result -> {
            if (result.path("ok").asBoolean()) {
                advance(StudioAgentGoal.valueOf(result.path("intent").asText()), request);
                return;
            }
            String key = "ai.error." + result.path("code").asText("provider");
            String detail = t(words.containsKey(key) ? key : "ai.error.provider", provider.label);
            if (result.has("exitCode")) detail += " " + t("ai.error.exit", result.path("exitCode").asInt());
            reply(detail, true);
            if (local == StudioAgentGoal.UNKNOWN) offer("openCli", owner::openAgentLauncher);
            else offer("useLocal", () -> {
                mode.setSelectedIndex(0);
                advance(local, request);
            });
        });
    }

    private void runBot(StudioAgentGoal local, String request) {
        if (List.of(StudioAgentGoal.CREATE_PROJECT, StudioAgentGoal.OPEN_PROJECT, StudioAgentGoal.IMPORT).contains(local)) {
            advance(local, request);
            return;
        }
        StudioProject selected;
        try {
            selected = project();
            if (selected != null) {
                selected = owner.agentCredentials(selected);
                if (selected == null) return;
                prepared = selected;
            }
        } catch (Exception failure) {
            reply(StudioAgentCli.message(failure), true);
            return;
        }
        var draft = selected == null ? currentDraft() : selected.workspace();
        var configuration = draft == null ? owner.workspaceDraft() : draft;
        String endpoint = selected == null ? "" : selected.endpoint();
        String token = selected == null ? "" : owner.runtime.actionTokenFor(endpoint, selected.token());
        String executable = codexExecutable();
        var projectDirectory = projectDirectory();
        var attachment = image;
        Path uiSession;
        try { uiSession = owner.window().agentUiSession(owner); }
        catch (java.io.IOException failure) {
            reply(t("ui.sessionFailed"), true);
            return;
        }
        owner.work(t("bot.running"), () -> StudioCodexBot.run(executable, request, configuration, endpoint, token,
                        owner.runtime.applicationData(), projectDirectory, uiSession, attachment), false, result -> {
                    if (result.path("ok").asBoolean() && image == attachment && attachment != null) attachImage(null, "");
                    showBotResult(request, result);
                });
    }

    private void showBotResult(String request, ObjectNode result) {
        if (!result.path("ok").asBoolean()) {
            String key = "bot.error." + result.path("code").asText("provider");
            reply(words.containsKey(key) ? t(key) : result.path("message").asText(t("bot.error.provider")), true);
            return;
        }
        boolean needsYou = result.path("state").asText().equals("NEEDS_YOU");
        reply((needsYou ? t("bot.needsYou") + "\n\n" : "") + result.path("summary").asText(), false);
        switch (result.path("next").asText()) {
            case "REVIEW": offer("review", () -> review(request)); break;
            case "GRAPH": offer("graph", () -> graph(request)); break;
            case "IMPORT": offer("import", this::chooseSource); break;
            case "BUILD": offer("build", () -> build(request)); break;
            case "DRAFT": offer("draft", () -> advance(StudioAgentGoal.DRAFT, request)); break;
            default: break;
        }
    }

    private void advance(StudioAgentGoal intent, String request) {
        switch (intent) {
            case CREATE_PROJECT: createProject(request, null); break;
            case OPEN_PROJECT: openProject(); break;
            case VERSIONS: versions(); break;
            case SAVE_VERSION: saveVersion(); break;
            case RESTORE_VERSION: restoreVersion(request); break;
            case GIT_VERSION: enableGit(); break;
            case SKILLS: showSkills(); break;
            case CONNECT_GRAPH: connectGraph(); break;
            case KNOWLEDGE_EXAMPLE: owner.window().openKnowledgeExample(); break;
            case IMPORT: chooseSource(); break;
            case BUILD: build(request); break;
            case GRAPH: graph(request); break;
            case OBJECTS: objects(); break;
            case VALIDATE: validateDraft(); break;
            case REVIEW: review(request); break;
            case HISTORY:
                var id = StudioHistoryPanel.EXECUTION.matcher(request);
                owner.showHistory(true, id.find() ? id.group() : "");
                break;
            case AUTOMATION: automationHistory(); break;
            case GUIDE:
                owner.askForHints(request, mode.getSelectedIndex() == 1);
                break;
            case DRAFT:
                reply(t("draftAction"), false);
                if (draft == null || projectHistory != null) owner.aiAction(request);
                else owner.window().openAssistedDraft(draft, source.getText()).aiAction(request);
                break;
            default: reply(t("unclear"), false);
        }
    }

    void createProject(String request, ObjectNode initial) {
        createProject(request, initial, null);
    }

    private void createProject(String request, ObjectNode initial, Runnable afterLink) {
        if (afterLink == null && !owner.canReplaceAgentDraft()) return;
        var picker = new JFileChooser();
        picker.setName("studio.assistant.projectFolder");
        picker.setDialogTitle(t("projectParent"));
        picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        var accessory = vertical(PANEL);
        accessory.setBorder(pad(12, 9));
        var title = label(t("projectName"), 13f, Font.BOLD, TEXT);
        var match = QUOTED_NAME.matcher(request);
        var name = new javax.swing.JTextField(match.find() ? match.group(1).strip() : t("projectDefault"), 14);
        name.setName("studio.assistant.projectName");
        title.setLabelFor(name);
        stacked(accessory, title, 6);
        stacked(accessory, name, 0);
        picker.setAccessory(accessory);
        if (picker.showDialog(owner.window(), t("createProject")) != JFileChooser.APPROVE_OPTION) return;
        String chosen = name.getText().strip();
        var parent = picker.getSelectedFile().toPath();
        openProject(parent, chosen, initial, afterLink);
    }

    void openProject() {
        if (!owner.canReplaceAgentDraft()) return;
        var picker = new JFileChooser();
        picker.setName("studio.assistant.openProject");
        picker.setDialogTitle(t("openProject"));
        picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (picker.showOpenDialog(owner.window()) == JFileChooser.APPROVE_OPTION) {
            openProject(picker.getSelectedFile().toPath(), null, null, null);
        }
    }

    private void openProject(Path directory, String name, ObjectNode seed, Runnable afterLink) {
        var history = new StudioAgentHistory[1];
        var initial = new ObjectNode[1];
        owner.work(t("projectWorking"), () -> {
            history[0] = name == null ? StudioAgentHistory.open(directory)
                    : StudioAgentHistory.create(directory.resolve(name), name, seed);
            initial[0] = history[0].draft("latest");
            return JSON.createObjectNode().put("ok", true);
        }, false, result -> {
            if (!succeeded(result)) return;
            if (afterLink != null) {
                prepared = project();
                if (draft == null) draft = prepared == null ? initial[0] : prepared.workspace();
                linkProject(history[0]);
                owner.window().changed(owner);
                afterLink.run();
                return;
            }
            adoptProject(history[0], initial[0]);
            reply(t(name == null ? "projectOpened" : "projectCreated", projectHistory.name()), false);
            if (name != null && seed == null) offer("import", this::chooseSource);
            else offerNext(draft);
        });
    }

    void adoptProject(StudioAgentHistory history, ObjectNode configuration) {
        projectHistory = history;
        location = null;
        prepared = null;
        draft = configuration;
        owner.adoptAgentDraft(draft, history.name());
        linkProject(history);
    }

    private void linkProject(StudioAgentHistory history) {
        projectHistory = history;
        source.setText(history.name());
        source.setToolTipText(history.project().toString());
        if (start != null) showStart();
    }

    StudioAgentHistory historyProject() { return projectHistory; }

    void saveSkill(StudioBusinessSkill.Binding action, String label, ObjectNode workspace) {
        if (owner.busy()) return;
        var title = new javax.swing.JTextField(label, 32);
        title.setName("studio.skills.title");
        var usage = new javax.swing.JTextField(t("skill.usageDefault", label), 32);
        usage.setName("studio.skills.usage");
        var claude = new javax.swing.JCheckBox(t("skill.claude"), true);
        claude.setName("studio.skills.claude");
        claude.setOpaque(false);
        var body = vertical(PANEL);
        stacked(body, paragraph(t("skill.capture"), MUTED), 10);
        var titleCaption = label(t("skill.name"), 13f, Font.BOLD, TEXT);
        titleCaption.setLabelFor(title);
        stacked(body, titleCaption, 4);
        stacked(body, title, 10);
        var usageCaption = label(t("skill.usage"), 13f, Font.BOLD, TEXT);
        usageCaption.setLabelFor(usage);
        stacked(body, usageCaption, 4);
        stacked(body, usage, 9);
        stacked(body, claude, 8);
        stacked(body, paragraph(projectHistory == null ? t("skill.chooseProject")
                : t("skill.destination", projectHistory.name()), MUTED), 0);
        if (!owner.confirm(t("skill.save"), body, "studio.skills.save.confirm", t("skill.save"))) return;
        StudioBusinessSkill skill;
        try { skill = StudioBusinessSkill.prepare(title.getText(), usage.getText(), action); }
        catch (IllegalArgumentException invalid) {
            var message = t("skill.invalid");
            owner.message(message, true);
            reply(message, true);
            return;
        }
        boolean mirror = claude.isSelected();
        boolean creatingProject = projectHistory == null;
        Runnable save = () -> {
            var root = projectHistory.project();
            owner.work(t("skill.saving"), () -> skill.save(root, mirror), false,
                    result -> {
                        if (succeeded(result)) {
                            String saved = t("skill.saved", skill.title);
                            reply(saved, false);
                            owner.message(saved, false);
                        }
                        if (creatingProject) owner.historyChanged();
                    });
        };
        if (creatingProject) createProject("", workspace, save);
        else save.run();
    }

    void showSkills() {
        if (owner.busy()) return;
        if (projectHistory == null) { reply(t("skill.needProject"), false); return; }
        var root = projectHistory.project();
        owner.work(t("skill.loading"), () -> StudioBusinessSkill.list(root), false, result -> {
            if (!succeeded(result)) return;
            var choices = new ArrayList<Choice>();
            result.path("skills").forEach(skill -> choices.add(new Choice(skill.path("title").asText(), skill)));
            if (choices.isEmpty()) { reply(t("skill.empty"), false); return; }
            var selector = new JComboBox<>(choices.toArray(Choice[]::new));
            selector.setName("studio.skills.list");
            var details = paragraph("", MUTED);
            details.setColumns(44);
            details.setRows(3);
            var body = vertical(PANEL);
            stacked(body, selector, 9);
            stacked(body, details, 0);
            Runnable describe = () -> {
                var skill = ((Choice) selector.getSelectedItem()).value;
                details.setText(skill.path("usage").asText() + "\n" + t("skill.version", skill.path("action-version").asText()));
            };
            selector.addActionListener(event -> describe.run());
            describe.run();
            if (owner.confirm(t("start.skills"), body, "studio.skills.use", t("skill.use"))) {
                useSkill(StudioBusinessSkill.fromInfo(((Choice) selector.getSelectedItem()).value));
            }
        });
    }

    private void useSkill(StudioBusinessSkill skill) {
        var active = connectedProject();
        if (active == null) return;
        var binding = skill.action;
        if (active.readOnly() || !binding.belongsTo(active.ontology())) { reply(t("skill.unavailable"), false); return; }
        var project = active.forObjectAction(binding.classIri, StudioObjectReader.humanize(binding.classIri), binding.apiName, skill.title);
        var target = active.classIri().equals(binding.classIri) ? project : project.withTitleProperty("");
        owner.work(t("checkingRules"), trace -> {
            var catalog = owner.agentClient().catalog(target.endpoint(), target.token(), trace);
            if (!catalog.path("ok").asBoolean()) return catalog;
            var published = catalog.path("response");
            if (target.ontology().equals(published.path("ontology").asText())) {
                for (var type : published.path("actionTypes")) if (binding.matches(type)) return readObjects(target, trace);
            }
            return JSON.createObjectNode().put("ok", true).put("missingAction", true);
        }, false, result -> {
            if (!succeeded(result)) return;
            if (result.path("missingAction").asBoolean()) { reply(t("skill.unavailable"), false); return; }
            var choices = new ArrayList<Choice>();
            result.path("rows").forEach(row -> choices.add(new Choice(row.path("title").asText(), row)));
            var chosen = choose(t("chooseObject"), choices, "studio.assistant.object");
            if (chosen != null) reviewTarget(target, chosen, "", skill);
        });
    }

    void configurationApplied(StudioProject project) {
        prepared = project;
        draft = project.workspace();
    }

    private void versions() {
        owner.showHistory(false, "");
    }

    void saveVersion() {
        if (requireProject()) recordVersion(owner.workspaceDraft(), "saved");
    }

    void restoreVersion(String request) {
        if (!requireProject() || !owner.canRestoreAgentDraft()) return;
        var history = projectHistory;
        var match = REVISION.matcher(request);
        String revision = match.find() ? match.group() : "previous";
        if (!owner.confirm(t("restoreTitle"), paragraph(t("restoreScope"), TEXT), "studio.history.confirmRestore", t("restore"))) return;
        var current = owner.workspaceDraft();
        ObjectNode[] restored = {null};
        owner.work(t("working"), () -> {
            var result = history.restore(revision, current);
            restored[0] = history.draft(result.path("revision").asText());
            return result;
        }, false, result -> {
            if (!succeeded(result)) return;
            adoptProject(history, restored[0]);
            reply(t("restored"), false);
        });
    }

    private void enableGit() {
        if (!requireProject()) return;
        var history = projectHistory;
        owner.work(t("working"), history::enableGit, false, result -> {
            if (succeeded(result)) reply(t("gitReady"), false);
        });
    }

    private boolean requireProject() {
        if (projectHistory != null) return true;
        reply(t("needProject"), false);
        return false;
    }

    void recordVersion(ObjectNode current, String event) {
        var history = projectHistory;
        if (history == null) return;
        owner.work(t("working"), () -> history.record(current, event), false, result -> {
            if (!succeeded(result)) return;
            if (List.of("saved", "edited", "action").contains(event)) owner.changeVersionBaseline(current);
            if (event.equals("saved") || result.path("gitPending").asBoolean()) {
                reply(t(result.path("gitPending").asBoolean() ? "gitPending" : "versionSaved"), false);
            }
            owner.historyChanged();
        });
    }

    private void chooseSource() {
        if (projectHistory != null && !owner.canReplaceAgentDraft()) return;
        var picker = new JFileChooser();
        picker.setName("studio.assistant.picker");
        picker.setDialogTitle(t("choose"));
        picker.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        if (location != null) picker.setSelectedFile(location.toFile());
        if (picker.showOpenDialog(owner.window()) != JFileChooser.APPROVE_OPTION) return;
        location = picker.getSelectedFile().toPath().toAbsolutePath().normalize();
        source.setText(location.getFileName() == null ? location.toString() : location.getFileName().toString());
        source.setToolTipText(location.toString());
        importFiles(JSON.createObjectNode());
    }

    private void importFiles(ObjectNode selected) {
        importFiles(selected, null);
    }

    private void importFiles(ObjectNode selected, String codex) {
        var selectedLocation = location;
        var base = importBase();
        var plan = new StudioWorkspaceImport[1];
        var imported = new ObjectNode[1];
        var review = new StudioKnowledgeReview.Plan[1];
        owner.work(t("inspecting"), trace -> {
            plan[0] = StudioWorkspaceImport.inspect(selectedLocation, selected);
            var preview = plan[0].preview();
            if (preview.path("ready").asBoolean() && (selected.has("data") || !preview.path("selected").has("data"))) {
                imported[0] = plan[0].draft(base);
                if (!plan[0].documentNames().isEmpty()) {
                    review[0] = StudioKnowledgeReview.documents(base, imported[0], plan[0].documentNames(), objectReader, trace, codex);
                }
            }
            return preview;
        }, false, result -> {
            if (!succeeded(result)) return;
            if (!result.path("choose").isEmpty()) {
                chooseFiles(selected, result.path("choose"));
                return;
            }
            if (result.path("selected").has("data") && !selected.has("data")) {
                chooseDataSources(selected, result.path("selected").path("data"));
                return;
            }
            if (imported[0] == null) {
                reply(t("noSource"), true);
                return;
            }
            if (!Objects.equals(base, importBase())) { reply(t("knowledge.changed"), true); return; }
            if (review[0] != null) {
                reviewKnowledge(review[0], false, selectedLocation.getFileName().toString());
                return;
            }
            acceptSources(imported[0], selectedLocation.getFileName().toString());
            var summary = new StringBuilder(t("imported"));
            result.path("selected").fields().forEachRemaining(item -> {
                if (item.getValue().isArray()) {
                    item.getValue().forEach(file -> summary.append("\n").append(t("file.data")).append(" · ").append(file.asText()));
                } else {
                    summary.append("\n").append(t("file." + item.getKey())).append(" · ").append(item.getValue().asText());
                }
            });
            summary.append("\n\n").append(t("start." + nextStep(draft) + ".body"));
            reply(summary.toString(), false);
            offerNext(draft);
        });
    }

    private ObjectNode importBase() {
        if (projectHistory != null || owner.profile() != null) return owner.workspaceDraft();
        return draft == null ? null : draft.deepCopy();
    }

    private void acceptSources(ObjectNode imported, String name) {
        draft = imported;
        prepared = null;
        if (projectHistory != null || owner.profile() != null) {
            owner.adoptAgentDraft(draft, projectHistory == null ? name : projectHistory.name());
        }
        recordVersion(draft, "imported");
    }

    private void reviewKnowledge(StudioKnowledgeReview.Plan plan, boolean graph, String name) {
        var panel = new StudioKnowledgeReviewPanel(plan, words, graph);
        if (!owner.confirm(t("knowledge.title"), panel, "studio.knowledge.confirm", t("knowledge.confirm"))) return;
        var selected = panel.selected();
        owner.work(t("inspecting"), () -> plan.accept(selected).put("ok", true), false, result -> {
            if (!succeeded(result)) return;
            result.remove("ok");
            acceptSources(result, name);
            reply(t("knowledge.imported"), false);
            offerNext(draft);
        });
    }

    void openKnowledgeExample() {
        var plan = new StudioKnowledgeReview.Plan[1];
        owner.work(t("inspecting"), trace -> {
            plan[0] = StudioKnowledgeExample.prepare(trace);
            return plan[0].preview();
        }, false, result -> {
            if (succeeded(result)) reviewKnowledge(plan[0], false, t("start.knowledge"));
        });
    }

    private void connectGraph() {
        if (owner.busy()) return;
        var form = vertical(PANEL);
        var kind = new JComboBox<>(new String[]{"SPARQL", "Neo4j"});
        kind.setName("studio.knowledge.graph.kind");
        var address = new JTextField(38);
        address.setName("studio.knowledge.graph.address");
        var database = new JTextField("neo4j");
        database.setName("studio.knowledge.graph.database");
        var username = new JTextField();
        var password = new JPasswordField();
        var note = paragraph(t("knowledge.graph.note"), MUTED);
        stacked(form, note, 12);
        graphField(form, "knowledge.graph.kind", kind);
        graphField(form, "knowledge.graph.address", address);
        var databaseField = vertical(PANEL);
        graphField(databaseField, "knowledge.graph.database", database);
        databaseField.setVisible(false);
        stacked(form, databaseField, 0);
        kind.addActionListener(event -> {
            databaseField.setVisible(kind.getSelectedIndex() == 1);
            var dialog = javax.swing.SwingUtilities.getWindowAncestor(form);
            if (dialog != null) dialog.pack();
        });
        graphField(form, "knowledge.graph.username", username);
        graphField(form, "knowledge.graph.password", password);
        if (!owner.confirm(t("knowledge.graph.title"), form, "studio.knowledge.graph.preview", t("knowledge.graph.preview"))) return;
        var base = importBase();
        var target = base == null ? StudioWorkspaceTools.emptyWorkspace() : base;
        var connection = kind.getSelectedIndex() == 0 ? StudioGraphSource.Kind.SPARQL : StudioGraphSource.Kind.NEO4J;
        String url = address.getText();
        String db = database.getText().strip();
        String user = username.getText().strip();
        char[] credentials = password.getPassword();
        password.setText("");
        var plan = new StudioKnowledgeReview.Plan[1];
        owner.work(t("knowledge.graph.reading"), () -> {
            try {
                var snapshot = StudioGraphSource.fetch(connection, url, db, user, new String(credentials));
                plan[0] = StudioKnowledgeReview.graph(target, snapshot);
                return plan[0].preview();
            } finally {
                Arrays.fill(credentials, '\u0000');
            }
        }, false, result -> {
            if (!succeeded(result)) return;
            if (!Objects.equals(base, importBase())) { reply(t("knowledge.changed"), true); return; }
            reviewKnowledge(plan[0], true, (String) kind.getSelectedItem());
        });
    }

    private void graphField(JPanel form, String key, javax.swing.JComponent input) {
        var caption = label(t(key), 13f, Font.BOLD, TEXT);
        caption.setLabelFor(input);
        stacked(form, caption, 4);
        stacked(form, input, 10);
    }

    private void chooseDataSources(ObjectNode selections, JsonNode files) {
        var form = vertical(PANEL);
        stacked(form, paragraph(t("chooseData.detail"), MUTED), 10);
        var inputs = new ArrayList<javax.swing.JCheckBox>();
        for (var entry : files) {
            var file = new javax.swing.JCheckBox(entry.asText(), true);
            file.setName("studio.assistant.dataSource." + inputs.size());
            file.setOpaque(false);
            inputs.add(file);
            stacked(form, file, 3);
        }
        var list = scroll(form);
        list.setPreferredSize(new Dimension(460, Math.min(360, 76 + inputs.size() * 27)));
        boolean documents = inputs.stream().anyMatch(file -> {
            String name = file.getText().toLowerCase(Locale.ROOT);
            return StudioDocumentText.supports(name.substring(name.lastIndexOf('.') + 1));
        });
        var body = vertical(PANEL);
        stacked(body, list, 8);
        var external = new javax.swing.JCheckBox(t("knowledge.useCodex"));
        external.setName("studio.knowledge.useCodex");
        if (documents) stacked(body, external, 0);
        if (owner.confirm(t("chooseData.title"), body, "studio.assistant.importData",
                t(documents ? "knowledge.readDocuments" : "chooseData.import"))) {
            var selected = selections.deepCopy();
            var data = selected.putArray("data");
            inputs.stream().filter(javax.swing.JCheckBox::isSelected).forEach(file -> data.add(file.getText()));
            importFiles(selected, documents && external.isSelected() ? codexExecutable() : null);
        }
    }

    private void chooseFiles(ObjectNode selections, JsonNode conflicts) {
        var form = vertical(PANEL);
        var choices = new java.util.LinkedHashMap<String, JComboBox<String>>();
        for (var need : conflicts) {
            String role = need.path("role").asText();
            var filenames = new ArrayList<String>();
            need.path("options").forEach(option -> filenames.add(option.asText()));
            var options = new JComboBox<>(filenames.toArray(String[]::new));
            var caption = label(t("file." + role), 13f, Font.BOLD, TEXT);
            caption.setLabelFor(options);
            stacked(form, caption, 5);
            stacked(form, options, 9);
            choices.put(role, options);
        }
        if (owner.confirm(t("chooseFiles"), form, "studio.assistant.chooseFiles", t("continue"))) {
            var selected = selections.deepCopy();
            choices.forEach((role, choice) -> selected.put(role, (String) choice.getSelectedItem()));
            importFiles(selected);
        }
    }

    private void build(String request) {
        var sourceDraft = currentDraft();
        if (sourceDraft == null || !StudioWorkspace.read(sourceDraft).has("jdbc")) {
            reply(t("needSource"), false);
            return;
        }
        var built = new StudioProject[1];
        owner.work(t("building"), () -> {
            var jdbc = StudioWorkspace.read(sourceDraft).properties("jdbc");
            var tables = StudioTableImport.tables(owner.runtime, jdbc).path("tables");
            var names = new ArrayList<String>();
            var candidates = new ArrayList<JsonNode>();
            for (var table : tables) {
                if (table.path("display").asText().startsWith("dy_action.")) continue;
                candidates.add(table);
            }
            if (candidates.isEmpty()) return JSON.createObjectNode().put("ok", false).put("message", t("noTables"));
            var mentioned = candidates.stream().filter(table -> mentions(request, table.path("name").asText())
                    || mentions(request, table.path("display").asText())).collect(java.util.stream.Collectors.toList());
            var scope = mentioned.isEmpty() ? candidates : mentioned;
            if (scope.size() > 8) {
                return JSON.createObjectNode().put("ok", false).put("message", t("specifyTables"))
                        .set("tables", JSON.valueToTree(scope.stream().limit(20).map(table -> table.path("display").asText()).collect(java.util.stream.Collectors.toList())));
            }
            String primary = "";
            int connections = -1;
            for (var table : scope) {
                String name = table.path("display").asText();
                var description = StudioTableImport.describeTable(owner.runtime, jdbc, table);
                if (description.path("primaryKey").isEmpty()) continue;
                names.add(name);
                if (description.path("foreignKeys").size() > connections) {
                    primary = name;
                    connections = description.path("foreignKeys").size();
                }
            }
            if (names.isEmpty()) return JSON.createObjectNode().put("ok", false).put("message", t("noKeys"));
            var options = JSON.createObjectNode().put("tables", String.join(",", names)).put("primary", primary);
            try (var tools = new StudioWorkspaceTools(sourceDraft, "", "", owner.runtime, null)) {
                built[0] = tools.buildDraft(options);
            }
            return JSON.createObjectNode().put("ok", true).put("tables", String.join(" · ", names));
        }, false, result -> {
            if (result.has("tables") && result.path("tables").isArray()) {
                var names = new ArrayList<String>();
                result.path("tables").forEach(name -> names.add(name.asText()));
                reply(t("specifyTables") + "\n" + String.join(" · ", names), false);
            } else if (succeeded(result)) {
                prepared = built[0];
                draft = prepared.workspace();
                if (projectHistory != null) owner.adoptAgentDraft(draft, projectHistory.name());
                reply(t("built", result.path("tables").asText()), false);
                offerNext(draft);
                recordVersion(draft, "generated");
            }
        });
    }

    private void graph(String request) {
        StudioProject project = project();
        if (project != null) {
            openGraph(project);
            return;
        }
        var staged = currentDraft();
        if (staged == null) {
            reply(t("needSource"), false);
            return;
        }
        if (!StudioWorkspace.read(staged).has("mapping")) {
            build(request);
            return;
        }
        var created = new StudioProject[1];
        owner.work(t("working"), trace -> {
            var types = owner.agentClient().discover(staged, trace).path("classes");
            if (types.isEmpty()) return JSON.createObjectNode().put("ok", false).put("message", t("noObjects"));
            JsonNode match = types.get(0);
            for (var type : types) {
                if (mentions(request, type.path("label").asText())) { match = type; break; }
            }
            created[0] = StudioProject.readOnly(staged, match.path("label").asText(), match.path("iri").asText());
            return JSON.createObjectNode().put("ok", true);
        }, false, result -> {
            if (succeeded(result)) {
                prepared = created[0];
                openGraph(prepared);
            }
        });
    }

    private void openGraph(StudioProject project) {
        try {
            var connected = owner.agentCredentials(project);
            if (connected != null) {
                prepared = connected;
                reply(t("opened", connected.name()), false);
                if (projectHistory != null) owner.useProject(connected, "ontology");
                else owner.window().openGeneratedGraph(connected);
            }
        } catch (Exception failure) { reply(StudioAgentCli.message(failure), true); }
    }

    private void objects() {
        var project = connectedProject();
        if (project == null) return;
        owner.work(t("working"), trace -> readObjects(project, trace), false, result -> {
            if (!succeeded(result)) return;
            var titles = new ArrayList<String>();
            result.path("rows").forEach(row -> titles.add("• " + row.path("title").asText()));
            reply(titles.isEmpty() ? t("noObjects") : t("objects") + "\n" + String.join("\n", titles), false);
        });
    }

    private ObjectNode readObjects(StudioProject project, StudioRun trace) throws Exception {
        var query = owner.runtime.openWorkspaceQuery();
        try {
            return new StudioObjectReader(owner.runtime, query).page(project.workspace(), project.classIri(),
                    project.titleProperty(), 0, 25, trace);
        } finally { owner.runtime.closeWorkspaceQuery(query); }
    }

    private void validateDraft() {
        var staged = currentDraft();
        if (staged == null) { reply(t("needSource"), false); return; }
        owner.work(t("working"), () -> {
            try (var tools = new StudioWorkspaceTools(staged, "", "", owner.runtime, null)) {
                return tools.run(StudioWorkspaceTools.Tool.VALIDATE, JSON.createObjectNode());
            }
        }, false, result -> {
            if (succeeded(result)) reply(t("valid"), false);
        });
    }

    private void review(String request) {
        var project = connectedProject();
        if (project == null) return;
        if (project.readOnly()) { reply(t("needsAction"), false); return; }
        owner.work(t("working"), trace -> readObjects(project, trace), false, result -> {
            if (!succeeded(result)) return;
            var rows = result.path("rows");
            var matches = new ArrayList<JsonNode>();
            for (var row : rows) {
                String iri = row.path("iri").asText();
                String key = iri.substring(Math.max(iri.lastIndexOf('/'), iri.lastIndexOf('#')) + 1);
                if (mentions(request, key) || mentions(request, row.path("title").asText())) matches.add(row);
            }
            if (matches.size() == 1) reviewTarget(project, matches.get(0), request);
            else {
                var choices = new ArrayList<Choice>();
                rows.forEach(row -> choices.add(new Choice(row.path("title").asText(), row)));
                var chosen = choose(t("chooseObject"), choices, "studio.assistant.object");
                if (chosen != null) reviewTarget(project, chosen, request);
            }
        });
    }

    private void reviewTarget(StudioProject project, JsonNode row, String request) {
        reviewTarget(project, row, request, null);
    }

    private void reviewTarget(StudioProject project, JsonNode row, String request, StudioBusinessSkill skill) {
        String iri = row.path("iri").asText();
        owner.work(t("checkingRules"), trace -> JSON.createObjectNode().put("ok", true)
                .set("suggestions", owner.agentClient().suggestions(project, iri, trace)), false, result -> {
            if (!succeeded(result)) return;
            var choices = new ArrayList<Choice>();
            for (var suggestion : result.path("suggestions")) {
                var type = suggestion.path("actionType");
                String name = type.path("apiName").asText();
                if (!name.isBlank() && (skill == null || skill.action.matches(type))) choices.add(new Choice(name, suggestion));
            }
            if (choices.isEmpty()) { reply(t(skill == null ? "noAction" : "skill.unavailable"), false); return; }
            var matching = choices.stream().filter(item -> mentions(request, item.label)).collect(java.util.stream.Collectors.toList());
            JsonNode selected = matching.size() == 1 ? matching.get(0).value
                    : choices.size() == 1 ? choices.get(0).value : choose(t("chooseAction"), choices, "studio.assistant.action");
            if (selected == null) return;
            if ("BLOCKED".equals(selected.path("status").asText())) {
                reply(selected.path("message").asText(t("blocked")), false);
                return;
            }
            String name = selected.path("actionType").path("apiName").asText();
            var reviewed = skill == null ? project.forObjectAction(project.classIri(), project.objectLabel(), name, name) : project;
            var proposed = (ObjectNode) selected.deepCopy();
            var minutes = MINUTES.matcher(request);
            if (minutes.find()) {
                for (var parameter : proposed.path("actionType").path("parameters")) {
                    String field = parameter.path("name").asText();
                    if (field.equalsIgnoreCase("duration") || field.equalsIgnoreCase("minutes")) {
                        proposed.withObjectProperty("parameters").put(field, Integer.parseInt(minutes.group(1)));
                    }
                }
            }
            reply(t("reviewReady", row.path("title").asText()), false);
            action.open(reviewed, iri, row.path("title").asText(), proposed, receipt -> {
                if (receipt.path("ok").asBoolean()) {
                    String id = receipt.path("executionId").asText();
                    reply(t("receipt", id), false);
                    latestReplyCard.setName("studio.assistant.receipt");
                    var details = button("studio.assistant.receipt.details", t("receiptDetails"), false);
                    details.addActionListener(event -> owner.showHistory(true, id));
                    stacked(latestReplyCard, details, 0);
                    messages.revalidate();
                } else reply(receipt.path("message").asText(t("blocked")), true);
            });
        });
    }

    private void automationHistory() {
        var project = connectedProject();
        if (project == null) return;
        if (project.readOnly()) { reply(t("needsAction"), false); return; }
        owner.work(t("working"), () -> owner.runtime.actionClient(project.endpoint(), project.token())
                .inspect("automation-runs", JSON.createObjectNode().put("limit", 10)), false, result -> {
            if (!succeeded(result)) return;
            var rows = result.path("response");
            if (rows.isObject()) rows = rows.path("executions");
            var lines = new ArrayList<String>();
            for (var row : rows) {
                String id = row.path("executionId").asText(row.path("sourceExecutionId").asText());
                if (!id.isBlank()) lines.add(row.path("status").asText() + " · " + id);
            }
            reply(lines.isEmpty() ? t("noHistory") : t("history") + "\n" + String.join("\n", lines), false);
        });
    }

    private JsonNode choose(String title, List<Choice> options, String component) {
        if (options.isEmpty()) { reply(t("noObjects"), false); return null; }
        var choices = new JComboBox<>(options.toArray(Choice[]::new));
        choices.setName(component);
        if (!owner.confirm(title, choices, component + ".confirm", t("continue"))) return null;
        return ((Choice) choices.getSelectedItem()).value;
    }

    private ObjectNode currentDraft() {
        if (draft != null) return draft.deepCopy();
        var project = project();
        return project == null ? null : project.workspace();
    }

    StudioProject project() {
        if (prepared != null) return prepared;
        if (projectHistory != null) return owner.profile();
        if (draft != null) {
            return draft.has("business") ? new StudioProject(draft, (ObjectNode) draft.path("business"), "") : null;
        }
        return owner.agentProject();
    }

    private StudioProject connectedProject() {
        try {
            var project = project();
            if (project != null) {
                prepared = owner.agentCredentials(project);
                return prepared;
            }
            reply(t("needGraph"), false);
        } catch (Exception failure) { reply(StudioAgentCli.message(failure), true); }
        return null;
    }

    private void openNormal() {
        if (draft == null || projectHistory != null) owner.navigate("setup");
        else owner.window().openAssistedDraft(draft, source.getText());
    }

    private boolean succeeded(ObjectNode result) {
        if (result.path("ok").asBoolean()) return true;
        reply(result.path("message").asText(result.path("response").path("message").asText(t("failure"))), true);
        return false;
    }

    private void reply(String body, boolean error) {
        append(t("role.assistant"), body, error);
        owner.message(error ? t("failure") : t("ready"), error);
    }

    private void offerNext(ObjectNode configuration) {
        String key = nextStep(configuration);
        offer(key, () -> runStep(key));
    }

    private static String nextStep(ObjectNode configuration) {
        var workspace = StudioWorkspace.read(configuration);
        if (workspace.has("jdbc")) return workspace.has("mapping") ? "graph" : "build";
        if (workspace.has("mapping") || workspace.has("ontology")) return "connect";
        return "import";
    }

    private void runStep(String key) {
        switch (key) {
            case "graph": graph(""); break;
            case "build": build(""); break;
            case "connect": openNormal(); break;
            default: chooseSource();
        }
    }

    private void offer(String key, Runnable task) {
        followUp = button("studio.assistant.next." + key, t("start." + key), true);
        followUp.setEnabled(!owner.busy());
        followUp.addActionListener(event -> task.run());
        var next = panel(new FlowLayout(FlowLayout.LEADING, 0, 0), PANEL);
        next.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 0, 0, 0));
        next.add(followUp);
        stacked(latestReplyCard, next, 0);
        messages.revalidate();
    }

    private void append(String speaker, String content, boolean error) {
        if (start != null) {
            messages.remove(start);
            start = null;
            startButtons.clear();
        }
        if (followUp != null) {
            latestReplyCard.remove(followUp.getParent());
            followUp = null;
        }
        boolean assistant = speaker.equals(t("role.assistant"));
        var card = vertical(assistant ? PANEL : BRAND);
        surface(card, 11, 13, assistant ? LINE : ACTIVE);
        stacked(card, label(speaker, 13, Font.BOLD, error ? AMBER : PRIMARY), 4);
        var message = paragraph(content, TEXT);
        message.setFocusable(true);
        if (assistant) {
            if (latestReply != null) latestReply.setName(null);
            latestReply = message;
            latestReplyCard = card;
            latestReply.setName("studio.assistant.reply");
        }
        stacked(card, message, 0);
        var references = StudioWiki.references(content);
        for (var reference : references.subList(0, Math.min(references.size(), 8))) {
            String name = reference.label.length() > 56 ? reference.label.substring(0, 55) + "…" : reference.label;
            var link = quietButton("studio.assistant.wikiLink", "");
            link.putClientProperty("html.disable", true);
            link.setText(name + " ↗");
            link.setToolTipText(reference.target);
            link.addActionListener(event -> openWiki(reference.target, null));
            stacked(card, link, 3);
        }
        if (assistant && !error) {
            var saveNote = quietButton("studio.assistant.saveNote", t("wiki.saveReply"));
            saveNote.addActionListener(event -> openWiki(null, content));
            stacked(card, saveNote, 4);
        }
        stacked(messages, card, 8);
        messages.revalidate();
        javax.swing.SwingUtilities.invokeLater(() -> thread.getVerticalScrollBar().setValue(thread.getVerticalScrollBar().getMaximum()));
    }

    private static boolean mentions(String request, String name) {
        if (name.isBlank()) return false;
        String phrase = request.toLowerCase(Locale.ROOT);
        String term = name.toLowerCase(Locale.ROOT);
        if (term.matches("[a-z0-9_]+")) {
            return Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(term) + "(?![a-z0-9_])").matcher(phrase).find();
        }
        return phrase.contains(term);
    }

    private String t(String key, Object... variables) {
        return String.format(owner.text.locale(), words.getString(key), variables);
    }

    private static final class Choice {
        final String label;
        final JsonNode value;
        Choice(String label, JsonNode value) { this.label = label; this.value = value; }
        @Override public String toString() { return label; }
    }
}

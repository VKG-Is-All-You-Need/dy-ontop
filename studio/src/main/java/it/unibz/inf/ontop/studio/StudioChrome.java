package it.unibz.inf.ontop.studio;

import com.formdev.flatlaf.FlatClientProperties;
import it.unibz.inf.ontop.studio.StudioPreferences.Appearance;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingConstants;
import javax.swing.text.DefaultEditorKit;
import javax.swing.text.JTextComponent;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.net.URI;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioChrome {
    private static final int SHORTCUT = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
    private static final String GUIDE = "https://github.com/VKG-Is-All-You-Need/dy-ontop/blob/dy-ontop/studio/docs/dy-ontop/11-studio.md";
    private final StudioDesktopWindow owner;
    private final Map<String, Command> commands = new LinkedHashMap<>();
    private final Map<String, JButton> navigation = new LinkedHashMap<>();
    private final Map<Appearance, Command> appearanceCommands = new EnumMap<>(Appearance.class);
    private final DefaultListModel<StudioWorkspaceSession> workspaceRows = new DefaultListModel<>();
    private final JList<StudioWorkspaceSession> projects = new JList<>(workspaceRows);
    private final JScrollPane projectScroll = scroll(projects);
    private final JLabel context = label("", 13f, Font.BOLD, TEXT);
    private final JLabel workspace = label("", 12f, Font.PLAIN, MUTED);
    private final JButton appearanceButton = quietButton("studio.appearance", "");
    private boolean updatingProjects;

    StudioChrome(StudioDesktopWindow owner) {
        this.owner = owner;
        navigation("ontology", KeyEvent.VK_1);
        navigation("business", 0);
        navigation("setup", KeyEvent.VK_2);
        navigation("design", KeyEvent.VK_3);
        navigation("agent", KeyEvent.VK_4);
        navigation("assistant", KeyEvent.VK_5);
        navigation("history", KeyEvent.VK_6);
        command("nav.workbench", "nav.source", null, () -> owner.navigate("workbench"));
        navigation("orders", 0);
        navigation("inventory", 0);
        navigation("automation", 0);
        command("open", "menu.open", shortcut(KeyEvent.VK_O), owner::openProject);
        command("new", "menu.newWorkspace", shortcut(KeyEvent.VK_N), owner::newWorkspace);
        command("newAgent", "menu.newAgent", KeyStroke.getKeyStroke(KeyEvent.VK_N, SHORTCUT | InputEvent.SHIFT_DOWN_MASK),
                owner::newAgentWorkspace);
        command("openAgentCli", "menu.openAgentCli", null, owner::openAgentLauncher);
        command("captureForAgent", "ui.capture", KeyStroke.getKeyStroke(KeyEvent.VK_I, SHORTCUT | InputEvent.SHIFT_DOWN_MASK),
                owner::captureForAgent);
        command("businessSkills", "menu.businessSkills", null, owner::showBusinessSkills);
        command("knowledgeExample", "menu.knowledgeExample", null, owner::openKnowledgeExample);
        command("closeTab", "menu.closeTab", shortcut(KeyEvent.VK_W), owner::closeTab);
        command("splitRight", "menu.splitRight", null, owner::splitRight);
        command("splitDown", "menu.splitDown", null, owner::splitDown);
        command("export", "menu.export", KeyStroke.getKeyStroke(KeyEvent.VK_S, SHORTCUT | InputEvent.SHIFT_DOWN_MASK),
                owner::exportWorkspace);
        command("refresh", "menu.refresh", shortcut(KeyEvent.VK_R), owner::refreshWorkQueue);
        command("sidebar", "menu.sidebar", shortcut(KeyEvent.VK_BACK_SLASH), owner::toggleSidebar);
        for (var appearance : Appearance.values()) {
            String key = "appearance." + appearance.name().toLowerCase(Locale.ROOT);
            appearanceCommands.put(appearance, command(key, key, null, () -> owner.setAppearance(appearance)));
        }
        command("drivers", "menu.drivers", null, owner::showDrivers);
        command("aiGraph", "menu.aiGraph", null, owner::aiGraph);
        command("aiAction", "menu.aiAction", null, owner::aiAction);
        command("preferences", "menu.preferences", shortcut(KeyEvent.VK_COMMA), this::showPreferences);
        command("hints", "menu.hints", null, owner::showCurrentHints);
        command("guide", "menu.guide", null, this::openGuide);
        command("updates", "update.menu", null, () -> owner.updates.check(true));
        command("about", "menu.about", null, () -> JOptionPane.showMessageDialog(owner,
                owner.updates.version() + "\n\n" + text("app.about"), text("menu.about"), JOptionPane.INFORMATION_MESSAGE));
        command("exit", "menu.exit", shortcut(KeyEvent.VK_Q), owner::requestClose);
    }

    Map<String, Command> commands() { return java.util.Collections.unmodifiableMap(commands); }

    JMenuBar menuBar() {
        var bar = new JMenuBar();
        bar.setName("studio.menu");
        bar.setBorder(divider(0, 0, 1, 0, LINE));
        var file = menu("file", "new", "newAgent", "open", "export", "closeTab", "preferences");
        file.addSeparator();
        file.add(new JMenuItem(commands.get("exit")));
        bar.add(file);

        var edit = new JMenu(text("menu.edit"));
        edit.setMnemonic(KeyEvent.VK_E);
        edit.add(editorAction("menu.cut", KeyEvent.VK_X, new DefaultEditorKit.CutAction()));
        edit.add(editorAction("menu.copy", KeyEvent.VK_C, new DefaultEditorKit.CopyAction()));
        edit.add(editorAction("menu.paste", KeyEvent.VK_V, new DefaultEditorKit.PasteAction()));
        bar.add(edit);

        var view = menu("view", "nav.ontology", "nav.business", "nav.setup", "nav.design", "nav.history", "refresh", "splitRight", "splitDown");
        view.addSeparator();
        var sidebar = new JCheckBoxMenuItem(commands.get("sidebar"));
        sidebar.setName("studio.menu.sidebar");
        view.add(sidebar);
        var appearance = new JMenu(text("preferences.appearance"));
        appearance.setName("studio.menu.appearance");
        addAppearanceOptions(appearance.getPopupMenu(), "studio.menu.appearance.");
        view.add(appearance);
        view.addSeparator();
        var search = new JMenuItem(text("menu.palette"));
        search.setName("studio.menu.palette");
        search.setAccelerator(shortcut(KeyEvent.VK_K));
        search.addActionListener(event -> showPalette());
        view.add(search);
        bar.add(view);
        bar.add(menu("samples", "nav.orders", "nav.inventory", "nav.automation", "knowledgeExample"));
        bar.add(menu("tools", "openAgentCli", "captureForAgent", "businessSkills", "nav.assistant", "nav.agent", "aiGraph", "aiAction",
                "nav.workbench", "drivers"));
        bar.add(menu("help", "hints", "guide", "updates", "about"));
        return bar;
    }

    JPanel sidebar() {
        var sidebar = panel(new BorderLayout(0, 12), SIDEBAR);
        sidebar.setName("studio.sidebar");
        sidebar.setPreferredSize(new Dimension(225, 0));
        sidebar.setBorder(BorderFactory.createCompoundBorder(divider(0, 0, 0, 1, LINE), pad(14, 12)));

        var head = vertical(SIDEBAR);
        var brand = panel(new BorderLayout(9, 0), SIDEBAR);
        var mark = panel(new GridBagLayout(), BRAND);
        mark.setPreferredSize(new Dimension(34, 34));
        surface(mark, 0, 0, ACTIVE);
        mark.add(new JLabel(StudioIcon.GRAPH.icon(18, PRIMARY)));
        brand.add(mark, BorderLayout.WEST);
        brand.add(label(text("app.title"), 16f, Font.BOLD, TEXT), BorderLayout.CENTER);
        stacked(head, brand, 14);
        var search = button("studio.sidebar.search", "", false);
        search.setLayout(new BorderLayout(5, 0));
        search.setPreferredSize(new Dimension(195, 35));
        search.setMaximumSize(new Dimension(Integer.MAX_VALUE, 35));
        search.getAccessibleContext().setAccessibleName(text("menu.search"));
        search.setToolTipText(text("menu.search") + "  " + shortcutLabel(KeyEvent.VK_K));
        var prompt = label(text("menu.search"), 12.5f, Font.PLAIN, MUTED);
        prompt.setIcon(StudioIcon.SEARCH.icon(14, MUTED));
        prompt.setIconTextGap(7);
        search.add(prompt, BorderLayout.CENTER);
        var key = label(shortcutLabel(KeyEvent.VK_K), 11f, Font.PLAIN, MUTED);
        search.add(key, BorderLayout.EAST);
        search.addActionListener(event -> showPalette());
        stacked(head, search, 16);
        var heading = panel(new BorderLayout(), SIDEBAR);
        heading.add(label(text("sidebar.workspaces"), 12f, Font.BOLD, MUTED), BorderLayout.WEST);
        var add = iconButton("studio.sidebar.newWorkspace", StudioIcon.ADD, text("menu.newWorkspace"));
        background(add, SIDEBAR);
        add.addActionListener(event -> owner.newWorkspace());
        heading.add(add, BorderLayout.EAST);
        stacked(head, heading, 5);
        sidebar.add(head, BorderLayout.NORTH);

        var sections = new ScrollColumn(SIDEBAR);
        projects.setName("studio.sidebar.workspaces");
        projects.getAccessibleContext().setAccessibleName(text("sidebar.workspaces"));
        projects.setFixedCellHeight(34);
        background(projects, SIDEBAR);
        projects.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        var projectIcon = StudioIcon.FOLDER.icon(15, MUTED);
        var activeProjectIcon = StudioIcon.FOLDER.icon(15, PRIMARY);
        projects.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                var profile = (StudioWorkspaceSession) value;
                super.getListCellRendererComponent(list, profile.name(), index, selected, focus);
                setIcon(selected ? activeProjectIcon : projectIcon);
                setIconTextGap(9);
                setBorder(pad(4, 9));
                setToolTipText(profile.name());
                return this;
            }
        });
        projects.addListSelectionListener(event -> {
            var selected = projects.getSelectedValue();
            if (!updatingProjects && !event.getValueIsAdjusting() && selected != null) owner.openWorkspace(selected.id);
        });
        background(projectScroll.getViewport(), SIDEBAR);
        stacked(sections, projectScroll, 13);
        addNavigation(sections, "assistant", "ontology", "business", "design", "history", "setup", "agent");
        stacked(sections, label(text("menu.samples"), 12f, Font.BOLD, MUTED), 7);
        addNavigation(sections, "orders", "inventory", "automation");
        var navigationScroll = scroll(sections);
        background(navigationScroll.getViewport(), SIDEBAR);
        navigationScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sidebar.add(navigationScroll, BorderLayout.CENTER);

        var foot = vertical(SIDEBAR);
        var settings = rowButton("studio.sidebar.preferences", text("menu.preferences"), StudioIcon.SETTINGS);
        settings.addActionListener(event -> commands.get("preferences").go());
        stacked(foot, settings, 0);
        sidebar.add(foot, BorderLayout.SOUTH);
        return sidebar;
    }

    JPanel contextBar() {
        var bar = panel(new BorderLayout(16, 0), PANEL);
        bar.setBorder(BorderFactory.createCompoundBorder(divider(0, 0, 1, 0, LINE), pad(6, 12)));
        context.setName("studio.context");
        var group = panel(new BorderLayout(9, 0), PANEL);
        var toggle = new JToggleButton(commands.get("sidebar"));
        toggle.setText("");
        toggle.setIcon(StudioIcon.SIDEBAR.icon());
        toggle.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        toggle.setName("studio.sidebar.toggle");
        toggle.setToolTipText(text("menu.sidebar") + "  " + shortcutLabel(KeyEvent.VK_BACK_SLASH));
        toggle.getAccessibleContext().setAccessibleName(text("menu.sidebar"));
        group.add(toggle, BorderLayout.WEST);
        var trail = panel(new FlowLayout(FlowLayout.LEADING, 8, 4), PANEL);
        workspace.setIcon(StudioIcon.FOLDER.icon(14, MUTED));
        workspace.setIconTextGap(7);
        trail.add(workspace);
        trail.add(new JLabel(StudioIcon.NEXT.icon(12, MUTED)));
        trail.add(context);
        group.add(trail, BorderLayout.CENTER);
        bar.add(group, BorderLayout.CENTER);
        var utilities = panel(new BorderLayout(12, 0), PANEL);
        var appearanceMenu = new JPopupMenu();
        addAppearanceOptions(appearanceMenu, "studio.appearance.");
        appearanceButton.addActionListener(event -> {
            SwingUtilities.updateComponentTreeUI(appearanceMenu);
            appearanceMenu.show(appearanceButton, Math.min(0, appearanceButton.getWidth() - appearanceMenu.getPreferredSize().width),
                    appearanceButton.getHeight());
        });
        utilities.add(appearanceButton, BorderLayout.EAST);
        bar.add(utilities, BorderLayout.EAST);
        return bar;
    }

    private void addAppearanceOptions(JPopupMenu menu, String prefix) {
        var group = new ButtonGroup();
        appearanceCommands.forEach((mode, command) -> {
            var item = new JRadioButtonMenuItem(command);
            item.setName(prefix + mode.name().toLowerCase(Locale.ROOT));
            group.add(item);
            menu.add(item);
        });
    }

    void syncPreferences() {
        var preferences = owner.preferences();
        commands.get("sidebar").putValue(Action.SELECTED_KEY, preferences.sidebarVisible);
        appearanceCommands.forEach((mode, command) ->
                command.putValue(Action.SELECTED_KEY, mode == preferences.appearance));
        String title = appearanceCommands.get(preferences.appearance).title;
        appearanceButton.setText(title);
        var icon = preferences.appearance == Appearance.DARK ? StudioIcon.MOON
                : preferences.appearance == Appearance.LIGHT ? StudioIcon.SUN : StudioIcon.MONITOR;
        appearanceButton.setIcon(icon.icon(15, MUTED));
        appearanceButton.setIconTextGap(6);
        appearanceButton.setToolTipText(text("preferences.appearance"));
        appearanceButton.getAccessibleContext().setAccessibleName(text("preferences.appearance") + " · " + title);
    }

    void active(String page, String projectName) {
        workspace.setText(projectName);
        workspace.setToolTipText(projectName);
        workspace.setPreferredSize(null);
        var natural = workspace.getPreferredSize();
        workspace.setPreferredSize(new Dimension(Math.min(220, natural.width), natural.height));
        context.setText(page == null ? "" : text(page.equals("workbench") ? "nav.source" : "nav." + page));
        navigation.forEach((id, button) -> {
            boolean selected = id.equals(page);
            background(button, selected ? ACTIVE : SIDEBAR);
            foreground(button, selected ? PRIMARY : TEXT);
            button.setFont(button.getFont().deriveFont(selected ? Font.BOLD : Font.PLAIN));
            button.getAccessibleContext().setAccessibleDescription(selected ? text("sidebar.active") : null);
        });
    }

    void updateWorkspaces(Collection<StudioWorkspaceSession> sessions, UUID active) {
        updatingProjects = true;
        try {
            int index = 0;
            int selected = -1;
            for (var session : sessions) {
                if (index >= workspaceRows.size()) workspaceRows.addElement(session);
                else if (workspaceRows.get(index) != session) workspaceRows.set(index, session);
                if (session.id.equals(active)) selected = index;
                index++;
            }
            while (workspaceRows.size() > index) workspaceRows.remove(workspaceRows.size() - 1);
            projects.setSelectedIndex(selected);
            int height = projects.getFixedCellHeight() * Math.max(1, Math.min(4, index));
            if (projectScroll.getPreferredSize().height != height) {
                projectScroll.setPreferredSize(new Dimension(190, height));
                projectScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
                projectScroll.revalidate();
            }
            if (selected >= 0) projects.ensureIndexIsVisible(selected);
            projects.repaint();
        } finally {
            updatingProjects = false;
        }
    }

    void updateControls(boolean busy) {
        commands.forEach((id, command) -> command.setEnabled(!busy || id.equals("sidebar") || id.startsWith("appearance.")));
        navigation.values().forEach(button -> button.setEnabled(!busy));
    }

    private JMenu menu(String name, String... ids) {
        var menu = new JMenu(text("menu." + name));
        menu.setMnemonic(Character.toUpperCase(name.charAt(0)));
        for (String id : ids) {
            var item = new JMenuItem(commands.get(id));
            item.setName("studio.menu." + id);
            menu.add(item);
        }
        return menu;
    }

    private JMenuItem editorAction(String key, int shortcutKey, javax.swing.Action editor) {
        var item = new JMenuItem(text(key));
        item.setAccelerator(shortcut(shortcutKey));
        item.addActionListener(event -> {
            var target = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
            if (target instanceof JTextComponent) editor.actionPerformed(new ActionEvent(target, event.getID(), key));
        });
        return item;
    }

    private void navigation(String page, int key) {
        var command = command("nav." + page, "nav." + page, key == 0 ? null : shortcut(key), () -> owner.navigate(page));
        var button = rowButton("studio.nav." + page, command.title, StudioIcon.view(page));
        button.getAccessibleContext().setAccessibleName(command.title);
        if (key != 0) button.setToolTipText(command.title + "  " + shortcutLabel(key));
        button.addActionListener(event -> command.go());
        navigation.put(page, button);
    }

    private void addNavigation(JPanel group, String... pages) {
        for (String page : pages) stacked(group, navigation.get(page), 3);
        group.add(Box.createVerticalStrut(12));
    }

    private static JButton rowButton(String name, String title, StudioIcon icon) {
        var button = new JButton(title);
        button.setName(name);
        button.setHorizontalAlignment(SwingConstants.LEADING);
        button.setIcon(icon.icon());
        button.setIconTextGap(9);
        background(button, SIDEBAR);
        foreground(button, TEXT);
        button.putClientProperty(FlatClientProperties.STYLE_CLASS, "studioNavigation");
        button.setMaximumSize(new Dimension(Integer.MAX_VALUE, 33));
        return button;
    }

    private Command command(String id, String key, KeyStroke accelerator, Runnable run) {
        var command = new Command(text(key), accelerator, run);
        commands.put(id, command);
        return command;
    }

    private void showPalette() {
        if (owner.busy()) return;
        StudioCommandPalette.show(owner, text("menu.palette"), text("palette.search"), text("palette.empty"), commands.values());
    }

    private void showPreferences() {
        var current = owner.preferences();
        var appearance = new JComboBox<>(appearanceCommands.values().stream().map(command -> command.title).toArray(String[]::new));
        appearance.setName("studio.preferences.appearance");
        appearance.setSelectedIndex(current.appearance.ordinal());
        var language = new JComboBox<>(new String[]{text("preferences.system"), "English", "简体中文"});
        language.setName("studio.preferences.language");
        language.setSelectedIndex(current.language.ordinal());
        var restore = new JCheckBox(text("preferences.restore"), current.reopenWorkspace);
        restore.setName("studio.preferences.restore");
        var showAll = new JCheckBox(text("preferences.all"), current.showAllObjects);
        showAll.setName("studio.preferences.all");
        var updates = new JCheckBox(text("update.automatic"), current.checkUpdates);
        updates.setName("studio.preferences.checkUpdates");
        var body = vertical(PANEL);
        stacked(body, label(text("preferences.interface"), 16f, Font.BOLD, TEXT), 9);
        var appearanceCaption = label(text("preferences.appearance"), 13f, Font.PLAIN, TEXT);
        appearanceCaption.setLabelFor(appearance);
        stacked(body, appearanceCaption, 4);
        stacked(body, appearance, 11);
        var caption = label(text("preferences.language"), 13f, Font.PLAIN, TEXT);
        caption.setLabelFor(language);
        stacked(body, caption, 4);
        stacked(body, language, 6);
        stacked(body, label(text("preferences.restart"), 12f, Font.PLAIN, MUTED), 16);
        stacked(body, label(text("sidebar.workspace"), 16f, Font.BOLD, TEXT), 7);
        stacked(body, restore, 5);
        stacked(body, showAll, 12);
        stacked(body, updates, 0);
        if (owner.confirm(text("menu.preferences"), body, "studio.preferences.save", text("preferences.save"))) {
            owner.savePreferences(current.withInterface(StudioPreferences.Language.values()[language.getSelectedIndex()],
                    Appearance.values()[appearance.getSelectedIndex()], restore.isSelected(), showAll.isSelected(), updates.isSelected()));
        }
    }

    private void openGuide() {
        try {
            Desktop.getDesktop().browse(URI.create(GUIDE));
        } catch (Exception e) {
            owner.message(text("menu.guideFailed"), true);
        }
    }

    private String text(String key) { return owner.text.get(key); }

    private static KeyStroke shortcut(int key) { return KeyStroke.getKeyStroke(key, SHORTCUT); }

    private static String shortcutLabel(int key) {
        return (SHORTCUT == InputEvent.META_DOWN_MASK ? "⌘" : "Ctrl+") + KeyEvent.getKeyText(key);
    }

    static final class Command extends AbstractAction {
        final String title;
        private final Runnable operation;

        Command(String title, KeyStroke accelerator, Runnable operation) {
            super(title);
            this.title = title;
            this.operation = operation;
            putValue(ACCELERATOR_KEY, accelerator);
        }

        void go() { if (isEnabled()) operation.run(); }
        @Override public void actionPerformed(ActionEvent event) { go(); }
        @Override public String toString() { return title; }
    }
}

package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;

import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.ResourceBundle;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioWikiDialog extends JDialog {
    private final StudioDesktopWindow window;
    private final Path project;
    private final ResourceBundle words;
    private final DefaultListModel<String> notes = new DefaultListModel<>();
    private final JList<String> list = new JList<>(notes);
    private final JTextField title = new JTextField();
    private final JTextArea body = new JTextArea(16, 40);
    private final JPanel references = vertical(PANEL);
    private final JLabel status = label("", 12f, Font.PLAIN, MUTED);
    private String revision = "new";
    private String savedTitle = "";
    private String savedBody = "";
    private boolean loading;

    StudioWikiDialog(StudioDesktopWindow window, Path project, ResourceBundle words, Consumer<String> mention) {
        super(window, words.getString("wiki.title"), true);
        this.window = window;
        this.project = project;
        this.words = words;
        setName("studio.wiki");
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) { if (canLeave()) dispose(); }
        });

        var content = panel(new BorderLayout(14, 12), BASE);
        content.setBorder(pad(16, 18));
        var left = panel(new BorderLayout(0, 6), BASE);
        left.setPreferredSize(new Dimension(185, 0));
        left.add(label(t("wiki.notes"), 13f, Font.BOLD, TEXT), BorderLayout.NORTH);
        list.setName("studio.wiki.notes");
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.addListSelectionListener(event -> {
            if (!loading && !event.getValueIsAdjusting() && list.getSelectedValue() != null) {
                if (canLeave()) load(list.getSelectedValue());
                else select(savedTitle);
            }
        });
        left.add(scroll(list), BorderLayout.CENTER);
        left.add(control("new", false, () -> { if (canLeave()) reset("", "", ""); }), BorderLayout.SOUTH);
        content.add(left, BorderLayout.WEST);

        var editor = panel(new BorderLayout(0, 8), BASE);
        title.setName("studio.wiki.title");
        title.getAccessibleContext().setAccessibleName(t("wiki.name"));
        var field = label(t("wiki.name"), 13f, Font.BOLD, TEXT);
        field.setLabelFor(title);
        var heading = vertical(BASE);
        stacked(heading, field, 4);
        stacked(heading, title, 0);
        editor.add(heading, BorderLayout.NORTH);
        body.setName("studio.wiki.markdown");
        body.getAccessibleContext().setAccessibleName(t("wiki.body"));
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        body.setBorder(pad(8, 10));
        editor.add(scroll(body), BorderLayout.CENTER);
        editor.add(paragraph(t("wiki.linkHelp"), MUTED), BorderLayout.SOUTH);
        content.add(editor, BorderLayout.CENTER);

        var links = scroll(references);
        links.setPreferredSize(new Dimension(190, 0));
        content.add(links, BorderLayout.EAST);
        var footer = panel(new BorderLayout(8, 0), BASE);
        footer.add(status, BorderLayout.CENTER);
        var buttons = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0), BASE);
        buttons.add(control("close", false, () -> { if (canLeave()) dispose(); }));
        buttons.add(control("mention", false, () -> {
            if (title.getText().isBlank()) { title.requestFocusInWindow(); return; }
            if ((dirty() || revision.equals("new")) && !save()) return;
            mention.accept(savedTitle);
            dispose();
        }));
        buttons.add(control("save", true, this::save));
        footer.add(buttons, BorderLayout.EAST);
        content.add(footer, BorderLayout.SOUTH);
        setContentPane(content);
        setMinimumSize(new Dimension(700, 430));
        setSize(900, 545);
        setLocationRelativeTo(window);
    }

    void open(String note, String quote) {
        refresh();
        if (quote != null) reset("", quote, "");
        else if (note != null) load(note);
        else if (!notes.isEmpty()) load(notes.get(0));
        else reset("", "", "");
        setVisible(true);
    }

    private void refresh() {
        try {
            var existing = StudioWiki.list(project).path("notes");
            loading = true;
            notes.clear();
            existing.forEach(note -> notes.addElement(note.path("title").asText()));
        } catch (Exception failure) {
            failed(failure);
        } finally {
            loading = false;
        }
    }

    private boolean save() {
        try {
            var result = StudioWiki.save(project, title.getText(), body.getText(), revision);
            refresh();
            load(result.path("title").asText());
            status.setText(t("wiki.saved"));
            return true;
        } catch (Exception failure) {
            failed(failure);
            return false;
        }
    }

    private void load(String note) {
        try {
            var data = StudioWiki.read(project, note);
            if (!data.path("ok").asBoolean()) { reset(note, "", t("wiki.missing")); return; }
            savedTitle = data.path("title").asText();
            savedBody = data.path("markdown").asText();
            revision = data.path("revision").asText();
            title.setText(savedTitle);
            title.setEditable(false);
            body.setText(savedBody);
            body.setCaretPosition(0);
            status.setText("");
            select(savedTitle);
            showLinks(data.path("links"), data.path("backlinks"));
        } catch (Exception failure) {
            select(savedTitle);
            failed(failure);
        }
    }

    private void reset(String note, String quote, String message) {
        savedTitle = note;
        savedBody = "";
        revision = "new";
        title.setEditable(true);
        title.setText(note);
        body.setText(quote);
        body.setCaretPosition(0);
        select(null);
        showLinks(null, null);
        status.setText(message);
    }

    private void showLinks(JsonNode links, JsonNode backlinks) {
        references.removeAll();
        references.setBorder(pad(8, 10));
        stacked(references, label(t("wiki.outgoing"), 13f, Font.BOLD, TEXT), 6);
        if (links != null) links.forEach(link -> jump(link.path("title").asText(), link.path("label").asText()));
        stacked(references, label(t("wiki.backlinks"), 13f, Font.BOLD, TEXT), 6);
        if (backlinks != null) backlinks.forEach(link -> jump(link.asText(), link.asText()));
        references.revalidate();
        references.repaint();
    }

    private void jump(String target, String caption) {
        var link = quietButton("studio.wiki.link", "");
        link.putClientProperty("html.disable", true);
        link.setText(caption.length() > 23 ? caption.substring(0, 22) + "…" : caption);
        link.setToolTipText(target);
        link.addActionListener(event -> { if (canLeave()) load(target); });
        stacked(references, link, 4);
    }

    private boolean dirty() { return !title.getText().equals(savedTitle) || !body.getText().equals(savedBody); }
    private boolean canLeave() {
        return !dirty() || window.confirm(t("wiki.discard"), paragraph(t("wiki.unsaved"), TEXT), "studio.wiki.discard", t("wiki.discard"));
    }

    private void select(String name) {
        loading = true;
        list.setSelectedValue(name, true);
        loading = false;
    }

    private JButton control(String id, boolean primary, Runnable run) {
        var button = button("studio.wiki." + id, t("wiki." + id), primary);
        button.addActionListener(event -> run.run());
        return button;
    }

    private void failed(Exception failure) { status.setText(StudioAgentCli.message(failure)); }
    private String t(String key) { return words.getString(key); }
}

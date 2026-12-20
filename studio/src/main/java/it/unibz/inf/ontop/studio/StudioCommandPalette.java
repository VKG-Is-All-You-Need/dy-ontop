package it.unibz.inf.ontop.studio;

import javax.swing.AbstractAction;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioCommandPalette {
    // Adapted from Orca's MIT-licensed palette query normalization. The palette only needs folded text, not match offsets.
    private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final int MAX_QUERY_TERMS = 16;

    private StudioCommandPalette() {}

    static void show(StudioDesktopWindow owner, String title, String fieldLabel, String emptyLabel,
                     Collection<StudioChrome.Command> commands) {
        var dialog = new JDialog(owner, title, true);
        dialog.setName("studio.palette");
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        var body = panel(new BorderLayout(0, 9), PANEL);
        body.setBorder(pad(12, 14));
        var input = new JTextField(36);
        input.setName("studio.palette.query");
        input.putClientProperty("JTextField.placeholderText", fieldLabel);
        input.getAccessibleContext().setAccessibleName(fieldLabel);
        body.add(input, BorderLayout.NORTH);

        var model = new DefaultListModel<StudioChrome.Command>();
        var matches = new JList<>(model);
        matches.setName("studio.palette.results");
        matches.setFixedCellHeight(34);
        matches.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        matches.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                setBorder(pad(5, 10));
                return this;
            }
        });
        var empty = label(emptyLabel, 12f, Font.PLAIN, MUTED);
        body.add(scroll(matches), BorderLayout.CENTER);
        body.add(empty, BorderLayout.SOUTH);

        Runnable filter = () -> {
            model.clear();
            var terms = Arrays.stream(fold(input.getText()).split(" ")).distinct().limit(MAX_QUERY_TERMS + 1).toArray(String[]::new);
            if (terms.length <= MAX_QUERY_TERMS) {
                for (var command : commands) {
                    String candidate = fold(command.title);
                    if (command.isEnabled() && Arrays.stream(terms).allMatch(candidate::contains)) model.addElement(command);
                }
            }
            empty.setVisible(model.isEmpty());
            if (!model.isEmpty()) matches.setSelectedIndex(0);
        };
        input.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { filter.run(); }
            @Override public void removeUpdate(DocumentEvent event) { filter.run(); }
            @Override public void changedUpdate(DocumentEvent event) { filter.run(); }
        });
        Runnable runSelected = () -> {
            var command = matches.getSelectedValue();
            if (command != null) {
                dialog.dispose();
                command.go();
            }
        };
        matches.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int row = matches.locationToIndex(event.getPoint());
                if (event.getClickCount() == 2 && row >= 0 && matches.getCellBounds(row, row).contains(event.getPoint())) runSelected.run();
            }
        });
        input.addActionListener(event -> runSelected.run());
        bind(matches, JComponent.WHEN_FOCUSED, KeyEvent.VK_ENTER, "run", runSelected);
        bind(input, JComponent.WHEN_FOCUSED, KeyEvent.VK_DOWN, "next", () -> move(matches, 1));
        bind(input, JComponent.WHEN_FOCUSED, KeyEvent.VK_UP, "previous", () -> move(matches, -1));
        bind(dialog.getRootPane(), JComponent.WHEN_IN_FOCUSED_WINDOW, KeyEvent.VK_ESCAPE, "close", dialog::dispose);

        filter.run();
        body.setPreferredSize(new Dimension(520, 369));
        dialog.setContentPane(body);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private static String fold(String input) {
        return SPACES.matcher(Normalizer.normalize(input, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    private static void move(JList<?> matches, int offset) {
        if (matches.getModel().getSize() == 0) return;
        int next = Math.max(0, Math.min(matches.getModel().getSize() - 1, matches.getSelectedIndex() + offset));
        matches.setSelectedIndex(next);
        matches.ensureIndexIsVisible(next);
    }

    private static void bind(JComponent component, int scope, int key, String name, Runnable run) {
        component.getInputMap(scope).put(KeyStroke.getKeyStroke(key, 0), name);
        component.getActionMap().put(name, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { run.run(); }
        });
    }
}

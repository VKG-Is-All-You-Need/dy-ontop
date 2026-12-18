package it.unibz.inf.ontop.studio;

import com.formdev.flatlaf.FlatDarkLaf;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.Theme;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.UIManager;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.LayoutManager;
import java.io.IOException;
import java.util.Map;

final class StudioLook {
    // Orca dark theme tokens (MIT). See third-party/ORCA-LICENSE.txt.
    static final Color BASE = new Color(0x0A0A0A);
    static final Color PANEL = new Color(0x171717);
    static final Color INSET = new Color(0x1E1E1E);
    static final Color SIDEBAR = new Color(0x2A2A2A);
    static final Color ACTIVE = new Color(0x353535);
    static final Color LINE = new Color(0x303030);
    static final Color TEXT = new Color(0xF0F0F0);
    static final Color MUTED = new Color(0xACACAC);
    static final Color MINT = new Color(0x6DE7C6);
    static final Color BLUE = new Color(0x94B9FF);
    static final Color AMBER = new Color(0xFFD082);
    static final Color RED = new Color(0xFF9AA6);
    static final Font CODE = new Font(Font.MONOSPACED, Font.PLAIN, 14);

    private StudioLook() {}

    static void install() {
        FlatDarkLaf.setup();
        Map.ofEntries(
                Map.entry("Component.arc", 10), Map.entry("Button.arc", 10), Map.entry("ScrollBar.width", 11),
                Map.entry("defaultFont", UIManager.getFont("Label.font").deriveFont(14f)),
                Map.entry("Component.focusColor", BLUE), Map.entry("Panel.background", PANEL),
                Map.entry("Label.foreground", TEXT), Map.entry("Table.background", INSET),
                Map.entry("Table.alternateRowColor", PANEL), Map.entry("Table.selectionBackground", ACTIVE),
                Map.entry("TableHeader.background", PANEL), Map.entry("TableHeader.foreground", MUTED),
                Map.entry("List.background", PANEL), Map.entry("List.selectionBackground", ACTIVE),
                Map.entry("TabbedPane.underlineColor", MINT), Map.entry("TabbedPane.selectedBackground", PANEL),
                Map.entry("ProgressBar.foreground", MINT), Map.entry("TextComponent.arc", 8)
        ).forEach(UIManager::put);
    }

    static JPanel panel(LayoutManager layout, Color fill) {
        var panel = new JPanel(layout);
        panel.setBackground(fill);
        return panel;
    }

    static JLabel label(String value, float size, int weight, Color foreground) {
        var label = new JLabel(value);
        label.putClientProperty("html.disable", true);
        label.setFont(label.getFont().deriveFont(weight, size));
        label.setForeground(foreground);
        return label;
    }

    static JButton button(String name, String title, boolean primary) {
        var button = new JButton(title);
        button.setName(name);
        if (primary) {
            button.putClientProperty("FlatLaf.style", "background: #6DE7C6; foreground: #0B2023; hoverBackground: #A5F1DB; focusedBackground: #83ECCD; pressedBackground: #57C9AD; disabledBackground: #2B4242; disabledText: #A3BBB9");
            button.setFont(button.getFont().deriveFont(Font.BOLD));
        } else {
            button.putClientProperty("FlatLaf.style", "background: #262626; hoverBackground: #353535");
        }
        return button;
    }

    static RSyntaxTextArea editor(boolean editable) {
        var area = new RSyntaxTextArea();
        try (var theme = RSyntaxTextArea.class.getResourceAsStream("/org/fife/ui/rsyntaxtextarea/themes/dark.xml")) {
            if (theme != null) Theme.load(theme).apply(area);
        } catch (IOException e) {
            System.err.println("Studio could not load its source editor colors");
        }
        area.setEditable(editable);
        area.setFont(CODE);
        area.setForeground(TEXT);
        area.setBackground(INSET);
        area.setCaretColor(MINT);
        area.setSelectionColor(ACTIVE);
        area.setCurrentLineHighlightColor(new Color(0x262626));
        area.setTabsEmulated(true);
        area.setTabSize(2);
        area.setAntiAliasingEnabled(true);
        return area;
    }

    static JTextArea paragraph(String text, Color color) {
        var area = new JTextArea(text);
        area.setFont(UIManager.getFont("Label.font"));
        area.setOpaque(false);
        area.setForeground(color);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFocusable(false);
        return area;
    }

    static JScrollPane scroll(JComponent view) {
        var pane = new JScrollPane(view);
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.getViewport().setBackground(INSET);
        pane.getVerticalScrollBar().setUnitIncrement(20);
        return pane;
    }

    static Border pad(int vertical, int horizontal) {
        return BorderFactory.createEmptyBorder(vertical, horizontal, vertical, horizontal);
    }

    static Border outline(int vertical, int horizontal) {
        return BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE, 1, true), pad(vertical, horizontal));
    }

    static Dimension minWidth(int width) { return new Dimension(width, 0); }
}

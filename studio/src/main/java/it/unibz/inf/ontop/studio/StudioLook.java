package it.unibz.inf.ontop.studio;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.Theme;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioLook {
    enum Tone {
        BASE(0xF5F7FA, 0x151B23),
        PANEL(0xFFFFFF, 0x202934),
        INSET(0xF7F9FC, 0x19222C),
        SIDEBAR(0xE9EDF3, 0x1A232D),
        ACTIVE(0xDDEBE7, 0x29403F),
        LINE(0xD6DFE8, 0x33414F),
        TEXT(0x182637, 0xEAF1F7),
        MUTED(0x4D6176, 0xA6B5C5),
        ACCENT(0x116B58, 0x78DFC1),
        ACCENT_TEXT(0xFFFFFF, 0x122B28),
        ACCENT_HOVER(0x0C5A4B, 0x9CE9D2),
        ACCENT_PRESSED(0x084A3F, 0x65C4AA),
        BLUE(0x235CAF, 0xA9BFFF),
        VIOLET(0x69449E, 0xD9BEFF),
        AMBER(0x814600, 0xFFD082),
        RED(0xA83142, 0xFFADB7),
        RECEIPT(0xE3F3ED, 0x203D36),
        EDGE(0x647A91, 0x8EA9C0);

        private final Color light;
        private final Color dark;

        Tone(int light, int dark) {
            this.light = new Color(light);
            this.dark = new Color(dark);
        }

        Color color() { return FlatLaf.isLafDark() ? dark : light; }
    }

    private static final String FOREGROUND = "studio.foreground";
    private static final String BACKGROUND = "studio.background";
    static final Font CODE = new Font(Font.MONOSPACED, Font.PLAIN, 14);

    private StudioLook() {}

    static StudioPreferences.Appearance systemAppearance() {
        var os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.startsWith("mac")) {
            return platformSetting(List.of("/usr/bin/defaults", "read", "-g", "AppleInterfaceStyle")).equals("dark")
                    ? StudioPreferences.Appearance.DARK : StudioPreferences.Appearance.LIGHT;
        }
        if (os.startsWith("windows")) {
            String system = System.getenv("SystemRoot");
            if (system == null || system.isBlank()) return StudioPreferences.Appearance.LIGHT;
            String value = platformSetting(List.of(Path.of(system, "System32", "reg.exe").toString(), "query",
                    "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme"));
            return value.contains("appsuselighttheme") && value.endsWith("0x0")
                    ? StudioPreferences.Appearance.DARK : StudioPreferences.Appearance.LIGHT;
        }
        if (os.contains("linux")) {
            String value = platformSetting(List.of("gsettings", "get", "org.gnome.desktop.interface", "color-scheme"));
            if (value.contains("prefer-dark")) return StudioPreferences.Appearance.DARK;
        }
        return StudioPreferences.Appearance.LIGHT;
    }

    private static String platformSetting(List<String> command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (process.waitFor(500, TimeUnit.MILLISECONDS) && process.exitValue() == 0) {
                try (var output = process.getInputStream()) {
                    return new String(output.readNBytes(4096), StandardCharsets.UTF_8).strip().toLowerCase(Locale.ROOT);
                }
            }
        } catch (IOException ignored) {
            // The platform or desktop may not expose an appearance setting.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
        return "";
    }

    static boolean isDark() { return FlatLaf.isLafDark(); }

    static void install(StudioPreferences.Appearance appearance) {
        if (appearance == StudioPreferences.Appearance.DARK) FlatDarkLaf.setup();
        else FlatLightLaf.setup();
        Map.ofEntries(
                Map.entry("Component.arc", 8), Map.entry("Button.arc", 8), Map.entry("ScrollBar.width", 10),
                Map.entry("Component.focusColor", BLUE.color()), Map.entry("Component.borderColor", LINE.color()),
                Map.entry("Panel.background", PANEL.color()), Map.entry("Label.foreground", TEXT.color()),
                Map.entry("MenuBar.background", SIDEBAR.color()),
                Map.entry("Button.background", PANEL.color()), Map.entry("Button.hoverBackground", INSET.color()),
                Map.entry("Button.foreground", TEXT.color()),
                Map.entry("ToggleButton.background", PANEL.color()), Map.entry("ToggleButton.foreground", TEXT.color()),
                Map.entry("ToggleButton.selectedBackground", ACTIVE.color()), Map.entry("ToggleButton.selectedForeground", TEXT.color()),
                Map.entry("TextField.background", PANEL.color()), Map.entry("TextField.inactiveBackground", INSET.color()),
                Map.entry("ComboBox.background", PANEL.color()),
                Map.entry("Table.background", PANEL.color()), Map.entry("Table.alternateRowColor", INSET.color()),
                Map.entry("Table.selectionBackground", ACTIVE.color()), Map.entry("Table.selectionForeground", TEXT.color()),
                Map.entry("Table.selectionInactiveBackground", ACTIVE.color()),
                Map.entry("Table.selectionInactiveForeground", TEXT.color()),
                Map.entry("TableHeader.background", INSET.color()), Map.entry("TableHeader.foreground", MUTED.color()),
                Map.entry("List.background", PANEL.color()), Map.entry("List.selectionBackground", ACTIVE.color()),
                Map.entry("List.selectionForeground", TEXT.color()),
                Map.entry("List.selectionInactiveBackground", ACTIVE.color()),
                Map.entry("List.selectionInactiveForeground", TEXT.color()),
                Map.entry("TabbedPane.background", INSET.color()), Map.entry("TabbedPane.underlineColor", ACCENT.color()),
                Map.entry("TabbedPane.selectedBackground", PANEL.color()),
                Map.entry("ProgressBar.foreground", ACCENT.color()), Map.entry("TextComponent.arc", 8),
                Map.entry("[style]Button.studioPrimary", Map.of(
                        "background", ACCENT.color(), "foreground", ACCENT_TEXT.color(),
                        "hoverBackground", ACCENT_HOVER.color(), "focusedBackground", ACCENT_HOVER.color(),
                        "pressedBackground", ACCENT_PRESSED.color(),
                        "disabledBackground", INSET.color(), "disabledText", MUTED.color())),
                Map.entry("[style]Button.studioNavigation", Map.of(
                        "arc", 8, "borderWidth", 0, "focusWidth", 1, "hoverBackground", ACTIVE.color()))
        ).forEach((key, value) -> UIManager.getLookAndFeelDefaults().put(key,
                value instanceof Color ? new ColorUIResource((Color) value) : value));
        UIManager.put("defaultFont", new FontUIResource(
                UIManager.getLookAndFeelDefaults().getFont("defaultFont").deriveFont(14f)));
    }

    static void repaintWithTheme(Component root) {
        SwingUtilities.updateComponentTreeUI(root);
        applyColors(root);
        root.repaint();
    }

    private static void applyColors(Component component) {
        if (component instanceof JComponent) {
            var control = (JComponent) component;
            if (control.getClientProperty(BACKGROUND) instanceof Tone) {
                control.setBackground(((Tone) control.getClientProperty(BACKGROUND)).color());
            }
            if (control.getClientProperty(FOREGROUND) instanceof Tone) {
                control.setForeground(((Tone) control.getClientProperty(FOREGROUND)).color());
            }
            if (control instanceof RSyntaxTextArea) editorColors((RSyntaxTextArea) control);
            if (control instanceof StudioGraphCanvas) ((StudioGraphCanvas) control).applyTheme();
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) applyColors(child);
        }
    }

    static void background(JComponent component, Tone fill) {
        component.putClientProperty(BACKGROUND, fill);
        component.setBackground(fill.color());
    }

    static void foreground(JComponent component, Tone tone) {
        component.putClientProperty(FOREGROUND, tone);
        component.setForeground(tone.color());
    }

    static JPanel panel(LayoutManager layout, Tone fill) {
        var panel = new JPanel(layout);
        background(panel, fill);
        return panel;
    }

    static JLabel label(String value, float size, int weight, Tone tone) {
        var label = new JLabel(value);
        label.putClientProperty("html.disable", true);
        label.setFont(label.getFont().deriveFont(weight, size));
        foreground(label, tone);
        return label;
    }

    static JButton button(String name, String title, boolean primary) {
        var button = new JButton(title);
        button.setName(name);
        if (primary) {
            button.putClientProperty(FlatClientProperties.STYLE_CLASS, "studioPrimary");
            button.setFont(button.getFont().deriveFont(Font.BOLD));
        }
        return button;
    }

    static RSyntaxTextArea editor(boolean editable) {
        var area = new RSyntaxTextArea();
        editorColors(area);
        area.setEditable(editable);
        area.setTabsEmulated(true);
        area.setTabSize(2);
        area.setAntiAliasingEnabled(true);
        return area;
    }

    private static void editorColors(RSyntaxTextArea area) {
        String scheme = FlatLaf.isLafDark() ? "dark.xml" : "default.xml";
        try (var theme = RSyntaxTextArea.class.getResourceAsStream("/org/fife/ui/rsyntaxtextarea/themes/" + scheme)) {
            if (theme != null) Theme.load(theme, CODE).apply(area);
        } catch (IOException e) {
            System.err.println("Studio could not load its source editor colors");
        }
        area.setFont(CODE);
        area.setForeground(TEXT.color());
        area.setBackground(INSET.color());
        area.setCaretColor(ACCENT.color());
        area.setSelectionColor(ACTIVE.color());
        area.setCurrentLineHighlightColor(PANEL.color());
    }

    static JTextArea paragraph(String text, Tone color) {
        var area = new JTextArea(text);
        area.setFont(UIManager.getFont("Label.font"));
        area.setOpaque(false);
        foreground(area, color);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFocusable(false);
        return area;
    }

    static JScrollPane scroll(JComponent view) {
        var pane = new JScrollPane(view);
        pane.setBorder(BorderFactory.createEmptyBorder());
        background(pane.getViewport(), INSET);
        pane.getVerticalScrollBar().setUnitIncrement(20);
        return pane;
    }

    static final class ScrollColumn extends JPanel implements Scrollable {
        ScrollColumn(Tone tone) {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            background(this, tone);
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 20; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(20, visible.height - 20);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    static Border pad(int vertical, int horizontal) {
        return BorderFactory.createEmptyBorder(vertical, horizontal, vertical, horizontal);
    }

    static Border outline(int vertical, int horizontal) {
        return outline(vertical, horizontal, LINE);
    }

    static Border outline(int vertical, int horizontal, Tone color) {
        return BorderFactory.createCompoundBorder(themedBorder(new Insets(1, 1, 1, 1), color, true),
                pad(vertical, horizontal));
    }

    static Border divider(int top, int left, int bottom, int right, Tone color) {
        return themedBorder(new Insets(top, left, bottom, right), color, false);
    }

    private static Border themedBorder(Insets edges, Tone color, boolean rounded) {
        return new AbstractBorder() {
            @Override public Insets getBorderInsets(Component component, Insets target) {
                target.set(edges.top, edges.left, edges.bottom, edges.right);
                return target;
            }

            @Override public void paintBorder(Component component, Graphics graphics, int x, int y, int w, int h) {
                Border border = rounded ? BorderFactory.createLineBorder(color.color(), 1, true)
                        : BorderFactory.createMatteBorder(edges.top, edges.left, edges.bottom, edges.right, color.color());
                border.paintBorder(component, graphics, x, y, w, h);
            }
        };
    }

    static Dimension minWidth(int width) { return new Dimension(width, 0); }
}

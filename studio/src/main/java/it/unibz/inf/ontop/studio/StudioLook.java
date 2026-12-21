package it.unibz.inf.ontop.studio;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.ui.FlatLineBorder;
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
        BASE(0xF8F9FD, 0x111520),
        PANEL(0xFFFFFF, 0x1A202D),
        INSET(0xF2F4FA, 0x151A27),
        SIDEBAR(0xF0F2F8, 0x151A25),
        ACTIVE(0xEAE6FF, 0x302951),
        LINE(0xDFE3EE, 0x2C3445),
        SCROLL_THUMB(0xBEC7D8, 0x45536C),
        TEXT(0x192135, 0xEDF0FA),
        MUTED(0x556279, 0xA9B3C8),
        BRAND(0xF1EDFF, 0x24203B),
        PRIMARY(0x5A42C8, 0xB4A5FF),
        PRIMARY_TEXT(0xFFFFFF, 0x1E1444),
        PRIMARY_HOVER(0x4E36B5, 0xCABFFF),
        PRIMARY_PRESSED(0x432D9D, 0xA491F4),
        ACCENT(0x13705B, 0x82DCBA),
        BLUE(0x235CAF, 0xA9BFFF),
        VIOLET(0x69449E, 0xD9BEFF),
        AMBER(0x814600, 0xFFD082),
        RED(0xA83142, 0xFFADB7),
        RECEIPT(0xE8F6F0, 0x192F2B),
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
                Map.entry("Component.arc", 10), Map.entry("Button.arc", 10), Map.entry("ScrollBar.width", 9),
                Map.entry("Component.focusColor", PRIMARY.color()), Map.entry("Component.borderColor", LINE.color()),
                Map.entry("Panel.background", PANEL.color()), Map.entry("Label.foreground", TEXT.color()),
                Map.entry("MenuBar.background", SIDEBAR.color()),
                Map.entry("Button.background", PANEL.color()), Map.entry("Button.hoverBackground", INSET.color()),
                Map.entry("Button.foreground", TEXT.color()), Map.entry("Button.borderColor", LINE.color()),
                Map.entry("Button.disabledBorderColor", LINE.color()), Map.entry("Button.focusedBorderColor", PRIMARY.color()),
                Map.entry("Button.margin", new Insets(4, 11, 4, 11)),
                Map.entry("Button.toolbar.hoverBackground", ACTIVE.color()), Map.entry("Button.toolbar.pressedBackground", ACTIVE.color()),
                Map.entry("ToggleButton.background", PANEL.color()), Map.entry("ToggleButton.foreground", TEXT.color()),
                Map.entry("ToggleButton.selectedBackground", ACTIVE.color()), Map.entry("ToggleButton.selectedForeground", PRIMARY.color()),
                Map.entry("ToggleButton.toolbar.selectedBackground", ACTIVE.color()),
                Map.entry("TextField.background", PANEL.color()), Map.entry("TextField.inactiveBackground", INSET.color()),
                Map.entry("ComboBox.background", PANEL.color()), Map.entry("ComboBox.buttonBackground", PANEL.color()),
                Map.entry("ComboBox.buttonArrowColor", MUTED.color()),
                Map.entry("Table.background", PANEL.color()), Map.entry("Table.alternateRowColor", INSET.color()),
                Map.entry("Table.selectionBackground", ACTIVE.color()), Map.entry("Table.selectionForeground", TEXT.color()),
                Map.entry("Table.selectionInactiveBackground", ACTIVE.color()),
                Map.entry("Table.selectionInactiveForeground", TEXT.color()),
                Map.entry("TableHeader.background", INSET.color()), Map.entry("TableHeader.foreground", MUTED.color()),
                Map.entry("List.background", PANEL.color()), Map.entry("List.selectionBackground", ACTIVE.color()),
                Map.entry("List.selectionForeground", TEXT.color()),
                Map.entry("List.selectionInactiveBackground", ACTIVE.color()),
                Map.entry("List.selectionInactiveForeground", TEXT.color()), Map.entry("List.selectionArc", 10),
                Map.entry("TabbedPane.background", SIDEBAR.color()), Map.entry("TabbedPane.underlineColor", PRIMARY.color()),
                Map.entry("TabbedPane.inactiveUnderlineColor", PRIMARY.color()),
                Map.entry("TabbedPane.hoverColor", INSET.color()), Map.entry("TabbedPane.selectedBackground", PANEL.color()),
                Map.entry("TabbedPane.contentAreaColor", LINE.color()),
                Map.entry("ProgressBar.foreground", PRIMARY.color()), Map.entry("TextComponent.arc", 10),
                Map.entry("ScrollBar.track", INSET.color()), Map.entry("ScrollBar.thumb", SCROLL_THUMB.color()),
                Map.entry("ScrollBar.thumbArc", 10), Map.entry("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2)),
                Map.entry("[style]Button.studioPrimary", Map.of(
                        "background", PRIMARY.color(), "foreground", PRIMARY_TEXT.color(), "borderColor", PRIMARY.color(),
                        "hoverBackground", PRIMARY_HOVER.color(), "focusedBackground", PRIMARY_HOVER.color(),
                        "pressedBackground", PRIMARY_PRESSED.color(),
                        "disabledBackground", INSET.color(), "disabledText", MUTED.color())),
                Map.entry("[style]Button.studioNavigation", Map.of(
                        "arc", 10, "borderWidth", 0, "focusWidth", 1, "hoverBackground", ACTIVE.color(),
                        "pressedBackground", ACTIVE.color(), "margin", new Insets(4, 9, 4, 9))),
                Map.entry("[style]Button.studioQuiet", Map.of(
                        "arc", 10, "borderWidth", 0, "focusWidth", 1, "hoverBackground", ACTIVE.color(),
                        "pressedBackground", ACTIVE.color(), "margin", new Insets(4, 8, 4, 8)))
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

    static JButton quietButton(String name, String title) {
        var button = button(name, title, false);
        button.putClientProperty(FlatClientProperties.STYLE_CLASS, "studioQuiet");
        return button;
    }

    static JButton iconButton(String name, StudioIcon icon, String label) {
        var button = quietButton(name, "");
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.setIcon(icon.icon());
        button.setToolTipText(label);
        button.getAccessibleContext().setAccessibleName(label);
        button.putClientProperty(FlatClientProperties.MINIMUM_WIDTH, 30);
        return button;
    }

    static void surface(JPanel panel, int vertical, int horizontal, Tone stroke) {
        panel.putClientProperty(FlatClientProperties.STYLE, "arc: 16");
        var frame = new FlatLineBorder(new Insets(1, 1, 1, 1), stroke.color(), 1, 16) {
            @Override public Color getLineColor() { return stroke.color(); }
        };
        panel.setBorder(BorderFactory.createCompoundBorder(frame, pad(vertical, horizontal)));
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

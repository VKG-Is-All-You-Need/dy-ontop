package it.unibz.inf.ontop.studio;

import com.formdev.flatlaf.icons.FlatAbstractIcon;

import javax.swing.Icon;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics2D;

/** Lucide 1.94.0 glyphs, drawn at the desktop scale by FlatLaf. */
enum StudioIcon {
    GRAPH(0xe125), QUEUE(0xe4c3), DESIGN(0xe4b3), DATABASE(0xe0ad), AGENT(0xe412), HISTORY(0xe1f5), BOT(0xe1bb),
    RECEIPT(0xe5ac), BOXES(0xe2d0), WORKFLOW(0xe425), SEARCH(0xe151), SETTINGS(0xe154), ADD(0xe13d), CLOSE(0xe1b2),
    SIDEBAR(0xe12a), SUN(0xe178), MOON(0xe11e), MONITOR(0xe11d), FOLDER(0xe0d7), NEW_PROJECT(0xe0d9),
    OPEN_PROJECT(0xe247), IMPORT(0xe19e), SEND(0xe152), SUCCESS(0xe226), ALERT(0xe077), NEXT(0xe06f),
    REFRESH(0xe145), MINUS(0xe11c), FIT(0xe112), EDIT(0xe172), PACKAGE(0xe2cc), ATTACH(0xe12d), DOCUMENT(0xe0cc),
    ARROW(0xe049);

    private static final Font LUCIDE = loadFont();
    private final String glyph;

    StudioIcon(int codePoint) { glyph = Character.toString(codePoint); }

    Icon icon() { return icon(16, null); }

    Icon icon(int size, StudioLook.Tone tone) {
        var font = LUCIDE.deriveFont((float) size);
        return new FlatAbstractIcon(size, size, null) {
            @Override protected void paintIcon(Component component, Graphics2D graphics) {
                var outline = font.createGlyphVector(graphics.getFontRenderContext(), glyph);
                var bounds = outline.getVisualBounds();
                graphics.setColor(tone == null ? component.getForeground() : tone.color());
                graphics.drawGlyphVector(outline, (float) ((size - bounds.getWidth()) / 2 - bounds.getX()),
                        (float) ((size - bounds.getHeight()) / 2 - bounds.getY()));
            }
        };
    }

    static StudioIcon view(String name) {
        switch (name) {
            case "ontology": return GRAPH;
            case "business": case "orders": return QUEUE;
            case "design": return DESIGN;
            case "setup": return DATABASE;
            case "assistant": return AGENT;
            case "history": return HISTORY;
            case "agent": return BOT;
            case "inventory": return BOXES;
            case "automation": return WORKFLOW;
            default: return EDIT;
        }
    }

    private static Font loadFont() {
        try (var input = StudioIcon.class.getResourceAsStream("/dyontop/studio/lucide-studio.ttf")) {
            if (input == null) throw new IllegalStateException("Studio icons are missing from the package");
            return Font.createFont(Font.TRUETYPE_FONT, input);
        } catch (java.awt.FontFormatException | java.io.IOException e) {
            throw new IllegalStateException("Studio icons could not be loaded", e);
        }
    }
}

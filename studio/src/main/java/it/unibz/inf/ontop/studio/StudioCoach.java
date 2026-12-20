package it.unibz.inf.ontop.studio;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.List;
import java.util.ResourceBundle;
import java.util.function.BooleanSupplier;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

/** A nonmodal walkthrough in the window's layered pane, anchored to real Swing controls. */
final class StudioCoach {
    private static final KeyStroke ESCAPE = KeyStroke.getKeyStroke("ESCAPE");
    private static final String DISMISS = "studio.coach.dismiss";
    private final JFrame window;
    private final JLayeredPane layer;
    private final ResourceBundle words;
    private final Pointer pointer = new Pointer();
    private final JPanel bubble = panel(new BorderLayout(0, 5), PANEL);
    private final JLabel title = label("", 15f, Font.BOLD, TEXT);
    private final JTextArea instruction = paragraph("", MUTED);
    private final JLabel position = label("", 12f, Font.PLAIN, MUTED);
    private final JButton back;
    private final JButton next;
    private final Timer refresh = new Timer(140, event -> place(false));
    private JComponent surface;
    private BooleanSupplier isCurrent;
    private List<StudioTaskHints.Step> steps = List.of();
    private int index;
    private Object oldEscape;

    StudioCoach(JFrame window, java.util.Locale locale) {
        this.window = window;
        layer = window.getLayeredPane();
        words = ResourceBundle.getBundle("dyontop.studio.coach", locale);
        bubble.setName("studio.coach.bubble");
        bubble.setBorder(outline(12, 13));
        instruction.setName("studio.coach.text");
        title.setName("studio.coach.title");
        var dismiss = button("studio.coach.close", "×", false);
        dismiss.setToolTipText(words.getString("close"));
        dismiss.getAccessibleContext().setAccessibleName(words.getString("close"));
        dismiss.addActionListener(event -> close());
        var header = panel(new BorderLayout(8, 0), PANEL);
        header.add(title, BorderLayout.CENTER);
        header.add(dismiss, BorderLayout.EAST);
        bubble.add(header, BorderLayout.NORTH);
        bubble.add(instruction, BorderLayout.CENTER);

        var actions = panel(new FlowLayout(FlowLayout.TRAILING, 5, 0), PANEL);
        back = button("studio.coach.back", words.getString("previous"), false);
        back.addActionListener(event -> step(index - 1));
        next = button("studio.coach.next", words.getString("next"), true);
        next.addActionListener(event -> {
            if (index + 1 < steps.size()) step(index + 1); else close();
        });
        actions.add(back);
        actions.add(next);
        var footer = panel(new BorderLayout(), PANEL);
        footer.add(position, BorderLayout.WEST);
        footer.add(actions, BorderLayout.EAST);
        bubble.add(footer, BorderLayout.SOUTH);
    }

    boolean show(JComponent surface, BooleanSupplier isCurrent, List<StudioTaskHints.Step> requested) {
        close();
        this.surface = surface;
        this.isCurrent = isCurrent;
        steps = requested.stream().filter(step -> target(step.target) != null).collect(java.util.stream.Collectors.toList());
        if (steps.isEmpty()) {
            close();
            return false;
        }
        var root = window.getRootPane();
        var input = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        oldEscape = input.get(ESCAPE);
        input.put(ESCAPE, DISMISS);
        root.getActionMap().put(DISMISS, new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { close(); }
        });
        layer.add(pointer, JLayeredPane.MODAL_LAYER);
        layer.add(bubble, JLayeredPane.MODAL_LAYER, 0);
        repaintWithTheme(bubble);
        step(0);
        if (bubble.getParent() != null) refresh.start();
        return bubble.getParent() != null;
    }

    void close() {
        refresh.stop();
        if (bubble.getParent() != null) {
            layer.remove(bubble);
            layer.remove(pointer);
            var root = window.getRootPane();
            var input = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
            if (DISMISS.equals(input.get(ESCAPE))) {
                if (oldEscape == null) input.remove(ESCAPE); else input.put(ESCAPE, oldEscape);
            }
            root.getActionMap().remove(DISMISS);
            layer.repaint();
        }
        surface = null;
        isCurrent = null;
        steps = List.of();
    }

    private void step(int index) {
        this.index = index;
        var step = steps.get(index);
        title.setText(step.title);
        instruction.setText(step.instruction);
        instruction.setCaretPosition(0);
        bubble.getAccessibleContext().setAccessibleName(step.title);
        position.setText(steps.size() > 1 ? (index + 1) + " / " + steps.size() : "");
        back.setVisible(steps.size() > 1);
        back.setEnabled(index > 0);
        next.setText(words.getString(index + 1 < steps.size() ? "next" : "done"));
        place(true);
    }

    private void place(boolean scrollToTarget) {
        if (steps.isEmpty() || !window.isDisplayable() || !isCurrent.getAsBoolean()) {
            close();
            return;
        }
        var component = target(steps.get(index).target);
        if (component == null) {
            close();
            return;
        }
        if (scrollToTarget && component.getVisibleRect().isEmpty()) {
            component.scrollRectToVisible(new Rectangle(component.getSize()));
        }
        Rectangle anchor = SwingUtilities.convertRectangle(component, component.getVisibleRect(), layer);
        if (anchor.isEmpty()) {
            bubble.setVisible(false);
            pointer.setVisible(false);
            return;
        }
        int width = Math.min(398, layer.getWidth() - 26);
        if (width < 160) return;
        instruction.setSize(width - 32, Short.MAX_VALUE);
        int height = bubble.getPreferredSize().height;
        int x;
        int y;
        if (anchor.x + anchor.width + width + 20 < layer.getWidth()) {
            x = anchor.x + anchor.width + 17;
            y = anchor.y + (anchor.height - height) / 2;
        } else if (anchor.x - width > 20) {
            x = anchor.x - width - 17;
            y = anchor.y + (anchor.height - height) / 2;
        } else {
            x = anchor.x + (anchor.width - width) / 2;
            y = anchor.y + anchor.height + height + 27 < layer.getHeight()
                    ? anchor.y + anchor.height + 17 : anchor.y - height - 17;
        }
        bubble.setBounds(Math.max(12, Math.min(x, layer.getWidth() - width - 12)),
                Math.max(12, Math.min(y, layer.getHeight() - height - 12)), width, height);
        bubble.setVisible(true);
        pointer.anchor = anchor;
        pointer.tip = bubble.getBounds();
        pointer.setBounds(0, 0, layer.getWidth(), layer.getHeight());
        pointer.setVisible(true);
        bubble.revalidate();
        pointer.repaint();
    }

    private JComponent target(String name) {
        JComponent match = find(name.startsWith("studio.nav.") ? window.getContentPane() : surface, name);
        if (match == null && name.equals("studio.assistant.receipt")) match = find(surface, "studio.assistant.thread");
        return match;
    }

    private static JComponent find(Component component, String name) {
        if (!component.isShowing()) return null;
        if (name.equals(component.getName()) && component instanceof JComponent) return (JComponent) component;
        if (component instanceof Container) {
            for (var child : ((Container) component).getComponents()) {
                var match = find(child, name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static final class Pointer extends JComponent {
        Rectangle anchor;
        Rectangle tip;

        @Override public boolean contains(int x, int y) { return false; }

        @Override protected void paintComponent(Graphics graphics) {
            if (anchor == null || tip == null) return;
            var g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(ACCENT.color());
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawRoundRect(anchor.x - 3, anchor.y - 3, anchor.width + 6, anchor.height + 6, 12, 12);
                var focus = new Point(anchor.x + anchor.width / 2, anchor.y + anchor.height / 2);
                var center = new Point(tip.x + tip.width / 2, tip.y + tip.height / 2);
                var border = new Point(Math.max(tip.x, Math.min(focus.x, tip.x + tip.width)),
                        Math.max(tip.y, Math.min(focus.y, tip.y + tip.height)));
                var target = new Point(Math.max(anchor.x, Math.min(center.x, anchor.x + anchor.width)),
                        Math.max(anchor.y, Math.min(center.y, anchor.y + anchor.height)));
                if (!tip.intersects(anchor)) {
                    g.drawLine(border.x, border.y, target.x, target.y);
                    double angle = Math.atan2(target.y - border.y, target.x - border.x);
                    var arrow = new java.awt.geom.Path2D.Double();
                    arrow.moveTo(target.x, target.y);
                    arrow.lineTo(target.x - 13 * Math.cos(angle - 0.45), target.y - 13 * Math.sin(angle - 0.45));
                    arrow.lineTo(target.x - 13 * Math.cos(angle + 0.45), target.y - 13 * Math.sin(angle + 0.45));
                    arrow.closePath();
                    g.fill(arrow);
                }
            } finally { g.dispose(); }
        }
    }
}

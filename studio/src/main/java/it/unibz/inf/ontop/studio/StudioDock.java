package it.unibz.inf.ontop.studio;

import com.formdev.flatlaf.FlatClientProperties;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayer;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.LayerUI;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static it.unibz.inf.ontop.studio.StudioDockLayout.Zone.*;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

/** Renders the split tree with native Swing tabs and dividers. */
final class StudioDock extends JPanel {
    private final StudioDesktopWindow owner;
    private final JPanel deck = panel(new BorderLayout(), BASE);
    private final JLayer<JPanel> layer;
    private final Map<UUID, JTabbedPane> panes = new LinkedHashMap<>();
    private StudioDockLayout layout = new StudioDockLayout();
    private boolean rendering;
    private Target preview;

    StudioDock(StudioDesktopWindow owner) {
        super(new BorderLayout());
        this.owner = owner;
        setName("studio.dock");
        layer = new JLayer<>(deck, new LayerUI<JPanel>() {
            @Override public void paint(Graphics graphics, JComponent view) {
                super.paint(graphics, view);
                if (preview == null) return;
                var graphics2d = (Graphics2D) graphics.create();
                try {
                    var bounds = preview.marker;
                    Color accent = PRIMARY.color();
                    graphics2d.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 55));
                    graphics2d.fill(bounds);
                    graphics2d.setColor(accent);
                    graphics2d.draw(bounds);
                } finally {
                    graphics2d.dispose();
                }
            }
        });
        add(layer);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addPropertyChangeListener("permanentFocusOwner", change -> {
            if (rendering || !(change.getNewValue() instanceof Component)) return;
            var component = (Component) change.getNewValue();
            for (var entry : panes.entrySet()) {
                if (SwingUtilities.isDescendingFrom(component, entry.getValue())) {
                    select(entry.getKey(), layout.group(entry.getKey()).selected);
                    break;
                }
            }
        });
    }

    StudioDockLayout state() { return layout; }

    void restore(StudioDockLayout state) {
        layout = state;
        render();
    }

    void open(StudioDockLayout.Tab tab) {
        layout.open(tab);
        render();
    }

    void close(StudioDockLayout.Tab tab) {
        if (tab != null && owner.canClose(tab)) {
            layout.close(tab);
            render();
        }
    }

    void moveSelected(StudioDockLayout.Zone zone) {
        var active = layout.selected();
        if (active != null && layout.move(active, layout.activeGroup(), zone, 0)) render();
    }

    void rename(UUID workspace) {
        for (var entry : panes.entrySet()) {
            var group = layout.group(entry.getKey());
            for (int index = 0; index < group.tabs.size(); index++) {
                var tab = group.tabs.get(index);
                if (!tab.workspace.equals(workspace)) continue;
                var pane = entry.getValue();
                pane.setTitleAt(index, owner.tabTitle(tab));
                var label = (JLabel) ((JPanel) pane.getTabComponentAt(index)).getComponent(0);
                tabText(label, owner.tabTitle(tab));
            }
        }
    }

    private void render() {
        rendering = true;
        try {
            preview = null;
            panes.clear();
            deck.removeAll();
            deck.add(render(layout.root()));
            deck.revalidate();
            deck.repaint();
        } finally {
            rendering = false;
        }
        updateFocus();
        owner.dockChanged();
    }

    private JComponent render(StudioDockLayout.Node node) {
        if (node instanceof StudioDockLayout.Leaf) return renderGroup(layout.group(((StudioDockLayout.Leaf) node).group));
        var split = (StudioDockLayout.Split) node;
        var component = new JSplitPane(split.horizontal ? JSplitPane.HORIZONTAL_SPLIT : JSplitPane.VERTICAL_SPLIT,
                render(split.first), render(split.second));
        component.setName(split.horizontal ? "studio.dock.split.horizontal" : "studio.dock.split.vertical");
        component.setDividerSize(7);
        component.setContinuousLayout(true);
        component.setBorder(null);
        component.setResizeWeight(split.ratio);
        component.setMinimumSize(new Dimension(150, 115));
        SwingUtilities.invokeLater(() -> {
            if (!SwingUtilities.isDescendingFrom(component, deck)) return;
            component.setDividerLocation(split.ratio);
            component.addPropertyChangeListener(JSplitPane.DIVIDER_LOCATION_PROPERTY, event -> {
                int total = split.horizontal ? component.getWidth() : component.getHeight();
                if (total > component.getDividerSize() && component.isShowing()) {
                    split.ratio = Math.max(.05, Math.min(.95, component.getDividerLocation() / (double) (total - component.getDividerSize())));
                    owner.layoutResized();
                }
            });
        });
        return component;
    }

    private JComponent renderGroup(StudioDockLayout.Group group) {
        var tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.setName("studio.dock.group");
        tabs.setMinimumSize(new Dimension(148, 112));
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_HEIGHT, 34);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_INSETS, new Insets(3, 9, 3, 6));
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_AREA_INSETS, new Insets(2, 6, 0, 6));
        panes.put(group.id, tabs);
        for (var tab : group.tabs) {
            tabs.addTab(owner.tabTitle(tab), owner.view(tab));
            tabs.setTabComponentAt(tabs.getTabCount() - 1, tabHeader(group.id, tab));
        }
        if (group.tabs.isEmpty()) {
            var empty = panel(new java.awt.GridBagLayout(), BASE);
            empty.add(label(owner.text.get("dock.empty"), 14f, Font.PLAIN, MUTED));
            tabs.addTab(owner.text.get("sidebar.workspace"), empty);
        } else tabs.setSelectedIndex(group.tabs.indexOf(group.selected));
        tabs.addChangeListener(event -> {
            int index = tabs.getSelectedIndex();
            if (!rendering && index >= 0 && index < group.tabs.size()) select(group.id, group.tabs.get(index));
        });
        return tabs;
    }

    private JPanel tabHeader(UUID group, StudioDockLayout.Tab tab) {
        var header = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        header.setOpaque(false);
        var title = label(owner.tabTitle(tab), 12.5f, Font.PLAIN, TEXT);
        title.setIcon(StudioIcon.view(tab.view).icon(14, MUTED));
        title.setIconTextGap(7);
        title.setName("studio.dock.tab." + tab.view);
        tabText(title, title.getText());
        var close = iconButton("studio.dock.close." + tab.view, StudioIcon.CLOSE, owner.text.get("dock.closeTab"));
        close.setIcon(StudioIcon.CLOSE.icon(12, MUTED));
        close.setPreferredSize(new Dimension(22, 24));
        close.setFocusable(false);
        close.addActionListener(event -> close(tab));
        var drag = new MouseAdapter() {
            private Point start;

            @Override public void mousePressed(MouseEvent event) {
                if (!SwingUtilities.isLeftMouseButton(event)) return;
                start = dockPoint(event);
                select(group, tab);
            }

            @Override public void mouseDragged(MouseEvent event) {
                if (start == null) return;
                Point point = dockPoint(event);
                if (point.distance(start) < 7 && preview == null) return;
                preview = target(point);
                layer.repaint();
            }

            @Override public void mouseReleased(MouseEvent event) {
                if (start == null) return;
                Point point = dockPoint(event);
                var drop = point.distance(start) >= 7 ? target(point) : null;
                start = null;
                preview = null;
                if (drop != null && layout.move(tab, drop.group, drop.zone, drop.index)) render();
                else layer.repaint();
            }
        };
        for (var control : new JComponent[]{header, title}) {
            control.addMouseListener(drag);
            control.addMouseMotionListener(drag);
        }
        header.add(title);
        header.add(close);
        return header;
    }

    private static void tabText(JLabel label, String fullTitle) {
        label.setText(fullTitle);
        label.setToolTipText(fullTitle);
        label.setPreferredSize(null);
        var natural = label.getPreferredSize();
        label.setPreferredSize(new Dimension(Math.min(natural.width, 250), natural.height));
    }

    private Point dockPoint(MouseEvent event) { return SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), layer); }

    private void select(UUID id, StudioDockLayout.Tab tab) {
        if (!layout.select(id, tab)) return;
        var tabs = panes.get(id);
        int index = layout.group(id).tabs.indexOf(layout.group(id).selected);
        if (index >= 0 && tabs.getSelectedIndex() != index) tabs.setSelectedIndex(index);
        updateFocus();
        owner.dockChanged();
    }

    private void updateFocus() {
        boolean split = panes.size() > 1;
        panes.forEach((id, pane) -> pane.setBorder(split
                ? divider(1, 0, 0, 0, id.equals(layout.activeGroup()) ? PRIMARY : LINE) : null));
    }

    private Target target(Point point) {
        for (var entry : panes.entrySet()) {
            var pane = entry.getValue();
            Rectangle bounds = SwingUtilities.convertRectangle(pane.getParent(), pane.getBounds(), layer);
            if (!bounds.contains(point) || pane.getSelectedComponent() == null) continue;
            var selection = pane.getSelectedComponent();
            Rectangle body = SwingUtilities.convertRectangle(selection.getParent(), selection.getBounds(), layer);
            if (point.y < body.y) return tabStripTarget(entry.getKey(), pane, point, bounds);
            var zone = StudioDockLayout.dropZone(body, point);
            int index = layout.group(entry.getKey()).tabs.size();
            return new Target(entry.getKey(), zone, index, region(body, zone));
        }
        return null;
    }

    private Target tabStripTarget(UUID id, JTabbedPane pane, Point point, Rectangle bounds) {
        int size = layout.group(id).tabs.size();
        int index = size;
        int x = bounds.x + 4;
        for (int i = 0; i < size; i++) {
            var tab = SwingUtilities.convertRectangle(pane, pane.getBoundsAt(i), layer);
            if (point.x < tab.x + tab.width / 2) {
                index = i;
                x = tab.x;
                break;
            }
            x = tab.x + tab.width;
        }
        return new Target(id, CENTER, index, new Rectangle(Math.min(x, bounds.x + bounds.width - 3), bounds.y + 3, 3, 25));
    }

    private static Rectangle region(Rectangle body, StudioDockLayout.Zone zone) {
        var result = new Rectangle(body);
        if (zone.horizontal()) {
            result.width /= 2;
            if (zone == RIGHT) result.x += body.width - result.width;
        } else if (zone != CENTER) {
            result.height /= 2;
            if (zone == DOWN) result.y += body.height - result.height;
        }
        result.grow(-3, -3);
        return result;
    }

    private static final class Target {
        final UUID group;
        final StudioDockLayout.Zone zone;
        final int index;
        final Rectangle marker;

        Target(UUID group, StudioDockLayout.Zone zone, int index, Rectangle marker) {
            this.group = group;
            this.zone = zone;
            this.index = index;
            this.marker = marker;
        }
    }
}

package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.mxgraph.layout.hierarchical.mxHierarchicalLayout;
import com.mxgraph.swing.mxGraphComponent;
import com.mxgraph.view.mxGraph;

import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Native JGraphX viewport. All cells are populated with already-resolved ontology objects and links. */
final class StudioGraphCanvas extends mxGraphComponent {
    private static final Color BACKGROUND = new Color(0x101419);
    private static final List<String> COLORS = List.of("#6DE7C6", "#9BB2FF", "#FFC476", "#D5A9FF", "#FBADB4");
    private final Map<String, Object> cells = new LinkedHashMap<>();
    private final Map<String, JsonNode> nodes = new LinkedHashMap<>();
    private final Map<String, String> colors = new LinkedHashMap<>();
    private final Consumer<JsonNode> selection;

    StudioGraphCanvas(Consumer<JsonNode> select) {
        super(new mxGraph() {
            @Override public boolean isCellSelectable(Object cell) {
                return getModel().isVertex(cell) && super.isCellSelectable(cell);
            }
        });
        selection = select;
        setName("studio.ontology.canvas");
        getGraphControl().setName("studio.ontology.graphControl");
        getGraphControl().setBackground(BACKGROUND);
        getViewport().setBackground(BACKGROUND);
        setBorder(null);
        setGridStyle(GRID_STYLE_DOT);
        setGridColor(new Color(0x34404C));
        setGridVisible(true);
        setAntiAlias(true);
        setTextAntiAlias(true);
        setConnectable(false);
        setPanning(true);
        setCenterZoom(true);
        setZoomFactor(1.2);
        graph.setCellsEditable(false);
        graph.setCellsResizable(false);
        graph.setCellsDisconnectable(false);
        graph.setCellsDeletable(false);
        graph.setCellsSelectable(true);
        graph.setCellsMovable(false);
        graph.setHtmlLabels(true);
        graph.getSelectionModel().setSingleSelection(true);
        getGraphControl().addMouseWheelListener(event -> {
            if (event.getWheelRotation() < 0) zoomIn(); else zoomOut();
        });
        getGraphControl().addMouseListener(new MouseAdapter() {
            private Point pressed;

            @Override public void mousePressed(MouseEvent e) {
                pressed = SwingUtilities.isLeftMouseButton(e) && !e.isShiftDown() ? e.getPoint() : null;
            }

            @Override public void mouseReleased(MouseEvent e) {
                if (pressed == null || pressed.distance(e.getPoint()) > 5) return;
                pressed = null;
                // Links may cross a vertex's bounds. Treat a click within the visible object card as an object selection.
                for (var entry : cells.entrySet()) {
                    var bounds = graph.getView().getState(entry.getValue());
                    if (bounds != null && bounds.getRectangle().contains(e.getPoint())) {
                        focus(entry.getKey());
                        return;
                    }
                }
            }
        });
    }

    @Override public boolean isPanningEvent(MouseEvent event) {
        return SwingUtilities.isMiddleMouseButton(event) || event.isShiftDown() || super.isPanningEvent(event);
    }

    void draw(JsonNode scene, boolean schema, String selected, Set<String> changed) {
        Object parent = graph.getDefaultParent();
        Set<String> keys = new LinkedHashSet<>();
        scene.path("nodes").forEach(node -> keys.add(node.path("iri").asText()));
        boolean sameScene = !cells.isEmpty() && cells.keySet().equals(keys)
                && graph.getChildEdges(parent).length == scene.path("edges").size();
        var positions = new LinkedHashMap<String, com.mxgraph.model.mxGeometry>();
        if (sameScene) cells.forEach((iri, cell) -> positions.put(iri, graph.getModel().getGeometry(cell)));
        graph.getModel().beginUpdate();
        try {
            graph.clearSelection();
            var model = graph.getModel();
            while (model.getChildCount(parent) > 0) model.remove(model.getChildAt(parent, model.getChildCount(parent) - 1));
            cells.clear();
            nodes.clear();
            int index = 0;
            for (JsonNode node : scene.path("nodes")) {
                String iri = node.path("iri").asText();
                String type = node.path("type").asText();
                String color = color(schema ? iri : type);
                String body = nodeLabel(node, schema, color);
                String fill = changed.contains(iri) ? "#203b36" : "#1B252F";
                String style = "rounded=1;arcSize=18;fillColor=" + fill + ";gradientColor=#18202a;strokeColor=" + color
                        + ";strokeWidth=" + (changed.contains(iri) ? 2.5 : 1.25) + ";whiteSpace=wrap;align=left;verticalAlign=middle;";
                var position = positions.get(iri);
                double x = position == null ? 24 + index % 3 * 238 : position.getX();
                double y = position == null ? 24 + index / 3 * 90 : position.getY();
                var cell = graph.insertVertex(parent, null, body, x, y, 220, schema ? 60 : 90, style);
                cells.put(iri, cell);
                nodes.put(iri, node);
                index++;
            }
            for (JsonNode link : scene.path("edges")) {
                var source = cells.get(link.path("source").asText());
                var target = cells.get(link.path("target").asText());
                if (source == null || target == null) continue;
                var edge = graph.insertEdge(parent, null, "<span style='font-size:10px;color:#c3d2e2'>"
                                + html(shorten(link.path("label").asText(), 26)) + "</span>", source, target,
                        "edgeStyle=orthogonalEdgeStyle;rounded=1;endArrow=block;endFill=1;strokeColor=#6c8ca6;strokeWidth=1.5;"
                                + "labelBackgroundColor=#101419;spacing=4;");
                graph.getModel().setStyle(edge, graph.getModel().getStyle(edge) + "movable=0;selectable=0;");
            }
            if (!sameScene && !cells.isEmpty() && !scene.path("edges").isEmpty()) {
                var layout = new mxHierarchicalLayout(graph, SwingConstants.WEST);
                layout.setIntraCellSpacing(23);
                layout.setInterRankCellSpacing(95);
                layout.setInterHierarchySpacing(28);
                layout.execute(parent);
            }
            var selectedCell = cells.get(selected);
            if (selectedCell != null) graph.setSelectionCell(selectedCell);
        } finally {
            graph.getModel().endUpdate();
        }
        if (!sameScene) SwingUtilities.invokeLater(this::fit);
    }

    void fit() {
        var bounds = graph.getGraphBounds();
        var viewport = getViewport().getExtentSize();
        if (cells.isEmpty() || bounds.getWidth() <= 0 || bounds.getHeight() <= 0 || viewport.width < 50 || viewport.height < 50) return;
        double scale = graph.getView().getScale();
        double target = Math.min((viewport.width - 32) * scale / bounds.getWidth(),
                (viewport.height - 32) * scale / bounds.getHeight());
        target = Math.max(.42, Math.min(1.10, target));
        var translate = graph.getView().getTranslate();
        double contentX = bounds.getX() / scale - translate.getX();
        double contentY = bounds.getY() / scale - translate.getY();
        double left = Math.max(16, (viewport.width - bounds.getWidth() * target / scale) / 2) / target - contentX;
        double top = Math.max(16, (viewport.height - bounds.getHeight() * target / scale) / 2) / target - contentY;
        graph.getView().scaleAndTranslate(target, left, top);
        getViewport().setViewPosition(new java.awt.Point());
    }

    void focus(String iri) {
        var cell = cells.get(iri);
        if (cell != null) {
            graph.setSelectionCell(cell);
            scrollCellToVisible(cell);
            selection.accept(nodes.get(iri));
        }
    }

    String color(String type) { return colors.computeIfAbsent(type, key -> COLORS.get(colors.size() % COLORS.size())); }

    private static String nodeLabel(JsonNode node, boolean schema, String color) {
        String type = schema ? "" : "<div style='font-size:10px;color:" + color + "'>"
                + html(shorten(node.path("typeLabel").asText(), 29)) + "</div>";
        String state = node.path("state").asText();
        String normalized = state.replace('_', ' ');
        String stateColor = state.contains("HOLD") || state.contains("CANCEL") ? "#FFAEAA"
                : state.contains("PENDING") ? "#FFD28C" : "#A8EAC9";
        String status = state.isBlank() ? "" : "<div style='font-size:10px;color:" + stateColor + "'>"
                + html(shorten(normalized, 28)) + "</div>";
        return "<div style='width:193px;padding-left:11px;color:#edf4ff;font-family:Dialog'>" + type
                + "<div style='font-size:13px;font-weight:bold'>" + html(shorten(node.path("label").asText(), 34))
                + "</div>" + status + "</div>";
    }

    private static String shorten(String value, int size) {
        return value.codePointCount(0, value.length()) <= size ? value : value.substring(0, value.offsetByCodePoints(0, size - 1)) + "…";
    }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}

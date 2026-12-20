package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.mxgraph.model.mxGeometry;
import com.mxgraph.swing.mxGraphComponent;
import com.mxgraph.swing.handler.mxCellHandler;
import com.mxgraph.swing.handler.mxVertexHandler;
import com.mxgraph.util.mxConstants;
import com.mxgraph.util.mxPoint;
import com.mxgraph.view.mxCellState;
import com.mxgraph.view.mxGraph;
import org.eclipse.elk.graph.ElkEdge;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Font;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

/** Native JGraphX viewport. All cells are populated with already-resolved ontology objects and links. */
final class StudioGraphCanvas extends mxGraphComponent {
    private static final List<StudioLook.Tone> TYPE_COLORS = List.of(ACCENT, BLUE, AMBER, VIOLET, RED);
    private static final int CARD_WIDTH = 234;
    private static final int CARD_PADDING = 12;
    private static final int ROW_WIDTH = CARD_WIDTH - 2 * CARD_PADDING;
    private static final int TEXT_WIDTH = ROW_WIDTH - 10;
    private static final int LINK_HEIGHT = 23;
    private static final int MAX_LINK_TEXT_WIDTH = 150;
    private static final Font TITLE = new Font(Font.DIALOG, Font.BOLD, 15);
    private static final Font CAPTION = new Font(Font.DIALOG, Font.PLAIN, 12);
    private static final Font LINK = new Font(Font.DIALOG, Font.PLAIN, 13);
    private static final FontRenderContext FONT_CONTEXT = new FontRenderContext(null, true, false);
    private final Map<String, Object> cells = new LinkedHashMap<>();
    private final Map<String, Integer> colors = new LinkedHashMap<>();
    private final Consumer<JsonNode> selection;
    private Map<String, JsonNode> nodes = Map.of();
    private Set<JsonNode> links = Set.of();
    private boolean schemaMode;

    StudioGraphCanvas(Consumer<JsonNode> select) {
        super(new mxGraph() {
            @Override public boolean isCellSelectable(Object cell) {
                return getModel().isVertex(cell) && getModel().getParent(cell) == getDefaultParent()
                        && super.isCellSelectable(cell);
            }

            @Override public String getToolTipForCell(Object cell) {
                while (cell != null && getModel().getParent(cell) != getDefaultParent()) {
                    cell = getModel().getParent(cell);
                }
                String title = cell == null ? "" : convertValueToString(cell);
                return title.isBlank() ? null : "<html>" + html(title) + "</html>";
            }
        });
        selection = select;
        setName("studio.ontology.canvas");
        getGraphControl().setName("studio.ontology.graphControl");
        setBorder(null);
        setGridStyle(GRID_STYLE_DOT);
        setGridVisible(true);
        setAntiAlias(true);
        setTextAntiAlias(true);
        setToolTips(true);
        setFoldingEnabled(false);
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
        graph.setKeepEdgesInBackground(true);
        graph.setDefaultLoopStyle(null);
        graph.getSelectionModel().setSingleSelection(true);
        applyTheme();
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
                // All text rows in a card select the same business object.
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

    void applyTheme() {
        getGraphControl().setBackground(INSET.color());
        getViewport().setBackground(INSET.color());
        setGridColor(LINE.color());
        var sheet = graph.getStylesheet();
        sheet.putCellStyle("graphLink", Map.of(mxConstants.STYLE_STROKECOLOR, hex(EDGE)));
        sheet.putCellStyle("graphLinkLabel", Map.of(mxConstants.STYLE_FILLCOLOR, hex(INSET),
                mxConstants.STYLE_FONTCOLOR, hex(MUTED)));
        sheet.putCellStyle("graphCard", Map.of(mxConstants.STYLE_FILLCOLOR, hex(PANEL)));
        sheet.putCellStyle("graphChangedCard", Map.of(mxConstants.STYLE_FILLCOLOR, hex(RECEIPT)));
        sheet.putCellStyle("graphTitle", Map.of(mxConstants.STYLE_FONTCOLOR, hex(TEXT)));
        sheet.putCellStyle("graphPending", Map.of(mxConstants.STYLE_FONTCOLOR, hex(AMBER)));
        sheet.putCellStyle("graphBlocked", Map.of(mxConstants.STYLE_FONTCOLOR, hex(RED)));
        sheet.putCellStyle("graphReady", Map.of(mxConstants.STYLE_FONTCOLOR, hex(ACCENT)));
        for (int i = 0; i < TYPE_COLORS.size(); i++) {
            String color = hex(TYPE_COLORS.get(i));
            sheet.putCellStyle("graphType" + i,
                    Map.of(mxConstants.STYLE_FONTCOLOR, color, mxConstants.STYLE_STROKECOLOR, color));
        }
        graph.refresh();
    }

    private static String hex(StudioLook.Tone tone) {
        return String.format("#%06X", tone.color().getRGB() & 0xFFFFFF);
    }

    @Override public mxCellHandler createHandler(mxCellState state) {
        if (!graph.getModel().isVertex(state.getCell())) return super.createHandler(state);
        return new mxVertexHandler(this, state) {
            @Override public Color getSelectionColor() { return BLUE.color(); }
        };
    }

    @Override public boolean isPanningEvent(MouseEvent event) {
        return SwingUtilities.isMiddleMouseButton(event) || event.isShiftDown() || super.isPanningEvent(event);
    }

    void draw(JsonNode scene, boolean schema, String selected, Set<String> changed) {
        var nextNodes = new LinkedHashMap<String, JsonNode>();
        scene.path("nodes").forEach(node -> nextNodes.put(node.path("iri").asText(), node));
        var nextLinks = new LinkedHashSet<JsonNode>();
        for (var link : scene.path("edges")) {
            if (nextNodes.containsKey(link.path("source").asText()) && nextNodes.containsKey(link.path("target").asText())) {
                nextLinks.add(link);
            }
        }
        boolean relayout = schema != schemaMode || !nodes.keySet().equals(nextNodes.keySet()) || !links.equals(nextLinks);
        Object parent = graph.getDefaultParent();
        graph.getModel().beginUpdate();
        try {
            if (relayout) rebuild(parent, nextNodes.keySet(), nextLinks, schema);
            nextNodes.forEach((iri, node) -> {
                var cell = cells.get(iri);
                String accent = typeStyle(schema ? iri : node.path("type").asText());
                graph.getModel().setStyle(cell, cardStyle(accent, changed.contains(iri)));
                if (relayout || !node.equals(nodes.get(iri))) updateCard(cell, node, schema, accent);
            });
            nodes = nextNodes;
            links = nextLinks;
            schemaMode = schema;
            graph.setSelectionCell(cells.get(selected));
        } finally {
            graph.getModel().endUpdate();
        }
        if (relayout) SwingUtilities.invokeLater(this::fit);
    }

    private void rebuild(Object parent, Set<String> iris, Set<JsonNode> nextLinks, boolean schema) {
        var captions = new LinkedHashMap<JsonNode, String>();
        nextLinks.forEach(link -> captions.put(link, ellipsize(singleLine(link.path("label").asText()), LINK, MAX_LINK_TEXT_WIDTH)));
        var layout = new StudioGraphLayout(iris, captions, CARD_WIDTH, schema ? 62 : 92,
                caption -> Math.ceil(width(caption, LINK)) + 14, LINK_HEIGHT);
        graph.clearSelection();
        graph.removeCells(graph.getChildCells(parent), false);
        cells.clear();
        for (String iri : iris) {
            var node = layout.node(iri);
            cells.put(iri, graph.insertVertex(parent, null, "", node.getX(), node.getY(), node.getWidth(), node.getHeight(), ""));
        }
        layout.edges().forEach((link, edge) -> insertLink(parent, link, edge));
    }

    private void insertLink(Object parent, JsonNode link, ElkEdge edge) {
        var section = edge.getSections().get(0);
        var source = edge.getSources().get(0);
        var target = edge.getTargets().get(0);
        String style = "graphLink;noLabel=1;noEdgeStyle=1;rounded=1;endArrow=block;endSize=6;endFill=1;strokeWidth=1.4;"
                + "exitX=" + (section.getStartX() - source.getX()) / source.getWidth()
                + ";exitY=" + (section.getStartY() - source.getY()) / source.getHeight()
                + ";entryX=" + (section.getEndX() - target.getX()) / target.getWidth()
                + ";entryY=" + (section.getEndY() - target.getY()) / target.getHeight();
        var cell = graph.insertEdge(parent, null, link.path("label").asText(), cells.get(link.path("source").asText()),
                cells.get(link.path("target").asText()), style);
        var geometry = new mxGeometry();
        geometry.setRelative(true);
        var bends = new ArrayList<mxPoint>();
        section.getBendPoints().forEach(point -> bends.add(new mxPoint(point.getX(), point.getY())));
        geometry.setPoints(bends);
        graph.getModel().setGeometry(cell, geometry);

        var label = edge.getLabels().get(0);
        graph.insertVertex(cell, null, label.getText(), label.getX(), label.getY(), label.getWidth(), label.getHeight(),
                "graphLinkLabel;" + textStyle(LINK) + "align=center;");
    }

    private static String cardStyle(String accent, boolean changed) {
        return (changed ? "graphChangedCard;" : "graphCard;") + accent
                + ";noLabel=1;rounded=1;arcSize=14;strokeWidth=" + (changed ? 2.5 : 1.25);
    }

    private void updateCard(Object cell, JsonNode node, boolean schema, String accent) {
        var model = graph.getModel();
        String title = node.path("label").asText();
        model.setValue(cell, title);
        while (model.getChildCount(cell) > 0) model.remove(model.getChildAt(cell, model.getChildCount(cell) - 1));
        var lines = titleLines(singleLine(title));
        if (!schema) row(cell, ellipsize(singleLine(node.path("typeLabel").asText()), CAPTION, TEXT_WIDTH),
                CAPTION, accent, 8, 18);
        int titleY = schema ? (62 - lines.size() * 20) / 2 : lines.size() == 1 ? 33 : 27;
        for (String line : lines) {
            row(cell, line, TITLE, "graphTitle", titleY, 20);
            titleY += 20;
        }
        if (!schema) {
            String state = node.path("state").asText();
            String stateStyle = state.contains("HOLD") || state.contains("CANCEL") ? "graphBlocked"
                    : state.contains("PENDING") ? "graphPending" : "graphReady";
            row(cell, ellipsize(singleLine(state.replace('_', ' ')), CAPTION, TEXT_WIDTH), CAPTION, stateStyle,
                    lines.size() == 1 ? 60 : 67, 17);
        }
    }

    private void row(Object cell, String text, Font font, String style, int y, int height) {
        if (!text.isEmpty()) graph.insertVertex(cell, null, text, CARD_PADDING, y, ROW_WIDTH, height,
                style + ";" + textStyle(font) + "align=left;fillColor=none;");
    }

    private static String textStyle(Font font) {
        return "shape=rectangle;strokeColor=none;spacing=0;verticalAlign=middle;fontFamily=" + font.getFamily()
                + ";fontSize=" + font.getSize() + ";fontStyle=" + font.getStyle() + ";";
    }

    void fit() {
        var bounds = graph.getGraphBounds();
        var viewport = getViewport().getExtentSize();
        if (cells.isEmpty() || bounds.getWidth() <= 0 || bounds.getHeight() <= 0 || viewport.width < 50 || viewport.height < 50) return;
        double scale = graph.getView().getScale();
        double target = Math.min((viewport.width - 32) * scale / bounds.getWidth(),
                (viewport.height - 32) * scale / bounds.getHeight());
        target = Math.min(1.10, target);
        var translate = graph.getView().getTranslate();
        double contentX = bounds.getX() / scale - translate.getX();
        double contentY = bounds.getY() / scale - translate.getY();
        double left = Math.max(16, (viewport.width - bounds.getWidth() * target / scale) / 2) / target - contentX;
        double top = Math.max(16, (viewport.height - bounds.getHeight() * target / scale) / 2) / target - contentY;
        graph.getView().scaleAndTranslate(target, left, top);
        getViewport().setViewPosition(new Point());
    }

    void focus(String iri) {
        var cell = cells.get(iri);
        if (cell != null) {
            graph.setSelectionCell(cell);
            scrollCellToVisible(cell);
            selection.accept(nodes.get(iri));
        }
    }

    private String typeStyle(String type) {
        return "graphType" + colors.computeIfAbsent(type, key -> colors.size() % TYPE_COLORS.size());
    }

    private static List<String> titleLines(String title) {
        if (width(title, TITLE) <= TEXT_WIDTH) return List.of(title);
        var attributed = new AttributedString(title);
        attributed.addAttribute(TextAttribute.FONT, TITLE);
        var measurer = new LineBreakMeasurer(attributed.getIterator(), FONT_CONTEXT);
        int end = measurer.nextOffset(TEXT_WIDTH);
        return List.of(title.substring(0, end).stripTrailing(), ellipsize(title.substring(end).stripLeading(), TITLE, TEXT_WIDTH));
    }

    private static String ellipsize(String value, Font font, int available) {
        if (width(value, font) <= available) return value;
        var characters = BreakIterator.getCharacterInstance();
        characters.setText(value);
        int end = characters.first();
        for (int next = characters.next(); next != BreakIterator.DONE; next = characters.next()) {
            if (width(value.substring(0, next) + "…", font) > available) break;
            end = next;
        }
        return value.substring(0, end).stripTrailing() + "…";
    }

    private static double width(String value, Font font) { return font.getStringBounds(value, FONT_CONTEXT).getWidth(); }

    private static String singleLine(String value) { return value.replaceAll("(?U)\\s+", " ").strip(); }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}

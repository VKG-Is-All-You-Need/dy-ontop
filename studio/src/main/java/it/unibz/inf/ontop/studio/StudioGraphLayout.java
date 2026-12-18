package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import org.eclipse.elk.alg.layered.options.LayeredOptions;
import org.eclipse.elk.core.RecursiveGraphLayoutEngine;
import org.eclipse.elk.core.math.ElkPadding;
import org.eclipse.elk.core.options.CoreOptions;
import org.eclipse.elk.core.options.Direction;
import org.eclipse.elk.core.options.EdgeLabelPlacement;
import org.eclipse.elk.core.options.EdgeRouting;
import org.eclipse.elk.core.util.NullElkProgressMonitor;
import org.eclipse.elk.graph.ElkEdge;
import org.eclipse.elk.graph.ElkNode;
import org.eclipse.elk.graph.util.ElkGraphUtil;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/** Adapts the flat ontology scene to ELK's layered graph and reserves space for relation labels. */
final class StudioGraphLayout {
    private final Map<String, ElkNode> nodes = new LinkedHashMap<>();
    private final Map<JsonNode, ElkEdge> edges = new LinkedHashMap<>();

    StudioGraphLayout(Collection<String> iris, Map<JsonNode, String> captions, double nodeWidth, double nodeHeight,
                      ToDoubleFunction<String> labelWidth, double labelHeight) {
        var root = ElkGraphUtil.createGraph();
        root.setProperty(CoreOptions.ALGORITHM, LayeredOptions.ALGORITHM_ID);
        root.setProperty(CoreOptions.DIRECTION, Direction.RIGHT);
        root.setProperty(CoreOptions.EDGE_ROUTING, EdgeRouting.ORTHOGONAL);
        root.setProperty(CoreOptions.PADDING, new ElkPadding(16));
        root.setProperty(CoreOptions.SPACING_NODE_NODE, 22.0);
        root.setProperty(CoreOptions.SPACING_COMPONENT_COMPONENT, 24.0);
        root.setProperty(LayeredOptions.SPACING_NODE_NODE_BETWEEN_LAYERS, 44.0);
        root.setProperty(LayeredOptions.SPACING_EDGE_EDGE_BETWEEN_LAYERS, 15.0);
        root.setProperty(LayeredOptions.SPACING_EDGE_NODE_BETWEEN_LAYERS, 12.0);

        for (String iri : iris) {
            var node = ElkGraphUtil.createNode(root);
            node.setDimensions(nodeWidth, nodeHeight);
            nodes.put(iri, node);
        }
        captions.forEach((link, caption) -> {
            var edge = ElkGraphUtil.createSimpleEdge(nodes.get(link.path("source").asText()),
                    nodes.get(link.path("target").asText()));
            var label = ElkGraphUtil.createLabel(caption, edge);
            label.setDimensions(labelWidth.applyAsDouble(caption), labelHeight);
            label.setProperty(CoreOptions.EDGE_LABELS_PLACEMENT, EdgeLabelPlacement.CENTER);
            label.setProperty(CoreOptions.EDGE_LABELS_INLINE, true);
            edges.put(link, edge);
        });
        if (!nodes.isEmpty()) new RecursiveGraphLayoutEngine().layout(root, new NullElkProgressMonitor());
    }

    ElkNode node(String iri) { return nodes.get(iri); }

    Map<JsonNode, ElkEdge> edges() { return edges; }
}

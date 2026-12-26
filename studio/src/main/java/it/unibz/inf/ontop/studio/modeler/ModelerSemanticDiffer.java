package it.unibz.inf.ontop.studio.modeler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes semantic diff between baseline and draft ConceptGraphScenes by node IRI and edge ID.
 * Retains REMOVED nodes/edges inside the draft scene for red-dashed ghost rendering & restore.
 */
public final class ModelerSemanticDiffer {
    private ModelerSemanticDiffer() {}

    public static ObjectNode annotateDiff(ObjectNode baselineScene,
                                          ObjectNode draftScene,
                                          ObjectMapper mapper) {
        ObjectNode out = draftScene.deepCopy();

        Map<String, JsonNode> baseNodes = new LinkedHashMap<>();
        for (JsonNode n : baselineScene.path("nodes")) {
            baseNodes.put(n.path("iri").asText(), n);
        }
        Map<String, JsonNode> draftNodes = new LinkedHashMap<>();
        ArrayNode resultNodes = out.putArray("nodes");
        int addedCount = 0;
        int modifiedCount = 0;
        int removedCount = 0;

        for (JsonNode dn : draftScene.path("nodes")) {
            String iri = dn.path("iri").asText();
            draftNodes.put(iri, dn);
            ObjectNode copy = dn.deepCopy();
            JsonNode bn = baseNodes.get(iri);
            if (bn == null) {
                copy.put("diffStatus", "ADDED");
                copy.put("diffSummary", "New concept");
                addedCount++;
            } else {
                List<String> changes = diffNode(bn, dn);
                if (changes.isEmpty()) {
                    copy.put("diffStatus", "UNCHANGED");
                } else {
                    copy.put("diffStatus", "MODIFIED");
                    copy.put("diffSummary", String.join(", ", changes));
                    modifiedCount++;
                }
            }
            resultNodes.add(copy);
        }
        for (Map.Entry<String, JsonNode> entry : baseNodes.entrySet()) {
            if (!draftNodes.containsKey(entry.getKey())) {
                ObjectNode ghost = entry.getValue().deepCopy();
                ghost.put("diffStatus", "REMOVED");
                ghost.put("diffSummary", "Removed in draft");
                resultNodes.add(ghost);
                removedCount++;
            }
        }

        Map<String, JsonNode> baseEdges = new LinkedHashMap<>();
        for (JsonNode e : baselineScene.path("edges")) {
            baseEdges.put(e.path("id").asText(), e);
        }
        Map<String, JsonNode> draftEdges = new LinkedHashMap<>();
        ArrayNode resultEdges = out.putArray("edges");
        for (JsonNode de : draftScene.path("edges")) {
            String id = de.path("id").asText();
            draftEdges.put(id, de);
            ObjectNode copy = de.deepCopy();
            JsonNode be = baseEdges.get(id);
            if (be == null) {
                copy.put("diffStatus", "ADDED");
                addedCount++;
            } else if (!edgeSignature(be).equals(edgeSignature(de))) {
                copy.put("diffStatus", "MODIFIED");
                modifiedCount++;
            } else {
                copy.put("diffStatus", "UNCHANGED");
            }
            resultEdges.add(copy);
        }
        for (Map.Entry<String, JsonNode> entry : baseEdges.entrySet()) {
            if (!draftEdges.containsKey(entry.getKey())) {
                ObjectNode ghost = entry.getValue().deepCopy();
                ghost.put("diffStatus", "REMOVED");
                resultEdges.add(ghost);
                removedCount++;
            }
        }

        out.putObject("diffSummary")
                .put("added", addedCount)
                .put("modified", modifiedCount)
                .put("removed", removedCount)
                .put("totalChanges", addedCount + modifiedCount + removedCount);
        return out;
    }

    private static List<String> diffNode(JsonNode base, JsonNode draft) {
        List<String> changes = new ArrayList<>();
        if (!base.path("nodeKind").asText().equals(draft.path("nodeKind").asText())) {
            changes.add("concept kind changed");
        }
        if (!base.path("label").asText().equals(draft.path("label").asText())) {
            changes.add("label changed");
        }
        if (!base.path("description").asText().equals(draft.path("description").asText())) {
            changes.add("description changed");
        }
        if (!base.path("superClassIris").equals(draft.path("superClassIris"))) {
            changes.add("superclasses changed");
        }
        if (!canonicalAttrs(base.path("attributes")).equals(canonicalAttrs(draft.path("attributes")))) {
            changes.add("attributes/cardinality changed");
        }
        if (!base.path("mappingBadge").equals(draft.path("mappingBadge"))) {
            changes.add("mappings changed");
        }
        if (!base.path("shaclShapeIris").equals(draft.path("shaclShapeIris"))) {
            changes.add("SHACL shapes changed");
        }
        return changes;
    }

    private static String canonicalAttrs(JsonNode attrs) {
        Map<String, String> sorted = new java.util.TreeMap<>();
        for (JsonNode a : attrs) {
            sorted.put(a.path("propertyIri").asText(),
                    a.path("label").asText() + "|" + a.path("datatypeIri").asText()
                            + "|" + a.path("minCount").asText("null")
                            + "|" + a.path("maxCount").asText("null")
                            + "|" + a.path("mappedColumn").asText("")
                            + "|" + a.path("minInclusive").asText("")
                            + "|" + a.path("maxInclusive").asText("")
                            + "|" + a.path("pattern").asText(""));
        }
        return sorted.toString();
    }

    private static String edgeSignature(JsonNode edge) {
        return edge.path("label").asText() + "|"
                + edge.path("minCount").asText("null") + "|"
                + edge.path("maxCount").asText("null") + "|"
                + edge.path("mapped").asBoolean(false);
    }
}

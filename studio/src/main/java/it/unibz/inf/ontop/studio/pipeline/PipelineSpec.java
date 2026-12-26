package it.unibz.inf.ontop.studio.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Immutable declarative AST for dual-track Dynamic Ontop pipelines stored under .dyontop/pipelines/. */
public final class PipelineSpec {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BYTES = 256 * 1024;
    public static final int MAX_NODES = 64;
    public static final int MAX_EDGES = 128;

    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,62}");
    private static final Pattern SAFE_NODE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Pattern FORBIDDEN_SECRET_KEY = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|apikey|api_key|hmac|credential|private_key)");
    private static final Pattern SECRET_IN_URL = Pattern.compile(
            "[?&;](?:password|pwd|sslpassword|token)=|//[^/?#;]*@", Pattern.CASE_INSENSITIVE);

    public static final Set<String> NODE_KINDS = Set.of(
            "source", "rule-transform", "llm-extract", "human-review", "ontology-output");
    public static final Set<String> RULE_OPERATORS = Set.of(
            "project-filter", "join", "flatten", "union", "sql");
    public static final Set<String> TRACKS = Set.of("sql-relation", "rdf-facts");

    public static final class NodePosition {
        public final double x;
        public final double y;

        public NodePosition(double x, double y) {
            this.x = Double.isFinite(x) ? x : 0.0;
            this.y = Double.isFinite(y) ? y : 0.0;
        }
    }

    public static final class PipelineNode {
        public final String id;
        public final String kind;
        public final String track;
        public final String label;
        public final ObjectNode config;

        public PipelineNode(String id, String kind, String track, String label, ObjectNode config) {
            if (id == null || !SAFE_NODE_ID.matcher(id).matches()) {
                throw new IllegalArgumentException("Invalid pipeline node id: " + id);
            }
            if (kind == null || !NODE_KINDS.contains(kind)) {
                throw new IllegalArgumentException("Unsupported pipeline node kind: " + kind);
            }
            if (track == null || !TRACKS.contains(track)) {
                throw new IllegalArgumentException("Unsupported pipeline track: " + track);
            }
            if (label == null || label.isBlank() || label.length() > 160) {
                throw new IllegalArgumentException("Provide a pipeline node label up to 160 characters.");
            }
            this.id = id;
            this.kind = kind;
            this.track = track;
            this.label = label.strip();
            this.config = config == null ? new ObjectMapper().createObjectNode() : config.deepCopy();
        }
    }

    public static final class PipelineEdge {
        public final String id;
        public final String source;
        public final String target;
        public final String track;

        public PipelineEdge(String id, String source, String target, String track) {
            if (source == null || !SAFE_NODE_ID.matcher(source).matches()
                    || target == null || !SAFE_NODE_ID.matcher(target).matches()) {
                throw new IllegalArgumentException("Invalid pipeline edge endpoint.");
            }
            if (source.equals(target)) {
                throw new IllegalArgumentException("Self-loop edges are not allowed in pipelines.");
            }
            if (track == null || !TRACKS.contains(track)) {
                throw new IllegalArgumentException("Unsupported pipeline edge track: " + track);
            }
            this.id = (id == null || id.isBlank()) ? source + "->" + target : id.trim();
            this.source = source;
            this.target = target;
            this.track = track;
        }
    }

    public final String id;
    public final String name;
    public final String description;
    public final List<PipelineNode> nodes;
    public final List<PipelineEdge> edges;
    public final Map<String, NodePosition> layout;

    public PipelineSpec(String id, String name, String description,
                        List<PipelineNode> nodes, List<PipelineEdge> edges,
                        Map<String, NodePosition> layout) {
        if (id == null || !SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid pipeline id (use lowercase letters, digits, '-' or '_'): " + id);
        }
        if (name == null || name.isBlank() || name.length() > 160) {
            throw new IllegalArgumentException("Provide a pipeline name up to 160 characters.");
        }
        if (nodes.size() > MAX_NODES) {
            throw new IllegalArgumentException("Pipeline exceeds maximum of " + MAX_NODES + " nodes.");
        }
        if (edges.size() > MAX_EDGES) {
            throw new IllegalArgumentException("Pipeline exceeds maximum of " + MAX_EDGES + " edges.");
        }
        Set<String> nodeIds = new HashSet<>();
        for (PipelineNode node : nodes) {
            if (!nodeIds.add(node.id)) {
                throw new IllegalArgumentException("Duplicate pipeline node id: " + node.id);
            }
        }
        for (PipelineEdge edge : edges) {
            if (!nodeIds.contains(edge.source) || !nodeIds.contains(edge.target)) {
                throw new IllegalArgumentException("Pipeline edge references unknown node: " + edge.source + " -> " + edge.target);
            }
        }
        this.id = id;
        this.name = name.strip();
        this.description = description == null ? "" : description.strip();
        this.nodes = Collections.unmodifiableList(new ArrayList<>(nodes));
        this.edges = Collections.unmodifiableList(new ArrayList<>(edges));
        Map<String, NodePosition> copyLayout = new LinkedHashMap<>();
        if (layout != null) {
            copyLayout.putAll(layout);
        }
        this.layout = Collections.unmodifiableMap(copyLayout);
        assertAcyclic();
    }

    public PipelineNode nodeById(String nodeId) {
        for (PipelineNode node : nodes) {
            if (node.id.equals(nodeId)) {
                return node;
            }
        }
        return null;
    }

    public List<PipelineNode> incomingNodes(String nodeId) {
        List<PipelineNode> out = new ArrayList<>();
        for (PipelineEdge edge : edges) {
            if (edge.target.equals(nodeId)) {
                PipelineNode src = nodeById(edge.source);
                if (src != null) out.add(src);
            }
        }
        return out;
    }

    public List<PipelineNode> outgoingNodes(String nodeId) {
        List<PipelineNode> out = new ArrayList<>();
        for (PipelineEdge edge : edges) {
            if (edge.source.equals(nodeId)) {
                PipelineNode tgt = nodeById(edge.target);
                if (tgt != null) out.add(tgt);
            }
        }
        return out;
    }

    public List<PipelineNode> topologicalOrder() {
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        Map<String, List<String>> adj = new LinkedHashMap<>();
        for (PipelineNode node : nodes) {
            inDegree.put(node.id, 0);
            adj.put(node.id, new ArrayList<>());
        }
        for (PipelineEdge edge : edges) {
            adj.get(edge.source).add(edge.target);
            inDegree.put(edge.target, inDegree.get(edge.target) + 1);
        }
        List<String> queue = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) queue.add(entry.getKey());
        }
        Collections.sort(queue);
        List<PipelineNode> ordered = new ArrayList<>();
        while (!queue.isEmpty()) {
            String cur = queue.remove(0);
            ordered.add(nodeById(cur));
            List<String> nexts = adj.get(cur);
            Collections.sort(nexts);
            for (String next : nexts) {
                int rem = inDegree.get(next) - 1;
                inDegree.put(next, rem);
                if (rem == 0) {
                    queue.add(next);
                    Collections.sort(queue);
                }
            }
        }
        if (ordered.size() != nodes.size()) {
            throw new IllegalArgumentException("Pipeline graph contains a cycle.");
        }
        return ordered;
    }

    private void assertAcyclic() {
        topologicalOrder();
    }

    /**
     * Computes SHA-256 hex over semantic AST fields ONLY (id, nodes, edges).
     * UI layout coordinates are intentionally excluded so dragging nodes never triggers recompilation.
     */
    public String semanticDigest(ObjectMapper mapper) {
        try {
            ObjectNode canonical = mapper.createObjectNode();
            canonical.put("schemaVersion", SCHEMA_VERSION);
            canonical.put("id", id);
            ArrayNode nodeArr = canonical.putArray("nodes");
            Map<String, PipelineNode> sortedNodes = new TreeMap<>();
            for (PipelineNode node : nodes) sortedNodes.put(node.id, node);
            for (PipelineNode node : sortedNodes.values()) {
                ObjectNode n = nodeArr.addObject()
                        .put("id", node.id)
                        .put("kind", node.kind)
                        .put("track", node.track)
                        .put("label", node.label);
                n.set("config", sortJson(node.config, mapper));
            }
            ArrayNode edgeArr = canonical.putArray("edges");
            List<PipelineEdge> sortedEdges = new ArrayList<>(edges);
            sortedEdges.sort((a, b) -> (a.source + "\0" + a.target + "\0" + a.track)
                    .compareTo(b.source + "\0" + b.target + "\0" + b.track));
            for (PipelineEdge edge : sortedEdges) {
                edgeArr.addObject()
                        .put("source", edge.source)
                        .put("target", edge.target)
                        .put("track", edge.track);
            }
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(mapper.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Could not compute pipeline semantic digest.", e);
        }
    }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode root = mapper.createObjectNode()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("id", id)
                .put("name", name);
        if (!description.isEmpty()) {
            root.put("description", description);
        }
        ArrayNode nodesArr = root.putArray("nodes");
        for (PipelineNode node : nodes) {
            ObjectNode n = nodesArr.addObject()
                    .put("id", node.id)
                    .put("kind", node.kind)
                    .put("track", node.track)
                    .put("label", node.label);
            n.set("config", node.config.deepCopy());
        }
        ArrayNode edgesArr = root.putArray("edges");
        for (PipelineEdge edge : edges) {
            edgesArr.addObject()
                    .put("id", edge.id)
                    .put("source", edge.source)
                    .put("target", edge.target)
                    .put("track", edge.track);
        }
        ObjectNode layoutObj = root.putObject("layout");
        for (Map.Entry<String, NodePosition> entry : layout.entrySet()) {
            layoutObj.putObject(entry.getKey())
                    .put("x", entry.getValue().x)
                    .put("y", entry.getValue().y);
        }
        return root;
    }

    public static PipelineSpec fromJson(JsonNode root, ObjectMapper mapper) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Pipeline definition must be a JSON object.");
        }
        rejectSecrets(root);
        if (!root.path("schemaVersion").isIntegralNumber() || root.path("schemaVersion").asInt() != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Pipeline requires schemaVersion 1.");
        }
        String id = root.path("id").asText("").trim();
        String name = root.path("name").asText("").trim();
        String description = root.path("description").asText("");
        if (!root.path("nodes").isArray()) {
            throw new IllegalArgumentException("Pipeline requires a nodes array.");
        }
        if (!root.path("edges").isArray()) {
            throw new IllegalArgumentException("Pipeline requires an edges array.");
        }
        List<PipelineNode> nodes = new ArrayList<>();
        for (JsonNode item : root.path("nodes")) {
            if (!item.isObject()) {
                throw new IllegalArgumentException("Each pipeline node must be an object.");
            }
            String kind = item.path("kind").asText("").trim();
            String track = item.path("track").asText("").trim();
            if (track.isEmpty()) {
                track = ("llm-extract".equals(kind) || "human-review".equals(kind)) ? "rdf-facts" : "sql-relation";
            }
            ObjectNode config = item.path("config").isObject()
                    ? (ObjectNode) item.path("config").deepCopy()
                    : mapper.createObjectNode();
            if ("rule-transform".equals(kind)) {
                String op = config.path("operator").asText("project-filter");
                if (!RULE_OPERATORS.contains(op)) {
                    throw new IllegalArgumentException("Unsupported rule-transform operator: " + op);
                }
            }
            nodes.add(new PipelineNode(
                    item.path("id").asText("").trim(),
                    kind,
                    track,
                    item.path("label").asText("").trim(),
                    config));
        }
        List<PipelineEdge> edges = new ArrayList<>();
        for (JsonNode item : root.path("edges")) {
            if (!item.isObject()) {
                throw new IllegalArgumentException("Each pipeline edge must be an object.");
            }
            String sourceId = item.path("source").asText("").trim();
            String targetId = item.path("target").asText("").trim();
            String track = item.path("track").asText("sql-relation").trim();
            edges.add(new PipelineEdge(item.path("id").asText(""), sourceId, targetId, track));
        }
        Map<String, NodePosition> layout = new LinkedHashMap<>();
        JsonNode layoutNode = root.path("layout");
        if (layoutNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = layoutNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode pos = entry.getValue();
                if (pos != null && pos.isObject()) {
                    layout.put(entry.getKey(), new NodePosition(pos.path("x").asDouble(0.0), pos.path("y").asDouble(0.0)));
                }
            }
        }
        return new PipelineSpec(id, name, description, nodes, edges, layout);
    }

    public static void rejectSecrets(JsonNode node) {
        if (node == null || node.isNull()) return;
        if (node.isArray()) {
            for (JsonNode child : node) rejectSecrets(child);
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                String key = entry.getKey();
                if (FORBIDDEN_SECRET_KEY.matcher(key).find()) {
                    throw new IllegalArgumentException("Plaintext credentials are prohibited in pipeline specs (key '" + key + "').");
                }
                JsonNode val = entry.getValue();
                if (val.isTextual() && SECRET_IN_URL.matcher(val.asText()).find()) {
                    throw new IllegalArgumentException("Credentials are prohibited inside URLs in pipeline specs.");
                }
                rejectSecrets(val);
            }
        }
    }

    private static JsonNode sortJson(JsonNode node, ObjectMapper mapper) {
        if (node == null || !node.isObject()) {
            if (node != null && node.isArray()) {
                ArrayNode copy = mapper.createArrayNode();
                for (JsonNode item : node) copy.add(sortJson(item, mapper));
                return copy;
            }
            return node == null ? mapper.nullNode() : node.deepCopy();
        }
        Map<String, JsonNode> sorted = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            sorted.put(e.getKey(), sortJson(e.getValue(), mapper));
        }
        ObjectNode out = mapper.createObjectNode();
        for (Map.Entry<String, JsonNode> e : sorted.entrySet()) {
            out.set(e.getKey(), e.getValue());
        }
        return out;
    }

    public static String sqlSafeIdentifierPart(String raw) {
        return raw.replaceAll("[^A-Za-z0-9_]", "_");
    }

    public static String lensRelationName(String pipelineId, String nodeId) {
        return "p_" + sqlSafeIdentifierPart(pipelineId) + "__" + sqlSafeIdentifierPart(nodeId);
    }

    public static boolean isValidPipelineId(String id) {
        return id != null && SAFE_ID.matcher(id).matches();
    }
}

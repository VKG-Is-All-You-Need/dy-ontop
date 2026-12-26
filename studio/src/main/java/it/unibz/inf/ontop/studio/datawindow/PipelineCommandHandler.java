package it.unibz.inf.ontop.studio.datawindow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.StudioToolValidationException;
import it.unibz.inf.ontop.studio.pipeline.OntopLensesCompilerVisitor;
import it.unibz.inf.ontop.studio.pipeline.PipelineSpec;
import it.unibz.inf.ontop.studio.pipeline.PipelineStore;
import it.unibz.inf.ontop.studio.pipeline.ProvenanceMaterializerVisitor;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared handler for `dyontop workspace project-pipeline` and the 3 static pipeline MCP tools. */
public final class PipelineCommandHandler {
    private PipelineCommandHandler() {}

    public static ObjectNode handleCommand(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        ObjectMapper mapper = StudioSourceSupport.json();
        String op = request.path("operation").asText("preview");
        String pipelineId = request.path("pipelineId").asText(
                request.path("pipeline-id").asText(PipelineStore.STARTER_ID));

        switch (op) {
            case "list":
                return list(root, mapper);
            case "create": {
                String newId = request.path("pipelineId").asText(request.path("id").asText("")).trim();
                String newName = request.path("name").asText("").trim();
                if (!PipelineSpec.isValidPipelineId(newId)) {
                    throw new IllegalArgumentException("Invalid pipeline id: " + newId);
                }
                if (newName.isEmpty()) newName = newId;
                java.nio.file.Path existingPath = PipelineStore.pipelinePath(root, newId);
                if (java.nio.file.Files.exists(existingPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("Pipeline already exists: " + newId);
                }
                PipelineSpec starter = PipelineStore.synthesizeStarter(root, mapper);
                PipelineSpec created = new PipelineSpec(newId, newName, starter.description,
                        starter.nodes, starter.edges, starter.layout);
                PipelineStore.LoadedPipeline saved = PipelineStore.save(root, created, "", mapper);
                ObjectNode out = mapper.createObjectNode().put("ok", true).put("pipelineId", saved.spec.id)
                        .put("revision", saved.revision);
                out.set("spec", saved.spec.toJson(mapper));
                out.set("pipelines", list(root, mapper).path("pipelines"));
                return out;
            }
            case "rename": {
                String newName = request.path("name").asText("").trim();
                PipelineStore.LoadedPipeline saved = PipelineStore.rename(root, pipelineId, newName, mapper);
                ObjectNode out = mapper.createObjectNode().put("ok", true).put("pipelineId", saved.spec.id)
                        .put("name", saved.spec.name).put("revision", saved.revision);
                out.set("pipelines", list(root, mapper).path("pipelines"));
                return out;
            }
            case "delete": {
                boolean deleted = PipelineStore.delete(root, pipelineId);
                ObjectNode out = mapper.createObjectNode().put("ok", true).put("pipelineId", pipelineId)
                        .put("deleted", deleted);
                out.set("pipelines", list(root, mapper).path("pipelines"));
                return out;
            }
            case "compile": {
                PipelineStore.LoadedPipeline loaded = resolvePipelineOrInline(root, pipelineId, request, mapper);
                OverrideStore.LoadedOverrides overrides = OverrideStore.load(root, loaded.spec.id, mapper);
                Map<String, List<String>> baseRel = inferBaseRelations(loaded.spec);
                OntopLensesCompilerVisitor.CompileResult compiled = OntopLensesCompilerVisitor.compile(
                        loaded.spec, baseRel, OverrideStore.toCompilerRows(overrides), mapper);
                ObjectNode out = mapper.createObjectNode()
                        .put("ok", true)
                        .put("pipelineId", loaded.spec.id)
                        .put("semanticDigest", loaded.spec.semanticDigest(mapper))
                        .put("lensesText", compiled.lensesText)
                        .put("obdaMapping", compiled.obdaMapping)
                        .put("shapesTurtle", compiled.shapesTurtle);
                out.set("lensesJson", compiled.lensesJson);
                ArrayNode warnings = out.putArray("warnings");
                for (String w : compiled.warnings) warnings.add(w);
                return out;
            }
            case "preview": {
                PipelineStore.LoadedPipeline loaded = resolvePipelineOrInline(root, pipelineId, request, mapper);
                OverrideStore.LoadedOverrides overrides = OverrideStore.load(root, loaded.spec.id, mapper);
                String nodeId = request.path("nodeId").asText(request.path("node-id").asText(""));
                int limit = request.path("limit").isIntegralNumber()
                        ? request.path("limit").asInt(SemanticDataWindowSession.DEFAULT_LIMIT)
                        : SemanticDataWindowSession.DEFAULT_LIMIT;
                return SemanticDataWindowSession.preview(root, loaded.spec, nodeId, overrides, limit, effectiveData, mapper);
            }
            case "inspect": {
                return inspect(root, pipelineId,
                        request.path("node-id").asText(request.path("nodeId").asText("")),
                        request.path("buffer").asText("errorReview"),
                        request.path("limit").isIntegralNumber() ? request.path("limit").asInt(25) : 25,
                        effectiveData);
            }
            case "propose": {
                JsonNode proposal = request.path("proposal");
                String saveAs = request.path("save-as").asText(request.path("saveAs").asText(""));
                return propose(root, pipelineId, proposal, saveAs, effectiveData);
            }
            case "materialize": {
                return materialize(root, pipelineId, request, effectiveData, mapper);
            }
            default:
                throw new IllegalArgumentException("Unknown project-pipeline operation: " + op);
        }
    }

    public static ObjectNode list(Path projectRoot, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectNode out = mapper.createObjectNode().put("ok", true);
        ArrayNode arr = out.putArray("pipelines");
        for (ObjectNode item : PipelineStore.list(root, mapper)) {
            arr.add(item);
        }
        return out;
    }

    private static final List<String> ALLOWED_BUFFERS = List.of(
            "errorReview", "primary", "filtered", "originalShadow",
            "error", "review", "filter", "original");
    private static final Set<String> FULL_MODE_KEYS = Set.of("schemaVersion", "id", "name", "description", "nodes", "edges", "layout");
    private static final Set<String> PATCH_MODE_KEYS = Set.of("schemaVersion", "id", "name", "description",
            "upsertNodes", "removeNodeIds", "upsertEdges", "removeEdgeIds", "layout");
    private static final Set<String> NODE_KEYS = Set.of("id", "kind", "track", "label", "config");
    private static final Set<String> EDGE_KEYS = Set.of("id", "source", "target", "from", "to", "track");

    public static ObjectNode inspect(Path projectRoot, String pipelineId, String nodeId,
                                     String buffer, int limit, Path dataDir) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        int bounded = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 50));
        String normalizedBuffer = (buffer == null || buffer.isBlank()) ? "errorReview" : buffer.trim();
        String key;
        switch (normalizedBuffer.toLowerCase(java.util.Locale.ROOT)) {
            case "primary": key = "primary"; break;
            case "filtered": case "filter": key = "filtered"; break;
            case "original": case "originalshadow": key = "originalShadow"; break;
            case "error": case "errorreview": case "review": key = "errorReview"; break;
            default:
                throw StudioToolValidationException.invalidEnum(
                        "buffer",
                        normalizedBuffer,
                        "Unsupported pipeline buffer '" + normalizedBuffer + "'. Choose one of: " + String.join(", ", ALLOWED_BUFFERS) + ".",
                        ALLOWED_BUFFERS);
        }

        PipelineStore.LoadedPipeline loaded = PipelineStore.load(projectRoot,
                pipelineId == null || pipelineId.isBlank() ? PipelineStore.STARTER_ID : pipelineId, mapper);
        OverrideStore.LoadedOverrides overrides = OverrideStore.load(projectRoot, loaded.spec.id, mapper);
        ObjectNode preview = SemanticDataWindowSession.preview(
                projectRoot, loaded.spec, nodeId, overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);

        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("pipelineId", loaded.spec.id)
                .put("activeNodeId", preview.path("activeNodeId").asText(""))
                .put("buffer", key)
                .put("semanticDigest", preview.path("semanticDigest").asText(""));
        out.set("spec", loaded.spec.toJson(mapper));
        out.set("counts", preview.path("counts"));
        out.set("columnQuality", preview.path("columnQuality"));
        out.set("warnings", preview.path("warnings").isArray() ? preview.path("warnings") : mapper.createArrayNode());
        if (preview.has("sqlError")) {
            out.set("sqlError", preview.get("sqlError"));
        }
        if (preview.has("availableColumns")) {
            out.set("availableColumns", preview.get("availableColumns"));
        }
        ArrayNode rows = out.putArray("rows");
        JsonNode src = preview.path(key);
        for (int i = 0; i < Math.min(src.size(), bounded); i++) {
            rows.add(src.get(i));
        }
        out.put("truncated", src.size() > bounded);
        return out;
    }

    public static ObjectNode propose(Path projectRoot, String pipelineId, JsonNode proposalJson,
                                     String saveAs, Path dataDir) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        String targetId = (pipelineId == null || pipelineId.isBlank()) ? PipelineStore.STARTER_ID : pipelineId;
        PipelineStore.LoadedPipeline baseline = PipelineStore.load(projectRoot, targetId, mapper);
        ObjectNode proposalObj = StudioToolValidationException.coerceJsonObject(
                proposalJson, "proposal", PipelineSpec.MAX_BYTES);

        boolean hasFull = proposalObj.has("nodes") || proposalObj.has("edges");
        boolean hasPatch = proposalObj.has("upsertNodes") || proposalObj.has("removeNodeIds")
                || proposalObj.has("upsertEdges") || proposalObj.has("removeEdgeIds");
        if (hasFull && hasPatch) {
            ArrayNode errs = mapper.createArrayNode();
            errs.add(StudioToolValidationException.errorItem("proposal", "mixed",
                    "Do not mix full-DAG fields (nodes/edges) with incremental patch fields (upsertNodes/removeNodeIds/upsertEdges/removeEdgeIds).", null));
            throw StudioToolValidationException.validationErrors(
                    "Choose EITHER full-DAG mode OR incremental patch mode.", errs,
                    PipelineSpec.allowedValuesNode(mapper), PipelineSpec.EXPECTED_SHAPE);
        }
        if (!hasFull && !hasPatch) {
            ArrayNode errs = mapper.createArrayNode();
            errs.add(StudioToolValidationException.errorItem("proposal", proposalObj.toString().length() > 80 ? "object" : proposalObj.toString(),
                    "Proposal contains no pipeline changes. Supply nodes/edges (full DAG) or upsertNodes/removeNodeIds/upsertEdges/removeEdgeIds (incremental patch).", null));
            throw StudioToolValidationException.validationErrors(
                    "Empty pipeline proposal.", errs, PipelineSpec.allowedValuesNode(mapper), PipelineSpec.EXPECTED_SHAPE);
        }

        ObjectNode normalizedProposal = hasPatch
                ? mergeIncrementalPatch(baseline.spec, targetId, proposalObj, mapper)
                : normalizeFullProposal(baseline.spec, targetId, proposalObj, mapper);

        PipelineSpec proposedSpec = PipelineSpec.fromJson(normalizedProposal, mapper);

        OverrideStore.LoadedOverrides overrides = OverrideStore.load(projectRoot, targetId, mapper);
        ObjectNode beforePreview = SemanticDataWindowSession.preview(
                projectRoot, baseline.spec, "", overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);
        ObjectNode afterPreview = SemanticDataWindowSession.preview(
                projectRoot, proposedSpec, "", overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);

        String beforeSqlErr = beforePreview.path("sqlError").asText("");
        String afterSqlErr = afterPreview.path("sqlError").asText("");
        if (!afterSqlErr.isEmpty() && !afterSqlErr.equals(beforeSqlErr)) {
            ObjectNode fail = mapper.createObjectNode()
                    .put("ok", false)
                    .put("code", "PIPELINE_SQL_ERROR")
                    .put("message", "Proposed pipeline failed SQL preview: " + afterSqlErr)
                    .put("sqlError", afterSqlErr);
            if (afterPreview.has("availableColumns")) {
                fail.set("availableColumns", afterPreview.get("availableColumns").deepCopy());
            }
            return fail;
        }

        String draftFile = PipelineStore.saveDraft(projectRoot, targetId, proposedSpec, saveAs, mapper);
        ArrayNode remaining = mapper.createArrayNode();
        JsonNode afterErrs = afterPreview.path("errorReview");
        for (int i = 0; i < Math.min(afterErrs.size(), 25); i++) {
            remaining.add(afterErrs.get(i));
        }
        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("pipelineId", targetId)
                .put("draftFile", draftFile)
                .put("beforeErrorCount", beforePreview.path("counts").path("errorReview").asInt(0))
                .put("afterErrorCount", afterPreview.path("counts").path("errorReview").asInt(0))
                .put("lensesPreview", afterPreview.path("lensesText").asText(""));
        out.set("remainingErrors", remaining);
        if (afterPreview.has("warnings")) {
            out.set("warnings", afterPreview.get("warnings").deepCopy());
        }
        return out;
    }

    private static ObjectNode normalizeFullProposal(PipelineSpec baseline,
                                                    String targetId,
                                                    ObjectNode proposalObj,
                                                    ObjectMapper mapper) {
        ArrayNode errs = mapper.createArrayNode();
        checkUnknownKeys(proposalObj, FULL_MODE_KEYS, "", errs);
        ObjectNode normalized = proposalObj.deepCopy();
        if (!normalized.has("id")) normalized.put("id", targetId);
        if (!normalized.has("schemaVersion")) normalized.put("schemaVersion", PipelineSpec.SCHEMA_VERSION);
        if (!normalized.has("name")) normalized.put("name", baseline.name);
        if (!normalized.has("layout")) normalized.set("layout", baseline.toJson(mapper).path("layout"));

        Map<String, String> trackByNode = new LinkedHashMap<>();
        if (normalized.path("nodes").isArray()) {
            for (int i = 0; i < normalized.path("nodes").size(); i++) {
                JsonNode n = normalized.path("nodes").get(i);
                if (!n.isObject()) continue;
                checkUnknownKeys(n, NODE_KEYS, "nodes[" + i + "]", errs);
                String nId = n.path("id").asText("").trim();
                String kind = n.path("kind").asText("").trim();
                String track = n.path("track").asText("").trim();
                if (track.isEmpty()) {
                    track = ("llm-extract".equals(kind) || "human-review".equals(kind)) ? "rdf-facts" : "sql-relation";
                }
                if (!nId.isEmpty()) trackByNode.put(nId, track);
            }
        }
        if (normalized.path("edges").isArray()) {
            ArrayNode normEdges = mapper.createArrayNode();
            for (int i = 0; i < normalized.path("edges").size(); i++) {
                JsonNode e = normalized.path("edges").get(i);
                normEdges.add(normalizeEdge(e, "edges[" + i + "]", trackByNode, errs, mapper));
            }
            normalized.set("edges", normEdges);
        }
        if (errs.size() > 0) {
            throw StudioToolValidationException.validationErrors(
                    "Invalid pipeline proposal (" + errs.size() + " error(s)): " + errs.get(0).path("message").asText(),
                    errs, PipelineSpec.allowedValuesNode(mapper), PipelineSpec.EXPECTED_SHAPE);
        }
        return normalized;
    }

    private static ObjectNode mergeIncrementalPatch(PipelineSpec baseline,
                                                    String targetId,
                                                    ObjectNode patchObj,
                                                    ObjectMapper mapper) {
        ArrayNode errs = mapper.createArrayNode();
        checkUnknownKeys(patchObj, PATCH_MODE_KEYS, "", errs);

        ObjectNode baseJson = baseline.toJson(mapper);
        Map<String, ObjectNode> nodesById = new LinkedHashMap<>();
        for (JsonNode n : baseJson.path("nodes")) {
            nodesById.put(n.path("id").asText(), (ObjectNode) n.deepCopy());
        }
        List<ObjectNode> edges = new ArrayList<>();
        for (JsonNode e : baseJson.path("edges")) {
            edges.add((ObjectNode) e.deepCopy());
        }

        if (patchObj.has("removeNodeIds")) {
            if (!patchObj.get("removeNodeIds").isArray()) {
                errs.add(StudioToolValidationException.errorItem("removeNodeIds", patchObj.get("removeNodeIds").getNodeType().name(),
                        "removeNodeIds must be an array of node ids.", null));
            } else {
                Set<String> removed = new LinkedHashSet<>();
                for (int i = 0; i < patchObj.get("removeNodeIds").size(); i++) {
                    JsonNode item = patchObj.get("removeNodeIds").get(i);
                    if (!item.isTextual() || item.asText().isBlank()) {
                        errs.add(StudioToolValidationException.errorItem("removeNodeIds[" + i + "]", item.asText(""),
                                "Each entry in removeNodeIds must be a non-empty string.", null));
                    } else {
                        removed.add(item.asText().trim());
                    }
                }
                for (String id : removed) nodesById.remove(id);
                edges.removeIf(e -> removed.contains(e.path("source").asText()) || removed.contains(e.path("target").asText()));
            }
        }

        if (patchObj.has("removeEdgeIds")) {
            if (!patchObj.get("removeEdgeIds").isArray()) {
                errs.add(StudioToolValidationException.errorItem("removeEdgeIds", patchObj.get("removeEdgeIds").getNodeType().name(),
                        "removeEdgeIds must be an array of edge ids.", null));
            } else {
                Set<String> removedEdges = new LinkedHashSet<>();
                for (int i = 0; i < patchObj.get("removeEdgeIds").size(); i++) {
                    JsonNode item = patchObj.get("removeEdgeIds").get(i);
                    if (!item.isTextual() || item.asText().isBlank()) {
                        errs.add(StudioToolValidationException.errorItem("removeEdgeIds[" + i + "]", item.asText(""),
                                "Each entry in removeEdgeIds must be a non-empty string.", null));
                    } else {
                        removedEdges.add(item.asText().trim());
                    }
                }
                edges.removeIf(e -> removedEdges.contains(e.path("id").asText()));
            }
        }

        if (patchObj.has("upsertNodes")) {
            if (!patchObj.get("upsertNodes").isArray()) {
                errs.add(StudioToolValidationException.errorItem("upsertNodes", patchObj.get("upsertNodes").getNodeType().name(),
                        "upsertNodes must be an array of node objects.", null));
            } else {
                for (int i = 0; i < patchObj.get("upsertNodes").size(); i++) {
                    JsonNode item = patchObj.get("upsertNodes").get(i);
                    String p = "upsertNodes[" + i + "]";
                    if (!item.isObject()) {
                        errs.add(StudioToolValidationException.errorItem(p, item.getNodeType().name(),
                                "Each upsertNodes entry must be an object.", null));
                        continue;
                    }
                    checkUnknownKeys(item, NODE_KEYS, p, errs);
                    String id = item.path("id").asText("").trim();
                    if (id.isEmpty()) {
                        errs.add(StudioToolValidationException.errorItem(p + ".id", "",
                                "Each upsertNodes entry requires a non-empty 'id'.", null));
                        continue;
                    }
                    ObjectNode existing = nodesById.get(id);
                    ObjectNode merged = existing == null ? mapper.createObjectNode().put("id", id) : existing.deepCopy();
                    if (item.has("kind")) merged.set("kind", item.get("kind").deepCopy());
                    if (item.has("track")) merged.set("track", item.get("track").deepCopy());
                    if (item.has("label")) merged.set("label", item.get("label").deepCopy());
                    if (item.has("config")) {
                        if (!item.get("config").isObject()) {
                            errs.add(StudioToolValidationException.errorItem(p + ".config", item.get("config").getNodeType().name(),
                                    "Node config must be a JSON object.", null));
                        } else {
                            ObjectNode mergedCfg = merged.path("config").isObject()
                                    ? (ObjectNode) merged.path("config").deepCopy()
                                    : mapper.createObjectNode();
                            mergedCfg.setAll((ObjectNode) item.get("config").deepCopy());
                            merged.set("config", mergedCfg);
                        }
                    } else if (!merged.has("config")) {
                        merged.putObject("config");
                    }
                    nodesById.put(id, merged);
                }
            }
        }

        Map<String, String> trackByNode = new LinkedHashMap<>();
        for (Map.Entry<String, ObjectNode> entry : nodesById.entrySet()) {
            ObjectNode n = entry.getValue();
            String kind = n.path("kind").asText("").trim();
            String track = n.path("track").asText("").trim();
            if (track.isEmpty()) {
                track = ("llm-extract".equals(kind) || "human-review".equals(kind)) ? "rdf-facts" : "sql-relation";
            }
            trackByNode.put(entry.getKey(), track);
        }

        if (patchObj.has("upsertEdges")) {
            if (!patchObj.get("upsertEdges").isArray()) {
                errs.add(StudioToolValidationException.errorItem("upsertEdges", patchObj.get("upsertEdges").getNodeType().name(),
                        "upsertEdges must be an array of edge objects.", null));
            } else {
                for (int i = 0; i < patchObj.get("upsertEdges").size(); i++) {
                    JsonNode norm = normalizeEdge(patchObj.get("upsertEdges").get(i),
                            "upsertEdges[" + i + "]", trackByNode, errs, mapper);
                    if (!norm.isObject()) continue;
                    ObjectNode edgeObj = (ObjectNode) norm;
                    String edgeId = edgeObj.path("id").asText("");
                    String src = edgeObj.path("source").asText("");
                    String tgt = edgeObj.path("target").asText("");
                    int matchIdx = -1;
                    for (int j = 0; j < edges.size(); j++) {
                        ObjectNode existingEdge = edges.get(j);
                        if ((!edgeId.isEmpty() && edgeId.equals(existingEdge.path("id").asText("")))
                                || (!src.isEmpty() && src.equals(existingEdge.path("source").asText(""))
                                && tgt.equals(existingEdge.path("target").asText("")))) {
                            matchIdx = j;
                            break;
                        }
                    }
                    if (matchIdx >= 0) edges.set(matchIdx, edgeObj);
                    else edges.add(edgeObj);
                }
            }
        }

        if (errs.size() > 0) {
            throw StudioToolValidationException.validationErrors(
                    "Invalid incremental pipeline patch (" + errs.size() + " error(s)): " + errs.get(0).path("message").asText(),
                    errs, PipelineSpec.allowedValuesNode(mapper), PipelineSpec.EXPECTED_SHAPE);
        }

        ObjectNode mergedSpec = mapper.createObjectNode()
                .put("schemaVersion", PipelineSpec.SCHEMA_VERSION)
                .put("id", patchObj.has("id") ? patchObj.path("id").asText(targetId) : targetId)
                .put("name", patchObj.has("name") ? patchObj.path("name").asText(baseline.name) : baseline.name);
        if (patchObj.has("description")) {
            mergedSpec.put("description", patchObj.path("description").asText(""));
        } else if (!baseline.description.isEmpty()) {
            mergedSpec.put("description", baseline.description);
        }
        ArrayNode nodesArr = mergedSpec.putArray("nodes");
        for (ObjectNode n : nodesById.values()) nodesArr.add(n);
        ArrayNode edgesArr = mergedSpec.putArray("edges");
        for (ObjectNode e : edges) edgesArr.add(e);
        ObjectNode layoutObj = baseJson.path("layout").isObject()
                ? (ObjectNode) baseJson.path("layout").deepCopy()
                : mapper.createObjectNode();
        if (patchObj.path("layout").isObject()) {
            layoutObj.setAll((ObjectNode) patchObj.path("layout").deepCopy());
        }
        mergedSpec.set("layout", layoutObj);
        return mergedSpec;
    }

    private static JsonNode normalizeEdge(JsonNode edge,
                                          String path,
                                          Map<String, String> trackByNode,
                                          ArrayNode errs,
                                          ObjectMapper mapper) {
        if (edge == null || !edge.isObject()) {
            errs.add(StudioToolValidationException.errorItem(path, edge == null ? "null" : edge.getNodeType().name(),
                    "Each pipeline edge must be an object.", null));
            return edge == null ? mapper.nullNode() : edge;
        }
        checkUnknownKeys(edge, EDGE_KEYS, path, errs);
        ObjectNode out = mapper.createObjectNode();
        String src = edge.path("source").asText("").trim();
        String from = edge.path("from").asText("").trim();
        if (!src.isEmpty() && !from.isEmpty() && !src.equals(from)) {
            errs.add(StudioToolValidationException.errorItem(path, src + " != " + from,
                    "Conflicting 'source' and 'from' fields on edge; supply only one.", null));
        }
        String effectiveSrc = !src.isEmpty() ? src : from;

        String tgt = edge.path("target").asText("").trim();
        String to = edge.path("to").asText("").trim();
        if (!tgt.isEmpty() && !to.isEmpty() && !tgt.equals(to)) {
            errs.add(StudioToolValidationException.errorItem(path, tgt + " != " + to,
                    "Conflicting 'target' and 'to' fields on edge; supply only one.", null));
        }
        String effectiveTgt = !tgt.isEmpty() ? tgt : to;

        String id = edge.path("id").asText("").trim();
        if (!id.isEmpty()) {
            out.put("id", id);
        } else if (!effectiveSrc.isEmpty() && !effectiveTgt.isEmpty()) {
            out.put("id", effectiveSrc + "->" + effectiveTgt);
        }
        out.put("source", effectiveSrc);
        out.put("target", effectiveTgt);
        String track = edge.path("track").asText("").trim();
        if (track.isEmpty()) {
            track = trackByNode.getOrDefault(effectiveSrc, "sql-relation");
        }
        out.put("track", track);
        return out;
    }

    private static void checkUnknownKeys(JsonNode obj, Set<String> allowed, String prefix, ArrayNode errs) {
        if (obj == null || !obj.isObject()) return;
        var names = obj.fieldNames();
        while (names.hasNext()) {
            String key = names.next();
            if (!allowed.contains(key)) {
                String path = prefix.isEmpty() ? key : prefix + "." + key;
                String hint = "";
                if ("type".equals(key) && allowed == NODE_KEYS) {
                    hint = " Use 'kind' instead of 'type'.";
                } else if ("name".equals(key) && allowed == NODE_KEYS) {
                    hint = " Use 'label' instead of 'name'.";
                } else if ("filterExpression".equals(key) && allowed == NODE_KEYS) {
                    hint = " Place 'filterExpression' inside 'config'.";
                }
                List<String> sortedAllowed = new ArrayList<>(allowed);
                java.util.Collections.sort(sortedAllowed);
                errs.add(StudioToolValidationException.errorItem(path, key,
                        "Unknown field '" + key + "'." + hint, sortedAllowed));
            }
        }
    }

    private static ObjectNode materialize(Path root, String pipelineId, JsonNode request,
                                          Path dataDir, ObjectMapper mapper) throws Exception {
        PipelineStore.LoadedPipeline loaded = resolvePipelineOrInline(root, pipelineId, request, mapper);
        OverrideStore.LoadedOverrides overrides = OverrideStore.load(root, loaded.spec.id, mapper);
        ObjectNode preview = SemanticDataWindowSession.preview(
                root, loaded.spec, "", overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);

        String lensesRel = request.path("lensesPath").asText("lenses.json");
        String factsRel = request.path("factsPath").asText("facts.nq");
        String shapesRel = request.path("shapesPath").asText("shapes.ttl");
        String lensesContent = preview.path("lensesText").asText("");
        String shapesContent = preview.path("shapesTurtle").asText("");

        Path lensesTarget = StudioSourceSupport.projectLocalFile(root, lensesRel);
        StudioSourceSupport.atomicWriteUtf8(lensesTarget, lensesContent);

        boolean wroteShapes = false;
        if (!shapesContent.isBlank()) {
            Path shapesTarget = StudioSourceSupport.projectLocalFile(root, shapesRel);
            StudioSourceSupport.atomicWriteUtf8(shapesTarget, shapesContent);
            wroteShapes = true;
        }

        // Materialize approved Track B document extractions with W3C PROV-O triples into facts.nq.
        Set<String> approvedChoices = new LinkedHashSet<>();
        if (request.path("approvedChoiceIds").isArray()) {
            for (JsonNode c : request.path("approvedChoiceIds")) {
                if (c.isTextual() && !c.asText().isBlank()) approvedChoices.add(c.asText().trim());
            }
        }
        // Automatically fold in PATCH_AND_ACCEPT document review overrides stored in OverrideStore.
        JsonNode reviewChoices = preview.path("documentReview").path("choices");
        Map<String, JsonNode> choiceById = new LinkedHashMap<>();
        Set<String> rejectedChoices = new LinkedHashSet<>();
        if (reviewChoices.isArray()) {
            for (JsonNode choice : reviewChoices) {
                String choiceId = choice.path("choiceId").asText("").trim();
                if (choiceId.isEmpty()) continue;
                choiceById.put(choiceId, choice);
                String sectionIri = choice.path("sectionIri").asText("");
                String anchorKey = SemanticDataWindowSession.docChoiceAnchorKey(loaded.spec.id, choiceId, sectionIri);
                OverrideStore.OverrideEntry ov = overrides.byAnchor.get(anchorKey);
                if (ov != null) {
                    if ("PATCH_AND_ACCEPT".equals(ov.decision)) {
                        approvedChoices.add(choiceId);
                    } else if ("REJECT_ROW".equals(ov.decision)) {
                        rejectedChoices.add(choiceId);
                    }
                }
            }
            // Transitively include non-rejected prerequisite entity choices so PROV-O materialization succeeds.
            List<String> queue = new ArrayList<>(approvedChoices);
            while (!queue.isEmpty()) {
                String id = queue.remove(queue.size() - 1);
                JsonNode choice = choiceById.get(id);
                if (choice == null || !choice.path("requires").isArray()) continue;
                for (JsonNode req : choice.path("requires")) {
                    String reqId = req.asText("").trim();
                    if (!reqId.isEmpty() && !rejectedChoices.contains(reqId) && approvedChoices.add(reqId)) {
                        queue.add(reqId);
                    }
                }
            }
            approvedChoices.removeAll(rejectedChoices);
        }
        String existingFacts = "";
        Path factsTarget = StudioSourceSupport.projectLocalFile(root, factsRel);
        if (java.nio.file.Files.isRegularFile(factsTarget, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            existingFacts = new String(StudioSourceSupport.readProjectBytes(factsTarget, StudioSourceSupport.maxWorkspaceBytes()),
                    java.nio.charset.StandardCharsets.UTF_8);
        } else {
            existingFacts = StudioSourceSupport.readProjectOntologyDraft(root).path("documents").path("facts").asText("");
        }
        boolean wroteFacts = false;
        if (!approvedChoices.isEmpty()) {
            String nextFacts = ProvenanceMaterializerVisitor.materializeWithProvO(
                    existingFacts, loaded.spec.id, loaded.spec.semanticDigest(mapper),
                    preview.path("documentReview"), approvedChoices, Instant.now());
            StudioSourceSupport.atomicWriteUtf8(factsTarget, nextFacts);
            wroteFacts = true;
        }

        boolean updateManifest = request.path("updateProjectConfig").asBoolean(true);
        boolean manifestLensesBound = false;
        if (updateManifest) {
            ObjectNode candidateDraft = StudioSourceSupport.readProjectOntologyDraft(root);
            boolean hasJdbc = !candidateDraft.path("documents").path("jdbc").asText("").isBlank();
            boolean hasMapping = !candidateDraft.path("documents").path("mapping").asText("").isBlank();
            boolean lensesCompatible = false;
            if (hasJdbc && hasMapping) {
                candidateDraft.withObjectProperty("documents").put("lenses", lensesContent);
                try {
                    ObjectNode validated = StudioSourceSupport.runOntopOperation(candidateDraft, "validate", "", dataDir);
                    lensesCompatible = validated.path("ok").asBoolean(false);
                } catch (Exception ignored) {
                    lensesCompatible = false;
                }
            }
            if (lensesCompatible || wroteFacts) {
                ObjectNode status = StudioSourceSupport.readProjectOntologyStatus(root);
                ObjectNode config = status.path("config").isObject()
                        ? (ObjectNode) status.path("config").deepCopy()
                        : mapper.createObjectNode().put("schemaVersion", 1);
                ObjectNode files = config.withObjectProperty("files");
                if (lensesCompatible) {
                    files.put("lenses", lensesRel);
                    manifestLensesBound = true;
                }
                if (wroteFacts) {
                    files.put("facts", factsRel);
                }
                StudioSourceSupport.saveProjectOntologyStatus(root, config, status.path("revision").asText(""));
            }
        }

        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("pipelineId", loaded.spec.id)
                .put("lensesFile", lensesRel)
                .put("lensesBytes", lensesContent.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .put("factsUpdated", wroteFacts)
                .put("approvedChoiceCount", approvedChoices.size())
                .put("shapesUpdated", wroteShapes)
                .put("manifestLensesBound", manifestLensesBound)
                .put("ontopValidated", preview.path("ontopValidated").asBoolean(false))
                .put("ontopTripleCount", preview.path("ontopTripleCount").asInt(0))
                .put("sqlPlan", preview.path("sqlPlan").asText(""));
        out.set("counts", preview.path("counts"));
        return out;
    }

    private static PipelineStore.LoadedPipeline resolvePipelineOrInline(Path root, String pipelineId,
                                                                        JsonNode request, ObjectMapper mapper) throws Exception {
        if (request.has("pipeline") && request.path("pipeline").isObject()) {
            PipelineSpec inline = PipelineSpec.fromJson(request.path("pipeline"), mapper);
            return new PipelineStore.LoadedPipeline(inline, "", false, false, "");
        }
        return PipelineStore.load(root, pipelineId, mapper);
    }

    private static Map<String, List<String>> inferBaseRelations(PipelineSpec spec) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (PipelineSpec.PipelineNode n : spec.nodes) {
            if ("sql-relation".equals(n.track) && "source".equals(n.kind)) {
                String table = n.config.path("table").asText("").trim();
                out.put(n.id, List.of(table.isEmpty() ? ("src_" + PipelineSpec.sqlSafeIdentifierPart(n.id)) : table));
            }
        }
        return out;
    }
}

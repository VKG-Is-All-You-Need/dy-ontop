package it.unibz.inf.ontop.studio.datawindow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.pipeline.OntopLensesCompilerVisitor;
import it.unibz.inf.ontop.studio.pipeline.PipelineSpec;
import it.unibz.inf.ontop.studio.pipeline.PipelineStore;
import it.unibz.inf.ontop.studio.pipeline.ProvenanceMaterializerVisitor;

import java.nio.file.Path;
import java.time.Instant;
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

    public static ObjectNode inspect(Path projectRoot, String pipelineId, String nodeId,
                                     String buffer, int limit, Path dataDir) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        int bounded = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 50));
        PipelineStore.LoadedPipeline loaded = PipelineStore.load(projectRoot,
                pipelineId == null || pipelineId.isBlank() ? PipelineStore.STARTER_ID : pipelineId, mapper);
        OverrideStore.LoadedOverrides overrides = OverrideStore.load(projectRoot, loaded.spec.id, mapper);
        ObjectNode preview = SemanticDataWindowSession.preview(
                projectRoot, loaded.spec, nodeId, overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);

        String normalizedBuffer = (buffer == null || buffer.isBlank()) ? "errorReview" : buffer.trim();
        String key;
        switch (normalizedBuffer.toLowerCase()) {
            case "primary": key = "primary"; break;
            case "filtered": case "filter": key = "filtered"; break;
            case "original": case "originalshadow": key = "originalShadow"; break;
            case "error": case "errorreview": case "review": default: key = "errorReview"; break;
        }
        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("pipelineId", loaded.spec.id)
                .put("activeNodeId", preview.path("activeNodeId").asText(""))
                .put("buffer", key)
                .put("semanticDigest", preview.path("semanticDigest").asText(""));
        out.set("counts", preview.path("counts"));
        out.set("columnQuality", preview.path("columnQuality"));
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
        if (proposalJson == null || !proposalJson.isObject()) {
            throw new IllegalArgumentException("Supply a proposal JSON pipeline object.");
        }
        ObjectNode normalizedProposal = proposalJson.deepCopy();
        if (!normalizedProposal.has("id")) normalizedProposal.put("id", targetId);
        if (!normalizedProposal.has("schemaVersion")) normalizedProposal.put("schemaVersion", PipelineSpec.SCHEMA_VERSION);
        if (!normalizedProposal.has("name")) normalizedProposal.put("name", baseline.spec.name);
        if (!normalizedProposal.has("layout")) normalizedProposal.set("layout", baseline.spec.toJson(mapper).path("layout"));
        PipelineSpec proposedSpec = PipelineSpec.fromJson(normalizedProposal, mapper);

        OverrideStore.LoadedOverrides overrides = OverrideStore.load(projectRoot, targetId, mapper);
        ObjectNode beforePreview = SemanticDataWindowSession.preview(
                projectRoot, baseline.spec, "", overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);
        ObjectNode afterPreview = SemanticDataWindowSession.preview(
                projectRoot, proposedSpec, "", overrides, SemanticDataWindowSession.DEFAULT_LIMIT, dataDir, mapper);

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
        return out;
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

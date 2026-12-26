package it.unibz.inf.ontop.studio.modeler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.StudioToolValidationException;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Shared command dispatcher for `dyontop workspace project-modeler`, workbench RPC,
 * and the two static MCP tools (`workspace_ontology_inspect`, `workspace_ontology_propose`).
 */
public final class ModelerCommandHandler {
    private ModelerCommandHandler() {}

    public static ObjectNode handleCommand(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        String op = request.path("operation").asText("scene");

        switch (op) {
            case "scene":
                return ModelerDraftService.loadScene(root, effectiveData);
            case "catalog": {
                ObjectNode candidate = ModelerDraftService.buildCandidateWorkspaceDraft(root);
                return RelationCatalogResolver.resolve(root, candidate, effectiveData).toJson(StudioSourceSupport.json());
            }
            case "apply-ops":
                return ModelerDraftService.applyOps(root, request, effectiveData);
            case "save-raw":
                return ModelerDraftService.saveRaw(root, request, effectiveData);
            case "validate": {
                ObjectNode candidate = ModelerDraftService.buildCandidateWorkspaceDraft(root);
                RelationCatalogResolver.Catalog catalog = RelationCatalogResolver.resolve(root, candidate, effectiveData);
                return ModelerValidator.validate(root, candidate, catalog, effectiveData);
            }
            case "diff":
                return ModelerDraftService.readDiff(root);
            case "publish":
                return ModelerDraftService.publish(root, request, effectiveData);
            case "discard":
                return ModelerDraftService.discard(root);
            case "sql-preview":
                return sqlPreview(root, request, effectiveData);
            default:
                throw new IllegalArgumentException("Unknown project-modeler operation: " + op);
        }
    }

    private static ObjectNode sqlPreview(Path root, JsonNode request, Path dataDir) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        ObjectNode candidate = ModelerDraftService.buildCandidateWorkspaceDraft(root);
        String classIri = request.path("classIri").asText("").trim();
        String sparql = request.path("query").asText("").trim();
        if (sparql.isEmpty()) {
            if (classIri.isEmpty()) {
                return mapper.createObjectNode().put("ok", false).put("message", "Supply classIri or query for SQL preview.");
            }
            String checked = StudioSourceSupport.checkAbsoluteIriTerm(classIri);
            sparql = "SELECT ?s WHERE { ?s a " + checked + " } LIMIT 5";
        }
        try {
            ObjectNode res = StudioSourceSupport.runOntopOperation(candidate, "plan", sparql, dataDir);
            if (res.path("ok").asBoolean(false)) {
                return res.put("sparql", sparql);
            }
            return res;
        } catch (Exception e) {
            return mapper.createObjectNode()
                    .put("ok", false)
                    .put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private static final List<String> ALLOWED_VIEWS = List.of("summary", "tbox", "mappings", "shapes", "draft_diff");

    public static ObjectNode mcpInspect(Path projectRoot, String view, String focusIri, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        ObjectMapper mapper = StudioSourceSupport.json();
        String rawView = (view == null || view.isBlank()) ? "summary" : view.strip();
        String mode = rawView.toLowerCase(Locale.ROOT);
        if (!ALLOWED_VIEWS.contains(mode)) {
            String hint = "shacl".equals(mode) ? " Did you mean view='shapes'?" : "";
            throw StudioToolValidationException.invalidEnum(
                    "view",
                    rawView,
                    "Unsupported ontology inspect view '" + rawView + "'." + hint + " Choose one of: " + String.join(", ", ALLOWED_VIEWS) + ".",
                    ALLOWED_VIEWS);
        }

        if ("draft_diff".equals(mode)) {
            return ModelerDraftService.readDiff(root);
        }
        ObjectNode scene = ModelerDraftService.loadScene(root, effectiveData);
        if ("summary".equals(mode)) {
            ObjectNode out = mapper.createObjectNode()
                    .put("ok", true)
                    .put("view", "summary")
                    .put("topology", scene.path("topology").asText(""))
                    .put("hasDraft", scene.path("hasDraft").asBoolean(false))
                    .put("draftRevision", scene.path("draftRevision").asText(""))
                    .put("classCount", scene.path("nodes").size())
                    .put("edgeCount", scene.path("edges").size())
                    .put("objectPropertyCount", scene.path("objectProperties").size())
                    .put("dataPropertyCount", scene.path("dataProperties").size())
                    .put("mappingCount", scene.path("mappings").size())
                    .put("shaclShapeCount", scene.path("shaclShapeCount").asInt(0));
            if (scene.has("diffSummary")) out.set("diffSummary", scene.get("diffSummary"));
            return out;
        }
        if ("mappings".equals(mode)) {
            ObjectNode candidate = ModelerDraftService.buildCandidateWorkspaceDraft(root);
            ObjectNode out = mapper.createObjectNode().put("ok", true).put("view", "mappings");
            out.set("mappings", scene.path("mappings"));
            out.set("catalog", RelationCatalogResolver.resolve(root, candidate, effectiveData).toJson(mapper));
            return out;
        }
        if ("shapes".equals(mode)) {
            ObjectNode diff = ModelerDraftService.readDiff(root);
            return mapper.createObjectNode().put("ok", true).put("view", "shapes")
                    .put("shaclShapeCount", scene.path("shaclShapeCount").asInt(0))
                    .put("shapesTurtle", diff.path("shapes").path("modified").asText(""));
        }
        // Default full tbox (optionally filtered by focus-iri)
        if (focusIri != null && !focusIri.isBlank()) {
            ArrayNode matchedNodes = mapper.createArrayNode();
            ArrayNode matchedEdges = mapper.createArrayNode();
            for (JsonNode n : scene.path("nodes")) {
                if (focusIri.equals(n.path("iri").asText())) matchedNodes.add(n);
            }
            for (JsonNode e : scene.path("edges")) {
                if (focusIri.equals(e.path("source").asText()) || focusIri.equals(e.path("target").asText())
                        || focusIri.equals(e.path("propertyIri").asText())) {
                    matchedEdges.add(e);
                }
            }
            ObjectNode focused = mapper.createObjectNode().put("ok", true).put("view", "tbox").put("focusIri", focusIri);
            focused.set("nodes", matchedNodes);
            focused.set("edges", matchedEdges);
            return focused;
        }
        return scene.put("view", "tbox");
    }

    public static ObjectNode mcpPropose(Path projectRoot, JsonNode proposal, String saveAs, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        ObjectNode proposalObj = StudioToolValidationException.coerceJsonObject(proposal, "proposal", 1024 * 1024);
        if (saveAs == null || saveAs.isBlank() || saveAs.contains("/") || saveAs.contains("\\") || saveAs.contains("..") || saveAs.startsWith(".")) {
            throw new IllegalArgumentException("Supply a plain draft label for save-as (no slashes, '..', or leading dot).");
        }
        ObjectNode scene = ModelerDraftService.applyOps(root, proposalObj, effectiveData);
        ObjectNode candidate = ModelerDraftService.buildCandidateWorkspaceDraft(root);
        RelationCatalogResolver.Catalog catalog = RelationCatalogResolver.resolve(root, candidate, effectiveData);
        ObjectNode validation = ModelerValidator.validate(root, candidate, catalog, effectiveData);

        ObjectNode out = StudioSourceSupport.json().createObjectNode()
                .put("ok", true)
                .put("saveAs", saveAs)
                .put("hasDraft", scene.path("hasDraft").asBoolean(false))
                .put("draftRevision", scene.path("draftRevision").asText(""))
                .put("reformattedFallback", scene.path("reformattedFallback").asBoolean(false));
        if (scene.has("diffSummary")) out.set("diffSummary", scene.get("diffSummary"));
        out.set("validation", validation);
        return out;
    }
}

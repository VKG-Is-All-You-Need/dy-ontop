package it.unibz.inf.ontop.studio.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.nio.file.Path;

/** Shared command dispatcher for `dyontop workspace project-actions`, workbench RPC, and Phase 4 MCP tools. */
public final class FunctionActionCommandHandler {
    private FunctionActionCommandHandler() {}

    public static ObjectNode handleCommand(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        String op = request.path("operation").asText("scene");

        switch (op) {
            case "scene":
                return FunctionActionDraftService.loadScene(root, effectiveData);
            case "eval-function":
                return FunctionActionDraftService.evalFunction(root, request);
            case "apply-ops":
                return FunctionActionDraftService.applyOps(root, request, effectiveData);
            case "load-starter":
                return FunctionActionDraftService.loadStarterDraft(root, effectiveData);
            case "run-suite":
            case "preflight-sandbox":
                return FunctionActionDraftService.runAllSuites(root, request);
            case "diff":
                return FunctionActionDraftService.readDiff(root);
            case "publish":
                return FunctionActionDraftService.publish(root, request, effectiveData);
            case "discard":
                return FunctionActionDraftService.discard(root);
            default:
                throw new IllegalArgumentException("Unknown project-actions operation: " + op);
        }
    }

    public static ObjectNode mcpInspect(Path projectRoot, String view, String focusId, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        ObjectMapper mapper = StudioSourceSupport.json();
        String mode = (view == null || view.isBlank()) ? "summary" : view.strip().toLowerCase();

        if ("draft_diff".equals(mode)) {
            return FunctionActionDraftService.readDiff(root);
        }
        ObjectNode scene = FunctionActionDraftService.loadScene(root, effectiveData);
        if ("summary".equals(mode)) {
            return mapper.createObjectNode()
                    .put("ok", true)
                    .put("view", "summary")
                    .put("topology", scene.path("topology").asText(""))
                    .put("hasDraft", scene.path("hasDraft").asBoolean(false))
                    .put("draftRevision", scene.path("draftRevision").asText(""))
                    .put("functionCount", scene.path("functions").size())
                    .put("actionCount", scene.path("actions").size())
                    .put("testSuiteCount", scene.path("testSuites").size());
        }
        if ("functions".equals(mode)) {
            ArrayNode list = mapper.createArrayNode();
            for (JsonNode fn : scene.path("functions")) {
                if (focusId == null || focusId.isBlank() || focusId.equals(fn.path("id").asText())) {
                    list.add(fn);
                }
            }
            return mapper.createObjectNode().put("ok", true).put("view", "functions").set("functions", list);
        }
        if ("actions".equals(mode)) {
            ArrayNode list = mapper.createArrayNode();
            for (JsonNode act : scene.path("actions")) {
                if (focusId == null || focusId.isBlank()
                        || act.path("actionIri").asText().contains(focusId)) {
                    list.add(act);
                }
            }
            return mapper.createObjectNode().put("ok", true).put("view", "actions").set("actions", list);
        }
        if ("test_suites".equals(mode)) {
            return mapper.createObjectNode().put("ok", true).put("view", "test_suites")
                    .set("testSuites", scene.path("testSuites"));
        }
        return scene.put("view", "summary");
    }

    public static ObjectNode mcpPropose(Path projectRoot, JsonNode proposal, String saveAs, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path effectiveData = dataDir == null ? StudioSourceSupport.defaultDataDirectory() : dataDir;
        if (proposal == null || !proposal.isObject()) {
            throw new IllegalArgumentException("Supply a proposal JSON object.");
        }
        if (saveAs == null || saveAs.isBlank() || saveAs.contains("/") || saveAs.contains("\\") || saveAs.startsWith(".")) {
            throw new IllegalArgumentException("Supply a plain draft label for save-as.");
        }
        ObjectNode scene = FunctionActionDraftService.applyOps(root, proposal, effectiveData);
        ObjectNode suiteReport = scene.path("testSuites").size() > 0
                ? FunctionActionDraftService.runAllSuites(root, StudioSourceSupport.json().createObjectNode())
                : StudioSourceSupport.json().createObjectNode().put("ok", true).put("suiteCount", 0).put("allPassed", true);

        boolean compileOk = scene.path("functionsError").asText("").isEmpty()
                && scene.path("actionsError").asText("").isEmpty();
        ObjectNode out = StudioSourceSupport.json().createObjectNode()
                .put("ok", compileOk)
                .put("saveAs", saveAs)
                .put("hasDraft", scene.path("hasDraft").asBoolean(false))
                .put("draftRevision", scene.path("draftRevision").asText(""))
                .put("functionsError", scene.path("functionsError").asText(""))
                .put("actionsError", scene.path("actionsError").asText(""));
        out.set("suiteReport", suiteReport);
        return out;
    }
}

package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Combines a mapped object page with the published eligibility of a selected Action. */
final class StudioBusinessClient {
    private static final int PAGE_SIZE = 12;
    private static final Set<String> STATUSES = Set.of("READY", "INPUT_REQUIRED", "BLOCKED");
    private final StudioRuntime runtime;
    private final StudioObjectReader objects;

    StudioBusinessClient(StudioRuntime runtime, StudioQuery query) {
        this.runtime = runtime;
        objects = new StudioObjectReader(runtime, query);
    }

    StudioObjectReader objectReader() { return objects; }

    ObjectNode discover(ObjectNode workspace, StudioRun trace) throws Exception {
        return objects.discover(workspace, trace);
    }

    ObjectNode catalog(String endpoint, String token, StudioRun trace) throws Exception {
        return readCatalog(runtime.actionClient(endpoint, token), trace);
    }

    ObjectNode validate(StudioProject project, StudioRun trace) throws Exception {
        if (!project.readOnly()) {
            var service = runtime.actionClient(project.endpoint(), project.token());
            requirePublishedAction(project, readCatalog(service, trace));
        }
        return objects.page(project.workspace(), project.classIri(), project.titleProperty(), 0, 1, trace);
    }

    ObjectNode queue(StudioProject project, int page, StudioRun trace) throws Exception {
        var result = objects.page(project.workspace(), project.classIri(), project.titleProperty(), page, PAGE_SIZE, trace);
        if (!result.path("ok").asBoolean()) return result;
        var service = runtime.actionClient(project.endpoint(), project.token());
        boolean unavailable = false;
        try {
            requirePublishedAction(project, readCatalog(service, trace));
        } catch (IOException | IllegalArgumentException e) {
            unavailable = true;
        }
        for (JsonNode entry : result.path("rows")) {
            var row = (ObjectNode) entry;
            row.put("availability", "UNAVAILABLE");
            if (unavailable) continue;
            try {
                describe(row, project, service, trace);
            } catch (IOException | IllegalArgumentException e) {
                unavailable = true;
            }
        }
        return result.put("serviceUnavailable", unavailable);
    }

    ObjectNode details(StudioProject project, String iri, StudioRun trace) throws Exception {
        return objects.detail(project.workspace(), project.classIri(), project.titleProperty(), iri, trace);
    }

    JsonNode suggestions(StudioProject project, String iri, StudioRun trace) throws Exception {
        if (project.readOnly()) return JSON.createArrayNode();
        return suggestions(project, iri, runtime.actionClient(project.endpoint(), project.token()), trace);
    }

    ObjectNode action(StudioProject project, ObjectNode request, StudioRun trace) throws Exception {
        var input = request.deepCopy().put("ontology", project.ontology()).put("action", project.action());
        input.remove("token");
        return runtime.actionClient(project.endpoint(), project.token()).run(input, trace);
    }

    private static ObjectNode readCatalog(StudioActions service, StudioRun trace) throws Exception {
        return service.run(JSON.createObjectNode().put("catalog", true), trace);
    }

    private static void requirePublishedAction(StudioProject project, ObjectNode result) throws IOException {
        if (!result.path("ok").asBoolean()) throw new IOException("Could not read published Actions. Check the service address and token.");
        var catalog = result.path("response");
        if (project.ontology().equals(catalog.path("ontology").asText())) {
            for (JsonNode type : catalog.path("actionTypes")) {
                if (matches(project, type)) return;
            }
        }
        throw new IOException("The selected Action is no longer published for this object type");
    }

    private static void describe(ObjectNode row, StudioProject project, StudioActions service, StudioRun trace)
            throws Exception {
        String iri = row.path("iri").asText();
        row.put("availability", "BLOCKED");
        for (JsonNode suggestion : suggestions(project, iri, service, trace)) {
            if (!matches(project, suggestion.path("actionType"))) continue;
            String status = suggestion.path("status").asText();
            if (!STATUSES.contains(status)) throw new IOException("Unsupported Action availability");
            row.put("availability", status);
            row.set("suggestion", suggestion);
            return;
        }
    }

    private static JsonNode suggestions(StudioProject project, String iri, StudioActions service, StudioRun trace)
            throws Exception {
        var result = service.run(JSON.createObjectNode().put("suggestTarget", iri), trace);
        var reply = result.path("response");
        if (!result.path("ok").asBoolean() || !project.ontology().equals(reply.path("ontology").asText())
                || !iri.equals(reply.path("targetIri").asText()) || !reply.path("suggestions").isArray()) {
            throw new IOException("Could not check Actions for this object");
        }
        return reply.path("suggestions");
    }

    private static boolean matches(StudioProject project, JsonNode type) {
        String classIri = type.path("targetClassIri").asText();
        return project.action().equals(type.path("apiName").asText())
                && (classIri.isEmpty() || project.classIri().equals(classIri))
                && !"CREATE".equals(type.path("targetMode").asText());
    }
}

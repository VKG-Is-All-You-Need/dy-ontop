package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.function.FunctionActionCommandHandler;
import it.unibz.inf.ontop.studio.function.FunctionActionDraftService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

/** End-to-end JSON-RPC regressions covering MCP UX fixes across Phases 2, 3, and 4. */
public class StudioMcpUxRegressionTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void rawMaintenanceArchiveSynthesizesTrackBInspectsCleanlyAndAcceptsIncrementalPatchOnFirstCall() throws Exception {
        Path project = temp.newFolder("maint-raw").toPath().toRealPath();
        Path data = temp.newFolder("data-raw").toPath().toRealPath();

        // Build exact raw Maintenance example layout (no pump_telemetry.csv, placeholder jdbc:duckdb:, empty orders.obda).
        ObjectNode archiveDraft = JSON.createObjectNode().put("format", "obda");
        archiveDraft.putObject("documents")
                .put("ontology", "@prefix ex: <https://example.org/maintenance/> .\n"
                        + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                        + "ex:Maintenance a owl:Ontology .\n"
                        + "ex:Equipment a owl:Class ; rdfs:label \"Equipment\"@en .\n")
                .put("mapping", "[MappingDeclaration] @collection [[\n]]\n")
                .put("jdbc", "jdbc.url=jdbc:duckdb:\njdbc.driver=org.duckdb.DuckDBDriver\n");
        Files.write(project.resolve("Maintenance graph.zip"), StudioWorkspace.read(archiveDraft).archive());
        try (var pdf = StudioKnowledgeExample.class.getResourceAsStream("/dyontop/studio/maintenance/Site installation.pdf");
             var docx = StudioKnowledgeExample.class.getResourceAsStream("/dyontop/studio/maintenance/Service handover.docx")) {
            Files.copy(pdf, project.resolve("Site installation.pdf"));
            Files.copy(docx, project.resolve("Service handover.docx"));
        }
        Files.writeString(project.resolve("dyontop.json"),
                "{\"schemaVersion\":1,\"workspace\":\"Maintenance graph.zip\",\"files\":{}}\n");

        JsonNode listResp = callMcp(project, data, "workspace_pipeline_list", JSON.createObjectNode());
        assertFalse(listResp.toString(), listResp.path("isError").asBoolean());
        JsonNode listBody = body(listResp);
        assertEquals(4, listBody.path("pipelines").get(0).path("nodeCount").asInt());
        assertEquals(3, listBody.path("pipelines").get(0).path("edgeCount").asInt());

        ObjectNode inspectArgs = JSON.createObjectNode().put("pipeline-id", "starter-dual-track").put("node-id", "src_doc");
        JsonNode inspectResp = callMcp(project, data, "workspace_pipeline_inspect", inspectArgs);
        assertFalse("Track B inspect must succeed without SQLException: " + inspectResp, inspectResp.path("isError").asBoolean());
        JsonNode inspectBody = body(inspectResp);
        assertTrue(inspectBody.path("ok").asBoolean());
        assertEquals("src_doc", inspectBody.path("activeNodeId").asText());
        assertTrue("inspect must return full spec", inspectBody.path("spec").path("nodes").isArray());
        assertEquals(4, inspectBody.path("spec").path("nodes").size());

        // Incremental patch with bare save-as slug "draft" (auto-appends .pipeline.draft.json).
        ObjectNode patch = JSON.createObjectNode();
        ObjectNode upd = patch.putArray("upsertNodes").addObject().put("id", "rev_doc");
        upd.putObject("config").put("autoPropertyShapes", false);
        ObjectNode proposeArgs = JSON.createObjectNode()
                .put("pipeline-id", "starter-dual-track")
                .put("save-as", "draft");
        proposeArgs.set("proposal", patch);
        JsonNode proposeResp = callMcp(project, data, "workspace_pipeline_propose", proposeArgs);
        assertFalse("Incremental patch with slug save-as must succeed: " + proposeResp, proposeResp.path("isError").asBoolean());
        JsonNode proposeBody = body(proposeResp);
        assertTrue(proposeBody.path("ok").asBoolean());
        assertEquals(".dyontop/pipelines/draft.pipeline.draft.json", proposeBody.path("draftFile").asText());
        assertTrue(Files.isRegularFile(project.resolve(".dyontop/pipelines/draft.pipeline.draft.json")));
    }

    @Test
    public void unwrapsStringifiedJsonProposalsAndReturnsStructuredMultiErrorDiagnostics() throws Exception {
        Path project = temp.newFolder("proj-ux").toPath().toRealPath();
        Path data = temp.newFolder("data-ux").toPath().toRealPath();
        Files.writeString(project.resolve("pump_telemetry.csv"),
                "equipment_id,reading_ts,temperature_c,status\n"
                        + "P-17,2026-12-20T08:00:00Z,68.4,normal\n"
                        + "P-22,2026-12-20T09:00:00Z,84.5,alert\n",
                StandardCharsets.UTF_8);

        // 1. Stringified JSON proposal across Phase 2, 3, and 4.
        String p2Text = "{\"upsertNodes\":[{\"id\":\"rule_clean\",\"config\":{\"filterExpression\":\"status <> 'alert'\"}}]}";
        JsonNode p2Resp = callMcp(project, data, "workspace_pipeline_propose",
                JSON.createObjectNode().put("pipeline-id", "starter-dual-track").put("proposal", p2Text).put("save-as", "str-p2"));
        assertFalse(p2Resp.toString(), p2Resp.path("isError").asBoolean());

        String p3Text = "{\"ops\":[{\"op\":\"UPSERT_CLASS\",\"iri\":\"https://example.org/ux/Valve\",\"label\":\"Valve\"}]}";
        JsonNode p3Resp = callMcp(project, data, "workspace_ontology_propose",
                JSON.createObjectNode().put("proposal", p3Text).put("save-as", "str-p3"));
        assertFalse(p3Resp.toString(), p3Resp.path("isError").asBoolean());

        String p4Text = "{\"ops\":[{\"op\":\"UPSERT_FUNCTION\",\"spec\":{\"id\":\"margin_fn\",\"kind\":\"DERIVED_PROPERTY\",\"targetClassIri\":\"https://example.org/ux/Valve\",\"outputPropertyIri\":\"https://example.org/ux/margin\",\"returnDatatype\":\"http://www.w3.org/2001/XMLSchema#decimal\",\"inputs\":{},\"expression\":\"10\",\"pushdownMode\":\"AUTO\"}}]}";
        JsonNode p4Resp = callMcp(project, data, "workspace_function_action_propose",
                JSON.createObjectNode().put("proposal", p4Text).put("save-as", "str-p4"));
        assertFalse(p4Resp.toString(), p4Resp.path("isError").asBoolean());

        // Malformed JSON string must return INVALID_JSON_OBJECT.
        JsonNode badJsonResp = callMcp(project, data, "workspace_ontology_propose",
                JSON.createObjectNode().put("proposal", "{not valid json").put("save-as", "bad"));
        assertTrue(badJsonResp.path("isError").asBoolean());
        assertEquals("INVALID_JSON_OBJECT", body(badJsonResp).path("code").asText());

        // 2. Multi-error structured diagnostic (>300 chars NOT truncated) on kind='filter' + missing label.
        ObjectNode badPipe = JSON.createObjectNode();
        badPipe.putArray("nodes").addObject().put("id", "n1").put("kind", "filter");
        badPipe.putArray("edges");
        JsonNode multiResp = callMcp(project, data, "workspace_pipeline_propose",
                JSON.createObjectNode().put("pipeline-id", "starter-dual-track").put("save-as", "bad-pipe").set("proposal", badPipe));
        assertTrue(multiResp.path("isError").asBoolean());
        String rawMultiText = multiResp.path("content").get(0).path("text").asText();
        assertTrue("Structured multi-error JSON must not be truncated at 300 chars", rawMultiText.length() > 300);
        JsonNode multiBody = JSON.readTree(rawMultiText);
        assertEquals("VALIDATION_ERROR", multiBody.path("code").asText());
        assertTrue(multiBody.path("errors").size() >= 2);
        assertTrue(rawMultiText.contains("rule-transform"));
        assertTrue(rawMultiText.contains("project-filter"));
        assertTrue(rawMultiText.contains("received keys"));
        assertTrue(multiBody.path("allowedValues").path("nodeKinds").isArray());

        // 3. from/to edge alias normalization in incremental patch mode.
        ObjectNode edgePatch = JSON.createObjectNode();
        edgePatch.putArray("upsertNodes").addObject()
                .put("id", "rule_extra").put("kind", "rule-transform").put("track", "sql-relation").put("label", "Extra Filter")
                .putObject("config").put("operator", "project-filter").put("filterExpression", "temperature_c > 0");
        edgePatch.putArray("upsertEdges").addObject().put("from", "rule_clean").put("to", "rule_extra");
        JsonNode edgeResp = callMcp(project, data, "workspace_pipeline_propose",
                JSON.createObjectNode().put("pipeline-id", "starter-dual-track").put("save-as", "edge-ok").set("proposal", edgePatch));
        assertFalse(edgeResp.toString(), edgeResp.path("isError").asBoolean());

        // 4. PIPELINE_SQL_ERROR with availableColumns and no broken draft written.
        ObjectNode sqlErrPatch = JSON.createObjectNode();
        sqlErrPatch.putArray("upsertNodes").addObject().put("id", "rule_clean")
                .putObject("config").put("filterExpression", "nonexistent_col > 10");
        JsonNode sqlErrResp = callMcp(project, data, "workspace_pipeline_propose",
                JSON.createObjectNode().put("pipeline-id", "starter-dual-track").put("save-as", "broken-sql").set("proposal", sqlErrPatch));
        assertTrue(sqlErrResp.path("isError").asBoolean());
        JsonNode sqlErrBody = body(sqlErrResp);
        assertEquals("PIPELINE_SQL_ERROR", sqlErrBody.path("code").asText());
        assertTrue(sqlErrBody.path("availableColumns").toString().contains("temperature_c"));
        assertFalse("Broken SQL proposal must not write draft file",
                Files.exists(project.resolve(".dyontop/pipelines/broken-sql.pipeline.draft.json")));
    }

    @Test
    public void rejectsAllSixSilentFallbacksAndTargetsSecondActionInSetConcurrencyMode() throws Exception {
        Path project = temp.newFolder("proj-6bugs").toPath().toRealPath();
        Path data = temp.newFolder("data-6bugs").toPath().toRealPath();

        // 1. Unknown buffer in workspace_pipeline_inspect
        JsonNode badBuf = callMcp(project, data, "workspace_pipeline_inspect",
                JSON.createObjectNode().put("pipeline-id", "starter-dual-track").put("buffer", "valid"));
        assertTrue(badBuf.path("isError").asBoolean());
        assertEquals("INVALID_ENUM", body(badBuf).path("code").asText());
        assertTrue(body(badBuf).path("allowedValues").isArray());

        // 2. Unknown view in workspace_ontology_inspect (including 'shacl' hint)
        JsonNode badOntView = callMcp(project, data, "workspace_ontology_inspect",
                JSON.createObjectNode().put("view", "shacl"));
        assertTrue(badOntView.path("isError").asBoolean());
        assertEquals("INVALID_ENUM", body(badOntView).path("code").asText());
        assertTrue(body(badOntView).path("message").asText().contains("shapes"));

        // 3. Unknown view in workspace_function_action_inspect
        JsonNode badFnView = callMcp(project, data, "workspace_function_action_inspect",
                JSON.createObjectNode().put("view", "detail"));
        assertTrue(badFnView.path("isError").asBoolean());
        assertEquals("INVALID_ENUM", body(badFnView).path("code").asText());

        // 4. Modeler UNKNOWN_OP & blank mappingId
        ObjectNode badMod = JSON.createObjectNode();
        badMod.putArray("ops").addObject().put("op", "UNKNOWN_OP");
        badMod.withArray("ops").addObject().put("op", "UPSERT_MAPPING").put("mappingId", " ")
                .put("subjectTemplate", "https://example.org/x/{id}").put("classIri", "https://example.org/X")
                .put("sourceSql", "SELECT id FROM t");
        JsonNode badModResp = callMcp(project, data, "workspace_ontology_propose",
                JSON.createObjectNode().put("save-as", "bad-mod").set("proposal", badMod));
        assertTrue(badModResp.path("isError").asBoolean());
        assertEquals("VALIDATION_ERROR", body(badModResp).path("code").asText());
        assertTrue(body(badModResp).path("errors").size() >= 2);
        assertFalse(Files.exists(project.resolve(".dyontop/modeler")));

        // 5. Function/Action unknown top-level key & empty proposal
        JsonNode badKeyResp = callMcp(project, data, "workspace_function_action_propose",
                JSON.createObjectNode().put("save-as", "bad-fn").set("proposal", JSON.createObjectNode().put("bogusKey", 1)));
        assertTrue(badKeyResp.path("isError").asBoolean());
        assertEquals("VALIDATION_ERROR", body(badKeyResp).path("code").asText());
        assertFalse(Files.exists(project.resolve(".dyontop/actions")));

        // 6. Targeted SET_CONCURRENCY_MODE updates ONLY the 2nd action and leaves the 1st untouched
        String twoActionsTtl = "@prefix dy: <https://example.org/dy-ontop/action#> .\n"
                + "@prefix ex: <https://example.org/test/> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n"
                + "ex:firstV1 a dy:Action ;\n"
                + "    dy:actionIri ex:firstAction ;\n"
                + "    dy:version \"1.0.0\" ;\n"
                + "    dy:target ex:firstTarget ;\n"
                + "    dy:policy ex:pol ;\n"
                + "    dy:parameter ex:k1 ;\n"
                + "    dy:preconditions () .\n\n"
                + "ex:firstTarget dy:class ex:Item ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyAndModifiedOriginals ; "
                + "dy:tenantPredicate ex:tenant ; dy:keyPredicate ex:itemId ; dy:keyParameter \"itemId\" .\n\n"
                + "ex:secondV1 a dy:Action ;\n"
                + "    dy:actionIri ex:secondAction ;\n"
                + "    dy:version \"1.0.0\" ;\n"
                + "    dy:target ex:secondTarget ;\n"
                + "    dy:policy ex:pol ;\n"
                + "    dy:parameter ex:k2 ;\n"
                + "    dy:preconditions () .\n\n"
                + "ex:secondTarget dy:class ex:Item ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyAndModifiedOriginals ; "
                + "dy:tenantPredicate ex:tenant ; dy:keyPredicate ex:itemId ; dy:keyParameter \"itemId\" .\n\n"
                + "ex:k1 dy:name \"itemId\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n"
                + "ex:k2 dy:name \"itemId\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n";
        FunctionActionCommandHandler.handleCommand(project,
                JSON.createObjectNode().put("operation", "apply-ops").put("actionsTtl", twoActionsTtl), data);

        ObjectNode targetSecond = JSON.createObjectNode();
        targetSecond.putArray("ops").addObject()
                .put("op", "SET_CONCURRENCY_MODE")
                .put("actionIri", "https://example.org/test/secondAction")
                .put("concurrencyMode", "KEY_ONLY");
        JsonNode setResp = callMcp(project, data, "workspace_function_action_propose",
                JSON.createObjectNode().put("save-as", "mode-second").set("proposal", targetSecond));
        assertFalse(setResp.toString(), setResp.path("isError").asBoolean());
        String updatedTtl = Files.readString(project.resolve(FunctionActionDraftService.DRAFT_ACTIONS_TTL));
        assertTrue("firstTarget must remain KeyAndModifiedOriginals:\n" + updatedTtl,
                updatedTtl.contains("ex:firstTarget dy:class ex:Item ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyAndModifiedOriginals"));
        assertTrue("secondTarget must update to KeyOnly:\n" + updatedTtl,
                updatedTtl.contains("ex:secondTarget dy:class ex:Item ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyOnly"));

        // Unknown concurrencyMode rejected with INVALID_ENUM
        ObjectNode badMode = JSON.createObjectNode();
        badMode.putArray("ops").addObject()
                .put("op", "SET_CONCURRENCY_MODE")
                .put("actionIri", "https://example.org/test/secondAction")
                .put("concurrencyMode", "OPTIMISTIC_YOLO");
        JsonNode badModeResp = callMcp(project, data, "workspace_function_action_propose",
                JSON.createObjectNode().put("save-as", "bad-mode").set("proposal", badMode));
        assertTrue(badModeResp.path("isError").asBoolean());
        assertEquals("VALIDATION_ERROR", body(badModeResp).path("code").asText());

        // Offline workspace_catalog points to offline tools
        JsonNode catResp = callMcp(project, data, "workspace_catalog", JSON.createObjectNode());
        assertTrue(catResp.path("isError").asBoolean());
        String catMsg = body(catResp).path("message").asText();
        assertTrue("Expected offline guidance in workspace_catalog error: " + catMsg,
                catMsg.contains("workspace_function_action_inspect") && catMsg.contains("workspace_ontology_inspect"));
    }

    private static JsonNode body(JsonNode result) throws Exception {
        return JSON.readTree(result.path("content").get(0).path("text").asText());
    }

    private static JsonNode callMcp(Path project, Path data, String name, ObjectNode args) throws Exception {
        ObjectNode call = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 2).put("method", "tools/call");
        call.putObject("params").put("name", name).set("arguments", args);
        String req = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}\n"
                + call + "\n";
        var out = new ByteArrayOutputStream();
        try (var tools = new StudioWorkspaceTools(null, "", "", project, project, null, data, project)) {
            new StudioAgentMcp(tools, false, null, null)
                    .serve(new ByteArrayInputStream(req.getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(out, true, StandardCharsets.UTF_8));
        }
        String[] lines = out.toString(StandardCharsets.UTF_8).strip().split("\\R");
        assertEquals(2, lines.length);
        return JSON.readTree(lines[1]).path("result");
    }
}

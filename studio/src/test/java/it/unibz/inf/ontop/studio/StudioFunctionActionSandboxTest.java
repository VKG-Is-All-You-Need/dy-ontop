package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.studio.function.ActionSandboxRunner;
import it.unibz.inf.ontop.studio.function.ActionTestSuiteSpec;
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
import java.util.Map;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

/** Verifies zero-write browse, DuckDB 5+1 case sandbox, 3-topology CAS publish, BASE_CONFLICT, discard, and MCP tools. */
public class StudioFunctionActionSandboxTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void readOnlySceneWritesNothingAndStarterSuitePassesOnHeaderlessObdaBaseline() throws Exception {
        Path project = temp.newFolder("maint-zip").toPath();
        Path data = temp.newFolder("data-1").toPath();

        ObjectNode archiveDraft = JSON.createObjectNode().put("format", "obda");
        archiveDraft.putObject("documents")
                .put("ontology", "@prefix ex: <https://example.org/maintenance/> .\n"
                        + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "ex:Maintenance a owl:Ontology .\nex:Equipment a owl:Class .\n")
                .put("mapping", "[MappingDeclaration] @collection [[\n]]\n")
                .put("jdbc", "jdbc.url=jdbc:duckdb:example.duckdb\njdbc.driver=org.duckdb.DuckDBDriver\njdbc.initScript=CREATE TABLE keep_me (id INT);\n");
        byte[] zipBytes = StudioWorkspace.read(archiveDraft).archive();
        Files.write(project.resolve("Maintenance graph.zip"), zipBytes);

        ObjectNode manifest = JSON.createObjectNode().put("schemaVersion", 1).put("workspace", "Maintenance graph.zip");
        manifest.putObject("files").put("query", "maintenance.rq");
        Files.writeString(project.resolve("maintenance.rq"), "SELECT * WHERE { ?s ?p ?o } LIMIT 10\n");
        Files.writeString(project.resolve("dyontop.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(manifest) + "\n");

        ObjectNode sceneBefore = FunctionActionCommandHandler.handleCommand(
                project, JSON.createObjectNode().put("operation", "scene"), data);
        assertTrue(sceneBefore.path("ok").asBoolean());
        assertEquals("ZIP", sceneBefore.path("topology").asText());
        assertFalse(sceneBefore.path("hasDraft").asBoolean());
        assertFalse("Read-only scene must never create .dyontop/actions",
                Files.exists(project.resolve(FunctionActionDraftService.ACTIONS_DIR)));

        ObjectNode starter = FunctionActionCommandHandler.handleCommand(
                project, JSON.createObjectNode().put("operation", "load-starter"), data);
        assertTrue(starter.path("ok").asBoolean());
        assertTrue(starter.path("hasDraft").asBoolean());
        assertEquals("", starter.path("functionsError").asText());
        assertEquals("", starter.path("actionsError").asText());
        assertEquals(2, starter.path("functions").size());
        assertEquals(1, starter.path("actions").size());
        assertEquals("KEY_AND_MODIFIED_ORIGINALS", starter.path("actions").get(0).path("concurrencyMode").asText());

        // Evaluate derived function + SQL/SPARQL pushdown previews.
        ObjectNode evalReq = JSON.createObjectNode()
                .put("operation", "eval-function")
                .put("functionId", "thermal_risk_score");
        evalReq.putObject("inputs").put("temp", 100);
        ObjectNode evalRes = FunctionActionCommandHandler.handleCommand(project, evalReq, data);
        assertTrue(evalRes.path("ok").asBoolean());
        assertEquals("90", evalRes.path("result").asText());
        assertTrue(evalRes.path("sqlPushdownPostgres").asText().contains("CASE WHEN"));
        assertTrue(evalRes.path("sparqlBindPreview").asText().contains("BIND("));

        // Diff reports changes without modifying ZIP baseline.
        ObjectNode diff = FunctionActionCommandHandler.handleCommand(
                project, JSON.createObjectNode().put("operation", "diff"), data);
        assertTrue(diff.path("ok").asBoolean());
        assertTrue(diff.path("functions").path("changed").asBoolean());
        assertTrue(diff.path("definitions").path("changed").asBoolean());
        assertTrue(diff.path("writes").path("changed").asBoolean());

        // Run all 5 starter DuckDB boundary cases.
        ObjectNode suiteReport = FunctionActionCommandHandler.handleCommand(
                project, JSON.createObjectNode().put("operation", "run-suite"), data);
        assertTrue(suiteReport.toString(), suiteReport.path("allPassed").asBoolean());
        assertEquals(5, suiteReport.path("passedCount").asInt());
        assertEquals(0, suiteReport.path("failedCount").asInt());

        // Publish into ZIP topology, preserving jdbc.initScript and NOT injecting files.ontology into dyontop.json.
        ObjectNode pub = FunctionActionCommandHandler.handleCommand(
                project, JSON.createObjectNode()
                        .put("operation", "publish")
                        .put("expectedDraftRevision", starter.path("draftRevision").asText()),
                data);
        assertTrue(pub.toString(), pub.path("ok").asBoolean());
        assertEquals("ZIP", pub.path("topology").asText());
        assertFalse(Files.exists(project.resolve(FunctionActionDraftService.ACTIONS_DIR)));

        ObjectNode reopened = StudioWorkspace.openArchive(project.resolve("Maintenance graph.zip"));
        assertTrue(reopened.path("documents").path("jdbc").asText().contains("jdbc.initScript=CREATE TABLE keep_me"));
        assertTrue(reopened.path("documents").path("functions").asText().contains("thermal_risk_score"));
        assertTrue(reopened.path("documents").path("definitions").asText().contains("KeyAndModifiedOriginals"));
        assertTrue(reopened.path("documents").path("writes").asText().contains("IS NOT DISTINCT FROM"));
        JsonNode manifestAfter = JSON.readTree(Files.readString(project.resolve("dyontop.json")));
        assertFalse("ZIP publish must not inject files.ontology into dyontop.json",
                manifestAfter.path("files").has("ontology"));
    }

    @Test
    public void supportsFilesAndUnboundTopologiesBaseConflictAndDiscardAndSparqlGuardSuite() throws Exception {
        Path data = temp.newFolder("data-2").toPath();

        // 1. UNBOUND topology (with pre-existing ontology/model.ttl like Phase 3 Modeler).
        Path unbound = temp.newFolder("unbound-proj").toPath();
        Files.createDirectories(unbound.resolve("ontology"));
        Files.writeString(unbound.resolve("ontology/model.ttl"),
                "@prefix ex: <https://example.org/p3/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\nex:Turbine a owl:Class .\n");
        ObjectNode uStarter = FunctionActionCommandHandler.handleCommand(
                unbound, JSON.createObjectNode().put("operation", "load-starter"), data);
        assertEquals("UNBOUND", uStarter.path("topology").asText());
        ObjectNode uPub = FunctionActionCommandHandler.handleCommand(
                unbound, JSON.createObjectNode().put("operation", "publish"), data);
        assertTrue(uPub.toString(), uPub.path("ok").asBoolean());
        assertTrue(Files.exists(unbound.resolve("ontology/functions.json")));
        assertTrue(Files.exists(unbound.resolve("ontology/actions.ttl")));
        assertTrue(Files.exists(unbound.resolve("ontology/writes.yaml")));
        assertTrue(Files.exists(unbound.resolve("dyontop.json")));

        // 2. FILES topology + BASE_CONFLICT + discard.
        Path filesProj = temp.newFolder("files-proj").toPath();
        Files.createDirectories(filesProj.resolve("ontology"));
        Files.writeString(filesProj.resolve("ontology/model.ttl"),
                "@prefix ex: <https://example.org/f/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\nex:Unit a owl:Class .\n");
        ObjectNode filesManifest = JSON.createObjectNode().put("schemaVersion", 1);
        filesManifest.putObject("files").put("ontology", "ontology/model.ttl");
        Files.writeString(filesProj.resolve("dyontop.json"), filesManifest.toString());

        ObjectNode fStarter = FunctionActionCommandHandler.handleCommand(
                filesProj, JSON.createObjectNode().put("operation", "load-starter"), data);
        assertEquals("FILES", fStarter.path("topology").asText());

        // Mutate baseline outside draft to trigger BASE_CONFLICT.
        Files.writeString(filesProj.resolve("ontology/model.ttl"),
                "@prefix ex: <https://example.org/f/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\nex:Unit a owl:Class .\nex:Extra a owl:Class .\n");
        ObjectNode conflict = FunctionActionCommandHandler.handleCommand(
                filesProj, JSON.createObjectNode().put("operation", "publish"), data);
        assertFalse(conflict.path("ok").asBoolean());
        assertEquals("BASE_CONFLICT", conflict.path("code").asText());

        ObjectNode discarded = FunctionActionCommandHandler.handleCommand(
                filesProj, JSON.createObjectNode().put("operation", "discard"), data);
        assertTrue(discarded.path("ok").asBoolean());
        assertFalse(Files.exists(filesProj.resolve(FunctionActionDraftService.ACTIONS_DIR)));

        // Re-stage cleanly and publish into FILES topology.
        FunctionActionCommandHandler.handleCommand(
                filesProj, JSON.createObjectNode().put("operation", "load-starter"), data);
        ObjectNode fPub = FunctionActionCommandHandler.handleCommand(
                filesProj, JSON.createObjectNode().put("operation", "publish"), data);
        assertTrue(fPub.toString(), fPub.path("ok").asBoolean());
        assertEquals("FILES", fPub.path("topology").asText());
        assertTrue(Files.exists(filesProj.resolve("ontology/functions.json")));

        // 3. Verify explicit SPARQL_GUARD_REJECT case inside ActionSandboxRunner.
        String ns = "https://example.org/maintenance/";
        String ont = "@prefix dymaint: <" + ns + "> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "dymaint:Equipment a owl:Class .\n"
                + "dymaint:tenant a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n"
                + "dymaint:equipmentId a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n"
                + "dymaint:status a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n";
        String obda = "[PrefixDeclaration]\ndymaint:\t" + ns + "\nxsd:\thttp://www.w3.org/2001/XMLSchema#\n\n"
                + "[MappingDeclaration] @collection [[\n"
                + "mappingId\teq\ntarget\t\tdymaint:eq/{tenant_id}/{equipment_id} a dymaint:Equipment ; "
                + "dymaint:tenant {tenant_id}^^xsd:string ; dymaint:equipmentId {equipment_id}^^xsd:string ; dymaint:status {status}^^xsd:string .\n"
                + "source\t\tSELECT tenant_id, equipment_id, status FROM ops.equipment\n]]\n";
        String acts = "@prefix dy: <https://example.org/dy-ontop/action#> .\n@prefix ex: <" + ns + "> .\n@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "ex:aV1 a dy:Action ; dy:actionIri ex:a ; dy:version \"1.0.0\" ; dy:target ex:t ; dy:policy ex:p ; "
                + "dy:parameter ex:k, ex:s ; dy:preconditions ( [ dy:name \"isReady\" ; dy:uses \"target\", \"tenant\" ; dy:ask \"PREFIX ex: <" + ns + "> ASK { ?target a ex:Equipment ; ex:tenant ?tenant ; ex:status ?st . FILTER(?st = 'READY') }\" ] ) .\n"
                + "ex:t dy:class ex:Equipment ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyOnly ; dy:tenantPredicate ex:tenant ; dy:keyPredicate ex:equipmentId ; dy:keyParameter \"equipmentId\" .\n"
                + "ex:k dy:name \"equipmentId\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n"
                + "ex:s dy:name \"status\" ; dy:source dy:Input ; dy:datatype xsd:string ; dy:required true .\n";
        String wr = "schemaVersion: 1\nrelations: { ops.equipment: { tenantColumn: tenant_id, keyColumn: equipment_id } }\n"
                + "policies: { " + ns + "p: { roles: [eng] } }\nmappings:\n  - actionIri: " + ns + "a\n    actionVersion: \"1.0.0\"\n"
                + "    dataSource: maint\n    dialect: duckdb\n    bindings:\n      inputs: [target, tenant]\n      outputs: { equipmentId: equipmentId }\n"
                + "      select: \"PREFIX ex: <" + ns + "> SELECT ?equipmentId WHERE { ?target a ex:Equipment ; ex:tenant ?tenant ; ex:equipmentId ?equipmentId . }\"\n"
                + "    steps:\n      - id: u\n        operation: UPDATE\n        sql: \"UPDATE ops.equipment SET status = ? WHERE tenant_id = ? AND equipment_id = ?\"\n"
                + "        parameters: [ { parameter: status, jdbcType: VARCHAR }, { parameter: tenant, jdbcType: VARCHAR }, { parameter: equipmentId, jdbcType: VARCHAR } ]\n"
                + "        expectedRows: { min: 1, max: 1 }\n";
        ActionTestSuiteSpec sparqlSuite = new ActionTestSuiteSpec("sparql_guard", ns + "a", "1.0.0", "maint",
                List.of("CREATE SCHEMA IF NOT EXISTS ops", "DROP TABLE IF EXISTS ops.equipment",
                        "CREATE TABLE ops.equipment (tenant_id VARCHAR, equipment_id VARCHAR, status VARCHAR)"),
                List.of(new ActionTestSuiteSpec.TestCaseSpec("sparql_reject", "SPARQL ASK reject",
                        ns + "eq/north/P-9", "north", "eng", List.of("eng"), Map.of("status", "DONE"), Map.of(),
                        List.of("INSERT INTO ops.equipment VALUES ('north', 'P-9', 'LOCKED')"),
                        "", ActionTestSuiteSpec.ExpectedOutcome.SPARQL_GUARD_REJECT, "SPARQL_GUARD", List.of())));
        ObjectNode sparqlRes = ActionSandboxRunner.runSuite(ont, obda, false, "", FunctionCatalog.empty(), acts, wr, sparqlSuite);
        assertTrue(sparqlRes.toString(), sparqlRes.path("allPassed").asBoolean());
    }

    @Test
    public void mcpInspectAndProposeRoundTripStagesDraftAndRunsSandbox() throws Exception {
        Path project = temp.newFolder("mcp-proj").toPath();
        Path data = temp.newFolder("data-3").toPath();
        FunctionActionCommandHandler.handleCommand(
                project, JSON.createObjectNode().put("operation", "load-starter"), data);

        String req = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"workspace_function_action_inspect\",\"arguments\":{\"view\":\"summary\"}}}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"workspace_function_action_propose\",\"arguments\":{\"save-as\":\"roundtrip\",\"proposal\":{\"ops\":[{\"op\":\"UPSERT_FUNCTION\",\"spec\":{\"id\":\"extra_margin\",\"kind\":\"DERIVED_PROPERTY\",\"targetClassIri\":\"https://example.org/maintenance/Equipment\",\"outputPropertyIri\":\"https://example.org/maintenance/extraMargin\",\"returnDatatype\":\"http://www.w3.org/2001/XMLSchema#decimal\",\"inputs\":{\"temp\":{\"sourceKind\":\"PROPERTY_IRI\",\"sourceRef\":\"https://example.org/maintenance/temperatureC\",\"datatype\":\"http://www.w3.org/2001/XMLSchema#decimal\"}},\"expression\":\"150 - COALESCE(temp, 0)\",\"pushdownMode\":\"AUTO\"}}]}}}}\n";
        var out = new ByteArrayOutputStream();
        try (var tools = new StudioWorkspaceTools(null, "", "", project, project, null, data, project)) {
            new StudioAgentMcp(tools, false, null, null)
                    .serve(new ByteArrayInputStream(req.getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(out, true, StandardCharsets.UTF_8));
        }
        String[] lines = out.toString(StandardCharsets.UTF_8).strip().split("\\R");
        assertEquals(3, lines.length);
        JsonNode inspectPayload = JSON.readTree(JSON.readTree(lines[1]).path("result").path("content").get(0).path("text").asText());
        assertEquals(2, inspectPayload.path("functionCount").asInt());
        assertEquals(1, inspectPayload.path("actionCount").asInt());

        JsonNode proposePayload = JSON.readTree(JSON.readTree(lines[2]).path("result").path("content").get(0).path("text").asText());
        assertTrue(proposePayload.toString(), proposePayload.path("ok").asBoolean());
        assertTrue(proposePayload.path("suiteReport").path("allPassed").asBoolean());
        assertEquals(5, proposePayload.path("suiteReport").path("passedCount").asInt());
    }
}

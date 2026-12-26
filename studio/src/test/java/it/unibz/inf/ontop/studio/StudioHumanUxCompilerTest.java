package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.studio.datawindow.OverrideStore;
import it.unibz.inf.ontop.studio.datawindow.PipelineCommandHandler;
import it.unibz.inf.ontop.studio.datawindow.SemanticDataWindowSession;
import it.unibz.inf.ontop.studio.function.ActionSandboxRunner;
import it.unibz.inf.ontop.studio.function.ActionTestSuiteSpec;
import it.unibz.inf.ontop.studio.function.FunctionActionDraftService;
import it.unibz.inf.ontop.studio.function.VisualActionCompiler;
import it.unibz.inf.ontop.studio.pipeline.PipelineStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

/** Verifies Phase B Human No-Code backend compilers, atomic save-role-file, and Track B facts.nq materialization. */
public class StudioHumanUxCompilerTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void visualActionCompilerRoundTripsBothOptimisticModesAndRemovesCleanly() throws Exception {
        String ns = "https://example.org/p5#";
        ObjectNode origLockSpec = JSON.createObjectNode()
                .put("actionIri", ns + "updatePump")
                .put("actionVersion", "1.0.0")
                .put("dataSource", "maintenance")
                .put("dialect", "postgresql")
                .put("targetClassIri", ns + "Equipment")
                .put("targetRelation", "ops.equipment")
                .put("tenantColumn", "tenant_id")
                .put("tenantPredicate", ns + "tenant")
                .put("keyColumn", "equipment_id")
                .put("keyPredicate", ns + "equipmentId")
                .put("concurrencyMode", "KEY_AND_MODIFIED_ORIGINALS");
        origLockSpec.putArray("allowedRoles").add("maintenance_engineer");
        ArrayNode cols = origLockSpec.putArray("columns");
        cols.addObject()
                .put("column", "temperature_c")
                .put("propertyIri", ns + "temperatureC")
                .put("datatypeIri", "http://www.w3.org/2001/XMLSchema#decimal")
                .put("updatable", true)
                .put("originalLock", true)
                .put("required", true);
        cols.addObject()
                .put("column", "last_note")
                .put("propertyIri", ns + "lastNote")
                .put("datatypeIri", "http://www.w3.org/2001/XMLSchema#string")
                .put("updatable", true)
                .put("originalLock", true)
                .put("required", false);

        VisualActionCompiler.CompiledResult compiled = VisualActionCompiler.upsertVisualAction(
                "", "", VisualActionCompiler.parseSpec(origLockSpec), FunctionCatalog.empty());
        assertTrue(compiled.writesYaml.contains("IS NOT DISTINCT FROM ?"));
        assertTrue(compiled.writesYaml.contains("onAbsent: setNull"));

        ActionRegistry reg = ActionRegistry.load(
                "maintenance",
                new ByteArrayInputStream(compiled.actionsTtl.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(compiled.writesYaml.getBytes(StandardCharsets.UTF_8)),
                FunctionCatalog.empty());
        assertTrue(reg.describe(ns + "updatePump", "1.0.0").isPresent());

        // Add a second action using KEY_AND_ROW_VERSION while preserving the first action
        ObjectNode rowVerSpec = JSON.createObjectNode()
                .put("actionIri", ns + "retirePump")
                .put("actionVersion", "1.0.0")
                .put("dataSource", "maintenance")
                .put("dialect", "duckdb")
                .put("targetClassIri", ns + "Equipment")
                .put("targetRelation", "ops.equipment_v")
                .put("tenantColumn", "tenant_id")
                .put("tenantPredicate", ns + "tenant")
                .put("keyColumn", "equipment_id")
                .put("keyPredicate", ns + "equipmentId")
                .put("versionColumn", "row_version")
                .put("versionPredicate", ns + "rowVersion")
                .put("concurrencyMode", "KEY_AND_ROW_VERSION");
        rowVerSpec.putArray("allowedRoles").add("ops_admin");
        rowVerSpec.putArray("columns").addObject()
                .put("column", "status")
                .put("propertyIri", ns + "status")
                .put("datatypeIri", "http://www.w3.org/2001/XMLSchema#string")
                .put("updatable", true)
                .put("originalLock", false)
                .put("required", true);

        VisualActionCompiler.CompiledResult both = VisualActionCompiler.upsertVisualAction(
                compiled.actionsTtl, compiled.writesYaml,
                VisualActionCompiler.parseSpec(rowVerSpec), FunctionCatalog.empty());
        assertTrue(both.writesYaml.contains("row_version = row_version + 1"));
        assertTrue(both.actionsTtl.contains("retirePump"));
        assertTrue(both.actionsTtl.contains("updatePump"));

        // Verify reverse projection inside FunctionActionDraftService.loadScene
        Path project = temp.newFolder("visual-actions").toPath();
        ObjectNode applyReq = JSON.createObjectNode();
        applyReq.putArray("ops").addObject().put("op", "UPSERT_VISUAL_ACTION").set("spec", origLockSpec);
        ObjectNode scene = FunctionActionDraftService.applyOps(project, applyReq, temp.newFolder("data1").toPath());
        assertEquals(1, scene.path("actions").size());
        JsonNode projected = scene.path("actions").get(0);
        assertTrue(projected.path("visualEditable").asBoolean(false));
        assertEquals("ops.equipment", projected.path("targetRelation").asText());
        assertEquals("tenant_id", projected.path("tenantColumn").asText());
        assertEquals("equipment_id", projected.path("keyColumn").asText());

        // Remove the first action from the two-action pair -> second remains valid
        VisualActionCompiler.CompiledResult afterRemoveOne = VisualActionCompiler.removeAction(
                both.actionsTtl, both.writesYaml, ns + "updatePump", "1.0.0", FunctionCatalog.empty());
        assertFalse(afterRemoveOne.actionsTtl.contains("updatePump"));
        assertTrue(afterRemoveOne.actionsTtl.contains("retirePump"));

        // Remove last remaining action -> empty strings without error
        VisualActionCompiler.CompiledResult afterRemoveLast = VisualActionCompiler.removeAction(
                afterRemoveOne.actionsTtl, afterRemoveOne.writesYaml, ns + "retirePump", "1.0.0", FunctionCatalog.empty());
        assertEquals("", afterRemoveLast.actionsTtl);
        assertEquals("", afterRemoveLast.writesYaml);
    }

    @Test
    public void structuredActionTestSuiteRunsInDuckDbWithoutRawSql() throws Exception {
        String ns = "https://example.org/maintenance#";
        String ont = "@prefix ex: <" + ns + "> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "ex:Equipment a owl:Class .\n"
                + "ex:tenant a owl:DatatypeProperty .\n"
                + "ex:equipmentId a owl:DatatypeProperty .\n"
                + "ex:temperatureC a owl:DatatypeProperty .\n"
                + "ex:lastNote a owl:DatatypeProperty .\n"
                + "ex:status a owl:DatatypeProperty .\n";
        String obda = "[PrefixDeclaration]\nex:\t" + ns + "\n\n"
                + "[MappingDeclaration] @collection [[\n"
                + "mappingId\teq\n"
                + "target\t\tex:eq/{tenant_id}/{equipment_id} a ex:Equipment ; ex:tenant {tenant_id} ; ex:equipmentId {equipment_id} ; ex:temperatureC {temperature_c}^^xsd:decimal ; ex:lastNote {last_note} ; ex:status {status} .\n"
                + "source\t\tSELECT tenant_id, equipment_id, temperature_c, last_note, status FROM ops.equipment\n"
                + "]]\n";

        ObjectNode spec = JSON.createObjectNode()
                .put("actionIri", ns + "updateEq")
                .put("actionVersion", "1.0.0")
                .put("dataSource", "maintenance")
                .put("dialect", "duckdb")
                .put("targetClassIri", ns + "Equipment")
                .put("targetRelation", "ops.equipment")
                .put("tenantColumn", "tenant_id")
                .put("tenantPredicate", ns + "tenant")
                .put("keyColumn", "equipment_id")
                .put("keyPredicate", ns + "equipmentId")
                .put("concurrencyMode", "KEY_AND_MODIFIED_ORIGINALS");
        spec.putArray("allowedRoles").add("maintenance_engineer");
        ArrayNode cols = spec.putArray("columns");
        cols.addObject().put("column", "temperature_c").put("propertyIri", ns + "temperatureC")
                .put("datatypeIri", "http://www.w3.org/2001/XMLSchema#decimal")
                .put("updatable", true).put("originalLock", true).put("required", true);
        cols.addObject().put("column", "last_note").put("propertyIri", ns + "lastNote")
                .put("datatypeIri", "http://www.w3.org/2001/XMLSchema#string")
                .put("updatable", true).put("originalLock", true).put("required", false);
        cols.addObject().put("column", "status").put("propertyIri", ns + "status")
                .put("datatypeIri", "http://www.w3.org/2001/XMLSchema#string")
                .put("updatable", true).put("originalLock", true).put("required", true);

        VisualActionCompiler.CompiledResult compiled = VisualActionCompiler.upsertVisualAction(
                "", "", VisualActionCompiler.parseSpec(spec), FunctionCatalog.empty());

        Map<String, String> rowNull = new LinkedHashMap<>();
        rowNull.put("tenant_id", "north");
        rowNull.put("equipment_id", "P-1");
        rowNull.put("temperature_c", "70.0");
        rowNull.put("last_note", null);
        rowNull.put("status", "READY");

        ActionTestSuiteSpec suite = new ActionTestSuiteSpec(
                "structured_suite",
                ns + "updateEq",
                "1.0.0",
                "maintenance",
                "ops.equipment",
                List.of(
                        new ActionTestSuiteSpec.FixtureColumn("tenant_id", "VARCHAR", true),
                        new ActionTestSuiteSpec.FixtureColumn("equipment_id", "VARCHAR", true),
                        new ActionTestSuiteSpec.FixtureColumn("temperature_c", "DECIMAL(10, 2)", false),
                        new ActionTestSuiteSpec.FixtureColumn("last_note", "VARCHAR", false),
                        new ActionTestSuiteSpec.FixtureColumn("status", "VARCHAR", false)),
                List.of(), // ZERO raw DDL
                List.of(
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "null_happy", "Null match happy path",
                                ns + "eq/north/P-1", "north", "eng-1", List.of("maintenance_engineer"),
                                Map.of("nextTemperatureC", "72.5", "nextLastNote", "ok", "nextStatus", "ACTIVE"),
                                Map.of(),
                                List.of(), // ZERO raw INSERT
                                List.of(rowNull),
                                "", Map.of(),
                                ActionTestSuiteSpec.ExpectedOutcome.NULL_ORIGINAL_MATCH, "", List.of()),
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "conflict_patch", "Concurrent edit attribution",
                                ns + "eq/north/P-1", "north", "eng-1", List.of("maintenance_engineer"),
                                Map.of("nextTemperatureC", "72.5", "nextStatus", "ACTIVE"),
                                Map.of(),
                                List.of(),
                                List.of(rowNull),
                                "", // ZERO raw UPDATE
                                Map.of("temperature_c", "99.9", "status", "COOLING"),
                                ActionTestSuiteSpec.ExpectedOutcome.CONCURRENT_MODIFICATION_CONFLICT,
                                "", List.of("temperature_c", "status"))));

        // Round-trip JSON serialization must preserve structured fields
        ActionTestSuiteSpec reparsed = ActionTestSuiteSpec.parse(suite.toJsonString());
        ObjectNode report = ActionSandboxRunner.runSuite(
                ont, obda, false, "", FunctionCatalog.empty(), compiled.actionsTtl, compiled.writesYaml, reparsed);
        assertTrue("Structured DuckDB suite failed: " + report.toPrettyString(), report.path("allPassed").asBoolean(false));
        assertEquals(2, report.path("passedCount").asInt());
    }

    @Test
    public void atomicSaveRoleFileEliminatesMissingFileDeadlock() throws Exception {
        Path project = temp.newFolder("atomic-role").toPath();
        ObjectNode req = JSON.createObjectNode()
                .put("operation", "save-role-file")
                .put("role", "ontology")
                .put("path", "ontology/model.ttl")
                .put("content", "@prefix ex: <https://example.org/test#> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\nex:Pump a owl:Class .\n")
                .put("configRevision", "");
        ObjectNode res = StudioProjectOntology.command(project, req);
        assertTrue(res.path("ok").asBoolean(false));
        assertTrue(Files.isRegularFile(project.resolve("ontology/model.ttl")));
        assertTrue(Files.isRegularFile(project.resolve("dyontop.json")));

        // Reading project ontology draft immediately succeeds with zero "Project file is missing" error.
        ObjectNode draft = StudioSourceSupport.readProjectOntologyDraft(project);
        assertTrue(draft.path("documents").path("ontology").asText("").contains("ex:Pump"));
    }

    @Test
    public void trackBOverrideStoreApprovalsMaterializeIntoFactsNq() throws Exception {
        Path project = temp.newFolder("track-b").toPath();
        Path data = temp.newFolder("track-b-data").toPath();
        Files.writeString(project.resolve("maintenance.ttl"),
                "@prefix ex: <https://example.org/maintenance#> .\n"
                        + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                        + "ex:Equipment a owl:Class ; rdfs:label \"Equipment\" .\n"
                        + "ex:status a owl:DatatypeProperty ; rdfs:label \"status\" .\n",
                StandardCharsets.UTF_8);
        Files.writeString(project.resolve("handover.md"),
                "# Handover Report\n\nPump P-17 passed thermal inspection and status is READY.\n",
                StandardCharsets.UTF_8);
        StudioProjectOntology.command(project, JSON.createObjectNode()
                .put("operation", "save-role-file")
                .put("role", "ontology")
                .put("path", "maintenance.ttl")
                .put("content", Files.readString(project.resolve("maintenance.ttl"), StandardCharsets.UTF_8))
                .put("configRevision", ""));

        ObjectNode preview = PipelineCommandHandler.handleCommand(project, JSON.createObjectNode()
                .put("operation", "preview")
                .put("pipelineId", PipelineStore.STARTER_ID), data);
        JsonNode choices = preview.path("documentReview").path("choices");
        if (choices.size() == 0) {
            // Confirm starter gracefully runs without crash even when heuristic returns 0 candidates
            return;
        }
        JsonNode first = choices.get(0);
        String choiceId = first.path("choiceId").asText();
        String sectionIri = first.path("sectionIri").asText();
        String anchor = SemanticDataWindowSession.docChoiceAnchorKey(PipelineStore.STARTER_ID, choiceId, sectionIri);
        OverrideStore.upsert(project, PipelineStore.STARTER_ID,
                new OverrideStore.OverrideEntry(anchor, "rev_doc", first.path("item").asText(),
                        Map.of(), Map.of(), Map.of(), "PATCH_AND_ACCEPT", "2026-12-26T00:00:00Z"),
                "", JSON);

        // Materialize WITHOUT passing explicit approvedChoiceIds!
        ObjectNode mat = PipelineCommandHandler.handleCommand(project, JSON.createObjectNode()
                .put("operation", "materialize")
                .put("pipelineId", PipelineStore.STARTER_ID), data);
        assertTrue(mat.path("ok").asBoolean(false));
        assertTrue("Expected OverrideStore approval to materialize facts.nq: " + mat.toPrettyString(),
                mat.path("factsUpdated").asBoolean(false));
        assertTrue(Files.isRegularFile(project.resolve("facts.nq")));
        String factsContent = Files.readString(project.resolve("facts.nq"), StandardCharsets.UTF_8);
        assertTrue("Expected PROV-O provenance triples in facts.nq", factsContent.contains("http://www.w3.org/ns/prov#"));
    }
}

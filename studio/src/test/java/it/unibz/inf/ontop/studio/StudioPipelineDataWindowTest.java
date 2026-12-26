package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import it.unibz.inf.ontop.rdf4j.repository.OntopRepository;
import it.unibz.inf.ontop.studio.datawindow.OverrideStore;
import it.unibz.inf.ontop.studio.datawindow.PipelineCommandHandler;
import it.unibz.inf.ontop.studio.datawindow.SemanticDataWindowSession;
import it.unibz.inf.ontop.studio.pipeline.OntopLensesCompilerVisitor;
import it.unibz.inf.ontop.studio.pipeline.PipelineSpec;
import it.unibz.inf.ontop.studio.pipeline.PipelineStore;
import it.unibz.inf.ontop.studio.pipeline.ProvenanceMaterializerVisitor;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.vocabulary.PROV;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.TupleQuery;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioPipelineDataWindowTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void pipelineSpecLayoutChangePreservesSemanticDigestAndRejectsSecrets() throws Exception {
        Path root = temp.newFolder("proj-ast").toPath().toRealPath();
        ObjectNode nodeA = JSON.createObjectNode()
                .put("id", "src1").put("kind", "source").put("track", "sql-relation").put("label", "Telemetry");
        nodeA.putObject("config").put("sourceId", "s1");
        ObjectNode nodeB = JSON.createObjectNode()
                .put("id", "out1").put("kind", "ontology-output").put("track", "sql-relation").put("label", "Output");
        nodeB.putObject("config").put("track", "vkg-lenses").put("targetClassIri", "https://example.org/Pump")
                .put("iriTemplate", "https://example.org/pump/{id}");

        ObjectNode raw1 = JSON.createObjectNode().put("schemaVersion", 1).put("id", "p1").put("name", "Test Pipe");
        raw1.putArray("nodes").add(nodeA).add(nodeB);
        raw1.putArray("edges").addObject().put("id", "e1").put("source", "src1").put("target", "out1").put("track", "sql-relation");
        raw1.putObject("layout").putObject("src1").put("x", 10).put("y", 20);

        ObjectNode raw2 = raw1.deepCopy();
        raw2.withObjectProperty("layout").putObject("src1").put("x", 420).put("y", 180);

        PipelineSpec spec1 = PipelineSpec.fromJson(raw1, JSON);
        PipelineSpec spec2 = PipelineSpec.fromJson(raw2, JSON);
        assertEquals(spec1.semanticDigest(JSON), spec2.semanticDigest(JSON));

        // Save CAS round-trip
        var saved = PipelineStore.save(root, spec1, "", JSON);
        assertFalse(saved.revision.isBlank());
        assertThrows(Exception.class, () -> PipelineStore.save(root, spec2, "stale-rev", JSON));
        var updated = PipelineStore.save(root, spec2, saved.revision, JSON);
        assertEquals(spec1.semanticDigest(JSON), updated.spec.semanticDigest(JSON));

        // Secret key rejection
        ObjectNode bad = raw1.deepCopy();
        bad.path("nodes").get(0).withObjectProperty("config").put("password", "secret123");
        assertThrows(IllegalArgumentException.class, () -> PipelineSpec.fromJson(bad, JSON));
    }

    @Test
    public void compilesAllFiveLensKindsAndQueriesThroughRealOntopAndDuckDb() throws Exception {
        Path dbFile = temp.newFile("lenses-test.duckdb").toPath();
        Files.deleteIfExists(dbFile);
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE raw_a (id VARCHAR PRIMARY KEY, label VARCHAR, active BOOLEAN)");
            st.execute("INSERT INTO raw_a VALUES ('a1', 'Alpha', true), ('a2', 'Hidden', false)");
            st.execute("CREATE TABLE raw_b (code VARCHAR PRIMARY KEY, title VARCHAR, amount DOUBLE)");
            st.execute("INSERT INTO raw_b VALUES ('b1', 'Beta', 12.5)");
        }

        // Build BasicLens + UnionLens (with aligned BasicLens CAST branches) + Level-1 SQLLens + JoinLens + FlattenLens AST checks
        ObjectNode specJson = JSON.createObjectNode().put("schemaVersion", 1).put("id", "multi").put("name", "Multi Lens");
        ArrayNode nodes = specJson.putArray("nodes");
        nodes.addObject().put("id", "sa").put("kind", "source").put("track", "sql-relation").put("label", "A").putObject("config");
        nodes.addObject().put("id", "sb").put("kind", "source").put("track", "sql-relation").put("label", "B").putObject("config");

        ObjectNode basicCfg = JSON.createObjectNode().put("operator", "project-filter").put("filterExpression", "active = true");
        basicCfg.putArray("addedColumns");
        basicCfg.putArray("hiddenColumns").add("active");
        basicCfg.putArray("keyColumns").add("id");
        basicCfg.putArray("nonNullColumns").add("id").add("label");
        nodes.addObject().put("id", "clean_a").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "Clean A").set("config", basicCfg);

        ObjectNode unionCfg = JSON.createObjectNode().put("operator", "union").put("makeDistinct", false).put("provenanceColumn", "src");
        ArrayNode aligned = unionCfg.putArray("alignedColumns");
        ObjectNode ac1 = aligned.addObject().put("name", "uid").put("castType", "VARCHAR");
        ac1.putObject("branchExpressions").put("clean_a", "id").put("sb", "code");
        ObjectNode ac2 = aligned.addObject().put("name", "title").put("castType", "VARCHAR");
        ac2.putObject("branchExpressions").put("clean_a", "label").put("sb", "title");
        unionCfg.putArray("hiddenColumns").add("id").add("label").add("code").add("amount");
        nodes.addObject().put("id", "u_ab").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "Union AB").set("config", unionCfg);

        ObjectNode outCfg = JSON.createObjectNode()
                .put("track", "vkg-lenses")
                .put("targetClassIri", "https://example.org/Item")
                .put("iriTemplate", "https://example.org/item/{uid}");
        outCfg.putArray("propertyMappings").addObject()
                .put("column", "title").put("propertyIri", "http://www.w3.org/2000/01/rdf-schema#label");
        nodes.addObject().put("id", "out").put("kind", "ontology-output").put("track", "sql-relation")
                .put("label", "Out").set("config", outCfg);

        ArrayNode edges = specJson.putArray("edges");
        edges.addObject().put("id", "e1").put("source", "sa").put("target", "clean_a").put("track", "sql-relation");
        edges.addObject().put("id", "e2").put("source", "clean_a").put("target", "u_ab").put("track", "sql-relation");
        edges.addObject().put("id", "e3").put("source", "sb").put("target", "u_ab").put("track", "sql-relation");
        edges.addObject().put("id", "e4").put("source", "u_ab").put("target", "out").put("track", "sql-relation");

        PipelineSpec spec = PipelineSpec.fromJson(specJson, JSON);
        var compiled = OntopLensesCompilerVisitor.compile(spec,
                Map.of("sa", List.of("raw_a"), "sb", List.of("raw_b")), Map.of(), JSON);

        // Verify exact Ontop 5 JSON structure rules
        assertTrue(compiled.lensesText.contains("\"type\" : \"BasicLens\""));
        assertTrue(compiled.lensesText.contains("\"type\" : \"UnionLens\""));
        assertTrue(compiled.lensesText.contains("\"isPrimaryKey\" : false"));
        assertTrue(compiled.lensesText.contains("\"added\""));
        assertTrue(compiled.lensesText.contains("\"hidden\""));

        // Verify BasicLens is directly queryable via real OntopRepository + DuckDB
        ObjectNode basicOnlySpecJson = JSON.createObjectNode().put("schemaVersion", 1).put("id", "b1").put("name", "Basic");
        basicOnlySpecJson.putArray("nodes")
                .addObject().put("id", "sa").put("kind", "source").put("track", "sql-relation").put("label", "A").putObject("config");
        basicOnlySpecJson.withArray("nodes")
                .addObject().put("id", "clean_a").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "Clean A").set("config", basicCfg);
        ObjectNode basicOutCfg = JSON.createObjectNode()
                .put("track", "vkg-lenses")
                .put("targetClassIri", "https://example.org/Item")
                .put("iriTemplate", "https://example.org/item/{id}");
        basicOutCfg.putArray("propertyMappings").addObject()
                .put("column", "label").put("propertyIri", "http://www.w3.org/2000/01/rdf-schema#label");
        basicOnlySpecJson.withArray("nodes")
                .addObject().put("id", "out").put("kind", "ontology-output").put("track", "sql-relation")
                .put("label", "Out").set("config", basicOutCfg);
        basicOnlySpecJson.putArray("edges")
                .addObject().put("id", "e1").put("source", "sa").put("target", "clean_a").put("track", "sql-relation");
        basicOnlySpecJson.withArray("edges")
                .addObject().put("id", "e2").put("source", "clean_a").put("target", "out").put("track", "sql-relation");

        var basicCompiled = OntopLensesCompilerVisitor.compile(
                PipelineSpec.fromJson(basicOnlySpecJson, JSON),
                Map.of("sa", List.of("raw_a")), Map.of(), JSON);

        Properties props = new Properties();
        props.setProperty("jdbc.url", "jdbc:duckdb:" + dbFile);
        props.setProperty("jdbc.driver", "org.duckdb.DuckDBDriver");
        OntopSQLOWLAPIConfiguration cfg = OntopSQLOWLAPIConfiguration.defaultBuilder()
                .properties(props)
                .ontologyReader(new StringReader("@prefix owl: <http://www.w3.org/2002/07/owl#> . <https://example.org/Item> a owl:Class ."))
                .lensesReader(new StringReader(basicCompiled.lensesText))
                .nativeOntopMappingReader(new StringReader(basicCompiled.obdaMapping))
                .build();
        OntopRepository repo = OntopRepository.defaultRepository(cfg);
        repo.init();
        try (var conn = repo.getConnection()) {
            TupleQuery q = conn.prepareTupleQuery(QueryLanguage.SPARQL,
                    "SELECT ?s ?l WHERE { ?s a <https://example.org/Item> ; <http://www.w3.org/2000/01/rdf-schema#label> ?l }");
            try (var res = q.evaluate()) {
                assertTrue(res.hasNext());
                assertEquals("Alpha", res.next().getValue("l").stringValue());
                assertFalse(res.hasNext());
            }
        } finally {
            repo.close();
        }

        // Verify FlattenLens uses JSON key "new", JoinLens uses "join", and Level-2 SQLLens is rejected
        ObjectNode jfJson = JSON.createObjectNode().put("schemaVersion", 1).put("id", "jf").put("name", "JoinFlatten");
        jfJson.putArray("nodes")
                .addObject().put("id", "s1").put("kind", "source").put("track", "sql-relation").put("label", "S1").putObject("config");
        jfJson.withArray("nodes")
                .addObject().put("id", "s2").put("kind", "source").put("track", "sql-relation").put("label", "S2").putObject("config");
        ObjectNode joinCfg = JSON.createObjectNode().put("operator", "join").put("filterExpression", "a_id = b_id");
        joinCfg.putArray("columnPrefixes").add("a_").add("b_");
        joinCfg.putArray("addedColumns");
        joinCfg.putArray("hiddenColumns");
        jfJson.withArray("nodes").addObject().put("id", "j1").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "Join").set("config", joinCfg);
        ObjectNode flatCfg = JSON.createObjectNode().put("operator", "flatten").put("newColumn", "tag");
        flatCfg.putObject("flattenedColumn").put("name", "a_tags").put("datatype", "json");
        flatCfg.putArray("keptColumns").add("a_id");
        jfJson.withArray("nodes").addObject().put("id", "f1").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "Flat").set("config", flatCfg);
        jfJson.putArray("edges")
                .addObject().put("id", "e1").put("source", "s1").put("target", "j1").put("track", "sql-relation");
        jfJson.withArray("edges")
                .addObject().put("id", "e2").put("source", "s2").put("target", "j1").put("track", "sql-relation");
        jfJson.withArray("edges")
                .addObject().put("id", "e3").put("source", "j1").put("target", "f1").put("track", "sql-relation");
        var jfCompiled = OntopLensesCompilerVisitor.compile(
                PipelineSpec.fromJson(jfJson, JSON),
                Map.of("s1", List.of("raw_a"), "s2", List.of("raw_b")), Map.of(), JSON);
        assertTrue(jfCompiled.lensesText.contains("\"join\" : {"));
        assertTrue(jfCompiled.lensesText.contains("\"new\" : \"tag\""));

        // Level-2 SQLLens must fail; Level-1 SQLLens must omit foreignKeys
        ObjectNode badSql = jfJson.deepCopy();
        ObjectNode sqlCfg = JSON.createObjectNode().put("operator", "sql").put("query", "SELECT * FROM raw_a");
        sqlCfg.putArray("foreignKeys").addObject().put("name", "fk1").putArray("from").add("id");
        badSql.withArray("nodes").addObject().put("id", "q2").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "SQL").set("config", sqlCfg);
        badSql.withArray("edges").addObject().put("id", "e4").put("source", "f1").put("target", "q2").put("track", "sql-relation");
        assertThrows(IllegalArgumentException.class, () -> OntopLensesCompilerVisitor.compile(
                PipelineSpec.fromJson(badSql, JSON),
                Map.of("s1", List.of("raw_a"), "s2", List.of("raw_b")), Map.of(), JSON));

        ObjectNode okSql = JSON.createObjectNode().put("schemaVersion", 1).put("id", "sq").put("name", "SQL1");
        okSql.putArray("nodes").addObject().put("id", "s1").put("kind", "source").put("track", "sql-relation").put("label", "S1").putObject("config");
        ObjectNode fkCfg = sqlCfg.deepCopy();
        fkCfg.withArray("foreignKeys").get(0);
        ((ObjectNode) fkCfg.get("foreignKeys").get(0)).putArray("toRelation").add("raw_b");
        ((ObjectNode) fkCfg.get("foreignKeys").get(0)).putArray("toColumns").add("code");
        okSql.withArray("nodes").addObject().put("id", "q1").put("kind", "rule-transform").put("track", "sql-relation")
                .put("label", "SQL").set("config", fkCfg);
        okSql.putArray("edges").addObject().put("id", "e1").put("source", "s1").put("target", "q1").put("track", "sql-relation");
        var sqlCompiled = OntopLensesCompilerVisitor.compile(
                PipelineSpec.fromJson(okSql, JSON), Map.of("s1", List.of("raw_a")), Map.of(), JSON);
        assertTrue(sqlCompiled.lensesText.contains("\"type\" : \"SQLLens\""));
        assertFalse(sqlCompiled.lensesText.contains("\"foreignKeys\""));
        assertFalse(sqlCompiled.warnings.isEmpty());
    }

    @Test
    public void dataWindowRoutesShaclViolationsReplaysOverridesDetectsConflictsAndPreservesOutOfWindow() throws Exception {
        Path root = temp.newFolder("proj-dw").toPath().toRealPath();
        Path dataDir = temp.newFolder("data-dw").toPath().toRealPath();
        Path csv = root.resolve("pump_telemetry.csv");
        Files.writeString(csv,
                "equipment_id,reading_ts,temperature_c,vibration_mm_s,status\n"
                        + "P-17,2026-12-20T08:00:00Z,68.4,2.1,normal\n"
                        + "P-17,2026-12-20T09:00:00Z,71.2,2.8,normal\n"
                        + "P-22,2026-12-20T09:00:00Z,,4.9,warning\n"
                        + "P-22,2026-12-20T10:00:00Z,84.5,6.2,alert\n",
                StandardCharsets.UTF_8);

        PipelineSpec starter = PipelineStore.synthesizeStarter(root, JSON);
        PipelineStore.save(root, starter, "", JSON);

        // Initial preview: 2 Primary (P-17), 1 ErrorReview (P-22 null temp), 1 Filtered (P-22 alert), 4 OriginalShadow
        ObjectNode p1 = SemanticDataWindowSession.preview(root, starter, "out_vkg",
                OverrideStore.load(root, starter.id, JSON), 200, dataDir, JSON);
        assertTrue(p1.toString(), p1.path("ok").asBoolean());
        assertEquals(2, p1.path("counts").path("primary").asInt());
        assertEquals(1, p1.path("counts").path("errorReview").asInt());
        assertEquals(1, p1.path("counts").path("filtered").asInt());
        assertEquals(4, p1.path("counts").path("originalShadow").asInt());
        assertTrue(p1.path("ontopValidated").asBoolean());
        assertTrue("Expected ontopTripleCount >= 6, got " + p1.path("ontopTripleCount").asInt(),
                p1.path("ontopTripleCount").asInt() >= 6);

        // Patch offending P-22 null temperature_c -> 76.5 and keep an unrelated out-of-window anchor
        JsonNode errRow = p1.path("errorReview").get(0);
        String anchor = errRow.path("rowAnchorKey").asText();
        Map<String, String> keyVals = Map.of("equipment_id", "P-22", "reading_ts", "2026-12-20T09:00:00Z");
        Map<String, String> expOrig = new LinkedHashMap<>();
        expOrig.put("temperature_c", null);
        OverrideStore.LoadedOverrides ov1 = OverrideStore.upsert(root, starter.id,
                new OverrideStore.OverrideEntry(anchor, "out_vkg", errRow.path("keyDisplay").asText(),
                        keyVals, expOrig, Map.of("temperature_c", "76.5"), "PATCH_AND_ACCEPT", Instant.now().toString()),
                "", JSON);
        OverrideStore.LoadedOverrides ov2 = OverrideStore.upsert(root, starter.id,
                new OverrideStore.OverrideEntry("sha256:out-of-window-sentinel", "out_vkg", "equipment_id=P-99",
                        Map.of("equipment_id", "P-99"), Map.of(), Map.of("temperature_c", "50.0"),
                        "PATCH_AND_ACCEPT", Instant.now().toString()),
                ov1.revision, JSON);

        ObjectNode p2 = SemanticDataWindowSession.preview(root, starter, "out_vkg", ov2, 200, dataDir, JSON);
        assertEquals(3, p2.path("counts").path("primary").asInt());
        assertEquals(0, p2.path("counts").path("errorReview").asInt());
        assertEquals(1, p2.path("counts").path("filtered").asInt());
        assertTrue(p2.toString(), p2.path("ontopValidated").asBoolean());
        assertEquals(15, p2.path("ontopTripleCount").asInt());
        // Sentinel anchor outside preview rows must remain preserved
        assertTrue(OverrideStore.load(root, starter.id, JSON).byAnchor.containsKey("sha256:out-of-window-sentinel"));

        // Mutate underlying CSV cell to a third value -> STALE_OVERRIDE_CONFLICT
        Files.writeString(csv,
                "equipment_id,reading_ts,temperature_c,vibration_mm_s,status\n"
                        + "P-17,2026-12-20T08:00:00Z,68.4,2.1,normal\n"
                        + "P-17,2026-12-20T09:00:00Z,71.2,2.8,normal\n"
                        + "P-22,2026-12-20T09:00:00Z,91.0,4.9,warning\n"
                        + "P-22,2026-12-20T10:00:00Z,84.5,6.2,alert\n",
                StandardCharsets.UTF_8);
        ObjectNode p3 = SemanticDataWindowSession.preview(root, starter, "out_vkg", ov2, 200, dataDir, JSON);
        assertEquals(1, p3.path("counts").path("errorReview").asInt());
        assertEquals("STALE_OVERRIDE_CONFLICT", p3.path("errorReview").get(0).path("reasonCode").asText());

        // Test workspace_pipeline_propose draft round-trip (relaxing filter or null rule reduces errors)
        ObjectNode proposal = starter.toJson(JSON);
        for (JsonNode n : proposal.path("nodes")) {
            if ("out_vkg".equals(n.path("id").asText())) {
                ((ObjectNode) n.path("config")).putArray("nonNullColumns");
                ((ObjectNode) n.path("config")).putArray("shaclRules");
            }
            if ("rule_clean".equals(n.path("id").asText())) {
                ((ObjectNode) n.path("config")).putArray("nonNullColumns");
            }
        }
        // Revert stale override first so before/after reflects rule change cleanly
        OverrideStore.revert(root, starter.id, anchor, ov2.revision, JSON);
        Files.writeString(csv,
                "equipment_id,reading_ts,temperature_c,vibration_mm_s,status\n"
                        + "P-17,2026-12-20T08:00:00Z,68.4,2.1,normal\n"
                        + "P-22,2026-12-20T09:00:00Z,,4.9,warning\n",
                StandardCharsets.UTF_8);
        ObjectNode propRes = PipelineCommandHandler.propose(root, starter.id, proposal,
                starter.id + ".pipeline.draft.json", dataDir);
        assertTrue(propRes.toString(), propRes.path("ok").asBoolean());
        assertEquals(1, propRes.path("beforeErrorCount").asInt());
        assertEquals(0, propRes.path("afterErrorCount").asInt());
        assertTrue(Files.isRegularFile(root.resolve(propRes.path("draftFile").asText())));
    }

    @Test
    public void provenanceMaterializerEmitsProvOQuadsReadableInFactsNq() throws Exception {
        Path root = temp.newFolder("proj-prov").toPath().toRealPath();
        Path dataDir = temp.newFolder("data-prov").toPath().toRealPath();
        try (var ont = StudioKnowledgeExample.class.getResourceAsStream("/dyontop/studio/maintenance/maintenance.ttl");
             var pdf = StudioKnowledgeExample.class.getResourceAsStream("/dyontop/studio/maintenance/Site installation.pdf")) {
            Files.copy(ont, root.resolve("maintenance.ttl"));
            Files.copy(pdf, root.resolve("Site installation.pdf"));
        }
        ObjectNode cfg = JSON.createObjectNode().put("schemaVersion", 1);
        cfg.putObject("files").put("ontology", "maintenance.ttl");
        StudioSourceSupport.saveProjectOntologyStatus(root, cfg, "");

        PipelineSpec starter = PipelineStore.synthesizeStarter(root, JSON);
        ObjectNode review = ProvenanceMaterializerVisitor.collectCandidates(root, starter, dataDir, JSON);
        assertTrue(review.path("choices").size() > 0);
        String firstId = review.path("choices").get(0).path("choiceId").asText();
        String facts = ProvenanceMaterializerVisitor.materializeWithProvO(
                "", starter.id, starter.semanticDigest(JSON), review, Set.of(firstId), Instant.parse("2026-12-25T12:00:00Z"));
        Model model = StudioSourceSupport.readFactsNQuads(facts);
        assertTrue(model.contains(null, RDF.TYPE, PROV.ACTIVITY));
        assertTrue(model.contains(null, RDF.TYPE, PROV.ENTITY));
        assertTrue(model.contains(null, PROV.WAS_DERIVED_FROM, null));
        assertTrue(model.contains(null, PROV.WAS_GENERATED_BY, null));
        assertTrue(model.contains(null, PROV.GENERATED_AT_TIME, null));
    }
}

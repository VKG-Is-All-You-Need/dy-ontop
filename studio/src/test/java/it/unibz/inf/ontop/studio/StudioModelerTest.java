package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.modeler.ModelerCommandHandler;
import it.unibz.inf.ontop.studio.modeler.ModelerDraftService;
import it.unibz.inf.ontop.studio.modeler.ObdaDocumentCodec;
import it.unibz.inf.ontop.studio.modeler.OntologyTurtleCodec;
import it.unibz.inf.ontop.studio.modeler.RelationCatalogResolver;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioModelerTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void losslessSpanPatchingPreservesCommentsPrefixesAndUntouchedBlocks() throws Exception {
        String baseTtl = "# File header comment kept verbatim\n"
                + "@prefix ex: <https://example.org/m/> .\n"
                + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n"
                + "# Equipment doc comment\n"
                + "ex:Equipment a owl:Class ;\n"
                + "    rdfs:label \"Equipment\"@en ;\n"
                + "    rdfs:comment \"Plant unit v1.0\"@en .\n\n"
                + "# Site stays untouched\n"
                + "ex:Site a owl:Class ;\n"
                + "    rdfs:label \"Site\"@en .\n";

        OntologyTurtleCodec.ModelEditOp addReified = new OntologyTurtleCodec.ModelEditOp();
        addReified.kind = OntologyTurtleCodec.ModelEditOp.Kind.UPSERT_CLASS;
        addReified.iri = "https://example.org/m/Inspection";
        addReified.nodeKind = "REIFIED_RELATION_CLASS";
        addReified.label = "Inspection Event";
        addReified.description = "N-ary link between equipment and site";
        OntologyTurtleCodec.AttributeSpec score = new OntologyTurtleCodec.AttributeSpec();
        score.propertyIri = "https://example.org/m/riskScore";
        score.label = "Risk Score";
        score.datatypeIri = "http://www.w3.org/2001/XMLSchema#double";
        score.minCount = 1;
        score.maxCount = 1;
        addReified.attributes.add(score);
        OntologyTurtleCodec.RoleSpec eqRole = new OntologyTurtleCodec.RoleSpec();
        eqRole.propertyIri = "https://example.org/m/inspectsEquipment";
        eqRole.label = "Inspects";
        eqRole.targetClassIri = "https://example.org/m/Equipment";
        eqRole.minCount = 1;
        eqRole.maxCount = 1;
        addReified.participantRoles.add(eqRole);

        OntologyTurtleCodec.PatchResult res = OntologyTurtleCodec.applyOntologyOperations(
                baseTtl, List.of(addReified), Locale.ENGLISH);
        assertFalse("Span patch must not fall back to full reformat", res.reformattedFallback);
        assertTrue(res.turtle.contains("# File header comment kept verbatim"));
        assertTrue(res.turtle.contains("# Equipment doc comment"));
        assertTrue(res.turtle.contains("# Site stays untouched"));
        assertTrue(res.turtle.contains("\"Plant unit v1.0\"@en"));
        assertTrue(res.turtle.contains("\"REIFIED_RELATION\""));
        assertTrue(res.turtle.contains("qualifiedCardinality"));

        // SHACL lossless span patch preserves existing comments and custom sh:sparql constraints
        String baseShapes = "# SHACL header comment\n"
                + "@prefix ex: <https://example.org/m/> .\n"
                + "@prefix sh: <http://www.w3.org/ns/shacl#> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n"
                + "# Custom site shape untouched\n"
                + "ex:SiteShape a sh:NodeShape ;\n"
                + "    sh:targetClass ex:Site ;\n"
                + "    sh:closed false .\n";
        OntologyTurtleCodec.ShapeEditOp sop = new OntologyTurtleCodec.ShapeEditOp();
        sop.kind = OntologyTurtleCodec.ShapeEditOp.Kind.UPSERT_SHAPE;
        sop.targetClassIri = "https://example.org/m/Inspection";
        OntologyTurtleCodec.ShapePropertySpec sp = new OntologyTurtleCodec.ShapePropertySpec();
        sp.pathIri = "https://example.org/m/riskScore";
        sp.datatypeIri = "http://www.w3.org/2001/XMLSchema#double";
        sp.minCount = 1;
        sp.maxCount = 1;
        sp.minInclusive = 0.0;
        sp.maxInclusive = 100.0;
        sop.properties.add(sp);
        OntologyTurtleCodec.PatchResult sRes = OntologyTurtleCodec.applyShaclOperations(baseShapes, List.of(sop));
        assertFalse(sRes.reformattedFallback);
        assertTrue(sRes.turtle.contains("# SHACL header comment"));
        assertTrue(sRes.turtle.contains("# Custom site shape untouched"));
        assertTrue(sRes.turtle.contains("sh:closed false"));
        assertTrue(sRes.turtle.contains("sh:minCount 1"));
        assertTrue(sRes.turtle.contains("sh:maxCount 1"));

        // OBDA lossless span patch preserves ; comments and untouched mappingId stanzas
        String baseObda = "[PrefixDeclaration]\n"
                + "ex:\thttps://example.org/m/\n"
                + "rdfs:\thttp://www.w3.org/2000/01/rdf-schema#\n\n"
                + "[MappingDeclaration] @collection [[\n"
                + "; Keep this exact comment above equipment rule\n"
                + "mappingId\tequipment-base\n"
                + "target\t\tex:eq/{id} a ex:Equipment ; rdfs:label {name} .\n"
                + "source\t\tSELECT id, name FROM equipment\n"
                + "]]\n";
        ObdaDocumentCodec.TriplesMapPatch addMap = new ObdaDocumentCodec.TriplesMapPatch();
        addMap.kind = ObdaDocumentCodec.TriplesMapPatch.Kind.UPSERT;
        addMap.mappingId = "inspection-lens";
        addMap.classIri = "https://example.org/m/Inspection";
        addMap.subjectTemplate = "https://example.org/m/insp/{equipment_id}/{reading_ts}";
        addMap.sourceSql = "SELECT equipment_id, reading_ts, risk_score FROM \"lenses\".\"p_pipe1__clean\"";
        addMap.propertyBindings.add(new ObdaDocumentCodec.PropertyBinding(
                "https://example.org/m/riskScore", "risk_score", "http://www.w3.org/2001/XMLSchema#double", false, ""));
        String patchedObda = ObdaDocumentCodec.upsertOrRemoveMappings(baseObda, Map.of("xsd", "http://www.w3.org/2001/XMLSchema#"), List.of(addMap));
        assertTrue(patchedObda.contains("; Keep this exact comment above equipment rule"));
        assertTrue(patchedObda.contains("mappingId\tequipment-base"));
        assertTrue(patchedObda.contains("mappingId\tinspection-lens"));
        assertTrue(patchedObda.contains("\"lenses\".\"p_pipe1__clean\""));
        assertTrue(patchedObda.contains("{equipment_id}/{reading_ts}"));
    }

    @Test
    public void discoversBaseTablesAndPhase2LensesAndValidatesCompositeIriOnline() throws Exception {
        Path root = temp.newFolder("proj-lens").toPath().toRealPath();
        Path dataDir = temp.newFolder("data-lens").toPath().toRealPath();
        Path dbFile = root.resolve("plant.duckdb");
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE telemetry (equipment_id VARCHAR, reading_ts VARCHAR, temperature_c DOUBLE, status VARCHAR)");
            st.execute("INSERT INTO telemetry VALUES ('P-17', '2026-12-20T08:00:00Z', 68.4, 'normal')");
            st.execute("CREATE TABLE units (unit_id VARCHAR PRIMARY KEY, name VARCHAR)");
            st.execute("INSERT INTO units VALUES ('P-17', 'Pump P-17')");
        }
        Files.writeString(root.resolve("model.ttl"),
                "@prefix ex: <https://example.org/p/> .\n"
                        + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                        + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                        + "ex:Reading a owl:Class .\n"
                        + "ex:temperatureC a owl:DatatypeProperty ; rdfs:domain ex:Reading ; rdfs:range xsd:double .\n");
        Files.writeString(root.resolve("lenses.json"),
                "{\n"
                        + "  \"relations\": [\n"
                        + "    {\"type\":\"BasicLens\",\"name\":[\"\\\"lenses\\\"\",\"\\\"p_pipe1__b0\\\"\"],\"baseRelation\":[\"telemetry\"],\"columns\":{\"added\":[],\"hidden\":[]}},\n"
                        + "    {\"type\":\"BasicLens\",\"name\":[\"\\\"lenses\\\"\",\"\\\"p_pipe1__clean\\\"\"],\"baseRelation\":[\"telemetry\"],\"columns\":{\"added\":[],\"hidden\":[]},\"filterExpression\":\"status <> 'alert'\",\"uniqueConstraints\":{\"added\":[{\"name\":\"uc_key\",\"determinants\":[\"equipment_id\",\"reading_ts\"],\"isPrimaryKey\":false}]}},\n"
                        + "    {\"type\":\"BasicLens\",\"name\":[\"\\\"lenses\\\"\",\"\\\"p_pipe1__clean__ovr\\\"\"],\"baseRelation\":[\"\\\"lenses\\\"\",\"\\\"p_pipe1__clean\\\"\"],\"columns\":{\"added\":[],\"hidden\":[]},\"uniqueConstraints\":{\"added\":[{\"name\":\"uc_key\",\"determinants\":[\"equipment_id\",\"reading_ts\"],\"isPrimaryKey\":false}]}}\n"
                        + "  ]\n"
                        + "}\n");
        Files.writeString(root.resolve("read.obda"),
                "[PrefixDeclaration]\n"
                        + "ex:\thttps://example.org/p/\n"
                        + "xsd:\thttp://www.w3.org/2001/XMLSchema#\n\n"
                        + "[MappingDeclaration] @collection [[\n"
                        + "mappingId\treading-lens\n"
                        + "target\t\tex:reading/{equipment_id} a ex:Reading ; ex:temperatureC {temperature_c}^^xsd:double .\n"
                        + "source\t\tSELECT equipment_id, temperature_c FROM \"lenses\".\"p_pipe1__clean__ovr\"\n"
                        + "]]\n");
        Files.writeString(root.resolve("db.properties"),
                "jdbc.url=jdbc:duckdb:plant.duckdb\njdbc.driver=org.duckdb.DuckDBDriver\n");

        ObjectNode cfg = JSON.createObjectNode().put("schemaVersion", 1);
        cfg.putObject("files").put("ontology", "model.ttl").put("mapping", "read.obda")
                .put("lenses", "lenses.json").put("jdbc", "db.properties");
        StudioProjectOntology.command(root, JSON.createObjectNode().put("operation", "save").put("revision", "").set("config", cfg));

        // Zero-write read-only scene check
        ObjectNode scene = ModelerCommandHandler.handleCommand(root, JSON.createObjectNode().put("operation", "scene"), dataDir);
        assertTrue(scene.path("ok").asBoolean());
        assertFalse(scene.path("hasDraft").asBoolean());
        assertFalse("Read-only browse must not create .dyontop/modeler", Files.exists(root.resolve(".dyontop/modeler")));

        // Catalog must include base tables AND preferred __ovr Lens while hiding __b0 aligner and raw shadowed parent
        ObjectNode catalogJson = ModelerCommandHandler.handleCommand(root, JSON.createObjectNode().put("operation", "catalog"), dataDir);
        String catStr = catalogJson.toString();
        assertTrue(catStr.contains("BASE_TABLE"));
        assertTrue(catStr.contains("ONTOP_LENS"));
        assertTrue(catStr.contains("p_pipe1__clean__ovr"));
        assertFalse("Union branch aligner __b0 must be hidden", catStr.contains("p_pipe1__b0"));
        assertFalse("Shadowed raw lens must be hidden when __ovr exists", catStr.contains("\"id\":\"\\\"lenses\\\".\\\"p_pipe1__clean\\\"\""));

        // Incomplete composite key IRI template must raise INCOMPLETE_KEY_TEMPLATE warning
        ObjectNode val1 = ModelerCommandHandler.handleCommand(root, JSON.createObjectNode().put("operation", "validate"), dataDir);
        assertTrue(val1.path("ok").asBoolean());
        assertTrue("Expected INCOMPLETE_KEY_TEMPLATE warning: " + val1, val1.toString().contains("INCOMPLETE_KEY_TEMPLATE"));
    }

    @Test
    public void supportsThreeTopologyCasPublishBaseConflictRestoreDiscardAndActionGuard() throws Exception {
        Path dataDir = temp.newFolder("data-cas").toPath().toRealPath();

        // Branch A: File-backed project + BASE_CONFLICT + ghost restore + discard
        Path fileProj = temp.newFolder("proj-files").toPath().toRealPath();
        Files.writeString(fileProj.resolve("model.ttl"),
                "@prefix ex: <https://example.org/f/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "ex:Asset a owl:Class .\nex:KeepMe a owl:Class .\n");
        ObjectNode fCfg = JSON.createObjectNode().put("schemaVersion", 1);
        fCfg.putObject("files").put("ontology", "model.ttl");
        StudioProjectOntology.command(fileProj, JSON.createObjectNode().put("operation", "save").put("revision", "").set("config", fCfg));

        // Remove KeepMe -> appears as REMOVED ghost -> restore -> publish
        ObjectNode rmOp = JSON.createObjectNode().put("operation", "apply-ops");
        rmOp.putArray("ops").addObject().put("op", "REMOVE_CLASS").put("iri", "https://example.org/f/KeepMe");
        ObjectNode afterRm = ModelerCommandHandler.handleCommand(fileProj, rmOp, dataDir);
        assertEquals(1, afterRm.path("diffSummary").path("removed").asInt());

        // Restore ghost KeepMe
        ObjectNode restOp = JSON.createObjectNode().put("operation", "apply-ops");
        restOp.putArray("ops").addObject().put("op", "RESTORE_CLASS").put("iri", "https://example.org/f/KeepMe");
        ObjectNode afterRest = ModelerCommandHandler.handleCommand(fileProj, restOp, dataDir);
        assertEquals(0, afterRest.path("diffSummary").path("removed").asInt());

        // Mutate baseline on disk -> publish must fail with BASE_CONFLICT
        Files.writeString(fileProj.resolve("model.ttl"),
                "@prefix ex: <https://example.org/f/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "ex:Asset a owl:Class .\nex:KeepMe a owl:Class .\nex:ExternalEdit a owl:Class .\n");
        ObjectNode conflictRes = ModelerCommandHandler.handleCommand(fileProj,
                JSON.createObjectNode().put("operation", "publish").put("expectedDraftRevision", afterRest.path("draftRevision").asText()),
                dataDir);
        assertFalse(conflictRes.path("ok").asBoolean());
        assertEquals("BASE_CONFLICT", conflictRes.path("code").asText());

        // Discard cleans up .dyontop/modeler and empty .dyontop
        ModelerCommandHandler.handleCommand(fileProj, JSON.createObjectNode().put("operation", "discard"), dataDir);
        assertFalse(Files.exists(fileProj.resolve(".dyontop/modeler")));

        // Branch B: ZIP-backed workspace preserves jdbc.initScript and does NOT mutate dyontop.json files
        Path zipProj = temp.newFolder("proj-zip").toPath().toRealPath();
        ObjectNode zipDraft = JSON.createObjectNode().put("format", "obda");
        zipDraft.putObject("documents")
                .put("ontology", "@prefix ex: <https://example.org/z/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\nex:Pump a owl:Class .\n")
                .put("mapping", "[PrefixDeclaration]\nex:\thttps://example.org/z/\n\n[MappingDeclaration] @collection [[\n]]\n")
                .put("jdbc", "jdbc.url=jdbc:duckdb::memory:\njdbc.initScript=CREATE TABLE x (id INT)\n");
        byte[] origZip = StudioWorkspace.read(zipDraft).archive();
        Files.write(zipProj.resolve("app.zip"), origZip);
        Files.writeString(zipProj.resolve("dyontop.json"), "{\n  \"schemaVersion\": 1,\n  \"workspace\": \"app.zip\",\n  \"files\": {}\n}\n");

        ObjectNode zAdd = JSON.createObjectNode().put("operation", "apply-ops");
        zAdd.putArray("ops").addObject().put("op", "UPSERT_CLASS")
                .put("iri", "https://example.org/z/Valve").put("nodeKind", "ENTITY_CLASS").put("label", "Valve");
        ObjectNode zDraft = ModelerCommandHandler.handleCommand(zipProj, zAdd, dataDir);
        assertEquals("ZIP", zDraft.path("topology").asText());
        ObjectNode zPub = ModelerCommandHandler.handleCommand(zipProj,
                JSON.createObjectNode().put("operation", "publish").put("expectedDraftRevision", zDraft.path("draftRevision").asText()),
                dataDir);
        assertTrue(zPub.toString(), zPub.path("ok").asBoolean());
        assertEquals("ZIP", zPub.path("topology").asText());
        String reopenedManifest = Files.readString(zipProj.resolve("dyontop.json"));
        assertFalse("ZIP publish must not inject files.ontology", reopenedManifest.contains("\"ontology\""));
        ObjectNode reopenedZip = StudioWorkspace.openArchive(zipProj.resolve("app.zip"));
        assertTrue(reopenedZip.path("documents").path("ontology").asText().contains("Valve"));
        assertTrue("ZIP publish must preserve jdbc.initScript verbatim",
                reopenedZip.path("documents").path("jdbc").asText().contains("jdbc.initScript=CREATE TABLE x (id INT)"));

        // Branch C: Fresh unbound project creates ontology/model.ttl + dyontop.json
        Path unboundProj = temp.newFolder("proj-unbound").toPath().toRealPath();
        ObjectNode uAdd = JSON.createObjectNode().put("operation", "apply-ops");
        uAdd.putArray("ops").addObject().put("op", "UPSERT_CLASS")
                .put("iri", "https://example.org/u/Plant").put("nodeKind", "ENTITY_CLASS").put("label", "Plant");
        ObjectNode uDraft = ModelerCommandHandler.handleCommand(unboundProj, uAdd, dataDir);
        assertEquals("UNBOUND", uDraft.path("topology").asText());
        ObjectNode uPub = ModelerCommandHandler.handleCommand(unboundProj,
                JSON.createObjectNode().put("operation", "publish").put("expectedDraftRevision", uDraft.path("draftRevision").asText()),
                dataDir);
        assertTrue(uPub.toString(), uPub.path("ok").asBoolean());
        assertTrue(Files.isRegularFile(unboundProj.resolve("ontology/model.ttl")));
        assertTrue(Files.isRegularFile(unboundProj.resolve("dyontop.json")));

        // Action regression guard: deleting a class referenced by Action definitions blocks validation & publish
        Path actProj = temp.newFolder("proj-actions").toPath().toRealPath();
        Files.writeString(actProj.resolve("model.ttl"),
                "@prefix ex: <https://example.org/a/> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "ex:Order a owl:Class .\nex:status a owl:DatatypeProperty .\n");
        Files.writeString(actProj.resolve("actions.ttl"),
                "@prefix a: <https://example.org/dy-ontop/action#> .\n"
                        + "@prefix ex: <https://example.org/a/> .\n"
                        + "ex:ApproveOrder a a:ActionType ; a:targetClass ex:Order ; a:apiName \"approveOrder\" .\n");
        Files.writeString(actProj.resolve("writes.yaml"),
                "schemaVersion: 1\nmappings: []\n");
        ObjectNode aCfg = JSON.createObjectNode().put("schemaVersion", 1);
        aCfg.putObject("files").put("ontology", "model.ttl").put("definitions", "actions.ttl").put("writes", "writes.yaml");
        StudioProjectOntology.command(actProj, JSON.createObjectNode().put("operation", "save").put("revision", "").set("config", aCfg));
        ObjectNode rmOrder = JSON.createObjectNode().put("operation", "apply-ops");
        rmOrder.putArray("ops").addObject().put("op", "REMOVE_CLASS").put("iri", "https://example.org/a/Order");
        ModelerCommandHandler.handleCommand(actProj, rmOrder, dataDir);
        ObjectNode aVal = ModelerCommandHandler.handleCommand(actProj, JSON.createObjectNode().put("operation", "validate"), dataDir);
        assertFalse(aVal.path("valid").asBoolean(true));
        assertTrue("Expected ACTION_VOCABULARY_BROKEN: " + aVal, aVal.toString().contains("ACTION_VOCABULARY_BROKEN"));

        // Verify MCP propose stages draft without publishing
        Path mcpProj = temp.newFolder("proj-mcp").toPath().toRealPath();
        ObjectNode prop = JSON.createObjectNode();
        ArrayNode pOps = prop.putArray("ops");
        pOps.addObject().put("op", "UPSERT_CLASS").put("iri", "https://example.org/c/Sensor").put("nodeKind", "ENTITY_CLASS").put("label", "Sensor");
        ObjectNode mcpRes = ModelerCommandHandler.mcpPropose(mcpProj, prop, "sensor-draft", dataDir);
        assertTrue(mcpRes.path("ok").asBoolean());
        assertTrue(mcpRes.path("hasDraft").asBoolean());
        assertFalse("MCP propose must never publish to dyontop.json", Files.exists(mcpProj.resolve("dyontop.json")));
    }
}

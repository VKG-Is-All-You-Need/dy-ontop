package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import it.unibz.inf.ontop.studio.source.DataSourceRegistry;
import it.unibz.inf.ontop.studio.source.SourceManifestStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioDataSourcesTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void profilesCsvAndJsonlViaDuckDbSummarize() throws Exception {
        Path root = temp.newFolder("project-duckdb").toPath().toRealPath();
        Files.writeString(root.resolve("pump_telemetry.csv"),
                "pump_id,reading_psi,status\n"
                        + "P-17,120.5,OK\n"
                        + "P-17,118.0,OK\n"
                        + "P-18,,WARN\n"
                        + "P-19,125.0,OK\n");
        Files.writeString(root.resolve("events.jsonl"),
                "{\"id\":\"e1\",\"severity\":\"high\"}\n"
                        + "{\"id\":\"e2\",\"severity\":\"low\"}\n");

        DataSourceRegistry registry = DataSourceRegistry.createDefault(temp.newFolder("app-data").toPath());
        var listed = registry.handleCommand(root, JSON.createObjectNode().put("operation", "list"));
        assertTrue(listed.path("ok").asBoolean());
        assertEquals(2, listed.path("counts").path("structured-file").asInt());

        String csvId = "";
        for (JsonNode src : listed.path("sources")) {
            if ("pump_telemetry.csv".equals(src.path("config").path("path").asText())) {
                csvId = src.path("id").asText();
            }
        }
        assertFalse(csvId.isEmpty());

        var probe = registry.handleCommand(root, JSON.createObjectNode().put("operation", "probe").put("sourceId", csvId));
        assertTrue(probe.path("ok").asBoolean());
        assertTrue(probe.path("pushdownCapable").asBoolean());
        assertEquals(4, probe.path("metrics").path("rowCount").asInt());
        assertEquals(3, probe.path("metrics").path("columnCount").asInt());

        var catalog = registry.handleCommand(root, JSON.createObjectNode().put("operation", "catalog").put("sourceId", csvId));
        assertTrue(catalog.path("ok").asBoolean());
        assertEquals(3, catalog.path("items").size());
        JsonNode readingCol = null;
        for (JsonNode item : catalog.path("items")) {
            if ("reading_psi".equals(item.path("columnName").asText())) readingCol = item;
        }
        assertNotNull(readingCol);
        assertEquals(4, readingCol.path("count").asInt());
        assertEquals(25.0, readingCol.path("nullPercentage").asDouble(), 0.5);
        assertEquals(3, readingCol.path("approxUnique").asInt());

        var sample = registry.handleCommand(root, JSON.createObjectNode().put("operation", "sample")
                .put("sourceId", csvId).put("limit", 2));
        assertTrue(sample.path("ok").asBoolean());
        assertEquals(4, sample.path("totalRows").asInt());
        assertTrue(sample.path("truncated").asBoolean());
        assertEquals(2, sample.path("rows").size());
        assertEquals(3, sample.path("quality").size());
    }

    @Test
    public void inspectsLocalTurtleAndBundledPdfAndDocx() throws Exception {
        Path root = temp.newFolder("project-docs").toPath().toRealPath();
        for (String name : new String[]{"equipment.facts.ttl", "Site installation.pdf", "Service handover.docx"}) {
            try (var in = StudioDataSourcesTest.class.getResourceAsStream("/dyontop/studio/maintenance/" + name)) {
                assertNotNull("Missing bundled sample resource: " + name, in);
                Files.copy(in, root.resolve(name));
            }
        }
        Files.writeString(root.resolve("notes.md"), "# Inspection\nCheck pressure gauge.\n\nRecord serial.\n");

        DataSourceRegistry registry = DataSourceRegistry.createDefault(temp.newFolder("app-data-2").toPath());
        var listed = registry.handleCommand(root, JSON.createObjectNode().put("operation", "list"));
        assertEquals(1, listed.path("counts").path("kg-source").asInt());
        assertEquals(3, listed.path("counts").path("unstructured-doc").asInt());

        String ttlId = findIdByPath(listed, "equipment.facts.ttl");
        String pdfId = findIdByPath(listed, "Site installation.pdf");
        String docxId = findIdByPath(listed, "Service handover.docx");

        var ttlCatalog = registry.handleCommand(root, JSON.createObjectNode().put("operation", "catalog").put("sourceId", ttlId));
        assertTrue(ttlCatalog.path("ok").asBoolean());
        assertTrue(ttlCatalog.path("metrics").path("tripleCount").asInt() >= 4);

        var pdfCatalog = registry.handleCommand(root, JSON.createObjectNode().put("operation", "catalog").put("sourceId", pdfId));
        assertTrue(pdfCatalog.path("ok").asBoolean());
        assertTrue(pdfCatalog.path("metrics").path("sha256").asText().matches("[0-9a-f]{64}"));
        assertEquals("Page 1", pdfCatalog.path("items").get(0).path("location").asText());

        var docxCatalog = registry.handleCommand(root, JSON.createObjectNode().put("operation", "catalog").put("sourceId", docxId));
        assertTrue(docxCatalog.path("ok").asBoolean());
        assertTrue(docxCatalog.toString().contains("Table 1, row 2"));
    }

    @Test
    public void probesLocalDuckDbRelationalTableWithPrimaryKey() throws Exception {
        Path root = temp.newFolder("project-vkg").toPath().toRealPath();
        Path dbFile = root.resolve("orders.duckdb");
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE equipment (id VARCHAR PRIMARY KEY, label VARCHAR)");
            st.execute("INSERT INTO equipment VALUES ('p17', 'Pump P-17'), ('c3', 'Cooling Unit C-3')");
        }
        DataSourceRegistry registry = DataSourceRegistry.createDefault(temp.newFolder("app-data-3").toPath());
        var listed = registry.handleCommand(root, JSON.createObjectNode().put("operation", "list"));
        String dbId = findIdByPath(listed, "orders.duckdb");
        assertFalse(dbId.isEmpty());

        var catalog = registry.handleCommand(root, JSON.createObjectNode().put("operation", "catalog").put("sourceId", dbId));
        assertTrue(catalog.path("ok").asBoolean());
        assertEquals(1, catalog.path("items").size());
        assertEquals("id", catalog.path("items").get(0).path("primaryKey").get(0).asText());

        var sample = registry.handleCommand(root, JSON.createObjectNode().put("operation", "sample")
                .put("sourceId", dbId).put("table", "equipment").put("limit", 5));
        assertTrue(sample.path("ok").asBoolean());
        assertEquals(2, sample.path("rows").size());
    }

    @Test
    public void rejectsPlaintextSecretsAndSymlinkEscapesAndGuardsRevisions() throws Exception {
        Path root = temp.newFolder("project-sec").toPath().toRealPath();
        Path outside = temp.newFolder("outside-sec").toPath().toRealPath();
        Files.writeString(outside.resolve("secret.csv"), "a,b\n1,2\n");
        Files.createSymbolicLink(root.resolve("escape.csv"), outside.resolve("secret.csv"));

        DataSourceRegistry registry = DataSourceRegistry.createDefault(temp.newFolder("app-data-4").toPath());

        var badSecret = JSON.createObjectNode().put("operation", "save").put("revision", "");
        var badManifest = badSecret.putObject("manifest").put("schemaVersion", 1);
        var badSrc = badManifest.putArray("sources").addObject()
                .put("id", "bad-pg").put("label", "Bad PG").put("category", "vkg-jdbc").put("adapter", "jdbc");
        badSrc.putObject("config").put("jdbcUrl", "jdbc:postgresql://localhost:5432/db").put("password", "hunter2");
        assertThrows(IllegalArgumentException.class, () -> registry.handleCommand(root, badSecret));

        var badUrl = JSON.createObjectNode().put("operation", "save").put("revision", "");
        var badUrlManifest = badUrl.putObject("manifest").put("schemaVersion", 1);
        badUrlManifest.putArray("sources").addObject()
                .put("id", "bad-url").put("label", "Bad URL").put("category", "vkg-jdbc").put("adapter", "jdbc")
                .putObject("config").put("jdbcUrl", "jdbc:postgresql://user:pass@localhost:5432/db");
        assertThrows(IllegalArgumentException.class, () -> registry.handleCommand(root, badUrl));

        var badLink = JSON.createObjectNode().put("operation", "save").put("revision", "");
        var badLinkManifest = badLink.putObject("manifest").put("schemaVersion", 1);
        badLinkManifest.putArray("sources").addObject()
                .put("id", "bad-link").put("label", "Escape").put("category", "structured-file").put("adapter", "duckdb-file")
                .putObject("config").put("path", "escape.csv").put("format", "csv");
        assertThrows(IllegalArgumentException.class, () -> registry.handleCommand(root, badLink));

        Files.writeString(root.resolve("ok.csv"), "id,name\n1,Pump\n");
        var good = JSON.createObjectNode().put("operation", "save").put("revision", "");
        var goodManifest = good.putObject("manifest").put("schemaVersion", 1);
        var srcObj = goodManifest.putArray("sources").addObject()
                .put("id", "ok-csv").put("label", "OK CSV").put("category", "structured-file").put("adapter", "duckdb-file");
        srcObj.putObject("config").put("path", "ok.csv").put("format", "csv");
        srcObj.putObject("secretRef").put("kind", "session").put("alias", "ok-alias");
        var saved = registry.handleCommand(root, good);
        assertTrue(saved.path("ok").asBoolean());
        assertTrue(Files.exists(root.resolve(SourceManifestStore.MANIFEST)));
        assertFalse(Files.exists(root.resolve(StudioProjectOntology.MANIFEST)));
        // Stale revision must fail.
        assertThrows(java.io.IOException.class, () -> registry.handleCommand(root, good));
    }

    @Test
    public void loadsOntopLensesJsonThroughStudioQueryAndProjectOntology() throws Exception {
        Path root = temp.newFolder("project-lenses").toPath().toRealPath();
        Path dbFile = root.resolve("sensors.duckdb");
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE raw_pumps (id VARCHAR PRIMARY KEY, title VARCHAR, active BOOLEAN)");
            st.execute("INSERT INTO raw_pumps VALUES ('p17', 'Pump P-17', true), ('p18', 'Pump P-18', false)");
        }
        Files.writeString(root.resolve("model.ttl"),
                "@prefix ex: <https://example.org/lens/> .\n"
                        + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                        + "ex:ActivePump a owl:Class .\n");
        Files.writeString(root.resolve("lenses.json"),
                "{\n"
                        + "  \"relations\": [\n"
                        + "    {\n"
                        + "      \"name\": [\"active_pumps\"],\n"
                        + "      \"baseRelation\": [\"raw_pumps\"],\n"
                        + "      \"columns\": { \"added\": [], \"hidden\": [] },\n"
                        + "      \"filterExpression\": \"active = true\",\n"
                        + "      \"type\": \"BasicLens\"\n"
                        + "    }\n"
                        + "  ]\n"
                        + "}\n");
        Files.writeString(root.resolve("read.obda"),
                "[PrefixDeclaration]\n"
                        + "ex: https://example.org/lens/\n"
                        + "rdfs: http://www.w3.org/2000/01/rdf-schema#\n\n"
                        + "[MappingDeclaration] @collection [[\n"
                        + "mappingId active-pumps\n"
                        + "target ex:pump/{id} a ex:ActivePump ; rdfs:label {title} .\n"
                        + "source SELECT id, title FROM active_pumps\n"
                        + "]]\n");
        Files.writeString(root.resolve("db.properties"),
                "jdbc.url=jdbc:duckdb:sensors.duckdb\njdbc.driver=org.duckdb.DuckDBDriver\n");

        var cfg = JSON.createObjectNode().put("schemaVersion", 1);
        cfg.putObject("files")
                .put("ontology", "model.ttl")
                .put("lenses", "lenses.json")
                .put("mapping", "read.obda")
                .put("jdbc", "db.properties");
        StudioProjectOntology.command(root, JSON.createObjectNode().put("operation", "save").put("revision", "").set("config", cfg));
        var draft = StudioProjectOntology.open(root).draft();
        assertTrue(draft.path("documents").has("lenses"));

        try (var query = new StudioQuery(new StudioDrivers(temp.newFolder("drivers").toPath()))) {
            var q = draft.deepCopy().put("mode", "query");
            q.withObjectProperty("documents").put("query",
                    "SELECT ?s ?label WHERE { ?s a <https://example.org/lens/ActivePump> ; <http://www.w3.org/2000/01/rdf-schema#label> ?label }");
            var res = query.run(q, new StudioRun(e -> {}), null);
            assertTrue(res.toString(), res.path("ok").asBoolean());
            assertEquals(1, res.path("rows").size());
            assertEquals("Pump P-17", res.path("rows").get(0).get(1).path("value").asText());
        }
    }

    private static String findIdByPath(JsonNode listResult, String relPath) {
        for (JsonNode src : listResult.path("sources")) {
            if (relPath.equals(src.path("config").path("path").asText())) {
                return src.path("id").asText();
            }
        }
        return "";
    }
}

package it.unibz.inf.ontop.studio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioSourceFactsTest {
    @Rule public final TemporaryFolder folders = new TemporaryFolder();

    @Test public void importedFilesShareTheNativeGraphAndPreserveSourceEvidence() throws Exception {
        Path sources = folders.newFolder().toPath();
        Files.writeString(sources.resolve("设备.jsonl"),
                "{\"name\":\"空调 A\",\"online\":true,\"count\":42,\"room\":{\"name\":\"二楼机房\"}}\n");
        Files.writeString(sources.resolve("parts.csv"), "id,name\n001,\"Bolt, large\"\n");
        Files.writeString(sources.resolve("操作手册.md"), "# 换滤网\n先断电。\n\n记录检查结果。\n");
        Files.writeString(sources.resolve("service.ttl"),
                "@prefix ext: <urn:service:> . ext:desk a ext:Team ; <http://www.w3.org/2000/01/rdf-schema#label> \"设备服务台\"@zh .");
        Files.writeString(sources.resolve("catalog.jsonld"),
                "{\"@context\":{\"name\":\"http://www.w3.org/2000/01/rdf-schema#label\"},"
                        + "\"@id\":\"urn:catalog:coordinator\",\"@type\":\"urn:catalog:Person\",\"name\":\"Coordinator\"}");
        Files.writeString(sources.resolve("inventory.nq"),
                "<urn:inv:pump> <urn:inv:site> <urn:inv:factory> <urn:inv:snapshot> .\n");
        Files.writeString(sources.resolve("README.txt"), "An explicitly excluded source");
        var choices = JSON.createObjectNode();
        choices.putArray("data").add("设备.jsonl").add("parts.csv").add("操作手册.md")
                .add("service.ttl").add("catalog.jsonld").add("inventory.nq");
        var plan = StudioWorkspaceImport.inspect(sources, choices);
        assertTrue(plan.preview().path("ready").asBoolean());
        assertEquals("local-facts", plan.preview().path("mode").asText());
        assertEquals(6, plan.preview().path("selected").path("data").size());
        var draft = plan.draft();
        assertTrue(draft.path("business").path("readOnly").asBoolean());
        var reopened = StudioWorkspace.readArchive(StudioWorkspaceTools.cleanArchive(draft));
        String facts = reopened.path("documents").path("facts").asText();
        assertFalse(facts.contains("explicitly excluded"));
        assertFalse(facts.contains(sources.toString()));
        assertTrue(facts.contains("先断电"));
        assertTrue(facts.contains("Bolt, large"));
        try (var tools = new StudioWorkspaceTools(reopened, "", "", sources, null, null, folders.newFolder().toPath())) {
            var ask = JSON.createObjectNode().put("query",
                    "ASK { GRAPH <urn:inv:snapshot> { <urn:inv:pump> <urn:inv:site> <urn:inv:factory> } "
                            + "<urn:service:desk> a <urn:service:Team> ; <http://www.w3.org/2000/01/rdf-schema#label> \"设备服务台\"@zh . "
                            + "<urn:catalog:coordinator> a <urn:catalog:Person> . "
                            + "?asset <http://www.w3.org/2000/01/rdf-schema#label> \"空调 A\" ; ?relationship ?room . "
                            + "?room <http://www.w3.org/2000/01/rdf-schema#label> \"二楼机房\" . }");
            assertTrue(tools.run(StudioWorkspaceTools.Tool.QUERY, ask).path("value").asBoolean());
            var graph = tools.run(StudioWorkspaceTools.Tool.GRAPH, JSON.createObjectNode());
            assertTrue(graph.path("edges").size() > 0);
            assertTrue(tools.run(StudioWorkspaceTools.Tool.SCHEMA, JSON.createObjectNode())
                    .toString().contains("urn:service:Team"));
        }
    }

    @Test public void appliesExplicitFilesWithoutOpeningRemoteJsonLdContexts() throws Exception {
        var folder = folders.newFolder().toPath();
        Files.writeString(folder.resolve("invalid.jsonl"), "{\"same\":1,\"same\":2}\n");
        Files.writeString(folder.resolve("remote.jsonld"),
                "{\"@context\":\"http://127.0.0.1:9/context\",\"@id\":\"urn:outside:record\"}");
        Files.writeString(folder.resolve("notes.txt"), "设备送修前需要核对编号。");
        var picked = JSON.createObjectNode();
        picked.putArray("data").add("notes.txt");
        var good = StudioWorkspaceImport.inspect(folder, picked).draft();
        assertTrue(good.path("documents").path("facts").asText().contains("核对编号"));
        var history = StudioAgentHistory.create(folders.newFolder().toPath().resolve("设备台账"), "设备台账", good);
        Files.writeString(folder.resolve("notes.txt"), "设备送修前需要核对编号和仓库。");
        history.recordChange(StudioWorkspaceImport.inspect(folder, picked).draft(), "imported");
        assertEquals("changed", history.version("latest").path("changes").path("facts").asText());
        picked.putArray("data").add("invalid.jsonl");
        assertThrows(IllegalArgumentException.class, () -> StudioWorkspaceImport.inspect(folder, picked).draft());
        picked.putArray("data").add("remote.jsonld");
        assertThrows(IllegalArgumentException.class, () -> StudioWorkspaceImport.inspect(folder, picked).draft());
    }

    @Test public void keepsTheTurtleOntologyRoleForExistingMappedWorkspaces() throws Exception {
        var folder = folders.newFolder().toPath();
        Files.writeString(folder.resolve("labels.ttl"),
                "<urn:equipment:Asset> <http://www.w3.org/2000/01/rdf-schema#label> \"Equipment\" .");
        Files.writeString(folder.resolve("reading.obda"),
                "[PrefixDeclaration]\nex: urn:equipment:\n\n[MappingDeclaration] @collection [[\n"
                        + "mappingId current\ntarget ex:asset a ex:Asset .\nsource SELECT 1 AS id\n]]\n");
        Files.writeString(folder.resolve("test.properties"), "jdbc.url=jdbc:duckdb:\njdbc.driver=org.duckdb.DuckDBDriver\n");
        var ordinary = StudioWorkspaceImport.inspect(folder, JSON.createObjectNode()).preview().path("selected");
        assertEquals("labels.ttl", ordinary.path("ontology").asText());
        assertFalse(ordinary.has("data"));
        var explicit = JSON.createObjectNode();
        explicit.putArray("data").add("labels.ttl");
        var hybrid = StudioWorkspaceImport.inspect(folder, explicit).draft();
        try (var query = new StudioQuery(new StudioDrivers(folders.newFolder().toPath()))) {
            var input = hybrid.deepCopy().put("mode", "query");
            input.withObjectProperty("documents").put("query", "ASK { <urn:equipment:asset> a <urn:equipment:Asset> . "
                    + "<urn:equipment:Asset> <http://www.w3.org/2000/01/rdf-schema#label> \"Equipment\" . }");
            assertTrue(query.run(input, new StudioRun(event -> {}), null).path("value").asBoolean());
        }
    }
}

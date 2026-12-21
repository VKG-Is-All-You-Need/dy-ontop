package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.query.resultio.QueryResultIO;
import org.eclipse.rdf4j.query.resultio.TupleQueryResultFormat;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class StudioKnowledgeImportTest {
    private static final String EX = "PREFIX ex: <https://example.org/maintenance/> ";
    @Rule public final TemporaryFolder folders = new TemporaryFolder();
    private final StudioRun trace = new StudioRun(event -> {});

    @Test public void importsRealPdfAndWordAndAppliesOnlyReviewedFacts() throws Exception {
        var profile = StudioKnowledgeExample.prepare(trace);
        var source = profile.accept(Set.of());
        assertFalse(ask(source, EX + "ASK { ex:pump-p17 ex:installedAt ex:riverside }"));
        assertTrue(profile.evidence.stream().anyMatch(section -> section.location.equals("Page 1")
                && section.text.contains("Cooling Unit C-3")));
        assertTrue(profile.evidence.stream().anyMatch(section -> section.location.equals("Table 1, row 2")
                && section.text.contains("Monthly maintenance")));
        assertEquals(7, profile.choices.size());
        var selected = ids(profile);
        selected.remove(profile.choices.stream().filter(choice -> choice.item.equals("Atlas Services")).findFirst().orElseThrow().id);
        var approved = StudioWorkspace.readArchive(StudioWorkspaceTools.cleanArchive(profile.accept(selected)));
        assertTrue(ask(approved, EX + "ASK { ex:pump-p17 ex:installedAt ex:riverside ; "
                + "<http://purl.org/dc/terms/source> ?source . ?source "
                + "<https://example.org/dy-ontop/source/model/evidenceLocation> 'Page 1' }"));
        assertFalse(ask(approved, EX + "ASK { ?provider ex:maintains ex:pump-p17 }"));
        var full = profile.accept(ids(profile));
        assertTrue(ask(full, EX + "ASK { ?provider a ex:Contractor ; ex:maintains ex:pump-p17 }"));
    }

    @Test public void importsBinaryFilesFromTheScopedFolder() throws Exception {
        var folder = folders.newFolder().toPath();
        for (String name : List.of("Site installation.pdf", "Service handover.docx")) {
            try (var bytes = StudioKnowledgeExample.class.getResourceAsStream("/dyontop/studio/maintenance/" + name)) {
                Files.copy(bytes, folder.resolve(name));
            }
        }
        var plan = StudioWorkspaceImport.inspect(folder, JSON.createObjectNode());
        assertEquals(2, plan.preview().path("selected").path("data").size());
        var base = StudioKnowledgeExample.prepare(trace).accept(Set.of());
        var merged = plan.draft(base);
        assertEquals(base.path("documents").path("ontology"), merged.path("documents").path("ontology"));
        assertEquals(base.path("documents").path("mapping"), merged.path("documents").path("mapping"));
        assertTrue(merged.path("documents").path("facts").asText().contains("Monthly maintenance"));
        Files.writeString(folder.resolve("broken.pdf"), "not a PDF");
        var error = assertThrows(IOException.class, () -> StudioWorkspaceImport.inspect(folder, JSON.createObjectNode()).draft());
        assertTrue(error.getMessage().contains("broken.pdf"));
    }

    @Test public void importsNamedGraphFromARealSparqlQueryAndReviewsAlignment() throws Exception {
        var factory = SimpleValueFactory.getInstance();
        var repository = new SailRepository(new MemoryStore());
        repository.init();
        try (var connection = repository.getConnection()) {
            var graph = factory.createIRI("urn:partner:inventory");
            var pump = factory.createIRI("urn:partner:pump");
            var type = factory.createIRI("urn:partner:Equipment");
            connection.add(pump, RDF.TYPE, type, graph);
            connection.add(pump, RDFS.LABEL, factory.createLiteral("备用泵", "zh"), graph);
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sparql", request -> {
            try {
                var body = URLDecoder.decode(new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8);
                if (!request.getRequestMethod().equals("POST") || !body.startsWith("query=")) {
                    request.sendResponseHeaders(400, -1);
                    return;
                }
                try (var output = new ByteArrayOutputStream(); var connection = repository.getConnection()) {
                    var query = connection.prepareTupleQuery(body.substring("query=".length()));
                    query.evaluate(QueryResultIO.createTupleWriter(TupleQueryResultFormat.JSON, output));
                    byte[] bytes = output.toByteArray();
                    request.getResponseHeaders().set("Content-Type", "application/sparql-results+json");
                    request.sendResponseHeaders(200, bytes.length);
                    request.getResponseBody().write(bytes);
                }
            } finally {
                request.close();
            }
        });
        server.start();
        try {
            var source = StudioGraphSource.fetch(StudioGraphSource.Kind.SPARQL,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/sparql", "", "", "");
            var review = StudioKnowledgeReview.graph(StudioKnowledgeExample.prepare(trace).accept(Set.of()), source);
            var raw = review.accept(Set.of());
            assertTrue(source.facts.toString(), source.facts.contains(factory.createIRI("urn:partner:pump"), RDFS.LABEL,
                    factory.createLiteral("备用泵", "zh"), factory.createIRI("urn:partner:inventory")));
            assertTrue(StudioSourceFacts.snapshot(raw).toString(), StudioSourceFacts.snapshot(raw).contains(
                    factory.createIRI("urn:partner:pump"), RDFS.LABEL, factory.createLiteral("备用泵", "zh"),
                    factory.createIRI("urn:partner:inventory")));
            assertTrue(ask(raw, "ASK { GRAPH <urn:partner:inventory> { <urn:partner:pump> a <urn:partner:Equipment> } }"));
            assertFalse(ask(raw, EX + "ASK { <urn:partner:pump> a ex:Equipment }"));
            assertTrue(ask(review.accept(ids(review)), EX + "ASK { <urn:partner:pump> a ex:Equipment }"));
        } finally {
            server.stop(0);
            repository.shutDown();
        }
    }

    @Test public void readsAnActualNeo4jQueryApiAndAlignsItsNodesAndRelationships() throws Exception {
        String server = System.getenv("DYONTOP_TEST_NEO4J");
        assumeTrue("An isolated Neo4j service is provisioned by the Studio CI workflow", server != null);
        String password = System.getenv("DYONTOP_TEST_NEO4J_PASSWORD");
        var seed = JSON.createObjectNode().put("statement",
                "CREATE (:Equipment {name:'Feed pump'})-[:IS_INSTALLED_AT]->(:Facility {name:'Boiler house'})");
        var request = HttpRequest.newBuilder(URI.create(server + "/db/neo4j/query/v2"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(("neo4j:" + password).getBytes(StandardCharsets.UTF_8)))
                .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(seed.toString())).build();
        var result = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(result.body(), 202, result.statusCode());
        assertTrue(JSON.readTree(result.body()).path("errors").isEmpty());
        var source = StudioGraphSource.fetch(StudioGraphSource.Kind.NEO4J, server, "neo4j", "neo4j", password);
        var review = StudioKnowledgeReview.graph(StudioKnowledgeExample.prepare(trace).accept(Set.of()), source);
        assertTrue(ask(review.accept(ids(review)), EX + "ASK { ?pump a ex:Equipment ; ex:installedAt ?site . "
                + "?pump <http://www.w3.org/2000/01/rdf-schema#label> 'Feed pump' . ?site a ex:Facility }"));
    }

    private boolean ask(ObjectNode draft, String sparql) throws Exception {
        try (var tools = new StudioWorkspaceTools(draft, "", "", folders.getRoot().toPath(), null, null,
                folders.newFolder().toPath())) {
            return tools.run(StudioWorkspaceTools.Tool.QUERY, JSON.createObjectNode().put("query", sparql)).path("value").asBoolean();
        }
    }

    private static Set<String> ids(StudioKnowledgeReview.Plan plan) {
        return plan.choices.stream().map(choice -> choice.id).collect(Collectors.toSet());
    }
}

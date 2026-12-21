package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.hash.Hashing;
import org.eclipse.rdf4j.model.BNode;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.DCTERMS;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.query.resultio.QueryResultIO;
import org.eclipse.rdf4j.query.resultio.TupleQueryResultFormat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Connects to an explicitly selected read source and stages a bounded RDF snapshot. */
final class StudioGraphSource {
    enum Kind { SPARQL, NEO4J }
    private static final int STATEMENTS = 500;
    private static final int NODES = 100;
    private static final int LINKS = 250;
    private static final int RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final SimpleValueFactory VALUES = SimpleValueFactory.getInstance();
    private static final String QUERY = "SELECT ?s ?p ?o ?g WHERE { { ?s ?p ?o } UNION { GRAPH ?g { ?s ?p ?o } } } LIMIT "
            + (STATEMENTS + 1);
    private static final String CYPHER = "MATCH (n) WITH n LIMIT $probe "
            + "WITH collect(n) AS observed WITH observed[0..$nodes] AS sample, size(observed) > $nodes AS more "
            + "RETURN [n IN sample | [elementId(n), labels(n), properties(n)]] AS nodes, "
            + "COLLECT { UNWIND sample AS n MATCH (n)-[r]->(m) WHERE m IN sample "
            + "RETURN [elementId(n), type(r), elementId(m)] AS relation LIMIT $links } AS links, more";

    static final class Snapshot {
        final String name;
        final String sourceIri;
        final Model facts;
        final boolean truncated;

        Snapshot(String name, String sourceIri, Model facts, boolean truncated) {
            this.name = name;
            this.sourceIri = sourceIri;
            this.facts = facts;
            this.truncated = truncated;
        }
    }

    static Snapshot fetch(Kind kind, String address, String database, String username, String secret) throws Exception {
        var endpoint = endpoint(address, !secret.isEmpty());
        String auth = authorization(username, secret);
        if (kind == Kind.SPARQL) return sparql(endpoint, auth);
        if (!database.matches("[a-zA-Z0-9][a-zA-Z0-9.-]{0,62}") || endpoint.getRawQuery() != null) {
            throw new IllegalArgumentException("Enter a Neo4j HTTP server URL and a database name, such as neo4j.");
        }
        String connection = endpoint.toString().replaceFirst("/+$", "") + "/db/" + database + "/query/v2";
        var body = JSON.createObjectNode().put("statement", CYPHER).put("accessMode", "Read");
        body.putObject("parameters").put("probe", NODES + 1).put("nodes", NODES).put("links", LINKS + 1);
        byte[] response = post(URI.create(connection), "application/json", "application/json", body.toString(), auth);
        return neo4j(database, sourceId(connection), JSON.readTree(response));
    }

    private static Snapshot sparql(URI endpoint, String auth) throws Exception {
        byte[] response = post(endpoint, "application/x-www-form-urlencoded", "application/sparql-results+json",
                "query=" + StudioSourceFacts.encoded(QUERY), auth);
        var model = new LinkedHashModel();
        String blankScope = Hashing.sha256().hashBytes(response).toString();
        boolean truncated = false;
        int rows = 0;
        try (var results = QueryResultIO.parseTuple(new ByteArrayInputStream(response), TupleQueryResultFormat.JSON, null)) {
            while (results.hasNext()) {
                if (++rows > STATEMENTS) { truncated = true; break; }
                var row = results.next();
                var subject = blankNode(row.getValue("s"), blankScope);
                var property = row.getValue("p");
                var object = blankNode(row.getValue("o"), blankScope);
                var graph = blankNode(row.getValue("g"), blankScope);
                if (!(subject instanceof Resource) || !(property instanceof IRI) || object == null
                        || graph != null && !(graph instanceof Resource)) {
                    throw new IOException("The endpoint returned an invalid RDF statement.");
                }
                model.add((Resource) subject, (IRI) property, object, (Resource) graph);
            }
        }
        return new Snapshot("SPARQL", sourceId(endpoint.toString()), model, truncated);
    }

    private static Value blankNode(Value value, String scope) {
        return value instanceof BNode ? VALUES.createBNode("remote-" + scope + "-" + ((BNode) value).getID()) : value;
    }

    private static Snapshot neo4j(String database, String source, JsonNode response) throws IOException {
        var table = response.path("data").path("values");
        var row = table.path(0);
        var nodes = row.path(0);
        var links = row.path(1);
        if (!response.path("errors").isEmpty() || !nodes.isArray() || !links.isArray()
                || nodes.size() > NODES || links.size() > LINKS + 1) {
            throw new IOException("Neo4j rejected the read query. Check the database, account access and Query API support.");
        }
        String namespace = source + "/neo4j/";
        String sample = Hashing.sha256().hashString(row.toString(), StandardCharsets.UTF_8).toString();
        var ids = new LinkedHashMap<String, IRI>();
        var model = new LinkedHashModel();
        for (var node : nodes) {
            String id = node.path(0).asText();
            if (id.isBlank() || !node.path(1).isArray() || !node.path(2).isObject()) {
                throw new IOException("Neo4j returned an invalid node.");
            }
            var subject = VALUES.createIRI(namespace + "snapshot/" + sample + "/" + StudioSourceFacts.encoded(id));
            ids.put(id, subject);
            var types = node.path(1);
            if (types.isEmpty()) model.add(subject, RDF.TYPE, VALUES.createIRI(namespace + "type/Node"));
            for (var type : types) {
                var label = type.asText();
                var iri = VALUES.createIRI(namespace + "type/" + StudioSourceFacts.encoded(label));
                model.add(subject, RDF.TYPE, iri);
                model.add(iri, RDFS.LABEL, VALUES.createLiteral(label));
            }
            model.add(subject, DCTERMS.IDENTIFIER, VALUES.createLiteral(id));
            var values = node.path(2);
            model.add(subject, RDFS.LABEL, VALUES.createLiteral(values.path("name").asText(values.path("title").asText(id))));
            values.fields().forEachRemaining(property -> {
                var predicate = VALUES.createIRI(namespace + "property/" + StudioSourceFacts.encoded(property.getKey()));
                var value = property.getValue();
                if (value.isArray()) value.forEach(item -> literal(model, subject, predicate, item));
                else literal(model, subject, predicate, value);
                if (model.size() > 5000) throw new IllegalArgumentException("The graph has too many properties for one workspace snapshot.");
            });
        }
        for (int i = 0; i < Math.min(links.size(), LINKS); i++) {
            var link = links.path(i);
            var from = ids.get(link.path(0).asText());
            var to = ids.get(link.path(2).asText());
            String label = link.path(1).asText();
            if (from == null || to == null || label.isBlank()) throw new IOException("Neo4j returned an invalid relationship.");
            var predicate = VALUES.createIRI(namespace + "relation/" + StudioSourceFacts.encoded(label));
            model.add(from, predicate, to);
            model.add(predicate, RDFS.LABEL, VALUES.createLiteral(label));
        }
        return new Snapshot("Neo4j · " + database, source, model, row.path(2).asBoolean() || links.size() > LINKS);
    }

    private static void literal(Model model, IRI subject, IRI predicate, JsonNode value) {
        if (value.isNull()) return;
        Value literal = value.isBoolean() ? VALUES.createLiteral(value.booleanValue())
                : value.isIntegralNumber() ? VALUES.createLiteral(value.bigIntegerValue())
                : value.isFloatingPointNumber() ? VALUES.createLiteral(value.decimalValue())
                : VALUES.createLiteral(value.isTextual() ? value.asText() : value.toString());
        model.add(subject, predicate, literal);
    }

    private static URI endpoint(String address, boolean credentials) {
        URI uri = URI.create(address.strip());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri.getHost() == null || !Set.of("http", "https").contains(scheme)
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Enter an HTTP or HTTPS graph URL and supply credentials separately.");
        }
        if (credentials && !scheme.equals("https")
                && !Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Use HTTPS for graph credentials when connecting outside this computer.");
        }
        return uri;
    }

    private static String authorization(String username, String secret) {
        if (secret.isEmpty() && username.isBlank()) return "";
        if (secret.isEmpty() || secret.codePoints().anyMatch(Character::isISOControl)
                || username.indexOf(':') >= 0 || username.codePoints().anyMatch(Character::isISOControl)
                || username.isBlank() && secret.codePoints().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Enter a username and password, or a bearer token without a username.");
        }
        return username.isBlank() ? "Bearer " + secret : "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] post(URI uri, String contentType, String accept, String text, String auth) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).header("Accept", accept)
                .header("Content-Type", contentType + "; charset=UTF-8").POST(HttpRequest.BodyPublishers.ofString(text));
        if (!auth.isEmpty()) request.header("Authorization", auth);
        var pending = HTTP.sendAsync(request.build(), info -> new BoundedBody());
        try {
            var response = pending.get(20, TimeUnit.SECONDS);
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new IOException("The graph service returned HTTP " + status + ". Check its address and credentials.");
            }
            return response.body();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ResponseTooLarge) {
                throw new IOException("The graph response exceeds 2 MiB. Select a smaller source dataset.", e);
            }
            throw new IOException("The graph service could not be reached. Check its address and connection.", e);
        } catch (TimeoutException e) {
            throw new IOException("The graph preview exceeded 20 seconds.", e);
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }

    private static final class ResponseTooLarge extends IOException {}

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> response = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override public CompletableFuture<byte[]> getBody() { return response; }
        @Override public void onSubscribe(Flow.Subscription accepted) {
            subscription = accepted;
            subscription.request(1);
        }
        @Override public void onNext(List<ByteBuffer> chunks) {
            for (var chunk : chunks) {
                if (chunk.remaining() > RESPONSE_BYTES - bytes.size()) {
                    subscription.cancel();
                    response.completeExceptionally(new ResponseTooLarge());
                    return;
                }
                byte[] buffer = new byte[chunk.remaining()];
                chunk.get(buffer);
                bytes.writeBytes(buffer);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable failure) { response.completeExceptionally(failure); }
        @Override public void onComplete() { response.complete(bytes.toByteArray()); }
    }

    private static String sourceId(String url) {
        return StudioSourceFacts.NS + "remote/" + Hashing.sha256().hashString(url, StandardCharsets.UTF_8);
    }
}

package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.RDFParser;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.rio.helpers.AbstractRDFHandler;
import org.eclipse.rdf4j.rio.helpers.JSONLDSettings;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Connector for local RDF files, workspace fact snapshots, SPARQL endpoints, and Neo4j Query API. */
public final class ExternalKgConnector implements DataSourceConnector {
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_STATEMENTS = 50_000;

    @Override public String adapterId() { return "rdf-file"; }
    @Override public SourceKind kind() { return SourceKind.EXTERNAL_KG; }

    @Override
    public boolean supportsAdapter(String adapter) {
        return "rdf-file".equals(adapter) || "sparql-http".equals(adapter) || "neo4j-http".equals(adapter);
    }

    @Override
    public void validateConfig(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        if ("rdf-file".equals(descriptor.adapter())) {
            String kind = descriptor.config().path("kind").asText("file");
            if ("workspace-facts".equals(kind)) return;
            String relPath = descriptor.config().path("path").asText("");
            if (relPath.isBlank()) {
                throw new IllegalArgumentException("Provide a project-relative RDF file path.");
            }
            StudioSourceSupport.projectLocalFile(projectRoot, relPath);
        } else {
            String url = descriptor.config().path("endpointUrl").asText("");
            if (url.isBlank() || !(url.startsWith("http://") || url.startsWith("https://"))) {
                throw new IllegalArgumentException("Provide an HTTP or HTTPS graph endpoint URL.");
            }
        }
    }

    @Override
    public SourceHealth probe(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        long start = System.currentTimeMillis();
        if ("rdf-file".equals(descriptor.adapter())) {
            ObjectNode parsed = parseLocal(projectRoot, descriptor, 5);
            long triples = parsed.path("tripleCount").asLong();
            ObjectNode metrics = mapper.createObjectNode()
                    .put("tripleCount", triples)
                    .put("classCount", parsed.path("totalClasses").asInt())
                    .put("predicateCount", parsed.path("totalPredicates").asInt())
                    .put("namespaceCount", parsed.path("namespaces").size());
            return new SourceHealth(true, "ready", System.currentTimeMillis() - start,
                    "Parsed " + triples + " RDF statements.", false, metrics);
        }
        ObjectNode remote = fetchRemote(descriptor, credentials, 5);
        ObjectNode metrics = mapper.createObjectNode()
                .put("tripleCount", remote.path("tripleCount").asLong())
                .put("truncated", remote.path("truncated").asBoolean());
        return new SourceHealth(true, "ready", System.currentTimeMillis() - start,
                "Fetched bounded snapshot (" + remote.path("tripleCount").asLong() + " statements).", false, metrics);
    }

    @Override
    public SourceCatalog catalog(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        ObjectNode parsed = "rdf-file".equals(descriptor.adapter())
                ? parseLocal(projectRoot, descriptor, 25)
                : fetchRemote(descriptor, credentials, 25);
        ArrayNode items = mapper.createArrayNode();
        if (parsed.has("namespaces")) {
            for (var ns : parsed.path("namespaces")) {
                items.addObject().put("entryType", "namespace")
                        .put("prefix", ns.path("prefix").asText())
                        .put("iri", ns.path("iri").asText());
            }
        }
        for (var cls : parsed.path("classes")) {
            items.addObject().put("entryType", "class")
                    .put("iri", cls.path("iri").asText())
                    .put("count", cls.path("count").asInt());
        }
        for (var pred : parsed.path("predicates")) {
            items.addObject().put("entryType", "predicate")
                    .put("iri", pred.path("iri").asText())
                    .put("count", pred.path("count").asInt());
        }
        ObjectNode metrics = mapper.createObjectNode()
                .put("tripleCount", parsed.path("tripleCount").asLong())
                .put("truncated", parsed.path("truncated").asBoolean())
                .put("classCount", parsed.path("classes").size())
                .put("predicateCount", parsed.path("predicates").size());
        return new SourceCatalog(true, descriptor.id(), kind(), descriptor.adapter(), false,
                parsed.path("tripleCount").asLong() + " statements, "
                        + parsed.path("classes").size() + " classes, "
                        + parsed.path("predicates").size() + " predicates.", items, metrics);
    }

    @Override
    public SourceSample sample(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials,
                               String itemName, int limit) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        ObjectNode parsed = "rdf-file".equals(descriptor.adapter())
                ? parseLocal(projectRoot, descriptor, limit)
                : fetchRemote(descriptor, credentials, limit);
        return new SourceSample(true, descriptor.id(), kind(),
                List.of("subject", "predicate", "object", "graph"),
                (ArrayNode) parsed.path("samples"),
                parsed.path("tripleCount").asLong(),
                parsed.path("truncated").asBoolean() || parsed.path("tripleCount").asLong() > limit,
                mapper.createArrayNode());
    }

    private ObjectNode fetchRemote(SourceDescriptor descriptor, SourceCredentials credentials, int limit) throws Exception {
        ObjectNode cfg = descriptor.config();
        String kind = "neo4j-http".equals(descriptor.adapter()) || "neo4j".equalsIgnoreCase(cfg.path("kind").asText())
                ? "neo4j" : "sparql";
        return StudioSourceSupport.fetchRemoteGraphSummary(
                kind,
                cfg.path("endpointUrl").asText(""),
                cfg.path("database").asText("neo4j"),
                cfg.path("username").asText(""),
                credentials == null ? "" : credentials.secret(),
                limit);
    }

    private ObjectNode parseLocal(Path projectRoot, SourceDescriptor descriptor, int sampleLimit) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        ObjectNode cfg = descriptor.config();
        boolean isFacts = "workspace-facts".equals(cfg.path("kind").asText(""));
        RDFFormat format;
        RDFParser parser;
        String baseUri = "https://example.org/dy-ontop/source/";
        Map<String, String> namespaces = new LinkedHashMap<>();
        Map<String, Integer> classes = new LinkedHashMap<>();
        Map<String, Integer> predicates = new LinkedHashMap<>();
        ArrayNode samples = mapper.createArrayNode();
        long[] count = new long[1];
        boolean[] truncated = new boolean[1];

        AbstractRDFHandler handler = new AbstractRDFHandler() {
            @Override
            public void handleNamespace(String prefix, String uri) {
                if (namespaces.size() < 40) namespaces.putIfAbsent(prefix, uri);
            }

            @Override
            public void handleStatement(Statement st) {
                if (count[0] >= MAX_STATEMENTS) {
                    truncated[0] = true;
                    return;
                }
                count[0]++;
                if (st.getPredicate().equals(RDF.TYPE) && st.getObject() instanceof IRI) {
                    classes.merge(st.getObject().stringValue(), 1, Integer::sum);
                }
                predicates.merge(st.getPredicate().stringValue(), 1, Integer::sum);
                if (samples.size() < sampleLimit) {
                    samples.addArray()
                            .add(st.getSubject().stringValue())
                            .add(st.getPredicate().stringValue())
                            .add(st.getObject().stringValue())
                            .add(st.getContext() == null ? "" : st.getContext().stringValue());
                }
            }
        };

        if (isFacts) {
            String facts = StudioSourceSupport.readProjectFactsSnapshot(projectRoot);
            parser = Rio.createParser(RDFFormat.NQUADS);
            parser.setRDFHandler(handler);
            parser.parse(new StringReader(facts), baseUri);
        } else {
            Path file = StudioSourceSupport.projectLocalFile(projectRoot, cfg.path("path").asText(""));
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("RDF file not found: " + cfg.path("path").asText(""));
            }
            format = resolveRdfFormat(cfg.path("format").asText(""), file.getFileName().toString());
            parser = Rio.createParser(format);
            if (format.equals(RDFFormat.JSONLD)) {
                parser.set(JSONLDSettings.SECURE_MODE, true).set(JSONLDSettings.WHITELIST, Set.of());
            }
            parser.setRDFHandler(handler);
            byte[] bytes = StudioSourceSupport.readProjectBytes(file, MAX_FILE_BYTES);
            parser.parse(new ByteArrayInputStream(bytes), baseUri);
        }

        ObjectNode out = mapper.createObjectNode()
                .put("tripleCount", count[0])
                .put("truncated", truncated[0])
                .put("totalClasses", classes.size())
                .put("totalPredicates", predicates.size());
        ArrayNode nsArr = out.putArray("namespaces");
        namespaces.forEach((prefix, uri) -> nsArr.addObject().put("prefix", prefix).put("iri", uri));
        ArrayNode classArr = out.putArray("classes");
        classes.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(20)
                .forEach(entry -> classArr.addObject().put("iri", entry.getKey()).put("count", entry.getValue()));
        ArrayNode predArr = out.putArray("predicates");
        predicates.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(20)
                .forEach(entry -> predArr.addObject().put("iri", entry.getKey()).put("count", entry.getValue()));
        out.set("samples", samples);
        return out;
    }

    private static RDFFormat resolveRdfFormat(String hint, String filename) {
        String key = hint.isBlank() ? filename.substring(filename.lastIndexOf('.') + 1) : hint;
        switch (key.toLowerCase(Locale.ROOT)) {
            case "nt": case "ntriples": return RDFFormat.NTRIPLES;
            case "nq": case "nquads": return RDFFormat.NQUADS;
            case "trig": return RDFFormat.TRIG;
            case "jsonld": return RDFFormat.JSONLD;
            case "rdf": case "owl": case "xml": case "rdfxml": return RDFFormat.RDFXML;
            case "ttl": case "turtle":
            default: return RDFFormat.TURTLE;
        }
    }
}

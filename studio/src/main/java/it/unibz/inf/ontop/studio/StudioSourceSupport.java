package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.vocabulary.RDF;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** Controlled bridge exposing package-private Studio helpers to the source registry package. */
public final class StudioSourceSupport {
    private StudioSourceSupport() {}

    public static ObjectMapper json() {
        return StudioRuntime.JSON;
    }

    public static Path projectRoot(Path directory) throws IOException {
        return StudioAgentProject.root(directory);
    }

    public static Path projectLocalFile(Path root, String relativePath) throws IOException {
        if (relativePath == null || relativePath.isBlank() || relativePath.indexOf('\0') >= 0
                || relativePath.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Enter a valid project-relative path.");
        }
        String normalized = relativePath.replace('\\', '/');
        Path rel = Path.of(normalized);
        for (Path part : rel) {
            String segment = part.toString();
            if (segment.equalsIgnoreCase(".git") || segment.contains(":")) {
                throw new IllegalArgumentException("Project source paths cannot access .git or external drives.");
            }
        }
        return StudioAgentProject.local(root, normalized);
    }

    public static byte[] readProjectBytes(Path file, int limit) throws IOException {
        return StudioAgentProject.read(file, limit);
    }

    public static ObjectNode readProjectDefaults(Path projectRoot) {
        ObjectNode out = StudioRuntime.JSON.createObjectNode();
        try {
            StudioProjectOntology ontology = StudioProjectOntology.open(projectRoot);
            if (!ontology.configured()) {
                return out;
            }
            ObjectNode draft = ontology.draft();
            String jdbcText = draft.path("documents").path("jdbc").asText("");
            if (!jdbcText.isBlank()) {
                Properties props = StudioProject.jdbc(jdbcText);
                String url = props.getProperty("jdbc.url", "").strip();
                if (!url.isEmpty()) {
                    ObjectNode jdbc = out.putObject("jdbc");
                    jdbc.put("jdbcUrl", url);
                    jdbc.put("driver", props.getProperty("jdbc.driver", ""));
                    jdbc.put("username", props.getProperty("jdbc.user", ""));
                    jdbc.put("origin", Files.exists(projectRoot.resolve(StudioProjectOntology.MANIFEST),
                            LinkOption.NOFOLLOW_LINKS) ? "dyontop.json" : "workspace-zip");
                }
            }
            String factsText = draft.path("documents").path("facts").asText("");
            if (!factsText.isBlank()) {
                ObjectNode facts = out.putObject("facts");
                facts.put("bytes", factsText.getBytes(StandardCharsets.UTF_8).length);
                facts.put("origin", "workspace-zip");
            }
            String lensesText = draft.path("documents").path("lenses").asText("");
            if (!lensesText.isBlank()) {
                ObjectNode lenses = out.putObject("lenses");
                lenses.put("bytes", lensesText.getBytes(StandardCharsets.UTF_8).length);
                lenses.put("origin", "dyontop.json");
            }
        } catch (Exception ignored) {
            // Auto-discovery must degrade gracefully when a project manifest is still being configured.
        }
        return out;
    }

    public static String readProjectFactsSnapshot(Path projectRoot) throws Exception {
        StudioProjectOntology ontology = StudioProjectOntology.open(projectRoot);
        if (!ontology.configured()) {
            return "";
        }
        return ontology.draft().path("documents").path("facts").asText("");
    }

    public static ObjectNode listJdbcTables(Path dataDir, Properties jdbc) throws Exception {
        try (StudioRuntime runtime = new StudioRuntime(8090, StudioWorkspaceTools.emptyWorkspace(), "", dataDir, dataDir)) {
            return StudioTableImport.tables(runtime, jdbc);
        }
    }

    public static ObjectNode describeJdbcTable(Path dataDir, Properties jdbc, String tableDisplay) throws Exception {
        try (StudioRuntime runtime = new StudioRuntime(8090, StudioWorkspaceTools.emptyWorkspace(), "", dataDir, dataDir)) {
            ArrayNode tables = (ArrayNode) StudioTableImport.tables(runtime, jdbc).path("tables");
            for (JsonNode table : tables) {
                if (table.path("display").asText().equals(tableDisplay)
                        || table.path("name").asText().equals(tableDisplay)) {
                    return StudioTableImport.describeTable(runtime, jdbc, table);
                }
            }
            throw new IllegalArgumentException("Table not found in JDBC metadata: " + tableDisplay);
        }
    }

    public static Connection openJdbcConnection(Path dataDir, Properties jdbc) throws Exception {
        try (StudioRuntime runtime = new StudioRuntime(8090, StudioWorkspaceTools.emptyWorkspace(), "", dataDir, dataDir)) {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            ClassLoader loader = runtime.prepareDriver(jdbc);
            try {
                thread.setContextClassLoader(loader);
                String driver = jdbc.getProperty("jdbc.driver", "");
                if (!driver.isBlank()) {
                    Class.forName(driver, true, loader);
                }
                return DriverManager.getConnection(
                        jdbc.getProperty("jdbc.url"),
                        jdbc.getProperty("jdbc.user"),
                        jdbc.getProperty("jdbc.password"));
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    public static ArrayNode jdbcDriverCatalog(Path dataDir) {
        try (StudioRuntime runtime = new StudioRuntime(8090, StudioWorkspaceTools.emptyWorkspace(), "", dataDir, dataDir)) {
            return runtime.drivers();
        }
    }

    public static ObjectNode fetchRemoteGraphSummary(String kind, String url, String database,
                                                     String username, String secret, int sampleLimit) throws Exception {
        StudioGraphSource.Kind parsedKind = "neo4j".equalsIgnoreCase(kind)
                ? StudioGraphSource.Kind.NEO4J
                : StudioGraphSource.Kind.SPARQL;
        StudioGraphSource.Snapshot snapshot = StudioGraphSource.fetch(parsedKind, url, database, username, secret);
        ObjectNode out = StudioRuntime.JSON.createObjectNode();
        out.put("name", snapshot.name);
        out.put("sourceIri", snapshot.sourceIri);
        out.put("tripleCount", snapshot.facts.size());
        out.put("truncated", snapshot.truncated);
        Map<String, Integer> classes = new LinkedHashMap<>();
        Map<String, Integer> predicates = new LinkedHashMap<>();
        ArrayNode sampleRows = out.putArray("samples");
        for (Statement st : snapshot.facts) {
            if (st.getPredicate().equals(RDF.TYPE) && st.getObject() instanceof IRI) {
                classes.merge(st.getObject().stringValue(), 1, Integer::sum);
            }
            predicates.merge(st.getPredicate().stringValue(), 1, Integer::sum);
            if (sampleRows.size() < sampleLimit) {
                sampleRows.addArray()
                        .add(st.getSubject().stringValue())
                        .add(st.getPredicate().stringValue())
                        .add(st.getObject().stringValue())
                        .add(st.getContext() == null ? "" : st.getContext().stringValue());
            }
        }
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
        return out;
    }

    public static List<Map.Entry<String, String>> readDocumentSections(String format, byte[] contents) throws IOException {
        List<StudioDocumentText.Section> sections = StudioDocumentText.read(format.toLowerCase(Locale.ROOT), contents);
        List<Map.Entry<String, String>> out = new ArrayList<>(sections.size());
        for (StudioDocumentText.Section section : sections) {
            out.add(new AbstractMap.SimpleImmutableEntry<>(section.location, section.text));
        }
        return out;
    }

    public static Path defaultDataDirectory() {
        return StudioMain.dataDirectory();
    }
}

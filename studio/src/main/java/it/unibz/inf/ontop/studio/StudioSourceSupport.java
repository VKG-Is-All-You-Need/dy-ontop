package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.vocabulary.OWL;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.rio.helpers.BasicParserSettings;
import org.eclipse.rdf4j.rio.helpers.StatementCollector;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.OWLLiteral;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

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

    public static int maxWorkspaceBytes() {
        return StudioWorkspace.MAX_BYTES;
    }

    public static ObjectNode readProjectOntologyDraft(Path projectRoot) {
        try {
            StudioProjectOntology ontology = StudioProjectOntology.open(projectRoot);
            if (!ontology.configured()) {
                return StudioWorkspaceTools.emptyWorkspace();
            }
            return ontology.draft();
        } catch (Exception ignored) {
            return StudioWorkspaceTools.emptyWorkspace();
        }
    }

    public static ObjectNode readProjectOntologyStatus(Path projectRoot) throws Exception {
        return StudioProjectOntology.command(projectRoot, StudioRuntime.JSON.createObjectNode().put("operation", "read"));
    }

    public static ObjectNode saveProjectOntologyStatus(Path projectRoot, ObjectNode config, String expectedRevision) throws Exception {
        ObjectNode req = StudioRuntime.JSON.createObjectNode()
                .put("operation", "save")
                .put("revision", expectedRevision == null ? "" : expectedRevision);
        req.set("config", config);
        return StudioProjectOntology.command(projectRoot, req);
    }

    public static ObjectNode readProjectOntologyVocabulary(Path projectRoot) {
        ObjectNode out = StudioRuntime.JSON.createObjectNode();
        ArrayNode classesArr = out.putArray("classes");
        ArrayNode propsArr = out.putArray("properties");
        try {
            ObjectNode draft = readProjectOntologyDraft(projectRoot);
            var ontologyOpt = StudioObjectReader.ontology(draft);
            out.put("ontologyTtl", draft.path("documents").path("ontology").asText(""));
            if (ontologyOpt.isEmpty()) {
                return out;
            }
            var model = ontologyOpt.get();
            model.classesInSignature(Imports.INCLUDED).filter(c -> !c.isBuiltIn()).sorted().forEach(type -> {
                String iri = type.getIRI().toString();
                String label = StudioObjectReader.label(ontologyOpt, iri);
                classesArr.addObject().put("iri", iri).put("label", label);
            });
            model.objectPropertiesInSignature(Imports.INCLUDED).filter(p -> !p.isBuiltIn()).sorted().forEach(prop -> {
                String iri = prop.getIRI().toString();
                ObjectNode entry = propsArr.addObject()
                        .put("iri", iri)
                        .put("label", StudioObjectReader.label(ontologyOpt, iri))
                        .put("kind", "object");
                ArrayNode domains = entry.putArray("domain");
                model.axioms(AxiomType.OBJECT_PROPERTY_DOMAIN, Imports.INCLUDED)
                        .filter(ax -> ax.getProperty().equals(prop) && ax.getDomain().isNamed())
                        .map(ax -> ax.getDomain().asOWLClass().getIRI().toString())
                        .sorted().distinct().forEach(domains::add);
                ArrayNode ranges = entry.putArray("range");
                model.axioms(AxiomType.OBJECT_PROPERTY_RANGE, Imports.INCLUDED)
                        .filter(ax -> ax.getProperty().equals(prop) && ax.getRange().isNamed())
                        .map(ax -> ax.getRange().asOWLClass().getIRI().toString())
                        .sorted().distinct().forEach(ranges::add);
            });
            model.dataPropertiesInSignature(Imports.INCLUDED).filter(p -> !p.isBuiltIn()).sorted().forEach(prop -> {
                String iri = prop.getIRI().toString();
                ObjectNode entry = propsArr.addObject()
                        .put("iri", iri)
                        .put("label", StudioObjectReader.label(ontologyOpt, iri))
                        .put("kind", "data");
                entry.putArray("domain");
                entry.putArray("range");
            });
        } catch (Exception ignored) {
            // Gracefully return empty vocabulary if ontology is still being edited.
        }
        return out;
    }

    public static Model readFactsNQuads(String nquads) throws IOException {
        Model model = new LinkedHashModel();
        if (nquads != null && !nquads.isBlank()) {
            Rio.createParser(RDFFormat.NQUADS)
                    .set(BasicParserSettings.PRESERVE_BNODE_IDS, true)
                    .setRDFHandler(new StatementCollector(model))
                    .parse(new StringReader(nquads), StudioSourceFacts.NS);
        }
        return model;
    }

    public static String writeFactsNQuads(Model model) {
        StringWriter out = new StringWriter();
        Rio.write(model, out, RDFFormat.NQUADS);
        return out.toString();
    }

    public static String sourceNamespace() {
        return StudioSourceFacts.NS;
    }

    public static IRI sourceEvidenceTextPredicate() {
        return StudioSourceFacts.TEXT;
    }

    public static IRI sourceEvidenceLocationPredicate() {
        return StudioSourceFacts.LOCATION;
    }

    public static IRI sourceFileNamePredicate() {
        return StudioSourceFacts.FILE_NAME;
    }

    /**
     * Stages the requested project-local documents on top of baseWorkspace (in memory only)
     * and runs StudioKnowledgeReview.documents to return structured candidates plus section evidence.
     */
    public static ObjectNode extractDocumentReviewCandidates(ObjectNode baseWorkspace,
                                                             Path projectRoot,
                                                             List<String> docRelativePaths,
                                                             Path dataDir) throws Exception {
        ObjectNode base = baseWorkspace == null ? StudioWorkspaceTools.emptyWorkspace() : baseWorkspace.deepCopy();
        ObjectNode staged = base.deepCopy();
        List<StudioSourceFacts.Input> inputs = new ArrayList<>();
        List<String> fileNames = new ArrayList<>();
        for (String rel : docRelativePaths) {
            Path file = projectLocalFile(projectRoot, rel);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("Document file not found: " + rel);
            }
            String name = file.getFileName().toString();
            int dot = name.lastIndexOf('.');
            String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
            byte[] bytes = readProjectBytes(file, StudioDocumentText.MAX_FILE_BYTES);
            if (StudioDocumentText.supports(ext)) {
                inputs.add(StudioSourceFacts.Input.document(name, ext, bytes));
                fileNames.add(name);
            } else if ("md".equals(ext) || "txt".equals(ext)) {
                inputs.add(new StudioSourceFacts.Input(name, ext, new String(bytes, StandardCharsets.UTF_8)));
                fileNames.add(name);
            } else if (Set.of("ttl", "nt", "nq", "trig", "jsonld").contains(ext)) {
                inputs.add(new StudioSourceFacts.Input(name, ext, new String(bytes, StandardCharsets.UTF_8)));
                fileNames.add(name);
            }
        }
        if (!inputs.isEmpty()) {
            StudioSourceFacts.append(staged, inputs);
        }
        StudioRun trace = new StudioRun(ev -> {});
        StudioKnowledgeReview.Plan plan;
        try (StudioRuntime runtime = new StudioRuntime(8090, staged, "", dataDir, dataDir);
             StudioQuery query = runtime.openWorkspaceQuery()) {
            StudioObjectReader reader = base.path("documents").path("mapping").asText("").isBlank()
                    ? null : new StudioObjectReader(runtime, query);
            plan = StudioKnowledgeReview.documents(null, staged, fileNames, reader, trace, null);
        }
        Map<String, StudioKnowledgeReview.Evidence> evidenceByHeader = new LinkedHashMap<>();
        for (StudioKnowledgeReview.Evidence ev : plan.evidence) {
            evidenceByHeader.put(ev.source + " · " + ev.location, ev);
        }
        ObjectNode out = StudioRuntime.JSON.createObjectNode()
                .put("ok", true)
                .put("reviewId", plan.revision)
                .put("sourceSize", plan.sourceSize)
                .put("limited", plan.limited);
        ArrayNode evidenceArr = out.putArray("evidence");
        for (StudioKnowledgeReview.Evidence ev : plan.evidence) {
            evidenceArr.addObject()
                    .put("sectionIri", ev.iri.stringValue())
                    .put("sourceFile", ev.source)
                    .put("anchorLocation", ev.location)
                    .put("text", ev.text);
        }
        ArrayNode choicesArr = out.putArray("choices");
        for (StudioKnowledgeReview.Choice choice : plan.choices) {
            String header = choice.evidence;
            String quote = "";
            int nl = choice.evidence.indexOf('\n');
            if (nl >= 0) {
                header = choice.evidence.substring(0, nl);
                quote = choice.evidence.substring(nl + 1).strip();
            }
            StudioKnowledgeReview.Evidence ev = evidenceByHeader.get(header);
            String sourceFile = ev != null ? ev.source : header;
            String anchorLocation = ev != null ? ev.location : "";
            String sectionIri = ev != null ? ev.iri.stringValue() : "";
            if (ev == null) {
                int sep = header.indexOf(" · ");
                if (sep >= 0) {
                    sourceFile = header.substring(0, sep).strip();
                    anchorLocation = header.substring(sep + 3).strip();
                }
            }
            String subjectIri = "";
            String predicateOrClass = "";
            String objectValue = choice.item;
            for (Statement st : choice.facts) {
                if (st.getPredicate().equals(RDF.TYPE) && !st.getObject().equals(RDF.STATEMENT)) {
                    subjectIri = st.getSubject().stringValue();
                    predicateOrClass = st.getObject().stringValue();
                    objectValue = choice.item;
                    break;
                }
                if (!st.getPredicate().equals(RDF.TYPE)
                        && !st.getPredicate().equals(RDF.SUBJECT)
                        && !st.getPredicate().equals(RDF.PREDICATE)
                        && !st.getPredicate().equals(RDF.OBJECT)
                        && !st.getPredicate().equals(RDFS.LABEL)
                        && !st.getPredicate().stringValue().equals("http://purl.org/dc/terms/source")) {
                    subjectIri = st.getSubject().stringValue();
                    predicateOrClass = st.getPredicate().stringValue();
                    objectValue = st.getObject().stringValue();
                    break;
                }
            }
            ObjectNode row = choicesArr.addObject()
                    .put("choiceId", choice.id)
                    .put("item", choice.item)
                    .put("alignment", choice.alignment)
                    .put("sourceFile", sourceFile)
                    .put("anchorLocation", anchorLocation)
                    .put("sectionIri", sectionIri)
                    .put("verbatimQuote", quote)
                    .put("subjectIri", subjectIri)
                    .put("predicateOrClass", predicateOrClass)
                    .put("objectValue", objectValue)
                    .put("factsNQuads", writeFactsNQuads(choice.facts));
            ArrayNode req = row.putArray("requires");
            choice.requires.stream().sorted().forEach(req::add);
        }
        return out;
    }

    public static ObjectNode runOntopOperation(ObjectNode draft, String mode, String sparql, Path dataDir) throws Exception {
        ObjectNode payload = draft.deepCopy().put("mode", mode);
        if (sparql != null && !sparql.isBlank()) {
            payload.withObjectProperty("documents").put("query", sparql);
        }
        StudioRun trace = new StudioRun(ev -> {});
        try (StudioDrivers drivers = new StudioDrivers(dataDir.resolve("drivers"));
             StudioQuery query = new StudioQuery(drivers)) {
            return query.run(payload, trace, null);
        }
    }

    public static void atomicWriteUtf8(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".dyontop-", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static void ensureProjectDirectory(Path root, String relativeDir) throws IOException {
        String[] parts = relativeDir.replace('\\', '/').split("/");
        StringBuilder partial = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (partial.length() > 0) partial.append('/');
            partial.append(part);
            StudioAgentProject.ensureDirectory(root, partial.toString());
        }
    }

    public static String escapeJsonForLog(String value) {
        return value == null ? "" : value;
    }

    @SuppressWarnings("unused")
    private static List<String> unusedLabels(OWLLiteral lit) {
        return List.of(lit.getLiteral());
    }

    public static Set<String> owlBuiltInNamespaces() {
        return Set.of(OWL.NAMESPACE, RDF.NAMESPACE, RDFS.NAMESPACE);
    }

    public static List<String> sortedKeys(Map<String, ?> map) {
        return map.keySet().stream().sorted().collect(Collectors.toList());
    }

    public static java.util.Optional<org.semanticweb.owlapi.model.OWLOntology> parseOwlOntology(String turtleText)
            throws Exception {
        if (turtleText == null || turtleText.isBlank()) {
            return java.util.Optional.empty();
        }
        var manager = org.semanticweb.owlapi.apibinding.OWLManager.createOWLOntologyManager();
        manager.setOntologyLoaderConfiguration(manager.getOntologyLoaderConfiguration()
                .setConnectionTimeout(1000)
                .setRetriesToAttempt(0)
                .setMissingImportHandlingStrategy(org.semanticweb.owlapi.model.MissingImportHandlingStrategy.SILENT));
        try (var stream = new java.io.ByteArrayInputStream(turtleText.getBytes(StandardCharsets.UTF_8))) {
            return java.util.Optional.of(manager.loadOntologyFromOntologyDocument(stream));
        }
    }

    public static String checkAbsoluteIriTerm(String iri) {
        return StudioObjectReader.term(iri);
    }

    public static String ontologyEntityLabel(
            java.util.Optional<org.semanticweb.owlapi.model.OWLOntology> ontology, String iri) {
        return StudioObjectReader.label(ontology, iri);
    }

    public static String humanizeIri(String iri) {
        return StudioObjectReader.humanize(iri);
    }

    public static ObjectNode readProjectConfigFile(Path projectRoot, String role) throws Exception {
        return StudioProjectOntology.command(projectRoot,
                StudioRuntime.JSON.createObjectNode().put("operation", "read-file").put("role", role));
    }

    public static ObjectNode saveProjectConfigFile(Path projectRoot, String role, String content,
                                                   String fileRevision, String configRevision) throws Exception {
        return StudioProjectOntology.command(projectRoot,
                StudioRuntime.JSON.createObjectNode()
                        .put("operation", "save-file")
                        .put("role", role)
                        .put("content", content)
                        .put("revision", fileRevision == null ? "" : fileRevision)
                        .put("configRevision", configRevision == null ? "" : configRevision));
    }

    public static ObjectNode saveProjectRoleFile(Path projectRoot, ObjectNode request) throws Exception {
        ObjectNode req = request == null ? StudioRuntime.JSON.createObjectNode() : request.deepCopy();
        req.put("operation", "save-role-file");
        return StudioProjectOntology.command(projectRoot, req);
    }

    public static ObjectNode openWorkspaceArchive(Path zipFile) throws IOException {
        return StudioWorkspace.openArchive(zipFile);
    }

    /** Preserves jdbc.initScript and credentials inside an existing archive workspace on publish. */
    public static byte[] buildWorkspaceArchivePreservingJdbc(ObjectNode workspaceDraft) throws IOException {
        return StudioWorkspace.read(workspaceDraft).archive();
    }

    public static Properties parseJdbcProperties(String jdbcText) {
        return StudioProject.jdbc(jdbcText == null ? "" : jdbcText);
    }

    public static void validateWorkspaceActionsOffline(ObjectNode draft) throws Exception {
        var workspace = StudioWorkspace.read(draft);
        if (!workspace.has("definitions") && !workspace.has("writes")
                && !workspace.has("workflows") && !workspace.has("functions")) {
            return;
        }
        Properties props = StudioProject.jdbc(workspace.get("jdbc"));
        if (props.getProperty("jdbc.url", "").isBlank()) {
            props.setProperty("jdbc.url", "dummy");
            props.setProperty("jdbc.driver", "dummy");
        }
        StudioQuery.validateActions(workspace, props);
    }

    public static void recordProjectHistoryIfActive(Path projectRoot, ObjectNode draft, String event) throws Exception {
        StudioAgentHistory history = StudioAgentHistory.find(projectRoot);
        if (history != null) {
            history.recordChange(draft, event);
        }
    }
}

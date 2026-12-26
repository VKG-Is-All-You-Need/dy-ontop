package it.unibz.inf.ontop.studio;

import com.google.common.collect.ImmutableMultimap;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.WorkflowConfiguration;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import it.unibz.inf.ontop.rdf4j.repository.OntopRepository;
import org.eclipse.rdf4j.model.BNode;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.query.BooleanQuery;
import org.eclipse.rdf4j.query.GraphQuery;
import org.eclipse.rdf4j.query.Query;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.TupleQuery;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class StudioQuery implements AutoCloseable {
    private static final int ROW_LIMIT = 100;
    private final StudioDrivers drivers;
    private List<String> compiledDraft = List.of();
    private OntopRepository repository;

    StudioQuery(StudioDrivers drivers) { this.drivers = drivers; }

    synchronized ObjectNode run(JsonNode payload, StudioRun trace, Properties exampleConnection) throws Exception {
        var workspace = StudioWorkspace.read(payload);
        String mode = payload.path("mode").asText();
        if (!List.of("validate", "query", "plan").contains(mode)) throw new IllegalArgumentException("Choose validate, query or plan");

        var jdbc = trace.step("config", "Read JDBC configuration", () -> {
            var properties = workspace.properties("jdbc");
            if (properties.getProperty("jdbc.url", "").isBlank()) throw new IllegalArgumentException("Set jdbc.url in the connection file");
            properties.setProperty("ontop.queryLogging", "false");
            if (workspace.has("facts")) properties.putIfAbsent("ontop.queryOntologyAnnotation", "true");
            if (exampleConnection != null && exampleConnection.getProperty("jdbc.url").equals(properties.getProperty("jdbc.url"))) {
                properties.putAll(exampleConnection);
            }
            return properties;
        });
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(drivers.prepare(jdbc));
        try {
            return evaluate(workspace, jdbc, mode, trace);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private ObjectNode evaluate(StudioWorkspace workspace, Properties jdbc, String mode, StudioRun trace) throws Exception {
        if (mode.equals("validate") && (workspace.has("definitions") || workspace.has("writes")
                || workspace.has("workflows") || workspace.has("functions"))) {
            trace.step("actions", "Validate Actions and workflows", () -> {
                validateActions(workspace, jdbc);
                return null;
            });
        }
        List<String> draft = List.of(workspace.get("ontology"), workspace.get("mapping"), workspace.get("lenses"),
                workspace.get("facts"), jdbc.toString(), workspace.isR2rml() ? "r2rml" : "obda");
        boolean validate = mode.equals("validate");
        if (validate || !draft.equals(compiledDraft)) {
            var configuration = trace.step("model", "Load ontology and mapping", () -> configuration(workspace, jdbc));
            close();
            trace.step("source", "Compile mapping against JDBC", () -> {
                repository = open(configuration);
                compiledDraft = draft;
                return null;
            });
        } else trace.step("reuse", "Reuse compiled mapping", () -> null);
        if (validate) {
            return StudioRuntime.JSON.createObjectNode().put("ok", true).put("kind", "validation")
                    .put("message", "Ontology, mapping and connection are ready.");
        }
        try (var connection = repository.getConnection()) {
            String sparql = workspace.require("query");
            if (mode.equals("plan")) {
                String plan = trace.step("plan", "Reformulate SPARQL to SQL", () -> connection.reformulate(sparql, ImmutableMultimap.of()));
                return StudioRuntime.JSON.createObjectNode().put("ok", true).put("kind", "plan").put("plan", plan);
            }
            Query parsed = trace.step("sparql", "Parse SPARQL", () ->
                    connection.prepareQuery(QueryLanguage.SPARQL, sparql, (String) null));
            parsed.setMaxExecutionTime(15);
            return trace.step("result", "Evaluate SPARQL", () -> evaluate(parsed));
        }
    }

    private static OntopRepository open(OntopSQLOWLAPIConfiguration configuration) {
        var repository = OntopRepository.defaultRepository(configuration);
        try {
            repository.init();
            return repository;
        } catch (RuntimeException e) {
            try {
                repository.close();
            } catch (Exception closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    @Override
    public synchronized void close() throws Exception {
        var previous = repository;
        repository = null;
        compiledDraft = List.of();
        if (previous != null) previous.close();
    }

    private static OntopSQLOWLAPIConfiguration configuration(StudioWorkspace workspace, Properties jdbc) {
        var builder = OntopSQLOWLAPIConfiguration.defaultBuilder().properties(jdbc);
        if (workspace.has("ontology")) builder.ontologyReader(workspace.reader("ontology"));
        if (workspace.has("lenses")) builder.lensesReader(workspace.reader("lenses"));
        if (workspace.has("facts")) builder.factsReader(workspace.reader("facts")).factFormat("facts.nq");
        if (workspace.isR2rml()) builder.r2rmlMappingReader(workspace.reader("mapping"));
        else builder.nativeOntopMappingReader(workspace.reader("mapping"));
        return builder.build();
    }

    static void validateActions(StudioWorkspace workspace, Properties jdbc) throws Exception {
        var deployment = workspace.properties("server");
        String dataSource = deployment.getProperty("data-source", "").strip();
        if (dataSource.isEmpty()) {
            dataSource = workspace.has("writes") ? inferDataSource(workspace.get("writes")) : "orders";
        }
        FunctionCatalog functions = workspace.has("functions")
                ? FunctionCatalog.load(workspace.bytes("functions"))
                : FunctionCatalog.empty();
        org.semanticweb.owlapi.model.OWLOntology ontology;
        if (workspace.has("mapping") && !jdbc.getProperty("jdbc.url", "").isBlank()
                && !"dummy".equals(jdbc.getProperty("jdbc.url", ""))) {
            ontology = configuration(workspace, jdbc).loadInputOntology()
                    .orElseThrow(() -> new IllegalArgumentException("Action validation requires an ontology"));
        } else {
            ontology = StudioSourceSupport.parseOwlOntology(workspace.get("ontology"))
                    .orElseThrow(() -> new IllegalArgumentException("Action validation requires an ontology"));
        }
        var classes = ontology.classesInSignature(Imports.INCLUDED).map(entity -> entity.getIRI().toString()).collect(Collectors.toSet());
        var properties = Stream.concat(ontology.dataPropertiesInSignature(Imports.INCLUDED), ontology.objectPropertiesInSignature(Imports.INCLUDED))
                .map(entity -> entity.getIRI().toString()).collect(Collectors.toSet());
        if (!functions.isEmpty()) {
            functions.validateVocabulary(classes, properties);
        }
        if (workspace.has("definitions") || workspace.has("writes")) {
            var registry = ActionRegistry.load(dataSource, workspace.bytes("definitions"), workspace.bytes("writes"), functions);
            registry.validateVocabulary(classes, properties);
            if (workspace.has("workflows")) WorkflowConfiguration.load(workspace.bytes("workflows"), registry);
        }
    }

    private static String inferDataSource(String writesYaml) {
        if (writesYaml == null || writesYaml.isBlank()) return "orders";
        try {
            ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
            JsonNode root = yaml.readTree(writesYaml);
            JsonNode first = root.path("mappings").path(0);
            String ds = first.path("dataSource").asText("").strip();
            return ds.isEmpty() ? "orders" : ds;
        } catch (Exception ignored) {
            return "orders";
        }
    }

    private static ObjectNode evaluate(Query query) throws Exception {
        var output = StudioRuntime.JSON.createObjectNode().put("ok", true);
        if (query instanceof BooleanQuery) {
            return output.put("kind", "boolean").put("value", ((BooleanQuery) query).evaluate());
        }
        if (query instanceof TupleQuery) {
            output.put("kind", "table");
            var columns = output.putArray("columns");
            var rows = output.putArray("rows");
            try (var result = ((TupleQuery) query).evaluate()) {
                var names = result.getBindingNames();
                names.forEach(columns::add);
                while (rows.size() < ROW_LIMIT && result.hasNext()) {
                    var bindings = result.next();
                    var row = rows.addArray();
                    names.forEach(name -> row.add(term(bindings.getValue(name))));
                }
                return output.put("truncated", result.hasNext());
            }
        }
        if (query instanceof GraphQuery) {
            output.put("kind", "table").putArray("columns").add("subject").add("predicate").add("object");
            var rows = output.putArray("rows");
            try (var result = ((GraphQuery) query).evaluate()) {
                while (rows.size() < ROW_LIMIT && result.hasNext()) {
                    var edge = result.next();
                    rows.addArray().add(term(edge.getSubject())).add(term(edge.getPredicate())).add(term(edge.getObject()));
                }
                return output.put("truncated", result.hasNext());
            }
        }
        throw new IllegalArgumentException("Studio supports SELECT, ASK, CONSTRUCT and DESCRIBE");
    }

    private static JsonNode term(Value value) {
        if (value == null) return StudioRuntime.JSON.nullNode();
        var cell = StudioRuntime.JSON.createObjectNode().put("value", value.stringValue());
        if (value instanceof IRI) return cell.put("kind", "iri");
        if (value instanceof BNode) return cell.put("kind", "bnode");
        var literal = (Literal) value;
        literal.getLanguage().ifPresent(language -> cell.put("language", language));
        return cell.put("kind", "literal").put("datatype", literal.getDatatype().stringValue());
    }
}

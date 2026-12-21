package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.MissingImportHandlingStrategy;
import org.semanticweb.owlapi.model.OWLLiteral;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.net.URI;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioObjectReader {
    static final String LABEL = "http://www.w3.org/2000/01/rdf-schema#label";
    private static final String TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type";
    private static final int RESULT_LIMIT = 100;
    private final StudioRuntime runtime;
    private final StudioQuery query;

    StudioObjectReader(StudioRuntime runtime, StudioQuery query) {
        this.runtime = runtime;
        this.query = query;
    }

    ObjectNode discover(ObjectNode workspace, StudioRun trace) throws Exception {
        var ontology = ontology(workspace);
        var classes = new TreeMap<String, String>();
        ontology.ifPresent(model -> model.classesInSignature(Imports.INCLUDED)
                .filter(entity -> !entity.isBuiltIn())
                .forEach(entity -> {
                    String iri = entity.getIRI().toString();
                    classes.put(iri, label(ontology, iri));
                }));
        if (classes.isEmpty() || !workspace.path("documents").path("facts").asText("").isBlank()) {
            for (var row : query(workspace, "SELECT DISTINCT ?class WHERE { ?object a ?class . "
                    + "FILTER(isIRI(?class)) } ORDER BY ?class LIMIT " + RESULT_LIMIT, trace)) {
                String iri = value(row, 0);
                classes.putIfAbsent(iri, label(ontology, iri));
            }
        }
        var output = JSON.createObjectNode().put("ok", true);
        var items = output.putArray("classes");
        classes.forEach((iri, label) -> items.addObject().put("iri", iri).put("label", label));
        return output;
    }

    ObjectNode page(ObjectNode workspace, String classIri, String titleProperty, int page, int pageSize,
                    StudioRun trace) throws Exception {
        if (page < 0 || pageSize < 1 || pageSize >= RESULT_LIMIT)
            throw new IllegalArgumentException("Choose a nonnegative page and a page size from 1 to 99");
        String type = term(classIri);
        String title = titleProperty == null || titleProperty.isBlank() ? LABEL : titleProperty;
        term(title);
        var results = query(workspace, "SELECT DISTINCT ?object WHERE { ?object a " + type
                + " . FILTER(isIRI(?object)) } ORDER BY ?object LIMIT " + (pageSize + 1)
                + " OFFSET " + ((long) page * pageSize), trace);
        var titles = new LinkedHashMap<String, String>();
        for (int i = 0; i < Math.min(results.size(), pageSize); i++) {
            String iri = value(results.get(i), 0);
            titles.put(iri, null);
        }
        readTitles(workspace, titles, title, trace);
        if (!title.equals(LABEL)) readTitles(workspace, titles, LABEL, trace);
        var output = JSON.createObjectNode().put("ok", true).put("hasNext", results.size() > pageSize);
        var rows = output.putArray("rows");
        titles.forEach((iri, text) -> rows.addObject().put("iri", iri).put("title", text == null ? humanize(iri) : text));
        return output;
    }

    ObjectNode detail(ObjectNode workspace, String classIri, String titleProperty, String iri, StudioRun trace) throws Exception {
        String subject = term(iri);
        String type = term(classIri);
        var results = query(workspace, "SELECT DISTINCT ?property ?value WHERE { " + subject + " a "
                + type + " ; ?property ?value . } ORDER BY ?property ?value LIMIT " + RESULT_LIMIT, trace);
        if (results.isEmpty()) throw new IllegalArgumentException("The object is no longer available for this class");
        var ontology = ontology(workspace);
        var output = JSON.createObjectNode().put("ok", true).put("iri", iri);
        var fields = output.putArray("fields");
        var labels = new TreeMap<String, String>();
        String preferredTitle = "";
        String labelTitle = "";
        for (var row : results) {
            String property = value(row, 0);
            var cell = (ObjectNode) row.path(1).deepCopy();
            if (cell.path("kind").asText().equals("literal")) {
                String value = cell.path("value").asText();
                if (preferredTitle.isBlank() && property.equals(titleProperty)) preferredTitle = value;
                if (labelTitle.isBlank() && property.equals(LABEL)) labelTitle = value;
            }
            fields.add(cell.put("iri", property)
                    .put("label", labels.computeIfAbsent(property, key -> label(ontology, key))));
        }
        if (preferredTitle.isBlank()) preferredTitle = labelTitle;
        return output.put("title", preferredTitle.isBlank() ? humanize(iri) : preferredTitle);
    }

    void readTitles(ObjectNode workspace, Map<String, String> titles, String property, StudioRun trace)
            throws Exception {
        String objects = titles.entrySet().stream().filter(entry -> entry.getValue() == null)
                .map(entry -> term(entry.getKey())).collect(Collectors.joining(" "));
        if (objects.isEmpty()) return;
        var rows = query(workspace, "SELECT ?object (MIN(STR(?value)) AS ?title) WHERE { VALUES ?object { "
                + objects + " } ?object " + term(property) + " ?value . FILTER(isLiteral(?value) && STRLEN(STR(?value)) > 0) } "
                + "GROUP BY ?object LIMIT " + RESULT_LIMIT, trace);
        for (var row : rows) {
            String title = value(row, 1);
            if (!title.isBlank()) titles.replace(value(row, 0), title);
        }
    }

    JsonNode query(ObjectNode workspace, String sparql, StudioRun trace) throws Exception {
        var input = StudioProject.readWorkspace(workspace).put("mode", "query");
        ((ObjectNode) input.path("documents")).put("query", sparql);
        return runtime.run(StudioRuntime.Operation.QUERY, input, trace, query).path("rows");
    }

    static Optional<OWLOntology> ontology(ObjectNode input) throws Exception {
        var workspace = StudioWorkspace.read(input);
        if (!workspace.has("ontology")) return Optional.empty();
        try (var inputStream = workspace.bytes("ontology")) {
            var manager = OWLManager.createOWLOntologyManager();
            manager.setOntologyLoaderConfiguration(manager.getOntologyLoaderConfiguration()
                    .setConnectionTimeout(1000).setRetriesToAttempt(0)
                    .setMissingImportHandlingStrategy(MissingImportHandlingStrategy.SILENT));
            return Optional.of(manager.loadOntologyFromOntologyDocument(inputStream));
        }
    }

    static String label(Optional<OWLOntology> ontology, String iri) {
        String language = java.util.Locale.getDefault().getLanguage();
        return ontology.flatMap(model -> model.importsClosure()
                .flatMap(source -> source.annotationAssertionAxioms(IRI.create(iri)))
                .filter(axiom -> axiom.getProperty().isLabel())
                .flatMap(axiom -> axiom.getValue().asLiteral().stream())
                .filter(value -> !value.getLiteral().isBlank())
                .min(Comparator.comparing((OWLLiteral literal) -> !literal.hasLang(language))
                        .thenComparing(literal -> !literal.hasLang("en"))
                        .thenComparing(literal -> literal.hasLang())
                        .thenComparing(OWLLiteral::getLiteral))
                .map(OWLLiteral::getLiteral))
                .orElseGet(() -> iri.equals(TYPE) ? "Type" : humanize(iri));
    }

    static String value(JsonNode row, int column) {
        return row.path(column).path("value").asText();
    }

    static String term(String iri) {
        if (iri == null || iri.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c)
                || "<>\"{}|^`\\".indexOf(c) >= 0 || c >= 0xd800 && c <= 0xdfff))
            throw new IllegalArgumentException("Expected an absolute RDF IRI");
        try {
            if (URI.create(iri).isAbsolute()) return "<" + iri + ">";
        } catch (IllegalArgumentException ignored) {
            // Report the same validation error for all malformed IRI terms.
        }
        throw new IllegalArgumentException("Expected an absolute RDF IRI");
    }

    static String humanize(String iri) {
        String local = iri.replaceFirst("[#/]+$", "");
        int separator = Math.max(local.lastIndexOf(':'), Math.max(local.lastIndexOf('/'), local.lastIndexOf('#')));
        String name = local.substring(separator + 1).replaceAll("(?<=[a-z0-9])(?=[A-Z])", " ")
                .replaceAll("[_-]+", " ").strip();
        if (name.isEmpty()) return iri;
        int first = name.codePointAt(0);
        return new String(Character.toChars(Character.toTitleCase(first))) + name.substring(Character.charCount(first));
    }
}

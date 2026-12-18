package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.rio.helpers.NTriplesUtil;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioObjectReader.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Reads schema axioms and typed, bounded neighborhoods through the workspace's Ontop repository. */
final class StudioOntologyData {
    private static final String TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type";
    private static final String SUBCLASS = "http://www.w3.org/2000/01/rdf-schema#subClassOf";
    private static final String DESCRIPTION = "http://www.w3.org/2000/01/rdf-schema#comment";
    private static final int MAX_NODES = 36;
    private static final int MAX_EDGES = 72;
    private final StudioObjectReader reader;
    private final StudioBusinessClient client;

    StudioOntologyData(StudioRuntime runtime, StudioQuery query, StudioBusinessClient client) {
        this.reader = new StudioObjectReader(runtime, query);
        this.client = client;
    }

    ObjectNode schema(ObjectNode workspace, StudioRun trace) throws Exception {
        var model = ontology(workspace);
        var scene = new Scene(model);
        for (var type : reader.discover(workspace, trace).path("classes")) {
            scene.node(type.path("iri").asText(), "").put("description", annotation(model, type.path("iri").asText(), DESCRIPTION));
        }
        model.ifPresent(owl -> {
            owl.axioms(AxiomType.SUBCLASS_OF, Imports.INCLUDED)
                    .filter(axiom -> axiom.getSubClass().isNamed() && axiom.getSuperClass().isNamed())
                    .forEach(axiom -> scene.existingEdge(axiom.getSubClass().asOWLClass().getIRI().toString(),
                            SUBCLASS, axiom.getSuperClass().asOWLClass().getIRI().toString()));
            owl.objectPropertiesInSignature(Imports.INCLUDED).filter(p -> !p.isBuiltIn()).forEach(property -> {
                String iri = property.getIRI().toString();
                var domains = owl.axioms(AxiomType.OBJECT_PROPERTY_DOMAIN, Imports.INCLUDED)
                        .filter(a -> a.getProperty().equals(property) && a.getDomain().isNamed())
                        .map(a -> a.getDomain().asOWLClass().getIRI().toString()).distinct().collect(Collectors.toList());
                owl.axioms(AxiomType.OBJECT_PROPERTY_RANGE, Imports.INCLUDED)
                        .filter(a -> a.getProperty().equals(property) && a.getRange().isNamed())
                        .map(a -> a.getRange().asOWLClass().getIRI().toString()).distinct()
                        .forEach(range -> domains.forEach(domain -> scene.existingEdge(domain, iri, range)));
            });
        });
        return scene.json();
    }

    ObjectNode graph(StudioProject project, JsonNode types, String type, String search, StudioRun trace) throws Exception {
        var workspace = project.workspace();
        var scene = new Scene(ontology(workspace));
        if (!type.isBlank() || !search.isBlank()) {
            seeds(scene, workspace, project.titleProperty(), type, search, 14, trace);
        } else {
            var preferred = new LinkedHashSet<String>();
            preferred.add(project.classIri());
            types.forEach(node -> preferred.add(node.path("iri").asText()));
            for (String candidate : preferred.stream().limit(6).collect(Collectors.toList())) {
                seeds(scene, workspace, project.titleProperty(), candidate, "", 5, trace);
            }
        }
        if (!scene.nodes.isEmpty()) {
            links(scene, workspace, values(scene.nodes.keySet()), false, trace);
            decorate(scene, project, trace);
        }
        return scene.json();
    }

    ObjectNode neighborhood(StudioProject project, JsonNode node, StudioRun trace) throws Exception {
        var workspace = project.workspace();
        var scene = new Scene(ontology(workspace));
        String iri = node.path("iri").asText();
        scene.node(iri, node.path("type").asText());
        links(scene, workspace, term(iri), false, trace);
        links(scene, workspace, term(iri), true, trace);
        decorate(scene, project, trace);
        return scene.json();
    }

    ObjectNode inspect(StudioProject project, JsonNode node, StudioRun trace) throws Exception {
        String iri = node.path("iri").asText();
        var result = reader.detail(project.workspace(), node.path("type").asText(), project.titleProperty(), iri, trace);
        try {
            result.set("actions", client.suggestions(project, iri, trace));
        } catch (java.io.IOException e) {
            result.put("actionsUnavailable", true);
        }
        return result;
    }

    ObjectNode relatedActions(StudioProject project, List<String> neighbors, StudioRun trace) {
        var result = JSON.createObjectNode();
        for (String iri : neighbors) {
            try {
                result.set(iri, client.suggestions(project, iri, trace));
            } catch (Exception e) {
                // A failed review is not equivalent to a blocked or available Action.
            }
        }
        return result;
    }

    private void seeds(Scene scene, ObjectNode workspace, String titleProperty, String type, String search,
                       int limit, StudioRun trace) throws Exception {
        String restriction = type.isBlank() ? "" : "VALUES ?type { " + term(type) + " } ";
        String matching = "";
        if (!search.isBlank()) {
            String properties = titleProperty.isBlank() || LABEL.equals(titleProperty)
                    ? term(LABEL) : term(LABEL) + " " + term(titleProperty);
            String needle = NTriplesUtil.toNTriplesString(SimpleValueFactory.getInstance()
                    .createLiteral(search.toLowerCase(Locale.ROOT)));
            matching = "OPTIONAL { VALUES ?titleProperty { " + properties + " } ?node ?titleProperty ?title . } "
                    + "FILTER(CONTAINS(LCASE(STR(?node)), " + needle + ") || "
                    + "CONTAINS(LCASE(STR(?title)), " + needle + ")) ";
        }
        var rows = reader.query(workspace, "SELECT DISTINCT ?node ?type WHERE { " + restriction
                + "?node a ?type . FILTER(isIRI(?node) && isIRI(?type)) " + matching
                + "} ORDER BY ?node ?type LIMIT " + limit, trace);
        rows.forEach(row -> scene.node(value(row, 0), value(row, 1)));
    }

    private void links(Scene scene, ObjectNode workspace, String roots, boolean incoming, StudioRun trace) throws Exception {
        var rows = reader.query(workspace, "SELECT DISTINCT ?a ?link ?b ?fromType ?toType WHERE { VALUES "
                + (incoming ? "?b" : "?a") + " { " + roots + " } "
                + "?a ?link ?b . ?a a ?fromType . ?b a ?toType . "
                + "FILTER (?link != " + term(TYPE) + " && isIRI(?a) && isIRI(?b) && isIRI(?fromType) && isIRI(?toType)) "
                + "} ORDER BY ?a ?link ?b LIMIT " + MAX_EDGES, trace);
        for (var row : rows) {
            var source = value(row, 0);
            var target = value(row, 2);
            scene.node(source, value(row, 3));
            scene.node(target, value(row, 4));
            scene.existingEdge(source, value(row, 1), target);
        }
    }

    private void decorate(Scene scene, StudioProject project, StudioRun trace) throws Exception {
        var workspace = project.workspace();
        var titles = new LinkedHashMap<String, String>();
        scene.nodes.keySet().forEach(iri -> titles.put(iri, null));
        if (!project.titleProperty().isBlank()) reader.readTitles(workspace, titles, project.titleProperty(), trace);
        if (!LABEL.equals(project.titleProperty())) reader.readTitles(workspace, titles, LABEL, trace);
        titles.forEach((iri, title) -> {
            if (title != null) scene.nodes.get(iri).put("label", title);
        });
        var states = scene.model.stream().flatMap(owl -> owl.dataPropertiesInSignature(Imports.INCLUDED))
                .map(property -> property.getIRI().toString()).filter(iri -> {
                    String name = iri.toLowerCase(Locale.ROOT);
                    return name.endsWith("status") || name.endsWith("state");
                }).map(StudioObjectReader::term).distinct().collect(Collectors.joining(" "));
        if (titles.isEmpty() || states.isEmpty()) return;
        var rows = reader.query(workspace, "SELECT ?node ?state WHERE { VALUES ?node { " + values(titles.keySet())
                + " } VALUES ?property { " + states + " } ?node ?property ?state . FILTER(isLiteral(?state)) "
                + "} ORDER BY ?node ?property LIMIT " + MAX_EDGES, trace);
        for (var row : rows) {
            var node = scene.nodes.get(value(row, 0));
            if (node != null && !node.has("state")) node.put("state", value(row, 1));
        }
    }

    private static String values(Set<String> iris) {
        return iris.stream().map(StudioObjectReader::term).collect(Collectors.joining(" "));
    }

    private static String annotation(Optional<OWLOntology> model, String iri, String property) {
        return model.flatMap(owl -> owl.importsClosure().flatMap(source -> source.annotationAssertionAxioms(
                        org.semanticweb.owlapi.model.IRI.create(iri)))
                .filter(a -> a.getProperty().getIRI().toString().equals(property)).flatMap(a -> a.getValue().asLiteral().stream())
                .findFirst()).map(v -> v.getLiteral()).orElse("");
    }

    private static final class Scene {
        private final Optional<OWLOntology> model;
        private final Map<String, ObjectNode> nodes = new LinkedHashMap<>();
        private final Map<List<String>, ObjectNode> edges = new LinkedHashMap<>();
        private boolean limited;

        Scene(Optional<OWLOntology> model) { this.model = model; }

        ObjectNode node(String iri, String type) {
            var existing = nodes.get(iri);
            if (existing != null) return existing;
            var node = JSON.createObjectNode().put("iri", iri).put("type", type).put("label", label(model, iri));
            if (!type.isBlank()) node.put("typeLabel", label(model, type));
            if (nodes.size() < MAX_NODES) nodes.put(iri, node); else limited = true;
            return node;
        }

        void existingEdge(String source, String property, String target) {
            if (edges.size() >= MAX_EDGES) { limited = true; return; }
            if (!nodes.containsKey(source) || !nodes.containsKey(target)) return;
            edges.putIfAbsent(List.of(source, property, target), JSON.createObjectNode()
                    .put("source", source).put("target", target).put("property", property)
                    .put("label", SUBCLASS.equals(property) ? (Locale.getDefault().getLanguage().equals("zh") ? "属于" : "is a")
                            : label(model, property)));
        }

        ObjectNode json() {
            var result = JSON.createObjectNode().put("ok", true).put("limited", limited);
            result.putArray("nodes").addAll(nodes.values());
            result.putArray("edges").addAll(edges.values());
            return result;
        }
    }
}

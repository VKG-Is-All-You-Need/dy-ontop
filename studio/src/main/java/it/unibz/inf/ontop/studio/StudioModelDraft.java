package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.formats.TurtleDocumentFormat;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** A form edit changes named OWL entities and annotations while retaining all other axioms. */
final class StudioModelDraft {
    private static final String BASE = "https://dyontop.org/studio/model/";
    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

    enum Kind { OBJECT, LINK, FIELD }

    static final class LabelEdit {
        final String iri;
        final String name;
        final String description;

        LabelEdit(String iri, String name, String description) {
            this.iri = iri;
            this.name = name;
            this.description = description;
        }
    }

    private StudioModelDraft() {}

    static ObjectNode describe(ObjectNode workspace) throws Exception {
        var result = JSON.createObjectNode().put("ok", true);
        var entities = result.putArray("entities");
        var model = StudioObjectReader.ontology(workspace);
        if (model.isEmpty()) return result;
        var owl = model.get();
        owl.classesInSignature(Imports.INCLUDED).filter(e -> !e.isBuiltIn()).map(e -> object(owl, e.getIRI(), Kind.OBJECT))
                .forEach(entities::add);
        owl.objectPropertiesInSignature(Imports.INCLUDED).filter(e -> !e.isBuiltIn()).forEach(e -> {
            var item = object(owl, e.getIRI(), Kind.LINK);
            item.put("from", owl.objectPropertyDomainAxioms(e).filter(a -> a.getDomain().isNamed())
                    .map(a -> a.getDomain().asOWLClass().getIRI().toString()).findFirst().orElse(""));
            item.put("to", owl.objectPropertyRangeAxioms(e).filter(a -> a.getRange().isNamed())
                    .map(a -> a.getRange().asOWLClass().getIRI().toString()).findFirst().orElse(""));
            entities.add(item);
        });
        owl.dataPropertiesInSignature(Imports.INCLUDED).filter(e -> !e.isBuiltIn()).forEach(e -> {
            var item = object(owl, e.getIRI(), Kind.FIELD);
            item.put("from", owl.dataPropertyDomainAxioms(e).filter(a -> a.getDomain().isNamed())
                    .map(a -> a.getDomain().asOWLClass().getIRI().toString()).findFirst().orElse(""));
            item.put("to", owl.dataPropertyRangeAxioms(e).filter(a -> a.getRange().isOWLDatatype())
                    .map(a -> a.getRange().asOWLDatatype().getIRI().toString()).findFirst().orElse(""));
            entities.add(item);
        });
        return result;
    }

    private static ObjectNode object(OWLOntology owl, IRI iri, Kind kind) {
        var name = StudioObjectReader.label(java.util.Optional.of(owl), iri.toString());
        var comment = owl.annotationAssertionAxioms(iri).filter(a -> a.getProperty().isComment())
                .flatMap(a -> a.getValue().asLiteral().stream()).findFirst().map(v -> v.getLiteral()).orElse("");
        return JSON.createObjectNode().put("iri", iri.toString()).put("name", name).put("comment", comment).put("kind", kind.name());
    }

    static ObjectNode edit(ObjectNode workspace, Kind kind, String previous, String name, String description,
                           String from, String to, Locale locale) throws Exception {
        if (name.isBlank() || name.length() > 100 || description.length() > 1000 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Provide a name of up to 100 characters and a description of up to 1,000 characters");
        }
        var old = StudioObjectReader.ontology(workspace);
        var owl = old.isPresent() ? old.get() : OWLManager.createOWLOntologyManager().createOntology();
        var manager = owl.getOWLOntologyManager();
        var factory = manager.getOWLDataFactory();
        var iri = IRI.create(previous.isBlank() ? BASE + kind.name().toLowerCase(Locale.ROOT) + "/"
                + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20") : previous);
        if (previous.isBlank()) {
            if (owl.containsEntityInSignature(iri, Imports.INCLUDED)) throw new IllegalArgumentException("That name is already used in the ontology");
            if (kind != Kind.OBJECT && (!owl.containsClassInSignature(IRI.create(from), Imports.INCLUDED)
                    || kind == Kind.LINK && !owl.containsClassInSignature(IRI.create(to), Imports.INCLUDED))) {
                throw new IllegalArgumentException("Choose existing object types for the connection");
            }
            switch (kind) {
                case OBJECT:
                    manager.addAxiom(owl, factory.getOWLDeclarationAxiom(factory.getOWLClass(iri)));
                    break;
                case LINK:
                    var link = factory.getOWLObjectProperty(iri);
                    manager.addAxiom(owl, factory.getOWLDeclarationAxiom(link));
                    manager.addAxiom(owl, factory.getOWLObjectPropertyDomainAxiom(link, factory.getOWLClass(IRI.create(from))));
                    manager.addAxiom(owl, factory.getOWLObjectPropertyRangeAxiom(link, factory.getOWLClass(IRI.create(to))));
                    break;
                case FIELD:
                    if (!to.startsWith(XSD)) throw new IllegalArgumentException("Choose a supported field type");
                    var field = factory.getOWLDataProperty(iri);
                    manager.addAxiom(owl, factory.getOWLDeclarationAxiom(field));
                    manager.addAxiom(owl, factory.getOWLDataPropertyDomainAxiom(field, factory.getOWLClass(IRI.create(from))));
                    manager.addAxiom(owl, factory.getOWLDataPropertyRangeAxiom(field, factory.getOWLDatatype(IRI.create(to))));
                    break;
            }
        } else if (!owl.containsEntityInSignature(iri, Imports.INCLUDED)) {
            throw new IllegalArgumentException("The entity is no longer in the current ontology");
        }
        annotate(owl, iri, factory.getRDFSLabel(), name, locale);
        annotate(owl, iri, factory.getRDFSComment(), description, locale);
        return JSON.createObjectNode().put("ok", true).put("ontology", turtle(owl));
    }

    static String rename(ObjectNode workspace, List<LabelEdit> edits, Locale locale) throws Exception {
        var owl = StudioObjectReader.ontology(workspace).orElseThrow();
        var factory = owl.getOWLOntologyManager().getOWLDataFactory();
        for (var edit : edits) {
            var iri = IRI.create(edit.iri);
            if (!owl.containsEntityInSignature(iri, Imports.INCLUDED)) {
                throw new IllegalArgumentException("The entity is no longer in the current ontology");
            }
            annotate(owl, iri, factory.getRDFSLabel(), edit.name, locale);
            annotate(owl, iri, factory.getRDFSComment(), edit.description, locale);
        }
        return turtle(owl);
    }

    private static String turtle(OWLOntology owl) throws Exception {
        var bytes = new ByteArrayOutputStream();
        owl.getOWLOntologyManager().saveOntology(owl, new TurtleDocumentFormat(), bytes);
        if (bytes.size() > StudioWorkspace.MAX_BYTES) throw new IllegalArgumentException("The ontology is larger than the workspace limit");
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private static void annotate(OWLOntology owl, IRI iri, OWLAnnotationProperty type, String value, Locale locale) {
        var manager = owl.getOWLOntologyManager();
        var factory = manager.getOWLDataFactory();
        String language = locale.getLanguage();
        manager.removeAxioms(owl, owl.annotationAssertionAxioms(iri).filter(a -> a.getProperty().equals(type)
                && a.getValue().asLiteral().map(v -> v.hasLang(language) || !v.hasLang()).orElse(false))
                .collect(Collectors.toSet()));
        if (!value.isBlank()) manager.addAxiom(owl, factory.getOWLAnnotationAssertionAxiom(type, iri, factory.getOWLLiteral(value, language)));
    }
}

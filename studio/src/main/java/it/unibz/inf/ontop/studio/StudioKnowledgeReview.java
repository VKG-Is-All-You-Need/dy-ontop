package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.hash.Hashing;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.DCTERMS;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.rio.helpers.NTriplesUtil;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Builds an immutable review over one staged workspace. Applying it only adds approved facts. */
final class StudioKnowledgeReview {
    private static final SimpleValueFactory VALUES = SimpleValueFactory.getInstance();
    private static final int MAX_OBJECTS = 32;
    private static final int MAX_LINKS = 40;
    private static final int MAX_EVIDENCE = 64;

    static final class Evidence {
        final IRI iri;
        final String source;
        final String location;
        final String text;

        Evidence(IRI iri, String source, String location, String text) {
            this.iri = iri;
            this.source = source;
            this.location = location;
            this.text = text;
        }
    }

    static final class Term {
        final String iri;
        final String label;
        final List<String> names;
        final Set<String> domain;
        final Set<String> range;

        Term(String iri, String label, List<String> names, Set<String> domain, Set<String> range) {
            this.iri = iri;
            this.label = label;
            this.names = names;
            this.domain = domain;
            this.range = range;
        }
    }

    private static final class Vocabulary {
        final Map<String, Term> types = new LinkedHashMap<>();
        final Map<String, Term> relations = new LinkedHashMap<>();

        Vocabulary(ObjectNode workspace) throws Exception {
            var ontology = StudioObjectReader.ontology(workspace);
            if (ontology.isEmpty()) return;
            var model = ontology.get();
            model.classesInSignature(Imports.INCLUDED).filter(value -> !value.isBuiltIn()).sorted().forEach(type -> {
                String iri = type.getIRI().toString();
                types.put(iri, term(ontology, type.getIRI(), Set.of(), Set.of()));
            });
            model.objectPropertiesInSignature(Imports.INCLUDED).filter(value -> !value.isBuiltIn()).sorted().forEach(property -> {
                var domain = model.axioms(AxiomType.OBJECT_PROPERTY_DOMAIN, Imports.INCLUDED)
                        .filter(axiom -> axiom.getProperty().equals(property) && axiom.getDomain().isNamed())
                        .map(axiom -> axiom.getDomain().asOWLClass().getIRI().toString()).collect(Collectors.toSet());
                var range = model.axioms(AxiomType.OBJECT_PROPERTY_RANGE, Imports.INCLUDED)
                        .filter(axiom -> axiom.getProperty().equals(property) && axiom.getRange().isNamed())
                        .map(axiom -> axiom.getRange().asOWLClass().getIRI().toString()).collect(Collectors.toSet());
                relations.put(property.getIRI().toString(), term(ontology, property.getIRI(), domain, range));
            });
        }

        private static Term term(java.util.Optional<org.semanticweb.owlapi.model.OWLOntology> ontology,
                                 org.semanticweb.owlapi.model.IRI iri, Set<String> domain, Set<String> range) {
            var names = new ArrayList<String>();
            String label = StudioObjectReader.label(ontology, iri.toString());
            names.add(label);
            ontology.orElseThrow().importsClosure().flatMap(model -> model.annotationAssertionAxioms(iri))
                    .filter(axiom -> axiom.getProperty().isLabel()).flatMap(axiom -> axiom.getValue().asLiteral().stream())
                    .map(org.semanticweb.owlapi.model.OWLLiteral::getLiteral).filter(value -> !value.isBlank()).distinct()
                    .filter(value -> !value.equals(label)).sorted().forEach(names::add);
            return new Term(iri.toString(), label, List.copyOf(names), domain, range);
        }
    }

    static final class Choice {
        final String id;
        final String item;
        final String alignment;
        final String evidence;
        final Set<String> requires;
        final Model facts;

        Choice(String id, String item, String alignment, String evidence, Set<String> requires, Model facts) {
            this.id = id;
            this.item = item;
            this.alignment = alignment;
            this.evidence = evidence;
            this.requires = requires;
            this.facts = facts;
        }
    }

    static final class Plan {
        private final ObjectNode staged;
        final List<Choice> choices;
        final List<Evidence> evidence;
        final int sourceSize;
        final boolean limited;
        final String revision;

        Plan(ObjectNode staged, List<Choice> choices, List<Evidence> evidence, int sourceSize, boolean limited) {
            this.staged = staged.deepCopy();
            this.choices = List.copyOf(choices);
            this.evidence = List.copyOf(evidence);
            this.sourceSize = sourceSize;
            this.limited = limited;
            var identity = JSON.createObjectNode();
            var context = staged.deepCopy();
            context.withObjectProperty("documents").remove(List.of("jdbc", "server"));
            identity.set("workspace", context);
            var items = identity.putArray("items");
            choices.forEach(choice -> items.add(choice.id).add(choice.item).add(choice.alignment).add(choice.evidence)
                    .add(choice.facts.toString()));
            revision = Hashing.sha256().hashString(identity.toString(), StandardCharsets.UTF_8).toString();
        }

        ObjectNode preview() {
            var result = JSON.createObjectNode().put("ok", true).put("reviewId", revision)
                    .put("sourceSize", sourceSize).put("limited", limited);
            var items = result.putArray("choices");
            choices.forEach(choice -> {
                var row = items.addObject().put("id", choice.id).put("item", choice.item)
                        .put("alignment", choice.alignment).put("evidence", choice.evidence);
                var needs = row.putArray("requires");
                choice.requires.stream().sorted().forEach(needs::add);
            });
            return result;
        }

        ObjectNode accept(Set<String> selected) throws IOException {
            var known = choices.stream().map(choice -> choice.id).collect(Collectors.toSet());
            if (!known.containsAll(selected)) throw new IllegalArgumentException("Choose entries from this review.");
            var accepted = new LinkedHashModel();
            for (var item : choices) {
                if (selected.contains(item.id) && selected.containsAll(item.requires)) accepted.addAll(item.facts);
            }
            return accepted.isEmpty() ? staged.deepCopy() : StudioSourceFacts.appendReviewed(staged, accepted);
        }
    }

    static Plan documents(ObjectNode base, ObjectNode staged, List<String> files, StudioObjectReader reader,
                          StudioRun trace, String codex) throws Exception {
        var vocabulary = new Vocabulary(staged);
        var snapshot = StudioSourceFacts.snapshot(staged);
        var prior = base == null ? Set.<org.eclipse.rdf4j.model.Resource>of()
                : StudioSourceFacts.snapshot(base).filter(null, StudioSourceFacts.TEXT, null).subjects();
        var source = evidence(snapshot, files).stream().filter(section -> !prior.contains(section.iri)).collect(Collectors.toList());
        var sample = source.stream().limit(MAX_EVIDENCE).collect(Collectors.toList());
        ObjectNode proposed = codex != null && !sample.isEmpty()
                ? StudioDocumentAgent.propose(codex, sample, vocabulary.types.values(), vocabulary.relations.values())
                : local(sample, vocabulary);
        var choices = documentChoices(staged, snapshot, sample, proposed, vocabulary, reader, trace);
        return new Plan(staged, choices, sample, source.size(), source.size() > sample.size());
    }

    static Plan graph(ObjectNode base, StudioGraphSource.Snapshot source) throws Exception {
        var staged = StudioSourceFacts.stageGraph(base, source);
        var vocabulary = new Vocabulary(base);
        var choices = new ArrayList<Choice>();
        var types = new LinkedHashMap<IRI, Set<String>>();
        var prerequisites = new LinkedHashMap<IRI, Set<String>>();
        var sourceIri = VALUES.createIRI(source.sourceIri);
        for (var statement : source.facts.filter(null, RDF.TYPE, null)) {
            if (!(statement.getSubject() instanceof IRI) || !(statement.getObject() instanceof IRI)) continue;
            var subject = (IRI) statement.getSubject();
            var original = (IRI) statement.getObject();
            var target = vocabulary.types.get(original.stringValue());
            if (target == null) {
                target = aligned(vocabulary.types, graphLabel(source.facts, original));
                if (target == null || choices.size() >= MAX_OBJECTS) continue;
                String id = "type:" + (choices.size() + 1);
                var facts = new LinkedHashModel();
                facts.add(subject, RDF.TYPE, VALUES.createIRI(target.iri));
                facts.add(subject, DCTERMS.SOURCE, sourceIri);
                choices.add(new Choice(id, graphLabel(source.facts, subject), target.label,
                        source.name + "\n" + original, Set.of(), facts));
                prerequisites.computeIfAbsent(subject, key -> new HashSet<>()).add(id);
            }
            types.computeIfAbsent(subject, key -> new HashSet<>()).add(target.iri);
        }
        int count = 0;
        for (var statement : source.facts) {
            if (count >= MAX_LINKS) break;
            if (!(statement.getSubject() instanceof IRI) || !(statement.getObject() instanceof IRI)
                    || statement.getPredicate().equals(RDF.TYPE)) continue;
            var from = (IRI) statement.getSubject();
            var to = (IRI) statement.getObject();
            var original = statement.getPredicate();
            var target = aligned(vocabulary.relations, graphLabel(source.facts, original));
            if (target == null || target.iri.equals(original.stringValue()) || !types.containsKey(from) || !types.containsKey(to)
                    || !compatible(target, types.get(from), types.get(to))) continue;
            var needs = new HashSet<>(prerequisites.getOrDefault(from, Set.of()));
            needs.addAll(prerequisites.getOrDefault(to, Set.of()));
            choices.add(new Choice("relation:" + (++count), graphLabel(source.facts, from) + " → " + graphLabel(source.facts, to),
                    target.label, source.name + "\n" + original, Set.copyOf(needs),
                    relationFacts(from, VALUES.createIRI(target.iri), to, sourceIri)));
        }
        var samples = new ArrayList<Evidence>();
        for (var statement : source.facts) {
            if (samples.size() >= 16) break;
            samples.add(new Evidence(sourceIri, source.name, "RDF " + (samples.size() + 1), statement.toString()));
        }
        return new Plan(staged, choices, samples, source.facts.size(), source.truncated);
    }

    private static Term aligned(Map<String, Term> terms, String input) {
        String key = comparison(input);
        var matches = terms.values().stream().filter(term -> term.names.stream().anyMatch(name -> comparison(name).equals(key)))
                .limit(2).collect(Collectors.toList());
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static String graphLabel(Model model, IRI value) {
        String label = string(model, value, RDFS.LABEL);
        return label.isBlank() ? StudioObjectReader.humanize(value.stringValue()) : label;
    }

    private static String comparison(String value) { return normalize(value).replaceAll("[^\\p{L}\\p{N}]", ""); }

    private static List<Evidence> evidence(Model snapshot, List<String> files) {
        var sections = new ArrayList<Evidence>();
        for (var statement : snapshot.filter(null, StudioSourceFacts.TEXT, null)) {
            if (!(statement.getSubject() instanceof IRI) || !(statement.getObject() instanceof Literal)) continue;
            var iri = (IRI) statement.getSubject();
            String source = snapshot.filter(iri, DCTERMS.SOURCE, null).objects().stream()
                    .filter(IRI.class::isInstance).map(IRI.class::cast)
                    .map(value -> string(snapshot, value, StudioSourceFacts.FILE_NAME)).findFirst().orElse("");
            if (source.isBlank() || !files.isEmpty() && !files.contains(source)) continue;
            String location = string(snapshot, iri, StudioSourceFacts.LOCATION);
            if (location.isBlank()) location = string(snapshot, iri, RDFS.LABEL);
            sections.add(new Evidence(iri, source, location, statement.getObject().stringValue()));
        }
        return List.copyOf(sections);
    }

    private static String string(Model graph, IRI subject, IRI predicate) {
        return graph.filter(subject, predicate, null).objects().stream().filter(Literal.class::isInstance)
                .map(Literal.class::cast).map(Literal::getLabel).findFirst().orElse("");
    }

    private static ObjectNode local(List<Evidence> evidence, Vocabulary vocabulary) {
        var result = JSON.createObjectNode();
        var objects = result.putArray("objects");
        var links = result.putArray("links");
        var ids = new LinkedHashMap<String, String>();
        var rules = new LinkedHashMap<Pattern, Term>();
        for (var property : vocabulary.relations.values()) {
            if (property.domain.size() != 1 || property.range.size() != 1
                    || !vocabulary.types.keySet().containsAll(property.domain) || !vocabulary.types.keySet().containsAll(property.range)) continue;
            for (String name : property.names) {
                String space = name.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) ? "\\s*" : "\\s+";
                rules.put(Pattern.compile("^(.+?)" + space + Pattern.quote(name.strip()) + space + "(.+?)$",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), property);
            }
        }
        for (var section : evidence) {
            for (String line : section.text.split("\\R|(?<=[.!?。！？])\\s+")) {
                var quote = line.strip();
                if (quote.length() > 240 || links.size() >= MAX_LINKS || objects.size() >= MAX_OBJECTS - 1) continue;
                String sentence = quote.replaceFirst("[.!?。！？]+$", "");
                for (var rule : rules.entrySet()) {
                    var match = rule.getKey().matcher(sentence);
                    if (!match.matches() || !plausible(match.group(1)) || !plausible(match.group(2))) continue;
                    var property = rule.getValue();
                    String from = localObject(ids, objects, match.group(1), property.domain.iterator().next(), section, quote);
                    String to = localObject(ids, objects, match.group(2), property.range.iterator().next(), section, quote);
                    links.addObject().put("from", from).put("to", to).put("propertyIri", property.iri)
                            .put("evidence", section.iri.stringValue()).put("quote", quote);
                    break;
                }
            }
        }
        return result;
    }

    private static String localObject(Map<String, String> ids, com.fasterxml.jackson.databind.node.ArrayNode objects,
                                      String label, String type, Evidence section, String quote) {
        return ids.computeIfAbsent(type + "\n" + normalize(label), key -> {
            String id = "object-" + (ids.size() + 1);
            objects.addObject().put("id", id).put("label", label.strip()).put("classIri", type)
                    .put("evidence", section.iri.stringValue()).put("quote", quote);
            return id;
        });
    }

    private static boolean plausible(String value) {
        var text = value.strip();
        return !text.isEmpty() && text.length() <= 90 && text.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} .&/_()'-]*")
                && (Character.isUpperCase(text.codePointAt(0)) || Character.isDigit(text.codePointAt(0))
                    || Character.UnicodeScript.of(text.codePointAt(0)) == Character.UnicodeScript.HAN)
                && !text.matches("(?iu)(if|when|unless|where|never|do not|not|verify|check|confirm)\\b.*");
    }

    private static List<Choice> documentChoices(ObjectNode staged, Model snapshot, List<Evidence> evidence,
                                                ObjectNode proposed, Vocabulary vocabulary, StudioObjectReader reader,
                                                StudioRun trace) throws Exception {
        var sections = evidence.stream().collect(Collectors.toMap(part -> part.iri.stringValue(), part -> part));
        var byId = new LinkedHashMap<String, JsonNode>();
        for (var item : proposed.path("objects")) {
            var id = item.path("id").asText();
            if (byId.size() >= MAX_OBJECTS) break;
            if (id.matches("[a-zA-Z0-9_-]{1,40}") && item.path("label").asText().strip().length() <= 120
                    && !item.path("label").asText().isBlank() && vocabulary.types.containsKey(item.path("classIri").asText())
                    && justified(item, sections) && normalize(item.path("quote").asText()).contains(normalize(item.path("label").asText()))) {
                byId.putIfAbsent(id, item);
            }
        }
        var existing = matches(staged, snapshot, byId, reader, trace);
        var ids = new LinkedHashMap<String, IRI>();
        var choices = new ArrayList<Choice>();
        for (var entry : byId.entrySet()) {
            var item = entry.getValue();
            String id = entry.getKey();
            String label = item.path("label").asText().strip();
            String type = item.path("classIri").asText();
            var matches = existing.getOrDefault(id, Set.of());
            if (matches.size() > 1) continue; // An ambiguous name requires a more specific source identifier.
            var resource = matches.stream().findFirst().orElseGet(() -> VALUES.createIRI(StudioSourceFacts.NS + "object/"
                    + Hashing.sha256().hashString(type + "\n" + normalize(label), StandardCharsets.UTF_8)));
            ids.put(id, resource);
            var facts = new LinkedHashModel();
            if (matches.isEmpty()) {
                facts.add(resource, RDF.TYPE, VALUES.createIRI(type));
                facts.add(resource, RDFS.LABEL, VALUES.createLiteral(label));
            }
            var part = sections.get(item.path("evidence").asText());
            facts.add(resource, DCTERMS.SOURCE, part.iri);
            choices.add(new Choice("object:" + id, label, vocabulary.types.get(type).label + " · " + resource.stringValue(),
                    citation(part, item), Set.of(), facts));
        }
        int count = 0;
        for (var link : proposed.path("links")) {
            String from = link.path("from").asText();
            String to = link.path("to").asText();
            var property = vocabulary.relations.get(link.path("propertyIri").asText());
            if (count >= MAX_LINKS) break;
            if (property == null || !ids.containsKey(from) || !ids.containsKey(to) || !justified(link, sections)
                    || !compatible(property, Set.of(byId.get(from).path("classIri").asText()), Set.of(byId.get(to).path("classIri").asText()))) continue;
            String quote = normalize(link.path("quote").asText());
            if (!quote.contains(normalize(byId.get(from).path("label").asText()))
                    || !quote.contains(normalize(byId.get(to).path("label").asText()))) continue;
            var part = sections.get(link.path("evidence").asText());
            var facts = relationFacts(ids.get(from), VALUES.createIRI(property.iri), ids.get(to), part.iri);
            var requires = new HashSet<>(List.of("object:" + from, "object:" + to));
            choices.add(new Choice("relation:" + (++count), byId.get(from).path("label").asText() + " → "
                    + byId.get(to).path("label").asText(), property.label, citation(part, link), Set.copyOf(requires), facts));
        }
        return choices;
    }

    private static Map<String, Set<IRI>> matches(ObjectNode workspace, Model snapshot, Map<String, JsonNode> candidates,
                                                 StudioObjectReader reader, StudioRun trace) throws Exception {
        var existing = new LinkedHashMap<String, Set<IRI>>();
        for (var entry : candidates.entrySet()) {
            String name = normalize(entry.getValue().path("label").asText());
            var type = VALUES.createIRI(entry.getValue().path("classIri").asText());
            var matches = new HashSet<IRI>();
            snapshot.filter(null, RDF.TYPE, type).subjects().stream().filter(IRI.class::isInstance).map(IRI.class::cast)
                    .filter(value -> normalize(string(snapshot, value, RDFS.LABEL)).equals(name)).forEach(matches::add);
            existing.put(entry.getKey(), matches);
        }
        var mapping = workspace.path("documents").path("mapping").asText();
        if (reader == null || candidates.isEmpty() || mapping.isBlank()
                || mapping.equals("[MappingDeclaration] @collection [[\n]]\n")) return existing;
        var rows = new StringBuilder();
        for (var entry : candidates.entrySet()) {
            var item = entry.getValue();
            rows.append("(").append(literal(entry.getKey())).append(" ").append(literal(item.path("label").asText().strip()
                    .toLowerCase(Locale.ROOT))).append(" ").append(StudioObjectReader.term(item.path("classIri").asText())).append(") ");
        }
        String title = workspace.path("business").path("titleProperty").asText();
        String labels = StudioObjectReader.term(RDFS.LABEL.stringValue()) + (title.isBlank() || title.equals(RDFS.LABEL.stringValue())
                ? "" : " " + StudioObjectReader.term(title));
        var query = "SELECT DISTINCT ?key ?object WHERE { VALUES (?key ?name ?type) { " + rows
                + " } VALUES ?label { " + labels + " } ?object a ?type ; ?label ?title . "
                + "FILTER(isIRI(?object) && LCASE(STR(?title)) = ?name) } LIMIT 100";
        for (var row : reader.query(workspace, query, trace)) {
            var matches = existing.get(StudioObjectReader.value(row, 0));
            if (matches != null) matches.add(VALUES.createIRI(StudioObjectReader.value(row, 1)));
        }
        return existing;
    }

    private static String literal(String value) { return NTriplesUtil.toNTriplesString(VALUES.createLiteral(value)); }

    private static boolean justified(JsonNode item, Map<String, Evidence> sections) {
        var part = sections.get(item.path("evidence").asText());
        var quote = normalize(item.path("quote").asText());
        return part != null && !quote.isBlank() && quote.length() <= 320 && normalize(part.text).contains(quote);
    }

    private static String citation(Evidence part, JsonNode item) {
        return part.source + " · " + part.location + "\n" + item.path("quote").asText().strip();
    }

    private static boolean compatible(Term property, Set<String> from, Set<String> to) {
        return from.containsAll(property.domain) && to.containsAll(property.range);
    }

    private static Model relationFacts(IRI from, IRI property, IRI to, IRI evidence) {
        var model = new LinkedHashModel();
        model.add(from, property, to);
        var claim = VALUES.createIRI(StudioSourceFacts.NS + "claim/" + Hashing.sha256()
                .hashString(from + "\n" + property + "\n" + to + "\n" + evidence, StandardCharsets.UTF_8));
        model.add(claim, RDF.TYPE, RDF.STATEMENT);
        model.add(claim, RDF.SUBJECT, from);
        model.add(claim, RDF.PREDICATE, property);
        model.add(claim, RDF.OBJECT, to);
        model.add(claim, DCTERMS.SOURCE, evidence);
        return model;
    }

    private static String normalize(String value) {
        return value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}

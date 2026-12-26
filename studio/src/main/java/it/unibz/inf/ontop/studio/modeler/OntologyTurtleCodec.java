package it.unibz.inf.ontop.studio.modeler;

import it.unibz.inf.ontop.studio.StudioSourceSupport;
import org.eclipse.rdf4j.model.BNode;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Namespace;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.OWL;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDF4J;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.repository.sail.SailRepositoryConnection;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.RDFParser;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.rio.WriterConfig;
import org.eclipse.rdf4j.rio.helpers.BasicParserSettings;
import org.eclipse.rdf4j.rio.helpers.BasicWriterSettings;
import org.eclipse.rdf4j.rio.helpers.NTriplesUtil;
import org.eclipse.rdf4j.rio.helpers.StatementCollector;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.eclipse.rdf4j.sail.shacl.ShaclSail;
import org.semanticweb.owlapi.formats.PrefixDocumentFormat;
import org.semanticweb.owlapi.formats.TurtleDocumentFormat;
import org.semanticweb.owlapi.model.OWLDocumentFormat;
import org.semanticweb.owlapi.model.OWLOntology;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lossless Turtle codec for ontology.ttl and shapes.ttl.
 * Uses compile-scope rdf4j-rio-api (Rio) + OWLAPI 5.5.1 + lexical top-level span patching
 * so manual # comments, @prefix headers, and unmodified axioms remain byte-for-byte intact.
 */
public final class OntologyTurtleCodec {
    public static final String CONCEPT_KIND_IRI = "https://example.org/dy-ontop/model#conceptKind";
    public static final String REIFIED_RELATION_VALUE = "REIFIED_RELATION";
    public static final String DEFAULT_MODEL_BASE = "https://example.org/dy-ontop/model/";
    private static final String BASE_URI = "https://example.org/dy-ontop/base/";
    private static final SimpleValueFactory VF = SimpleValueFactory.getInstance();

    private static final Pattern PREFIX_DIRECTIVE_RE = Pattern.compile(
            "^\\s*(?:@prefix|PREFIX)\\s+([A-Za-z0-9_-]*):\\s*<([^>]+)>\\s*\\.?\\s*(?:#.*)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BASE_DIRECTIVE_RE = Pattern.compile(
            "^\\s*(?:@base|BASE)\\s+<([^>]+)>\\s*\\.?\\s*(?:#.*)?$",
            Pattern.CASE_INSENSITIVE);

    private OntologyTurtleCodec() {}

    public static final class SubjectSpan {
        public final String subjectIri;
        public final int commentStart;
        public final int statementStart;
        public final int endOffset;

        public SubjectSpan(String subjectIri, int commentStart, int statementStart, int endOffset) {
            this.subjectIri = subjectIri;
            this.commentStart = commentStart;
            this.statementStart = statementStart;
            this.endOffset = endOffset;
        }
    }

    public static final class TurtleSpanIndex {
        public final int headerCommentEnd;
        public final int prefixHeaderEnd;
        public final String baseIri;
        public final Map<String, String> prefixes;
        public final List<SubjectSpan> spans;

        TurtleSpanIndex(int headerCommentEnd, int prefixHeaderEnd, String baseIri,
                        Map<String, String> prefixes, List<SubjectSpan> spans) {
            this.headerCommentEnd = headerCommentEnd;
            this.prefixHeaderEnd = prefixHeaderEnd;
            this.baseIri = baseIri;
            this.prefixes = prefixes;
            this.spans = spans;
        }
    }

    public static final class ParsedOntology {
        public final String sourceText;
        public final Optional<OWLOntology> owl;
        public final Model rdfModel;
        public final Map<String, String> prefixes;
        public final TurtleSpanIndex spanIndex;

        ParsedOntology(String sourceText, Optional<OWLOntology> owl, Model rdfModel,
                       Map<String, String> prefixes, TurtleSpanIndex spanIndex) {
            this.sourceText = sourceText;
            this.owl = owl;
            this.rdfModel = rdfModel;
            this.prefixes = prefixes;
            this.spanIndex = spanIndex;
        }
    }

    public static final class AttributeSpec {
        public String propertyIri;
        public String label;
        public String description;
        public String datatypeIri;
        public Integer minCount;
        public Integer maxCount;
        public Double minInclusive;
        public Double maxInclusive;
        public Integer minLength;
        public Integer maxLength;
        public List<String> inValues = new ArrayList<>();
        public String message;
        public String pattern;
    }

    public static final class RoleSpec {
        public String propertyIri;
        public String label;
        public String description;
        public String targetClassIri;
        public Integer minCount;
        public Integer maxCount;
    }

    public static final class ModelEditOp {
        public enum Kind {
            UPSERT_CLASS,
            REMOVE_CLASS,
            UPSERT_OBJECT_PROPERTY,
            REMOVE_OBJECT_PROPERTY,
            UPSERT_DATA_PROPERTY,
            REMOVE_DATA_PROPERTY
        }

        public Kind kind;
        public String iri;
        public String nodeKind; // ENTITY_CLASS | REIFIED_RELATION_CLASS
        public String label;
        public String description;
        public List<String> superClassIris = new ArrayList<>();
        public List<AttributeSpec> attributes = new ArrayList<>();
        public List<RoleSpec> participantRoles = new ArrayList<>();
        public String domainIri;
        public String rangeIri;
        public boolean reifiedRole;
        public Integer minCount;
        public Integer maxCount;
    }

    public static final class ShapePropertySpec {
        public String pathIri;
        public String datatypeIri;
        public String classIri;
        public Integer minCount;
        public Integer maxCount;
        public Double minInclusive;
        public Double maxInclusive;
        public Integer minLength;
        public Integer maxLength;
        public List<String> inValues = new ArrayList<>();
        public String message;
        public String pattern;
    }

    public static final class ShapeEditOp {
        public enum Kind { UPSERT_SHAPE, REMOVE_SHAPE }

        public Kind kind;
        public String targetClassIri;
        public String shapeIri;
        public List<ShapePropertySpec> properties = new ArrayList<>();
    }

    public static final class PatchResult {
        public final String turtle;
        public final boolean reformattedFallback;

        PatchResult(String turtle, boolean reformattedFallback) {
            this.turtle = turtle;
            this.reformattedFallback = reformattedFallback;
        }
    }

    private static final class TextReplacement {
        final int start;
        final int end;
        final String text;

        TextReplacement(int start, int end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    public static ParsedOntology parseOntology(String turtleText) throws Exception {
        String text = turtleText == null ? "" : turtleText;
        Model model = parseRdfModel(text);
        Optional<OWLOntology> owl = StudioSourceSupport.parseOwlOntology(text);
        TurtleSpanIndex spanIndex = indexTurtle(text);

        Map<String, String> prefixes = new LinkedHashMap<>();
        // 1. Lexical prefixes preserve exact declaration order
        prefixes.putAll(spanIndex.prefixes);
        // 2. RDF4J namespaces fill any remaining
        for (Namespace ns : model.getNamespaces()) {
            prefixes.putIfAbsent(ns.getPrefix(), ns.getName());
        }
        // 3. OWLAPI PrefixDocumentFormat fills any remaining (e.g. OWL/RDF imports)
        if (owl.isPresent()) {
            OWLDocumentFormat fmt = owl.get().getOWLOntologyManager().getOntologyFormat(owl.get());
            if (fmt instanceof PrefixDocumentFormat) {
                PrefixDocumentFormat pfmt = (PrefixDocumentFormat) fmt;
                for (Map.Entry<String, String> entry : pfmt.getPrefixName2PrefixMap().entrySet()) {
                    String k = entry.getKey();
                    if (k.endsWith(":")) k = k.substring(0, k.length() - 1);
                    prefixes.putIfAbsent(k, entry.getValue());
                }
            }
        }
        return new ParsedOntology(text, owl, model, prefixes, spanIndex);
    }

    public static Model parseRdfModel(String turtleText) throws Exception {
        Model model = new LinkedHashModel();
        if (turtleText == null || turtleText.isBlank()) {
            return model;
        }
        RDFParser parser = Rio.createParser(RDFFormat.TURTLE);
        parser.getParserConfig().set(BasicParserSettings.PRESERVE_BNODE_IDS, true);
        parser.setRDFHandler(new StatementCollector(model));
        parser.parse(new StringReader(turtleText), BASE_URI);
        return model;
    }

    public static PatchResult applyOntologyOperations(String baseTurtle, List<ModelEditOp> ops, Locale locale)
            throws Exception {
        String source = baseTurtle == null ? "" : baseTurtle;
        if (ops == null || ops.isEmpty()) {
            return new PatchResult(source, false);
        }
        String lang = locale == null ? "en" : locale.getLanguage();
        if (lang == null || lang.isBlank()) lang = "en";

        ParsedOntology parsed = parseOntology(source);
        Model working = new LinkedHashModel(parsed.rdfModel);
        Map<String, String> prefixes = new LinkedHashMap<>(parsed.prefixes);
        Set<String> touchedSubjects = new LinkedHashSet<>();
        Set<String> removedSubjects = new LinkedHashSet<>();
        Map<String, String> neededPrefixes = new LinkedHashMap<>();
        boolean fallbackNeeded = false;

        // Track which subjects appear in top-level spans vs embedded blank nodes
        Map<String, List<SubjectSpan>> spansBySubject = new LinkedHashMap<>();
        for (SubjectSpan span : parsed.spanIndex.spans) {
            spansBySubject.computeIfAbsent(span.subjectIri, k -> new ArrayList<>()).add(span);
        }

        for (ModelEditOp op : ops) {
            if (op == null || op.kind == null) continue;
            switch (op.kind) {
                case UPSERT_CLASS: {
                    String classIriStr = requireIri(op.iri, "Class IRI");
                    IRI classIri = VF.createIRI(classIriStr);
                    boolean reified = REIFIED_RELATION_VALUE.equals(op.nodeKind)
                            || "REIFIED_RELATION_CLASS".equals(op.nodeKind);
                    ensurePrefix(prefixes, neededPrefixes, OWL.PREFIX, OWL.NAMESPACE);
                    ensurePrefix(prefixes, neededPrefixes, RDFS.PREFIX, RDFS.NAMESPACE);
                    if (reified) {
                        ensurePrefix(prefixes, neededPrefixes, "dy", "https://example.org/dy-ontop/model#");
                    }
                    // Preserve any existing axioms on this class not overwritten by the form
                    working.add(classIri, RDF.TYPE, OWL.CLASS);
                    replaceLabelAndComment(working, classIri, op.label, op.description, lang);

                    // conceptKind annotation
                    IRI kindPred = VF.createIRI(CONCEPT_KIND_IRI);
                    working.remove(classIri, kindPred, null);
                    if (reified) {
                        working.add(classIri, kindPred, VF.createLiteral(REIFIED_RELATION_VALUE));
                    }

                    // Named superClasses
                    if (op.superClassIris != null) {
                        Set<Statement> toRemove = new LinkedHashSet<>();
                        for (Statement st : working.filter(classIri, RDFS.SUBCLASSOF, null)) {
                            if (st.getObject() instanceof IRI) {
                                toRemove.add(st);
                            }
                        }
                        working.removeAll(toRemove);
                        for (String sup : op.superClassIris) {
                            if (sup == null || sup.isBlank()) continue;
                            String supClean = requireIri(sup, "Superclass IRI");
                            working.add(classIri, RDFS.SUBCLASSOF, VF.createIRI(supClean));
                        }
                    }
                    touchedSubjects.add(classIriStr);
                    removedSubjects.remove(classIriStr);

                    // Upsert owned attributes (DatatypeProperty + OWL2 cardinality restriction)
                    if (op.attributes != null && !op.attributes.isEmpty()) {
                        ensurePrefix(prefixes, neededPrefixes, XSD.PREFIX, XSD.NAMESPACE);
                        for (AttributeSpec attr : op.attributes) {
                            if (attr == null || attr.propertyIri == null || attr.propertyIri.isBlank()) continue;
                            String propIriStr = requireIri(attr.propertyIri, "Data property IRI");
                            IRI propIri = VF.createIRI(propIriStr);
                            working.add(propIri, RDF.TYPE, OWL.DATATYPEPROPERTY);
                            working.remove(propIri, RDFS.DOMAIN, null);
                            working.add(propIri, RDFS.DOMAIN, classIri);
                            String dtStr = (attr.datatypeIri == null || attr.datatypeIri.isBlank())
                                    ? XSD.STRING.stringValue()
                                    : requireIri(attr.datatypeIri, "Datatype IRI");
                            working.remove(propIri, RDFS.RANGE, null);
                            working.add(propIri, RDFS.RANGE, VF.createIRI(dtStr));
                            replaceLabelAndComment(working, propIri, attr.label, attr.description, lang);
                            upsertCardinalityRestriction(working, classIri, propIri, VF.createIRI(dtStr),
                                    false, attr.minCount, attr.maxCount);
                            touchedSubjects.add(propIriStr);
                            removedSubjects.remove(propIriStr);
                        }
                    }

                    // Upsert participant roles for N-ary reified relation classes
                    if (op.participantRoles != null && !op.participantRoles.isEmpty()) {
                        ensurePrefix(prefixes, neededPrefixes, XSD.PREFIX, XSD.NAMESPACE);
                        for (RoleSpec role : op.participantRoles) {
                            if (role == null || role.propertyIri == null || role.propertyIri.isBlank()) continue;
                            String roleIriStr = requireIri(role.propertyIri, "Role property IRI");
                            String targetStr = requireIri(role.targetClassIri, "Role target class IRI");
                            IRI roleIri = VF.createIRI(roleIriStr);
                            IRI targetIri = VF.createIRI(targetStr);
                            working.add(roleIri, RDF.TYPE, OWL.OBJECTPROPERTY);
                            working.remove(roleIri, RDFS.DOMAIN, null);
                            working.add(roleIri, RDFS.DOMAIN, classIri);
                            working.remove(roleIri, RDFS.RANGE, null);
                            working.add(roleIri, RDFS.RANGE, targetIri);
                            replaceLabelAndComment(working, roleIri, role.label, role.description, lang);
                            upsertCardinalityRestriction(working, classIri, roleIri, targetIri,
                                    true, role.minCount, role.maxCount);
                            touchedSubjects.add(roleIriStr);
                            removedSubjects.remove(roleIriStr);
                        }
                    }
                    break;
                }
                case REMOVE_CLASS: {
                    String classIriStr = requireIri(op.iri, "Class IRI");
                    IRI classIri = VF.createIRI(classIriStr);
                    removeSubjectAndOwnedBNodes(working, classIri);
                    removedSubjects.add(classIriStr);
                    touchedSubjects.remove(classIriStr);
                    // Remove restrictions or subClassOf references targeting this class on other classes
                    for (Statement st : new ArrayList<>(working.filter(null, RDFS.SUBCLASSOF, classIri))) {
                        working.remove(st);
                        if (st.getSubject() instanceof IRI) {
                            touchedSubjects.add(st.getSubject().stringValue());
                        }
                    }
                    break;
                }
                case UPSERT_OBJECT_PROPERTY: {
                    String propIriStr = requireIri(op.iri, "Object property IRI");
                    IRI propIri = VF.createIRI(propIriStr);
                    ensurePrefix(prefixes, neededPrefixes, OWL.PREFIX, OWL.NAMESPACE);
                    ensurePrefix(prefixes, neededPrefixes, RDFS.PREFIX, RDFS.NAMESPACE);
                    working.add(propIri, RDF.TYPE, OWL.OBJECTPROPERTY);
                    replaceLabelAndComment(working, propIri, op.label, op.description, lang);
                    if (op.domainIri != null && !op.domainIri.isBlank()) {
                        IRI domain = VF.createIRI(requireIri(op.domainIri, "Domain class IRI"));
                        working.remove(propIri, RDFS.DOMAIN, null);
                        working.add(propIri, RDFS.DOMAIN, domain);
                        if (op.rangeIri != null && !op.rangeIri.isBlank()) {
                            IRI range = VF.createIRI(requireIri(op.rangeIri, "Range class IRI"));
                            working.remove(propIri, RDFS.RANGE, null);
                            working.add(propIri, RDFS.RANGE, range);
                            if (op.minCount != null || op.maxCount != null) {
                                ensurePrefix(prefixes, neededPrefixes, XSD.PREFIX, XSD.NAMESPACE);
                                upsertCardinalityRestriction(working, domain, propIri, range,
                                        true, op.minCount, op.maxCount);
                                touchedSubjects.add(domain.stringValue());
                            }
                        }
                    } else if (op.rangeIri != null && !op.rangeIri.isBlank()) {
                        working.remove(propIri, RDFS.RANGE, null);
                        working.add(propIri, RDFS.RANGE, VF.createIRI(requireIri(op.rangeIri, "Range class IRI")));
                    }
                    touchedSubjects.add(propIriStr);
                    removedSubjects.remove(propIriStr);
                    break;
                }
                case REMOVE_OBJECT_PROPERTY: {
                    String propIriStr = requireIri(op.iri, "Object property IRI");
                    IRI propIri = VF.createIRI(propIriStr);
                    removeSubjectAndOwnedBNodes(working, propIri);
                    removedSubjects.add(propIriStr);
                    touchedSubjects.remove(propIriStr);
                    cleanupRestrictionsForProperty(working, propIri, touchedSubjects);
                    break;
                }
                case UPSERT_DATA_PROPERTY: {
                    String propIriStr = requireIri(op.iri, "Data property IRI");
                    IRI propIri = VF.createIRI(propIriStr);
                    ensurePrefix(prefixes, neededPrefixes, OWL.PREFIX, OWL.NAMESPACE);
                    ensurePrefix(prefixes, neededPrefixes, RDFS.PREFIX, RDFS.NAMESPACE);
                    ensurePrefix(prefixes, neededPrefixes, XSD.PREFIX, XSD.NAMESPACE);
                    working.add(propIri, RDF.TYPE, OWL.DATATYPEPROPERTY);
                    replaceLabelAndComment(working, propIri, op.label, op.description, lang);
                    if (op.domainIri != null && !op.domainIri.isBlank()) {
                        IRI domain = VF.createIRI(requireIri(op.domainIri, "Domain class IRI"));
                        working.remove(propIri, RDFS.DOMAIN, null);
                        working.add(propIri, RDFS.DOMAIN, domain);
                        String dtStr = (op.rangeIri == null || op.rangeIri.isBlank())
                                ? XSD.STRING.stringValue()
                                : requireIri(op.rangeIri, "Datatype IRI");
                        IRI dt = VF.createIRI(dtStr);
                        working.remove(propIri, RDFS.RANGE, null);
                        working.add(propIri, RDFS.RANGE, dt);
                        if (op.minCount != null || op.maxCount != null) {
                            upsertCardinalityRestriction(working, domain, propIri, dt,
                                    false, op.minCount, op.maxCount);
                            touchedSubjects.add(domain.stringValue());
                        }
                    } else if (op.rangeIri != null && !op.rangeIri.isBlank()) {
                        working.remove(propIri, RDFS.RANGE, null);
                        working.add(propIri, RDFS.RANGE, VF.createIRI(requireIri(op.rangeIri, "Datatype IRI")));
                    }
                    touchedSubjects.add(propIriStr);
                    removedSubjects.remove(propIriStr);
                    break;
                }
                case REMOVE_DATA_PROPERTY: {
                    String propIriStr = requireIri(op.iri, "Data property IRI");
                    IRI propIri = VF.createIRI(propIriStr);
                    removeSubjectAndOwnedBNodes(working, propIri);
                    removedSubjects.add(propIriStr);
                    touchedSubjects.remove(propIriStr);
                    cleanupRestrictionsForProperty(working, propIri, touchedSubjects);
                    break;
                }
            }
        }

        // Check if any touched/removed subject appears inside another subject's non-isolated span.
        Set<String> allChanged = new LinkedHashSet<>();
        allChanged.addAll(touchedSubjects);
        allChanged.addAll(removedSubjects);
        for (String iriStr : allChanged) {
            boolean existedBefore = parsed.rdfModel.contains(VF.createIRI(iriStr), null, null);
            boolean hasTopLevelSpan = spansBySubject.containsKey(iriStr);
            if (existedBefore && !hasTopLevelSpan) {
                fallbackNeeded = true;
                break;
            }
            if (spansBySubject.containsKey(iriStr) && spansBySubject.get(iriStr).size() > 1) {
                // Multiple non-contiguous spans for the same subject can still be patched cleanly
                // by replacing the first statementStart..endOffset and removing the remaining statement spans.
            }
        }

        if (fallbackNeeded) {
            String headerComments = extractLeadingComments(source);
            String rendered = writeTurtleWithRio(working, prefixes);
            String combined = headerComments.isEmpty() ? rendered : headerComments + "\n" + rendered;
            verifyOntologyRoundTrip(combined);
            return new PatchResult(combined, true);
        }

        String patched = applySubjectSpanPatches(
                source, parsed.spanIndex, spansBySubject, prefixes, neededPrefixes,
                working, touchedSubjects, removedSubjects);
        verifyOntologyRoundTrip(patched);
        return new PatchResult(patched, false);
    }

    public static PatchResult applyShaclOperations(String baseShapesTurtle, List<ShapeEditOp> ops) throws Exception {
        String source = baseShapesTurtle == null ? "" : baseShapesTurtle;
        if (ops == null || ops.isEmpty()) {
            return new PatchResult(source, false);
        }
        Model model = parseRdfModel(source);
        TurtleSpanIndex spanIndex = indexTurtle(source);
        Map<String, String> prefixes = new LinkedHashMap<>(spanIndex.prefixes);
        for (Namespace ns : model.getNamespaces()) {
            prefixes.putIfAbsent(ns.getPrefix(), ns.getName());
        }
        Map<String, String> neededPrefixes = new LinkedHashMap<>();
        ensurePrefix(prefixes, neededPrefixes, SHACL.PREFIX, SHACL.NAMESPACE);
        ensurePrefix(prefixes, neededPrefixes, XSD.PREFIX, XSD.NAMESPACE);

        Map<String, List<SubjectSpan>> spansBySubject = new LinkedHashMap<>();
        for (SubjectSpan span : spanIndex.spans) {
            spansBySubject.computeIfAbsent(span.subjectIri, k -> new ArrayList<>()).add(span);
        }

        // Index existing NodeShape IRIs by sh:targetClass
        Map<String, IRI> shapeByTarget = new LinkedHashMap<>();
        for (Statement st : model.filter(null, SHACL.TARGET_CLASS, null)) {
            if (st.getSubject() instanceof IRI && st.getObject() instanceof IRI) {
                shapeByTarget.put(st.getObject().stringValue(), (IRI) st.getSubject());
            }
        }

        Set<String> touchedShapes = new LinkedHashSet<>();
        Set<String> removedShapes = new LinkedHashSet<>();
        boolean fallbackNeeded = false;

        for (ShapeEditOp op : ops) {
            if (op == null || op.kind == null) continue;
            String targetIriStr = op.targetClassIri == null ? "" : op.targetClassIri.strip();
            IRI existingShape = targetIriStr.isEmpty() ? null : shapeByTarget.get(targetIriStr);
            if (op.shapeIri != null && !op.shapeIri.isBlank() && existingShape == null) {
                existingShape = VF.createIRI(requireIri(op.shapeIri, "Shape IRI"));
            }
            if (op.kind == ShapeEditOp.Kind.REMOVE_SHAPE) {
                if (existingShape != null) {
                    String sIri = existingShape.stringValue();
                    if (!spansBySubject.containsKey(sIri) && model.contains(existingShape, null, null)) {
                        fallbackNeeded = true;
                    }
                    removeSubjectAndOwnedBNodes(model, existingShape);
                    removedShapes.add(sIri);
                    touchedShapes.remove(sIri);
                }
                continue;
            }
            String cleanTarget = requireIri(targetIriStr, "SHACL targetClass IRI");
            IRI targetClass = VF.createIRI(cleanTarget);
            IRI shapeIri = existingShape != null ? existingShape : VF.createIRI(defaultShapeIri(cleanTarget));
            String shapeIriStr = shapeIri.stringValue();
            if (model.contains(shapeIri, null, null) && !spansBySubject.containsKey(shapeIriStr)) {
                fallbackNeeded = true;
            }

            // Keep non-managed shape triples (e.g. sh:sparql, sh:closed, custom annotations) intact!
            List<Statement> oldPropStmts = new ArrayList<>(model.filter(shapeIri, SHACL.PROPERTY, null));
            for (Statement st : oldPropStmts) {
                Value obj = st.getObject();
                model.remove(st);
                if (obj instanceof Resource) {
                    removeSubjectAndOwnedBNodes(model, (Resource) obj);
                }
            }
            if (op.properties == null || op.properties.isEmpty()) {
                // If shape has only type + targetClass left, remove it cleanly
                boolean hasCustom = false;
                for (Statement st : model.filter(shapeIri, null, null)) {
                    if (!st.getPredicate().equals(RDF.TYPE) && !st.getPredicate().equals(SHACL.TARGET_CLASS)) {
                        hasCustom = true;
                        break;
                    }
                }
                if (!hasCustom) {
                    removeSubjectAndOwnedBNodes(model, shapeIri);
                    removedShapes.add(shapeIriStr);
                    touchedShapes.remove(shapeIriStr);
                    continue;
                }
            }
            model.add(shapeIri, RDF.TYPE, SHACL.NODE_SHAPE);
            model.add(shapeIri, SHACL.TARGET_CLASS, targetClass);
            if (op.properties != null) {
                for (int i = 0; i < op.properties.size(); i++) {
                    ShapePropertySpec prop = op.properties.get(i);
                    if (prop == null || prop.pathIri == null || prop.pathIri.isBlank()) continue;
                    BNode pNode = VF.createBNode("p_" + Math.abs(shapeIriStr.hashCode()) + "_" + i + "_" + System.nanoTime());
                    model.add(shapeIri, SHACL.PROPERTY, pNode);
                    model.add(pNode, SHACL.PATH, VF.createIRI(requireIri(prop.pathIri, "SHACL sh:path IRI")));
                    if (prop.minCount != null) {
                        model.add(pNode, SHACL.MIN_COUNT, VF.createLiteral(Integer.toString(prop.minCount.intValue()), XSD.INTEGER));
                    }
                    if (prop.maxCount != null) {
                        model.add(pNode, SHACL.MAX_COUNT, VF.createLiteral(Integer.toString(prop.maxCount.intValue()), XSD.INTEGER));
                    }
                    if (prop.datatypeIri != null && !prop.datatypeIri.isBlank()) {
                        model.add(pNode, SHACL.DATATYPE, VF.createIRI(requireIri(prop.datatypeIri, "SHACL sh:datatype IRI")));
                    }
                    if (prop.classIri != null && !prop.classIri.isBlank()) {
                        model.add(pNode, SHACL.CLASS, VF.createIRI(requireIri(prop.classIri, "SHACL sh:class IRI")));
                    }
                    if (prop.minInclusive != null && Double.isFinite(prop.minInclusive)) {
                        model.add(pNode, SHACL.MIN_INCLUSIVE, VF.createLiteral(prop.minInclusive.doubleValue()));
                    }
                    if (prop.maxInclusive != null && Double.isFinite(prop.maxInclusive)) {
                        model.add(pNode, SHACL.MAX_INCLUSIVE, VF.createLiteral(prop.maxInclusive.doubleValue()));
                    }
                    if (prop.pattern != null && !prop.pattern.isBlank()) {
                        model.add(pNode, SHACL.PATTERN, VF.createLiteral(prop.pattern));
                    }
                    if (prop.minLength != null && prop.minLength >= 0) {
                        model.add(pNode, SHACL.MIN_LENGTH, VF.createLiteral(Integer.toString(prop.minLength.intValue()), XSD.INTEGER));
                    }
                    if (prop.maxLength != null && prop.maxLength >= 0) {
                        model.add(pNode, SHACL.MAX_LENGTH, VF.createLiteral(Integer.toString(prop.maxLength.intValue()), XSD.INTEGER));
                    }
                    if (prop.inValues != null && !prop.inValues.isEmpty()) {
                        List<Value> items = new ArrayList<>();
                        for (String raw : prop.inValues) {
                            if (raw != null && !raw.isBlank()) {
                                items.add(VF.createLiteral(raw.strip()));
                            }
                        }
                        if (!items.isEmpty()) {
                            BNode head = VF.createBNode("in_" + Math.abs(shapeIriStr.hashCode()) + "_" + i + "_0_" + System.nanoTime());
                            org.eclipse.rdf4j.model.util.RDFCollections.asRDF(items, head, model);
                            model.add(pNode, SHACL.IN, head);
                        }
                    }
                    if (prop.message != null && !prop.message.isBlank()) {
                        model.add(pNode, SHACL.MESSAGE, VF.createLiteral(prop.message.strip()));
                    }
                }
            }
            touchedShapes.add(shapeIriStr);
            removedShapes.remove(shapeIriStr);
        }

        if (fallbackNeeded) {
            String headerComments = extractLeadingComments(source);
            String rendered = model.isEmpty() ? "" : writeTurtleWithRio(model, prefixes);
            String combined = headerComments.isEmpty() ? rendered : headerComments + "\n" + rendered;
            verifyShaclRoundTrip(combined);
            return new PatchResult(combined, true);
        }

        // If source was empty and all shapes removed, keep empty.
        if (source.isBlank() && model.isEmpty()) {
            return new PatchResult("", false);
        }

        String patched = applySubjectSpanPatches(
                source, spanIndex, spansBySubject, prefixes, neededPrefixes,
                model, touchedShapes, removedShapes);
        verifyShaclRoundTrip(patched);
        return new PatchResult(patched, false);
    }

    public static void verifyOntologyRoundTrip(String turtle) throws Exception {
        if (turtle == null || turtle.isBlank()) return;
        parseRdfModel(turtle);
        StudioSourceSupport.parseOwlOntology(turtle);
    }

    public static void verifyShaclRoundTrip(String shapesTurtle) throws Exception {
        if (shapesTurtle == null || shapesTurtle.isBlank()) return;
        parseRdfModel(shapesTurtle);
        ShaclSail sail = new ShaclSail(new MemoryStore());
        SailRepository repo = new SailRepository(sail);
        repo.init();
        try (SailRepositoryConnection conn = repo.getConnection()) {
            conn.begin();
            conn.add(new StringReader(shapesTurtle), BASE_URI, RDFFormat.TURTLE, RDF4J.SHACL_SHAPE_GRAPH);
            conn.commit();
        } finally {
            repo.shutDown();
        }
    }

    private static String applySubjectSpanPatches(String source,
                                                  TurtleSpanIndex spanIndex,
                                                  Map<String, List<SubjectSpan>> spansBySubject,
                                                  Map<String, String> existingPrefixes,
                                                  Map<String, String> neededPrefixes,
                                                  Model working,
                                                  Set<String> touchedSubjects,
                                                  Set<String> removedSubjects) {
        List<TextReplacement> edits = new ArrayList<>();
        Map<String, String> allPrefixes = new LinkedHashMap<>(existingPrefixes);
        allPrefixes.putAll(neededPrefixes);

        // Insert missing @prefix declarations right after existing prefix header block
        if (!neededPrefixes.isEmpty()) {
            StringBuilder prefixBlock = new StringBuilder();
            for (Map.Entry<String, String> e : neededPrefixes.entrySet()) {
                prefixBlock.append("@prefix ").append(e.getKey()).append(": <").append(e.getValue()).append("> .\n");
            }
            int insertPos = spanIndex.prefixHeaderEnd;
            if (insertPos > 0 && source.charAt(insertPos - 1) != '\n') {
                prefixBlock.insert(0, '\n');
            }
            edits.add(new TextReplacement(insertPos, insertPos, prefixBlock.toString()));
        }

        // Remove deleted subjects (including attached preceding # doc comments)
        for (String iriStr : removedSubjects) {
            List<SubjectSpan> spans = spansBySubject.get(iriStr);
            if (spans == null) continue;
            for (SubjectSpan sp : spans) {
                int end = sp.endOffset;
                while (end < source.length() && (source.charAt(end) == ' ' || source.charAt(end) == '\t')) end++;
                if (end < source.length() && source.charAt(end) == '\r') end++;
                if (end < source.length() && source.charAt(end) == '\n') end++;
                edits.add(new TextReplacement(sp.commentStart, end, ""));
            }
        }

        // Replace modified subjects in place (keeping preceding # doc comments) and collect new ones
        List<String> appendedBlocks = new ArrayList<>();
        for (String iriStr : touchedSubjects) {
            String block = renderSubjectBlock(working, VF.createIRI(iriStr), allPrefixes);
            if (block.isEmpty()) continue;
            List<SubjectSpan> spans = spansBySubject.get(iriStr);
            if (spans != null && !spans.isEmpty()) {
                SubjectSpan first = spans.get(0);
                edits.add(new TextReplacement(first.statementStart, first.endOffset, block));
                for (int i = 1; i < spans.size(); i++) {
                    SubjectSpan extra = spans.get(i);
                    int end = extra.endOffset;
                    while (end < source.length() && (source.charAt(end) == ' ' || source.charAt(end) == '\t')) end++;
                    if (end < source.length() && source.charAt(end) == '\r') end++;
                    if (end < source.length() && source.charAt(end) == '\n') end++;
                    edits.add(new TextReplacement(extra.commentStart, end, ""));
                }
            } else {
                appendedBlocks.add(block);
            }
        }

        // Apply non-overlapping replacements from back to front
        edits.sort((a, b) -> {
            int cmp = Integer.compare(b.start, a.start);
            return cmp != 0 ? cmp : Integer.compare(b.end, a.end);
        });
        StringBuilder out = new StringBuilder(source);
        int lastStart = Integer.MAX_VALUE;
        for (TextReplacement edit : edits) {
            if (edit.end > lastStart) {
                continue;
            }
            out.replace(edit.start, edit.end, edit.text);
            lastStart = edit.start;
        }

        if (!appendedBlocks.isEmpty()) {
            String current = out.toString();
            if (!current.isEmpty() && !current.endsWith("\n")) {
                out.append('\n');
            }
            if (out.length() > 0 && !out.toString().endsWith("\n\n")) {
                out.append('\n');
            }
            for (int i = 0; i < appendedBlocks.size(); i++) {
                if (i > 0) out.append('\n');
                out.append(appendedBlocks.get(i)).append('\n');
            }
        }
        return out.toString();
    }

    static String renderSubjectBlock(Model model, IRI subject, Map<String, String> prefixes) {
        List<Statement> direct = new ArrayList<>();
        for (Statement st : model.filter(subject, null, null)) {
            direct.add(st);
        }
        if (direct.isEmpty()) return "";

        // Deterministic predicate ordering: rdf:type, rdfs:label, rdfs:comment, dy:conceptKind, domain, range, subClassOf, others
        Map<IRI, List<Value>> byPred = new LinkedHashMap<>();
        direct.sort(Comparator.comparingInt((Statement st) -> predicateOrder(st.getPredicate()))
                .thenComparing(st -> st.getPredicate().stringValue())
                .thenComparing(st -> st.getObject().stringValue()));
        for (Statement st : direct) {
            byPred.computeIfAbsent(st.getPredicate(), k -> new ArrayList<>()).add(st.getObject());
        }

        StringBuilder sb = new StringBuilder();
        sb.append(formatIri(subject.stringValue(), prefixes));
        List<Map.Entry<IRI, List<Value>>> entries = new ArrayList<>(byPred.entrySet());
        for (int i = 0; i < entries.size(); i++) {
            Map.Entry<IRI, List<Value>> entry = entries.get(i);
            IRI pred = entry.getKey();
            List<Value> objs = entry.getValue();
            sb.append(i == 0 ? " " : " ;\n    ");
            sb.append(pred.equals(RDF.TYPE) ? "a" : formatIri(pred.stringValue(), prefixes)).append(' ');
            for (int j = 0; j < objs.size(); j++) {
                if (j > 0) sb.append(", ");
                sb.append(formatValue(objs.get(j), model, prefixes, new HashSet<>(), 1));
            }
        }
        sb.append(" .");
        return sb.toString();
    }

    private static String formatValue(Value val, Model model, Map<String, String> prefixes,
                                      Set<BNode> visited, int depth) {
        if (val instanceof IRI) {
            return formatIri(val.stringValue(), prefixes);
        }
        if (val instanceof Literal) {
            Literal lit = (Literal) val;
            if (lit.getLanguage().isPresent()) {
                return NTriplesUtil.toNTriplesString(VF.createLiteral(lit.getLabel())) + "@" + lit.getLanguage().get();
            }
            IRI dt = lit.getDatatype();
            if (dt.equals(XSD.STRING)) {
                return NTriplesUtil.toNTriplesString(VF.createLiteral(lit.getLabel()));
            }
            if (dt.equals(XSD.INTEGER) && lit.getLabel().matches("-?[0-9]+")) {
                return lit.getLabel();
            }
            if (dt.equals(XSD.BOOLEAN) && ("true".equals(lit.getLabel()) || "false".equals(lit.getLabel()))) {
                return lit.getLabel();
            }
            if (dt.equals(XSD.DECIMAL) && lit.getLabel().matches("-?[0-9]+\\.[0-9]+")) {
                return lit.getLabel();
            }
            return NTriplesUtil.toNTriplesString(VF.createLiteral(lit.getLabel())) + "^^" + formatIri(dt.stringValue(), prefixes);
        }
        if (val instanceof BNode) {
            BNode bn = (BNode) val;
            if (!visited.add(bn) || depth > 5) {
                return "_:" + bn.getID();
            }
            if (model.contains(bn, RDF.FIRST, null) && model.contains(bn, RDF.REST, null)) {
                List<Value> listVals = new ArrayList<>();
                org.eclipse.rdf4j.model.util.RDFCollections.asValues(model, bn, listVals);
                StringBuilder listSb = new StringBuilder("( ");
                for (int i = 0; i < listVals.size(); i++) {
                    if (i > 0) listSb.append(' ');
                    listSb.append(formatValue(listVals.get(i), model, prefixes, new HashSet<>(visited), depth + 1));
                }
                listSb.append(" )");
                return listSb.toString();
            }
            List<Statement> inner = new ArrayList<>();
            for (Statement st : model.filter(bn, null, null)) {
                inner.add(st);
            }
            if (inner.isEmpty()) {
                return "[]";
            }
            inner.sort(Comparator.comparingInt((Statement st) -> predicateOrder(st.getPredicate()))
                    .thenComparing(st -> st.getPredicate().stringValue())
                    .thenComparing(st -> st.getObject().stringValue()));
            String indent = repeat("    ", depth + 1);
            String closeIndent = repeat("    ", depth);
            StringBuilder sb = new StringBuilder("[\n");
            for (int i = 0; i < inner.size(); i++) {
                Statement st = inner.get(i);
                sb.append(indent)
                        .append(st.getPredicate().equals(RDF.TYPE) ? "a" : formatIri(st.getPredicate().stringValue(), prefixes))
                        .append(' ')
                        .append(formatValue(st.getObject(), model, prefixes, visited, depth + 1));
                if (i + 1 < inner.size()) sb.append(" ;\n");
                else sb.append('\n');
            }
            sb.append(closeIndent).append(']');
            return sb.toString();
        }
        return val.stringValue();
    }

    private static int predicateOrder(IRI pred) {
        if (pred.equals(RDF.TYPE)) return 0;
        if (pred.equals(RDFS.LABEL)) return 1;
        if (pred.equals(RDFS.COMMENT)) return 2;
        if (pred.stringValue().equals(CONCEPT_KIND_IRI)) return 3;
        if (pred.equals(SHACL.TARGET_CLASS)) return 4;
        if (pred.equals(SHACL.PATH)) return 5;
        if (pred.equals(RDFS.DOMAIN)) return 6;
        if (pred.equals(RDFS.RANGE)) return 7;
        if (pred.equals(RDFS.SUBCLASSOF)) return 8;
        if (pred.equals(OWL.ONPROPERTY)) return 9;
        return 20;
    }

    public static String formatIri(String iri, Map<String, String> prefixes) {
        String bestPrefix = null;
        String bestNs = "";
        for (Map.Entry<String, String> e : prefixes.entrySet()) {
            String p = e.getKey();
            String ns = e.getValue();
            if (ns == null || ns.isEmpty() || !iri.startsWith(ns)) continue;
            String local = iri.substring(ns.length());
            if (isSafeLocalName(local) && ns.length() > bestNs.length()) {
                bestPrefix = p;
                bestNs = ns;
            }
        }
        if (bestPrefix != null) {
            return bestPrefix + ":" + iri.substring(bestNs.length());
        }
        return "<" + iri + ">";
    }

    public static String compactIri(String iri, Map<String, String> prefixes) {
        String formatted = formatIri(iri, prefixes);
        if (formatted.startsWith("<") && formatted.endsWith(">")) {
            return StudioSourceSupport.humanizeIri(iri);
        }
        return formatted;
    }

    private static boolean isSafeLocalName(String local) {
        if (local.isEmpty()) return false;
        if (!Character.isLetter(local.charAt(0)) && local.charAt(0) != '_') return false;
        for (int i = 1; i < local.length(); i++) {
            char c = local.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
        }
        return true;
    }

    private static void ensurePrefix(Map<String, String> existing, Map<String, String> needed,
                                     String prefix, String namespace) {
        if (existing.containsKey(prefix) || needed.containsKey(prefix)) return;
        for (String val : existing.values()) {
            if (namespace.equals(val)) return;
        }
        needed.put(prefix, namespace);
    }

    private static void replaceLabelAndComment(Model model, IRI subject, String label, String description, String lang) {
        if (label != null) {
            for (Statement st : new ArrayList<>(model.filter(subject, RDFS.LABEL, null))) {
                if (st.getObject() instanceof Literal) {
                    Literal lit = (Literal) st.getObject();
                    if (lit.getLanguage().isEmpty() || lit.getLanguage().get().equalsIgnoreCase(lang)) {
                        model.remove(st);
                    }
                }
            }
            if (!label.isBlank()) {
                model.add(subject, RDFS.LABEL, VF.createLiteral(label.strip(), lang));
            }
        }
        if (description != null) {
            for (Statement st : new ArrayList<>(model.filter(subject, RDFS.COMMENT, null))) {
                if (st.getObject() instanceof Literal) {
                    Literal lit = (Literal) st.getObject();
                    if (lit.getLanguage().isEmpty() || lit.getLanguage().get().equalsIgnoreCase(lang)) {
                        model.remove(st);
                    }
                }
            }
            if (!description.isBlank()) {
                model.add(subject, RDFS.COMMENT, VF.createLiteral(description.strip(), lang));
            }
        }
    }

    private static void upsertCardinalityRestriction(Model model, IRI domainClass, IRI propIri, IRI rangeIri,
                                                     boolean isObjectProp, Integer minCount, Integer maxCount) {
        // Remove previous OWL2 cardinality restrictions on (domainClass, propIri)
        for (Statement st : new ArrayList<>(model.filter(domainClass, RDFS.SUBCLASSOF, null))) {
            if (st.getObject() instanceof BNode) {
                BNode bn = (BNode) st.getObject();
                if (model.contains(bn, RDF.TYPE, OWL.RESTRICTION) && model.contains(bn, OWL.ONPROPERTY, propIri)) {
                    model.remove(st);
                    removeSubjectAndOwnedBNodes(model, bn);
                }
            }
        }
        int min = minCount == null ? 0 : Math.max(0, minCount.intValue());
        Integer max = maxCount == null ? null : Math.max(0, maxCount.intValue());
        if (min == 0 && max == null) {
            return; // 0..* needs no restriction block
        }
        IRI cardPred;
        int cardVal;
        if (max != null && min == max.intValue()) {
            cardPred = OWL.QUALIFIEDCARDINALITY;
            cardVal = min;
        } else if (min > 0 && max == null) {
            cardPred = OWL.MINQUALIFIEDCARDINALITY;
            cardVal = min;
        } else if (min == 0 && max != null) {
            cardPred = OWL.MAXQUALIFIEDCARDINALITY;
            cardVal = max.intValue();
        } else {
            // Add min and max separately
            addSingleRestriction(model, domainClass, propIri, rangeIri, isObjectProp, OWL.MINQUALIFIEDCARDINALITY, min);
            addSingleRestriction(model, domainClass, propIri, rangeIri, isObjectProp, OWL.MAXQUALIFIEDCARDINALITY, max.intValue());
            return;
        }
        addSingleRestriction(model, domainClass, propIri, rangeIri, isObjectProp, cardPred, cardVal);
    }

    private static void addSingleRestriction(Model model, IRI domainClass, IRI propIri, IRI rangeIri,
                                             boolean isObjectProp, IRI cardPred, int cardVal) {
        BNode bn = VF.createBNode("r_" + Math.abs((domainClass.stringValue() + propIri.stringValue() + cardPred.getLocalName()).hashCode())
                + "_" + System.nanoTime());
        model.add(domainClass, RDFS.SUBCLASSOF, bn);
        model.add(bn, RDF.TYPE, OWL.RESTRICTION);
        model.add(bn, OWL.ONPROPERTY, propIri);
        model.add(bn, cardPred, VF.createLiteral(Integer.toString(cardVal), XSD.NON_NEGATIVE_INTEGER));
        model.add(bn, isObjectProp ? OWL.ONCLASS : OWL.ONDATARANGE, rangeIri);
    }

    private static void cleanupRestrictionsForProperty(Model model, IRI propIri, Set<String> touchedSubjects) {
        for (Statement st : new ArrayList<>(model.filter(null, RDFS.SUBCLASSOF, null))) {
            if (st.getObject() instanceof BNode) {
                BNode bn = (BNode) st.getObject();
                if (model.contains(bn, RDF.TYPE, OWL.RESTRICTION) && model.contains(bn, OWL.ONPROPERTY, propIri)) {
                    model.remove(st);
                    removeSubjectAndOwnedBNodes(model, bn);
                    if (st.getSubject() instanceof IRI) {
                        touchedSubjects.add(st.getSubject().stringValue());
                    }
                }
            }
        }
    }

    private static void removeSubjectAndOwnedBNodes(Model model, Resource subject) {
        Set<Resource> queue = new LinkedHashSet<>();
        queue.add(subject);
        Set<Resource> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Resource current = queue.iterator().next();
            queue.remove(current);
            if (!seen.add(current)) continue;
            List<Statement> outgoing = new ArrayList<>(model.filter(current, null, null));
            for (Statement st : outgoing) {
                if (st.getObject() instanceof BNode) {
                    queue.add((BNode) st.getObject());
                }
            }
            model.removeAll(outgoing);
        }
    }

    private static String writeTurtleWithRio(Model model, Map<String, String> prefixes) {
        Model copy = new LinkedHashModel(model);
        for (Map.Entry<String, String> e : prefixes.entrySet()) {
            copy.setNamespace(e.getKey(), e.getValue());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WriterConfig cfg = new WriterConfig();
        cfg.set(BasicWriterSettings.PRETTY_PRINT, true);
        cfg.set(BasicWriterSettings.INLINE_BLANK_NODES, true);
        Rio.write(copy, out, RDFFormat.TURTLE, cfg);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String extractLeadingComments(String source) {
        String[] lines = source.split("\\R", -1);
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.stripLeading();
            if (trimmed.startsWith("#") || trimmed.isEmpty()) {
                sb.append(line).append('\n');
            } else {
                break;
            }
        }
        return sb.toString().stripTrailing();
    }

    /**
     * Stateful lexical Turtle scanner capturing directive header end and top-level subject spans.
     * Skips dots inside quoted strings, triple-quoted strings, <IRIs>, # comments, numeric decimals,
     * [ ... ] blank-node expressions, and ( ... ) RDF collections.
     */
    public static TurtleSpanIndex indexTurtle(String text) {
        int len = text.length();
        Map<String, String> prefixes = new LinkedHashMap<>();
        String baseIri = BASE_URI;
        int headerCommentEnd = 0;
        int prefixHeaderEnd = 0;
        boolean inLeadingComments = true;
        List<SubjectSpan> spans = new ArrayList<>();

        int pos = 0;
        while (pos < len) {
            // Skip whitespace and capture contiguous leading doc comments before a statement
            int commentStart = -1;
            int lineStart = pos;
            while (pos < len) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r') {
                    pos++;
                } else if (c == '\n') {
                    pos++;
                    lineStart = pos;
                    // A blank line breaks attachment of earlier comments to the next subject
                    if (commentStart >= 0 && isBlankLine(text, lineStart)) {
                        commentStart = -1;
                    }
                    if (inLeadingComments) {
                        headerCommentEnd = pos;
                    }
                } else if (c == '#') {
                    if (commentStart < 0) commentStart = lineStart;
                    while (pos < len && text.charAt(pos) != '\n') pos++;
                    if (pos < len && text.charAt(pos) == '\n') pos++;
                    lineStart = pos;
                    if (inLeadingComments) {
                        headerCommentEnd = pos;
                    }
                } else {
                    break;
                }
            }
            if (pos >= len) break;

            int stmtStart = pos;
            int lineEnd = text.indexOf('\n', stmtStart);
            if (lineEnd < 0) lineEnd = len;
            String firstLine = text.substring(stmtStart, lineEnd);

            Matcher pm = PREFIX_DIRECTIVE_RE.matcher(firstLine);
            if (pm.matches()) {
                inLeadingComments = false;
                prefixes.put(pm.group(1), pm.group(2));
                pos = lineEnd < len ? lineEnd + 1 : len;
                prefixHeaderEnd = pos;
                continue;
            }
            Matcher bm = BASE_DIRECTIVE_RE.matcher(firstLine);
            if (bm.matches()) {
                inLeadingComments = false;
                baseIri = bm.group(1);
                pos = lineEnd < len ? lineEnd + 1 : len;
                prefixHeaderEnd = pos;
                continue;
            }
            inLeadingComments = false;

            // Read first token (subject)
            Token subjTok = readSubjectToken(text, pos, prefixes, baseIri);
            int scanEnd = findStatementEnd(text, pos);
            if (scanEnd < 0) {
                break;
            }
            if (subjTok != null && subjTok.iri != null) {
                int attachedComment = commentStart >= 0 ? commentStart : stmtStart;
                spans.add(new SubjectSpan(subjTok.iri, attachedComment, stmtStart, scanEnd));
            }
            pos = scanEnd;
        }
        if (prefixHeaderEnd == 0) {
            prefixHeaderEnd = headerCommentEnd;
        }
        return new TurtleSpanIndex(headerCommentEnd, prefixHeaderEnd, baseIri, prefixes, spans);
    }

    private static boolean isBlankLine(String text, int start) {
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\n') return true;
            if (c != ' ' && c != '\t' && c != '\r') return false;
            i++;
        }
        return true;
    }

    private static final class Token {
        final String iri;

        Token(String iri) {
            this.iri = iri;
        }
    }

    private static Token readSubjectToken(String text, int pos, Map<String, String> prefixes, String baseIri) {
        if (pos >= text.length()) return null;
        char c = text.charAt(pos);
        if (c == '<') {
            int close = text.indexOf('>', pos + 1);
            if (close < 0) return null;
            String raw = text.substring(pos + 1, close);
            if (raw.contains("://") || raw.startsWith("urn:")) {
                return new Token(raw);
            }
            return new Token(baseIri + raw);
        }
        if (c == '[' || c == '(' || c == '_') {
            return null; // Anonymous blank node or collection subject
        }
        int end = pos;
        while (end < text.length()) {
            char ch = text.charAt(end);
            if (Character.isWhitespace(ch) || ch == ';' || ch == ',' || ch == '[' || ch == '(') break;
            end++;
        }
        String qname = text.substring(pos, end);
        int colon = qname.indexOf(':');
        if (colon >= 0) {
            String p = qname.substring(0, colon);
            String local = qname.substring(colon + 1);
            String ns = prefixes.get(p);
            if (ns != null) {
                return new Token(ns + local);
            }
        }
        return null;
    }

    private static int findStatementEnd(String text, int start) {
        int len = text.length();
        int i = start;
        int bracketDepth = 0;
        int parenDepth = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c == '#') {
                while (i < len && text.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '<') {
                int close = text.indexOf('>', i + 1);
                if (close < 0) return -1;
                i = close + 1;
                continue;
            }
            if (c == '"' || c == '\'') {
                boolean triple = i + 2 < len && text.charAt(i + 1) == c && text.charAt(i + 2) == c;
                if (triple) {
                    i += 3;
                    while (i < len) {
                        if (text.charAt(i) == '\\') {
                            i += 2;
                            continue;
                        }
                        if (i + 2 < len && text.charAt(i) == c && text.charAt(i + 1) == c && text.charAt(i + 2) == c) {
                            i += 3;
                            break;
                        }
                        i++;
                    }
                } else {
                    i++;
                    while (i < len) {
                        if (text.charAt(i) == '\\') {
                            i += 2;
                            continue;
                        }
                        if (text.charAt(i) == c) {
                            i++;
                            break;
                        }
                        i++;
                    }
                }
                continue;
            }
            if (c == '[') {
                bracketDepth++;
                i++;
                continue;
            }
            if (c == ']') {
                if (bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            }
            if (c == '(') {
                parenDepth++;
                i++;
                continue;
            }
            if (c == ')') {
                if (parenDepth > 0) parenDepth--;
                i++;
                continue;
            }
            if (c == '.' && bracketDepth == 0 && parenDepth == 0) {
                // Skip decimal point inside numeric literal (e.g. 12.5)
                if (i + 1 < len && Character.isDigit(text.charAt(i + 1))) {
                    i++;
                    continue;
                }
                // Skip dot inside prefixed local names like ex:foo.bar when immediately preceded by identifier char and followed by letter/underscore
                if (i > 0 && Character.isLetterOrDigit(text.charAt(i - 1))
                        && i + 1 < len && !Character.isWhitespace(text.charAt(i + 1))
                        && text.charAt(i + 1) != '#' && text.charAt(i + 1) != '<') {
                    i++;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    private static String defaultShapeIri(String targetClassIri) {
        if (targetClassIri.endsWith("/") || targetClassIri.endsWith("#")) {
            return targetClassIri + "Shape";
        }
        return targetClassIri + "Shape";
    }

    private static String requireIri(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Missing " + label + ".");
        }
        String clean = raw.strip();
        StudioSourceSupport.checkAbsoluteIriTerm(clean);
        return clean;
    }

    private static String repeat(String s, int count) {
        StringBuilder sb = new StringBuilder(s.length() * count);
        for (int i = 0; i < count; i++) sb.append(s);
        return sb.toString();
    }

    /** Utility used by OntologyModeler fallbacks to confirm OWLAPI Turtle writer stays available. */
    static String saveWithOwlApiPreservingPrefixes(OWLOntology owl, String headerComments) throws Exception {
        TurtleDocumentFormat targetFormat = new TurtleDocumentFormat();
        OWLDocumentFormat sourceFormat = owl.getOWLOntologyManager().getOntologyFormat(owl);
        if (sourceFormat instanceof PrefixDocumentFormat) {
            targetFormat.copyPrefixesFrom((PrefixDocumentFormat) sourceFormat);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        owl.getOWLOntologyManager().saveOntology(owl, targetFormat, out);
        String body = out.toString(StandardCharsets.UTF_8);
        return headerComments == null || headerComments.isBlank() ? body : headerComments + "\n" + body;
    }
}

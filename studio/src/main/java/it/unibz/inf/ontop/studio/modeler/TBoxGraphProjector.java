package it.unibz.inf.ontop.studio.modeler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import org.eclipse.rdf4j.model.BNode;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.vocabulary.OWL;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure offline in-memory TBox projector.
 * Zero JDBC connection required, zero 36-node cap, zero physical table or HTTP nodes on canvas;
 * table/Lens mappings are folded into compact mappingBadge metadata.
 */
public final class TBoxGraphProjector {
    private static final Set<String> BUILT_IN_NS = Set.of(
            OWL.NAMESPACE, RDF.NAMESPACE, RDFS.NAMESPACE, XSD.NAMESPACE, SHACL.NAMESPACE);

    private TBoxGraphProjector() {}

    public static ObjectNode project(String ontologyTurtle,
                                     String mappingText,
                                     boolean isR2rml,
                                     String shapesTurtle,
                                     ObjectMapper mapper) throws Exception {
        OntologyTurtleCodec.ParsedOntology parsedOnt = OntologyTurtleCodec.parseOntology(ontologyTurtle);
        ObdaDocumentCodec.ParsedMappings parsedMap = ObdaDocumentCodec.parse(mappingText, isR2rml);
        Model shapesModel = shapesTurtle == null || shapesTurtle.isBlank()
                ? new LinkedHashModel()
                : safeParseShapes(shapesTurtle);

        Map<String, String> prefixes = new LinkedHashMap<>(parsedOnt.prefixes);
        for (Map.Entry<String, String> e : parsedMap.prefixes.entrySet()) {
            prefixes.putIfAbsent(e.getKey(), e.getValue());
        }

        Model ont = parsedOnt.rdfModel;
        // Collect cardinality constraints per (domainClassIri, propertyIri) from OWL restrictions AND SHACL shapes
        Map<String, int[]> cardByClassProp = new LinkedHashMap<>();
        Map<String, List<String>> shapesByTarget = new LinkedHashMap<>();
        Map<String, ObjectNode> shaclDetailByClassProp = new LinkedHashMap<>();

        for (Statement st : ont.filter(null, RDFS.SUBCLASSOF, null)) {
            if (st.getSubject() instanceof IRI && st.getObject() instanceof BNode) {
                BNode bn = (BNode) st.getObject();
                if (!ont.contains(bn, RDF.TYPE, OWL.RESTRICTION)) continue;
                String prop = firstIri(ont, bn, OWL.ONPROPERTY);
                if (prop.isEmpty()) continue;
                String key = st.getSubject().stringValue() + "\0" + prop;
                int[] cur = cardByClassProp.computeIfAbsent(key, k -> new int[]{-1, -1});
                Integer exact = firstInt(ont, bn, OWL.QUALIFIEDCARDINALITY);
                if (exact == null) exact = firstInt(ont, bn, OWL.CARDINALITY);
                if (exact != null) {
                    cur[0] = exact;
                    cur[1] = exact;
                }
                Integer minQ = firstInt(ont, bn, OWL.MINQUALIFIEDCARDINALITY);
                if (minQ == null) minQ = firstInt(ont, bn, OWL.MINCARDINALITY);
                if (minQ != null) cur[0] = minQ;
                Integer maxQ = firstInt(ont, bn, OWL.MAXQUALIFIEDCARDINALITY);
                if (maxQ == null) maxQ = firstInt(ont, bn, OWL.MAXCARDINALITY);
                if (maxQ != null) cur[1] = maxQ;
            }
        }

        for (Statement st : shapesModel.filter(null, SHACL.TARGET_CLASS, null)) {
            if (st.getSubject() instanceof Resource && st.getObject() instanceof IRI) {
                String clsIri = st.getObject().stringValue();
                shapesByTarget.computeIfAbsent(clsIri, k -> new ArrayList<>()).add(st.getSubject().stringValue());
                for (Statement ps : shapesModel.filter(st.getSubject(), SHACL.PROPERTY, null)) {
                    if (!(ps.getObject() instanceof Resource)) continue;
                    Resource pn = (Resource) ps.getObject();
                    String path = firstIri(shapesModel, pn, SHACL.PATH);
                    if (path.isEmpty()) continue;
                    String key = clsIri + "\0" + path;
                    int[] cur = cardByClassProp.computeIfAbsent(key, k -> new int[]{-1, -1});
                    Integer minC = firstInt(shapesModel, pn, SHACL.MIN_COUNT);
                    Integer maxC = firstInt(shapesModel, pn, SHACL.MAX_COUNT);
                    if (minC != null && (cur[0] < 0 || minC > cur[0])) cur[0] = minC;
                    if (maxC != null && (cur[1] < 0 || maxC < cur[1])) cur[1] = maxC;

                    ObjectNode detail = mapper.createObjectNode();
                    if (minC != null) detail.put("minCount", minC);
                    if (maxC != null) detail.put("maxCount", maxC);
                    String dt = firstIri(shapesModel, pn, SHACL.DATATYPE);
                    if (!dt.isEmpty()) detail.put("datatypeIri", dt);
                    String sc = firstIri(shapesModel, pn, SHACL.CLASS);
                    if (!sc.isEmpty()) detail.put("classIri", sc);
                    Double minInc = firstDouble(shapesModel, pn, SHACL.MIN_INCLUSIVE);
                    if (minInc != null) detail.put("minInclusive", minInc);
                    Double maxInc = firstDouble(shapesModel, pn, SHACL.MAX_INCLUSIVE);
                    if (maxInc != null) detail.put("maxInclusive", maxInc);
                    Integer minLen = firstInt(shapesModel, pn, SHACL.MIN_LENGTH);
                    if (minLen != null) detail.put("minLength", minLen);
                    Integer maxLen = firstInt(shapesModel, pn, SHACL.MAX_LENGTH);
                    if (maxLen != null) detail.put("maxLength", maxLen);
                    List<String> inVals = firstRdfListLiterals(shapesModel, pn, SHACL.IN);
                    if (!inVals.isEmpty()) {
                        ArrayNode inArr = detail.putArray("inValues");
                        inVals.forEach(inArr::add);
                    }
                    String msg = firstLiteral(shapesModel, pn, SHACL.MESSAGE);
                    if (!msg.isEmpty()) detail.put("message", msg);
                    String pat = firstLiteral(shapesModel, pn, SHACL.PATTERN);
                    if (!pat.isEmpty()) detail.put("pattern", pat);
                    shaclDetailByClassProp.put(key, detail);
                }
            }
        }

        // Index mapping bindings per class and per (class, property)
        Map<String, List<ObdaDocumentCodec.ParsedTriplesMap>> mapsByClass = new LinkedHashMap<>();
        Map<String, ObdaDocumentCodec.PropertyBinding> mappedPropBinding = new LinkedHashMap<>();
        Set<String> mappedPropsGlobal = new LinkedHashSet<>();
        for (ObdaDocumentCodec.ParsedTriplesMap tm : parsedMap.triplesMaps) {
            for (String cls : tm.classIris) {
                mapsByClass.computeIfAbsent(cls, k -> new ArrayList<>()).add(tm);
                for (ObdaDocumentCodec.PropertyBinding b : tm.propertyBindings) {
                    mappedPropBinding.putIfAbsent(cls + "\0" + b.propertyIri, b);
                    mappedPropsGlobal.add(b.propertyIri);
                }
            }
            for (ObdaDocumentCodec.PropertyBinding b : tm.propertyBindings) {
                mappedPropsGlobal.add(b.propertyIri);
            }
        }

        // Collect all user-defined named classes (OWL + RDFS)
        Set<String> classIris = new LinkedHashSet<>();
        for (Statement st : ont.filter(null, RDF.TYPE, OWL.CLASS)) {
            if (st.getSubject() instanceof IRI && !isBuiltIn(st.getSubject().stringValue())) {
                classIris.add(st.getSubject().stringValue());
            }
        }
        for (Statement st : ont.filter(null, RDF.TYPE, RDFS.CLASS)) {
            if (st.getSubject() instanceof IRI && !isBuiltIn(st.getSubject().stringValue())) {
                classIris.add(st.getSubject().stringValue());
            }
        }
        for (Statement st : ont.filter(null, RDFS.SUBCLASSOF, null)) {
            if (st.getSubject() instanceof IRI && !isBuiltIn(st.getSubject().stringValue())) {
                classIris.add(st.getSubject().stringValue());
            }
            if (st.getObject() instanceof IRI && !isBuiltIn(st.getObject().stringValue())) {
                classIris.add(st.getObject().stringValue());
            }
        }
        // Include mapped classes referenced in mappings even if only implied
        for (String cls : mapsByClass.keySet()) {
            if (!isBuiltIn(cls)) classIris.add(cls);
        }

        // Identify reified relation classes
        Set<String> reifiedClasses = new LinkedHashSet<>();
        for (Statement st : ont.filter(null,
                org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(OntologyTurtleCodec.CONCEPT_KIND_IRI),
                null)) {
            if (st.getSubject() instanceof IRI
                    && OntologyTurtleCodec.REIFIED_RELATION_VALUE.equals(st.getObject().stringValue())) {
                reifiedClasses.add(st.getSubject().stringValue());
            }
        }

        // Index DataProperties & ObjectProperties
        Set<String> dataPropIris = new LinkedHashSet<>();
        for (Statement st : ont.filter(null, RDF.TYPE, OWL.DATATYPEPROPERTY)) {
            if (st.getSubject() instanceof IRI && !isBuiltIn(st.getSubject().stringValue())) {
                dataPropIris.add(st.getSubject().stringValue());
            }
        }
        Set<String> objPropIris = new LinkedHashSet<>();
        for (Statement st : ont.filter(null, RDF.TYPE, OWL.OBJECTPROPERTY)) {
            if (st.getSubject() instanceof IRI && !isBuiltIn(st.getSubject().stringValue())) {
                objPropIris.add(st.getSubject().stringValue());
            }
        }

        Map<String, List<String>> dataPropsByDomain = new LinkedHashMap<>();
        ArrayNode dataPropsArr = mapper.createArrayNode();
        for (String pIri : dataPropIris) {
            IRI prop = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(pIri);
            List<String> domains = allIris(ont, prop, RDFS.DOMAIN);
            List<String> ranges = allIris(ont, prop, RDFS.RANGE);
            for (String d : domains) {
                dataPropsByDomain.computeIfAbsent(d, k -> new ArrayList<>()).add(pIri);
            }
            ObjectNode dp = dataPropsArr.addObject()
                    .put("iri", pIri)
                    .put("prefixedName", OntologyTurtleCodec.compactIri(pIri, prefixes))
                    .put("label", label(ont, parsedOnt, pIri))
                    .put("description", comment(ont, pIri))
                    .put("domainIri", domains.isEmpty() ? "" : domains.get(0))
                    .put("datatypeIri", ranges.isEmpty() ? XSD.STRING.stringValue() : ranges.get(0))
                    .put("mapped", mappedPropsGlobal.contains(pIri));
            ArrayNode domArr = dp.putArray("domains");
            domains.forEach(domArr::add);
        }

        ArrayNode nodesArr = mapper.createArrayNode();
        for (String clsIriStr : classIris) {
            IRI cls = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(clsIriStr);
            boolean reified = reifiedClasses.contains(clsIriStr);
            String nodeKind = reified ? "REIFIED_RELATION_CLASS" : "ENTITY_CLASS";
            List<String> supers = new ArrayList<>();
            for (Statement st : ont.filter(cls, RDFS.SUBCLASSOF, null)) {
                if (st.getObject() instanceof IRI && !isBuiltIn(st.getObject().stringValue())) {
                    supers.add(st.getObject().stringValue());
                }
            }
            ObjectNode node = nodesArr.addObject()
                    .put("iri", clsIriStr)
                    .put("prefixedName", OntologyTurtleCodec.compactIri(clsIriStr, prefixes))
                    .put("nodeKind", nodeKind)
                    .put("label", label(ont, parsedOnt, clsIriStr))
                    .put("description", comment(ont, clsIriStr))
                    .put("diffStatus", "UNCHANGED");
            ArrayNode supArr = node.putArray("superClassIris");
            for (String s : supers) supArr.add(s);

            ArrayNode attrsArr = node.putArray("attributes");
            Set<String> seenAttrProps = new LinkedHashSet<>();
            for (String pIri : dataPropsByDomain.getOrDefault(clsIriStr, List.of())) {
                seenAttrProps.add(pIri);
                IRI prop = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(pIri);
                List<String> ranges = allIris(ont, prop, RDFS.RANGE);
                String dtIri = ranges.isEmpty() ? XSD.STRING.stringValue() : ranges.get(0);
                String key = clsIriStr + "\0" + pIri;
                int[] card = cardByClassProp.getOrDefault(key, new int[]{-1, -1});
                ObdaDocumentCodec.PropertyBinding binding = mappedPropBinding.get(key);
                ObjectNode attr = attrsArr.addObject()
                        .put("propertyIri", pIri)
                        .put("prefixedName", OntologyTurtleCodec.compactIri(pIri, prefixes))
                        .put("label", label(ont, parsedOnt, pIri))
                        .put("datatypeIri", dtIri)
                        .put("datatypeLabel", shortDatatype(dtIri))
                        .put("mapped", binding != null)
                        .put("mappedColumn", binding == null ? "" : binding.column);
                if (card[0] >= 0) attr.put("minCount", card[0]); else attr.putNull("minCount");
                if (card[1] >= 0) attr.put("maxCount", card[1]); else attr.putNull("maxCount");
                ObjectNode shDetail = shaclDetailByClassProp.get(key);
                if (shDetail != null) {
                    if (shDetail.has("minInclusive")) attr.put("minInclusive", shDetail.path("minInclusive").asDouble());
                    if (shDetail.has("maxInclusive")) attr.put("maxInclusive", shDetail.path("maxInclusive").asDouble());
                    if (shDetail.has("minLength")) attr.put("minLength", shDetail.path("minLength").asInt());
                    if (shDetail.has("maxLength")) attr.put("maxLength", shDetail.path("maxLength").asInt());
                    if (shDetail.has("inValues")) attr.set("inValues", shDetail.path("inValues").deepCopy());
                    if (shDetail.has("message")) attr.put("message", shDetail.path("message").asText());
                    if (shDetail.has("pattern")) attr.put("pattern", shDetail.path("pattern").asText());
                }
            }
            // Include SHACL-only or mapping-only attributes on this class if declared in ontology without explicit rdfs:domain
            for (String pIri : mappedPropsGlobal) {
                if (seenAttrProps.contains(pIri) || !mappedPropBinding.containsKey(clsIriStr + "\0" + pIri)) continue;
                ObdaDocumentCodec.PropertyBinding b = mappedPropBinding.get(clsIriStr + "\0" + pIri);
                if (b.objectProperty) continue;
                if (objPropIris.contains(pIri)) continue;
                String dtIri = b.datatypeIri == null || b.datatypeIri.isBlank() ? XSD.STRING.stringValue() : b.datatypeIri;
                int[] card = cardByClassProp.getOrDefault(clsIriStr + "\0" + pIri, new int[]{-1, -1});
                ObjectNode attr = attrsArr.addObject()
                        .put("propertyIri", pIri)
                        .put("prefixedName", OntologyTurtleCodec.compactIri(pIri, prefixes))
                        .put("label", label(ont, parsedOnt, pIri))
                        .put("datatypeIri", dtIri)
                        .put("datatypeLabel", shortDatatype(dtIri))
                        .put("mapped", true)
                        .put("mappedColumn", b.column);
                if (card[0] >= 0) attr.put("minCount", card[0]); else attr.putNull("minCount");
                if (card[1] >= 0) attr.put("maxCount", card[1]); else attr.putNull("maxCount");
            }

            List<ObdaDocumentCodec.ParsedTriplesMap> classMaps = mapsByClass.getOrDefault(clsIriStr, List.of());
            ObjectNode badge = node.putObject("mappingBadge")
                    .put("mappingCount", classMaps.size());
            ArrayNode mIds = badge.putArray("mappingIds");
            Set<String> sourceTypes = new LinkedHashSet<>();
            String primaryTpl = "";
            for (ObdaDocumentCodec.ParsedTriplesMap tm : classMaps) {
                mIds.add(tm.mappingId);
                sourceTypes.add(tm.sourceType);
                if (primaryTpl.isEmpty()) primaryTpl = tm.subjectTemplate;
            }
            ArrayNode stArr = badge.putArray("sourceTypes");
            for (String st : sourceTypes) stArr.add(st);
            if (!primaryTpl.isEmpty()) badge.put("primaryIriTemplate", primaryTpl);

            ArrayNode shapeArr = node.putArray("shaclShapeIris");
            for (String sIri : shapesByTarget.getOrDefault(clsIriStr, List.of())) {
                shapeArr.add(sIri);
            }
        }

        // Build TBox edges (SUBCLASS_OF, OBJECT_PROPERTY, REIFIED_ROLE)
        Map<String, ObjectNode> edgesById = new LinkedHashMap<>();
        for (String clsIriStr : classIris) {
            IRI cls = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(clsIriStr);
            for (Statement st : ont.filter(cls, RDFS.SUBCLASSOF, null)) {
                if (!(st.getObject() instanceof IRI)) continue;
                String sup = st.getObject().stringValue();
                if (!classIris.contains(sup)) continue;
                String id = "SUBCLASS_OF|" + clsIriStr + "|" + RDFS.SUBCLASSOF.stringValue() + "|" + sup;
                ObjectNode edge = mapper.createObjectNode()
                        .put("id", id)
                        .put("edgeKind", "SUBCLASS_OF")
                        .put("source", clsIriStr)
                        .put("target", sup)
                        .put("propertyIri", RDFS.SUBCLASSOF.stringValue())
                        .put("prefixedName", "rdfs:subClassOf")
                        .put("label", "subClassOf")
                        .put("mapped", true)
                        .put("diffStatus", "UNCHANGED");
                edge.putNull("minCount");
                edge.putNull("maxCount");
                edgesById.put(id, edge);
            }
        }

        ArrayNode objPropsArr = mapper.createArrayNode();
        for (String pIri : objPropIris) {
            IRI prop = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(pIri);
            List<String> domains = allIris(ont, prop, RDFS.DOMAIN);
            List<String> ranges = allIris(ont, prop, RDFS.RANGE);
            String pLabel = label(ont, parsedOnt, pIri);
            String pShort = OntologyTurtleCodec.compactIri(pIri, prefixes);
            boolean mapped = mappedPropsGlobal.contains(pIri);
            ObjectNode op = objPropsArr.addObject()
                    .put("iri", pIri)
                    .put("prefixedName", pShort)
                    .put("label", pLabel)
                    .put("description", comment(ont, pIri))
                    .put("domainIri", domains.isEmpty() ? "" : domains.get(0))
                    .put("rangeIri", ranges.isEmpty() ? "" : ranges.get(0))
                    .put("mapped", mapped);
            op.put("reifiedRole", !domains.isEmpty() && reifiedClasses.contains(domains.get(0)));

            for (String dom : domains) {
                for (String rng : ranges) {
                    if (!classIris.contains(dom) || !classIris.contains(rng)) continue;
                    String edgeKind = reifiedClasses.contains(dom) ? "REIFIED_ROLE" : "OBJECT_PROPERTY";
                    String id = edgeKind + "|" + dom + "|" + pIri + "|" + rng;
                    int[] card = cardByClassProp.getOrDefault(dom + "\0" + pIri, new int[]{-1, -1});
                    ObjectNode edge = mapper.createObjectNode()
                            .put("id", id)
                            .put("edgeKind", edgeKind)
                            .put("source", dom)
                            .put("target", rng)
                            .put("propertyIri", pIri)
                            .put("prefixedName", pShort)
                            .put("label", pLabel)
                            .put("mapped", mapped)
                            .put("diffStatus", "UNCHANGED");
                    if (card[0] >= 0) edge.put("minCount", card[0]); else edge.putNull("minCount");
                    if (card[1] >= 0) edge.put("maxCount", card[1]); else edge.putNull("maxCount");
                    edgesById.put(id, edge);
                }
            }
        }

        // Mappings summary array
        ArrayNode mappingsArr = mapper.createArrayNode();
        for (ObdaDocumentCodec.ParsedTriplesMap tm : parsedMap.triplesMaps) {
            ObjectNode m = mappingsArr.addObject()
                    .put("mappingId", tm.mappingId)
                    .put("subjectTemplate", tm.subjectTemplate)
                    .put("sourceSql", tm.sourceSql)
                    .put("rawTarget", tm.rawTarget)
                    .put("relationRef", tm.relationRef)
                    .put("sourceType", tm.sourceType);
            ArrayNode clsArr = m.putArray("classIris");
            for (String c : tm.classIris) clsArr.add(c);
            ArrayNode bArr = m.putArray("propertyBindings");
            for (ObdaDocumentCodec.PropertyBinding b : tm.propertyBindings) {
                bArr.addObject()
                        .put("propertyIri", b.propertyIri)
                        .put("column", b.column == null ? "" : b.column)
                        .put("datatypeIri", b.datatypeIri == null ? "" : b.datatypeIri)
                        .put("objectProperty", b.objectProperty)
                        .put("targetIriTemplate", b.targetIriTemplate == null ? "" : b.targetIriTemplate);
            }
        }

        ObjectNode result = mapper.createObjectNode()
                .put("mappingFormat", parsedMap.format)
                .put("mappingParseError", parsedMap.parseError == null ? "" : parsedMap.parseError);
        ObjectNode prefNode = result.putObject("prefixes");
        for (Map.Entry<String, String> e : prefixes.entrySet()) {
            prefNode.put(e.getKey(), e.getValue());
        }
        result.putArray("nodes").addAll(nodesArr);
        result.putArray("edges").addAll(edgesById.values());
        result.set("objectProperties", objPropsArr);
        result.set("dataProperties", dataPropsArr);
        result.set("mappings", mappingsArr);
        result.put("shaclShapeCount", shapesByTarget.size());
        return result;
    }

    private static Model safeParseShapes(String shapesTurtle) {
        try {
            return OntologyTurtleCodec.parseRdfModel(shapesTurtle);
        } catch (Exception ignored) {
            return new LinkedHashModel();
        }
    }

    private static boolean isBuiltIn(String iri) {
        for (String ns : BUILT_IN_NS) {
            if (iri.startsWith(ns)) return true;
        }
        return false;
    }

    private static String label(Model ont, OntologyTurtleCodec.ParsedOntology parsed, String iri) {
        String lang = Locale.getDefault().getLanguage();
        IRI subj = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(iri);
        String best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Statement st : ont.filter(subj, RDFS.LABEL, null)) {
            if (!(st.getObject() instanceof Literal)) continue;
            Literal lit = (Literal) st.getObject();
            String val = lit.getLabel();
            if (val.isBlank()) continue;
            int score;
            if (lit.getLanguage().isPresent() && lit.getLanguage().get().equalsIgnoreCase(lang)) score = 0;
            else if (lit.getLanguage().isPresent() && lit.getLanguage().get().equalsIgnoreCase("en")) score = 1;
            else if (lit.getLanguage().isEmpty()) score = 2;
            else score = 3;
            if (score < bestScore) {
                bestScore = score;
                best = val;
            }
        }
        if (best != null) return best;
        if (parsed.owl.isPresent()) {
            return StudioSourceSupport.ontologyEntityLabel(parsed.owl, iri);
        }
        return StudioSourceSupport.humanizeIri(iri);
    }

    private static String comment(Model ont, String iri) {
        IRI subj = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance().createIRI(iri);
        for (Statement st : ont.filter(subj, RDFS.COMMENT, null)) {
            if (st.getObject() instanceof Literal) {
                return ((Literal) st.getObject()).getLabel();
            }
        }
        return "";
    }

    private static List<String> allIris(Model model, Resource subj, IRI pred) {
        List<String> out = new ArrayList<>();
        for (Statement st : model.filter(subj, pred, null)) {
            if (st.getObject() instanceof IRI && !out.contains(st.getObject().stringValue())) {
                out.add(st.getObject().stringValue());
            }
        }
        return out;
    }

    private static String firstIri(Model model, Resource subj, IRI pred) {
        for (Statement st : model.filter(subj, pred, null)) {
            if (st.getObject() instanceof IRI) return st.getObject().stringValue();
        }
        return "";
    }

    private static List<String> firstRdfListLiterals(Model model, Resource subj, IRI pred) {
        List<String> out = new ArrayList<>();
        for (Statement st : model.filter(subj, pred, null)) {
            if (st.getObject() instanceof Resource) {
                List<Value> vals = new ArrayList<>();
                try {
                    org.eclipse.rdf4j.model.util.RDFCollections.asValues(model, (Resource) st.getObject(), vals);
                    for (Value v : vals) {
                        out.add(v.stringValue());
                    }
                    if (!out.isEmpty()) break;
                } catch (Exception ignored) {
                    // Ignore malformed custom SHACL sh:in list during graph projection.
                }
            }
        }
        return out;
    }

    private static String firstLiteral(Model model, Resource subj, IRI pred) {
        for (Statement st : model.filter(subj, pred, null)) {
            if (st.getObject() instanceof Literal) return ((Literal) st.getObject()).getLabel();
        }
        return "";
    }

    private static Integer firstInt(Model model, Resource subj, IRI pred) {
        for (Statement st : model.filter(subj, pred, null)) {
            Value v = st.getObject();
            if (v instanceof Literal) {
                try { return Integer.parseInt(((Literal) v).getLabel()); }
                catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private static Double firstDouble(Model model, Resource subj, IRI pred) {
        for (Statement st : model.filter(subj, pred, null)) {
            Value v = st.getObject();
            if (v instanceof Literal) {
                try { return Double.parseDouble(((Literal) v).getLabel()); }
                catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private static String shortDatatype(String dtIri) {
        int hash = dtIri.lastIndexOf('#');
        int slash = dtIri.lastIndexOf('/');
        int sep = Math.max(hash, slash);
        return sep >= 0 && sep + 1 < dtIri.length() ? "xsd:" + dtIri.substring(sep + 1) : dtIri;
    }
}

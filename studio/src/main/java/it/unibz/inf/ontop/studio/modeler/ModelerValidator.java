package it.unibz.inf.ontop.studio.modeler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.vocabulary.OWL;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDF4J;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.repository.RepositoryException;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.repository.sail.SailRepositoryConnection;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.eclipse.rdf4j.sail.shacl.ShaclSail;
import org.eclipse.rdf4j.sail.shacl.ShaclSailValidationException;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

/**
 * Two-tier semantic validator for staged modeler drafts:
 *   Tier 1 (Offline static): OWL/Turtle syntax, mapping syntax, class/property disjointness,
 *           {slot} coverage + PK/Lens determinant coverage, IRI template syntax, ShaclSail
 *           shape graph + facts.nq check, and offline Action vocabulary regression.
 *   Tier 2 (Online Ontop): full OntopRepository compilation over JDBC/DuckDB + Lenses + Actions.
 */
public final class ModelerValidator {
    private ModelerValidator() {}

    public static ObjectNode validate(Path projectRoot,
                                      ObjectNode candidateDraft,
                                      RelationCatalogResolver.Catalog catalog,
                                      Path dataDir) {
        ObjectMapper mapper = StudioSourceSupport.json();
        ArrayNode issues = mapper.createArrayNode();
        String ontologyText = candidateDraft.path("documents").path("ontology").asText("");
        String mappingText = candidateDraft.path("documents").path("mapping").asText("");
        boolean isR2rml = "r2rml".equals(candidateDraft.path("format").asText("obda"));
        String shapesText = candidateDraft.path("documents").path("shapes").asText("");
        String factsText = candidateDraft.path("documents").path("facts").asText("");

        // 1. Parse Ontology Turtle + OWLAPI
        Model ontModel = null;
        Set<String> declaredClasses = new LinkedHashSet<>();
        Set<String> objProps = new LinkedHashSet<>();
        Set<String> dataProps = new LinkedHashSet<>();
        if (!ontologyText.isBlank()) {
            try {
                ontModel = OntologyTurtleCodec.parseRdfModel(ontologyText);
                StudioSourceSupport.parseOwlOntology(ontologyText);
                for (Statement st : ontModel.filter(null, RDF.TYPE, OWL.CLASS)) {
                    if (st.getSubject() instanceof IRI) declaredClasses.add(st.getSubject().stringValue());
                }
                for (Statement st : ontModel.filter(null, RDF.TYPE, RDFS.CLASS)) {
                    if (st.getSubject() instanceof IRI) declaredClasses.add(st.getSubject().stringValue());
                }
                for (Statement st : ontModel.filter(null, RDF.TYPE, OWL.OBJECTPROPERTY)) {
                    if (st.getSubject() instanceof IRI) objProps.add(st.getSubject().stringValue());
                }
                for (Statement st : ontModel.filter(null, RDF.TYPE, OWL.DATATYPEPROPERTY)) {
                    if (st.getSubject() instanceof IRI) dataProps.add(st.getSubject().stringValue());
                }
                // Check class/property disjointness
                for (String p : objProps) {
                    if (dataProps.contains(p)) {
                        addIssue(issues, "ERROR", "PROPERTY_KIND_CONFLICT", p,
                                "Property is declared as both owl:ObjectProperty and owl:DatatypeProperty.");
                    }
                }
            } catch (Exception e) {
                addIssue(issues, "ERROR", "ONTOLOGY_PARSE_ERROR", "", msg(e));
            }
        }

        // 2. Parse Mappings + orphan/kind/slot/key-coverage checks
        if (!mappingText.isBlank()) {
            ObdaDocumentCodec.ParsedMappings parsedMap = ObdaDocumentCodec.parse(mappingText, isR2rml);
            if (parsedMap.parseError != null && !parsedMap.parseError.isBlank()) {
                addIssue(issues, "ERROR", "MAPPING_PARSE_ERROR", "", parsedMap.parseError);
            }
            for (ObdaDocumentCodec.ParsedTriplesMap tm : parsedMap.triplesMaps) {
                // Subject IRI template syntax check
                if (!tm.subjectTemplate.isBlank()) {
                    String probe = tm.subjectTemplate.replaceAll("\\{[^{}]+}", "identifier");
                    try {
                        StudioSourceSupport.checkAbsoluteIriTerm(probe);
                    } catch (Exception e) {
                        addIssue(issues, "ERROR", "INVALID_IRI_TEMPLATE", tm.mappingId,
                                "Subject IRI template is invalid: " + tm.subjectTemplate);
                    }
                }

                // Class reference check
                for (String cls : tm.classIris) {
                    if (!declaredClasses.isEmpty() && !declaredClasses.contains(cls)
                            && !cls.startsWith("http://www.w3.org/")) {
                        addIssue(issues, "WARNING", "ORPHAN_CLASS_MAPPING", tm.mappingId,
                                "Mapping targets undeclared class: " + cls);
                    }
                }

                // Property kind disjointness check
                for (ObdaDocumentCodec.PropertyBinding b : tm.propertyBindings) {
                    if (b.objectProperty && dataProps.contains(b.propertyIri)) {
                        addIssue(issues, "ERROR", "MAPPING_PROPERTY_KIND_MISMATCH", tm.mappingId,
                                "Mapping emits IRI object for owl:DatatypeProperty: " + b.propertyIri);
                    } else if (!b.objectProperty && objProps.contains(b.propertyIri)) {
                        addIssue(issues, "ERROR", "MAPPING_PROPERTY_KIND_MISMATCH", tm.mappingId,
                                "Mapping emits literal value for owl:ObjectProperty: " + b.propertyIri);
                    }
                }

                // {slot} column check against SQL projection + catalog schema + key determinant coverage
                Set<String> selectCols = ObdaDocumentCodec.extractSelectColumns(tm.sourceSql);
                RelationCatalogResolver.RelationEntry relEntry = catalog == null ? null : catalog.find(tm.relationRef);
                Set<String> availableCols = new LinkedHashSet<>();
                if (!selectCols.isEmpty()) {
                    availableCols.addAll(selectCols);
                } else if (relEntry != null) {
                    for (RelationCatalogResolver.ColumnInfo c : relEntry.columns) availableCols.add(c.name);
                }

                Set<String> allSlots = new LinkedHashSet<>(ObdaDocumentCodec.extractTemplateSlots(tm.subjectTemplate));
                for (ObdaDocumentCodec.PropertyBinding b : tm.propertyBindings) {
                    if (b.objectProperty) {
                        allSlots.addAll(ObdaDocumentCodec.extractTemplateSlots(b.targetIriTemplate));
                    } else if (b.column != null && !b.column.isBlank()) {
                        allSlots.add(b.column);
                    }
                }
                if (!availableCols.isEmpty()) {
                    for (String slot : allSlots) {
                        if (!availableCols.contains(slot)) {
                            addIssue(issues, "ERROR", "UNKNOWN_MAPPING_COLUMN", tm.mappingId,
                                    "Placeholder {" + slot + "} is missing from SQL projection / source columns.");
                        }
                    }
                }
                // Key / determinant coverage check on subject IRI template
                if (relEntry != null && !relEntry.keyColumns.isEmpty()) {
                    Set<String> subjSlots = ObdaDocumentCodec.extractTemplateSlots(tm.subjectTemplate);
                    for (String keyCol : relEntry.keyColumns) {
                        if (!subjSlots.contains(keyCol)) {
                            addIssue(issues, "WARNING", "INCOMPLETE_KEY_TEMPLATE", tm.mappingId,
                                    "Subject IRI template omits key column '" + keyCol
                                            + "' from " + relEntry.id + " (" + relEntry.sourceType + ").");
                        }
                    }
                }
            }
        }

        // 3. SHACL shape graph syntax + optional facts.nq validation via RDF4J ShaclSail
        if (!shapesText.isBlank()) {
            try {
                validateShaclAndFacts(shapesText, factsText, issues);
            } catch (Exception e) {
                addIssue(issues, "ERROR", "SHACL_PARSE_ERROR", "shapes.ttl", msg(e));
            }
        }

        // 4. Offline Action & Workflow vocabulary regression check
        try {
            StudioSourceSupport.validateWorkspaceActionsOffline(candidateDraft);
        } catch (Exception e) {
            addIssue(issues, "ERROR", "ACTION_VOCABULARY_BROKEN", "actions", msg(e));
        }

        // 5. Tier 2 online Ontop compilation + validation (only when JDBC URL is configured and reachable)
        boolean onlineValidated = false;
        boolean onlineAttempted = false;
        Properties jdbc = StudioSourceSupport.parseJdbcProperties(candidateDraft.path("documents").path("jdbc").asText(""));
        if (!jdbc.getProperty("jdbc.url", "").isBlank() && !mappingText.isBlank() && countSeverity(issues, "ERROR") == 0) {
            onlineAttempted = true;
            try {
                ObjectNode res = StudioSourceSupport.runOntopOperation(candidateDraft, "validate", "", dataDir);
                if (res.path("ok").asBoolean(false)) {
                    onlineValidated = true;
                } else {
                    addIssue(issues, "ERROR", "ONTOP_VALIDATION_ERROR", "ontop",
                            res.path("message").asText("Ontop validation failed."));
                }
            } catch (Exception e) {
                String m = msg(e);
                String lower = m.toLowerCase();
                if (lower.contains("connection refused") || lower.contains("communications link")
                        || lower.contains("unable to connect") || lower.contains("no suitable driver")) {
                    addIssue(issues, "WARNING", "ONLINE_CHECK_SKIPPED", "jdbc",
                            "JDBC source unreachable; completed offline static validation only.");
                } else {
                    addIssue(issues, "ERROR", "ONTOP_VALIDATION_ERROR", "ontop", m);
                }
            }
        }

        int errorCount = countSeverity(issues, "ERROR");
        int warningCount = countSeverity(issues, "WARNING");
        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("valid", errorCount == 0)
                .put("errorCount", errorCount)
                .put("warningCount", warningCount)
                .put("onlineAttempted", onlineAttempted)
                .put("onlineValidated", onlineValidated);
        out.set("issues", issues);
        return out;
    }

    private static void validateShaclAndFacts(String shapesText, String factsText, ArrayNode issues) throws Exception {
        OntologyTurtleCodec.parseRdfModel(shapesText);
        ShaclSail sail = new ShaclSail(new MemoryStore());
        SailRepository repo = new SailRepository(sail);
        repo.init();
        try (SailRepositoryConnection conn = repo.getConnection()) {
            conn.begin();
            conn.add(new StringReader(shapesText), "https://example.org/dy-ontop/base/", RDFFormat.TURTLE,
                    RDF4J.SHACL_SHAPE_GRAPH);
            conn.commit();

            if (factsText != null && !factsText.isBlank()) {
                Model facts = StudioSourceSupport.readFactsNQuads(factsText);
                if (!facts.isEmpty()) {
                    conn.begin();
                    conn.add(facts);
                    try {
                        conn.commit();
                    } catch (RepositoryException ex) {
                        Throwable cause = ex.getCause();
                        if (cause instanceof ShaclSailValidationException) {
                            Model report = ((ShaclSailValidationException) cause).validationReportAsModel();
                            int count = 0;
                            for (Statement st : report.filter(null, RDF.TYPE, SHACL.VALIDATION_RESULT)) {
                                if (count++ >= 20) break;
                                Resource vr = st.getSubject();
                                String focus = firstStr(report, vr, SHACL.FOCUS_NODE);
                                String path = firstStr(report, vr, SHACL.RESULT_PATH);
                                String detail = firstStr(report, vr, SHACL.RESULT_MESSAGE);
                                addIssue(issues, "WARNING", "SHACL_FACTS_VIOLATION", focus,
                                        (detail.isEmpty() ? "Existing facts.nq violates SHACL constraint" : detail)
                                                + (path.isEmpty() ? "" : " (" + path + ")"));
                            }
                        }
                        conn.rollback();
                    }
                }
            }
        } finally {
            repo.shutDown();
        }
    }

    private static int countSeverity(ArrayNode issues, String severity) {
        int c = 0;
        for (int i = 0; i < issues.size(); i++) {
            if (severity.equals(issues.get(i).path("severity").asText())) c++;
        }
        return c;
    }

    private static void addIssue(ArrayNode issues, String severity, String code, String target, String message) {
        issues.addObject()
                .put("severity", severity)
                .put("code", code)
                .put("target", target == null ? "" : target)
                .put("message", message == null ? "" : message);
    }

    private static String firstStr(Model m, Resource s, IRI p) {
        for (Statement st : m.filter(s, p, null)) return st.getObject().stringValue();
        return "";
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isBlank()) ? e.getClass().getSimpleName() : m;
    }
}

package it.unibz.inf.ontop.studio.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.action.function.FunctionEvaluator;
import it.unibz.inf.ontop.action.function.FunctionKind;
import it.unibz.inf.ontop.action.function.FunctionPushdownTranspiler;
import it.unibz.inf.ontop.action.function.OntologyFunctionSpec;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.StudioToolValidationException;
import it.unibz.inf.ontop.studio.modeler.OntologyTurtleCodec;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Manages read-only Ontology Functions & Actions inspection (zero disk write),
 * draft staging under .dyontop/actions/, starter template loading, DuckDB rollback sandbox
 * test-suite runs, and 3-topology CAS publish (FILES / ZIP / UNBOUND).
 */
public final class FunctionActionDraftService {
    public static final String ACTIONS_DIR = ".dyontop/actions";
    public static final String SESSION_FILE = ".dyontop/actions/session.json";
    public static final String DRAFT_FUNCTIONS = ".dyontop/actions/functions.draft.json";
    public static final String DRAFT_ACTIONS_TTL = ".dyontop/actions/actions.draft.ttl";
    public static final String DRAFT_WRITES_YAML = ".dyontop/actions/writes.draft.yaml";
    public static final String DRAFT_ONTOLOGY_TTL = ".dyontop/actions/ontology.draft.ttl";
    public static final String DRAFT_MAPPING_OBDA = ".dyontop/actions/mapping.draft.obda";
    public static final String DRAFT_SHAPES_TTL = ".dyontop/actions/shapes.draft.ttl";
    public static final String DRAFT_TESTS_DIR = ".dyontop/actions/tests";

    private static final int MAX_DRAFT_BYTES = 1024 * 1024;
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();

    private FunctionActionDraftService() {}

    public static final class Baseline {
        public final String topology; // FILES | ZIP | UNBOUND
        public final ObjectNode status;
        public final ObjectNode workspaceDraft;
        public final String configRevision;
        public final String workspaceZipPath;
        public final String mappingFormat;
        public final String ontologyText;
        public final String mappingText;
        public final String shapesText;
        public final String functionsText;
        public final String actionsTtl;
        public final String writesYaml;
        public final Map<String, String> baseDigests;

        Baseline(String topology, ObjectNode status, ObjectNode workspaceDraft, String configRevision,
                 String workspaceZipPath, String mappingFormat, String ontologyText, String mappingText,
                 String shapesText, String functionsText, String actionsTtl, String writesYaml,
                 Map<String, String> baseDigests) {
            this.topology = topology;
            this.status = status;
            this.workspaceDraft = workspaceDraft;
            this.configRevision = configRevision;
            this.workspaceZipPath = workspaceZipPath;
            this.mappingFormat = mappingFormat;
            this.ontologyText = ontologyText;
            this.mappingText = mappingText;
            this.shapesText = shapesText;
            this.functionsText = functionsText;
            this.actionsTtl = actionsTtl;
            this.writesYaml = writesYaml;
            this.baseDigests = baseDigests;
        }
    }

    public static Baseline readBaseline(Path projectRoot) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectNode status = StudioSourceSupport.readProjectOntologyStatus(root);
        ObjectNode config = status.path("config").isObject()
                ? (ObjectNode) status.path("config")
                : StudioSourceSupport.json().createObjectNode();
        String configRevision = status.path("revision").asText("");
        JsonNode files = config.path("files");
        String zipRel = config.path("workspace").asText("");

        boolean hasFileRoles = files.has("ontology") || files.has("mapping") || files.has("shapes")
                || files.has("functions") || files.has("definitions") || files.has("writes");
        String topology = hasFileRoles ? "FILES" : (!zipRel.isBlank() ? "ZIP" : "UNBOUND");

        String zipSha = "";
        if (!zipRel.isBlank()) {
            Path zipPath = StudioSourceSupport.projectLocalFile(root, zipRel);
            if (Files.isRegularFile(zipPath, LinkOption.NOFOLLOW_LINKS)) {
                zipSha = sha256Base64(StudioSourceSupport.readProjectBytes(zipPath, MAX_DRAFT_BYTES));
            }
        }

        ObjectNode ws = StudioSourceSupport.readProjectOntologyDraft(root);
        JsonNode docs = ws.path("documents");
        String fmt = ws.path("format").asText("obda");
        String ont = docs.path("ontology").asText("");
        String map = docs.path("mapping").asText("");
        String shp = docs.path("shapes").asText("");
        String fns = docs.path("functions").asText("");
        String acts = docs.path("definitions").asText("");
        String wr = docs.path("writes").asText("");

        Map<String, String> digests = new LinkedHashMap<>();
        digests.put("configRevision", configRevision);
        digests.put("workspaceZipSha256", zipSha);
        digests.put("ontologySha256", sha256Text(ont));
        digests.put("mappingSha256", sha256Text(map));
        digests.put("shapesSha256", sha256Text(shp));
        digests.put("functionsSha256", sha256Text(fns));
        digests.put("definitionsSha256", sha256Text(acts));
        digests.put("writesSha256", sha256Text(wr));

        return new Baseline(topology, status, ws, configRevision, zipRel, fmt,
                ont, map, shp, fns, acts, wr, digests);
    }

    public static ObjectNode loadScene(Path projectRoot, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        Baseline base = readBaseline(root);
        JsonNode session = readSessionIfExists(root);
        boolean hasDraft = session != null;

        String ont = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_ONTOLOGY_TTL), base.ontologyText) : base.ontologyText;
        String map = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_MAPPING_OBDA), base.mappingText) : base.mappingText;
        String shp = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_SHAPES_TTL), base.shapesText) : base.shapesText;
        String fnsText = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_FUNCTIONS), base.functionsText) : base.functionsText;
        String actsTtl = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_ACTIONS_TTL), base.actionsTtl) : base.actionsTtl;
        String wrYaml = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_WRITES_YAML), base.writesYaml) : base.writesYaml;

        boolean baseConflict = false;
        Set<String> modifiedRoles = new LinkedHashSet<>();
        String draftRevision = "";
        if (hasDraft) {
            draftRevision = session.path("draftRevision").asText("");
            JsonNode storedBase = session.path("baseDigests");
            for (Map.Entry<String, String> e : base.baseDigests.entrySet()) {
                if (!storedBase.path(e.getKey()).asText("").equals(e.getValue())) {
                    baseConflict = true;
                    break;
                }
            }
            for (JsonNode r : session.path("modifiedRoles")) modifiedRoles.add(r.asText());
        }

        FunctionCatalog catalog = FunctionCatalog.empty();
        String functionsError = "";
        try {
            catalog = FunctionCatalog.parse(fnsText);
        } catch (Exception e) {
            functionsError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }

        ArrayNode functionsArr = mapper.createArrayNode();
        for (OntologyFunctionSpec spec : catalog.all()) {
            ObjectNode fnNode = FunctionCatalog.specToJson(spec);
            Map<String, String> colMap = new LinkedHashMap<>();
            Map<String, String> sparqlMap = new LinkedHashMap<>();
            for (OntologyFunctionSpec.InputBinding b : spec.getInputs().values()) {
                if (b.getSourceKind() == OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                    colMap.put(b.getVarName(), toSqlIdent(b.getVarName()));
                    sparqlMap.put(b.getVarName(), b.getVarName());
                }
            }
            var sqlPg = FunctionPushdownTranspiler.toSqlExpression(spec, colMap, "postgresql");
            var sqlDuck = FunctionPushdownTranspiler.toSqlExpression(spec, colMap, "duckdb");
            var sparql = FunctionPushdownTranspiler.toSparqlBind(spec, sparqlMap, spec.getId());
            fnNode.put("sqlPushdownSupported", sqlPg.isPresent());
            fnNode.put("sqlPushdownPostgres", sqlPg.orElse(""));
            fnNode.put("sqlPushdownDuckDb", sqlDuck.orElse(""));
            fnNode.put("sparqlBindSupported", sparql.isPresent());
            fnNode.put("sparqlBindPreview", sparql.orElse(""));
            functionsArr.add(fnNode);
        }

        ArrayNode actionsArr = mapper.createArrayNode();
        String actionsError = "";
        if (!actsTtl.isBlank() && !wrYaml.isBlank()) {
            try {
                String dataSource = extractDataSource(wrYaml);
                ActionRegistry registry = ActionRegistry.load(
                        dataSource,
                        new ByteArrayInputStream(actsTtl.getBytes(StandardCharsets.UTF_8)),
                        new ByteArrayInputStream(wrYaml.getBytes(StandardCharsets.UTF_8)),
                        catalog);
                JsonNode yamlRoot = YAML.readTree(wrYaml);
                Model actsModel = OntologyTurtleCodec.parseRdfModel(actsTtl);
                Map<String, String> ontPrefixes = new LinkedHashMap<>();
                try { ontPrefixes.putAll(OntologyTurtleCodec.parseOntology(ont).prefixes); } catch (Exception ignored) {}
                Map<String, JsonNode> mappingByAction = new LinkedHashMap<>();
                for (JsonNode m : yamlRoot.path("mappings")) {
                    mappingByAction.put(m.path("actionIri").asText() + "@" + m.path("actionVersion").asText(), m);
                }
                // Enumerate all actions via describe using mapping keys so callers see full draft schema without auth gate.
                for (Map.Entry<String, JsonNode> e : mappingByAction.entrySet()) {
                    JsonNode m = e.getValue();
                    String iri = m.path("actionIri").asText();
                    String ver = m.path("actionVersion").asText();
                    var descOpt = registry.describe(iri, ver);
                    if (descOpt.isEmpty()) continue;
                    ActionRegistry.ActionType type = descOpt.get();
                    ObjectNode actNode = mapper.createObjectNode()
                            .put("actionIri", type.getActionIri())
                            .put("actionVersion", type.getActionVersion())
                            .put("targetClassIri", type.getTargetClass())
                            .put("targetMode", type.getTargetMode())
                            .put("concurrencyMode", type.getConcurrencyMode().name())
                            .put("weakConcurrency", type.isWeakConcurrency())
                            .put("dialect", type.getDialect())
                            .put("dataSource", dataSource)
                            .put("table", firstStepTable(m))
                            .put("sqlPreview", firstStepSql(m));
                    ArrayNode guards = actNode.putArray("functionGuards");
                    type.getFunctionGuards().forEach(guards::add);
                    ObjectNode origs = actNode.putObject("expectedOriginals");
                    type.getExpectedOriginals().forEach(origs::put);
                    ArrayNode params = actNode.putArray("parameters");
                    for (ActionRegistry.Parameter p : type.getInputs()) {
                        params.addObject()
                                .put("name", p.getName())
                                .put("datatype", p.getDatatype() == null ? "" : p.getDatatype())
                                .put("required", p.isRequired());
                    }
                    VisualActionCompiler.enrichActionNode(actNode, type, m, yamlRoot, actsModel, ontPrefixes);
                    actionsArr.add(actNode);
                }
            } catch (Exception e) {
                actionsError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }

        ArrayNode suitesArr = mapper.createArrayNode();
        for (ActionTestSuiteSpec suite : readSuites(root)) {
            suitesArr.add(suite.toJson());
        }

        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("hasDraft", hasDraft)
                .put("topology", base.topology)
                .put("workspaceZip", base.workspaceZipPath)
                .put("draftRevision", draftRevision)
                .put("baseConflict", baseConflict)
                .put("functionsError", functionsError)
                .put("actionsError", actionsError)
                .put("functionsText", fnsText)
                .put("actionsTtl", actsTtl)
                .put("writesYaml", wrYaml)
                .put("shapesText", shp);
        ObjectNode bd = out.putObject("baseDigests");
        base.baseDigests.forEach(bd::put);
        ArrayNode mr = out.putArray("modifiedRoles");
        modifiedRoles.forEach(mr::add);
        out.set("functions", functionsArr);
        out.set("actions", actionsArr);
        out.set("testSuites", suitesArr);
        return out;
    }

    public static ObjectNode evalFunction(Path projectRoot, JsonNode request) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        OntologyFunctionSpec spec;
        if (request.has("spec") && request.get("spec").isObject()) {
            spec = FunctionCatalog.parseSpec(request.get("spec"));
        } else {
            ObjectNode scene = loadScene(root, StudioSourceSupport.defaultDataDirectory());
            FunctionCatalog cat = FunctionCatalog.parse(scene.path("functionsText").asText(""));
            String id = request.path("functionId").asText("");
            spec = cat.get(id).orElseThrow(() -> new IllegalArgumentException("Function not found: " + id));
        }
        Map<String, Value> bindings = new LinkedHashMap<>();
        JsonNode inputsNode = request.path("inputs");
        for (OntologyFunctionSpec.InputBinding b : spec.getInputs().values()) {
            JsonNode valNode = inputsNode.path(b.getVarName());
            if (valNode.isMissingNode() || valNode.isNull() || (valNode.isTextual() && valNode.textValue().isEmpty())) {
                bindings.put(b.getVarName(), null);
                continue;
            }
            String dtStr = b.getDatatype().isEmpty() ? XSD.STRING.stringValue() : b.getDatatype();
            if (valNode.isBoolean()) {
                bindings.put(b.getVarName(), RDF.createLiteral(valNode.booleanValue()));
            } else if (valNode.isNumber()) {
                bindings.put(b.getVarName(), RDF.createLiteral(valNode.decimalValue().toPlainString(),
                        XSD.INTEGER.stringValue().equals(dtStr) ? XSD.INTEGER : XSD.DECIMAL));
            } else {
                bindings.put(b.getVarName(), RDF.createLiteral(valNode.asText(), RDF.createIRI(dtStr)));
            }
        }

        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("functionId", spec.getId())
                .put("kind", spec.getKind().name())
                .put("returnDatatype", spec.getReturnDatatype().stringValue());
        if (spec.getKind() == FunctionKind.DERIVED_PROPERTY) {
            Literal result = FunctionEvaluator.evaluateDerived(spec, bindings);
            if (result == null) {
                out.putNull("result");
            } else {
                out.put("result", result.getLabel());
                out.put("resultDatatype", result.getDatatype().stringValue());
            }
        } else {
            FunctionEvaluator.GuardOutcome outcome = FunctionEvaluator.evaluateGuard(spec, bindings);
            out.put("result", outcome.isPassed())
                    .put("passed", outcome.isPassed())
                    .put("violationCode", outcome.getViolationCode())
                    .put("renderedMessage", outcome.getMessage());
        }

        Map<String, String> colMap = new LinkedHashMap<>();
        Map<String, String> sparqlMap = new LinkedHashMap<>();
        if (request.path("columnMap").isObject()) {
            request.path("columnMap").fields().forEachRemaining(e -> colMap.put(e.getKey(), e.getValue().asText()));
        } else {
            for (OntologyFunctionSpec.InputBinding b : spec.getInputs().values()) {
                if (b.getSourceKind() == OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                    colMap.put(b.getVarName(), toSqlIdent(b.getVarName()));
                }
            }
        }
        for (OntologyFunctionSpec.InputBinding b : spec.getInputs().values()) {
            if (b.getSourceKind() == OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                sparqlMap.put(b.getVarName(), b.getVarName());
            }
        }
        var sqlPg = FunctionPushdownTranspiler.toSqlExpression(spec, colMap, "postgresql");
        var sqlDuck = FunctionPushdownTranspiler.toSqlExpression(spec, colMap, "duckdb");
        var sparql = FunctionPushdownTranspiler.toSparqlBind(spec, sparqlMap, spec.getId());
        out.put("sqlPushdownSupported", sqlPg.isPresent())
                .put("sqlPushdownPostgres", sqlPg.orElse(""))
                .put("sqlPushdownDuckDb", sqlDuck.orElse(""))
                .put("sparqlBindSupported", sparql.isPresent())
                .put("sparqlBindPreview", sparql.orElse(""));
        return out;
    }

    private static final List<String> ALLOWED_PROPOSAL_KEYS = List.of(
            "functionsText", "upsertFunction", "removeFunctionId",
            "actionsTtl", "writesYaml", "shapesText", "ontologyText", "mappingText",
            "testSuite", "ops");
    private static final Set<String> ALLOWED_APPLY_KEYS = Set.of(
            "operation", "functionsText", "upsertFunction", "removeFunctionId",
            "actionsTtl", "writesYaml", "shapesText", "ontologyText", "mappingText",
            "testSuite", "ops");
    private static final List<String> ALLOWED_OPS = List.of(
            "UPSERT_FUNCTION", "REMOVE_FUNCTION", "SET_CONCURRENCY_MODE",
            "UPSERT_VISUAL_ACTION", "REMOVE_ACTION");
    private static final List<String> ALLOWED_CONCURRENCY_MODES = List.of(
            "KEY_AND_ROW_VERSION", "KEY_AND_MODIFIED_ORIGINALS", "KEY_ONLY");
    private static final String EXPECTED_PROPOSAL_SHAPE =
            "{functionsText?, upsertFunction?, removeFunctionId?, actionsTtl?, writesYaml?, shapesText?, ontologyText?, mappingText?, testSuite?, ops?: [{op, ...}]}";

    public static ObjectNode applyOps(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper jsonMapper = StudioSourceSupport.json();
        ArrayNode validationErrors = jsonMapper.createArrayNode();
        if (request == null || !request.isObject()) {
            validationErrors.add(StudioToolValidationException.errorItem("", request == null ? "null" : request.getNodeType().name(),
                    "Function/action proposal must be a JSON object.", null));
            throw StudioToolValidationException.validationErrors(
                    "Function/action proposal must be a JSON object.", validationErrors,
                    functionActionAllowedValues(jsonMapper), EXPECTED_PROPOSAL_SHAPE);
        }
        int mutationCount = 0;
        var fieldIt = request.fieldNames();
        while (fieldIt.hasNext()) {
            String key = fieldIt.next();
            if (!ALLOWED_APPLY_KEYS.contains(key)) {
                validationErrors.add(StudioToolValidationException.errorItem(key, key,
                        "Unknown top-level field '" + key + "' in function/action proposal.", ALLOWED_PROPOSAL_KEYS));
                continue;
            }
            if (!"operation".equals(key)) {
                if ("ops".equals(key)) {
                    JsonNode opsVal = request.get(key);
                    if (!opsVal.isArray()) {
                        validationErrors.add(StudioToolValidationException.errorItem("ops", opsVal.getNodeType().name(),
                                "Field 'ops' must be an array.", null));
                    } else {
                        mutationCount += opsVal.size();
                    }
                } else {
                    mutationCount++;
                }
            }
        }
        if (mutationCount == 0 && validationErrors.size() == 0) {
            validationErrors.add(StudioToolValidationException.errorItem("proposal", "{}",
                    "Proposal contains no changes. Supply at least one of: " + String.join(", ", ALLOWED_PROPOSAL_KEYS) + ".",
                    ALLOWED_PROPOSAL_KEYS));
        }

        // Pre-validate ops, functionsText, upsertFunction, and testSuite before touching .dyontop/actions/.
        if (request.has("functionsText")) {
            if (!request.get("functionsText").isTextual()) {
                validationErrors.add(StudioToolValidationException.errorItem("functionsText", request.get("functionsText").getNodeType().name(),
                        "Field 'functionsText' must be a JSON text string.", null));
            } else {
                try {
                    FunctionCatalog.parse(request.get("functionsText").textValue());
                } catch (Exception e) {
                    validationErrors.add(StudioToolValidationException.errorItem("functionsText", "functions.json",
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null));
                }
            }
        }
        if (request.has("upsertFunction")) {
            if (!request.get("upsertFunction").isObject()) {
                validationErrors.add(StudioToolValidationException.errorItem("upsertFunction", request.get("upsertFunction").getNodeType().name(),
                        "Field 'upsertFunction' must be a JSON object matching OntologyFunctionSpec.", null));
            } else {
                try {
                    FunctionCatalog.parseSpec(request.get("upsertFunction"));
                } catch (Exception e) {
                    validationErrors.add(StudioToolValidationException.errorItem("upsertFunction",
                            request.get("upsertFunction").path("id").asText(""),
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null));
                }
            }
        }
        if (request.has("removeFunctionId") && (!request.get("removeFunctionId").isTextual() || request.get("removeFunctionId").asText().isBlank())) {
            validationErrors.add(StudioToolValidationException.errorItem("removeFunctionId", request.path("removeFunctionId").asText(""),
                    "Field 'removeFunctionId' must be a non-blank string.", null));
        }
        if (request.has("testSuite")) {
            if (!request.get("testSuite").isObject()) {
                validationErrors.add(StudioToolValidationException.errorItem("testSuite", request.get("testSuite").getNodeType().name(),
                        "Field 'testSuite' must be a JSON object matching ActionTestSuiteSpec.", null));
            } else {
                try {
                    ActionTestSuiteSpec.parse(request.get("testSuite").toString());
                } catch (Exception e) {
                    validationErrors.add(StudioToolValidationException.errorItem("testSuite",
                            request.get("testSuite").path("id").asText(""),
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null));
                }
            }
        }
        if (request.has("ops") && request.get("ops").isArray()) {
            JsonNode opsArr = request.get("ops");
            for (int i = 0; i < opsArr.size(); i++) {
                JsonNode op = opsArr.get(i);
                String opPath = "ops[" + i + "]";
                if (!op.isObject()) {
                    validationErrors.add(StudioToolValidationException.errorItem(opPath, op.getNodeType().name(),
                            "Each ops entry must be an object.", null));
                    continue;
                }
                String kind = op.path("op").asText("").trim();
                if (!ALLOWED_OPS.contains(kind)) {
                    validationErrors.add(StudioToolValidationException.errorItem(opPath + ".op", kind,
                            "Unsupported function/action op '" + kind + "'. Choose one of: " + String.join(", ", ALLOWED_OPS) + ".",
                            ALLOWED_OPS));
                    continue;
                }
                if ("UPSERT_FUNCTION".equals(kind)) {
                    if (!op.path("spec").isObject()) {
                        validationErrors.add(StudioToolValidationException.errorItem(opPath + ".spec", op.path("spec").getNodeType().name(),
                                "UPSERT_FUNCTION requires a 'spec' object.", null));
                    } else {
                        try {
                            FunctionCatalog.parseSpec(op.path("spec"));
                        } catch (Exception e) {
                            validationErrors.add(StudioToolValidationException.errorItem(opPath + ".spec",
                                    op.path("spec").path("id").asText(""),
                                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null));
                        }
                    }
                } else if ("REMOVE_FUNCTION".equals(kind)) {
                    if (op.path("id").asText("").isBlank()) {
                        validationErrors.add(StudioToolValidationException.errorItem(opPath + ".id", "",
                                "REMOVE_FUNCTION requires a non-blank 'id'.", null));
                    }
                } else if ("SET_CONCURRENCY_MODE".equals(kind)) {
                    String mode = op.path("concurrencyMode").asText("").trim();
                    if (!ALLOWED_CONCURRENCY_MODES.contains(mode)) {
                        validationErrors.add(StudioToolValidationException.errorItem(opPath + ".concurrencyMode", mode,
                                "Unsupported concurrencyMode '" + mode + "'. Choose one of: " + String.join(", ", ALLOWED_CONCURRENCY_MODES) + ".",
                                ALLOWED_CONCURRENCY_MODES));
                    }
                } else if ("UPSERT_VISUAL_ACTION".equals(kind)) {
                    try {
                        VisualActionCompiler.parseSpec(op.path("spec"));
                    } catch (Exception e) {
                        validationErrors.add(StudioToolValidationException.errorItem(opPath + ".spec",
                                op.path("spec").path("actionIri").asText(""),
                                e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null));
                    }
                } else if ("REMOVE_ACTION".equals(kind)) {
                    if (op.path("actionIri").asText("").isBlank()) {
                        validationErrors.add(StudioToolValidationException.errorItem(opPath + ".actionIri", "",
                                "REMOVE_ACTION requires a non-blank 'actionIri'.", null));
                    }
                }
            }
        }
        if (validationErrors.size() > 0) {
            throw StudioToolValidationException.validationErrors(
                    "Invalid function/action proposal (" + validationErrors.size() + " error(s)): "
                            + validationErrors.get(0).path("message").asText(),
                    validationErrors, functionActionAllowedValues(jsonMapper), EXPECTED_PROPOSAL_SHAPE);
        }

        Baseline base = readBaseline(root);
        JsonNode existing = readSessionIfExists(root);

        String ont = existing != null ? coalesce(readDraftIfExists(root, DRAFT_ONTOLOGY_TTL), base.ontologyText) : base.ontologyText;
        String map = existing != null ? coalesce(readDraftIfExists(root, DRAFT_MAPPING_OBDA), base.mappingText) : base.mappingText;
        String shp = existing != null ? coalesce(readDraftIfExists(root, DRAFT_SHAPES_TTL), base.shapesText) : base.shapesText;
        String fnsText = existing != null ? coalesce(readDraftIfExists(root, DRAFT_FUNCTIONS), base.functionsText) : base.functionsText;
        String actsTtl = existing != null ? coalesce(readDraftIfExists(root, DRAFT_ACTIONS_TTL), base.actionsTtl) : base.actionsTtl;
        String wrYaml = existing != null ? coalesce(readDraftIfExists(root, DRAFT_WRITES_YAML), base.writesYaml) : base.writesYaml;

        Set<String> modifiedRoles = new LinkedHashSet<>();
        if (existing != null) {
            for (JsonNode r : existing.path("modifiedRoles")) modifiedRoles.add(r.asText());
        }
        Map<String, String> suitesToWrite = new LinkedHashMap<>();

        if (request.has("functionsText") && request.get("functionsText").isTextual()) {
            fnsText = request.get("functionsText").textValue();
            FunctionCatalog.parse(fnsText);
            modifiedRoles.add("functions");
        }
        if (request.has("upsertFunction") && request.get("upsertFunction").isObject()) {
            FunctionCatalog current = FunctionCatalog.parse(fnsText);
            OntologyFunctionSpec spec = FunctionCatalog.parseSpec(request.get("upsertFunction"));
            Map<String, OntologyFunctionSpec> merged = new LinkedHashMap<>();
            for (OntologyFunctionSpec s : current.all()) merged.put(s.getId(), s);
            merged.put(spec.getId(), spec);
            fnsText = FunctionCatalog.of(merged.values()).toJson();
            modifiedRoles.add("functions");
        }
        if (request.has("removeFunctionId") && request.get("removeFunctionId").isTextual()) {
            String rmId = request.get("removeFunctionId").textValue();
            FunctionCatalog current = FunctionCatalog.parse(fnsText);
            List<OntologyFunctionSpec> kept = current.all().stream()
                    .filter(s -> !s.getId().equals(rmId)).collect(Collectors.toList());
            fnsText = FunctionCatalog.of(kept).toJson();
            modifiedRoles.add("functions");
        }
        if (request.has("actionsTtl") && request.get("actionsTtl").isTextual()) {
            actsTtl = request.get("actionsTtl").textValue();
            modifiedRoles.add("definitions");
        }
        if (request.has("writesYaml") && request.get("writesYaml").isTextual()) {
            wrYaml = request.get("writesYaml").textValue();
            modifiedRoles.add("writes");
        }
        if (request.has("shapesText") && request.get("shapesText").isTextual()) {
            shp = request.get("shapesText").textValue();
            modifiedRoles.add("shapes");
        }
        if (request.has("ontologyText") && request.get("ontologyText").isTextual()) {
            ont = request.get("ontologyText").textValue();
            modifiedRoles.add("ontology");
        }
        if (request.has("mappingText") && request.get("mappingText").isTextual()) {
            map = request.get("mappingText").textValue();
            modifiedRoles.add("mapping");
        }
        if (request.has("testSuite") && request.get("testSuite").isObject()) {
            ActionTestSuiteSpec suite = ActionTestSuiteSpec.parse(request.get("testSuite").toString());
            suitesToWrite.put(suite.id, suite.toJsonString());
        }
        if (request.has("ops") && request.get("ops").isArray()) {
            for (JsonNode op : request.get("ops")) {
                String kind = op.path("op").asText("").trim();
                if ("UPSERT_FUNCTION".equals(kind)) {
                    FunctionCatalog current = FunctionCatalog.parse(fnsText);
                    OntologyFunctionSpec spec = FunctionCatalog.parseSpec(op.path("spec"));
                    Map<String, OntologyFunctionSpec> merged = new LinkedHashMap<>();
                    for (OntologyFunctionSpec s : current.all()) merged.put(s.getId(), s);
                    merged.put(spec.getId(), spec);
                    fnsText = FunctionCatalog.of(merged.values()).toJson();
                    modifiedRoles.add("functions");
                } else if ("REMOVE_FUNCTION".equals(kind)) {
                    String rmId = op.path("id").asText("").trim();
                    FunctionCatalog current = FunctionCatalog.parse(fnsText);
                    List<OntologyFunctionSpec> kept = current.all().stream()
                            .filter(s -> !s.getId().equals(rmId)).collect(Collectors.toList());
                    fnsText = FunctionCatalog.of(kept).toJson();
                    modifiedRoles.add("functions");
                } else if ("SET_CONCURRENCY_MODE".equals(kind)) {
                    String actionIri = op.path("actionIri").asText("").trim();
                    String mode = op.path("concurrencyMode").asText("").trim();
                    actsTtl = replaceConcurrencyMode(actsTtl, actionIri, mode);
                    modifiedRoles.add("definitions");
                } else if ("UPSERT_VISUAL_ACTION".equals(kind)) {
                    VisualActionCompiler.VisualActionSpec spec = VisualActionCompiler.parseSpec(op.path("spec"));
                    FunctionCatalog cat = FunctionCatalog.empty();
                    try { cat = FunctionCatalog.parse(fnsText); } catch (Exception ignored) {}
                    VisualActionCompiler.CompiledResult compiled = VisualActionCompiler.upsertVisualAction(
                            actsTtl, wrYaml, spec, cat);
                    actsTtl = compiled.actionsTtl;
                    wrYaml = compiled.writesYaml;
                    modifiedRoles.add("definitions");
                    modifiedRoles.add("writes");
                } else if ("REMOVE_ACTION".equals(kind)) {
                    String actionIri = op.path("actionIri").asText("").trim();
                    String actionVersion = op.path("actionVersion").asText("").trim();
                    FunctionCatalog cat = FunctionCatalog.empty();
                    try { cat = FunctionCatalog.parse(fnsText); } catch (Exception ignored) {}
                    VisualActionCompiler.CompiledResult compiled = VisualActionCompiler.removeAction(
                            actsTtl, wrYaml, actionIri, actionVersion, cat);
                    actsTtl = compiled.actionsTtl;
                    wrYaml = compiled.writesYaml;
                    modifiedRoles.add("definitions");
                    modifiedRoles.add("writes");
                }
            }
        }

        writeDraftSession(root, base, existing, ont, map, shp, fnsText, actsTtl, wrYaml,
                modifiedRoles, suitesToWrite);
        return loadScene(root, dataDir);
    }

    private static ObjectNode functionActionAllowedValues(ObjectMapper mapper) {
        ObjectNode av = mapper.createObjectNode();
        av.set("topLevelKeys", StudioToolValidationException.toArrayNode(ALLOWED_PROPOSAL_KEYS));
        av.set("ops", StudioToolValidationException.toArrayNode(ALLOWED_OPS));
        av.set("concurrencyModes", StudioToolValidationException.toArrayNode(ALLOWED_CONCURRENCY_MODES));
        return av;
    }

    /** Stages a complete Maintenance Dispatch starter draft with 2 Ontology Functions, KEY_AND_MODIFIED_ORIGINALS action, SHACL postcondition, and 5-case suite. */
    public static ObjectNode loadStarterDraft(Path projectRoot, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Baseline base = readBaseline(root);
        JsonNode existing = readSessionIfExists(root);

        String ns = "https://example.org/maintenance/";
        String baseOnt = base.ontologyText == null ? "" : base.ontologyText.strip();
        String starterOntAdditions = ""
                + "\n@prefix dymaint: <" + ns + "> .\n"
                + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "dymaint:Equipment a owl:Class ; rdfs:label \"Equipment\"@en, \"设备\"@zh .\n"
                + "dymaint:tenant a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n"
                + "dymaint:equipmentId a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n"
                + "dymaint:temperatureC a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:decimal .\n"
                + "dymaint:lastNote a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n"
                + "dymaint:status a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:string .\n"
                + "dymaint:thermalRiskScore a owl:DatatypeProperty ; rdfs:domain dymaint:Equipment ; rdfs:range xsd:decimal ; rdfs:label \"Thermal Risk Score\"@en, \"热风险评分\"@zh .\n";
        String ont = baseOnt.isEmpty()
                ? "@prefix dymaint: <" + ns + "> .\n@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                + "dymaint:Maintenance a owl:Ontology .\n"
                + starterOntAdditions
                : ((baseOnt.contains(ns + "temperatureC") || baseOnt.contains("ex:temperatureC"))
                        ? baseOnt
                        : baseOnt + "\n" + starterOntAdditions);

        String map = base.mappingText == null ? "" : base.mappingText;
        if (!map.contains("equipment-dispatch-read")) {
            if ("r2rml".equals(base.mappingFormat)) {
                String r2rmlBlock = ""
                        + "\n@prefix rr: <http://www.w3.org/ns/r2rml#> .\n"
                        + "@prefix dymaint: <" + ns + "> .\n"
                        + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n"
                        + "<#equipment-dispatch-read>\n"
                        + "  rr:logicalTable [ rr:sqlQuery \"SELECT tenant_id, equipment_id, temperature_c, last_note, status FROM ops.equipment\" ] ;\n"
                        + "  rr:subjectMap [ rr:template \"" + ns + "eq/{tenant_id}/{equipment_id}\" ; rr:class dymaint:Equipment ] ;\n"
                        + "  rr:predicateObjectMap [ rr:predicate dymaint:tenant ; rr:objectMap [ rr:column \"tenant_id\" ; rr:datatype xsd:string ] ] ;\n"
                        + "  rr:predicateObjectMap [ rr:predicate dymaint:equipmentId ; rr:objectMap [ rr:column \"equipment_id\" ; rr:datatype xsd:string ] ] ;\n"
                        + "  rr:predicateObjectMap [ rr:predicate dymaint:temperatureC ; rr:objectMap [ rr:column \"temperature_c\" ; rr:datatype xsd:decimal ] ] ;\n"
                        + "  rr:predicateObjectMap [ rr:predicate dymaint:lastNote ; rr:objectMap [ rr:column \"last_note\" ; rr:datatype xsd:string ] ] ;\n"
                        + "  rr:predicateObjectMap [ rr:predicate dymaint:status ; rr:objectMap [ rr:column \"status\" ; rr:datatype xsd:string ] ] .\n";
                map = map.isBlank() ? r2rmlBlock.stripLeading() : map + "\n" + r2rmlBlock;
            } else {
                String block = "mappingId\tequipment-dispatch-read\n"
                        + "target\t\tdymaint:eq/{tenant_id}/{equipment_id} a dymaint:Equipment ; dymaint:tenant {tenant_id}^^xsd:string ; "
                        + "dymaint:equipmentId {equipment_id}^^xsd:string ; dymaint:temperatureC {temperature_c}^^xsd:decimal ; "
                        + "dymaint:lastNote {last_note}^^xsd:string ; dymaint:status {status}^^xsd:string .\n"
                        + "source\t\tSELECT tenant_id, equipment_id, temperature_c, last_note, status FROM ops.equipment\n";
                if (map.isBlank()) {
                    map = "[PrefixDeclaration]\ndymaint:\t" + ns + "\nxsd:\thttp://www.w3.org/2001/XMLSchema#\n\n"
                            + "[MappingDeclaration] @collection [[\n" + block + "]]\n";
                } else {
                    if (!map.contains("[PrefixDeclaration]")) {
                        map = "[PrefixDeclaration]\ndymaint:\t" + ns + "\nxsd:\thttp://www.w3.org/2001/XMLSchema#\n\n" + map;
                    } else {
                        StringBuilder missing = new StringBuilder();
                        if (!map.contains("dymaint:")) {
                            missing.append("dymaint:\t").append(ns).append('\n');
                        }
                        if (!map.contains("xsd:")) {
                            missing.append("xsd:\thttp://www.w3.org/2001/XMLSchema#\n");
                        }
                        if (missing.length() > 0) {
                            int hdrEnd = map.indexOf("[PrefixDeclaration]") + "[PrefixDeclaration]".length();
                            map = map.substring(0, hdrEnd) + "\n" + missing + map.substring(hdrEnd);
                        }
                    }
                    if (map.contains("]]")) {
                        map = map.substring(0, map.lastIndexOf("]]")) + "\n" + block + "]]\n";
                    } else {
                        map = map + "\n[MappingDeclaration] @collection [[\n" + block + "]]\n";
                    }
                }
            }
        }

        String shp = "@prefix ex: <" + ns + "> .\n"
                + "@prefix sh: <http://www.w3.org/ns/shacl#> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n"
                + "ex:EquipmentPostconditionShape a sh:NodeShape ;\n"
                + "    sh:targetClass ex:Equipment ;\n"
                + "    sh:property [\n"
                + "        sh:path ex:temperatureC ;\n"
                + "        sh:maxInclusive 150.0 ;\n"
                + "        sh:message \"Equipment temperature exceeds safe SHACL limit (150.0 C).\" ;\n"
                + "    ] .\n";

        Map<String, OntologyFunctionSpec.InputBinding> riskInputs = new LinkedHashMap<>();
        riskInputs.put("temp", new OntologyFunctionSpec.InputBinding(
                "temp", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, ns + "temperatureC", XSD.DECIMAL.stringValue()));
        OntologyFunctionSpec riskFn = new OntologyFunctionSpec(
                "thermal_risk_score",
                FunctionKind.DERIVED_PROPERTY,
                ns + "Equipment",
                ns + "thermalRiskScore",
                XSD.DECIMAL,
                riskInputs,
                "IF(COALESCE(temp, 0) > 80, ROUND((COALESCE(temp, 0) - 40) * 1.5, 2), ROUND(COALESCE(temp, 0) * 0.5, 2))",
                it.unibz.inf.ontop.action.function.PushdownMode.AUTO,
                "",
                "",
                "Thermal Risk Score (热风险评分)",
                "Computed field returning normalized thermal load score for Equipment instances.");

        Map<String, OntologyFunctionSpec.InputBinding> guardInputs = new LinkedHashMap<>();
        guardInputs.put("equipmentId", new OntologyFunctionSpec.InputBinding(
                "equipmentId", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, ns + "equipmentId", XSD.STRING.stringValue()));
        guardInputs.put("temp", new OntologyFunctionSpec.InputBinding(
                "temp", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, ns + "temperatureC", XSD.DECIMAL.stringValue()));
        guardInputs.put("status", new OntologyFunctionSpec.InputBinding(
                "status", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, ns + "status", XSD.STRING.stringValue()));
        OntologyFunctionSpec guardFn = new OntologyFunctionSpec(
                "dispatch_safety_guard",
                FunctionKind.PRECONDITION_GUARD,
                ns + "Equipment",
                "",
                XSD.BOOLEAN,
                guardInputs,
                "COALESCE(temp, 0) < 120 && UPPER(COALESCE(status, '')) != 'LOCKED_OUT'",
                it.unibz.inf.ontop.action.function.PushdownMode.AUTO,
                "EQUIPMENT_OVERHEAT_OR_LOCKED",
                "Equipment {equipmentId} cannot be dispatched at {temp} C (status={status}).",
                "Dispatch Safety Guard (派单安全前置守卫)",
                "Blocks dispatch when unit temperature reaches 120 C or status is LOCKED_OUT.");

        String fnsText = FunctionCatalog.of(List.of(riskFn, guardFn)).toJson();

        String actsTtl = "@prefix dy: <https://example.org/dy-ontop/action#> .\n"
                + "@prefix ex: <" + ns + "> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n"
                + "ex:dispatchMaintenanceV1 a dy:Action ;\n"
                + "    dy:actionIri ex:dispatchMaintenance ;\n"
                + "    dy:version \"1.0.0\" ;\n"
                + "    dy:target ex:existingEquipment ;\n"
                + "    dy:policy ex:maintenancePolicy ;\n"
                + "    dy:functionGuard ( \"dispatch_safety_guard\" ) ;\n"
                + "    dy:parameter ex:eqIdResult, ex:origTempResult, ex:origNoteResult, ex:origStatusResult, "
                + "ex:nextTempInput, ex:noteInput, ex:targetStatusInput ;\n"
                + "    dy:preconditions () .\n\n"
                + "ex:existingEquipment\n"
                + "    dy:class ex:Equipment ;\n"
                + "    dy:mode dy:Existing ;\n"
                + "    dy:concurrencyMode dy:KeyAndModifiedOriginals ;\n"
                + "    dy:tenantPredicate ex:tenant ;\n"
                + "    dy:keyPredicate ex:equipmentId ;\n"
                + "    dy:keyParameter \"equipmentId\" .\n\n"
                + "ex:eqIdResult dy:name \"equipmentId\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n"
                + "ex:origTempResult dy:name \"origTemp\" ; dy:source dy:Derived ; dy:datatype xsd:decimal ; dy:required false .\n"
                + "ex:origNoteResult dy:name \"origNote\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required false .\n"
                + "ex:origStatusResult dy:name \"origStatus\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required false .\n"
                + "ex:nextTempInput dy:name \"nextTemp\" ; dy:source dy:Input ; dy:datatype xsd:decimal ; dy:required true .\n"
                + "ex:noteInput dy:name \"note\" ; dy:source dy:Input ; dy:datatype xsd:string ; dy:required false ; dy:maxLength 500 .\n"
                + "ex:targetStatusInput dy:name \"targetStatus\" ; dy:source dy:Input ; dy:datatype xsd:string ; dy:required true ; dy:maxLength 64 .\n";

        String wrYaml = "schemaVersion: 1\n"
                + "relations:\n"
                + "  ops.equipment:\n"
                + "    tenantColumn: tenant_id\n"
                + "    keyColumn: equipment_id\n"
                + "policies:\n"
                + "  " + ns + "maintenancePolicy:\n"
                + "    roles: [maintenance_engineer]\n"
                + "mappings:\n"
                + "  - actionIri: " + ns + "dispatchMaintenance\n"
                + "    actionVersion: \"1.0.0\"\n"
                + "    dataSource: maintenance\n"
                + "    dialect: postgresql\n"
                + "    expectedOriginals:\n"
                + "      temperature_c: origTemp\n"
                + "      last_note: origNote\n"
                + "      status: origStatus\n"
                + "    bindings:\n"
                + "      inputs: [target, tenant]\n"
                + "      outputs:\n"
                + "        equipmentId: equipmentId\n"
                + "        origTemp: origTemp\n"
                + "        origNote: origNote\n"
                + "        origStatus: origStatus\n"
                + "      select: |\n"
                + "        PREFIX ex: <" + ns + ">\n"
                + "        SELECT ?equipmentId ?origTemp ?origNote ?origStatus WHERE {\n"
                + "          ?target a ex:Equipment ; ex:tenant ?tenant ; ex:equipmentId ?equipmentId .\n"
                + "          OPTIONAL { ?target ex:temperatureC ?origTemp . }\n"
                + "          OPTIONAL { ?target ex:lastNote ?origNote . }\n"
                + "          OPTIONAL { ?target ex:status ?origStatus . }\n"
                + "        }\n"
                + "    steps:\n"
                + "      - id: dispatch\n"
                + "        operation: UPDATE\n"
                + "        sql: |\n"
                + "          UPDATE ops.equipment\n"
                + "             SET status = ?, last_note = ?, temperature_c = ?\n"
                + "           WHERE tenant_id = ? AND equipment_id = ?\n"
                + "             AND temperature_c IS NOT DISTINCT FROM ?\n"
                + "             AND last_note IS NOT DISTINCT FROM ?\n"
                + "             AND status IS NOT DISTINCT FROM ?\n"
                + "        parameters:\n"
                + "          - { parameter: targetStatus, jdbcType: VARCHAR }\n"
                + "          - { parameter: note, jdbcType: VARCHAR, onAbsent: setNull }\n"
                + "          - { parameter: nextTemp, jdbcType: DECIMAL }\n"
                + "          - { parameter: tenant, jdbcType: VARCHAR }\n"
                + "          - { parameter: equipmentId, jdbcType: VARCHAR }\n"
                + "          - { parameter: origTemp, jdbcType: DECIMAL, onAbsent: setNull }\n"
                + "          - { parameter: origNote, jdbcType: VARCHAR, onAbsent: setNull }\n"
                + "          - { parameter: origStatus, jdbcType: VARCHAR, onAbsent: setNull }\n"
                + "        expectedRows: { min: 1, max: 1 }\n";

        List<String> ddl = List.of(
                "CREATE SCHEMA IF NOT EXISTS ops",
                "DROP TABLE IF EXISTS ops.equipment",
                "CREATE TABLE ops.equipment (tenant_id VARCHAR, equipment_id VARCHAR, temperature_c DECIMAL(10, 2), last_note VARCHAR, status VARCHAR, PRIMARY KEY (tenant_id, equipment_id))");
        List<ActionTestSuiteSpec.FixtureColumn> fixtureCols = List.of(
                new ActionTestSuiteSpec.FixtureColumn("tenant_id", "VARCHAR", true),
                new ActionTestSuiteSpec.FixtureColumn("equipment_id", "VARCHAR", true),
                new ActionTestSuiteSpec.FixtureColumn("temperature_c", "DECIMAL(10, 2)", false),
                new ActionTestSuiteSpec.FixtureColumn("last_note", "VARCHAR", false),
                new ActionTestSuiteSpec.FixtureColumn("status", "VARCHAR", false));
        List<String> roles = List.of("maintenance_engineer");
        Map<String, String> nullNoteRow = new LinkedHashMap<>();
        nullNoteRow.put("tenant_id", "north");
        nullNoteRow.put("equipment_id", "P-22");
        nullNoteRow.put("temperature_c", "68.5");
        nullNoteRow.put("last_note", null);
        nullNoteRow.put("status", "READY");
        Map<String, String> nullNoteRowP30 = new LinkedHashMap<>();
        nullNoteRowP30.put("tenant_id", "north");
        nullNoteRowP30.put("equipment_id", "P-30");
        nullNoteRowP30.put("temperature_c", "128.0");
        nullNoteRowP30.put("last_note", null);
        nullNoteRowP30.put("status", "READY");
        Map<String, String> p17Seed = Map.of("tenant_id", "north", "equipment_id", "P-17",
                "temperature_c", "72.0", "last_note", "Previous check", "status", "READY");
        ActionTestSuiteSpec suite = new ActionTestSuiteSpec(
                "dispatch_maintenance",
                ns + "dispatchMaintenance",
                "1.0.0",
                "maintenance",
                "ops.equipment",
                fixtureCols,
                ddl,
                List.of(
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "happy_path", "Happy Path Dispatch (正常派单与回滚)",
                                ns + "eq/north/P-17", "north", "eng-1", roles,
                                Map.of("nextTemp", "75.0", "note", "Scheduled bearing check", "targetStatus", "DISPATCHED"),
                                Map.of(),
                                List.of("INSERT INTO ops.equipment VALUES ('north', 'P-17', 72.0, 'Previous check', 'READY')"),
                                List.of(p17Seed),
                                "", Map.of(),
                                ActionTestSuiteSpec.ExpectedOutcome.HAPPY_PATH, "", List.of()),
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "null_original_match", "NULL Original Match (空原值 IS NOT DISTINCT FROM 匹配)",
                                ns + "eq/north/P-22", "north", "eng-1", roles,
                                Map.of("nextTemp", "69.5", "note", "First note", "targetStatus", "DISPATCHED"),
                                Map.of(),
                                List.of("INSERT INTO ops.equipment VALUES ('north', 'P-22', 68.5, NULL, 'READY')"),
                                List.of(nullNoteRow),
                                "", Map.of(),
                                ActionTestSuiteSpec.ExpectedOutcome.NULL_ORIGINAL_MATCH, "", List.of()),
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "function_guard_reject", "Function Guard Reject (超温前置守卫拦截)",
                                ns + "eq/north/P-30", "north", "eng-1", roles,
                                Map.of("nextTemp", "80.0", "targetStatus", "DISPATCHED"),
                                Map.of(),
                                List.of("INSERT INTO ops.equipment VALUES ('north', 'P-30', 128.0, NULL, 'READY')"),
                                List.of(nullNoteRowP30),
                                "", Map.of(),
                                ActionTestSuiteSpec.ExpectedOutcome.FUNCTION_GUARD_REJECT,
                                "EQUIPMENT_OVERHEAT_OR_LOCKED", List.of()),
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "concurrent_conflict", "Concurrent Modification Conflict (并发列级冲突归因)",
                                ns + "eq/north/P-17", "north", "eng-1", roles,
                                Map.of("nextTemp", "75.0", "note", "Stale write", "targetStatus", "DISPATCHED"),
                                Map.of(),
                                List.of("INSERT INTO ops.equipment VALUES ('north', 'P-17', 72.0, 'Previous check', 'READY')"),
                                List.of(p17Seed),
                                "UPDATE ops.equipment SET temperature_c = 95.5, status = 'COOLING' WHERE tenant_id = 'north' AND equipment_id = 'P-17'",
                                Map.of("temperature_c", "95.5", "status", "COOLING"),
                                ActionTestSuiteSpec.ExpectedOutcome.CONCURRENT_MODIFICATION_CONFLICT,
                                "", List.of("temperature_c", "status")),
                        new ActionTestSuiteSpec.TestCaseSpec(
                                "shacl_violation", "SHACL Postcondition Violation (写后约束越界回滚)",
                                ns + "eq/north/P-17", "north", "eng-1", roles,
                                Map.of("nextTemp", "185.0", "note", "Over limit", "targetStatus", "DISPATCHED"),
                                Map.of(),
                                List.of("INSERT INTO ops.equipment VALUES ('north', 'P-17', 72.0, 'Previous check', 'READY')"),
                                List.of(p17Seed),
                                "", Map.of(),
                                ActionTestSuiteSpec.ExpectedOutcome.SHACL_VIOLATION,
                                "", List.of())));

        Set<String> modified = new LinkedHashSet<>(List.of(
                "ontology", "mapping", "shapes", "functions", "definitions", "writes"));
        writeDraftSession(root, base, existing, ont, map, shp, fnsText, actsTtl, wrYaml,
                modified, Map.of(suite.id, suite.toJsonString()));
        return loadScene(root, dataDir);
    }

    public static ObjectNode runAllSuites(Path projectRoot, JsonNode request) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectNode scene = loadScene(root, StudioSourceSupport.defaultDataDirectory());
        FunctionCatalog catalog = FunctionCatalog.parse(scene.path("functionsText").asText(""));
        Baseline base = readBaseline(root);
        JsonNode session = readSessionIfExists(root);
        String ont = session != null ? coalesce(readDraftIfExists(root, DRAFT_ONTOLOGY_TTL), base.ontologyText) : base.ontologyText;
        String map = session != null ? coalesce(readDraftIfExists(root, DRAFT_MAPPING_OBDA), base.mappingText) : base.mappingText;
        String shp = session != null ? coalesce(readDraftIfExists(root, DRAFT_SHAPES_TTL), base.shapesText) : base.shapesText;
        String acts = scene.path("actionsTtl").asText("");
        String wr = scene.path("writesYaml").asText("");

        List<ActionTestSuiteSpec> suites = readSuites(root);
        String targetSuiteId = request == null ? "" : request.path("suiteId").asText("");
        if (!targetSuiteId.isEmpty()) {
            suites = suites.stream().filter(s -> s.id.equals(targetSuiteId)).collect(Collectors.toList());
        }
        ObjectMapper mapper = StudioSourceSupport.json();
        ArrayNode suiteResults = mapper.createArrayNode();
        boolean allPassed = !suites.isEmpty();
        int totalPassed = 0;
        int totalFailed = 0;
        for (ActionTestSuiteSpec suite : suites) {
            ObjectNode res = ActionSandboxRunner.runSuite(
                    ont, map, "r2rml".equals(base.mappingFormat), shp, catalog, acts, wr, suite);
            suiteResults.add(res);
            totalPassed += res.path("passedCount").asInt(0);
            totalFailed += res.path("failedCount").asInt(0);
            if (!res.path("allPassed").asBoolean(false)) allPassed = false;
        }
        return mapper.createObjectNode()
                .put("ok", true)
                .put("allPassed", allPassed)
                .put("passedCount", totalPassed)
                .put("failedCount", totalFailed)
                .put("suiteCount", suites.size())
                .set("suites", suiteResults);
    }

    public static ObjectNode readDiff(Path projectRoot) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        Baseline base = readBaseline(root);
        JsonNode session = readSessionIfExists(root);
        boolean hasDraft = session != null;

        String dFns = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_FUNCTIONS), base.functionsText) : base.functionsText;
        String dActs = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_ACTIONS_TTL), base.actionsTtl) : base.actionsTtl;
        String dWr = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_WRITES_YAML), base.writesYaml) : base.writesYaml;
        String dShp = hasDraft ? coalesce(readDraftIfExists(root, DRAFT_SHAPES_TTL), base.shapesText) : base.shapesText;

        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("hasDraft", hasDraft)
                .put("topology", base.topology)
                .put("draftRevision", hasDraft ? session.path("draftRevision").asText("") : "");
        out.putObject("functions").put("original", base.functionsText).put("modified", dFns)
                .put("changed", !base.functionsText.equals(dFns));
        out.putObject("definitions").put("original", base.actionsTtl).put("modified", dActs)
                .put("changed", !base.actionsTtl.equals(dActs));
        out.putObject("writes").put("original", base.writesYaml).put("modified", dWr)
                .put("changed", !base.writesYaml.equals(dWr));
        out.putObject("shapes").put("original", base.shapesText).put("modified", dShp)
                .put("changed", !base.shapesText.equals(dShp));
        return out;
    }

    public static ObjectNode publish(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        JsonNode session = readSessionIfExists(root);
        if (session == null) {
            return mapper.createObjectNode().put("ok", false).put("code", "NO_DRAFT")
                    .put("message", "No staged function/action draft to publish.");
        }

        String expDraftRev = request.path("expectedDraftRevision").asText("");
        String actualDraftRev = session.path("draftRevision").asText("");
        if (!expDraftRev.isEmpty() && !expDraftRev.equals(actualDraftRev)) {
            return mapper.createObjectNode().put("ok", false).put("code", "STALE_DRAFT_REVISION")
                    .put("message", "Draft changed on disk. Reload before publishing.");
        }

        Baseline live = readBaseline(root);
        JsonNode storedBase = session.path("baseDigests");
        for (Map.Entry<String, String> e : live.baseDigests.entrySet()) {
            if (!storedBase.path(e.getKey()).asText("").equals(e.getValue())) {
                return mapper.createObjectNode().put("ok", false).put("code", "BASE_CONFLICT")
                        .put("message", "Project baseline changed on disk (" + e.getKey() + "). Reload or discard draft.");
            }
        }

        Set<String> modifiedRoles = new LinkedHashSet<>();
        for (JsonNode r : session.path("modifiedRoles")) modifiedRoles.add(r.asText());

        String dOnt = readDraftIfExists(root, DRAFT_ONTOLOGY_TTL);
        String dMap = readDraftIfExists(root, DRAFT_MAPPING_OBDA);
        String dShp = readDraftIfExists(root, DRAFT_SHAPES_TTL);
        String dFns = readDraftIfExists(root, DRAFT_FUNCTIONS);
        String dActs = readDraftIfExists(root, DRAFT_ACTIONS_TTL);
        String dWr = readDraftIfExists(root, DRAFT_WRITES_YAML);

        // Compile & validate candidate workspace offline before commit.
        ObjectNode candidate = live.workspaceDraft.deepCopy();
        ObjectNode docs = candidate.withObjectProperty("documents");
        if (modifiedRoles.contains("ontology") && dOnt != null) docs.put("ontology", dOnt);
        if (modifiedRoles.contains("mapping") && dMap != null) docs.put("mapping", dMap);
        if (modifiedRoles.contains("shapes") && dShp != null) docs.put("shapes", dShp);
        if (modifiedRoles.contains("functions") && dFns != null) docs.put("functions", dFns);
        if (modifiedRoles.contains("definitions") && dActs != null) docs.put("definitions", dActs);
        if (modifiedRoles.contains("writes") && dWr != null) docs.put("writes", dWr);
        StudioSourceSupport.validateWorkspaceActionsOffline(candidate);

        // Require all staged boundary test suites to pass before CAS publish.
        List<ActionTestSuiteSpec> suites = readSuites(root);
        if (!suites.isEmpty()) {
            ObjectNode suiteReport = runAllSuites(root, mapper.createObjectNode());
            if (!suiteReport.path("allPassed").asBoolean(false)) {
                ObjectNode fail = mapper.createObjectNode().put("ok", false).put("code", "TEST_SUITE_FAILED")
                        .put("message", "All staged boundary test suites must pass before publishing.");
                fail.set("suiteReport", suiteReport);
                return fail;
            }
        }

        if ("FILES".equals(live.topology)) {
            ObjectNode config = live.status.path("config").isObject()
                    ? (ObjectNode) live.status.path("config").deepCopy()
                    : mapper.createObjectNode().put("schemaVersion", 1);
            ObjectNode files = config.withObjectProperty("files");
            boolean manifestChanged = false;
            String baseDir = files.has("ontology") ? parentDir(files.path("ontology").asText()) : "ontology";
            manifestChanged |= writeRoleIfModified(root, files, modifiedRoles, "ontology", dOnt, joinRel(baseDir, "model.ttl"));
            manifestChanged |= writeRoleIfModified(root, files, modifiedRoles, "mapping", dMap, joinRel(baseDir, "read.obda"));
            manifestChanged |= writeRoleIfModified(root, files, modifiedRoles, "shapes", dShp, joinRel(baseDir, "shapes.ttl"));
            manifestChanged |= writeRoleIfModified(root, files, modifiedRoles, "functions", dFns, joinRel(baseDir, "functions.json"));
            manifestChanged |= writeRoleIfModified(root, files, modifiedRoles, "definitions", dActs, joinRel(baseDir, "actions.ttl"));
            manifestChanged |= writeRoleIfModified(root, files, modifiedRoles, "writes", dWr, joinRel(baseDir, "writes.yaml"));
            if (manifestChanged) {
                StudioSourceSupport.saveProjectOntologyStatus(root, config, live.configRevision);
            }
        } else if ("ZIP".equals(live.topology)) {
            Path zipPath = StudioSourceSupport.projectLocalFile(root, live.workspaceZipPath);
            ObjectNode archiveDraft = StudioSourceSupport.openWorkspaceArchive(zipPath);
            ObjectNode zDocs = archiveDraft.withObjectProperty("documents");
            if (modifiedRoles.contains("ontology") && dOnt != null) zDocs.put("ontology", dOnt);
            if (modifiedRoles.contains("mapping") && dMap != null) zDocs.put("mapping", dMap);
            if (modifiedRoles.contains("shapes") && dShp != null) zDocs.put("shapes", dShp);
            if (modifiedRoles.contains("functions") && dFns != null) zDocs.put("functions", dFns);
            if (modifiedRoles.contains("definitions") && dActs != null) zDocs.put("definitions", dActs);
            if (modifiedRoles.contains("writes") && dWr != null) zDocs.put("writes", dWr);
            byte[] nextZip = StudioSourceSupport.buildWorkspaceArchivePreservingJdbc(archiveDraft);
            Path tmp = Files.createTempFile(zipPath.getParent(), ".dyontop-zip-", ".zip.tmp");
            try {
                Files.write(tmp, nextZip);
                Files.move(tmp, zipPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } else {
            StudioSourceSupport.ensureProjectDirectory(root, "ontology");
            ObjectNode config = live.status.path("config").isObject()
                    ? (ObjectNode) live.status.path("config").deepCopy()
                    : mapper.createObjectNode().put("schemaVersion", 1);
            ObjectNode files = config.withObjectProperty("files");
            writeUnboundRole(root, files, modifiedRoles, "ontology", dOnt, "ontology/model.ttl");
            writeUnboundRole(root, files, modifiedRoles, "mapping", dMap, "ontology/read.obda");
            writeUnboundRole(root, files, modifiedRoles, "shapes", dShp, "ontology/shapes.ttl");
            writeUnboundRole(root, files, modifiedRoles, "functions", dFns, "ontology/functions.json");
            writeUnboundRole(root, files, modifiedRoles, "definitions", dActs, "ontology/actions.ttl");
            writeUnboundRole(root, files, modifiedRoles, "writes", dWr, "ontology/writes.yaml");
            StudioSourceSupport.saveProjectOntologyStatus(root, config, live.configRevision);
        }

        try {
            StudioSourceSupport.recordProjectHistoryIfActive(root, candidate, "actions-published");
        } catch (Exception ignored) {}

        discard(root);
        ObjectNode out = mapper.createObjectNode().put("ok", true).put("topology", live.topology);
        ArrayNode pub = out.putArray("publishedRoles");
        modifiedRoles.forEach(pub::add);
        return out;
    }

    public static ObjectNode discard(Path projectRoot) throws IOException {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path dir = StudioSourceSupport.projectLocalFile(root, ACTIONS_DIR);
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            Path testsDir = dir.resolve("tests");
            if (Files.isDirectory(testsDir, LinkOption.NOFOLLOW_LINKS)) {
                try (var stream = Files.list(testsDir)) {
                    for (Path entry : stream.collect(Collectors.toList())) {
                        Files.deleteIfExists(entry);
                    }
                }
                Files.deleteIfExists(testsDir);
            }
            try (var stream = Files.list(dir)) {
                for (Path entry : stream.collect(Collectors.toList())) {
                    Files.deleteIfExists(entry);
                }
            }
            Files.deleteIfExists(dir);
        }
        Path dyDir = dir.getParent();
        if (dyDir != null && Files.isDirectory(dyDir, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(dyDir)) {
                if (stream.findAny().isEmpty()) {
                    Files.deleteIfExists(dyDir);
                }
            }
        }
        return StudioSourceSupport.json().createObjectNode().put("ok", true).put("discarded", true);
    }

    private static void writeDraftSession(Path root, Baseline base, JsonNode existing,
                                          String ont, String map, String shp, String fns, String acts, String wr,
                                          Set<String> modifiedRoles, Map<String, String> suitesToWrite) throws Exception {
        StudioSourceSupport.ensureProjectDirectory(root, ACTIONS_DIR);
        if (modifiedRoles.contains("ontology")) StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_ONTOLOGY_TTL), ont);
        if (modifiedRoles.contains("mapping")) StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_MAPPING_OBDA), map);
        if (modifiedRoles.contains("shapes")) StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_SHAPES_TTL), shp);
        if (modifiedRoles.contains("functions")) StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_FUNCTIONS), fns);
        if (modifiedRoles.contains("definitions")) StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_ACTIONS_TTL), acts);
        if (modifiedRoles.contains("writes")) StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_WRITES_YAML), wr);
        if (!suitesToWrite.isEmpty()) {
            StudioSourceSupport.ensureProjectDirectory(root, DRAFT_TESTS_DIR);
            for (Map.Entry<String, String> e : suitesToWrite.entrySet()) {
                StudioSourceSupport.atomicWriteUtf8(
                        StudioSourceSupport.projectLocalFile(root, DRAFT_TESTS_DIR + "/" + e.getKey() + ".suite.json"),
                        e.getValue());
            }
        }
        ObjectNode baseDigests = StudioSourceSupport.json().createObjectNode();
        if (existing != null && existing.path("baseDigests").isObject()) {
            baseDigests.setAll((ObjectNode) existing.path("baseDigests"));
        } else {
            base.baseDigests.forEach(baseDigests::put);
        }
        String draftRev = sha256Text(ont + "\0" + map + "\0" + shp + "\0" + fns + "\0" + acts + "\0" + wr
                + "\0" + String.join(",", modifiedRoles));
        ObjectNode session = StudioSourceSupport.json().createObjectNode()
                .put("schemaVersion", 1)
                .put("topology", base.topology)
                .put("draftRevision", draftRev);
        session.set("baseDigests", baseDigests);
        ArrayNode mr = session.putArray("modifiedRoles");
        modifiedRoles.forEach(mr::add);
        StudioSourceSupport.atomicWriteUtf8(
                StudioSourceSupport.projectLocalFile(root, SESSION_FILE),
                StudioSourceSupport.json().writerWithDefaultPrettyPrinter().writeValueAsString(session) + "\n");
    }

    private static boolean writeRoleIfModified(Path root, ObjectNode files, Set<String> modified,
                                               String role, String content, String fallbackRel) throws IOException {
        if (!modified.contains(role) || content == null) return false;
        boolean changed = false;
        String rel = files.path(role).asText(fallbackRel);
        if (!files.has(role)) {
            files.put(role, rel);
            changed = true;
        }
        StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, rel), content);
        return changed;
    }

    private static void writeUnboundRole(Path root, ObjectNode files, Set<String> modified,
                                         String role, String content, String rel) throws IOException {
        if (!modified.contains(role) || content == null || content.isBlank()) return;
        StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, rel), content);
        files.put(role, rel);
    }

    private static List<ActionTestSuiteSpec> readSuites(Path root) throws IOException {
        Path testsDir = StudioSourceSupport.projectLocalFile(root, DRAFT_TESTS_DIR);
        if (!Files.isDirectory(testsDir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<ActionTestSuiteSpec> out = new ArrayList<>();
        try (var stream = Files.list(testsDir)) {
            for (Path f : stream.sorted().collect(Collectors.toList())) {
                if (f.getFileName().toString().endsWith(".suite.json") && Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] bytes = StudioSourceSupport.readProjectBytes(f, MAX_DRAFT_BYTES);
                    out.add(ActionTestSuiteSpec.parse(new String(bytes, StandardCharsets.UTF_8)));
                }
            }
        }
        return out;
    }

    private static void buildColumnMatrix(JsonNode mapping, Map<String, String> expectedOriginals, ArrayNode out) {
        String sql = firstStepSql(mapping);
        Set<String> updated = new LinkedHashSet<>();
        Set<String> nullSafeCols = new LinkedHashSet<>();
        Set<String> allCols = new LinkedHashSet<>();
        var setMatcher = java.util.regex.Pattern.compile("(?is)\\bSET\\b(.*?)\\bWHERE\\b").matcher(sql);
        if (setMatcher.find()) {
            var cm = java.util.regex.Pattern.compile("([a-z_][a-z_0-9]*)\\s*=").matcher(setMatcher.group(1));
            while (cm.find()) {
                updated.add(cm.group(1));
                allCols.add(cm.group(1));
            }
        }
        var whereMatcher = java.util.regex.Pattern.compile("(?is)\\bWHERE\\b(.*)$").matcher(sql);
        if (whereMatcher.find()) {
            String where = whereMatcher.group(1);
            var ns = java.util.regex.Pattern.compile("(?i)([a-z_][a-z_0-9]*)\\s+IS\\s+NOT\\s+DISTINCT\\s+FROM\\s+\\?").matcher(where);
            while (ns.find()) {
                nullSafeCols.add(ns.group(1).toLowerCase());
                allCols.add(ns.group(1).toLowerCase());
            }
            var eq = java.util.regex.Pattern.compile("([a-z_][a-z_0-9]*)\\s*=").matcher(where);
            while (eq.find()) allCols.add(eq.group(1).toLowerCase());
        }
        allCols.addAll(expectedOriginals.keySet());
        for (String col : allCols) {
            out.addObject()
                    .put("column", col)
                    .put("updatable", updated.contains(col))
                    .put("originalLocked", expectedOriginals.containsKey(col) || nullSafeCols.contains(col))
                    .put("nullSafe", nullSafeCols.contains(col))
                    .put("derivedParam", expectedOriginals.getOrDefault(col, ""));
        }
    }

    private static String replaceConcurrencyMode(String actsTtl, String actionIri, String mode) throws Exception {
        String dyMode;
        if ("KEY_AND_ROW_VERSION".equals(mode)) {
            dyMode = "dy:KeyAndRowVersion";
        } else if ("KEY_AND_MODIFIED_ORIGINALS".equals(mode)) {
            dyMode = "dy:KeyAndModifiedOriginals";
        } else if ("KEY_ONLY".equals(mode)) {
            dyMode = "dy:KeyOnly";
        } else {
            throw StudioToolValidationException.invalidEnum(
                    "concurrencyMode",
                    mode,
                    "Unsupported concurrencyMode '" + mode + "'. Choose one of: " + String.join(", ", ALLOWED_CONCURRENCY_MODES) + ".",
                    ALLOWED_CONCURRENCY_MODES);
        }
        String dyNs = "https://example.org/dy-ontop/action#";
        Model model = OntologyTurtleCodec.parseRdfModel(actsTtl == null ? "" : actsTtl);
        OntologyTurtleCodec.TurtleSpanIndex index = OntologyTurtleCodec.indexTurtle(actsTtl == null ? "" : actsTtl);
        var actionIriPred = RDF.createIRI(dyNs + "actionIri");
        var targetPred = RDF.createIRI(dyNs + "target");
        var actionType = RDF.createIRI(dyNs + "Action");

        List<String> availableActions = new ArrayList<>();
        Resource matchedAction = null;
        for (Statement st : model.filter(null, org.eclipse.rdf4j.model.vocabulary.RDF.TYPE, actionType)) {
            Resource actNode = st.getSubject();
            for (Value v : model.filter(actNode, actionIriPred, null).objects()) {
                String valStr = v.stringValue();
                availableActions.add(valStr);
                if (actionIri != null && !actionIri.isBlank() && actionIri.equals(valStr)) {
                    matchedAction = actNode;
                }
            }
        }
        if (matchedAction == null) {
            if (actionIri != null && !actionIri.isBlank()) {
                throw StudioToolValidationException.invalidEnum(
                        "actionIri",
                        actionIri,
                        "Action '" + actionIri + "' was not found in actions.ttl.",
                        availableActions);
            }
            if (availableActions.size() == 1) {
                for (Statement st : model.filter(null, org.eclipse.rdf4j.model.vocabulary.RDF.TYPE, actionType)) {
                    matchedAction = st.getSubject();
                }
            } else {
                throw StudioToolValidationException.invalidEnum(
                        "actionIri",
                        "",
                        "Specify actionIri to choose which Action to update.",
                        availableActions);
            }
        }
        Value targetVal = model.filter(matchedAction, targetPred, null).objects().stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Action '" + actionIri + "' has no dy:target block."));

        int spanStart = -1;
        int spanEnd = -1;
        String matchedKey = matchedAction instanceof org.eclipse.rdf4j.model.IRI ? matchedAction.stringValue() : "";
        if (targetVal instanceof org.eclipse.rdf4j.model.IRI) {
            String targetKey = targetVal.stringValue();
            for (OntologyTurtleCodec.SubjectSpan sp : index.spans) {
                if (sp.subjectIri.equals(targetKey)) {
                    spanStart = sp.statementStart;
                    spanEnd = sp.endOffset;
                    break;
                }
            }
        } else {
            // Inline blank node target `[ ... ]` inside the matched Action's own subject span.
            for (OntologyTurtleCodec.SubjectSpan sp : index.spans) {
                if (sp.subjectIri.equals(matchedKey)) {
                    String actionBlock = actsTtl.substring(sp.statementStart, sp.endOffset);
                    var m = java.util.regex.Pattern.compile("dy:target\\s*\\[").matcher(actionBlock);
                    if (m.find()) {
                        int openIdx = m.end() - 1;
                        int depth = 0;
                        for (int i = openIdx; i < actionBlock.length(); i++) {
                            char c = actionBlock.charAt(i);
                            if (c == '[') depth++;
                            else if (c == ']') {
                                depth--;
                                if (depth == 0) {
                                    spanStart = sp.statementStart + openIdx;
                                    spanEnd = sp.statementStart + i + 1;
                                    break;
                                }
                            }
                        }
                    }
                    break;
                }
            }
        }
        if (spanStart < 0 || spanEnd <= spanStart) {
            throw new IllegalArgumentException("Could not locate dy:target Turtle block for Action '" + actionIri + "'.");
        }
        String block = actsTtl.substring(spanStart, spanEnd);
        String updatedBlock;
        if (block.contains("dy:concurrencyMode")) {
            updatedBlock = block.replaceFirst("dy:concurrencyMode\\s+(?:dy:[A-Za-z]+|<[^>]+>)",
                    "dy:concurrencyMode " + dyMode);
        } else if (block.contains("dy:mode")) {
            updatedBlock = block.replaceFirst("(dy:mode\\s+dy:Existing\\s*;)",
                    "$1\n    dy:concurrencyMode " + dyMode + " ;");
        } else {
            throw new IllegalArgumentException("Action '" + actionIri + "' target block does not declare dy:mode dy:Existing.");
        }
        return actsTtl.substring(0, spanStart) + updatedBlock + actsTtl.substring(spanEnd);
    }

    private static String extractDataSource(String wrYaml) {
        try {
            JsonNode root = YAML.readTree(wrYaml);
            JsonNode m = root.path("mappings").path(0);
            if (!m.isMissingNode()) return m.path("dataSource").asText("orders");
        } catch (Exception ignored) {}
        return "orders";
    }

    private static String firstStepTable(JsonNode mapping) {
        String sql = firstStepSql(mapping);
        var matcher = java.util.regex.Pattern.compile("(?i)(?:UPDATE|INTO|FROM)\\s+([a-z_][a-z_0-9]*\\.[a-z_][a-z_0-9]*)").matcher(sql);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String firstStepSql(JsonNode mapping) {
        return mapping.path("steps").path(0).path("sql").asText("").strip();
    }

    private static String toSqlIdent(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    private static JsonNode readSessionIfExists(Path root) throws IOException {
        Path p = StudioSourceSupport.projectLocalFile(root, SESSION_FILE);
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null;
        return StudioSourceSupport.json().readTree(StudioSourceSupport.readProjectBytes(p, MAX_DRAFT_BYTES));
    }

    private static String readDraftIfExists(Path root, String rel) throws IOException {
        Path p = StudioSourceSupport.projectLocalFile(root, rel);
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null;
        return new String(StudioSourceSupport.readProjectBytes(p, MAX_DRAFT_BYTES), StandardCharsets.UTF_8);
    }

    private static String coalesce(String first, String fallback) { return first != null ? first : fallback; }
    private static String parentDir(String rel) { int idx = rel.lastIndexOf('/'); return idx > 0 ? rel.substring(0, idx) : ""; }
    private static String joinRel(String dir, String name) { return dir.isEmpty() ? name : dir + "/" + name; }
    private static String sha256Text(String s) throws Exception { return sha256Base64((s == null ? "" : s).getBytes(StandardCharsets.UTF_8)); }
    private static String sha256Base64(byte[] bytes) throws Exception { return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes)); }
}

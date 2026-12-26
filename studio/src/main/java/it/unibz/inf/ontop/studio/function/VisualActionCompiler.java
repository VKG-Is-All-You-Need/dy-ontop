package it.unibz.inf.ontop.studio.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.modeler.OntologyTurtleCodec;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bidirectional visual compiler for existing-target UPDATE Action contracts.
 * Incrementally merges VisualActionSpec into actions.ttl + writes.yaml and validates
 * the compiled pair via ActionRegistry.load(...) before anything is written to disk.
 */
public final class VisualActionCompiler {
    private static final String DY_NS = "https://example.org/dy-ontop/action#";
    private static final String DEFAULT_ACTION_NS = "https://example.org/maintenance#";
    private static final Set<String> RESERVED_PARAMS = Set.of("target", "tenant", "actor");
    private static final Pattern SQL_IDENT = Pattern.compile("[a-z_][a-z_0-9]{0,62}");
    private static final Pattern QUALIFIED_TABLE = Pattern.compile("[a-z_][a-z_0-9]{0,62}\\.[a-z_][a-z_0-9]{0,62}");
    private static final Pattern PARAM_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Pattern ROLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.:-]{0,63}");
    private static final Pattern GUARD_ID = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Pattern VERSION_RE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.+-]{0,63}");
    private static final Pattern SELECT_OPT_PROP_RE = Pattern.compile(
            "OPTIONAL\\s*\\{\\s*\\?target\\s+(?:<([^>]+)>|([A-Za-z0-9_-]+:[A-Za-z0-9_-]+))\\s+\\?([A-Za-z_][A-Za-z0-9_]*)\\s*\\.?\\s*\\}");
    private static final Pattern SELECT_PLAIN_PROP_RE = Pattern.compile(
            "(?:<([^>]+)>|([A-Za-z0-9_-]+:[A-Za-z0-9_-]+))\\s+\\?([A-Za-z_][A-Za-z0-9_]*)");

    private static final SimpleValueFactory VF = SimpleValueFactory.getInstance();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(
            YAMLFactory.builder()
                    .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                    .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
                    .build());

    private VisualActionCompiler() {}

    public static final class CompiledResult {
        public final String actionsTtl;
        public final String writesYaml;
        public final String actionIri;
        public final String actionVersion;

        CompiledResult(String actionsTtl, String writesYaml, String actionIri, String actionVersion) {
            this.actionsTtl = actionsTtl;
            this.writesYaml = writesYaml;
            this.actionIri = actionIri;
            this.actionVersion = actionVersion;
        }
    }

    public static final class ColumnSpec {
        public String column;
        public String propertyIri;
        public String datatypeIri;
        public boolean updatable;
        public boolean originalLock;
        public boolean required;
        public String inputParam;
        public String derivedParam;
        public Integer maxLength;
    }

    public static final class VisualActionSpec {
        public String actionIri;
        public String actionVersion = "1.0.0";
        public String dataSource = "maintenance";
        public String dialect = "postgresql";
        public String targetClassIri;
        public String targetRelation;
        public String tenantColumn;
        public String tenantPredicate;
        public String keyColumn;
        public String keyPredicate;
        public String keyParameter;
        public String concurrencyMode = "KEY_AND_MODIFIED_ORIGINALS";
        public String versionColumn;
        public String versionPredicate;
        public String versionParameter;
        public String policyIri;
        public List<String> allowedRoles = new ArrayList<>();
        public List<String> functionGuards = new ArrayList<>();
        public List<ColumnSpec> columns = new ArrayList<>();
    }

    public static VisualActionSpec parseSpec(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("UPSERT_VISUAL_ACTION requires a 'spec' object.");
        }
        VisualActionSpec s = new VisualActionSpec();
        s.actionIri = requiredIri(node.path("actionIri").asText(""), "actionIri");
        s.actionVersion = blankOr(node.path("actionVersion").asText(""), "1.0.0");
        if (!VERSION_RE.matcher(s.actionVersion).matches()) {
            throw new IllegalArgumentException("Invalid actionVersion: " + s.actionVersion);
        }
        String ns = namespaceOf(s.actionIri);
        s.dataSource = blankOr(node.path("dataSource").asText(""), "maintenance");
        String rawDialect = blankOr(node.path("dialect").asText(""), "postgresql").toLowerCase(Locale.ROOT);
        if (!Set.of("postgresql", "duckdb").contains(rawDialect)) {
            throw new IllegalArgumentException("Unsupported dialect '" + rawDialect + "'. Use postgresql or duckdb.");
        }
        s.dialect = rawDialect;
        s.targetClassIri = requiredIri(node.path("targetClassIri").asText(""), "targetClassIri");
        s.targetRelation = normalizeQualifiedTable(node.path("targetRelation").asText(""), s.dialect);

        s.tenantColumn = normalizeSqlIdent(blankOr(node.path("tenantColumn").asText(""), "tenant_id"), "tenantColumn");
        s.keyColumn = normalizeSqlIdent(node.path("keyColumn").asText(""), "keyColumn");
        s.tenantPredicate = blankOr(node.path("tenantPredicate").asText(""), ns + toCamel(s.tenantColumn));
        StudioSourceSupport.checkAbsoluteIriTerm(s.tenantPredicate);
        s.keyPredicate = blankOr(node.path("keyPredicate").asText(""), ns + toCamel(s.keyColumn));
        StudioSourceSupport.checkAbsoluteIriTerm(s.keyPredicate);
        if (s.tenantPredicate.equals(s.keyPredicate)) {
            throw new IllegalArgumentException("tenantPredicate and keyPredicate must be distinct IRIs.");
        }
        s.keyParameter = safeParamName(blankOr(node.path("keyParameter").asText(""), toCamel(s.keyColumn)), "key");

        s.concurrencyMode = blankOr(node.path("concurrencyMode").asText(""), "KEY_AND_MODIFIED_ORIGINALS");
        if (!Set.of("KEY_AND_MODIFIED_ORIGINALS", "KEY_AND_ROW_VERSION", "KEY_ONLY").contains(s.concurrencyMode)) {
            throw new IllegalArgumentException("Unsupported concurrencyMode: " + s.concurrencyMode);
        }

        if ("KEY_AND_ROW_VERSION".equals(s.concurrencyMode)) {
            s.versionColumn = normalizeSqlIdent(blankOr(node.path("versionColumn").asText(""), "version"), "versionColumn");
            s.versionPredicate = blankOr(node.path("versionPredicate").asText(""), ns + toCamel(s.versionColumn));
            StudioSourceSupport.checkAbsoluteIriTerm(s.versionPredicate);
            s.versionParameter = safeParamName(blankOr(node.path("versionParameter").asText(""), toCamel(s.versionColumn)), "rowVersion");
            if (s.versionColumn.equals(s.tenantColumn) || s.versionColumn.equals(s.keyColumn)) {
                throw new IllegalArgumentException("versionColumn must differ from tenantColumn and keyColumn.");
            }
            if (s.versionPredicate.equals(s.tenantPredicate) || s.versionPredicate.equals(s.keyPredicate)) {
                throw new IllegalArgumentException("versionPredicate must differ from tenantPredicate and keyPredicate.");
            }
            if (s.versionParameter.equals(s.keyParameter)) {
                s.versionParameter = s.versionParameter + "Val";
            }
        } else {
            s.versionColumn = null;
            s.versionPredicate = null;
            s.versionParameter = null;
        }
        if (s.tenantColumn.equals(s.keyColumn)) {
            throw new IllegalArgumentException("tenantColumn and keyColumn must be distinct.");
        }

        String local = localName(s.actionIri);
        s.policyIri = blankOr(node.path("policyIri").asText(""), ns + local + "Policy");
        StudioSourceSupport.checkAbsoluteIriTerm(s.policyIri);

        if (node.path("allowedRoles").isArray()) {
            for (JsonNode r : node.path("allowedRoles")) {
                if (r.isTextual() && !r.asText().isBlank()) {
                    String role = r.asText().trim();
                    if (!ROLE_NAME.matcher(role).matches()) {
                        throw new IllegalArgumentException("Invalid role name: " + role);
                    }
                    if (!s.allowedRoles.contains(role)) s.allowedRoles.add(role);
                }
            }
        }
        if (s.allowedRoles.isEmpty()) {
            s.allowedRoles.add("maintenance_engineer");
        }

        if (node.path("functionGuards").isArray()) {
            for (JsonNode g : node.path("functionGuards")) {
                if (g.isTextual() && !g.asText().isBlank()) {
                    String id = g.asText().trim();
                    if (!GUARD_ID.matcher(id).matches()) {
                        throw new IllegalArgumentException("Invalid functionGuard id: " + id);
                    }
                    if (!s.functionGuards.contains(id)) s.functionGuards.add(id);
                }
            }
        }

        JsonNode colsNode = node.path("columns");
        if (!colsNode.isArray() || colsNode.isEmpty()) {
            throw new IllegalArgumentException("Add at least one column in the action matrix.");
        }
        Set<String> seenCols = new LinkedHashSet<>();
        Set<String> usedParams = new LinkedHashSet<>();
        usedParams.add(s.keyParameter);
        if (s.versionParameter != null) usedParams.add(s.versionParameter);

        for (JsonNode c : colsNode) {
            if (!c.isObject()) continue;
            ColumnSpec col = new ColumnSpec();
            col.column = normalizeSqlIdent(c.path("column").asText(""), "column");
            if (col.column.equals(s.tenantColumn) || col.column.equals(s.keyColumn)
                    || (s.versionColumn != null && col.column.equals(s.versionColumn))) {
                continue;
            }
            if (!seenCols.add(col.column)) {
                throw new IllegalArgumentException("Duplicate column in action matrix: " + col.column);
            }
            col.propertyIri = blankOr(c.path("propertyIri").asText(""), ns + toCamel(col.column));
            StudioSourceSupport.checkAbsoluteIriTerm(col.propertyIri);
            col.datatypeIri = normalizeDatatype(c.path("datatypeIri").asText(""));
            col.updatable = c.path("updatable").asBoolean(false);
            col.originalLock = c.path("originalLock").asBoolean(c.path("originalLocked").asBoolean(false));
            col.required = c.path("required").asBoolean(col.updatable);
            col.maxLength = c.has("maxLength") && c.path("maxLength").isIntegralNumber()
                    ? Math.max(1, Math.min(4096, c.path("maxLength").asInt())) : null;

            if (col.updatable) {
                String rawIn = blankOr(c.path("inputParam").asText(""), "next" + capitalize(toCamel(col.column)));
                col.inputParam = uniqueParam(safeParamName(rawIn, "input"), usedParams);
            }
            if (col.originalLock && !"KEY_ONLY".equals(s.concurrencyMode)) {
                String rawDer = blankOr(c.path("derivedParam").asText(""), "orig" + capitalize(toCamel(col.column)));
                col.derivedParam = uniqueParam(safeParamName(rawDer, "orig"), usedParams);
            } else {
                col.originalLock = false;
                col.derivedParam = null;
            }
            if (col.updatable || col.originalLock) {
                s.columns.add(col);
            }
        }

        boolean anyUpdatable = s.columns.stream().anyMatch(c -> c.updatable);
        if (!anyUpdatable) {
            throw new IllegalArgumentException("Select at least one updatable column (SET = ?).");
        }
        if ("KEY_AND_MODIFIED_ORIGINALS".equals(s.concurrencyMode)) {
            boolean anyLocked = s.columns.stream().anyMatch(c -> c.originalLock);
            if (!anyLocked) {
                throw new IllegalArgumentException("KEY_AND_MODIFIED_ORIGINALS requires at least one Original Lock column.");
            }
        }
        return s;
    }

    public static CompiledResult upsertVisualAction(String baseActionsTtl,
                                                    String baseWritesYaml,
                                                    VisualActionSpec spec,
                                                    FunctionCatalog catalog) throws Exception {
        if (catalog != null) {
            for (String guardId : spec.functionGuards) {
                if (catalog.get(guardId).isEmpty()) {
                    throw new IllegalArgumentException("Function guard not found in catalog: " + guardId);
                }
            }
        }
        String ns = namespaceOf(spec.actionIri);
        String actLocal = localName(spec.actionIri);
        String verSlug = spec.actionVersion.replaceAll("[^A-Za-z0-9_]", "_");
        String actNodeLocal = actLocal + "_v" + verSlug;
        String targetNodeLocal = actNodeLocal + "_target";

        // 1. Parse existing writes.yaml and remove any prior entry for (actionIri, actionVersion)
        ObjectNode yamlRoot = readYamlRoot(baseWritesYaml);
        yamlRoot.put("schemaVersion", 1);
        ObjectNode relations = yamlRoot.withObjectProperty("relations");
        ObjectNode policies = yamlRoot.withObjectProperty("policies");
        ArrayNode mappings = yamlRoot.has("mappings") && yamlRoot.get("mappings").isArray()
                ? (ArrayNode) yamlRoot.get("mappings")
                : yamlRoot.putArray("mappings");

        ArrayNode keptMappings = StudioSourceSupport.json().createArrayNode();
        String existingDataSource = spec.dataSource;
        for (JsonNode m : mappings) {
            if (m.path("actionIri").asText("").equals(spec.actionIri)
                    && m.path("actionVersion").asText("").equals(spec.actionVersion)) {
                continue;
            }
            keptMappings.add(m);
            if (existingDataSource.isBlank()) existingDataSource = m.path("dataSource").asText("maintenance");
        }
        spec.dataSource = blankOr(existingDataSource, "maintenance");

        ObjectNode relNode = relations.putObject(spec.targetRelation);
        relNode.put("tenantColumn", spec.tenantColumn);
        relNode.put("keyColumn", spec.keyColumn);
        if (spec.versionColumn != null) {
            relNode.put("versionColumn", spec.versionColumn);
        }

        ObjectNode polNode = policies.putObject(spec.policyIri);
        ArrayNode rolesArr = polNode.putArray("roles");
        spec.allowedRoles.forEach(rolesArr::add);

        // 2. Build Turtle stanza for this action (preserving all other actions via Model filtering)
        String nextActionsTtl = mergeActionIntoTurtle(baseActionsTtl, spec, ns, actNodeLocal, targetNodeLocal);

        // 3. Build YAML mapping stanza
        ObjectNode newMap = StudioSourceSupport.json().createObjectNode()
                .put("actionIri", spec.actionIri)
                .put("actionVersion", spec.actionVersion)
                .put("dataSource", spec.dataSource)
                .put("dialect", spec.dialect);

        Map<String, String> expectedOriginals = new LinkedHashMap<>();
        if (!"KEY_ONLY".equals(spec.concurrencyMode)) {
            for (ColumnSpec col : spec.columns) {
                if (col.originalLock && col.derivedParam != null) {
                    expectedOriginals.put(col.column, col.derivedParam);
                }
            }
        }
        if (!expectedOriginals.isEmpty()) {
            ObjectNode eo = newMap.putObject("expectedOriginals");
            expectedOriginals.forEach(eo::put);
        }

        ObjectNode bindings = newMap.putObject("bindings");
        bindings.putArray("inputs").add("target").add("tenant");
        ObjectNode outputs = bindings.putObject("outputs");
        outputs.put(spec.keyParameter, spec.keyParameter);
        if (spec.versionParameter != null) {
            outputs.put(spec.versionParameter, spec.versionParameter);
        }
        for (Map.Entry<String, String> eo : expectedOriginals.entrySet()) {
            outputs.put(eo.getValue(), eo.getValue());
        }

        StringBuilder selectSb = new StringBuilder();
        selectSb.append("SELECT ?").append(spec.keyParameter);
        if (spec.versionParameter != null) {
            selectSb.append(" ?").append(spec.versionParameter);
        }
        for (String param : expectedOriginals.values()) {
            selectSb.append(" ?").append(param);
        }
        selectSb.append(" WHERE {\n");
        selectSb.append("  ?target a <").append(spec.targetClassIri).append("> ;\n");
        selectSb.append("    <").append(spec.tenantPredicate).append("> ?tenant ;\n");
        selectSb.append("    <").append(spec.keyPredicate).append("> ?").append(spec.keyParameter);
        if (spec.versionPredicate != null && spec.versionParameter != null) {
            selectSb.append(" ;\n    <").append(spec.versionPredicate).append("> ?").append(spec.versionParameter);
        }
        selectSb.append(" .\n");
        for (ColumnSpec col : spec.columns) {
            if (col.originalLock && col.derivedParam != null && expectedOriginals.containsKey(col.column)) {
                selectSb.append("  OPTIONAL { ?target <").append(col.propertyIri).append("> ?")
                        .append(col.derivedParam).append(" . }\n");
            }
        }
        selectSb.append("}\n");
        bindings.put("select", selectSb.toString());

        // Build SQL UPDATE step and ordered parameter slots
        List<String> setClauses = new ArrayList<>();
        ArrayNode paramSlots = StudioSourceSupport.json().createArrayNode();
        for (ColumnSpec col : spec.columns) {
            if (!col.updatable || col.inputParam == null) continue;
            setClauses.add(col.column + " = ?");
            ObjectNode slot = paramSlots.addObject()
                    .put("parameter", col.inputParam)
                    .put("jdbcType", toJdbcType(col.datatypeIri));
            if (!col.required) {
                slot.put("onAbsent", "setNull");
            }
        }
        if ("KEY_AND_ROW_VERSION".equals(spec.concurrencyMode) && spec.versionColumn != null) {
            setClauses.add(spec.versionColumn + " = " + spec.versionColumn + " + 1");
        }

        List<String> whereClauses = new ArrayList<>();
        whereClauses.add(spec.tenantColumn + " = ?");
        paramSlots.addObject().put("parameter", "tenant").put("jdbcType", "VARCHAR");
        whereClauses.add(spec.keyColumn + " = ?");
        paramSlots.addObject().put("parameter", spec.keyParameter).put("jdbcType", "VARCHAR");
        if ("KEY_AND_ROW_VERSION".equals(spec.concurrencyMode) && spec.versionColumn != null && spec.versionParameter != null) {
            whereClauses.add(spec.versionColumn + " = ?");
            paramSlots.addObject().put("parameter", spec.versionParameter).put("jdbcType", "INTEGER");
        }
        for (ColumnSpec col : spec.columns) {
            if (col.originalLock && col.derivedParam != null && expectedOriginals.containsKey(col.column)) {
                whereClauses.add(col.column + " IS NOT DISTINCT FROM ?");
                paramSlots.addObject()
                        .put("parameter", col.derivedParam)
                        .put("jdbcType", toJdbcType(col.datatypeIri))
                        .put("onAbsent", "setNull");
            }
        }

        StringBuilder sql = new StringBuilder();
        sql.append("UPDATE ").append(spec.targetRelation).append("\n");
        sql.append("   SET ").append(String.join(", ", setClauses)).append("\n");
        sql.append(" WHERE ").append(String.join("\n   AND ", whereClauses)).append("\n");

        ArrayNode steps = newMap.putArray("steps");
        ObjectNode step = steps.addObject()
                .put("id", "update_" + localName(spec.targetRelation.replace('.', '_')))
                .put("operation", "UPDATE")
                .put("sql", sql.toString());
        step.set("parameters", paramSlots);
        step.putObject("expectedRows").put("min", 1).put("max", 1);

        keptMappings.add(newMap);
        yamlRoot.set("mappings", keptMappings);
        String nextWritesYaml = YAML_MAPPER.writeValueAsString(yamlRoot);

        // Validate immediately against action/runtime's strict Turtle + YAML + SPARQL + SQL parser.
        ActionRegistry.load(
                spec.dataSource,
                new ByteArrayInputStream(nextActionsTtl.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(nextWritesYaml.getBytes(StandardCharsets.UTF_8)),
                catalog == null ? FunctionCatalog.empty() : catalog);

        return new CompiledResult(nextActionsTtl, nextWritesYaml, spec.actionIri, spec.actionVersion);
    }

    public static CompiledResult removeAction(String baseActionsTtl,
                                              String baseWritesYaml,
                                              String actionIri,
                                              String actionVersion,
                                              FunctionCatalog catalog) throws Exception {
        String cleanIri = requiredIri(actionIri, "actionIri");
        String targetVer = actionVersion == null ? "" : actionVersion.trim();

        ObjectNode yamlRoot = readYamlRoot(baseWritesYaml);
        ArrayNode keptMappings = StudioSourceSupport.json().createArrayNode();
        Set<String> keptTables = new LinkedHashSet<>();
        String dataSource = "maintenance";
        boolean removedAny = false;
        for (JsonNode m : yamlRoot.path("mappings")) {
            String mIri = m.path("actionIri").asText("");
            String mVer = m.path("actionVersion").asText("");
            if (mIri.equals(cleanIri) && (targetVer.isEmpty() || mVer.equals(targetVer))) {
                removedAny = true;
                continue;
            }
            keptMappings.add(m);
            dataSource = m.path("dataSource").asText(dataSource);
            String tbl = extractUpdateTable(m.path("steps").path(0).path("sql").asText(""));
            if (!tbl.isEmpty()) keptTables.add(tbl);
        }
        if (!removedAny) {
            throw new IllegalArgumentException("Action not found: " + cleanIri + (targetVer.isEmpty() ? "" : "@" + targetVer));
        }

        if (keptMappings.isEmpty()) {
            return new CompiledResult("", "", cleanIri, targetVer);
        }

        String nextActionsTtl = removeActionFromTurtle(baseActionsTtl, cleanIri, targetVer);
        Set<String> usedPolicies = collectUsedPolicies(nextActionsTtl);

        ObjectNode relations = yamlRoot.withObjectProperty("relations");
        List<String> relNames = new ArrayList<>();
        relations.fieldNames().forEachRemaining(relNames::add);
        for (String r : relNames) {
            if (!keptTables.contains(r)) relations.remove(r);
        }
        ObjectNode policies = yamlRoot.withObjectProperty("policies");
        List<String> polNames = new ArrayList<>();
        policies.fieldNames().forEachRemaining(polNames::add);
        for (String p : polNames) {
            if (!usedPolicies.contains(p)) policies.remove(p);
        }
        yamlRoot.set("mappings", keptMappings);
        String nextWritesYaml = YAML_MAPPER.writeValueAsString(yamlRoot);

        ActionRegistry.load(
                dataSource,
                new ByteArrayInputStream(nextActionsTtl.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(nextWritesYaml.getBytes(StandardCharsets.UTF_8)),
                catalog == null ? FunctionCatalog.empty() : catalog);

        return new CompiledResult(nextActionsTtl, nextWritesYaml, cleanIri, targetVer);
    }

    /** Enriches a FunctionActionDraftService.loadScene action node with lossless reverse-projected visual metadata. */
    public static void enrichActionNode(ObjectNode actNode,
                                        ActionRegistry.ActionType type,
                                        JsonNode mapping,
                                        JsonNode yamlRoot,
                                        Model actionsModel,
                                        Map<String, String> prefixes) {
        String table = extractUpdateTable(mapping.path("steps").path(0).path("sql").asText(""));
        actNode.put("targetRelation", table);
        JsonNode rel = yamlRoot.path("relations").path(table);
        String tenantCol = rel.path("tenantColumn").asText("");
        String keyCol = rel.path("keyColumn").asText("");
        String verCol = rel.path("versionColumn").isTextual() ? rel.path("versionColumn").asText("") : "";
        actNode.put("tenantColumn", tenantCol);
        actNode.put("keyColumn", keyCol);
        actNode.put("versionColumn", verCol);

        // Locate matching dy:Action node in actions.ttl RDF model
        Resource matchedAct = null;
        IRI dyAction = VF.createIRI(DY_NS + "Action");
        IRI dyActionIri = VF.createIRI(DY_NS + "actionIri");
        IRI dyVersion = VF.createIRI(DY_NS + "version");
        for (Resource subj : actionsModel.filter(null, RDF.TYPE, dyAction).subjects()) {
            String iri = firstVal(actionsModel, subj, dyActionIri);
            String ver = firstVal(actionsModel, subj, dyVersion);
            if (type.getActionIri().equals(iri) && type.getActionVersion().equals(ver)) {
                matchedAct = subj;
                break;
            }
        }
        String policyIri = "";
        String keyParam = "";
        String verParam = "";
        String tenantPred = "";
        String keyPred = "";
        String verPred = "";
        Map<String, ActionParamMeta> paramMeta = new LinkedHashMap<>();
        if (matchedAct != null) {
            policyIri = firstVal(actionsModel, matchedAct, VF.createIRI(DY_NS + "policy"));
            for (Value v : actionsModel.filter(matchedAct, VF.createIRI(DY_NS + "target"), null).objects()) {
                if (v instanceof Resource) {
                    Resource tgt = (Resource) v;
                    keyParam = firstVal(actionsModel, tgt, VF.createIRI(DY_NS + "keyParameter"));
                    verParam = firstVal(actionsModel, tgt, VF.createIRI(DY_NS + "versionParameter"));
                    tenantPred = firstVal(actionsModel, tgt, VF.createIRI(DY_NS + "tenantPredicate"));
                    keyPred = firstVal(actionsModel, tgt, VF.createIRI(DY_NS + "keyPredicate"));
                    verPred = firstVal(actionsModel, tgt, VF.createIRI(DY_NS + "versionPredicate"));
                    break;
                }
            }
            for (Value v : actionsModel.filter(matchedAct, VF.createIRI(DY_NS + "parameter"), null).objects()) {
                if (!(v instanceof Resource)) continue;
                Resource pRes = (Resource) v;
                String pName = firstVal(actionsModel, pRes, VF.createIRI(DY_NS + "name"));
                if (pName.isEmpty()) continue;
                ActionParamMeta pm = new ActionParamMeta();
                pm.name = pName;
                pm.derived = firstVal(actionsModel, pRes, VF.createIRI(DY_NS + "source")).endsWith("#Derived");
                pm.datatype = firstVal(actionsModel, pRes, VF.createIRI(DY_NS + "datatype"));
                if (pm.datatype.isEmpty()) pm.datatype = XSD.STRING.stringValue();
                pm.required = "true".equalsIgnoreCase(firstVal(actionsModel, pRes, VF.createIRI(DY_NS + "required")));
                String maxLenStr = firstVal(actionsModel, pRes, VF.createIRI(DY_NS + "maxLength"));
                if (!maxLenStr.isEmpty()) {
                    try { pm.maxLength = Integer.parseInt(maxLenStr); } catch (NumberFormatException ignored) {}
                }
                paramMeta.put(pName, pm);
            }
        }
        actNode.put("policyIri", policyIri);
        actNode.put("keyParameter", keyParam);
        actNode.put("versionParameter", verParam);
        actNode.put("tenantPredicate", tenantPred);
        actNode.put("keyPredicate", keyPred);
        actNode.put("versionPredicate", verPred);

        ArrayNode rolesArr = actNode.putArray("allowedRoles");
        JsonNode polRoles = yamlRoot.path("policies").path(policyIri).path("roles");
        if (polRoles.isArray()) {
            for (JsonNode r : polRoles) {
                if (r.isTextual()) rolesArr.add(r.asText());
            }
        }

        JsonNode steps = mapping.path("steps");
        boolean singleUpdateExisting = "EXISTING".equalsIgnoreCase(type.getTargetMode())
                && steps.isArray() && steps.size() == 1
                && "UPDATE".equalsIgnoreCase(steps.path(0).path("operation").asText(""))
                && !table.isEmpty();
        actNode.put("visualEditable", singleUpdateExisting);

        // Reverse-map SPARQL SELECT variable -> predicate IRI
        String selectSparql = mapping.path("bindings").path("select").asText("");
        Map<String, String> propByVar = extractSelectPredicates(selectSparql, prefixes);
        Map<String, String> inputParamByCol = extractUpdateSetParams(steps.path(0));
        Map<String, String> expectedOriginals = type.getExpectedOriginals();
        String sql = steps.path(0).path("sql").asText("");
        Set<String> nullSafeCols = new LinkedHashSet<>();
        Matcher nsMatcher = Pattern.compile("(?i)([a-z_][a-z_0-9]*)\\s+IS\\s+NOT\\s+DISTINCT\\s+FROM\\s+\\?").matcher(sql);
        while (nsMatcher.find()) nullSafeCols.add(nsMatcher.group(1).toLowerCase(Locale.ROOT));

        // Rebuild enriched columns array preserving original ordering
        Set<String> allCols = new LinkedHashSet<>();
        allCols.addAll(inputParamByCol.keySet());
        allCols.addAll(expectedOriginals.keySet());
        allCols.addAll(nullSafeCols);
        Matcher setMatch = Pattern.compile("(?is)\\bSET\\b(.*?)\\bWHERE\\b").matcher(sql);
        if (setMatch.find()) {
            Matcher cm = Pattern.compile("([a-z_][a-z_0-9]*)\\s*=").matcher(setMatch.group(1));
            while (cm.find()) allCols.add(cm.group(1).toLowerCase(Locale.ROOT));
        }
        Matcher whereMatch = Pattern.compile("(?is)\\bWHERE\\b(.*)$").matcher(sql);
        if (whereMatch.find()) {
            Matcher cm = Pattern.compile("([a-z_][a-z_0-9]*)\\s*=").matcher(whereMatch.group(1));
            while (cm.find()) allCols.add(cm.group(1).toLowerCase(Locale.ROOT));
        }

        String ns = namespaceOf(type.getActionIri());
        ArrayNode colMatrix = actNode.putArray("columns");
        for (String col : allCols) {
            boolean isTenant = col.equals(tenantCol);
            boolean isKey = col.equals(keyCol);
            boolean isVer = !verCol.isEmpty() && col.equals(verCol);
            String inputParam = inputParamByCol.getOrDefault(col, "");
            String derivedParam = expectedOriginals.getOrDefault(col, "");
            ActionParamMeta inMeta = paramMeta.get(inputParam);
            ActionParamMeta derMeta = paramMeta.get(derivedParam);
            String propIri = "";
            if (!derivedParam.isEmpty() && propByVar.containsKey(derivedParam)) {
                propIri = propByVar.get(derivedParam);
            } else if (isTenant) {
                propIri = tenantPred;
            } else if (isKey) {
                propIri = keyPred;
            } else if (isVer) {
                propIri = verPred;
            } else {
                propIri = ns + toCamel(col);
            }
            String dtIri = inMeta != null ? inMeta.datatype
                    : (derMeta != null ? derMeta.datatype : (isVer ? XSD.INTEGER.stringValue() : XSD.STRING.stringValue()));
            boolean updatable = !inputParam.isEmpty() && !isTenant && !isKey && !isVer;
            boolean required = inMeta != null ? inMeta.required : (isTenant || isKey || isVer);
            ObjectNode cNode = colMatrix.addObject()
                    .put("column", col)
                    .put("propertyIri", propIri)
                    .put("datatypeIri", dtIri)
                    .put("jdbcType", toJdbcType(dtIri))
                    .put("inputParam", inputParam)
                    .put("derivedParam", derivedParam)
                    .put("updatable", updatable)
                    .put("originalLocked", expectedOriginals.containsKey(col) || nullSafeCols.contains(col))
                    .put("nullSafe", nullSafeCols.contains(col))
                    .put("required", required)
                    .put("versionIncrement", isVer)
                    .put("isKey", isKey)
                    .put("isTenant", isTenant)
                    .put("isVersion", isVer);
            if (inMeta != null && inMeta.maxLength != null) {
                cNode.put("maxLength", inMeta.maxLength);
            }
        }
    }

    private static String mergeActionIntoTurtle(String baseTtl, VisualActionSpec spec,
                                                String ns, String actNodeLocal, String targetNodeLocal) throws Exception {
        String existing = baseTtl == null ? "" : baseTtl;
        String baseCleaned = existing.isBlank() ? "" : removeActionFromTurtle(existing, spec.actionIri, spec.actionVersion);

        StringBuilder sb = new StringBuilder();
        if (baseCleaned.isBlank()) {
            sb.append("@prefix dy: <").append(DY_NS).append("> .\n");
            sb.append("@prefix ex: <").append(ns).append("> .\n");
            sb.append("@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n");
        } else {
            sb.append(baseCleaned.stripTrailing()).append("\n\n");
            if (!baseCleaned.contains("@prefix dy:")) {
                sb.insert(0, "@prefix dy: <" + DY_NS + "> .\n");
            }
            if (!baseCleaned.contains("@prefix xsd:")) {
                sb.insert(0, "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n");
            }
        }

        // Use unique full IRIs for generated action/target/param subjects to avoid prefix collisions.
        String actionSubj = "<" + ns + actNodeLocal + ">";
        String targetSubj = "<" + ns + targetNodeLocal + ">";
        List<String> paramRefs = new ArrayList<>();
        StringBuilder paramBlocks = new StringBuilder();

        String keyParamSubj = "<" + ns + actNodeLocal + "_p_" + spec.keyParameter + ">";
        paramRefs.add(keyParamSubj);
        paramBlocks.append(keyParamSubj).append(" dy:name \"").append(spec.keyParameter)
                .append("\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n");

        if ("KEY_AND_ROW_VERSION".equals(spec.concurrencyMode) && spec.versionParameter != null) {
            String verSubj = "<" + ns + actNodeLocal + "_p_" + spec.versionParameter + ">";
            paramRefs.add(verSubj);
            paramBlocks.append(verSubj).append(" dy:name \"").append(spec.versionParameter)
                    .append("\" ; dy:source dy:Derived ; dy:datatype xsd:integer ; dy:required true .\n");
        }

        for (ColumnSpec col : spec.columns) {
            if (col.originalLock && col.derivedParam != null && !"KEY_ONLY".equals(spec.concurrencyMode)) {
                String dSubj = "<" + ns + actNodeLocal + "_p_" + col.derivedParam + ">";
                paramRefs.add(dSubj);
                paramBlocks.append(dSubj).append(" dy:name \"").append(col.derivedParam)
                        .append("\" ; dy:source dy:Derived ; dy:datatype <").append(col.datatypeIri)
                        .append("> ; dy:required false .\n");
            }
            if (col.updatable && col.inputParam != null) {
                String iSubj = "<" + ns + actNodeLocal + "_p_" + col.inputParam + ">";
                paramRefs.add(iSubj);
                paramBlocks.append(iSubj).append(" dy:name \"").append(col.inputParam)
                        .append("\" ; dy:source dy:Input ; dy:datatype <").append(col.datatypeIri)
                        .append("> ; dy:required ").append(col.required ? "true" : "false");
                if (XSD.STRING.stringValue().equals(col.datatypeIri)) {
                    paramBlocks.append(" ; dy:maxLength ").append(col.maxLength == null ? 500 : col.maxLength);
                }
                paramBlocks.append(" .\n");
            }
        }

        String dyConcurrency = "KEY_AND_ROW_VERSION".equals(spec.concurrencyMode)
                ? "dy:KeyAndRowVersion"
                : ("KEY_ONLY".equals(spec.concurrencyMode) ? "dy:KeyOnly" : "dy:KeyAndModifiedOriginals");

        sb.append(actionSubj).append(" a dy:Action ;\n");
        sb.append("    dy:actionIri <").append(spec.actionIri).append("> ;\n");
        sb.append("    dy:version \"").append(spec.actionVersion).append("\" ;\n");
        sb.append("    dy:target ").append(targetSubj).append(" ;\n");
        sb.append("    dy:policy <").append(spec.policyIri).append("> ;\n");
        if (!spec.functionGuards.isEmpty()) {
            sb.append("    dy:functionGuard ( ");
            for (String g : spec.functionGuards) {
                sb.append('"').append(g).append("\" ");
            }
            sb.append(") ;\n");
        }
        sb.append("    dy:parameter ").append(String.join(", ", paramRefs)).append(" ;\n");
        sb.append("    dy:preconditions () .\n\n");

        sb.append(targetSubj).append("\n");
        sb.append("    dy:class <").append(spec.targetClassIri).append("> ;\n");
        sb.append("    dy:mode dy:Existing ;\n");
        sb.append("    dy:concurrencyMode ").append(dyConcurrency).append(" ;\n");
        sb.append("    dy:tenantPredicate <").append(spec.tenantPredicate).append("> ;\n");
        sb.append("    dy:keyPredicate <").append(spec.keyPredicate).append("> ;\n");
        if ("KEY_AND_ROW_VERSION".equals(spec.concurrencyMode) && spec.versionPredicate != null && spec.versionParameter != null) {
            sb.append("    dy:versionPredicate <").append(spec.versionPredicate).append("> ;\n");
            sb.append("    dy:versionParameter \"").append(spec.versionParameter).append("\" ;\n");
        }
        sb.append("    dy:keyParameter \"").append(spec.keyParameter).append("\" .\n\n");
        sb.append(paramBlocks);
        return sb.toString();
    }

    private static String removeActionFromTurtle(String baseTtl, String actionIri, String actionVersion) throws Exception {
        if (baseTtl == null || baseTtl.isBlank()) return "";
        Model model = OntologyTurtleCodec.parseRdfModel(baseTtl);
        OntologyTurtleCodec.TurtleSpanIndex index = OntologyTurtleCodec.indexTurtle(baseTtl);
        IRI dyAction = VF.createIRI(DY_NS + "Action");
        IRI dyActionIri = VF.createIRI(DY_NS + "actionIri");
        IRI dyVersion = VF.createIRI(DY_NS + "version");
        IRI dyTarget = VF.createIRI(DY_NS + "target");
        IRI dyParam = VF.createIRI(DY_NS + "parameter");

        Set<String> removedSubjects = new LinkedHashSet<>();
        Set<String> candidateOrphans = new LinkedHashSet<>();
        Set<String> keptRefs = new LinkedHashSet<>();

        for (Resource subj : model.filter(null, RDF.TYPE, dyAction).subjects()) {
            String iri = firstVal(model, subj, dyActionIri);
            String ver = firstVal(model, subj, dyVersion);
            boolean match = iri.equals(actionIri) && (actionVersion.isEmpty() || ver.equals(actionVersion));
            if (match) {
                if (subj instanceof IRI) removedSubjects.add(subj.stringValue());
                for (Value t : model.filter(subj, dyTarget, null).objects()) {
                    if (t instanceof IRI) candidateOrphans.add(t.stringValue());
                }
                for (Value p : model.filter(subj, dyParam, null).objects()) {
                    if (p instanceof IRI) candidateOrphans.add(p.stringValue());
                }
            } else {
                for (Value t : model.filter(subj, dyTarget, null).objects()) {
                    if (t instanceof IRI) keptRefs.add(t.stringValue());
                }
                for (Value p : model.filter(subj, dyParam, null).objects()) {
                    if (p instanceof IRI) keptRefs.add(p.stringValue());
                }
            }
        }
        candidateOrphans.removeAll(keptRefs);
        removedSubjects.addAll(candidateOrphans);
        if (removedSubjects.isEmpty()) return baseTtl;

        List<int[]> ranges = new ArrayList<>();
        for (OntologyTurtleCodec.SubjectSpan sp : index.spans) {
            if (removedSubjects.contains(sp.subjectIri)) {
                int end = sp.endOffset;
                while (end < baseTtl.length() && (baseTtl.charAt(end) == ' ' || baseTtl.charAt(end) == '\t')) end++;
                if (end < baseTtl.length() && baseTtl.charAt(end) == '\r') end++;
                if (end < baseTtl.length() && baseTtl.charAt(end) == '\n') end++;
                ranges.add(new int[]{sp.commentStart, end});
            }
        }
        ranges.sort((a, b) -> Integer.compare(b[0], a[0]));
        StringBuilder out = new StringBuilder(baseTtl);
        int lastStart = Integer.MAX_VALUE;
        for (int[] r : ranges) {
            if (r[1] <= lastStart) {
                out.replace(r[0], r[1], "");
                lastStart = r[0];
            }
        }
        return out.toString().replaceAll("\\n{3,}", "\n\n").stripTrailing() + "\n";
    }

    private static Set<String> collectUsedPolicies(String actionsTtl) {
        Set<String> out = new LinkedHashSet<>();
        try {
            Model model = OntologyTurtleCodec.parseRdfModel(actionsTtl);
            for (Statement st : model.filter(null, VF.createIRI(DY_NS + "policy"), null)) {
                out.add(st.getObject().stringValue());
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static ObjectNode readYamlRoot(String writesYaml) throws Exception {
        if (writesYaml == null || writesYaml.isBlank()) {
            ObjectNode root = StudioSourceSupport.json().createObjectNode().put("schemaVersion", 1);
            root.putObject("relations");
            root.putObject("policies");
            root.putArray("mappings");
            return root;
        }
        JsonNode tree = YAML_MAPPER.readTree(writesYaml);
        if (tree instanceof ObjectNode) {
            // Convert YAML tree to clean Jackson JsonNodeFactory ObjectNode
            return (ObjectNode) StudioSourceSupport.json().readTree(StudioSourceSupport.json().writeValueAsString(tree));
        }
        ObjectNode root = StudioSourceSupport.json().createObjectNode().put("schemaVersion", 1);
        root.putObject("relations");
        root.putObject("policies");
        root.putArray("mappings");
        return root;
    }

    private static Map<String, String> extractSelectPredicates(String selectSparql, Map<String, String> prefixes) {
        Map<String, String> byVar = new LinkedHashMap<>();
        if (selectSparql == null || selectSparql.isBlank()) return byVar;
        Map<String, String> effectivePrefixes = new LinkedHashMap<>(prefixes == null ? Map.of() : prefixes);
        Matcher pm = Pattern.compile("(?i)PREFIX\\s+([A-Za-z0-9_-]*):\\s*<([^>]+)>").matcher(selectSparql);
        while (pm.find()) effectivePrefixes.put(pm.group(1), pm.group(2));

        Matcher opt = SELECT_OPT_PROP_RE.matcher(selectSparql);
        while (opt.find()) {
            String iri = opt.group(1) != null ? opt.group(1) : expandQName(opt.group(2), effectivePrefixes);
            if (!iri.isEmpty()) byVar.put(opt.group(3), iri);
        }
        Matcher plain = SELECT_PLAIN_PROP_RE.matcher(selectSparql);
        while (plain.find()) {
            String var = plain.group(3);
            if (byVar.containsKey(var)) continue;
            String iri = plain.group(1) != null ? plain.group(1) : expandQName(plain.group(2), effectivePrefixes);
            if (!iri.isEmpty()) byVar.put(var, iri);
        }
        return byVar;
    }

    private static Map<String, String> extractUpdateSetParams(JsonNode step) {
        Map<String, String> out = new LinkedHashMap<>();
        String sql = step.path("sql").asText("");
        JsonNode params = step.path("parameters");
        if (!params.isArray()) return out;
        Matcher setMatch = Pattern.compile("(?is)\\bSET\\b(.*?)\\bWHERE\\b").matcher(sql);
        if (!setMatch.find()) return out;
        String setBody = setMatch.group(1);
        int qIdx = 0;
        for (String assignment : setBody.split(",")) {
            String trimmed = assignment.trim();
            int eq = trimmed.indexOf('=');
            if (eq < 0) continue;
            String col = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String rhs = trimmed.substring(eq + 1).trim();
            if ("?".equals(rhs)) {
                if (qIdx < params.size()) {
                    out.put(col, params.get(qIdx).path("parameter").asText(""));
                }
                qIdx++;
            }
        }
        return out;
    }

    private static String expandQName(String qname, Map<String, String> prefixes) {
        if (qname == null) return "";
        int colon = qname.indexOf(':');
        if (colon < 0) return "";
        String ns = prefixes.get(qname.substring(0, colon));
        return ns == null ? "" : ns + qname.substring(colon + 1);
    }

    private static String extractUpdateTable(String sql) {
        if (sql == null) return "";
        Matcher m = Pattern.compile("(?i)(?:UPDATE|INTO|FROM)\\s+([a-z_][a-z_0-9]*\\.[a-z_][a-z_0-9]*)").matcher(sql);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
    }

    private static String firstVal(Model model, Resource subj, IRI pred) {
        for (Value v : model.filter(subj, pred, null).objects()) {
            return v.stringValue();
        }
        return "";
    }

    static String normalizeQualifiedTable(String raw, String dialect) {
        String clean = (raw == null ? "" : raw).trim().replace("\"", "").toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) throw new IllegalArgumentException("targetRelation is required.");
        if (!clean.contains(".")) {
            clean = ("duckdb".equals(dialect) ? "main." : "public.") + clean;
        }
        if (!QUALIFIED_TABLE.matcher(clean).matches()) {
            throw new IllegalArgumentException("targetRelation must match schema.table lowercase SQL identifiers: " + raw);
        }
        return clean;
    }

    static String normalizeSqlIdent(String raw, String field) {
        String clean = (raw == null ? "" : raw).trim().replace("\"", "").toLowerCase(Locale.ROOT);
        if (!SQL_IDENT.matcher(clean).matches()) {
            throw new IllegalArgumentException(field + " must be a lowercase SQL identifier ([a-z_][a-z_0-9]*): " + raw);
        }
        return clean;
    }

    private static String normalizeDatatype(String raw) {
        String v = blankOr(raw, XSD.STRING.stringValue());
        if (v.equals(XSD.INT.stringValue()) || v.equals(XSD.LONG.stringValue()) || v.equals("xsd:integer")) {
            return XSD.INTEGER.stringValue();
        }
        if (v.equals(XSD.DOUBLE.stringValue()) || v.equals(XSD.FLOAT.stringValue()) || v.equals("xsd:decimal")) {
            return XSD.DECIMAL.stringValue();
        }
        if (v.equals("xsd:boolean")) return XSD.BOOLEAN.stringValue();
        if (v.equals("xsd:date")) return XSD.DATE.stringValue();
        if (v.equals("xsd:dateTime")) return XSD.DATETIME.stringValue();
        if (v.equals("xsd:string")) return XSD.STRING.stringValue();
        if (Set.of(XSD.STRING.stringValue(), XSD.BOOLEAN.stringValue(), XSD.INTEGER.stringValue(),
                XSD.DECIMAL.stringValue(), XSD.DATE.stringValue(), XSD.DATETIME.stringValue()).contains(v)) {
            return v;
        }
        return XSD.STRING.stringValue();
    }

    public static String toJdbcType(String xsdIri) {
        if (XSD.BOOLEAN.stringValue().equals(xsdIri)) return "BOOLEAN";
        if (XSD.INTEGER.stringValue().equals(xsdIri)) return "INTEGER";
        if (XSD.DECIMAL.stringValue().equals(xsdIri)) return "DECIMAL";
        if (XSD.DATE.stringValue().equals(xsdIri)) return "DATE";
        if (XSD.DATETIME.stringValue().equals(xsdIri)) return "TIMESTAMP_WITH_TIMEZONE";
        return "VARCHAR";
    }

    private static String requiredIri(String raw, String field) {
        String clean = (raw == null ? "" : raw).trim();
        if (clean.isEmpty()) throw new IllegalArgumentException(field + " is required.");
        StudioSourceSupport.checkAbsoluteIriTerm(clean);
        return clean;
    }

    private static String safeParamName(String raw, String fallback) {
        String clean = (raw == null ? "" : raw).replaceAll("[^A-Za-z0-9_]", "");
        if (clean.isEmpty() || !Character.isLetter(clean.charAt(0))) {
            clean = fallback + clean;
        }
        if (RESERVED_PARAMS.contains(clean)) {
            clean = clean + "Val";
        }
        if (clean.length() > 63) clean = clean.substring(0, 63);
        if (!PARAM_NAME.matcher(clean).matches()) return fallback + "Param";
        return clean;
    }

    private static String uniqueParam(String candidate, Set<String> used) {
        String name = candidate;
        int i = 2;
        while (!used.add(name)) {
            name = candidate + i;
            i++;
        }
        return name;
    }

    private static String namespaceOf(String iri) {
        int hash = iri.lastIndexOf('#');
        int slash = iri.lastIndexOf('/');
        int sep = Math.max(hash, slash);
        return sep >= 0 ? iri.substring(0, sep + 1) : DEFAULT_ACTION_NS;
    }

    private static String localName(String iri) {
        int hash = iri.lastIndexOf('#');
        int slash = iri.lastIndexOf('/');
        int sep = Math.max(hash, slash);
        String local = sep >= 0 && sep + 1 < iri.length() ? iri.substring(sep + 1) : "action";
        String clean = local.replaceAll("[^A-Za-z0-9_]", "_");
        return clean.isEmpty() ? "action" : clean;
    }

    private static String toCamel(String snake) {
        String[] parts = snake.split("_+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) continue;
            if (sb.length() == 0) sb.append(parts[i].toLowerCase(Locale.ROOT));
            else sb.append(capitalize(parts[i].toLowerCase(Locale.ROOT)));
        }
        return sb.length() == 0 ? "field" : sb.toString();
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String blankOr(String val, String fallback) {
        return val == null || val.isBlank() ? fallback : val.trim();
    }

    private static final class ActionParamMeta {
        String name;
        boolean derived;
        String datatype;
        boolean required;
        Integer maxLength;
    }
}

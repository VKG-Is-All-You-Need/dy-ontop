package it.unibz.inf.ontop.action;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;

import java.io.IOException;
import java.io.InputStream;
import java.sql.JDBCType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static it.unibz.inf.ontop.action.TurtleActions.require;

final class YamlActionMappings {
    private static final int MAX_FILE_BYTES = 1_048_576;
    private static final Set<String> DIALECTS = Set.of("postgresql", "duckdb");
    private static final YAMLFactory YAML = YAMLFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final ObjectMapper READER = new ObjectMapper(YAML)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private final Map<String, SqlActionTemplate.Relation> relations = new LinkedHashMap<>();
    private final Map<String, Set<String>> policies = new LinkedHashMap<>();
    private final Map<String, String> iriRules = new LinkedHashMap<>();

    static ActionRegistry compile(String dataSource, Map<List<String>, ActionPlan.Definition> definitions,
                                  InputStream input) throws IOException {
        return compile(dataSource, definitions, input, FunctionCatalog.empty());
    }

    static ActionRegistry compile(String dataSource, Map<List<String>, ActionPlan.Definition> definitions,
                                  InputStream input, FunctionCatalog functions) throws IOException {
        return new YamlActionMappings().release(dataSource, definitions, read(input),
                functions == null ? FunctionCatalog.empty() : functions);
    }

    private ActionRegistry release(String dataSource, Map<List<String>, ActionPlan.Definition> definitions,
                                   JsonNode root, FunctionCatalog functions) {
        fields(root, "schemaVersion", "mappings", "relations", "policies", "iriRules");
        require(integer(root, "schemaVersion") == 1, "Unsupported Action mapping schema version");

        var declaredRelations = required(root, "relations");
        require(declaredRelations.isObject(), "relations must contain named tables");
        declaredRelations.fields().forEachRemaining(entry -> {
            String table = entry.getKey();
            require(table.matches("[a-z_][a-z_0-9]{0,62}\\.[a-z_][a-z_0-9]{0,62}"), "Expected a qualified table name");
            JsonNode columns = entry.getValue();
            fields(columns, "tenantColumn", "keyColumn", "versionColumn");
            relations.put(table, new SqlActionTemplate.Relation(text(columns, "tenantColumn"), text(columns, "keyColumn"),
                    columns.has("versionColumn") && !columns.get("versionColumn").isNull()
                            ? text(columns, "versionColumn") : null));
        });
        JsonNode declaredPolicies = required(root, "policies");
        require(declaredPolicies.isObject(), "policies must contain policy IRIs");
        declaredPolicies.fields().forEachRemaining(entry -> {
            ValueType.iri(entry.getKey());
            fields(entry.getValue(), "roles");
            var roles = strings(required(entry.getValue(), "roles"));
            require(!roles.isEmpty() && roles.stream().allMatch(role -> role.matches("[A-Za-z_][A-Za-z0-9_.:-]{0,63}")),
                    "Policy must contain valid role names");
            policies.put(entry.getKey(), roles);
        });
        if (root.has("iriRules")) {
            JsonNode rules = required(root, "iriRules");
            require(rules.isObject(), "iriRules must contain named templates");
            rules.fields().forEachRemaining(entry -> {
                ValueType.iri(entry.getKey());
                String template = text(entry.getValue());
                require(template.indexOf("{tenant}") >= 0 && template.indexOf("{key}") >= 0,
                        "An IRI template needs tenant and key slots");
                ValueType.iri(template.replace("{tenant}", "tenant").replace("{key}", "key"));
                iriRules.put(entry.getKey(), template);
            });
        }

        var plans = new LinkedHashMap<List<String>, ActionPlan>();
        for (JsonNode mapping : array(required(root, "mappings"))) {
            List<String> key = List.of(text(mapping, "actionIri"), text(mapping, "actionVersion"));
            ActionPlan.Definition definition = definitions.get(key);
            require(definition != null, "No definition for mapping " + key);
            require(!plans.containsKey(key), "Duplicate Action mapping " + key);
            try {
                plans.put(key, compilePlan(dataSource, definition, mapping));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid mapping for " + key + ": " + e.getMessage(), e);
            }
        }
        require(plans.keySet().equals(definitions.keySet()), "Each Action definition must have exactly one mapping");
        return new ActionRegistry(plans, relations, functions);
    }

    private ActionPlan compilePlan(String dataSource, ActionPlan.Definition definition, JsonNode mapping) {
        fields(mapping, "actionIri", "actionVersion", "dataSource", "dialect", "bindings", "expectedOriginals", "steps");
        require(text(mapping, "dataSource").equals(dataSource), "Mapping targets a different data source");
        String dialect = text(mapping, "dialect");
        require(DIALECTS.contains(dialect), "Unsupported Action SQL dialect " + dialect);
        Set<String> roles = policies.get(definition.policy);
        require(roles != null, "Unknown policy " + definition.policy);

        Map<String, String> expectedOriginals = new LinkedHashMap<>();
        if (mapping.has("expectedOriginals")) {
            JsonNode origNode = required(mapping, "expectedOriginals");
            require(origNode.isObject(), "expectedOriginals must be a column-to-parameter map");
            origNode.fields().forEachRemaining(entry -> {
                String col = SqlActionTemplate.identifier(entry.getKey());
                String paramName = TurtleActions.name(text(entry.getValue()));
                ActionPlan.Parameter param = definition.parameters.get(paramName);
                require(param != null && param.derived,
                        "expectedOriginals parameter must be a declared derived parameter: " + paramName);
                expectedOriginals.put(col, paramName);
            });
        }

        String template = null;
        ActionPlan.Selection selection = null;
        if (definition.mode == ActionPlan.Mode.EXISTING) {
            JsonNode bindings = required(mapping, "bindings");
            fields(bindings, "select", "inputs", "outputs");
            String sparql = text(bindings, "select");
            var outputs = new LinkedHashMap<String, String>();
            JsonNode projected = required(bindings, "outputs");
            require(projected.isObject(), "SELECT outputs must be named");
            projected.fields().forEachRemaining(entry -> outputs.put(TurtleActions.name(entry.getKey()),
                    TurtleActions.name(text(entry.getValue()))));
            selection = new ActionPlan.Selection(sparql, QueryParserUtil.parseTupleQuery(QueryLanguage.SPARQL, sparql, null),
                    names(required(bindings, "inputs")), outputs);
            SparqlActionTemplates.verifySelection(definition, selection);
        } else {
            require(!mapping.has("bindings"), "Create uses input keys instead of SELECT bindings");
            require(expectedOriginals.isEmpty(), "Create cannot define expectedOriginals");
            template = iriRules.get(definition.iriRule);
            require(template != null, "Unknown target IRI rule " + definition.iriRule);
        }

        for (var guard : definition.guards) {
            SparqlActionTemplates.verifyGuard(definition, guard);
        }
        List<ActionPlan.Step> steps = compileSteps(definition, expectedOriginals, array(required(mapping, "steps")));
        return new ActionPlan(definition, roles, template, selection, steps, dialect, expectedOriginals);
    }

    private List<ActionPlan.Step> compileSteps(ActionPlan.Definition definition,
                                               Map<String, String> expectedOriginals,
                                               Iterable<JsonNode> specifications) {
        var steps = new ArrayList<ActionPlan.Step>();
        var ids = new HashSet<String>();
        String primary = null;
        for (JsonNode spec : specifications) {
            fields(spec, "id", "operation", "sql", "parameters", "expectedRows");
            String id = TurtleActions.name(text(spec, "id"));
            require(ids.add(id), "Duplicate step " + id);
            String sql = text(spec, "sql");
            SqlActionTemplate template = SqlActionTemplate.parse(sql);
            require(template.operation.name().equals(text(spec, "operation")), "SQL operation mismatch in " + id);
            var relation = relations.get(template.table);
            require(relation != null, "Unregistered writable relation " + template.table);
            var slots = new ArrayList<ActionPlan.Slot>();
            for (JsonNode slot : array(required(spec, "parameters"))) {
                slots.add(slot(definition, slot));
            }
            var count = required(spec, "expectedRows");
            fields(count, "min", "max");
            int min = integer(count, "min");
            int max = integer(count, "max");
            require(min >= 0 && max >= min && max <= 1000, "Invalid affected row count range");
            boolean first = steps.isEmpty();
            if (first) {
                require(min == 1 && max == 1, "The primary step must affect exactly one row");
                primary = template.table;
            } else {
                require(!template.table.equals(primary), "Additional steps must use dependent relations");
            }
            Long initialVersion = template.verify(relation, definition, expectedOriginals, slots, first);
            steps.add(new ActionPlan.Step(id, template, sql, slots, min, max, initialVersion));
        }
        require(!steps.isEmpty(), "The Action must contain a SQL step");
        return steps;
    }

    private static ActionPlan.Slot slot(ActionPlan.Definition definition, JsonNode slot) {
        fields(slot, "parameter", "jdbcType", "onAbsent");
        String name = TurtleActions.name(text(slot, "parameter"));
        JDBCType jdbc = JDBCType.valueOf(text(slot, "jdbcType"));
        ActionPlan.Parameter parameter = definition.parameters.get(name);
        require(parameter != null || TurtleActions.RESERVED.contains(name), "Unknown SQL parameter " + name);
        ValueType type = parameter == null ? (name.equals("target") ? ValueType.RESOURCE : ValueType.STRING) : parameter.type;
        require(type.supports(jdbc), "Incompatible JDBC type for " + name);
        boolean setNull = slot.has("onAbsent");
        require(!setNull || text(slot, "onAbsent").equals("setNull"), "Unsupported absent parameter handling");
        require(parameter == null ? !setNull : parameter.required != setNull,
                "Optional SQL parameters must declare onAbsent: setNull");
        return new ActionPlan.Slot(name, jdbc);
    }

    private static Set<String> names(JsonNode values) {
        var names = strings(values);
        names.forEach(TurtleActions::name);
        return names;
    }

    private static Set<String> strings(JsonNode values) {
        var strings = new HashSet<String>();
        for (JsonNode value : array(values)) {
            require(strings.add(text(value)), "Duplicate list element " + value);
        }
        return strings;
    }

    static void fields(JsonNode node, String... fields) {
        require(node.isObject(), "Expected a YAML object");
        var permitted = Set.of(fields);
        node.fieldNames().forEachRemaining(name -> require(permitted.contains(name), "Unknown YAML field " + name));
    }

    private static Iterable<JsonNode> array(JsonNode node) {
        require(node.isArray(), "Expected a YAML list");
        return node;
    }

    static JsonNode required(JsonNode node, String field) {
        JsonNode value = node.get(field);
        require(value != null && !value.isNull(), "Missing YAML field " + field);
        return value;
    }

    static String text(JsonNode node, String field) {
        return text(required(node, field));
    }

    static String text(JsonNode node) {
        require(node.isTextual() && !node.textValue().isBlank(), "Expected nonempty YAML text");
        return node.textValue();
    }

    static int integer(JsonNode node, String field) {
        JsonNode value = required(node, field);
        require(value.isIntegralNumber() && value.canConvertToInt(), "Expected integer field " + field);
        return value.intValue();
    }

    static JsonNode read(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        require(bytes.length <= MAX_FILE_BYTES, "YAML configuration file is too large");
        try (var parser = YAML.createParser(bytes)) {
            while (parser.nextToken() != null) {
                require(!parser.isCurrentAlias() && parser.getObjectId() == null && parser.getTypeId() == null,
                        "YAML anchors, aliases and explicit tags are unsupported");
            }
        }
        JsonNode root = READER.readTree(bytes);
        require(root != null, "Empty YAML configuration");
        return root;
    }
}

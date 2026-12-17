package it.unibz.inf.ontop.action;

import it.unibz.inf.ontop.action.ActionExecutionException.Code;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Immutable release of Action definitions and reviewed write mappings for one data source. */
public final class ActionRegistry {
    private final Map<List<String>, ActionPlan> plans;
    private final Map<String, SqlActionTemplate.Relation> relations;

    ActionRegistry(Map<List<String>, ActionPlan> plans, Map<String, SqlActionTemplate.Relation> relations) {
        this.plans = Map.copyOf(plans);
        this.relations = Map.copyOf(relations);
    }

    public static ActionRegistry load(String dataSource, InputStream definitions, InputStream mappings) throws IOException {
        return YamlActionMappings.compile(dataSource, TurtleActions.read(definitions), mappings);
    }

    /** Checks definition references against the deployment ontology, including its imports. */
    public void validateVocabulary(Set<String> classes, Set<String> properties) {
        for (ActionPlan plan : plans.values()) {
            var definition = plan.definition;
            TurtleActions.require(classes.contains(definition.targetClass.stringValue()),
                    "Unknown target class for " + definition.identity());
            if (definition.mode == ActionPlan.Mode.EXISTING) {
                for (var predicate : List.of(definition.tenantPredicate, definition.keyPredicate, definition.versionPredicate)) {
                    TurtleActions.require(properties.contains(predicate.stringValue()),
                            "Unknown target property " + predicate + " for " + definition.identity());
                }
            }
        }
    }

    public List<ActionType> list(ActionPrincipal principal) {
        return plans.values().stream().filter(plan -> permitted(plan, principal))
                .map(ActionType::new)
                .sorted(Comparator.comparing(ActionType::getActionIri).thenComparing(ActionType::getActionVersion))
                .collect(Collectors.toUnmodifiableList());
    }

    /** Looks up the schema for a deployment-time reference. Request authorization stays in ActionService. */
    public Optional<ActionType> describe(String iri, String version) {
        return Optional.ofNullable(plans.get(List.of(iri, version))).map(ActionType::new);
    }

    /** Checks the installed audit schema, columns used by DML, and primary target identity constraints. */
    public void validateDatabase(DataSource source) throws SQLException {
        try (Connection connection = source.getConnection(); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("SELECT pg_is_in_recovery() OR current_setting('transaction_read_only')::boolean")) {
                if (!result.next() || result.getBoolean(1) || connection.isReadOnly()) {
                    throw new SQLException("Action mappings require a writable PostgreSQL primary");
                }
            }
            statement.execute("SELECT request_digest FROM dy_action.execution WHERE FALSE");
            statement.execute("SELECT target_key FROM dy_action.success_audit WHERE FALSE");
            statement.execute("SELECT attempt_id FROM dy_action.attempt WHERE FALSE");
            var required = new TreeMap<String, Set<String>>();
            plans.values().forEach(plan -> plan.steps.forEach(step ->
                    required.computeIfAbsent(step.table, table -> new TreeSet<>()).addAll(step.columns)));
            for (var entry : required.entrySet()) {
                String table = entry.getKey();
                var relation = relations.get(table);
                String[] name = table.split("\\.");
                var columns = new HashSet<String>();
                try (var result = connection.getMetaData().getColumns(null, name[0], name[1], null)) {
                    while (result.next()) {
                        if (name[0].equals(result.getString("TABLE_SCHEM")) && name[1].equals(result.getString("TABLE_NAME"))) {
                            columns.add(result.getString("COLUMN_NAME"));
                        }
                    }
                }
                var missing = entry.getValue();
                missing.add(relation.tenant);
                missing.add(relation.key);
                if (relation.version != null) missing.add(relation.version);
                missing.removeAll(columns);
                if (!missing.isEmpty()) {
                    throw new SQLException("Missing mapped columns in " + table + " (" + String.join(", ", missing) + ")");
                }
                if (relation.version != null) {
                    var key = new HashSet<String>();
                    try (var result = connection.getMetaData().getPrimaryKeys(null, name[0], name[1])) {
                        while (result.next()) {
                            key.add(result.getString("COLUMN_NAME"));
                        }
                    }
                    if (!key.equals(Set.of(relation.tenant, relation.key))) {
                        throw new SQLException("Primary key must be tenant and target key for " + table);
                    }
                }
            }
        }
    }

    ActionPlan get(String iri, String version, ActionPrincipal principal) throws ActionExecutionException {
        ActionPlan plan = plans.get(List.of(iri, version));
        if (plan == null) {
            throw new ActionExecutionException(Code.ACTION_UNAVAILABLE, "The Action version is unavailable");
        }
        requirePermission(plan, principal);
        return plan;
    }

    private static void requirePermission(ActionPlan plan, ActionPrincipal principal) throws ActionExecutionException {
        if (!permitted(plan, principal)) {
            throw new ActionExecutionException(Code.FORBIDDEN, "The caller may not execute this Action");
        }
    }

    private static boolean permitted(ActionPlan plan, ActionPrincipal principal) {
        return principal != null && plan.roles.stream().anyMatch(principal::hasRole);
    }

    public static final class ActionType {
        private final ActionPlan plan;
        private final ActionPlan.Definition definition;

        ActionType(ActionPlan plan) {
            this.plan = plan;
            this.definition = plan.definition;
        }

        public String getActionIri() { return definition.iri; }
        public String getActionVersion() { return definition.version; }
        public String getTargetClass() { return definition.targetClass.stringValue(); }
        public String getTargetMode() { return definition.mode.name(); }

        public Parameter targetKey() { return new Parameter(definition.parameters.get(definition.key)); }

        public Optional<String> creationIriTemplate() { return Optional.ofNullable(plan.iriTemplate); }

        void requirePermission(ActionPrincipal principal) throws ActionExecutionException {
            ActionRegistry.requirePermission(plan, principal);
        }

        public List<Parameter> getInputs() {
            return definition.parameters.values().stream().filter(parameter -> !parameter.derived)
                    .sorted(Comparator.comparing(parameter -> parameter.name)).map(Parameter::new)
                    .collect(Collectors.toUnmodifiableList());
        }
    }

    public static final class Parameter {
        private final ActionPlan.Parameter parameter;

        Parameter(ActionPlan.Parameter parameter) { this.parameter = parameter; }

        public String getName() { return parameter.name; }
        public String getDatatype() { return parameter.type.datatype == null ? null : parameter.type.datatype.stringValue(); }
        public boolean isIri() { return parameter.type == ValueType.RESOURCE; }
        public boolean isRequired() { return parameter.required; }

        public org.eclipse.rdf4j.model.Value parse(String lexical) {
            var value = isIri() ? ValueType.iri(lexical) : ValueType.RDF.createLiteral(lexical, parameter.type.datatype);
            return parameter.type.validate(value, parameter);
        }
    }
}

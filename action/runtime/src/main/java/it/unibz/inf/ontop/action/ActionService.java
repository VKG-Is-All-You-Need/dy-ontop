package it.unibz.inf.ontop.action;

import com.google.common.collect.ImmutableMap;
import it.unibz.inf.ontop.answering.connection.TransactionalQueryExecutor;
import it.unibz.inf.ontop.answering.reformulation.QueryReformulator;
import it.unibz.inf.ontop.evaluator.impl.QueryContextImpl;
import it.unibz.inf.ontop.exception.OBDASpecificationException;
import it.unibz.inf.ontop.exception.OntopQueryEngineException;
import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import it.unibz.inf.ontop.model.term.IRIConstant;
import it.unibz.inf.ontop.model.term.RDFLiteralConstant;
import it.unibz.inf.ontop.query.RDF4JQueryFactory;
import it.unibz.inf.ontop.query.resultset.OntopBindingSet;
import it.unibz.inf.ontop.utils.R2RMLIRISafeEncoder;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.query.impl.MapBindingSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.*;

public final class ActionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActionService.class);
    private final DataSource dataSource;
    private final ActionRegistry registry;
    private final ActionRequestDigest digest;
    private final QueryReformulator reformulator;
    private final TransactionalQueryExecutor queries;
    private final RDF4JQueryFactory queryFactory;

    /** The data source must use the same PostgreSQL primary as the Ontop configuration. */
    public ActionService(DataSource dataSource, OntopStandaloneSQLConfiguration ontology, ActionRegistry registry,
                         byte[] digestKey) throws OBDASpecificationException {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.registry = Objects.requireNonNull(registry);
        this.digest = new ActionRequestDigest(digestKey);
        this.reformulator = ontology.loadQueryReformulator();
        this.queries = ontology.getInjector().getInstance(TransactionalQueryExecutor.class);
        this.queryFactory = ontology.getInjector().getInstance(RDF4JQueryFactory.class);
    }

    public List<ActionRegistry.ActionType> list(ActionPrincipal principal) throws ActionExecutionException {
        verifyPrincipal(principal);
        return registry.list(principal);
    }

    public ActionResult execute(ActionPrincipal principal, String actionIri, String version, String targetIri,
                                String idempotencyKey, Map<String, Value> inputs) throws ActionExecutionException {
        return execute(principal, actionIri, version, targetIri, idempotencyKey, inputs, null);
    }

    /** Executes a reviewed request with an optional row version pinned by its preflight or source event. */
    public ActionResult execute(ActionPrincipal principal, String actionIri, String version, String targetIri,
                                String idempotencyKey, Map<String, Value> inputs, Long expectedVersion)
            throws ActionExecutionException {
        verifyPrincipal(principal);
        verifyText(version, "actionVersion", 64);
        verifyText(idempotencyKey, "idempotencyKey", 128);
        IRI target = target(actionIri, targetIri);
        try {
            ActionPlan plan = registry.get(actionIri, version, principal);
            if (expectedVersion != null && (expectedVersion < 0 || plan.selection == null)) {
                throw new ActionExecutionException(INVALID_INPUT, "Reviewed versions require an existing target");
            }
            Map<String, Value> values = checkedInputs(principal, plan, target, inputs, false);
            byte[] hash = digest.current(plan.definition, targetIri, values, expectedVersion);
            byte[] legacyHash = expectedVersion == null ? digest.legacyApproval(plan.definition, targetIri, values) : null;
            addContext(principal, target, values);
            return ActionTransaction.run(dataSource, connection -> execute(connection, principal, plan, targetIri,
                    idempotencyKey, values, hash, legacyHash, expectedVersion));
        } catch (ActionExecutionException failure) {
            recordAttempt(principal, actionIri, version, targetIri, failure);
            throw failure;
        }
    }

    /** Resolves inputs, permissions and ASK conditions without claiming an execution or performing DML. */
    public Long validate(ActionPrincipal principal, String actionIri, String version, String targetIri,
                         Map<String, Value> inputs) throws ActionExecutionException {
        verifyPrincipal(principal);
        verifyText(version, "actionVersion", 64);
        IRI target = target(actionIri, targetIri);
        ActionPlan plan = registry.get(actionIri, version, principal);
        Map<String, Value> values = checkedInputs(principal, plan, target, inputs, false);
        addContext(principal, target, values);
        return ActionTransaction.run(dataSource, connection -> {
            Long reviewedVersion = resolve(connection, principal, plan, values, null, false);
            prepareArguments(plan, values);
            return reviewedVersion;
        });
    }

    /** Checks the target and preconditions that can be resolved before all required inputs are supplied. */
    void checkSuggestion(ActionPrincipal principal, String actionIri, String version, String targetIri,
                         Map<String, Value> inputs) throws ActionExecutionException {
        verifyPrincipal(principal);
        verifyText(version, "actionVersion", 64);
        IRI target = target(actionIri, targetIri);
        ActionPlan plan = registry.get(actionIri, version, principal);
        Map<String, Value> values = checkedInputs(principal, plan, target, inputs, true);
        addContext(principal, target, values);
        ActionTransaction.run(dataSource, connection -> {
            resolve(connection, principal, plan, values, null, true);
            prepareArguments(plan, values);
            return null;
        });
    }

    private static IRI target(String actionIri, String targetIri) throws ActionExecutionException {
        try {
            ValueType.iri(actionIri);
            return ValueType.iri(targetIri);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ActionExecutionException(INVALID_INPUT, "Action and target must be absolute IRIs");
        }
    }

    private static Map<String, Value> checkedInputs(ActionPrincipal principal, ActionPlan plan, IRI target,
                                                    Map<String, Value> inputs, boolean allowMissing) throws ActionExecutionException {
        Map<String, Value> values = bindInputs(plan.definition, inputs, allowMissing);
        if (plan.iriTemplate != null && (!allowMissing || values.containsKey(plan.definition.key))) {
            String generated = plan.iriTemplate.replace("{tenant}", R2RMLIRISafeEncoder.encode(principal.getTenantId()))
                    .replace("{key}", R2RMLIRISafeEncoder.encode(values.get(plan.definition.key).stringValue()));
            if (!target.stringValue().equals(generated)) {
                throw new ActionExecutionException(INVALID_INPUT, "Target IRI does not match the registered creation rule");
            }
        }
        return values;
    }

    private static void addContext(ActionPrincipal principal, IRI target, Map<String, Value> values) {
        values.put("tenant", ValueType.RDF.createLiteral(principal.getTenantId()));
        values.put("actor", ValueType.RDF.createLiteral(principal.getActorId()));
        values.put("target", target);
    }

    public List<ActionHistoryEntry> history(ActionPrincipal principal, int limit, int offset) throws ActionExecutionException {
        verifyHistory(principal);
        if (limit < 1 || limit > 200 || offset < 0) {
            throw new ActionExecutionException(INVALID_INPUT, "Invalid history page");
        }
        return readHistory(principal, null, limit, offset);
    }

    public ActionHistoryEntry history(ActionPrincipal principal, UUID executionId) throws ActionExecutionException {
        verifyHistory(principal);
        var entries = readHistory(principal, Objects.requireNonNull(executionId), 1, 0);
        if (entries.isEmpty()) {
            throw new ActionExecutionException(EXECUTION_UNAVAILABLE, "The execution is unavailable");
        }
        return entries.get(0);
    }

    private List<ActionHistoryEntry> readHistory(ActionPrincipal principal, UUID id, int limit, int offset)
            throws ActionExecutionException {
        try (Connection connection = dataSource.getConnection()) {
            return ActionExecutionStore.history(connection, principal, id, limit, offset);
        } catch (SQLException e) {
            throw new ActionExecutionException(EXECUTION_FAILED, "Could not read Action history", e);
        }
    }

    private ActionResult execute(Connection connection, ActionPrincipal principal, ActionPlan plan, String targetIri,
                                 String idempotencyKey, Map<String, Value> values, byte[] hash, byte[] legacyHash,
                                 Long expectedVersion)
            throws SQLException, OntopQueryEngineException, ActionExecutionException {
        var definition = plan.definition;
        UUID executionId = UUID.randomUUID();
        if (!ActionExecutionStore.reserve(connection, principal, definition, idempotencyKey, executionId, targetIri, hash)) {
            return ActionExecutionStore.replay(connection, principal, definition.iri, idempotencyKey, hash, legacyHash);
        }
        Long previousVersion = resolve(connection, principal, plan, values, expectedVersion, false);
        var primary = plan.steps.get(0);
        Long rowVersion = primary.initialVersion;
        if (primary.operation == ActionPlan.Operation.UPDATE) {
            try {
                rowVersion = Math.addExact(previousVersion, 1);
            } catch (ArithmeticException e) {
                throw new ActionExecutionException(BINDING_ERROR, "Target version cannot be incremented");
            }
        }
        var affectedRows = executeSteps(connection, plan, prepareArguments(plan, values));
        var result = new ActionResult(executionId, definition.iri, definition.version, targetIri, values.get(definition.key),
                previousVersion, rowVersion, affectedRows);
        ActionExecutionStore.auditSuccess(connection, result);
        return result;
    }

    private Long resolve(Connection connection, ActionPrincipal principal, ActionPlan plan, Map<String, Value> values,
                         Long expectedVersion, boolean allowMissing) throws OntopQueryEngineException, ActionExecutionException {
        var definition = plan.definition;
        var context = reformulator.getQueryContextFactory().create(ImmutableMap.of(
                QueryContextImpl.USER_HTTP_HEADER_LOWERCASE, principal.getActorId(),
                QueryContextImpl.ROLES_HTTP_HEADER_LOWERCASE, principal.getRoles().stream()
                        .filter(role -> role.matches("[A-Za-z_][A-Za-z0-9_.:-]{0,63}"))
                        .sorted().collect(Collectors.joining(","))));
        if (plan.selection != null && (!allowMissing || values.keySet().containsAll(plan.selection.inputs))) {
            var selection = plan.selection;
            var select = queryFactory.createSelectQuery(selection.sparql, selection.query, bindings(selection.inputs, values));
            var rows = queries.executeSelect(connection, reformulator, select, context, 2);
            if (rows.isEmpty()) {
                throw new ActionExecutionException(TARGET_UNAVAILABLE, "The target is unavailable");
            }
            if (rows.size() != 1) {
                throw new ActionExecutionException(BINDING_ERROR, "Target binding must return exactly one row");
            }
            bindDerived(rows.get(0), selection, definition, values);
        }
        Long previousVersion = definition.rowVersion == null || allowMissing && !values.containsKey(definition.rowVersion)
                ? null : version(values.get(definition.rowVersion));
        if (expectedVersion != null && !expectedVersion.equals(previousVersion)) {
            throw new ActionExecutionException(WRITE_CONFLICT, "The reviewed target version has changed");
        }
        for (var guard : definition.guards) {
            if (allowMissing && !values.keySet().containsAll(guard.inputs)) continue;
            var ask = queryFactory.createAskQuery(guard.sparql, guard.query, bindings(guard.inputs, values));
            if (!queries.executeAsk(connection, reformulator, ask, context)) {
                throw new ActionExecutionException(PRECONDITION_FAILED, "Action precondition failed: " + guard.name);
            }
        }
        return previousVersion;
    }

    private static Map<String, Value> bindInputs(ActionPlan.Definition definition, Map<String, Value> inputs,
                                                 boolean allowMissing)
            throws ActionExecutionException {
        if (inputs == null) {
            throw new ActionExecutionException(INVALID_INPUT, "Action inputs must be supplied");
        }
        var result = new LinkedHashMap<String, Value>();
        for (var input : inputs.entrySet()) {
            var parameter = definition.parameters.get(input.getKey());
            if (parameter == null || parameter.derived || input.getValue() == null) {
                throw new ActionExecutionException(INVALID_INPUT, "Unexpected Action input");
            }
            try {
                result.put(parameter.name, parameter.type.validate(input.getValue(), parameter));
            } catch (RuntimeException e) {
                throw new ActionExecutionException(INVALID_INPUT, "Invalid input " + parameter.name);
            }
        }
        if (allowMissing) return result;
        for (var parameter : definition.parameters.values()) {
            if (!parameter.derived && parameter.required && !result.containsKey(parameter.name)) {
                throw new ActionExecutionException(INVALID_INPUT, "Missing input " + parameter.name);
            }
        }
        return result;
    }

    private static void bindDerived(OntopBindingSet row, ActionPlan.Selection selection,
                                    ActionPlan.Definition definition, Map<String, Value> values)
            throws OntopQueryEngineException, ActionExecutionException {
        for (var entry : selection.outputs.entrySet()) {
            var parameter = definition.parameters.get(entry.getKey());
            var term = row.getConstant(entry.getValue());
            if (term == null && !parameter.required) {
                continue;
            }
            try {
                Value value;
                if (term instanceof IRIConstant) {
                    value = ValueType.iri(((IRIConstant) term).getIRI().getIRIString());
                } else if (term instanceof RDFLiteralConstant) {
                    var literal = (RDFLiteralConstant) term;
                    value = ValueType.RDF.createLiteral(literal.getValue(),
                            ValueType.iri(literal.getType().getIRI().getIRIString()));
                } else {
                    throw new IllegalArgumentException("Unbound or unsupported RDF term");
                }
                values.put(parameter.name, parameter.type.validate(value, parameter));
            } catch (RuntimeException e) {
                throw new ActionExecutionException(BINDING_ERROR, "Invalid derived binding " + parameter.name);
            }
        }
    }

    private static long version(Value value) throws ActionExecutionException {
        try {
            long version = ((Literal) value).longValue();
            if (version >= 0) {
                return version;
            }
        } catch (NumberFormatException e) {
            throw new ActionExecutionException(BINDING_ERROR, "Target version must fit in a BIGINT");
        }
        throw new ActionExecutionException(BINDING_ERROR, "Target version must be nonnegative");
    }

    private static MapBindingSet bindings(Iterable<String> names, Map<String, Value> values) {
        var bindings = new MapBindingSet();
        for (String name : names) {
            bindings.addBinding(name, Objects.requireNonNull(values.get(name)));
        }
        return bindings;
    }

    private static List<List<Object>> prepareArguments(ActionPlan plan, Map<String, Value> values)
            throws ActionExecutionException {
        var arguments = new ArrayList<List<Object>>();
        for (var step : plan.steps) {
            var row = new ArrayList<Object>();
            for (var slot : step.slots) {
                Value value = values.get(slot.parameter);
                try {
                    row.add(value == null ? null : ValueType.jdbcValue(value, slot.type));
                } catch (RuntimeException e) {
                    var parameter = plan.definition.parameters.get(slot.parameter);
                    throw new ActionExecutionException(parameter != null && parameter.derived ? BINDING_ERROR : INVALID_INPUT,
                            "Value outside the JDBC range for " + slot.parameter);
                }
            }
            arguments.add(row);
        }
        return arguments;
    }

    private static Map<String, Integer> executeSteps(Connection connection, ActionPlan plan, List<List<Object>> arguments)
            throws ActionExecutionException, SQLException {
        var counts = new LinkedHashMap<String, Integer>();
        for (int index = 0; index < plan.steps.size(); index++) {
            var step = plan.steps.get(index);
            try (var statement = connection.prepareStatement(step.sql)) {
                for (int slot = 0; slot < step.slots.size(); slot++) {
                    ValueType.bind(statement, slot + 1, step.slots.get(slot).type, arguments.get(index).get(slot));
                }
                int changed = statement.executeUpdate();
                if (index == 0 && changed == 0 && step.operation != ActionPlan.Operation.INSERT) {
                    throw new ActionExecutionException(WRITE_CONFLICT, "The target changed before the guarded write");
                }
                if (changed < step.min || changed > step.max) {
                    throw new ActionExecutionException(EXECUTION_FAILED, "Unexpected row count for step " + step.id);
                }
                counts.put(step.id, changed);
            } catch (SQLException e) {
                if (index == 0 && step.operation == ActionPlan.Operation.INSERT && "23505".equals(e.getSQLState())) {
                    throw new ActionExecutionException(WRITE_CONFLICT, "The target already exists", e);
                }
                throw e;
            }
        }
        return counts;
    }

    private void recordAttempt(ActionPrincipal principal, String iri, String version, String target,
                               ActionExecutionException failure) {
        var code = failure.getCode();
        String status = code == OUTCOME_UNKNOWN ? "OUTCOME_UNKNOWN"
                : code == EXECUTION_FAILED || code == BINDING_ERROR ? "FAILED" : "REJECTED";
        try (Connection connection = dataSource.getConnection()) {
            if (!connection.getAutoCommit()) {
                throw new SQLException("Expected an independent audit connection");
            }
            ActionExecutionStore.auditAttempt(connection, principal, iri, version, target, code, status);
        } catch (SQLException | RuntimeException e) {
            LOGGER.warn("Could not record an Action audit attempt with outcome {}", code);
        }
    }

    private static void verifyPrincipal(ActionPrincipal principal) throws ActionExecutionException {
        if (principal == null) {
            throw new ActionExecutionException(FORBIDDEN, "An authenticated principal is required");
        }
        verifyText(principal.getTenantId(), "tenantId", 128);
        verifyText(principal.getActorId(), "actorId", 128);
    }

    private static void verifyHistory(ActionPrincipal principal) throws ActionExecutionException {
        verifyPrincipal(principal);
        if (!principal.hasRole("action_history") && !principal.hasRole("action_auditor")) {
            throw new ActionExecutionException(FORBIDDEN, "Action history requires a history role");
        }
    }

    private static void verifyText(String value, String field, int limit) throws ActionExecutionException {
        if (!ValueType.validText(value, limit) || value.isBlank()) {
            throw new ActionExecutionException(INVALID_INPUT, "Invalid " + field);
        }
    }
}

package it.unibz.inf.ontop.action;

import com.google.common.collect.ImmutableMap;
import it.unibz.inf.ontop.action.function.FunctionEvaluator;
import it.unibz.inf.ontop.action.function.OntologyFunctionSpec;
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
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDF4J;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.impl.MapBindingSet;
import org.eclipse.rdf4j.query.parser.ParsedTupleQuery;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;
import org.eclipse.rdf4j.repository.RepositoryException;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.repository.sail.SailRepositoryConnection;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.eclipse.rdf4j.sail.shacl.ShaclSail;
import org.eclipse.rdf4j.sail.shacl.ShaclSailValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Savepoint;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
    private final String shapesTurtle;

    /** The data source must use the same PostgreSQL primary as the Ontop configuration. */
    public ActionService(DataSource dataSource, OntopStandaloneSQLConfiguration ontology, ActionRegistry registry,
                         byte[] digestKey) throws OBDASpecificationException {
        this(dataSource, ontology, registry, digestKey, "");
    }

    public ActionService(DataSource dataSource, OntopStandaloneSQLConfiguration ontology, ActionRegistry registry,
                         byte[] digestKey, String shapesTurtle) throws OBDASpecificationException {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.registry = Objects.requireNonNull(registry);
        this.digest = new ActionRequestDigest(digestKey);
        this.reformulator = ontology.loadQueryReformulator();
        this.queries = ontology.getInjector().getInstance(TransactionalQueryExecutor.class);
        this.queryFactory = ontology.getInjector().getInstance(RDF4JQueryFactory.class);
        this.shapesTurtle = shapesTurtle == null ? "" : shapesTurtle;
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

    /** Resolves inputs, permissions, Ontology Functions and ASK conditions without claiming an execution or performing DML. */
    public Long validate(ActionPrincipal principal, String actionIri, String version, String targetIri,
                         Map<String, Value> inputs) throws ActionExecutionException {
        verifyPrincipal(principal);
        verifyText(version, "actionVersion", 64);
        IRI target = target(actionIri, targetIri);
        ActionPlan plan = registry.get(actionIri, version, principal);
        Map<String, Value> values = checkedInputs(principal, plan, target, inputs, false);
        addContext(principal, target, values);
        return ActionTransaction.run(dataSource, connection -> {
            Resolution res = resolve(connection, principal, plan, values, null, false, null, new LinkedHashMap<>());
            prepareArguments(plan, values);
            return res.previousVersion;
        });
    }

    /** Reads the current target snapshot (expectedOriginals and rowVersion) without executing DML. */
    public Map<String, Value> captureOriginalSnapshot(ActionPrincipal principal, String actionIri, String version,
                                                      String targetIri, Map<String, Value> inputs)
            throws ActionExecutionException {
        verifyPrincipal(principal);
        verifyText(version, "actionVersion", 64);
        IRI target = target(actionIri, targetIri);
        ActionPlan plan = registry.get(actionIri, version, principal);
        Map<String, Value> values = checkedInputs(principal, plan, target, inputs, false);
        addContext(principal, target, values);
        return ActionTransaction.run(dataSource, connection -> {
            Map<String, Value> snapshot = new LinkedHashMap<>();
            Resolution res = resolve(connection, principal, plan, values, null, false, null, snapshot);
            if (plan.definition.rowVersion != null && values.containsKey(plan.definition.rowVersion)) {
                snapshot.put(plan.definition.rowVersion, values.get(plan.definition.rowVersion));
            }
            for (String param : plan.expectedOriginals.values()) {
                snapshot.put(param, values.get(param));
            }
            if (res.previousVersion != null && !snapshot.containsKey("__syntheticRowVersion")) {
                snapshot.put("__syntheticRowVersion", ValueType.RDF.createLiteral(Long.toString(res.previousVersion),
                        org.eclipse.rdf4j.model.vocabulary.XSD.INTEGER));
            }
            return Collections.unmodifiableMap(snapshot);
        });
    }

    /**
     * Executes full precondition chain + DML steps + optional ShaclSail postcondition check inside a
     * transaction savepoint that is ALWAYS rolled back and NEVER writes to dy_action audit tables.
     */
    public PreflightDryRunResult preflightDryRun(ActionPrincipal principal, String actionIri, String version,
                                                 String targetIri, Map<String, Value> inputs,
                                                 Long expectedVersion,
                                                 Map<String, Value> pinnedOriginals,
                                                 String shapesOverrideTurtle)
            throws ActionExecutionException {
        verifyPrincipal(principal);
        verifyText(version, "actionVersion", 64);
        IRI target = target(actionIri, targetIri);
        ActionPlan plan = registry.get(actionIri, version, principal);
        boolean weak = plan.definition.concurrencyMode == ActionPlan.UpdateConcurrencyMode.KEY_ONLY;
        List<String> sqlPreview = plan.steps.stream().map(s -> s.sql.strip()).collect(Collectors.toUnmodifiableList());
        String effectiveShapes = (shapesOverrideTurtle != null && !shapesOverrideTurtle.isBlank())
                ? shapesOverrideTurtle : this.shapesTurtle;
        Map<String, Value> values = checkedInputs(principal, plan, target, inputs, false);
        addContext(principal, target, values);

        Map<String, String> resolvedOriginals = new LinkedHashMap<>();
        Map<String, String> computedFields = new LinkedHashMap<>();
        Map<String, Integer> affectedRows = new LinkedHashMap<>();
        List<Map<String, String>> guardFailures = new ArrayList<>();
        List<String> shaclViolations = new ArrayList<>();
        Long reviewedVersion = null;
        boolean rolledBack = false;

        try (Connection connection = dataSource.getConnection()) {
            boolean originalAutoCommit = connection.getAutoCommit();
            if (!originalAutoCommit) {
                throw new SQLException("The Action data source must provide clean connections with autocommit enabled");
            }
            connection.setAutoCommit(false);
            Savepoint savepoint = null;
            try {
                try {
                    savepoint = connection.setSavepoint("dy_preflight");
                } catch (SQLFeatureNotSupportedException ignored) {
                    // DuckDB JDBC may omit named savepoints; the enclosing transaction rollback still guarantees zero residue.
                }
                Map<String, Value> computedRaw = new LinkedHashMap<>();
                Resolution res = resolve(connection, principal, plan, values, expectedVersion, false,
                        pinnedOriginals, computedRaw);
                reviewedVersion = res.previousVersion;
                computedRaw.forEach((k, v) -> computedFields.put(k, v == null ? null : v.stringValue()));
                for (Map.Entry<String, String> entry : plan.expectedOriginals.entrySet()) {
                    Value origVal = values.get(entry.getValue());
                    resolvedOriginals.put(entry.getKey(), origVal == null ? null : origVal.stringValue());
                }
                if (pinnedOriginals != null) {
                    for (Map.Entry<String, String> entry : plan.expectedOriginals.entrySet()) {
                        if (pinnedOriginals.containsKey(entry.getValue())) {
                            Value pv = pinnedOriginals.get(entry.getValue());
                            values.put(entry.getValue(), pv);
                            resolvedOriginals.put(entry.getKey(), pv == null ? null : pv.stringValue());
                        }
                    }
                }
                var args = prepareArguments(plan, values);
                affectedRows.putAll(executeSteps(connection, plan, args));

                if (effectiveShapes != null && !effectiveShapes.isBlank()
                        && plan.steps.get(0).operation != ActionPlan.Operation.DELETE) {
                    List<String> violations;
                    try {
                        violations = validatePostStateShacl(connection, principal, plan, target, effectiveShapes);
                    } catch (Exception shaclError) {
                        return new PreflightDryRunResult("INVALID", false, SHACL_POSTCONDITION_FAILED.name(),
                                "Could not evaluate post-state SHACL shapes: "
                                        + (shaclError.getMessage() == null ? shaclError.getClass().getSimpleName() : shaclError.getMessage()),
                                plan.definition.concurrencyMode, weak, reviewedVersion,
                                sqlPreview, resolvedOriginals, computedFields, affectedRows,
                                List.of(), guardFailures, List.of(), true);
                    }
                    if (!violations.isEmpty()) {
                        shaclViolations.addAll(violations);
                        return new PreflightDryRunResult("INVALID", false, SHACL_POSTCONDITION_FAILED.name(),
                                violations.get(0), plan.definition.concurrencyMode, weak, reviewedVersion,
                                sqlPreview, resolvedOriginals, computedFields, affectedRows,
                                List.of(), guardFailures, shaclViolations, true);
                    }
                }

                return new PreflightDryRunResult("VALID", true, "",
                        weak ? "Preflight passed with weak KEY_ONLY concurrency warning."
                                : "Preflight dry-run passed and rolled back cleanly.",
                        plan.definition.concurrencyMode, weak, reviewedVersion,
                        sqlPreview, resolvedOriginals, computedFields, affectedRows,
                        List.of(), guardFailures, shaclViolations, true);
            } catch (ActionExecutionException failure) {
                if (failure.getCode() == PRECONDITION_FAILED) {
                    Map<String, String> gf = new LinkedHashMap<>();
                    gf.put("code", failure.getViolationCode().isEmpty() ? "SPARQL_GUARD" : failure.getViolationCode());
                    gf.put("message", failure.getMessage());
                    guardFailures.add(gf);
                }
                return new PreflightDryRunResult("INVALID", false, failure.getCode().name(),
                        failure.getMessage(), plan.definition.concurrencyMode, weak, reviewedVersion,
                        sqlPreview, resolvedOriginals, computedFields, affectedRows,
                        failure.getConflictColumns(), guardFailures, shaclViolations, true);
            } finally {
                try {
                    if (savepoint != null) {
                        try {
                            connection.rollback(savepoint);
                        } catch (SQLException ignored) {
                            // Fall through to full transaction rollback below.
                        }
                    }
                    connection.rollback();
                    rolledBack = true;
                } catch (SQLException rollbackError) {
                    LOGGER.warn("Could not roll back preflight dry-run transaction", rollbackError);
                }
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException ignored) {
                    // Connection discarded by pool on close.
                }
            }
        } catch (SQLException | OntopQueryEngineException | RuntimeException e) {
            return new PreflightDryRunResult("INVALID", false, EXECUTION_FAILED.name(),
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                    plan.definition.concurrencyMode, weak, reviewedVersion,
                    sqlPreview, resolvedOriginals, computedFields, affectedRows,
                    List.of(), guardFailures, shaclViolations, rolledBack);
        }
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
            resolve(connection, principal, plan, values, null, true, null, new LinkedHashMap<>());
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
        Resolution res = resolve(connection, principal, plan, values, expectedVersion, false, null, new LinkedHashMap<>());
        Long previousVersion = res.previousVersion;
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

    private static final class Resolution {
        final Long previousVersion;

        Resolution(Long previousVersion) {
            this.previousVersion = previousVersion;
        }
    }

    private Resolution resolve(Connection connection, ActionPrincipal principal, ActionPlan plan,
                               Map<String, Value> values, Long expectedVersion, boolean allowMissing,
                               Map<String, Value> pinnedOriginals, Map<String, Value> computedOut)
            throws OntopQueryEngineException, ActionExecutionException {
        var definition = plan.definition;
        var context = queryContext(principal);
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

        Long previousVersion;
        if (definition.rowVersion == null) {
            // Synthetic monotonic version keeps dy_action.success_audit CHECK (row_version = previous_version + 1) intact.
            previousVersion = definition.mode == ActionPlan.Mode.EXISTING ? 0L : null;
        } else {
            previousVersion = allowMissing && !values.containsKey(definition.rowVersion)
                    ? null : version(values.get(definition.rowVersion));
        }

        if (expectedVersion != null && !expectedVersion.equals(previousVersion)) {
            throw new ActionExecutionException(WRITE_CONFLICT, "The reviewed target version has changed",
                    definition.rowVersion == null ? List.of() : List.of(definition.rowVersion));
        }

        // Fixed precondition order: (1) DERIVED_PROPERTY functions, (2) PRECONDITION_GUARD functions, (3) SPARQL ASK guards.
        var derivedSpecs = registry.getFunctions().derivedForClass(definition.targetClass.stringValue());
        if (!derivedSpecs.isEmpty() || !definition.functionGuards.isEmpty()) {
            Map<String, Value> rdfProps = fetchFunctionProperties(connection, context, definition, values, derivedSpecs, allowMissing);
            Map<String, Value> derivedByProp = new LinkedHashMap<>();
            for (OntologyFunctionSpec fn : derivedSpecs) {
                if (allowMissing && !hasRequiredActionParams(fn, values)) continue;
                Map<String, Value> fnBindings = bindFunctionInputs(fn, rdfProps, derivedByProp, values);
                Value computed = FunctionEvaluator.evaluateDerived(fn, fnBindings);
                if (computed != null) {
                    derivedByProp.put(fn.getOutputPropertyIri(), computed);
                }
                computedOut.put(fn.getId(), computed);
            }
            for (String guardId : definition.functionGuards) {
                OntologyFunctionSpec guardFn = registry.getFunctions().get(guardId).orElseThrow(() ->
                        new ActionExecutionException(ACTION_UNAVAILABLE, "Missing functionGuard " + guardId));
                if (allowMissing && !hasRequiredActionParams(guardFn, values)) continue;
                Map<String, Value> fnBindings = bindFunctionInputs(guardFn, rdfProps, derivedByProp, values);
                FunctionEvaluator.GuardOutcome outcome = FunctionEvaluator.evaluateGuard(guardFn, fnBindings);
                if (!outcome.isPassed()) {
                    throw new ActionExecutionException(PRECONDITION_FAILED,
                            "[" + outcome.getViolationCode() + "] " + outcome.getMessage(),
                            outcome.getViolationCode());
                }
            }
        }

        for (var guard : definition.guards) {
            if (allowMissing && !values.keySet().containsAll(guard.inputs)) continue;
            var ask = queryFactory.createAskQuery(guard.sparql, guard.query, bindings(guard.inputs, values));
            if (!queries.executeAsk(connection, reformulator, ask, context)) {
                throw new ActionExecutionException(PRECONDITION_FAILED, "Action precondition failed: " + guard.name);
            }
        }
        return new Resolution(previousVersion);
    }

    private boolean hasRequiredActionParams(OntologyFunctionSpec fn, Map<String, Value> values) {
        for (OntologyFunctionSpec.InputBinding b : fn.getInputs().values()) {
            if (b.getSourceKind() == OntologyFunctionSpec.InputSourceKind.ACTION_PARAM
                    && !values.containsKey(b.getSourceRef())) {
                return false;
            }
        }
        return true;
    }

    private Map<String, Value> bindFunctionInputs(OntologyFunctionSpec fn,
                                                  Map<String, Value> rdfProps,
                                                  Map<String, Value> derivedByProp,
                                                  Map<String, Value> actionValues) {
        Map<String, Value> out = new LinkedHashMap<>();
        for (OntologyFunctionSpec.InputBinding binding : fn.getInputs().values()) {
            if (binding.getSourceKind() == OntologyFunctionSpec.InputSourceKind.ACTION_PARAM) {
                out.put(binding.getVarName(), actionValues.get(binding.getSourceRef()));
            } else {
                String propIri = binding.getSourceRef();
                out.put(binding.getVarName(), derivedByProp.containsKey(propIri)
                        ? derivedByProp.get(propIri) : rdfProps.get(propIri));
            }
        }
        return out;
    }

    private Map<String, Value> fetchFunctionProperties(Connection connection,
                                                       it.unibz.inf.ontop.evaluator.QueryContext context,
                                                       ActionPlan.Definition definition,
                                                       Map<String, Value> values,
                                                       List<OntologyFunctionSpec> derivedSpecs,
                                                       boolean allowMissing)
            throws OntopQueryEngineException {
        Map<String, Value> props = new LinkedHashMap<>();
        if (definition.mode != ActionPlan.Mode.EXISTING) {
            return props;
        }
        Set<String> propIris = new LinkedHashSet<>();
        for (OntologyFunctionSpec fn : derivedSpecs) {
            for (OntologyFunctionSpec.InputBinding b : fn.getInputs().values()) {
                if (b.getSourceKind() == OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                    propIris.add(b.getSourceRef());
                }
            }
        }
        for (String guardId : definition.functionGuards) {
            registry.getFunctions().get(guardId).ifPresent(fn -> {
                for (OntologyFunctionSpec.InputBinding b : fn.getInputs().values()) {
                    if (b.getSourceKind() == OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                        propIris.add(b.getSourceRef());
                    }
                }
            });
        }
        if (propIris.isEmpty() || !values.containsKey("target") || !values.containsKey("tenant")) {
            return props;
        }
        List<String> iris = new ArrayList<>(propIris);
        StringBuilder selectVars = new StringBuilder();
        StringBuilder optionals = new StringBuilder();
        for (int i = 0; i < iris.size(); i++) {
            String v = "p" + i;
            if (i > 0) selectVars.append(' ');
            selectVars.append('?').append(v);
            optionals.append(" OPTIONAL { ?target <").append(iris.get(i)).append("> ?").append(v).append(" . }");
        }
        String sparql = "SELECT " + selectVars + " WHERE { ?target a <" + definition.targetClass.stringValue()
                + "> ; <" + definition.tenantPredicate.stringValue() + "> ?tenant ." + optionals + " }";
        ParsedTupleQuery parsed = QueryParserUtil.parseTupleQuery(QueryLanguage.SPARQL, sparql, null);
        var select = queryFactory.createSelectQuery(sparql, parsed, bindings(List.of("target", "tenant"), values));
        var rows = queries.executeSelect(connection, reformulator, select, context, 2);
        if (!rows.isEmpty()) {
            OntopBindingSet row = rows.get(0);
            for (int i = 0; i < iris.size(); i++) {
                var term = row.getConstant("p" + i);
                if (term instanceof IRIConstant) {
                    props.put(iris.get(i), ValueType.iri(((IRIConstant) term).getIRI().getIRIString()));
                } else if (term instanceof RDFLiteralConstant) {
                    var lit = (RDFLiteralConstant) term;
                    props.put(iris.get(i), ValueType.RDF.createLiteral(
                            lit.getValue(), ValueType.iri(lit.getType().getIRI().getIRIString())));
                }
            }
        }
        return props;
    }

    private List<String> validatePostStateShacl(Connection connection, ActionPrincipal principal,
                                                ActionPlan plan, IRI target, String shapesTurtle)
            throws Exception {
        Model shapesModel = Rio.parse(new StringReader(shapesTurtle), "https://example.org/dy-ontop/base/", RDFFormat.TURTLE);
        Set<IRI> pathPreds = new LinkedHashSet<>();
        for (Statement st : shapesModel.filter(null, SHACL.PATH, null)) {
            if (st.getObject() instanceof IRI) {
                pathPreds.add((IRI) st.getObject());
            }
        }
        Model targetGraph = new LinkedHashModel();
        targetGraph.add(target, RDF.TYPE, plan.definition.targetClass);
        if (!pathPreds.isEmpty()) {
            List<IRI> preds = new ArrayList<>(pathPreds);
            StringBuilder vars = new StringBuilder();
            StringBuilder opts = new StringBuilder();
            for (int i = 0; i < preds.size(); i++) {
                if (i > 0) vars.append(' ');
                vars.append("?s").append(i);
                opts.append(" OPTIONAL { ?target <").append(preds.get(i).stringValue()).append("> ?s").append(i).append(" . }");
            }
            String sparql = "SELECT " + vars + " WHERE { ?target a <" + plan.definition.targetClass.stringValue()
                    + "> ." + opts + " }";
            ParsedTupleQuery parsed = QueryParserUtil.parseTupleQuery(QueryLanguage.SPARQL, sparql, null);
            MapBindingSet bs = new MapBindingSet();
            bs.addBinding("target", target);
            var rows = queries.executeSelect(connection, reformulator,
                    queryFactory.createSelectQuery(sparql, parsed, bs), queryContext(principal), 2);
            if (!rows.isEmpty()) {
                OntopBindingSet row = rows.get(0);
                for (int i = 0; i < preds.size(); i++) {
                    var term = row.getConstant("s" + i);
                    if (term instanceof IRIConstant) {
                        targetGraph.add(target, preds.get(i), ValueType.iri(((IRIConstant) term).getIRI().getIRIString()));
                    } else if (term instanceof RDFLiteralConstant) {
                        var lit = (RDFLiteralConstant) term;
                        targetGraph.add(target, preds.get(i), ValueType.RDF.createLiteral(
                                lit.getValue(), ValueType.iri(lit.getType().getIRI().getIRIString())));
                    }
                }
            }
        }
        ShaclSail sail = new ShaclSail(new MemoryStore());
        SailRepository repo = new SailRepository(sail);
        repo.init();
        try (SailRepositoryConnection shaclConn = repo.getConnection()) {
            shaclConn.begin();
            shaclConn.add(shapesModel, RDF4J.SHACL_SHAPE_GRAPH);
            shaclConn.commit();
            shaclConn.begin();
            shaclConn.add(targetGraph);
            try {
                shaclConn.commit();
                return List.of();
            } catch (RepositoryException ex) {
                if (ex.getCause() instanceof ShaclSailValidationException) {
                    Model report = ((ShaclSailValidationException) ex.getCause()).validationReportAsModel();
                    List<String> msgs = new ArrayList<>();
                    for (Statement st : report.filter(null, RDF.TYPE, SHACL.VALIDATION_RESULT)) {
                        Resource vr = st.getSubject();
                        String msg = firstObject(report, vr, SHACL.RESULT_MESSAGE);
                        String path = firstObject(report, vr, SHACL.RESULT_PATH);
                        String val = firstObject(report, vr, SHACL.VALUE);
                        msgs.add((msg.isEmpty() ? "SHACL postcondition violated" : msg)
                                + (path.isEmpty() ? "" : " [" + path + "]")
                                + (val.isEmpty() ? "" : " value=" + val));
                    }
                    shaclConn.rollback();
                    return msgs.isEmpty() ? List.of("SHACL postcondition violated") : msgs;
                }
                throw ex;
            }
        } finally {
            repo.shutDown();
        }
    }

    private static String firstObject(Model m, Resource s, IRI p) {
        for (Statement st : m.filter(s, p, null)) {
            return st.getObject().stringValue();
        }
        return "";
    }

    private it.unibz.inf.ontop.evaluator.QueryContext queryContext(ActionPrincipal principal) {
        return reformulator.getQueryContextFactory().create(ImmutableMap.of(
                QueryContextImpl.USER_HTTP_HEADER_LOWERCASE, principal.getActorId(),
                QueryContextImpl.ROLES_HTTP_HEADER_LOWERCASE, principal.getRoles().stream()
                        .filter(role -> role.matches("[A-Za-z_][A-Za-z0-9_.:-]{0,63}"))
                        .sorted().collect(Collectors.joining(","))));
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

    private Map<String, Integer> executeSteps(Connection connection, ActionPlan plan, List<List<Object>> arguments)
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
                    throw diagnoseZeroRowConflict(connection, plan, step, arguments.get(0));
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

    private ActionExecutionException diagnoseZeroRowConflict(Connection connection, ActionPlan plan,
                                                             ActionPlan.Step step, List<Object> step0Args) {
        SqlActionTemplate.Relation rel = registry.relation(step.table);
        if (rel == null) {
            return new ActionExecutionException(WRITE_CONFLICT, "The target changed before the guarded write");
        }
        Integer tenantIdx = step.conditionSlotIndexes.get(rel.tenant);
        Integer keyIdx = step.conditionSlotIndexes.get(rel.key);
        if (tenantIdx == null || keyIdx == null) {
            return new ActionExecutionException(WRITE_CONFLICT, "The target changed before the guarded write");
        }
        String probeSql = "SELECT * FROM " + step.table + " WHERE " + rel.tenant + " = ? AND " + rel.key + " = ?";
        try (PreparedStatement ps = connection.prepareStatement(probeSql)) {
            ValueType.bind(ps, 1, step.slots.get(tenantIdx).type, step0Args.get(tenantIdx));
            ValueType.bind(ps, 2, step.slots.get(keyIdx).type, step0Args.get(keyIdx));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new ActionExecutionException(TARGET_UNAVAILABLE, "Target row was concurrently deleted");
                }
                List<String> conflicted = new ArrayList<>();
                for (Map.Entry<String, Integer> entry : step.conditionSlotIndexes.entrySet()) {
                    String col = entry.getKey();
                    if (col.equals(rel.tenant) || col.equals(rel.key)) {
                        continue;
                    }
                    Object expected = step0Args.get(entry.getValue());
                    Object actual = rs.getObject(col);
                    if (!jdbcValuesEqual(expected, actual)) {
                        conflicted.add(col);
                    }
                }
                String detail = conflicted.isEmpty()
                        ? "The target changed before the guarded write"
                        : "The target changed before the guarded write (conflicting columns: "
                                + String.join(", ", conflicted) + ")";
                return new ActionExecutionException(WRITE_CONFLICT, detail, conflicted);
            }
        } catch (SQLException e) {
            LOGGER.warn("Could not diagnose zero-row conflict on {}", step.table, e);
            return new ActionExecutionException(WRITE_CONFLICT, "The target changed before the guarded write");
        }
    }

    private static boolean jdbcValuesEqual(Object expected, Object actual) {
        if (expected == null || actual == null) {
            return expected == actual;
        }
        if (expected instanceof Number && actual instanceof Number) {
            return new BigDecimal(expected.toString()).compareTo(new BigDecimal(actual.toString())) == 0;
        }
        if (expected instanceof OffsetDateTime && actual instanceof OffsetDateTime) {
            return ((OffsetDateTime) expected).toInstant().equals(((OffsetDateTime) actual).toInstant());
        }
        if (expected instanceof OffsetDateTime && actual instanceof java.sql.Timestamp) {
            return ((OffsetDateTime) expected).toInstant().equals(((java.sql.Timestamp) actual).toInstant());
        }
        if (expected instanceof LocalDate && actual instanceof java.sql.Date) {
            return expected.equals(((java.sql.Date) actual).toLocalDate());
        }
        if (expected instanceof Instant && actual instanceof java.sql.Timestamp) {
            return expected.equals(((java.sql.Timestamp) actual).toInstant());
        }
        return Objects.equals(expected.toString(), actual.toString());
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

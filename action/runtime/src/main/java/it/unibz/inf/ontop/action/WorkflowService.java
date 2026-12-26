package it.unibz.inf.ontop.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.*;

/** Configured Action aliases, reviewed Agent plans and durable effects on committed object additions. */
public final class WorkflowService implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorkflowService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_ATTEMPTS = 3;
    private final WorkflowConfiguration configuration;
    private final ActionService actions;
    private final WorkflowStore store;
    private final Map<List<String>, ActionPrincipal> principals;
    private final List<WorkflowConfiguration.Automation> enabled;
    private ScheduledExecutorService worker;

    public WorkflowService(DataSource source, ActionService actions, WorkflowConfiguration configuration,
                           Collection<ActionPrincipal> trustedPrincipals) {
        this.configuration = configuration;
        this.actions = actions;
        this.store = new WorkflowStore(source);
        this.enabled = configuration.automations.values().stream().filter(rule -> rule.enabled).collect(Collectors.toList());
        var byActor = new HashMap<List<String>, ActionPrincipal>();
        for (var principal : trustedPrincipals) {
            var key = List.of(principal.getTenantId(), principal.getActorId());
            var existing = byActor.putIfAbsent(key, principal);
            if (existing != null && !existing.getRoles().equals(principal.getRoles())) {
                throw new IllegalArgumentException("All credentials for a workflow actor must have the same roles");
            }
        }
        this.principals = Map.copyOf(byActor);
    }

    public void checkSchema() throws SQLException {
        store.checkSchema();
    }

    public void start(int intervalMillis) throws SQLException {
        if (intervalMillis < 1 || worker != null) throw new IllegalArgumentException("Invalid automation worker start");
        if (enabled.isEmpty()) return;
        for (var rule : enabled) store.activate(rule);
        worker = Executors.newSingleThreadScheduledExecutor(task -> new Thread(task, "dy-ontop-automations"));
        worker.scheduleWithFixedDelay(this::poll, 0, intervalMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        if (worker == null) return;
        worker.shutdownNow();
        try {
            worker.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Validation mode returns null and makes no writes. */
    public ActionResult apply(ActionPrincipal principal, String ontology, String apiName, JsonNode parameters,
                              boolean validateOnly, String key) throws ActionExecutionException {
        if (validateOnly) {
            review(principal, ontology, apiName, parameters);
            return null;
        }
        return apply(principal, ontology, apiName, parameters, key, null, null);
    }

    public Review review(ActionPrincipal principal, String ontology, String apiName, JsonNode parameters)
            throws ActionExecutionException {
        return review(principal, resolve(principal, ontology, apiName, parameters));
    }

    public PreflightDryRunResult preflightDryRun(ActionPrincipal principal, String ontology, String apiName,
                                                 JsonNode parameters) throws ActionExecutionException {
        var request = resolve(principal, ontology, apiName, parameters);
        var type = request.alias.type;
        return actions.preflightDryRun(principal, type.getActionIri(), type.getActionVersion(),
                request.target, request.inputs, null, null, null);
    }

    private Review review(ActionPrincipal principal, ApplyRequest request) throws ActionExecutionException {
        var type = request.alias.type;
        Long version = actions.validate(principal, type.getActionIri(), type.getActionVersion(), request.target, request.inputs);
        return new Review(request.alias.reviewRevision(principal, request.target, request.inputs), version);
    }

    public ActionResult apply(ActionPrincipal principal, String ontology, String apiName, JsonNode parameters,
                              String key, String reviewedRevision, Long reviewedVersion) throws ActionExecutionException {
        var request = resolve(principal, ontology, apiName, parameters);
        // Preview 2 used an alias fingerprint. Keep its reviewed requests replayable through upgrades.
        if (reviewedRevision != null && !reviewedRevision.equals(request.alias.legacyRevision)
                && !reviewedRevision.equals(request.alias.reviewRevision(principal, request.target, request.inputs))) {
            throw new ActionExecutionException(WRITE_CONFLICT, "The Action, target or inputs changed after review");
        }
        if (reviewedRevision != null && !request.alias.creates() && reviewedVersion == null) {
            throw new ActionExecutionException(INVALID_INPUT, "An existing target requires the reviewed row version");
        }
        var type = request.alias.type;
        return actions.execute(principal, type.getActionIri(), type.getActionVersion(), request.target, key,
                request.inputs, reviewedVersion);
    }

    private ApplyRequest resolve(ActionPrincipal principal, String ontology, String apiName, JsonNode parameters)
            throws ActionExecutionException {
        var alias = configuration.actions.get(apiName);
        if (!configuration.ontology.equals(ontology) || alias == null) {
            throw new ActionExecutionException(ACTION_UNAVAILABLE, "The ontology or Action type is unavailable");
        }
        alias.type.requirePermission(principal);
        try {
            if (parameters == null || !parameters.isObject()) throw new IllegalArgumentException("Expected Action parameters");
            Value primaryKey = alias.key(parameters.get(alias.targetParameter));
            Map<String, Value> inputs = alias.inputs(parameters, true);
            alias.requireInputs(inputs);
            return new ApplyRequest(alias, alias.target(principal, primaryKey), inputs);
        } catch (IllegalArgumentException e) {
            throw new ActionExecutionException(INVALID_INPUT, e.getMessage());
        }
    }

    public static final class Review {
        private final String actionRevision;
        private final Long rowVersion;

        private Review(String actionRevision, Long rowVersion) {
            this.actionRevision = actionRevision;
            this.rowVersion = rowVersion;
        }

        public String getActionRevision() { return actionRevision; }
        public Long getRowVersion() { return rowVersion; }
    }

    private static final class ApplyRequest {
        private final WorkflowConfiguration.Alias alias;
        private final String target;
        private final Map<String, Value> inputs;

        private ApplyRequest(WorkflowConfiguration.Alias alias, String target, Map<String, Value> inputs) {
            this.alias = alias;
            this.target = target;
            this.inputs = inputs;
        }
    }

    public ObjectNode edits(String apiName, ActionResult result) {
        var alias = configuration.actions.get(apiName);
        boolean added = result.getPreviousVersion() == null;
        boolean deleted = result.getRowVersion() == null;
        var edits = JSON.createObjectNode().put("type", "edits").put("addedObjectCount", added ? 1 : 0)
                .put("deletedObjectsCount", deleted ? 1 : 0).put("modifiedObjectsCount", !added && !deleted ? 1 : 0)
                .put("addedLinksCount", 0).put("deletedLinksCount", 0);
        edits.putArray("edits").addObject().put("type", added ? "addObject" : deleted ? "deleteObject" : "modifyObject")
                .put("objectType", alias.objectType).set("primaryKey", alias.primaryKey(result.getTargetKey()));
        return edits;
    }

    public ObjectNode catalog(ActionPrincipal principal) throws ActionExecutionException {
        Set<List<String>> permitted = permitted(principal);
        ObjectNode root = JSON.createObjectNode().put("ontology", configuration.ontology);
        var publicActions = root.putArray("actionTypes");
        configuration.actions.values().stream().filter(alias -> permitted.contains(actionKey(alias)))
                .sorted(java.util.Comparator.comparing(alias -> alias.name)).forEach(alias -> publicActions.add(describe(alias)));
        var publicAgents = root.putArray("agents");
        configuration.agents.entrySet().stream().filter(entry -> entry.getValue().roles.stream().anyMatch(principal::hasRole)
                && permitted.contains(actionKey(entry.getValue().action))).sorted(Map.Entry.comparingByKey())
                .forEach(entry -> publicAgents.addObject().put("apiName", entry.getKey()).put("actionType", entry.getValue().action.name));
        var publicRules = root.putArray("automations");
        configuration.automations.values().stream().filter(rule -> permitted.contains(actionKey(rule.source))
                || principal.hasRole("action_auditor")).sorted(java.util.Comparator.comparing(rule -> rule.name))
                .forEach(rule -> publicRules.addObject().put("apiName", rule.name).put("enabled", rule.enabled)
                        .put("triggerActionType", rule.source.name).put("effectActionType", rule.action.name)
                        .put("minimumPrimaryKey", rule.minimumPrimaryKey));
        return root;
    }

    /** Matches a graph IRI in the caller's tenant and reviews published Actions using their configured defaults. */
    public ObjectNode suggest(ActionPrincipal principal, String target) throws ActionExecutionException {
        try {
            ValueType.iri(target);
        } catch (IllegalArgumentException e) {
            throw new ActionExecutionException(INVALID_INPUT, "Supply an absolute target IRI");
        }
        Set<List<String>> permitted = permitted(principal);
        var result = JSON.createObjectNode().put("ontology", configuration.ontology).put("targetIri", target);
        var suggestions = result.putArray("suggestions");
        var aliases = configuration.actions.values().stream()
                .filter(alias -> !alias.creates() && permitted.contains(actionKey(alias)))
                .sorted(java.util.Comparator.comparing(alias -> alias.name)).collect(Collectors.toList());
        for (var alias : aliases) {
            var key = alias.keyForTarget(principal, target);
            if (key.isEmpty()) continue;
            var suggestion = suggestion(principal, new ApplyRequest(alias, target, alias.defaults), key.get());
            if (suggestion != null) suggestions.add(suggestion);
        }
        return result;
    }

    private ObjectNode suggestion(ActionPrincipal principal, ApplyRequest request, Value key) throws ActionExecutionException {
        var alias = request.alias;
        var item = JSON.createObjectNode();
        item.set("actionType", describe(alias));
        var parameters = item.putObject("parameters");
        parameter(parameters, alias.targetParameter, key);
        new TreeMap<>(request.inputs).forEach((name, value) -> parameter(parameters, name, value));
        var missing = alias.missingInputs(request.inputs);
        try {
            if (!missing.isEmpty()) {
                actions.checkSuggestion(principal, alias.type.getActionIri(), alias.type.getActionVersion(),
                        request.target, request.inputs);
                var required = item.put("status", "INPUT_REQUIRED").putArray("missingInputs");
                missing.forEach(required::add);
                return item;
            }
            var reviewed = review(principal, request);
            return item.put("status", "READY").put("actionRevision", reviewed.getActionRevision())
                    .put("reviewedVersion", reviewed.getRowVersion().toString());
        } catch (ActionExecutionException e) {
            if (e.getCode() == TARGET_UNAVAILABLE) return null;
            if (e.getCode() == PRECONDITION_FAILED) {
                return item.put("status", "BLOCKED").put("message", e.getMessage());
            }
            throw e;
        }
    }

    private static void parameter(ObjectNode parameters, String name, Value value) {
        if (value instanceof Literal && ((Literal) value).getDatatype().equals(XSD.BOOLEAN)) {
            parameters.put(name, ((Literal) value).booleanValue());
        } else {
            parameters.put(name, value.stringValue());
        }
    }

    private Set<List<String>> permitted(ActionPrincipal principal) throws ActionExecutionException {
        return actions.list(principal).stream().map(action -> List.of(action.getActionIri(), action.getActionVersion()))
                .collect(Collectors.toSet());
    }

    private static ObjectNode describe(WorkflowConfiguration.Alias alias) {
        var action = JSON.createObjectNode().put("apiName", alias.name).put("objectType", alias.objectType)
                .put("targetClassIri", alias.type.getTargetClass()).put("targetIriTemplate", alias.template)
                .put("targetParameter", alias.targetParameter).put("targetMode", alias.type.getTargetMode())
                .put("actionVersion", alias.type.getActionVersion())
                .put("concurrencyMode", alias.type.getConcurrencyMode().name())
                .put("weakConcurrency", alias.type.isWeakConcurrency());
        var parameters = action.putArray("parameters");
        parameters.addObject().put("name", alias.targetParameter).put("datatype", alias.type.targetKey().getDatatype())
                .put("required", true);
        alias.type.getInputs().stream().filter(input -> !input.getName().equals(alias.targetParameter)).forEach(input ->
                parameters.addObject().put("name", input.getName()).put("datatype", input.getDatatype())
                        .put("required", input.isRequired()));
        return action;
    }

    private static List<String> actionKey(WorkflowConfiguration.Alias alias) {
        return List.of(alias.type.getActionIri(), alias.type.getActionVersion());
    }

    public ObjectNode prepare(ActionPrincipal principal, String agentName, JsonNode parameters) throws ActionExecutionException {
        var agent = agent(principal, agentName);
        Value key;
        try {
            if (parameters == null || !parameters.isObject() || parameters.size() != 1)
                throw new IllegalArgumentException("Expected one target parameter");
            key = agent.action.key(parameters.get(agent.action.targetParameter));
        } catch (IllegalArgumentException e) {
            throw new ActionExecutionException(INVALID_INPUT, e.getMessage());
        }
        String target = agent.action.target(principal, key);
        long version = actions.validate(principal, agent.action.type.getActionIri(), agent.action.type.getActionVersion(), target, agent.inputs);
        UUID planId = UUID.randomUUID();
        try {
            store.savePlan(principal, agentName, agent.revision, planId, key.stringValue(), version);
        } catch (SQLException e) {
            throw new ActionExecutionException(EXECUTION_FAILED, "Could not store the reviewed plan", e);
        }
        return JSON.createObjectNode().put("planId", planId.toString()).put("actionType", agent.action.name)
                .put("targetIri", target).put("reviewedVersion", version).put("status", "AWAITING_CONFIRMATION");
    }

    public ActionResult confirm(ActionPrincipal principal, String agentName, UUID planId) throws ActionExecutionException {
        var agent = agent(principal, agentName);
        WorkflowStore.ReviewedTarget reviewed;
        try {
            reviewed = store.loadPlan(principal, agentName, agent.revision, planId)
                    .orElseThrow(() -> new ActionExecutionException(EXECUTION_UNAVAILABLE, "The reviewed plan is unavailable"));
        } catch (SQLException e) {
            throw new ActionExecutionException(EXECUTION_FAILED, "Could not read the reviewed plan", e);
        }
        return execute(principal, agent.action, reviewed.key, agent.inputs, "agent-" + planId, reviewed.version);
    }

    private WorkflowConfiguration.Agent agent(ActionPrincipal principal, String name) throws ActionExecutionException {
        var agent = configuration.agents.get(name);
        if (agent == null) throw new ActionExecutionException(ACTION_UNAVAILABLE, "The agent is unavailable");
        if (agent.roles.stream().noneMatch(principal::hasRole)) {
            throw new ActionExecutionException(FORBIDDEN, "The caller may not use this agent");
        }
        agent.action.type.requirePermission(principal);
        return agent;
    }

    public ArrayNode automationHistory(ActionPrincipal principal, int limit) throws ActionExecutionException {
        if (!principal.hasRole("action_history") && !principal.hasRole("action_auditor")) {
            throw new ActionExecutionException(FORBIDDEN, "Automation history requires a history role");
        }
        if (limit < 1 || limit > 200) throw new ActionExecutionException(INVALID_INPUT, "Invalid automation history limit");
        try {
            return store.history(principal, limit);
        } catch (SQLException e) {
            throw new ActionExecutionException(EXECUTION_FAILED, "Could not read automation history", e);
        }
    }

    private void poll() {
        for (var rule : enabled) {
            try {
                store.enqueue(rule);
                for (int count = 0; count < 16 && !Thread.currentThread().isInterrupted(); count++) {
                    var claim = store.claim(rule);
                    if (claim.isEmpty()) break;
                    deliver(rule, claim.get());
                }
            } catch (SQLException e) {
                LOGGER.warn("Could not poll automation {} with SQL state {}", rule.name, e.getSQLState());
            } catch (RuntimeException e) {
                LOGGER.warn("Could not poll automation {}", rule.name);
            }
        }
    }

    private void deliver(WorkflowConfiguration.Automation rule, WorkflowStore.Claim claim) throws SQLException {
        var principal = principals.get(List.of(claim.tenant, claim.actor));
        if (principal == null) {
            store.finish(rule, claim, "FAILED", null, FORBIDDEN.name());
            return;
        }
        String identity = rule.name + "/" + rule.revision + "/" + claim.sourceId;
        String key = "automate-" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        ActionResult result;
        try {
            result = execute(principal, rule.action, claim.key, rule.inputs, key, claim.version);
        } catch (ActionExecutionException e) {
            boolean retryable = e.getCode() == OUTCOME_UNKNOWN || e.getCode() == EXECUTION_FAILED;
            String status = retryable && claim.attempts < MAX_ATTEMPTS ? "PENDING"
                    : e.getCode() == OUTCOME_UNKNOWN ? "OUTCOME_UNKNOWN" : "FAILED";
            store.finish(rule, claim, status, null, e.getCode().name());
            return;
        }
        store.finish(rule, claim, "SUCCEEDED", result.getExecutionId(), null);
    }

    private ActionResult execute(ActionPrincipal principal, WorkflowConfiguration.Alias alias, String keyValue,
                                 Map<String, Value> inputs, String idempotencyKey, long version) throws ActionExecutionException {
        Value key;
        try {
            key = alias.type.targetKey().parse(keyValue);
        } catch (IllegalArgumentException e) {
            throw new ActionExecutionException(INVALID_INPUT, "The configured target key is invalid", e);
        }
        return actions.execute(principal, alias.type.getActionIri(), alias.type.getActionVersion(),
                alias.target(principal, key), idempotencyKey, inputs, version);
    }
}

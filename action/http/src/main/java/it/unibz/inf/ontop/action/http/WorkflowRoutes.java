package it.unibz.inf.ontop.action.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import it.unibz.inf.ontop.action.ActionExecutionException;
import it.unibz.inf.ontop.action.ActionPrincipal;
import it.unibz.inf.ontop.action.WorkflowService;
import it.unibz.inf.ontop.action.http.ActionHttpServer.RequestError;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.action.http.ActionHttpServer.*;

final class WorkflowRoutes {
    static final String FOUNDRY_PREFIX = "/api/v2/ontologies/";
    private static final String ACTION_REVISION = "X-Dy-Action-Revision";
    private static final String REVIEWED_VERSION = "X-Dy-Reviewed-Version";
    private static final String NAME = "([A-Za-z][A-Za-z0-9_-]{0,63})";
    private static final Pattern APPLY = Pattern.compile(FOUNDRY_PREFIX + NAME + "/actions/" + NAME + "/apply");
    private static final Pattern AGENT = Pattern.compile("/v1/agents/" + NAME
            + "/plans(?:/([0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12})/apply)?");
    private static final Set<ActionExecutionException.Code> INVALID = Set.of(ActionExecutionException.Code.INVALID_INPUT,
            ActionExecutionException.Code.PRECONDITION_FAILED, ActionExecutionException.Code.TARGET_UNAVAILABLE,
            ActionExecutionException.Code.WRITE_CONFLICT, ActionExecutionException.Code.SHACL_POSTCONDITION_FAILED);
    private final WorkflowService service;

    WorkflowRoutes(WorkflowService service) {
        this.service = service;
    }

    boolean route(HttpExchange exchange, ActionPrincipal principal) throws IOException, ActionExecutionException {
        String path = exchange.getRequestURI().getPath();
        var foundry = APPLY.matcher(path);
        if (foundry.matches()) {
            requireMethod(exchange, "POST");
            requireNoQuery(exchange);
            apply(exchange, principal, foundry.group(1), foundry.group(2));
            return true;
        }
        var plan = AGENT.matcher(path);
        if (plan.matches()) {
            requireMethod(exchange, "POST");
            requireNoQuery(exchange);
            String agent = plan.group(1);
            if (plan.group(2) == null) {
                JsonNode request = readJson(exchange);
                fields(request, Set.of("parameters"));
                send(exchange, 201, service.prepare(principal, agent, parameters(request)));
            } else {
                if (exchange.getRequestBody().read() != -1) throw new RequestError(400, "Confirmation expects an empty body");
                send(exchange, 200, result(service.confirm(principal, agent, UUID.fromString(plan.group(2)))));
            }
            return true;
        }
        if (path.equals("/v1/workflows")) {
            requireMethod(exchange, "GET");
            requireNoQuery(exchange);
            send(exchange, 200, service.catalog(principal));
            return true;
        }
        if (path.equals("/v1/action-suggestions")) {
            requireMethod(exchange, "POST");
            requireNoQuery(exchange);
            JsonNode request = readJson(exchange);
            fields(request, Set.of("targetIri"));
            send(exchange, 200, service.suggest(principal, text(request, "targetIri")));
            return true;
        }
        if (path.equals("/v1/automation-runs")) {
            requireMethod(exchange, "GET");
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && !query.matches("limit=[0-9]{1,3}")) throw new RequestError(400, "Invalid history limit");
            send(exchange, 200, service.automationHistory(principal, query == null ? 50 : Integer.parseInt(query.substring(6))));
            return true;
        }
        return false;
    }

    private void apply(HttpExchange exchange, ActionPrincipal principal, String ontology, String action)
            throws IOException, ActionExecutionException {
        JsonNode request = readJson(exchange);
        fields(request, Set.of("options", "parameters"));
        String mode = "VALIDATE_AND_EXECUTE";
        String edits = "NONE";
        boolean dryRunSavepoint = false;
        if (request.has("options")) {
            var options = request.get("options");
            fields(options, Set.of("mode", "returnEdits", "dryRunSavepoint"));
            if (options.has("mode")) mode = text(options, "mode");
            if (options.has("returnEdits")) edits = text(options, "returnEdits");
            if (options.has("dryRunSavepoint")) {
                if (!options.get("dryRunSavepoint").isBoolean()) {
                    throw new RequestError(400, "dryRunSavepoint must be a boolean");
                }
                dryRunSavepoint = options.get("dryRunSavepoint").booleanValue();
            }
        }
        if (!Set.of("VALIDATE_ONLY", "VALIDATE_AND_EXECUTE").contains(mode)) throw new RequestError(400, "Unsupported Action mode");
        if (!Set.of("NONE", "ALL_V2_WITH_DELETIONS").contains(edits)) throw new RequestError(400, "Unsupported returnEdits mode");
        boolean validateOnly = mode.equals("VALIDATE_ONLY");
        JsonNode parameters = parameters(request);
        String revision = reviewHeader(exchange, ACTION_REVISION, "[A-Za-z0-9_-]{43}");
        String rowVersion = reviewHeader(exchange, REVIEWED_VERSION, "[0-9]{1,19}");
        if ((revision != null && validateOnly) || (rowVersion != null && revision == null)) {
            throw new RequestError(400, "Review headers require a reviewed execution");
        }
        Long expectedVersion;
        try {
            expectedVersion = rowVersion == null ? null : Long.valueOf(rowVersion);
        } catch (NumberFormatException invalid) {
            throw new RequestError(400, "Invalid reviewed row version");
        }
        String key = validateOnly ? null : idempotencyKey(exchange, revision != null);
        if (key != null) exchange.getResponseHeaders().set("Idempotency-Key", key);
        ObjectNode response = JSON.createObjectNode();
        try {
            if (validateOnly) {
                var review = service.review(principal, ontology, action, parameters);
                exchange.getResponseHeaders().set(ACTION_REVISION, review.getActionRevision());
                if (review.getRowVersion() != null)
                    exchange.getResponseHeaders().set(REVIEWED_VERSION, review.getRowVersion().toString());
                if (dryRunSavepoint) {
                    var dryRun = service.preflightDryRun(principal, ontology, action, parameters);
                    response.set("preflight", dryRun.toJson());
                }
            } else {
                var receipt = service.apply(principal, ontology, action, parameters, key, revision, expectedVersion);
                exchange.getResponseHeaders().set("X-Dy-Execution-Id", receipt.getExecutionId().toString());
                if (edits.equals("ALL_V2_WITH_DELETIONS")) response.set("edits", service.edits(action, receipt));
            }
            validation(response, null);
        } catch (ActionExecutionException e) {
            if (!INVALID.contains(e.getCode())) throw e;
            exchange.getResponseHeaders().set("X-Dy-Validation-Code", e.getCode().name());
            validation(response, e.getMessage());
        }
        send(exchange, 200, response);
    }

    private static String reviewHeader(HttpExchange exchange, String header, String pattern) {
        var values = exchange.getRequestHeaders().get(header);
        if (values == null) return null;
        if (values.size() != 1 || !values.get(0).matches(pattern)) throw new RequestError(400, "Invalid " + header);
        return values.get(0);
    }

    private static JsonNode parameters(JsonNode request) {
        var parameters = request.get("parameters");
        if (parameters == null || !parameters.isObject()) throw new RequestError(400, "parameters must be an object");
        return parameters;
    }

    private static void validation(ObjectNode response, String failureMessage) {
        var validation = response.putObject("validation").put("result", failureMessage == null ? "VALID" : "INVALID");
        var criteria = validation.putArray("submissionCriteria");
        if (failureMessage != null)
            criteria.addObject().put("result", "INVALID").put("configuredFailureMessage", failureMessage);
        validation.putObject("parameters");
    }

    private static void requireNoQuery(HttpExchange exchange) {
        if (exchange.getRequestURI().getRawQuery() != null) throw new RequestError(400, "Unsupported query options");
    }

    static ObjectNode error(int status, String name, String message) {
        String code;
        switch (status) {
            case 401: code = "UNAUTHENTICATED"; break;
            case 403: code = "PERMISSION_DENIED"; break;
            case 404: code = "NOT_FOUND"; break;
            case 409: code = "CONFLICT"; break;
            case 503: code = "UNAVAILABLE"; break;
            case 500: code = "INTERNAL"; break;
            default: code = "INVALID_ARGUMENT";
        }
        var error = JSON.createObjectNode().put("errorCode", code).put("errorName", name)
                .put("errorInstanceId", UUID.randomUUID().toString());
        error.putObject("parameters").put("message", message);
        return error;
    }
}

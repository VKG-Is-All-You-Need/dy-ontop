package it.unibz.inf.ontop.action.http;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import it.unibz.inf.ontop.action.ActionExecutionException;
import it.unibz.inf.ontop.action.ActionHistoryEntry;
import it.unibz.inf.ontop.action.ActionPrincipal;
import it.unibz.inf.ontop.action.ActionResult;
import it.unibz.inf.ontop.action.ActionService;
import it.unibz.inf.ontop.action.WorkflowService;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class ActionHttpServer implements AutoCloseable {
    private static final String TYPES = "/v1/action-types";
    private static final String EXECUTIONS = "/v1/action-executions";
    private static final String PREFLIGHT = "/v1/action-preflight";
    private static final int MAX_BODY_BYTES = 65536;
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();

    private final ActionService service;
    private final BearerAuthentication authentication;
    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final WorkflowRoutes workflows;

    public ActionHttpServer(InetSocketAddress address, ActionService service, Map<String, ActionPrincipal> identities)
            throws IOException {
        this(address, service, identities, null);
    }

    public ActionHttpServer(InetSocketAddress address, ActionService service, Map<String, ActionPrincipal> identities,
                            WorkflowService workflows) throws IOException {
        this.service = service;
        this.workflows = workflows == null ? null : new WorkflowRoutes(workflows);
        this.authentication = new BearerAuthentication(identities);
        this.server = HttpServer.create(address, 32);
        this.workers = new ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
                new ThreadPoolExecutor.CallerRunsPolicy());
        server.setExecutor(workers);
        server.createContext("/", this::handle);
    }

    public void start() { server.start(); }

    public InetSocketAddress getAddress() { return server.getAddress(); }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        boolean foundry = workflows != null && exchange.getRequestURI().getPath().startsWith(WorkflowRoutes.FOUNDRY_PREFIX);
        try {
            var principal = authentication.authenticate(exchange.getRequestHeaders().get("Authorization"));
            if (principal == null) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                sendError(exchange, foundry, 401, "UNAUTHENTICATED", "A valid bearer token is required");
                return;
            }
            route(exchange, principal);
        } catch (ActionExecutionException e) {
            sendError(exchange, foundry, status(e.getCode()), e.getCode().name(), e.getMessage());
        } catch (RequestError e) {
            sendError(exchange, foundry, e.status, e.status == 404 ? "NOT_FOUND" : e.status == 405 ? "METHOD_NOT_ALLOWED" : "INVALID_INPUT",
                    e.getMessage());
        } catch (RuntimeException e) {
            sendError(exchange, foundry, 500, "EXECUTION_FAILED", "Action request failed");
        } finally {
            exchange.close();
        }
    }

    private void route(HttpExchange exchange, ActionPrincipal principal) throws IOException, ActionExecutionException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (path.equals(TYPES)) {
            requireMethod(exchange, "GET");
            send(exchange, 200, service.list(principal));
        } else if (path.equals(EXECUTIONS)) {
            if (method.equals("POST")) {
                execute(exchange, principal);
            } else if (method.equals("GET")) {
                var page = historyPage(exchange.getRequestURI().getRawQuery());
                var entries = JSON.createArrayNode();
                service.history(principal, page.getOrDefault("limit", 50), page.getOrDefault("offset", 0))
                        .forEach(entry -> entries.add(history(entry)));
                send(exchange, 200, entries);
            } else {
                exchange.getResponseHeaders().set("Allow", "GET, POST");
                throw new RequestError(405, "Unsupported method");
            }
        } else if (path.equals(PREFLIGHT)) {
            requireMethod(exchange, "POST");
            preflight(exchange, principal);
        } else if (path.startsWith(EXECUTIONS + "/")) {
            requireMethod(exchange, "GET");
            String id = path.substring(EXECUTIONS.length() + 1);
            if (!id.matches("[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}")) {
                throw new RequestError(404, "Execution is unavailable");
            }
            send(exchange, 200, history(service.history(principal, UUID.fromString(id))));
        } else if (workflows == null || !workflows.route(exchange, principal)) {
            throw new RequestError(404, "Route is unavailable");
        }
    }

    private void execute(HttpExchange exchange, ActionPrincipal principal) throws IOException, ActionExecutionException {
        String key = idempotencyKey(exchange, true);
        JsonNode request = readJson(exchange);
        fields(request, Set.of("actionIri", "actionVersion", "targetIri", "inputs"));
        JsonNode inputs = request.get("inputs");
        if (inputs == null || !inputs.isObject()) {
            throw new RequestError(400, "inputs must be an object");
        }
        var values = new LinkedHashMap<String, Value>();
        inputs.fields().forEachRemaining(entry -> values.put(entry.getKey(), rdfValue(entry.getValue())));
        ActionResult result = service.execute(principal, text(request, "actionIri"), text(request, "actionVersion"),
                text(request, "targetIri"), key, values);
        send(exchange, 200, result(result).put("status", "SUCCEEDED"));
    }

    private void preflight(HttpExchange exchange, ActionPrincipal principal) throws IOException, ActionExecutionException {
        JsonNode request = readJson(exchange);
        fields(request, Set.of("actionIri", "actionVersion", "targetIri", "inputs"));
        JsonNode inputs = request.get("inputs");
        if (inputs == null || !inputs.isObject()) {
            throw new RequestError(400, "inputs must be an object");
        }
        var values = new LinkedHashMap<String, Value>();
        inputs.fields().forEachRemaining(entry -> values.put(entry.getKey(), rdfValue(entry.getValue())));
        var dryRun = service.preflightDryRun(principal, text(request, "actionIri"), text(request, "actionVersion"),
                text(request, "targetIri"), values, null, null, null);
        send(exchange, 200, dryRun.toJson());
    }

    static String idempotencyKey(HttpExchange exchange, boolean required) {
        List<String> keys = exchange.getRequestHeaders().get("Idempotency-Key");
        if (keys == null && !required) return UUID.randomUUID().toString();
        if (keys == null || keys.size() != 1) throw new RequestError(400, "Exactly one Idempotency-Key header is required");
        return keys.get(0);
    }

    static JsonNode readJson(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            throw new RequestError(415, "Expected application/json");
        }
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new RequestError(413, "Action request is too large");
        }
        try {
            return JSON.readTree(body);
        } catch (JsonProcessingException e) {
            throw new RequestError(400, "Malformed JSON request");
        }
    }

    private static Map<String, Integer> historyPage(String query) {
        var values = new LinkedHashMap<String, Integer>();
        if (query != null) {
            for (String pair : query.split("&", -1)) {
                String[] parts = pair.split("=", -1);
                if (parts.length != 2 || !Set.of("limit", "offset").contains(parts[0]) || !parts[1].matches("[0-9]{1,9}")) {
                    throw new RequestError(400, "Invalid history page");
                }
                if (values.putIfAbsent(parts[0], Integer.parseInt(parts[1])) != null) {
                    throw new RequestError(400, "Duplicate history page parameter");
                }
            }
        }
        return values;
    }

    private static Value rdfValue(JsonNode term) {
        if (term != null && term.has("iri")) {
            fields(term, Set.of("iri"));
            return iri(text(term, "iri"));
        }
        fields(term, Set.of("lexical", "datatype"));
        return RDF.createLiteral(text(term, "lexical"), iri(text(term, "datatype")));
    }

    private static IRI iri(String value) {
        try {
            if (URI.create(value).isAbsolute()) {
                return RDF.createIRI(value);
            }
        } catch (IllegalArgumentException e) {
            throw new RequestError(400, "Malformed RDF IRI");
        }
        throw new RequestError(400, "RDF IRIs must be absolute");
    }

    static void fields(JsonNode node, Set<String> names) {
        if (node == null || !node.isObject()) {
            throw new RequestError(400, "Expected a JSON object");
        }
        node.fieldNames().forEachRemaining(field -> {
            if (!names.contains(field)) {
                throw new RequestError(400, "Unknown JSON field");
            }
        });
    }

    static String text(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isTextual()) {
            throw new RequestError(400, "Expected text field " + field);
        }
        return value.textValue();
    }

    static void requireMethod(HttpExchange exchange, String method) {
        if (!exchange.getRequestMethod().equals(method)) {
            exchange.getResponseHeaders().set("Allow", method);
            throw new RequestError(405, "Unsupported method");
        }
    }

    static ObjectNode result(ActionResult result) {
        ObjectNode body = JSON.createObjectNode().put("executionId", result.getExecutionId().toString())
                .put("actionIri", result.getActionIri()).put("actionVersion", result.getActionVersion())
                .put("targetIri", result.getTargetIri()).put("previousVersion", result.getPreviousVersion())
                .put("rowVersion", result.getRowVersion());
        ObjectNode key = body.putObject("targetKey");
        if (result.getTargetKey() instanceof IRI) {
            key.put("iri", result.getTargetKey().stringValue());
        } else {
            var literal = (Literal) result.getTargetKey();
            key.put("lexical", literal.getLabel()).put("datatype", literal.getDatatype().stringValue());
        }
        ObjectNode rows = body.putObject("affectedRows");
        result.getAffectedRows().forEach(rows::put);
        return body;
    }

    private static ObjectNode history(ActionHistoryEntry entry) {
        ObjectNode body = JSON.createObjectNode().put("executionId", entry.getExecutionId().toString())
                .put("actionIri", entry.getActionIri()).put("actionVersion", entry.getActionVersion())
                .put("targetIri", entry.getTargetIri()).put("actorId", entry.getActorId()).put("status", entry.getStatus())
                .put("recordedAt", entry.getRecordedAt().toString());
        if (entry.getErrorCode() != null) {
            body.put("errorCode", entry.getErrorCode());
        }
        if (entry.getResult() != null) {
            body.set("result", result(entry.getResult()));
        }
        return body;
    }

    private static int status(ActionExecutionException.Code code) {
        switch (code) {
            case INVALID_INPUT: return 400;
            case FORBIDDEN: return 403;
            case ACTION_UNAVAILABLE:
            case TARGET_UNAVAILABLE:
            case EXECUTION_UNAVAILABLE: return 404;
            case PRECONDITION_FAILED:
            case WRITE_CONFLICT:
            case IDEMPOTENCY_CONFLICT:
            case SHACL_POSTCONDITION_FAILED: return 409;
            case OUTCOME_UNKNOWN: return 202;
            default: return 500;
        }
    }

    private static void sendError(HttpExchange exchange, boolean foundry, int status, String code, String message)
            throws IOException {
        if (foundry) {
            int responseStatus = status == 202 ? 503 : status;
            send(exchange, responseStatus, WorkflowRoutes.error(responseStatus, code, message));
        } else {
            send(exchange, status, JSON.createObjectNode().put("code", code).put("message", message));
        }
    }

    static void send(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] body = JSON.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    static final class RequestError extends RuntimeException {
        final int status;

        RequestError(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}

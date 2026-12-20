package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class StudioActions {
    private static final int RESPONSE_LIMIT = 128 * 1024;
    private static final String TOKEN_PATTERN = "[!-~]{1,512}";
    private final String origin;
    private final String configuredToken;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    StudioActions(int port, String configuredToken) {
        this("http://127.0.0.1:" + port, configuredToken);
    }

    StudioActions(String endpoint, String configuredToken) {
        origin = checkedEndpoint(endpoint).toString();
        this.configuredToken = configuredToken == null || configuredToken.isBlank() ? "" : configuredToken;
        if (hasConfiguredToken() && !this.configuredToken.matches(TOKEN_PATTERN)) {
            throw new IllegalArgumentException("Invalid Action service token");
        }
    }

    static URI checkedEndpoint(String endpoint) {
        try {
            URI uri = new URI(endpoint.strip());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            int port = uri.getPort();
            if (host != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")) && port != 0 && port <= 65535
                    && (scheme.equals("https") || scheme.equals("http") && loopback(host))) {
                return new URI(scheme, null, host.toLowerCase(Locale.ROOT), port, null, null, null);
            }
        } catch (URISyntaxException ignored) {
            // Report the same guidance for malformed addresses and unsupported origins.
        }
        throw new IllegalArgumentException("Use the HTTPS address of the Action service or an HTTP loopback address");
    }

    static boolean loopback(String host) {
        return Set.of("127.0.0.1", "localhost", "[::1]").contains(host.toLowerCase(Locale.ROOT));
    }

    boolean hasConfiguredToken() { return !configuredToken.isEmpty(); }
    String origin() { return origin; }

    ObjectNode inspect(String operation, JsonNode input) throws Exception {
        String path;
        switch (operation) {
            case "action-types": path = "/v1/action-types"; break;
            case "history": path = "/v1/action-executions?limit=" + input.path("limit").asInt(25)
                    + "&offset=" + input.path("offset").asInt(0); break;
            case "receipt": path = "/v1/action-executions/" + uuid(input); break;
            case "automation-runs": path = "/v1/automation-runs?limit=" + input.path("limit").asInt(25); break;
            default: throw new IllegalArgumentException("Unsupported Action inspection.");
        }
        return serviceResult(operation, send(request(path, input).GET().build()));
    }

    ObjectNode agentPlan(JsonNode input, boolean confirm) throws Exception {
        String path = "/v1/agents/" + name(input, "agent") + "/plans";
        if (confirm) {
            var request = request(path + "/" + uuid(input) + "/apply", input);
            return serviceResult("agent-confirm", send(request.POST(HttpRequest.BodyPublishers.noBody()).build()));
        }
        var body = StudioRuntime.JSON.createObjectNode();
        body.set("parameters", parameters(input));
        var request = request(path, input).header("Content-Type", "application/json");
        return serviceResult("agent-plan", send(request.POST(HttpRequest.BodyPublishers.ofByteArray(
                StudioRuntime.JSON.writeValueAsBytes(body))).build()));
    }

    private static String uuid(JsonNode input) {
        return header(input, "id", "[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}");
    }

    ObjectNode automationExample(StudioRun trace) throws Exception {
        var input = StudioRuntime.JSON.createObjectNode().put("ontology", "orders").put("action", "createOrder")
                .put("execute", true).put("key", "studio-automation-example-1001");
        input.putObject("parameters").put("orderId", 1001);
        var created = trace.step("createOrder", "Create sample order 1001", () -> {
            var result = apply(request(input), true);
            if (!result.path("ok").asBoolean()) throw new IOException("Could not create the sample order");
            return result;
        });
        String executionId = created.path("executionId").asText();
        return trace.step("automation", "Wait for the approval rule", () -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            do {
                var response = send(request("/v1/automation-runs?limit=25", input).GET().build());
                var runs = readJson(response);
                if (response.statusCode() != 200 || !runs.isArray()) throw new IOException("Could not read sample automation history");
                for (JsonNode run : runs) {
                    if (!executionId.equals(run.path("sourceExecutionId").asText())) continue;
                    String status = run.path("status").asText();
                    if (status.equals("SUCCEEDED")) {
                        var result = StudioRuntime.JSON.createObjectNode().put("ok", true).put("kind", "automation");
                        result.set("run", run);
                        return result;
                    }
                    if (status.equals("FAILED") || status.equals("SKIPPED")) throw new IOException("The sample approval rule ended as " + status);
                }
                Thread.sleep(150);
            } while (System.nanoTime() < deadline);
            throw new IOException("The sample approval rule is still running. Run the example again to retrieve its result.");
        });
    }

    ObjectNode run(JsonNode input, StudioRun trace) throws Exception {
        if (input.path("catalog").asBoolean(false)) {
            return trace.step("catalog", "Load published Actions", () ->
                    serviceResult("catalog", send(request("/v1/workflows", input).GET().build())));
        }
        if (input.has("suggestTarget")) {
            return trace.step("suggest", "Review Actions for the selected object", () -> suggest(input));
        }
        var request = trace.step("parameters", "Prepare Action request", () -> request(input));
        return trace.step("action", "Call the Action service", () -> apply(request, input.path("execute").asBoolean(false)));
    }

    private ObjectNode suggest(JsonNode input) throws IOException, InterruptedException {
        var body = StudioRuntime.JSON.createObjectNode().put("targetIri", input.path("suggestTarget").asText());
        var request = request("/v1/action-suggestions", input).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(StudioRuntime.JSON.writeValueAsBytes(body)));
        return serviceResult("suggestions", send(request.build()));
    }

    private static ObjectNode serviceResult(String kind, HttpResponse<java.io.InputStream> response) throws IOException {
        JsonNode body = readJson(response);
        var result = StudioRuntime.JSON.createObjectNode().put("kind", kind).put("status", response.statusCode())
                .put("ok", response.statusCode() == 200 || response.statusCode() == 201);
        result.set("response", body);
        return result;
    }

    private HttpRequest request(JsonNode input) throws IOException {
        String ontology = name(input, "ontology");
        String action = name(input, "action");
        boolean execute = input.path("execute").asBoolean(false);
        var body = StudioRuntime.JSON.createObjectNode();
        body.set("parameters", parameters(input));
        body.putObject("options").put("mode", execute ? "VALIDATE_AND_EXECUTE" : "VALIDATE_ONLY")
                .put("returnEdits", execute ? "ALL_V2_WITH_DELETIONS" : "NONE");
        var request = request("/api/v2/ontologies/" + ontology + "/actions/" + action + "/apply", input)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(StudioRuntime.JSON.writeValueAsBytes(body)));
        if (execute) {
            String key = input.path("key").asText();
            if (!key.matches("[A-Za-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Supply an idempotency key for execution");
            request.header("Idempotency-Key", key);
            if (input.has("actionRevision"))
                request.header("X-Dy-Action-Revision", header(input, "actionRevision", "[A-Za-z0-9_-]{43}"));
            if (input.has("reviewedVersion"))
                request.header("X-Dy-Reviewed-Version", header(input, "reviewedVersion", "[0-9]{1,19}"));
        }
        return request.build();
    }

    private HttpRequest.Builder request(String path, JsonNode input) {
        String token = input.path("token").asText();
        if (token.isEmpty()) token = configuredToken;
        if (!token.matches(TOKEN_PATTERN)) throw new IllegalArgumentException("Supply a valid Action service token");
        return HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(35))
                .header("Authorization", "Bearer " + token).header("Accept", "application/json");
    }

    private static JsonNode parameters(JsonNode input) {
        JsonNode parameters = input.path("parameters");
        if (input.has("parametersText")) {
            if (!parameters.isMissingNode() || !input.get("parametersText").isTextual())
                throw new IllegalArgumentException("Supply parameters as one JSON object");
            try {
                parameters = StudioRuntime.JSON.readTree(input.get("parametersText").textValue());
            } catch (IOException e) {
                throw new IllegalArgumentException("Action parameters contain invalid JSON or duplicate fields");
            }
        }
        if (parameters == null || !parameters.isObject()) throw new IllegalArgumentException("Action parameters must be a JSON object");
        return parameters;
    }

    private HttpResponse<java.io.InputStream> send(HttpRequest request) throws IOException, InterruptedException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new IOException("Cannot reach the Action service at " + origin, e);
        }
    }

    private static JsonNode read(HttpResponse<java.io.InputStream> response) throws IOException {
        JsonNode body = readJson(response);
        if (!body.isObject()) throw new IOException("The Action service did not return a JSON object");
        return body;
    }

    private static JsonNode readJson(HttpResponse<java.io.InputStream> response) throws IOException {
        JsonNode body;
        try (var stream = response.body()) {
            byte[] bytes = stream.readNBytes(RESPONSE_LIMIT + 1);
            if (bytes.length > RESPONSE_LIMIT) throw new IOException("Action response exceeds the Studio preview limit");
            body = StudioRuntime.JSON.readTree(bytes);
        }
        if (body == null) throw new IOException("The Action service did not return JSON");
        return body;
    }

    private ObjectNode apply(HttpRequest request, boolean execute) throws IOException, InterruptedException {
        var response = send(request);
        JsonNode body = read(response);
        boolean valid = response.statusCode() == 200 && body.path("validation").path("result").asText().equals("VALID");
        var receipt = response.headers().firstValue("X-Dy-Execution-Id");
        if (valid && execute && receipt.isEmpty()) throw new IOException("The Action service returned no execution receipt");
        var result = StudioRuntime.JSON.createObjectNode().put("ok", valid).put("kind", "action").put("status", response.statusCode());
        receipt.ifPresent(id -> result.put("executionId", id));
        response.headers().firstValue("X-Dy-Validation-Code").ifPresent(code -> result.put("validationCode", code));
        response.headers().firstValue("X-Dy-Action-Revision").ifPresent(value -> result.put("actionRevision", value));
        response.headers().firstValue("X-Dy-Reviewed-Version").ifPresent(value -> result.put("reviewedVersion", value));
        result.set("response", body);
        return result;
    }

    private static String name(JsonNode input, String field) {
        return header(input, field, "[A-Za-z][A-Za-z0-9_-]{0,63}");
    }

    private static String header(JsonNode input, String field, String pattern) {
        String value = input.path(field).asText();
        if (!value.matches(pattern)) throw new IllegalArgumentException("Invalid Action " + field);
        return value;
    }
}

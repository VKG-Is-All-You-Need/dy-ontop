package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

final class StudioActions {
    private static final int RESPONSE_LIMIT = 128 * 1024;
    private final String origin;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    StudioActions(int port) {
        origin = "http://127.0.0.1:" + port;
    }

    ObjectNode run(JsonNode input, StudioRun trace) throws Exception {
        var request = trace.step("parameters", "Prepare Action request", () -> request(input));
        return trace.step("action", "Call the Action service", () -> apply(request));
    }

    private HttpRequest request(JsonNode input) throws IOException {
        String ontology = name(input, "ontology");
        String action = name(input, "action");
        String token = input.path("token").asText();
        if (!token.matches("[!-~]{1,512}")) throw new IllegalArgumentException("Supply a valid Action service token");
        JsonNode parameters = input.path("parameters");
        if (!parameters.isObject()) throw new IllegalArgumentException("Action parameters must be a JSON object");
        boolean execute = input.path("execute").asBoolean(false);
        var body = StudioServer.JSON.createObjectNode();
        body.set("parameters", parameters);
        body.putObject("options").put("mode", execute ? "VALIDATE_AND_EXECUTE" : "VALIDATE_ONLY")
                .put("returnEdits", execute ? "ALL_V2_WITH_DELETIONS" : "NONE");
        var request = HttpRequest.newBuilder(URI.create(origin + "/api/v2/ontologies/" + ontology + "/actions/" + action + "/apply"))
                .timeout(Duration.ofSeconds(35))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(StudioServer.JSON.writeValueAsBytes(body)));
        if (execute) {
            String key = input.path("key").asText();
            if (!key.matches("[A-Za-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Supply an idempotency key for execution");
            request.header("Idempotency-Key", key);
        }
        return request.build();
    }

    private ObjectNode apply(HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<java.io.InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new IOException("Cannot reach the Action service at " + origin, e);
        }
        JsonNode body;
        try (var stream = response.body()) {
            byte[] bytes = stream.readNBytes(RESPONSE_LIMIT + 1);
            if (bytes.length > RESPONSE_LIMIT) throw new IOException("Action response exceeds the Studio preview limit");
            body = StudioServer.JSON.readTree(bytes);
        }
        if (body == null || !body.isObject()) throw new IOException("The Action service did not return a JSON object");
        boolean valid = response.statusCode() == 200 && body.path("validation").path("result").asText().equals("VALID");
        var result = StudioServer.JSON.createObjectNode().put("ok", valid).put("kind", "action").put("status", response.statusCode());
        response.headers().firstValue("X-Dy-Execution-Id").ifPresent(id -> result.put("executionId", id));
        response.headers().firstValue("X-Dy-Validation-Code").ifPresent(code -> result.put("validationCode", code));
        result.set("response", body);
        return result;
    }

    private static String name(JsonNode input, String field) {
        String value = input.path(field).asText();
        if (!value.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")) throw new IllegalArgumentException("Invalid " + field + " name");
        return value;
    }
}

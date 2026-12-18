package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class StudioServer implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Map<String, String> ASSETS = Map.of("/", "text/html", "/studio.css", "text/css", "/studio.js", "text/javascript");

    private final HttpServer server;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.CallerRunsPolicy());
    private final ObjectNode sample;
    private final int actionPort;
    private final StudioActions actions;
    private final StudioQuery query;
    private final StudioDrivers drivers;
    private final StudioExamples examples;
    private final AtomicBoolean closed = new AtomicBoolean();

    StudioServer(int port, int actionPort, ObjectNode sample, String actionToken, Path bundle, Path applicationData) throws IOException {
        this.actions = new StudioActions(actionPort, actionToken);
        this.drivers = new StudioDrivers(applicationData.resolve("drivers"));
        this.examples = new StudioExamples(bundle, applicationData);
        this.query = new StudioQuery(drivers);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
        this.sample = sample;
        this.actionPort = actionPort;
        server.setExecutor(workers);
        server.createContext("/", this::handle);
    }

    int port() { return server.getAddress().getPort(); }

    void start() { server.start(); }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        server.stop(0);
        workers.shutdownNow();
        try {
            query.close();
        } catch (Exception e) {
            System.err.println("Studio could not close its query repository");
        }
        try {
            examples.close();
        } catch (Exception e) {
            System.err.println("Studio could not remove its temporary example");
        }
        try {
            drivers.close();
        } catch (Exception e) {
            System.err.println("Studio could not close its JDBC drivers");
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            headers(exchange);
            if (!isLocal(exchange)) {
                error(exchange, 403, "Open Studio from its local address");
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (exchange.getRequestMethod().equals("GET")) {
                if (path.equals("/api/workspace")) {
                    sendJson(exchange, 200, sample.deepCopy().put("actionPort", actionPort)
                            .put("localExamples", examples.hasLocalOrders())
                            .put("configuredActionToken", actions.hasConfiguredToken()));
                } else if (path.equals("/api/drivers")) {
                    sendJson(exchange, 200, JSON.createObjectNode().set("drivers", drivers.catalog()));
                } else if (ASSETS.containsKey(path)) {
                    staticAsset(exchange, path);
                } else error(exchange, 404, "Studio route is unavailable");
            } else if (exchange.getRequestMethod().equals("POST")) {
                post(exchange, path);
            } else error(exchange, 405, "Unsupported method");
        } finally {
            exchange.close();
        }
    }

    private boolean isLocal(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (!Set.of("127.0.0.1:" + port(), "localhost:" + port()).contains(host == null ? "" : host)) return false;
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        return origin == null || origin.equals("http://" + host);
    }

    private static void headers(HttpExchange exchange) {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Cache-Control", "no-store");
        headers.set("Referrer-Policy", "no-referrer");
    }

    private void post(HttpExchange exchange, String path) throws IOException {
        if (!Set.of("/api/export", "/api/import", "/api/run", "/api/action", "/api/examples", "/api/drivers").contains(path)) {
            error(exchange, 404, "Studio route is unavailable");
            return;
        }
        boolean importing = path.equals("/api/import");
        String mime = importing ? "application/zip" : "application/json";
        var contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase(mime)) {
            error(exchange, 415, "Expected " + mime);
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(StudioWorkspace.MAX_BYTES + 1);
        if (body.length > StudioWorkspace.MAX_BYTES) {
            error(exchange, 413, "The workspace exceeds 1 MiB");
            return;
        }
        if (importing) {
            ObjectNode workspace;
            try {
                workspace = StudioWorkspace.readArchive(body);
            } catch (IOException e) {
                error(exchange, 400, "Could not read this Studio ZIP");
                return;
            } catch (IllegalArgumentException e) {
                error(exchange, 400, e.getMessage());
                return;
            }
            sendJson(exchange, 200, workspace);
            return;
        }
        JsonNode input;
        try {
            input = JSON.readTree(body);
            if (input == null || !input.isObject()) throw new IllegalArgumentException();
        } catch (IOException | IllegalArgumentException e) {
            error(exchange, 400, "Expected a JSON object");
            return;
        }
        if (path.equals("/api/export")) {
            try {
                byte[] zip = StudioWorkspace.read(input).archive();
                exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=dyontop-workspace.zip");
                send(exchange, 200, "application/zip", zip);
            } catch (IllegalArgumentException e) {
                error(exchange, 400, e.getMessage());
            }
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson; charset=UTF-8");
        exchange.sendResponseHeaders(200, 0);
        var trace = new StudioRun(exchange.getResponseBody());
        try {
            trace.finish(run(path, input, trace));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            trace.failed(e);
        }
    }

    private ObjectNode run(String path, JsonNode input, StudioRun trace) throws Exception {
        switch (path) {
            case "/api/drivers":
                var result = JSON.createObjectNode().put("ok", true).put("kind", "drivers");
                result.set("drivers", trace.step("driver", "Install the JDBC driver", () -> drivers.install(input.path("id").asText())));
                return result;
            case "/api/examples":
                return examples.open(input.path("id").asText(), trace).put("ok", true).put("kind", "workspace");
            case "/api/action":
                if (!input.path("localExample").asBoolean()) return actions.run(input, trace);
                StudioActions localActions = examples.actions();
                return input.path("automationExample").asBoolean() ? localActions.automationExample(trace) : localActions.run(input, trace);
            default:
                return query.run(input, trace, input.path("localExample").asBoolean() ? examples.connection() : null);
        }
    }

    private static void staticAsset(HttpExchange exchange, String path) throws IOException {
        String name = path.equals("/") ? "/index.html" : path;
        try (var stream = StudioServer.class.getResourceAsStream("/dyontop/studio" + name)) {
            if (stream == null) error(exchange, 404, "Studio asset is unavailable");
            else send(exchange, 200, ASSETS.get(path) + "; charset=UTF-8", stream.readAllBytes());
        }
    }

    private static void error(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, JSON.createObjectNode().put("message", message));
    }

    private static void sendJson(HttpExchange exchange, int status, ObjectNode value) throws IOException {
        send(exchange, status, "application/json; charset=UTF-8", JSON.writeValueAsBytes(value));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] content) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, content.length);
        exchange.getResponseBody().write(content);
    }
}

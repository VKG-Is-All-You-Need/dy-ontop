package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static it.unibz.inf.ontop.studio.StudioWorkspaceTools.required;

/** Short-lived local IPC for Agents opened by the desktop. The model service is contacted by the official CLI. */
final class StudioUiBridge implements AutoCloseable {
    static final String ENV = "DYONTOP_STUDIO_UI_SESSION";
    private static final String ROUTE = "/studio-ui";
    private static final String PREFIX = "dyontop-studio-ui-";
    private static final String DESCRIPTOR = "session.json";
    private static final int CALL_LIMIT = 4096;
    private static final int RESULT_LIMIT = 256 * 1024;
    private final StudioUiControls controls;
    private final HttpServer server;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final Path directory;

    StudioUiBridge(StudioUiControls controls) throws IOException {
        this.controls = controls;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        try {
            directory = Files.createTempDirectory(PREFIX).toRealPath();
        } catch (IOException failure) {
            server.stop(0);
            throw failure;
        }
        executor = Executors.newFixedThreadPool(2, task -> {
            var worker = new Thread(task, "dyontop-studio-ui");
            worker.setDaemon(true);
            return worker;
        });
        server.setExecutor(executor);
        server.createContext(ROUTE, this::handle);
        server.start();
    }

    Path session(StudioWorkspaceSession workspace) throws IOException {
        var project = workspace.historyProject();
        for (var session : sessions.values()) {
            if (session.workspace == workspace && session.project == project) return session.file;
        }
        String token = UUID.randomUUID().toString();
        Path folder = Files.createDirectory(directory.resolve(UUID.randomUUID().toString()));
        Path file = folder.resolve(DESCRIPTOR);
        JSON.writeValue(file.toFile(), JSON.createObjectNode().put("token", token).put("port", server.getAddress().getPort()));
        sessions.put("Bearer " + token, new Session(workspace, file));
        return file;
    }

    private void handle(HttpExchange request) throws IOException {
        try {
            String authorization = request.getRequestHeaders().getFirst("Authorization");
            Session session = authorization == null ? null : sessions.get(authorization);
            if (!ROUTE.equals(request.getRequestURI().toString()) || !"POST".equals(request.getRequestMethod())
                    || request.getRequestHeaders().containsKey("Origin") || session == null) {
                request.sendResponseHeaders(403, -1);
                return;
            }
            var input = request.getRequestBody().readNBytes(CALL_LIMIT + 1);
            var response = input.length <= CALL_LIMIT ? execute(session, input) : problem("The command input is too large.");
            var output = JSON.writeValueAsBytes(response);
            request.getResponseHeaders().set("Content-Type", "application/json");
            request.getResponseHeaders().set("Cache-Control", "no-store");
            request.sendResponseHeaders(200, output.length);
            request.getResponseBody().write(output);
        } finally {
            request.close();
        }
    }

    private ObjectNode execute(Session session, byte[] input) {
        ObjectNode payload;
        try {
            var value = JSON.readTree(input);
            if (!(value instanceof ObjectNode)) return problem("Invalid Studio command.");
            payload = (ObjectNode) value;
        } catch (IOException failure) {
            return problem("Invalid Studio command.");
        }
        var future = new CompletableFuture<ObjectNode>();
        SwingUtilities.invokeLater(() -> {
            if (future.isCancelled()) return;
            try {
                if (session.project != session.workspace.historyProject()) {
                    future.complete(problem("The workspace project changed. Reopen the Agent session."));
                } else {
                    future.complete(controls.call(session.workspace, payload));
                }
            } catch (RuntimeException failure) {
                future.complete(problem(StudioAgentCli.message(failure)));
            }
        });
        try {
            return future.get(4, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return problem("The Studio request was interrupted.");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            return problem("Studio is busy. Retry the request.");
        } finally {
            future.cancel(false);
        }
    }

    static Path environment() {
        String file = System.getenv(ENV);
        return file == null || file.isBlank() ? null : Path.of(file);
    }

    static ObjectNode call(Path file, ObjectNode input) throws IOException {
        if (file == null) throw new IllegalArgumentException("Open this Agent from the active Studio workspace first.");
        var real = file.toAbsolutePath().normalize();
        if (!DESCRIPTOR.equals(real.getFileName().toString()) || real.getNameCount() < 3
                || !real.getParent().getParent().getFileName().toString().startsWith(PREFIX)
                || !Files.exists(real, java.nio.file.LinkOption.NOFOLLOW_LINKS) || !real.equals(real.toRealPath())) {
            throw new IllegalArgumentException("This Studio command session has expired. Reopen the Agent.");
        }
        var descriptor = JSON.readTree(StudioAgentProject.read(real, CALL_LIMIT));
        if (!(descriptor instanceof ObjectNode)) throw new IllegalArgumentException("Invalid Studio session.");
        String token = required((ObjectNode) descriptor, "token");
        UUID.fromString(token);
        int port = descriptor.path("port").asInt();
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid Studio session.");
        var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + ROUTE).toURL().openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(1500);
            connection.setReadTimeout(6000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            byte[] data = JSON.writeValueAsBytes(input);
            if (data.length > CALL_LIMIT) throw new IllegalArgumentException("The command input is too large.");
            connection.setFixedLengthStreamingMode(data.length);
            try (var output = connection.getOutputStream()) { output.write(data); }
            if (connection.getResponseCode() != 200) return problem("Studio did not accept this Agent session.");
            try (var result = connection.getInputStream()) {
                byte[] body = result.readNBytes(RESULT_LIMIT + 1);
                if (body.length <= RESULT_LIMIT) {
                    var node = JSON.readTree(body);
                    if (node instanceof ObjectNode) return (ObjectNode) node;
                }
                return problem("Studio returned an invalid command result.");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static ObjectNode problem(String message) {
        return JSON.createObjectNode().put("ok", false).put("message", message);
    }

    @Override public void close() {
        server.stop(0);
        executor.shutdownNow();
        StudioAiCli.clean(directory);
    }

    private static final class Session {
        final StudioWorkspaceSession workspace;
        final StudioAgentHistory project;
        final Path file;

        Session(StudioWorkspaceSession workspace, Path file) {
            this.workspace = workspace;
            this.project = workspace.historyProject();
            this.file = file;
        }
    }
}

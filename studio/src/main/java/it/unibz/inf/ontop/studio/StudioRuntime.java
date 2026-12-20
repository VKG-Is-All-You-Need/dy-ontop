package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** A Studio session shared by the desktop workbench and the optional HTTP workbench. */
final class StudioRuntime implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    enum Operation { QUERY, ACTION, EXAMPLE, DRIVER }

    private final ObjectNode sample;
    private final StudioExamples examples;
    private final StudioDrivers drivers;
    private final StudioQuery query;
    private final ConcurrentLinkedQueue<StudioQuery> workspaceQueries = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final String configuredToken;
    private final Path applicationData;
    private StudioActions actions;
    private int actionPort;

    StudioRuntime(int actionPort, ObjectNode sample, String actionToken, Path bundle, Path applicationData) {
        configuredToken = actionToken;
        this.applicationData = applicationData;
        configureActionPort(actionPort);
        this.sample = sample;
        drivers = new StudioDrivers(applicationData.resolve("drivers"));
        examples = new StudioExamples(bundle, applicationData);
        query = new StudioQuery(drivers);
    }

    void configureActionPort(int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid Action service port");
        actions = new StudioActions(port, configuredToken);
        actionPort = port;
    }

    int actionPort() { return actionPort; }
    boolean hasConfiguredToken() { return actions.hasConfiguredToken(); }
    boolean hasLocalOrders() { return examples.hasLocalOrders(); }
    StudioProject graphExample(String name, StudioRun trace) throws Exception { return examples.graphProject(name, trace); }
    Path applicationData() { return applicationData; }

    ClassLoader prepareDriver(Properties settings) throws Exception { return drivers.prepare(settings); }

    boolean hasTokenFor(String endpoint) {
        var uri = StudioActions.checkedEndpoint(endpoint);
        return hasConfiguredToken() && uri.getScheme().equals("http") && StudioActions.loopback(uri.getHost())
                && uri.getPort() == actionPort;
    }

    StudioActions actionClient(String endpoint, String token) {
        return new StudioActions(endpoint, actionTokenFor(endpoint, token));
    }

    String actionTokenFor(String endpoint, String token) {
        return token.isBlank() && !endpoint.isBlank() && hasTokenFor(endpoint) ? configuredToken : token;
    }

    ObjectNode workspace() {
        return sample.deepCopy().put("actionPort", actionPort).put("localExamples", hasLocalOrders())
                .put("configuredActionToken", hasConfiguredToken());
    }

    ArrayNode drivers() { return drivers.catalog(); }

    StudioQuery openWorkspaceQuery() {
        var workspaceQuery = new StudioQuery(drivers);
        workspaceQueries.add(workspaceQuery);
        return workspaceQuery;
    }

    void closeWorkspaceQuery(StudioQuery workspaceQuery) {
        if (workspaceQueries.remove(workspaceQuery)) close(workspaceQuery, "workspace query repository");
    }

    ObjectNode run(Operation operation, JsonNode input, StudioRun trace) throws Exception {
        return run(operation, input, trace, query);
    }

    ObjectNode run(Operation operation, JsonNode input, StudioRun trace, StudioQuery workspaceQuery) throws Exception {
        switch (operation) {
            case DRIVER:
                var result = JSON.createObjectNode().put("ok", true).put("kind", "drivers");
                result.set("drivers", trace.step("driver", "Install the JDBC driver", () -> drivers.install(input.path("id").asText())));
                return result;
            case EXAMPLE:
                return examples.open(input.path("id").asText(), trace).put("ok", true).put("kind", "workspace");
            case ACTION:
                if (!input.path("localExample").asBoolean()) return actions.run(input, trace);
                var localActions = examples.actions();
                return input.path("automationExample").asBoolean() ? localActions.automationExample(trace) : localActions.run(input, trace);
            case QUERY:
                return workspaceQuery.run(input, trace, input.path("localExample").asBoolean() ? examples.connection() : null);
        }
        throw new IllegalArgumentException("Unsupported Studio operation");
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        workspaceQueries.forEach(workspaceQuery -> close(workspaceQuery, "workspace query repository"));
        close(query, "query repository");
        close(examples, "temporary examples");
        close(drivers, "JDBC drivers");
    }

    private static void close(AutoCloseable resource, String label) {
        try {
            resource.close();
        } catch (Exception e) {
            System.err.println("Studio could not close its " + label);
        }
    }
}

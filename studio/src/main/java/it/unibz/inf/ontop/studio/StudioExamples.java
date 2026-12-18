package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

final class StudioExamples implements AutoCloseable {
    private final Path bundle;
    private final Path applicationData;
    private LocalOrders orders;
    private boolean inboxPrepared;

    StudioExamples(Path bundle, Path applicationData) {
        this.bundle = bundle;
        this.applicationData = applicationData;
    }

    boolean hasLocalOrders() { return Files.isRegularFile(LocalOrders.executable(bundle, "initdb")); }

    synchronized ObjectNode open(String name, StudioRun trace) throws Exception {
        if (name.equals("explore")) return StudioWorkspace.sample(bundle);
        if (name.equals("inventory")) return inventory();
        boolean inbox = name.equals("inbox");
        if (!inbox && !name.equals("approval") && !name.equals("automation")) throw new IllegalArgumentException("Choose a built-in example");
        if (!hasLocalOrders()) throw new IOException("The local write-back examples are included in the desktop edition");
        if (orders == null) orders = trace.step("localDatabase", "Start the built-in PostgreSQL example",
                () -> LocalOrders.start(bundle, applicationData));
        var workspace = StudioWorkspace.sample(bundle);
        var documents = (ObjectNode) workspace.get("documents");
        documents.put("jdbc", "jdbc.url=" + orders.url + "\njdbc.driver=org.postgresql.Driver\njdbc.user=postgres\n");
        if (inbox) {
            prepareInbox(trace);
            String mapping = documents.path("mapping").asText().stripTrailing();
            if (!mapping.endsWith("]]")) throw new IOException("The bundled order mapping is incomplete");
            documents.put("mapping", mapping.substring(0, mapping.length() - 2) + "\n" + resource("inbox.mapping") + "]]\n");
            documents.put("ontology", documents.path("ontology").asText() + "\n" + resource("inbox.ttl"));
            documents.put("query", resource("inbox.rq"));
        }
        return workspace.put("localExample", true);
    }

    private void prepareInbox(StudioRun trace) throws Exception {
        if (inboxPrepared) return;
        trace.step("businessData", "Load sample purchasing orders", () -> {
            try (var connection = orders.openConnection();
                 var statement = connection.createStatement()) {
                connection.setAutoCommit(false);
                try {
                    statement.execute(resource("inbox.sql"));
                    connection.commit();
                } catch (Exception e) {
                    connection.rollback();
                    throw e;
                }
            }
            inboxPrepared = true;
            return null;
        });
    }

    synchronized StudioActions actions() throws IOException {
        if (orders == null) throw new IOException("Open the order example first");
        return orders.actions;
    }

    synchronized Properties connection() throws IOException {
        if (orders == null) throw new IOException("Open the order example first");
        return orders.connection();
    }

    private static ObjectNode inventory() throws IOException {
        var workspace = StudioRuntime.JSON.createObjectNode().put("format", "obda");
        var documents = workspace.putObject("documents");
        for (String[] file : new String[][]{{"ontology", "inventory.ttl"}, {"mapping", "inventory.obda"},
                {"jdbc", "inventory.properties"}, {"query", "inventory.rq"}}) {
            documents.put(file[0], resource(file[1]));
        }
        return workspace;
    }

    private static String resource(String file) throws IOException {
        try (var stream = StudioExamples.class.getResourceAsStream("/dyontop/examples/" + file)) {
            if (stream == null) throw new IOException("The bundled example is missing " + file);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (orders != null) {
            orders.close();
            orders = null;
            inboxPrepared = false;
        }
    }
}

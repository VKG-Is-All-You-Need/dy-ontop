package it.unibz.inf.ontop.studio;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class LocalOrders implements AutoCloseable {
    private static final Pattern ACTION_PORT = Pattern.compile("listening on /127\\.0\\.0\\.1:(\\d+)");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private final Path bundle;
    private final Path temporary;
    private final String password = secret();
    private final String actionToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes());
    private int actionPort;
    private Process postgres;
    private Process action;
    String url;
    StudioActions actions;

    private LocalOrders(Path bundle, Path applicationData) throws IOException {
        this.bundle = bundle;
        if (WINDOWS) {
            // PostgreSQL's restricted process needs access to the current user's data directory.
            Path examples = Files.createDirectories(applicationData.resolve("examples")).toRealPath();
            temporary = Files.createTempDirectory(examples, "dyontop-orders-");
        } else {
            temporary = Files.createTempDirectory("dyontop-orders-");
        }
    }

    static Path executable(Path bundle, String file) {
        return bundle.resolve("postgres/bin/" + file + (WINDOWS ? ".exe" : ""));
    }

    static LocalOrders start(Path bundle, Path applicationData) throws Exception {
        var demo = new LocalOrders(bundle, applicationData);
        try {
            demo.startDatabase();
            demo.startActions();
            return demo;
        } catch (Exception e) {
            try {
                demo.close();
            } catch (IOException close) {
                e.addSuppressed(close);
            }
            throw new IOException("Could not start the bundled order example. " + e.getMessage(), e);
        }
    }

    Properties connection() {
        var properties = new Properties();
        properties.setProperty("jdbc.url", url);
        properties.setProperty("jdbc.driver", "org.postgresql.Driver");
        properties.setProperty("jdbc.user", "postgres");
        properties.setProperty("jdbc.password", password);
        return properties;
    }

    Connection openConnection() throws SQLException {
        return DriverManager.getConnection(url + "?connectTimeout=2&socketTimeout=2", "postgres", password);
    }

    private void startDatabase() throws Exception {
        Path data = temporary.resolve("db");
        Path passwordFile = temporary.resolve("password");
        Files.writeString(passwordFile, password + "\n");
        Process init = null;
        try {
            init = pg("initdb", "init.log", "-D", data.toString(), "-U", "postgres", "--auth=scram-sha-256",
                    "--encoding=UTF8", "--locale=C", "--pwfile=" + passwordFile);
            if (!init.waitFor(30, TimeUnit.SECONDS) || init.exitValue() != 0) {
                throw new IOException("PostgreSQL initialization failed. " + lastLine("init.log"));
            }
        } finally {
            stop(init);
            Files.deleteIfExists(passwordFile);
        }
        int port;
        try (var socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress("127.0.0.1", 0));
            port = socket.getLocalPort();
        }
        url = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        startPostgres(data, port);
        Path examples = bundle.resolve("action/examples/orders");
        Path sql = bundle.resolve("action/runtime/src/main/resources/it/unibz/inf/ontop/action");
        try (var connection = waitForDatabase(data); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            for (Path file : List.of(examples.resolve("orders.sql"), sql.resolve("action-schema.sql"), sql.resolve("workflow-schema.sql"))) {
                statement.execute(Files.readString(file));
            }
            statement.executeUpdate("INSERT INTO app.orders (tenant_id, order_id, row_version, status) VALUES ('north', 74, 1, 'APPROVED')");
            statement.execute(StudioProcurementExample.resource("inbox.sql"));
            statement.execute(StudioProcurementExample.resource("procurement.sql"));
            connection.commit();
        }
    }

    private void startPostgres(Path data, int port) throws IOException, InterruptedException {
        if (!WINDOWS) {
            postgres = pg("postgres", "postgres.log", "-D", data.toString(), "-h", "127.0.0.1", "-p", Integer.toString(port),
                    "-c", "unix_socket_directories=");
            return;
        }
        // pg_ctl starts PostgreSQL with a restricted Windows token, even when Studio is elevated.
        var start = pg("pg_ctl", "start.log", "-D", data.toString(), "-l", temporary.resolve("postgres.log").toString(),
                "-w", "-t", "15", "-o", "-h 127.0.0.1 -p " + port + " -c unix_socket_directories=", "start");
        try {
            if (!start.waitFor(20, TimeUnit.SECONDS) || start.exitValue() != 0) {
                throw new IOException("PostgreSQL startup failed. " + lastLine("start.log") + " " + lastLine("postgres.log"));
            }
        } finally {
            stop(start);
        }
    }

    private Connection waitForDatabase(Path data) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while ((postgres == null || postgres.isAlive()) && System.nanoTime() < deadline) {
            Connection connection;
            try {
                connection = openConnection();
            } catch (SQLException e) {
                Thread.sleep(100);
                continue;
            }
            try (var statement = connection.createStatement(); var result = statement.executeQuery("SHOW data_directory")) {
                if (result.next() && Files.isSameFile(data, Path.of(result.getString(1)))) return connection;
            } catch (Exception e) {
                connection.close();
                throw e;
            }
            connection.close();
            throw new IOException("The example did not connect to its private PostgreSQL instance");
        }
        throw new IOException("The private PostgreSQL instance did not start. " + lastLine("postgres.log"));
    }

    private String lastLine(String log) throws IOException {
        Path file = temporary.resolve(log);
        if (!Files.isRegularFile(file)) return "";
        var lines = Files.readAllLines(file);
        return lines.isEmpty() ? "" : lines.get(lines.size() - 1);
    }

    private void startActions() throws Exception {
        StudioProcurementExample.prepare(bundle, temporary);
        String identity = hex(MessageDigest.getInstance("SHA-256").digest(actionToken.getBytes(StandardCharsets.UTF_8)));
        Path settings = temporary.resolve("server.properties");
        Files.writeString(temporary.resolve("identities.properties"),
                identity + "=north|studio-example|order_editor,order_approver,supplier_reviewer,action_history,action_auditor\n");
        var properties = connection();
        properties.remove("jdbc.password");
        properties.setProperty("listen.port", "0");
        properties.setProperty("jdbc.pool-size", "3");
        properties.setProperty("data-source", "orders");
        properties.setProperty("ontology.file", "orders.ttl");
        properties.setProperty("obda.file", "orders.obda");
        properties.setProperty("actions.file", "actions.ttl");
        properties.setProperty("action-mappings.file", "writes.yaml");
        properties.setProperty("workflows.file", "workflows.yaml");
        properties.setProperty("identities.file", "identities.properties");
        properties.setProperty("workflow.poll-interval-ms", "100");
        try (var writer = Files.newBufferedWriter(settings)) {
            properties.store(writer, null);
        }
        Path java = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        Path log = temporary.resolve("actions.log");
        var command = new ProcessBuilder(java.toString(), "-Xmx256m",
                "-Dlogback.configurationFile=" + bundle.resolve("log/logback.xml"),
                "-jar", bundle.resolve("action/server.jar").toString(), settings.toString());
        command.environment().put("DY_ACTION_HMAC_KEY", secret());
        command.environment().put("DY_ACTION_JDBC_PASSWORD", password);
        action = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (action.isAlive() && System.nanoTime() < deadline) {
            var listening = ACTION_PORT.matcher(Files.readString(log));
            if (listening.find()) {
                actionPort = Integer.parseInt(listening.group(1));
                actions = new StudioActions(actionPort, actionToken);
                return;
            }
            Thread.sleep(100);
        }
        throw new IOException("The bundled Action service did not start");
    }

    StudioProject graphProject(com.fasterxml.jackson.databind.node.ObjectNode workspace, String name) throws IOException {
        var documents = workspace.withObjectProperty("documents");
        documents.put("definitions", Files.readString(temporary.resolve("actions.ttl")));
        documents.put("writes", Files.readString(temporary.resolve("writes.yaml")));
        documents.put("workflows", Files.readString(temporary.resolve("workflows.yaml")));
        var options = StudioRuntime.JSON.createObjectNode().put("name", name).put("ontology", "orders")
                .put("classIri", StudioProcurementExample.ORDERS + "Order").put("objectLabel", "Purchase order")
                .put("action", "approveOrder").put("actionLabel", "Approve order")
                .put("endpoint", "http://127.0.0.1:" + actionPort);
        return new StudioProject(workspace, options, actionToken).withCredentials(password, actionToken);
    }

    private Process pg(String executable, String log, String... args) throws IOException {
        var command = new ProcessBuilder();
        command.command().add(executable(bundle, executable).toString());
        command.command().addAll(List.of(args));
        var env = command.environment();
        if (WINDOWS) {
            env.put("PATH", bundle.resolve("postgres/bin") + ";" + Path.of(System.getProperty("java.home"), "bin")
                    + ";" + env.getOrDefault("PATH", ""));
        } else {
            env.put("LD_LIBRARY_PATH", bundle.resolve("postgres/lib").toString());
            env.put("DYLD_LIBRARY_PATH", bundle.resolve("postgres/lib").toString());
        }
        return command.redirectErrorStream(true).redirectOutput(temporary.resolve(log).toFile()).start();
    }

    private static String secret() {
        return Base64.getEncoder().encodeToString(randomBytes());
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String hex(byte[] bytes) {
        var result = new StringBuilder();
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }

    private static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroy();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() throws IOException {
        stop(action);
        try {
            Path data = temporary.resolve("db");
            if (Files.isRegularFile(data.resolve("postmaster.pid"))) {
                var shutdown = pg("pg_ctl", "shutdown.log", "-D", data.toString(), "-w", "-t", "5", "-m", "fast", "stop");
                try {
                    if (!shutdown.waitFor(6, TimeUnit.SECONDS)) stop(shutdown);
                } catch (InterruptedException e) {
                    stop(shutdown);
                    Thread.currentThread().interrupt();
                }
            }
        } finally {
            stop(postgres);
        }
        try (var files = Files.walk(temporary)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) {
                Files.deleteIfExists(path);
            }
        }
    }
}

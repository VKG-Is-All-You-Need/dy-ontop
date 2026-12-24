package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ArrayNode;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

final class StudioDrivers implements AutoCloseable {
    private static final String CENTRAL = "https://repo.maven.apache.org/maven2/";
    private static final List<Spec> CATALOG = List.of(
            new Spec("duckdb", "DuckDB", "org.duckdb.DuckDBDriver", "jdbc:duckdb:", "jdbc:duckdb:", null, null, 0),
            new Spec("postgresql", "PostgreSQL", "org.postgresql.Driver", "jdbc:postgresql:",
                    "jdbc:postgresql://localhost:5432/database", null, null, 0),
            new Spec("h2", "H2", "org.h2.Driver", "jdbc:h2:", "jdbc:h2:~/database",
                    "com/h2database/h2/2.3.232/h2-2.3.232.jar",
                    "8dae62d22db8982c3dcb3826edb9c727c5d302063a67eef7d63d82de401f07d3", 2651157),
            new Spec("mysql", "MySQL", "com.mysql.cj.jdbc.Driver", "jdbc:mysql:",
                    "jdbc:mysql://localhost:3306/database", "com/mysql/mysql-connector-j/8.4.0/mysql-connector-j-8.4.0.jar",
                    "d77962877d010777cff997015da90ee689f0f4bb76848340e1488f2b83332af5", 2533399),
            new Spec("mariadb", "MariaDB", "org.mariadb.jdbc.Driver", "jdbc:mariadb:",
                    "jdbc:mariadb://localhost:3306/database",
                    "org/mariadb/jdbc/mariadb-java-client/3.5.3/mariadb-java-client-3.5.3.jar",
                    "85c4ba2f221d0dfd439c26affbb294f784960763544263c65aba9c2c76858706", 746140),
            new Spec("sqlserver", "SQL Server", "com.microsoft.sqlserver.jdbc.SQLServerDriver", "jdbc:sqlserver:",
                    "jdbc:sqlserver://localhost:1433;databaseName=database;encrypt=true",
                    "com/microsoft/sqlserver/mssql-jdbc/12.10.2.jre11/mssql-jdbc-12.10.2.jre11.jar",
                    "dbf27d0d7ff85f133bbc80b0282ec2cd4d1fa1f0954033dd6bbd68612a1c0a6e", 1237558),
            new Spec("sqlite", "SQLite", "org.sqlite.JDBC", "jdbc:sqlite:", "jdbc:sqlite:database.sqlite",
                    "org/xerial/sqlite-jdbc/3.51.3.0/sqlite-jdbc-3.51.3.0.jar",
                    "3684ac5e9bd893cbe68eb0ac1708343f66be829b1d2b5ab317e783d05acd5aef", 14433926));

    private final Path directory;
    private final Map<Spec, Loaded> loaded = new HashMap<>();

    StudioDrivers(Path directory) { this.directory = directory; }

    synchronized ArrayNode catalog() {
        var result = StudioRuntime.JSON.createArrayNode();
        for (Spec spec : CATALOG) {
            result.addObject().put("id", spec.id).put("name", spec.name).put("driver", spec.driver)
                    .put("url", spec.example).put("prefix", spec.prefix).put("bundled", spec.artifact == null)
                    .put("installed", available(spec.driver) || verified(spec));
        }
        return result;
    }

    synchronized ArrayNode install(String id) throws Exception {
        Spec spec = CATALOG.stream().filter(item -> item.id.equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choose a driver from the catalog"));
        if (available(spec.driver)) return catalog();
        if (spec.artifact == null) throw new IOException("The bundled driver is missing. Reinstall Dynamic Ontop Studio.");
        if (!verified(spec)) {
            Files.createDirectories(directory);
            var connection = (HttpURLConnection) URI.create(CENTRAL + spec.artifact).toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(15000);
            byte[] bytes;
            try {
                if (connection.getResponseCode() != 200) throw new IOException("Maven Central returned HTTP " + connection.getResponseCode());
                try (var stream = connection.getInputStream()) {
                    bytes = stream.readNBytes(spec.bytes + 1);
                }
            } catch (IOException e) {
                throw new IOException("Could not download " + spec.name + " from Maven Central. Check the network or proxy.", e);
            } finally {
                connection.disconnect();
            }
            if (!matches(spec, bytes)) throw new IOException("The downloaded JDBC driver did not pass its SHA-256 check");
            Path temporary = Files.createTempFile(directory, spec.id, ".part");
            try {
                Files.write(temporary, bytes);
                Files.move(temporary, file(spec), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        load(spec);
        return catalog();
    }

    synchronized ClassLoader prepare(Properties jdbc) throws Exception {
        String url = jdbc.getProperty("jdbc.url");
        String driver = jdbc.getProperty("jdbc.driver", "");
        for (Spec spec : CATALOG) {
            if (!url.startsWith(spec.prefix) || !driver.isBlank() && !driver.equals(spec.driver)) continue;
            jdbc.setProperty("jdbc.driver", spec.driver);
            if (available(spec.driver)) break;
            Loaded existing = loaded.get(spec);
            if (existing != null) return existing.loader;
            if (!verified(spec)) throw new IllegalArgumentException("Open JDBC drivers to install " + spec.name);
            return load(spec).loader;
        }
        return StudioDrivers.class.getClassLoader();
    }

    private Loaded load(Spec spec) throws Exception {
        Loaded existing = loaded.get(spec);
        if (existing != null) return existing;
        var loader = new URLClassLoader(new URL[]{file(spec).toUri().toURL()}, StudioDrivers.class.getClassLoader());
        try {
            var driver = (Driver) Class.forName(spec.driver, true, loader).getConstructor().newInstance();
            var bridge = new RegisteredDriver(driver);
            DriverManager.registerDriver(bridge);
            var result = new Loaded(loader, bridge);
            loaded.put(spec, result);
            return result;
        } catch (Exception | LinkageError e) {
            loader.close();
            throw new IOException("Could not activate the " + spec.name + " JDBC driver", e);
        }
    }

    private boolean verified(Spec spec) {
        if (spec.artifact == null) return false;
        try {
            return Files.size(file(spec)) == spec.bytes && matches(spec, Files.readAllBytes(file(spec)));
        } catch (IOException e) {
            return false;
        }
    }

    private Path file(Spec spec) { return directory.resolve(spec.artifact.substring(spec.artifact.lastIndexOf('/') + 1)); }

    private static boolean matches(Spec spec, byte[] bytes) {
        if (bytes.length != spec.bytes) return false;
        try {
            byte[] expected = new byte[32];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = (byte) Integer.parseInt(spec.sha256.substring(i * 2, i * 2 + 2), 16);
            }
            return MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean available(String driver) {
        try {
            Class.forName(driver, false, StudioDrivers.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    @Override
    public synchronized void close() throws Exception {
        for (Loaded entry : loaded.values()) {
            DriverManager.deregisterDriver(entry.bridge);
            entry.loader.close();
        }
        loaded.clear();
    }

    private static final class Spec {
        final String id, name, driver, prefix, example, artifact, sha256;
        final int bytes;

        Spec(String id, String name, String driver, String prefix, String example, String artifact, String sha256, int bytes) {
            this.id = id;
            this.name = name;
            this.driver = driver;
            this.prefix = prefix;
            this.example = example;
            this.artifact = artifact;
            this.sha256 = sha256;
            this.bytes = bytes;
        }
    }

    private static final class Loaded {
        final URLClassLoader loader;
        final Driver bridge;

        Loaded(URLClassLoader loader, Driver bridge) {
            this.loader = loader;
            this.bridge = bridge;
        }
    }

    // Ontop reads JDBC metadata through DriverManager from its application class loader.
    private static final class RegisteredDriver implements Driver {
        private final Driver delegate;

        RegisteredDriver(Driver delegate) { this.delegate = delegate; }

        @Override public Connection connect(String url, Properties info) throws SQLException { return delegate.connect(url, info); }
        @Override public boolean acceptsURL(String url) throws SQLException { return delegate.acceptsURL(url); }
        @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException { return delegate.getPropertyInfo(url, info); }
        @Override public int getMajorVersion() { return delegate.getMajorVersion(); }
        @Override public int getMinorVersion() { return delegate.getMinorVersion(); }
        @Override public boolean jdbcCompliant() { return delegate.jdbcCompliant(); }
        @Override public Logger getParentLogger() throws java.sql.SQLFeatureNotSupportedException { return delegate.getParentLogger(); }
    }
}

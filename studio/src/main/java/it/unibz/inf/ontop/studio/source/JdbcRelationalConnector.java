package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/** Connector for JDBC-backed virtual knowledge graph relational sources. */
public final class JdbcRelationalConnector implements DataSourceConnector {
    private static final int MAX_CATALOG_TABLES = 12;
    private final Path dataDir;

    public JdbcRelationalConnector(Path dataDir) {
        this.dataDir = dataDir;
    }

    @Override public String adapterId() { return "jdbc"; }
    @Override public SourceKind kind() { return SourceKind.VKG_RELATIONAL; }
    @Override public boolean supportsAdapter(String adapter) { return "jdbc".equals(adapter); }

    @Override
    public void validateConfig(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        String url = descriptor.config().path("jdbcUrl").asText("");
        if (url.isBlank() || !url.startsWith("jdbc:")) {
            throw new IllegalArgumentException("Provide a jdbc: URL for VKG relational source.");
        }
        String relPath = descriptor.config().path("path").asText("");
        if (!relPath.isBlank()) {
            StudioSourceSupport.projectLocalFile(projectRoot, relPath);
        }
    }

    @Override
    public SourceHealth probe(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        long start = System.currentTimeMillis();
        Properties jdbc = buildProperties(projectRoot, descriptor, credentials);
        ObjectNode listed = StudioSourceSupport.listJdbcTables(dataDir, jdbc);
        int tableCount = listed.path("tables").size();
        ObjectNode metrics = mapper.createObjectNode()
                .put("tableCount", tableCount)
                .put("driverCount", StudioSourceSupport.jdbcDriverCatalog(dataDir).size());
        return new SourceHealth(true, "ready", System.currentTimeMillis() - start,
                "Connected via JDBC (" + tableCount + " tables visible).", true, metrics);
    }

    @Override
    public SourceCatalog catalog(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        Properties jdbc = buildProperties(projectRoot, descriptor, credentials);
        ObjectNode listed = StudioSourceSupport.listJdbcTables(dataDir, jdbc);
        ArrayNode items = mapper.createArrayNode();
        ArrayNode tables = (ArrayNode) listed.path("tables");
        int described = 0;
        for (JsonNode table : tables) {
            if (described >= MAX_CATALOG_TABLES) break;
            String display = table.path("display").asText();
            ObjectNode detail = StudioSourceSupport.describeJdbcTable(dataDir, jdbc, display);
            ObjectNode entry = items.addObject().put("name", display);
            entry.set("columns", detail.path("columns"));
            entry.set("primaryKey", detail.path("primaryKey"));
            entry.set("foreignKeys", detail.path("foreignKeys"));
            described++;
        }
        ObjectNode metrics = mapper.createObjectNode()
                .put("tableCount", tables.size())
                .put("describedTables", described);
        return new SourceCatalog(true, descriptor.id(), kind(), adapterId(), true,
                tables.size() + " relational table(s) discovered.", items, metrics);
    }

    @Override
    public SourceSample sample(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials,
                               String itemName, int limit) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        Properties jdbc = buildProperties(projectRoot, descriptor, credentials);
        ObjectNode listed = StudioSourceSupport.listJdbcTables(dataDir, jdbc);
        JsonNode target = null;
        for (JsonNode candidate : listed.path("tables")) {
            if (itemName == null || itemName.isBlank()
                    || candidate.path("display").asText().equals(itemName)
                    || candidate.path("name").asText().equals(itemName)) {
                target = candidate;
                break;
            }
        }
        if (target == null) {
            return new SourceSample(true, descriptor.id(), kind(), List.of(), mapper.createArrayNode(), 0, false,
                    mapper.createArrayNode());
        }
        try (Connection conn = StudioSourceSupport.openJdbcConnection(dataDir, jdbc)) {
            try { conn.setReadOnly(true); } catch (Exception ignored) { /* Driver may ignore readOnly hint. */ }
            DatabaseMetaData md = conn.getMetaData();
            String quote = md.getIdentifierQuoteString();
            String qualified = quoteIdentifier(target.path("schema").asText(""), quote)
                    + (target.path("schema").asText("").isBlank() ? "" : ".")
                    + quoteIdentifier(target.path("name").asText(""), quote);
            String sql = "SELECT * FROM " + qualified + " LIMIT " + limit;
            List<String> columns = new ArrayList<>();
            ArrayNode rows = mapper.createArrayNode();
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(10);
                try (ResultSet rs = st.executeQuery(sql)) {
                    ResultSetMetaData rsm = rs.getMetaData();
                    int colCount = rsm.getColumnCount();
                    for (int i = 1; i <= colCount; i++) {
                        columns.add(rsm.getColumnLabel(i));
                    }
                    while (rs.next()) {
                        ArrayNode row = rows.addArray();
                        for (int i = 1; i <= colCount; i++) {
                            Object val = rs.getObject(i);
                            if (val == null) row.addNull();
                            else row.add(val.toString());
                        }
                    }
                }
            }
            return new SourceSample(true, descriptor.id(), kind(), columns, rows, rows.size(), rows.size() >= limit,
                    mapper.createArrayNode());
        }
    }

    private Properties buildProperties(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials)
            throws Exception {
        ObjectNode cfg = descriptor.config();
        String url = cfg.path("jdbcUrl").asText("").strip();
        if (url.isBlank()) {
            throw new IllegalArgumentException("Configure jdbcUrl for this VKG source.");
        }
        if (url.startsWith("jdbc:duckdb:")) {
            String dbPath = url.substring("jdbc:duckdb:".length());
            if (!dbPath.isBlank() && !dbPath.equals(":memory:") && !Path.of(dbPath).isAbsolute()) {
                Path safe = StudioSourceSupport.projectLocalFile(projectRoot, dbPath);
                url = "jdbc:duckdb:" + safe.toString();
            }
        }
        Properties props = new Properties();
        props.setProperty("jdbc.url", url);
        String driver = cfg.path("driver").asText("");
        if (!driver.isBlank()) {
            String resolved = resolveDriverClass(driver);
            if (!resolved.isBlank()) {
                props.setProperty("jdbc.driver", resolved);
            }
        }
        String user = cfg.path("username").asText("");
        if (!user.isBlank()) {
            props.setProperty("jdbc.user", user);
        }
        if (credentials != null && credentials.present()) {
            props.setProperty("jdbc.password", credentials.secret());
        }
        return props;
    }

    private static String resolveDriverClass(String driver) {
        if (driver.contains(".")) return driver;
        switch (driver.toLowerCase(Locale.ROOT)) {
            case "duckdb": return "org.duckdb.DuckDBDriver";
            case "postgresql": return "org.postgresql.Driver";
            case "h2": return "org.h2.Driver";
            case "mysql": return "com.mysql.cj.jdbc.Driver";
            case "mariadb": return "org.mariadb.jdbc.Driver";
            case "sqlserver": return "com.microsoft.sqlserver.jdbc.SQLServerDriver";
            case "sqlite": return "org.sqlite.JDBC";
            default: return driver;
        }
    }

    private static String quoteIdentifier(String value, String quote) {
        if (value == null || value.isBlank()) return "";
        if (quote == null || quote.isBlank()) return value;
        return quote + value.replace(quote, quote + quote) + quote;
    }
}

package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Bundled DuckDB JDBC connector providing pushdown SUMMARIZE profiling and preview sampling. */
public final class DuckDbStructuredConnector implements DataSourceConnector {
    private static final int QUERY_TIMEOUT_SECONDS = 15;

    @Override public String adapterId() { return "duckdb-file"; }
    @Override public SourceKind kind() { return SourceKind.DUCKDB_STRUCTURED; }
    @Override public boolean supportsAdapter(String adapter) { return "duckdb-file".equals(adapter); }

    @Override
    public void validateConfig(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        resolveSafeFile(projectRoot, descriptor);
    }

    @Override
    public SourceHealth probe(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        long start = System.currentTimeMillis();
        Path file = resolveSafeFile(projectRoot, descriptor);
        String reader = readerExpression(file, descriptor);
        long rowCount = 0;
        int colCount = 0;
        try (Connection conn = openDuckDb()) {
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + reader)) {
                    if (rs.next()) rowCount = rs.getLong(1);
                }
                try (ResultSet rs = st.executeQuery("DESCRIBE SELECT * FROM " + reader)) {
                    while (rs.next()) colCount++;
                }
            }
        }
        ObjectNode metrics = mapper.createObjectNode()
                .put("rowCount", rowCount)
                .put("columnCount", colCount)
                .put("fileBytes", Files.size(file))
                .put("engine", "DuckDB JDBC");
        return new SourceHealth(true, "ready", System.currentTimeMillis() - start,
                "DuckDB profiled " + rowCount + " rows × " + colCount + " columns.", true, metrics);
    }

    @Override
    public SourceCatalog catalog(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        Path file = resolveSafeFile(projectRoot, descriptor);
        String reader = readerExpression(file, descriptor);
        ArrayNode items = mapper.createArrayNode();
        long rowCount = 0;
        try (Connection conn = openDuckDb(); Statement st = conn.createStatement()) {
            st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            try (ResultSet rs = st.executeQuery("SUMMARIZE SELECT * FROM " + reader)) {
                while (rs.next()) {
                    ObjectNode col = summarizeRow(mapper, rs);
                    if (col.has("count") && col.path("count").asLong() > rowCount) {
                        rowCount = col.path("count").asLong();
                    }
                    items.add(col);
                }
            }
        }
        ObjectNode metrics = mapper.createObjectNode()
                .put("rowCount", rowCount)
                .put("columnCount", items.size())
                .put("fileBytes", Files.size(file))
                .put("engine", "DuckDB 1.4.2 SQL Pushdown");
        return new SourceCatalog(true, descriptor.id(), kind(), adapterId(), true,
                "DuckDB SUMMARIZE: " + rowCount + " rows, " + items.size() + " columns.", items, metrics);
    }

    @Override
    public SourceSample sample(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials,
                               String itemName, int limit) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        Path file = resolveSafeFile(projectRoot, descriptor);
        String reader = readerExpression(file, descriptor);
        List<String> columns = new ArrayList<>();
        ArrayNode rows = mapper.createArrayNode();
        ArrayNode quality = mapper.createArrayNode();
        long totalRows = 0;
        try (Connection conn = openDuckDb(); Statement st = conn.createStatement()) {
            st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            try (ResultSet rs = st.executeQuery("SUMMARIZE SELECT * FROM " + reader)) {
                while (rs.next()) {
                    ObjectNode col = summarizeRow(mapper, rs);
                    if (col.has("count") && col.path("count").asLong() > totalRows) {
                        totalRows = col.path("count").asLong();
                    }
                    quality.add(col);
                }
            }
            try (ResultSet rs = st.executeQuery("SELECT * FROM " + reader + " LIMIT " + limit)) {
                ResultSetMetaData rsm = rs.getMetaData();
                int colCount = rsm.getColumnCount();
                for (int i = 1; i <= colCount; i++) {
                    columns.add(rsm.getColumnLabel(i));
                }
                while (rs.next()) {
                    ArrayNode row = rows.addArray();
                    for (int i = 1; i <= colCount; i++) {
                        Object value = rs.getObject(i);
                        if (value == null) row.addNull();
                        else row.add(value.toString());
                    }
                }
            }
        }
        return new SourceSample(true, descriptor.id(), kind(), columns, rows, totalRows,
                totalRows > rows.size(), quality);
    }

    private static Connection openDuckDb() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        Connection conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("SET autoinstall_known_extensions = false");
            st.execute("SET allow_community_extensions = false");
        } catch (SQLException ignored) {
            // Older builds or restricted configurations may reject optional settings.
        }
        return conn;
    }

    private static Path resolveSafeFile(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        String relPath = descriptor.config().path("path").asText("");
        if (relPath.isBlank()) {
            throw new IllegalArgumentException("Provide a project-relative path for the structured file source.");
        }
        Path file = StudioSourceSupport.projectLocalFile(projectRoot, relPath);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Structured data file not found: " + relPath);
        }
        Path real = file.toRealPath();
        if (!real.startsWith(projectRoot.toRealPath())) {
            throw new IllegalArgumentException("Structured data file escapes project directory.");
        }
        return real;
    }

    private static String readerExpression(Path file, SourceDescriptor descriptor) {
        String format = descriptor.config().path("format").asText("");
        if (format.isBlank()) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            int dot = name.lastIndexOf('.');
            format = dot >= 0 ? name.substring(dot + 1) : "csv";
        }
        format = format.toLowerCase(Locale.ROOT);
        String raw = file.toString();
        if (raw.indexOf('\0') >= 0 || raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid characters in structured file path.");
        }
        String escaped = "'" + raw.replace("'", "''") + "'";
        switch (format) {
            case "parquet":
                return "read_parquet(" + escaped + ")";
            case "json":
            case "jsonl":
            case "ndjson":
                return "read_json_auto(" + escaped + ")";
            case "tsv":
                return "read_csv_auto(" + escaped + ", delim='\\t')";
            case "csv":
            default: {
                String delim = descriptor.config().path("delimiter").asText("");
                if (!delim.isEmpty() && delim.length() == 1 && delim.charAt(0) != '\0' && delim.charAt(0) != '\'') {
                    return "read_csv_auto(" + escaped + ", delim='" + delim + "')";
                }
                return "read_csv_auto(" + escaped + ")";
            }
        }
    }

    private static ObjectNode summarizeRow(ObjectMapper mapper, ResultSet rs) throws SQLException {
        ObjectNode node = mapper.createObjectNode();
        node.put("columnName", stringVal(rs, "column_name"));
        node.put("columnType", stringVal(rs, "column_type"));
        node.put("min", stringVal(rs, "min"));
        node.put("max", stringVal(rs, "max"));
        node.put("approxUnique", longVal(rs, "approx_unique"));
        putNullableString(node, "avg", rs, "avg");
        putNullableString(node, "std", rs, "std");
        putNullableString(node, "q25", rs, "q25");
        putNullableString(node, "q50", rs, "q50");
        putNullableString(node, "q75", rs, "q75");
        node.put("count", longVal(rs, "count"));
        double nullPct = doubleVal(rs, "null_percentage");
        node.put("nullPercentage", Math.round(nullPct * 100.0) / 100.0);
        return node;
    }

    private static String stringVal(ResultSet rs, String col) throws SQLException {
        Object val = rs.getObject(col);
        return val == null ? "" : val.toString();
    }

    private static void putNullableString(ObjectNode target, String key, ResultSet rs, String col) throws SQLException {
        Object val = rs.getObject(col);
        if (val == null) target.putNull(key);
        else target.put(key, val.toString());
    }

    private static long longVal(ResultSet rs, String col) throws SQLException {
        Object val = rs.getObject(col);
        if (val instanceof Number) return ((Number) val).longValue();
        try { return val == null ? 0L : Long.parseLong(val.toString()); }
        catch (NumberFormatException ignored) { return 0L; }
    }

    private static double doubleVal(ResultSet rs, String col) throws SQLException {
        Object val = rs.getObject(col);
        if (val instanceof Number) return ((Number) val).doubleValue();
        try { return val == null ? 0.0 : Double.parseDouble(val.toString()); }
        catch (NumberFormatException ignored) { return 0.0; }
    }
}

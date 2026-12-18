package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioTableImport {
    private static final String BASE = "https://dyontop.org/studio/generated/";
    private static final Set<String> SYSTEM_SCHEMAS = Set.of("information_schema", "pg_catalog", "pg_toast", "sys");
    private static final List<String> TITLE_COLUMNS = List.of("display_name", "title", "name", "label");
    private static final Set<Integer> TEXT_TYPES = Set.of(Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
            Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR);
    private static final Pattern SLOT = Pattern.compile("\\{([^{}]+)}");

    private StudioTableImport() {}

    static ObjectNode tables(StudioRuntime runtime, Properties jdbc) throws Exception {
        var result = JSON.createObjectNode().put("ok", true);
        var tables = result.putArray("tables");
        try (var connection = connect(runtime, jdbc)) {
            var metadata = connection.getMetaData();
            try (var rows = metadata.getTables(connection.getCatalog(), null, "%", new String[]{"TABLE", "BASE TABLE"})) {
                while (rows.next()) {
                    String type = rows.getString("TABLE_TYPE");
                    if (!"TABLE".equals(type) && !"BASE TABLE".equals(type)) continue;
                    String catalog = rows.getString("TABLE_CAT");
                    String schema = rows.getString("TABLE_SCHEM");
                    if (schema != null && SYSTEM_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT))) continue;
                    String name = rows.getString("TABLE_NAME");
                    tables.addObject().put("catalog", catalog).put("schema", schema).put("name", name)
                            .put("display", schema == null || schema.isBlank() ? name : schema + "." + name);
                }
            }
        }
        return result;
    }

    static ObjectNode mapping(StudioRuntime runtime, Properties jdbc, JsonNode table, String requestedClass,
                              String requestedTemplate) throws Exception {
        String catalog = table.path("catalog").asText(null);
        String schema = table.path("schema").asText(null);
        String name = table.path("name").asText();
        String namespace = BASE + encode(table.path("display").asText());
        String classIri = requestedClass.isBlank() ? namespace : requestedClass;
        validateIri(classIri);
        try (var connection = connect(runtime, jdbc)) {
            var metadata = connection.getMetaData();
            var primaryKey = new TreeMap<Integer, String>();
            try (var rows = metadata.getPrimaryKeys(catalog, schema, name)) {
                while (rows.next()) primaryKey.put(rows.getInt("KEY_SEQ"), rows.getString("COLUMN_NAME"));
            }
            if (primaryKey.isEmpty()) throw new IllegalArgumentException("Choose a table with a declared primary key.");
            Map<String, String> columns = new LinkedHashMap<>();
            Set<String> textColumns = new HashSet<>();
            try (var rows = metadata.getColumns(catalog, escaped(metadata, schema), escaped(metadata, name), "%")) {
                while (rows.next()) {
                    if (!name.equals(rows.getString("TABLE_NAME"))) continue;
                    String column = rows.getString("COLUMN_NAME");
                    columns.put(column, "studio_c" + columns.size());
                    if (TEXT_TYPES.contains(rows.getInt("DATA_TYPE"))) textColumns.add(column);
                }
            }
            if (!columns.keySet().containsAll(primaryKey.values())) {
                throw new IllegalArgumentException("The driver did not return metadata for every primary-key column.");
            }
            String template = requestedTemplate;
            if (template.isBlank()) {
                // The default uses generated column aliases so arbitrary identifier characters are safe.
                var slots = new ArrayList<String>();
                for (String key : primaryKey.values()) slots.add("{" + columns.get(key) + "}");
                template = namespace + "/row/" + String.join("/", slots);
            } else {
                template = mapTemplate(template, columns, new HashSet<>(primaryKey.values()));
            }
            validateIri(SLOT.matcher(template).replaceAll("identifier"));
            var prefixes = new StringBuilder("[PrefixDeclaration]\n\n[MappingDeclaration] @collection [[\nmappingId\tStudioTable\n");
            var target = new StringBuilder("target\t<").append(template).append("> a <").append(classIri).append('>');
            for (String candidate : TITLE_COLUMNS) {
                String labelColumn = uniqueColumn(textColumns, candidate);
                if (labelColumn == null) continue;
                target.append(" ; <http://www.w3.org/2000/01/rdf-schema#label> {").append(columns.get(labelColumn)).append('}');
                break;
            }
            var ontology = new StringBuilder("@prefix owl: <http://www.w3.org/2002/07/owl#> .\n")
                    .append('<').append(classIri).append("> a owl:Class .\n");
            var projections = new ArrayList<String>();
            for (Map.Entry<String, String> column : columns.entrySet()) {
                String property = namespace + "/property/" + encode(column.getKey());
                ontology.append('<').append(property).append("> a owl:DatatypeProperty .\n");
                target.append(" ; <").append(property).append("> {").append(column.getValue()).append('}');
                projections.add(identifier(metadata, column.getKey()) + " AS " + identifier(metadata, column.getValue()));
            }
            var qualified = new ArrayList<String>();
            if (schema != null && !schema.isBlank() && metadata.supportsSchemasInDataManipulation()) {
                qualified.add(identifier(metadata, schema));
            }
            qualified.add(identifier(metadata, name));
            String relation = String.join(".", qualified);
            if (catalog != null && !catalog.isBlank() && metadata.supportsCatalogsInDataManipulation()) {
                String delimiter = metadata.getCatalogSeparator();
                String quotedCatalog = identifier(metadata, catalog);
                relation = metadata.isCatalogAtStart() ? quotedCatalog + delimiter + relation
                        : relation + delimiter + quotedCatalog;
            }
            String mapping = prefixes.append(target).append(" .\nsource\tSELECT ")
                    .append(String.join(", ", projections)).append(" FROM ").append(relation).append("\n]]\n").toString();
            return JSON.createObjectNode().put("ok", true).put("ontology", ontology.toString()).put("mapping", mapping);
        }
    }

    private static String mapTemplate(String template, Map<String, String> columns, Set<String> primaryKey) {
        Matcher matcher = SLOT.matcher(template);
        var resolved = new LinkedHashMap<String, String>();
        while (matcher.find()) {
            String column = matcher.group(1);
            if (columns.containsKey(column)) resolved.put(column, column);
            else if (column.equals("tenant")) {
                String tenantColumn = uniqueColumn(columns.keySet(), "tenant_id");
                if (tenantColumn != null) resolved.put(column, tenantColumn);
            }
        }
        var unmatched = new HashSet<>(primaryKey);
        unmatched.removeAll(resolved.values());
        if (unmatched.size() == 1) resolved.putIfAbsent("key", unmatched.iterator().next());
        matcher.reset();
        var used = new HashSet<String>();
        var normalized = new StringBuffer();
        while (matcher.find()) {
            String column = resolved.get(matcher.group(1));
            if (column == null) throw new IllegalArgumentException("Replace " + matcher.group()
                    + " in the row IRI template with the exact database column name in braces.");
            used.add(column);
            matcher.appendReplacement(normalized, Matcher.quoteReplacement("{" + columns.get(column) + "}"));
        }
        if (!used.containsAll(primaryKey)) {
            throw new IllegalArgumentException("The row IRI template must include every primary-key column: " + String.join(", ", primaryKey));
        }
        return matcher.appendTail(normalized).toString();
    }

    private static String uniqueColumn(Set<String> columns, String candidate) {
        String found = null;
        for (String column : columns) {
            if (!column.equalsIgnoreCase(candidate)) continue;
            if (found != null) return null;
            found = column;
        }
        return found;
    }

    private static String escaped(DatabaseMetaData metadata, String value) throws SQLException {
        if (value == null) return null;
        String escape = metadata.getSearchStringEscape();
        if (escape == null || escape.isEmpty()) return value;
        return value.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%");
    }

    private static String identifier(DatabaseMetaData metadata, String value) throws SQLException {
        String quote = metadata.getIdentifierQuoteString();
        if (quote == null || quote.isBlank()) {
            if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("The JDBC driver cannot quote this database identifier.");
            }
            return value;
        }
        return quote + value.replace(quote, quote + quote) + quote;
    }

    private static Connection connect(StudioRuntime runtime, Properties jdbc) throws Exception {
        var current = Thread.currentThread();
        var previous = current.getContextClassLoader();
        try {
            var loader = runtime.prepareDriver(jdbc);
            current.setContextClassLoader(loader);
            String driver = jdbc.getProperty("jdbc.driver", "");
            if (!driver.isBlank()) Class.forName(driver, true, loader);
            return DriverManager.getConnection(jdbc.getProperty("jdbc.url"), jdbc.getProperty("jdbc.user"),
                    jdbc.getProperty("jdbc.password"));
        } finally {
            current.setContextClassLoader(previous);
        }
    }

    private static void validateIri(String value) {
        if (!URI.create(value).isAbsolute() || value.indexOf('\'') >= 0) {
            throw new IllegalArgumentException("Use an absolute IRI for the class and row template.");
        }
    }

    private static String encode(String value) {
        var encoded = new StringBuilder();
        for (byte octet : value.getBytes(StandardCharsets.UTF_8)) {
            int character = Byte.toUnsignedInt(octet);
            if (character >= 'A' && character <= 'Z' || character >= 'a' && character <= 'z'
                    || character >= '0' && character <= '9' || "-._~".indexOf(character) >= 0) {
                encoded.append((char) character);
            } else {
                encoded.append(String.format(Locale.ROOT, "%%%02X", character));
            }
        }
        return encoded.toString();
    }
}

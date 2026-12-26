package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.rio.helpers.NTriplesUtil;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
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
        try (var connection = connect(runtime, jdbc)) {
            var tableMap = readTable(connection.getMetaData(), table, requestedClass, requestedTemplate);
            String mapping = "[PrefixDeclaration]\n\n[MappingDeclaration] @collection [[\n"
                    + mappingRule("StudioTable", tableMap.path("target").asText(), tableMap.path("source").asText()) + "]]\n";
            return JSON.createObjectNode().put("ok", true).put("classIri", tableMap.path("classIri").asText())
                    .put("ontology", tableMap.path("ontology").asText()).put("mapping", mapping);
        }
    }

    private static ObjectNode readTable(DatabaseMetaData metadata, JsonNode table, String requestedClass,
                                        String requestedTemplate) throws SQLException {
        String catalog = table.path("catalog").asText(null);
        String schema = table.path("schema").asText(null);
        String name = table.path("name").asText();
        String namespace = BASE + encode(table.path("display").asText());
        String classIri = requestedClass.isBlank() ? namespace : requestedClass;
        validateIri(classIri);
        var primaryKey = new TreeMap<Integer, String>();
        try (var rows = metadata.getPrimaryKeys(catalog, schema, name)) {
            while (rows.next()) primaryKey.put(rows.getInt("KEY_SEQ"), rows.getString("COLUMN_NAME"));
        }
        if (primaryKey.isEmpty()) throw new IllegalArgumentException("Choose a table with a declared primary key.");
        Map<String, String> columns = new LinkedHashMap<>();
        Set<String> textColumns = new HashSet<>();
        var columnTypes = JSON.createObjectNode();
        try (var rows = metadata.getColumns(catalog, escaped(metadata, schema), escaped(metadata, name), "%")) {
            while (rows.next()) {
                if (!name.equals(rows.getString("TABLE_NAME"))) continue;
                String column = rows.getString("COLUMN_NAME");
                columns.put(column, "studio_c" + columns.size());
                int type = rows.getInt("DATA_TYPE");
                columnTypes.put(column, type);
                if (TEXT_TYPES.contains(type)) textColumns.add(column);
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
        var target = new StringBuilder("<").append(template).append("> a <").append(classIri).append('>');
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
        var result = JSON.createObjectNode().put("classIri", classIri).put("ontology", ontology.toString())
                .put("namespace", namespace).put("template", template).put("relation", relation)
                .put("target", target.append(" .").toString())
                .put("source", "SELECT " + String.join(", ", projections) + " FROM " + relation);
        var keys = result.putObject("keys");
        primaryKey.values().forEach(key -> keys.put(key, columns.get(key)));
        result.set("columnTypes", columnTypes);
        return result;
    }

    static ObjectNode actionTable(StudioRuntime runtime, Properties jdbc, JsonNode table) throws Exception {
        try (var connection = connect(runtime, jdbc)) {
            var metadata = connection.getMetaData();
            if (!"PostgreSQL".equals(metadata.getDatabaseProductName())) {
                throw new IllegalArgumentException("Action status transitions require a PostgreSQL table.");
            }
            String qualified = table.path("schema").asText() + "." + table.path("name").asText();
            if (!qualified.matches("[a-z_][a-z_0-9]{0,62}\\.[a-z_][a-z_0-9]{0,62}")) {
                throw new IllegalArgumentException("Choose a schema-qualified table with lowercase PostgreSQL identifiers.");
            }
            var description = readTable(metadata, table, "", "");
            var keys = description.path("keys");
            if (keys.size() != 2) throw new IllegalArgumentException("Choose a table with a tenant and an object key as its primary key.");
            var result = JSON.createObjectNode().put("table", qualified)
                    .put("classIri", description.path("classIri").asText())
                    .put("template", description.path("template").asText());
            result.set("columnTypes", description.get("columnTypes"));
            var primary = result.putArray("primaryKey");
            keys.fieldNames().forEachRemaining(primary::add);
            return result;
        }
    }

    static ObjectNode describeTable(StudioRuntime runtime, Properties jdbc, JsonNode table) throws Exception {
        var result = JSON.createObjectNode().put("ok", true).put("table", table.path("display").asText());
        String catalog = table.path("catalog").asText(null);
        String schema = table.path("schema").asText(null);
        String name = table.path("name").asText();
        try (var connection = connect(runtime, jdbc)) {
            var metadata = connection.getMetaData();
            var columns = result.putArray("columns");
            try (var rows = metadata.getColumns(catalog, escaped(metadata, schema), escaped(metadata, name), "%")) {
                while (rows.next()) {
                    if (!name.equals(rows.getString("TABLE_NAME"))) continue;
                    columns.addObject().put("name", rows.getString("COLUMN_NAME")).put("jdbcType", rows.getInt("DATA_TYPE"))
                            .put("typeName", rows.getString("TYPE_NAME"));
                }
            }
            var keys = new TreeMap<Integer, String>();
            try (var rows = metadata.getPrimaryKeys(catalog, schema, name)) {
                while (rows.next()) keys.put(rows.getInt("KEY_SEQ"), rows.getString("COLUMN_NAME"));
            }
            var primary = result.putArray("primaryKey");
            keys.values().forEach(primary::add);
            var links = result.putArray("foreignKeys");
            try (var rows = metadata.getImportedKeys(catalog, schema, name)) {
                while (rows.next()) links.addObject().put("name", rows.getString("FK_NAME"))
                        .put("column", rows.getString("FKCOLUMN_NAME")).put("targetSchema", rows.getString("PKTABLE_SCHEM"))
                        .put("targetTable", rows.getString("PKTABLE_NAME")).put("targetColumn", rows.getString("PKCOLUMN_NAME"));
            } catch (SQLFeatureNotSupportedException ignored) {
                // Some embedded JDBC drivers (such as DuckDB) do not implement getImportedKeys.
            }
        }
        return result;
    }

    static ObjectNode graphMapping(StudioRuntime runtime, Properties jdbc, List<JsonNode> tables, JsonNode primary,
                                   String actionClass, String actionTemplate) throws Exception {
        if (tables.isEmpty() || tables.size() > 8 || !tables.contains(primary)) {
            throw new IllegalArgumentException("Select one to eight tables, including the primary business table");
        }
        var objects = new LinkedHashMap<List<String>, ObjectNode>();
        var ontology = new StringBuilder("@prefix owl: <http://www.w3.org/2002/07/owl#> .\n")
                .append("@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n");
        var mapping = new StringBuilder("[PrefixDeclaration]\n\n[MappingDeclaration] @collection [[\n");
        int links = 0;
        try (var connection = connect(runtime, jdbc)) {
            var metadata = connection.getMetaData();
            for (var table : tables) {
                var primaryTable = primary.equals(table);
                var object = readTable(metadata, table, primaryTable ? actionClass : "", primaryTable ? actionTemplate : "");
                var id = tableId(table.path("catalog").asText(null), table.path("schema").asText(null), table.path("name").asText());
                objects.put(id, object);
                ontology.append(object.path("ontology").asText()).append('<').append(object.path("classIri").asText())
                        .append("> rdfs:label ").append(literal(StudioObjectReader.humanize(id.get(2)))).append(" .\n");
                mapping.append(mappingRule("StudioTable" + objects.size(), object.path("target").asText(), object.path("source").asText()));
            }
            for (var entry : objects.entrySet()) {
                var id = entry.getKey();
                var source = entry.getValue();
                var joins = new LinkedHashMap<List<String>, Map<String, String>>();
                try (var rows = metadata.getImportedKeys(id.get(0).isEmpty() ? null : id.get(0),
                        id.get(1).isEmpty() ? null : id.get(1), id.get(2))) {
                    while (rows.next()) {
                        String name = rows.getString("FK_NAME");
                        if (name == null) continue;
                        var destination = tableId(rows.getString("PKTABLE_CAT"), rows.getString("PKTABLE_SCHEM"), rows.getString("PKTABLE_NAME"));
                        if (!objects.containsKey(destination)) continue;
                        var key = List.of(destination.get(0), destination.get(1), destination.get(2), name);
                        joins.computeIfAbsent(key, ignored -> new LinkedHashMap<>())
                                .put(rows.getString("PKCOLUMN_NAME"), rows.getString("FKCOLUMN_NAME"));
                    }
                }
                for (var foreignKey : joins.entrySet()) {
                    var key = foreignKey.getKey();
                    var target = objects.get(key.subList(0, 3));
                    var keys = new HashSet<String>();
                    target.path("keys").fieldNames().forEachRemaining(keys::add);
                    if (!keys.equals(foreignKey.getValue().keySet())) continue;
                    var projections = new ArrayList<String>();
                    String from = projectIdentity(metadata, source, "src", projections);
                    String to = projectIdentity(metadata, target, "dst", projections);
                    var clauses = new ArrayList<String>();
                    for (var columns : foreignKey.getValue().entrySet()) {
                        clauses.add("src." + identifier(metadata, columns.getValue()) + " = dst." + identifier(metadata, columns.getKey()));
                    }
                    String predicate = source.path("namespace").asText() + "/link/" + encode(key.get(3));
                    ontology.append('<').append(predicate).append("> a owl:ObjectProperty ; rdfs:domain <")
                            .append(source.path("classIri").asText()).append("> ; rdfs:range <")
                            .append(target.path("classIri").asText()).append("> ; rdfs:label ")
                            .append(literal(StudioObjectReader.humanize(key.get(3)))).append(" .\n");
                    String select = "SELECT " + String.join(", ", projections) + " FROM " + source.path("relation").asText()
                            + " src JOIN " + target.path("relation").asText() + " dst ON " + String.join(" AND ", clauses);
                    mapping.append(mappingRule("StudioLink" + ++links, "<" + from + "> <" + predicate + "> <" + to + "> .", select));
                }
            }
        }
        var root = objects.get(tableId(primary.path("catalog").asText(null), primary.path("schema").asText(null), primary.path("name").asText()));
        return JSON.createObjectNode().put("ok", true).put("classIri", root.path("classIri").asText())
                .put("links", links).put("ontology", ontology.toString()).put("mapping", mapping.append("]]\n").toString());
    }

    private static List<String> tableId(String catalog, String schema, String name) {
        return List.of(catalog == null ? "" : catalog, schema == null ? "" : schema, name);
    }

    private static String projectIdentity(DatabaseMetaData metadata, ObjectNode table, String alias, List<String> projections)
            throws SQLException {
        var keys = table.path("keys").fields();
        while (keys.hasNext()) {
            var key = keys.next();
            projections.add(alias + "." + identifier(metadata, key.getKey()) + " AS "
                    + identifier(metadata, alias + "_" + key.getValue().asText()));
        }
        return SLOT.matcher(table.path("template").asText()).replaceAll("{" + alias + "_$1}");
    }

    private static String literal(String value) {
        return NTriplesUtil.toNTriplesString(SimpleValueFactory.getInstance().createLiteral(value));
    }

    private static String mappingRule(String id, String target, String select) {
        return "mappingId\t" + id + "\ntarget\t" + target + "\nsource\t" + select + "\n\n";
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

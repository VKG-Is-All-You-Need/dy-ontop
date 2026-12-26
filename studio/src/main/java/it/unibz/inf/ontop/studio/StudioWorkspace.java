package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class StudioWorkspace {
    static final int MAX_BYTES = 1024 * 1024;
    private static final String POSTGRES = "action/examples/orders/";
    private static final String DUCKDB = "examples/orders-duckdb/";
    private static final String RUNTIME = "action/runtime/src/main/resources/it/unibz/inf/ontop/action/";
    private static final String R2RML_FILE = "orders.r2rml.ttl";
    private static final String BUSINESS_FILE = "business.json";
    private static final List<List<String>> FILES = List.of(
            List.of("ontology", "orders.ttl", DUCKDB), List.of("mapping", "orders.obda", DUCKDB),
            List.of("jdbc", "orders.properties", DUCKDB), List.of("definitions", "order-actions.ttl", RUNTIME),
            List.of("writes", "order-actions.yaml", RUNTIME), List.of("workflows", "workflows.yaml", POSTGRES),
            List.of("server", "server.properties", POSTGRES), List.of("query", "orders.rq", DUCKDB),
            List.of("facts", "facts.nq", ""), List.of("lenses", "lenses.json", ""),
            List.of("shapes", "shapes.ttl", ""),
            List.of("functions", "functions.json", ""));

    private final Map<String, String> documents;
    private final String format;
    private final ObjectNode business;

    private StudioWorkspace(Map<String, String> documents, String format, ObjectNode business) {
        this.documents = documents;
        this.format = format;
        this.business = business;
    }

    static ObjectNode sample(Path bundle) throws IOException {
        var response = StudioRuntime.JSON.createObjectNode().put("format", "obda");
        var documents = response.putObject("documents");
        for (var file : FILES) {
            if (file.get(2).isEmpty()) continue;
            String content = Files.readString(bundle.resolve(file.get(2) + file.get(1)));
            if (file.get(0).equals("server")) content = content.replace("../../runtime/src/main/resources/it/unibz/inf/ontop/action/", "");
            documents.put(file.get(0), content);
        }
        return response;
    }

    static StudioWorkspace read(JsonNode payload) {
        var input = payload.path("documents");
        if (!input.isObject()) throw new IllegalArgumentException("A workspace needs a documents object");
        var documents = new LinkedHashMap<String, String>();
        for (var file : FILES) {
            String key = file.get(0);
            var value = input.path(key);
            if (!value.isMissingNode() && !value.isTextual()) throw new IllegalArgumentException("Invalid text for " + file.get(1));
            documents.put(key, value.asText(""));
        }
        String format = payload.path("format").asText("obda");
        if (!format.equals("obda") && !format.equals("r2rml")) throw new IllegalArgumentException("Choose OBDA or R2RML");
        return new StudioWorkspace(documents, format,
                payload.has("business") ? StudioProject.cleanSettings(payload.path("business")) : null);
    }

    static ObjectNode openArchive(Path file) throws IOException {
        try (var stream = Files.newInputStream(file)) {
            return readArchive(stream.readNBytes(MAX_BYTES + 1));
        }
    }

    static ObjectNode readArchive(byte[] archive) throws IOException {
        if (archive.length > MAX_BYTES) throw new IllegalArgumentException("The workspace exceeds 1 MiB");
        var response = StudioRuntime.JSON.createObjectNode().put("format", "obda");
        var documents = response.putObject("documents");
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            int remaining = MAX_BYTES;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                byte[] bytes = zip.readNBytes(remaining + 1);
                if (bytes.length > remaining) throw new IllegalArgumentException("The workspace text exceeds 1 MiB");
                remaining -= bytes.length;
                if (name.equals(BUSINESS_FILE)) {
                    if (response.has("business")) throw new IllegalArgumentException("Duplicate business workspace settings");
                    if (bytes.length > 16 * 1024) throw new IllegalArgumentException("The business workspace settings exceed 16 KiB");
                    response.set("business", StudioProject.cleanSettings(StudioRuntime.JSON.readTree(bytes)));
                    continue;
                }
                boolean r2rml = name.equals(R2RML_FILE);
                String key = r2rml ? "mapping" : FILES.stream().filter(file -> file.get(1).equals(name))
                        .map(file -> file.get(0)).findFirst().orElseThrow(() ->
                                new IllegalArgumentException("Open a ZIP exported from Studio"));
                if (documents.has(key)) throw new IllegalArgumentException("Duplicate workspace document " + key);
                String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                documents.put(key, content);
                if (r2rml) response.put("format", "r2rml");
            }
        }
        if (documents.isEmpty()) throw new IllegalArgumentException("This ZIP has no Studio documents");
        return response;
    }

    String get(String key) { return documents.get(key); }

    boolean has(String key) { return !get(key).isBlank(); }

    String require(String key) {
        if (!has(key)) throw new IllegalArgumentException("Supply the " + key + " document");
        return get(key);
    }

    StringReader reader(String key) { return new StringReader(require(key)); }

    ByteArrayInputStream bytes(String key) {
        return new ByteArrayInputStream(require(key).getBytes(StandardCharsets.UTF_8));
    }

    Properties properties(String key) throws IOException {
        var properties = new Properties();
        try (var input = new StringReader(get(key))) {
            properties.load(input);
        }
        return properties;
    }

    boolean isR2rml() { return format.equals("r2rml"); }

    byte[] archive() throws IOException {
        var output = new ByteArrayOutputStream();
        var settings = business == null ? null : business.deepCopy();
        try (var zip = new ZipOutputStream(output)) {
            for (var file : FILES) {
                String key = file.get(0);
                if (!has(key)) continue;
                String name = key.equals("mapping") && isR2rml() ? R2RML_FILE : file.get(1);
                zip.putNextEntry(new ZipEntry(name));
                String content = settings != null && key.equals("jdbc") ? StudioProject.jdbcForArchive(get(key), settings) : get(key);
                zip.write(content.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            if (settings != null) {
                zip.putNextEntry(new ZipEntry(BUSINESS_FILE));
                zip.write(StudioRuntime.JSON.writeValueAsBytes(settings));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}

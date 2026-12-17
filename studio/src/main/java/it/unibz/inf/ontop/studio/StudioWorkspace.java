package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class StudioWorkspace {
    private static final String POSTGRES = "action/examples/orders/";
    private static final String DUCKDB = "examples/orders-duckdb/";
    private static final String RUNTIME = "action/runtime/src/main/resources/it/unibz/inf/ontop/action/";
    private static final List<List<String>> FILES = List.of(
            List.of("ontology", "orders.ttl", DUCKDB), List.of("mapping", "orders.obda", DUCKDB),
            List.of("jdbc", "orders.properties", DUCKDB), List.of("definitions", "order-actions.ttl", RUNTIME),
            List.of("writes", "order-actions.yaml", RUNTIME), List.of("workflows", "workflows.yaml", POSTGRES),
            List.of("server", "server.properties", POSTGRES), List.of("query", "orders.rq", DUCKDB));

    private final Map<String, String> documents;
    private final String format;

    private StudioWorkspace(Map<String, String> documents, String format) {
        this.documents = documents;
        this.format = format;
    }

    static ObjectNode sample(Path bundle) throws IOException {
        var response = StudioServer.JSON.createObjectNode().put("format", "obda");
        var documents = response.putObject("documents");
        for (var file : FILES) {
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
        return new StudioWorkspace(documents, format);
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
        try (var zip = new ZipOutputStream(output)) {
            for (var file : FILES) {
                String key = file.get(0);
                if (!has(key)) continue;
                String name = key.equals("mapping") && isR2rml() ? "orders.r2rml.ttl" : file.get(1);
                zip.putNextEntry(new ZipEntry(name));
                zip.write(get(key).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}

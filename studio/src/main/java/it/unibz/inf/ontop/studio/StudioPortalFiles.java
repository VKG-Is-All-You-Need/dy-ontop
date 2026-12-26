package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Materializes the existing workspace for the file-based Ontop endpoint launcher. */
final class StudioPortalFiles {
    private StudioPortalFiles() {}

    static ObjectNode prepare(JsonNode draft, Path destination) throws IOException {
        Path folder = StudioAgentProject.root(destination);
        try (var contents = Files.list(folder)) {
            if (contents.findAny().isPresent()) {
                throw new IllegalArgumentException("Choose an empty directory for the query portal.");
            }
        }
        var workspace = StudioWorkspace.read(draft);
        var connection = workspace.properties("jdbc");
        if (connection.getProperty("jdbc.url", "").isBlank()) {
            throw new IllegalArgumentException("Configure the workspace database first.");
        }
        connection.remove("jdbc.initScript");
        connection.setProperty("ontop.queryLogging", "false");
        if (workspace.has("facts")) connection.putIfAbsent("ontop.queryOntologyAnnotation", "true");
        var result = StudioRuntime.JSON.createObjectNode().put("ok", true);
        var mapping = folder.resolve(workspace.isR2rml() ? "mapping.ttl" : "mapping.obda");
        Files.writeString(mapping, workspace.require("mapping"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        result.put("mapping", mapping.toString());
        var properties = folder.resolve("database.properties");
        try (var output = Files.newOutputStream(properties, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            connection.store(output, null);
        }
        result.put("properties", properties.toString());
        if (workspace.has("ontology")) {
            var ontology = folder.resolve("ontology.ttl");
            Files.writeString(ontology, workspace.get("ontology"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            result.put("ontology", ontology.toString());
        }
        if (workspace.has("lenses")) {
            var lenses = folder.resolve("lenses.json");
            Files.writeString(lenses, workspace.get("lenses"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            result.put("lenses", lenses.toString());
        }
        if (workspace.has("facts")) {
            var facts = folder.resolve("facts.nq");
            Files.writeString(facts, workspace.get("facts"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            result.put("facts", facts.toString());
        }
        return result;
    }
}

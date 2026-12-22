package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioProjectOntologyTest {
    @Rule public TemporaryFolder projects = new TemporaryFolder();

    @Test
    public void opensEachProjectsOwnSourcesAndGuardsEditsAgainstStaleConfiguration() throws Exception {
        Path first = projects.newFolder("first").toPath();
        Path second = projects.newFolder("second").toPath();
        Files.writeString(first.resolve("model.ttl"), "first model");
        Files.writeString(second.resolve("model.ttl"), "second model");
        var manifest = JSON.createObjectNode().put("schemaVersion", 1);
        manifest.putObject("files").put("ontology", "model.ttl");
        ObjectNode setup = command("save").put("revision", "").set("config", manifest);
        var firstConfig = StudioProjectOntology.command(first, setup);
        StudioProjectOntology.command(second, setup);
        var firstFile = StudioProjectOntology.command(first, command("read-file").put("role", "ontology"));
        assertEquals("first model", firstFile.path("content").asText());
        assertEquals("second model", StudioProjectOntology.open(second).draft().path("documents").path("ontology").asText());

        var edit = command("save-file").put("role", "ontology").put("content", "changed model")
                .put("revision", firstFile.path("revision").asText())
                .put("configRevision", firstConfig.path("revision").asText());
        StudioProjectOntology.command(first, edit);
        assertEquals("changed model", StudioProjectOntology.open(first).draft().path("documents").path("ontology").asText());
        assertEquals("second model", Files.readString(second.resolve("model.ttl")));
        assertThrows(IOException.class, () -> StudioProjectOntology.command(first, edit.put("content", "stale edit")));
        assertThrows(IOException.class, () -> StudioProjectOntology.command(first, setup));

        manifest.withObjectProperty("files").put("ontology", "../second/model.ttl");
        assertThrows(IllegalArgumentException.class, () -> StudioProjectOntology.command(first,
                setup.put("revision", firstConfig.path("revision").asText())));
    }

    @Test
    public void overlaysZipDocumentsAndUsesProjectPathsInActionDeployment() throws Exception {
        Path root = projects.newFolder("workspace").toPath();
        var draft = JSON.createObjectNode().put("format", "obda");
        draft.putObject("documents").put("ontology", "archived ontology").put("query", "ASK {}");
        Files.write(root.resolve("workspace.zip"), StudioWorkspace.read(draft).archive());
        assertEquals("ASK {}", StudioProjectOntology.open(root).draft().path("documents").path("query").asText());

        Path configs = Files.createDirectory(root.resolve("configs"));
        Files.writeString(configs.resolve("server.properties"), "identities.file=callers.properties\n");
        Files.writeString(root.resolve("model.ttl"), "project ontology");
        Files.writeString(root.resolve("write.yaml"), "mappings: []");
        var manifest = JSON.createObjectNode().put("schemaVersion", 1).put("workspace", "workspace.zip");
        manifest.putObject("files").put("ontology", "model.ttl").put("writes", "write.yaml")
                .put("server", "configs/server.properties");
        StudioProjectOntology.command(root, command("save").put("revision", "").set("config", manifest));
        var current = StudioProjectOntology.open(root).draft();
        assertEquals("project ontology", current.path("documents").path("ontology").asText());
        assertEquals("ASK {}", current.path("documents").path("query").asText());

        Path runtime = projects.newFolder("runtime").toPath();
        var deployment = StudioProjectOntology.command(root, command("prepare-deployment").put("directory", runtime.toString()));
        var properties = new Properties();
        try (var input = Files.newInputStream(Path.of(deployment.path("deployment").asText()))) {
            properties.load(input);
        }
        assertEquals(root.resolve("model.ttl").toRealPath().toString(), properties.getProperty("ontology.file"));
        assertEquals(root.resolve("write.yaml").toRealPath().toString(), properties.getProperty("action-mappings.file"));
        assertEquals(configs.toRealPath().resolve("callers.properties").toString(), properties.getProperty("identities.file"));
    }

    private static ObjectNode command(String operation) {
        return JSON.createObjectNode().put("operation", operation);
    }
}

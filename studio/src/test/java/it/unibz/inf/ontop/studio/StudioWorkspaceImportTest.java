package it.unibz.inf.ontop.studio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.Assume;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioWorkspaceImportTest {
    @Rule public TemporaryFolder folders = new TemporaryFolder();

    @Test
    public void recognizesComponentsAndOmitsConnectionSecretsFromArtifacts() throws Exception {
        Path folder = folders.newFolder().toPath();
        Files.writeString(folder.resolve("domain.owl"), "<urn:booking> a <http://www.w3.org/2002/07/owl#Class> .");
        Files.writeString(folder.resolve("virtual.ttl"), "@prefix rr: <http://www.w3.org/ns/r2rml#> .");
        Files.writeString(folder.resolve("database.properties"),
                "jdbc.url=jdbc:postgresql://localhost/db\njdbc.password=fixture-password\njdbc.initScript=do-not-run");
        Files.writeString(folder.resolve("workflows.yml"), "actionTypes:\n  approve: {}\n");
        Files.writeString(folder.resolve("action-map.yml"), "mappings:\n  - actionIri: urn:approve\n");
        Files.writeString(folder.resolve("business.json"),
                "{\"classIri\":\"urn:booking\",\"readOnly\":true,\"name\":\"Bookings\"}");
        var plan = StudioWorkspaceImport.inspect(folder, JSON.createObjectNode());
        var preview = plan.preview();
        assertEquals("mapped", preview.path("mode").asText());
        assertTrue(preview.path("ready").asBoolean());
        assertEquals("virtual.ttl", preview.path("selected").path("mapping").asText());
        assertFalse(preview.toString().contains("fixture-password"));
        var draft = plan.draft();
        assertEquals("r2rml", draft.path("format").asText());
        assertFalse(draft.path("documents").path("jdbc").asText().contains("jdbc.initScript"));
        var archived = StudioWorkspace.readArchive(StudioWorkspaceTools.cleanArchive(draft));
        assertTrue(archived.path("business").path("jdbcPasswordRequired").asBoolean());
        assertFalse(archived.path("documents").path("jdbc").asText().contains("fixture-password"));
        assertTrue(Files.readString(folder.resolve("database.properties")).contains("fixture-password"));
    }

    @Test
    public void asksForAmbiguousFilesAndCanInspectASingleSource() throws Exception {
        Path folder = folders.newFolder().toPath();
        Files.writeString(folder.resolve("first.obda"), "[MappingDeclaration]");
        Files.writeString(folder.resolve("second.obda"), "[MappingDeclaration]");
        Files.writeString(folder.resolve("example.duckdb"), "fixture");
        var plan = StudioWorkspaceImport.inspect(folder, JSON.createObjectNode());
        assertFalse(plan.preview().path("ready").asBoolean());
        assertEquals("mapping", plan.preview().path("choose").path(0).path("role").asText());
        assertThrows(IllegalArgumentException.class, plan::draft);
        var options = JSON.createObjectNode().put("mapping", "second.obda");
        assertTrue(StudioWorkspaceImport.inspect(folder, options).preview().path("ready").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> StudioWorkspaceImport.inspect(folder, options.put("mapping", "../second.obda")));
        var source = StudioWorkspaceImport.inspect(folder.resolve("example.duckdb"), JSON.createObjectNode());
        assertEquals(1, source.preview().path("files").size());
        assertEquals("database", source.preview().path("mode").asText());
        assertTrue(StudioWorkspace.read(source.draft()).properties("jdbc").getProperty("jdbc.url").startsWith("jdbc:duckdb:"));
    }

    @Test
    public void routesCommonGoalsWithoutAProvider() {
        assertEquals(StudioAgentGoal.CREATE_PROJECT, StudioAgentGoal.local("创建一个预约项目"));
        assertEquals(StudioAgentGoal.IMPORT, StudioAgentGoal.local("帮我导入预约资料"));
        assertEquals(StudioAgentGoal.BUILD, StudioAgentGoal.local("用预约和房间生成图谱"));
        assertEquals(StudioAgentGoal.REVIEW, StudioAgentGoal.local("审阅 75 号预约，安排 45 分钟"));
        assertEquals(StudioAgentGoal.HISTORY, StudioAgentGoal.local("查看审计回执"));
        assertEquals(StudioAgentGoal.VALIDATE, StudioAgentGoal.local("Validate the current workspace"));
    }

    @Test
    public void createsAndRestoresLocalVersionsWithoutTouchingInputs() throws Exception {
        Path home = folders.newFolder("projects").toPath();
        Path target = home.resolve("预约工具");
        var project = StudioAgentHistory.create(target, "预约工具");
        var original = project.draft("latest");
        String originalId = project.version("latest").path("revision").asText();
        var changed = original.deepCopy();
        changed.withObjectProperty("documents").put("query", "ASK { ?subject ?property ?object }");
        var record = project.record(changed, "saved");
        assertEquals(2, project.history().path("versions").size());
        assertEquals(original, project.draft("previous"));
        assertEquals(changed, StudioAgentHistory.open(target).draft(record.path("revision").asText()));
        assertEquals("added", project.version("latest").path("changes").path("query").asText());
        assertTrue(project.history(1, 0).path("hasMore").asBoolean());
        assertEquals(originalId, project.history(1, 1).path("versions").get(0).path("revision").asText());
        project.recordChange(changed, "configured");
        assertEquals(2, project.history().path("versions").size());

        var unsaved = changed.deepCopy();
        unsaved.withObjectProperty("documents").put("query", "ASK { ?subject a ?type }");
        unsaved.withObjectProperty("documents").put("jdbc", "jdbc.url=jdbc:duckdb:\njdbc.password=temporary-test-value");
        var restored = project.restore(originalId, unsaved);
        assertEquals(originalId, restored.path("restoredFrom").asText());
        assertEquals(4, project.history().path("versions").size());
        assertEquals(original, project.draft("latest"));
        assertEquals("ASK { ?subject a ?type }", project.draft("previous").path("documents").path("query").asText());
        assertFalse(project.draft("previous").path("documents").path("jdbc").asText().contains("jdbc.password"));
        assertEquals("removed", project.version("latest").path("changes").path("query").asText());
        assertThrows(IllegalArgumentException.class, () -> StudioAgentHistory.create(target, "预约工具"));
        assertThrows(IllegalArgumentException.class, () -> project.draft("../workspace.zip"));
        assertFalse(Files.exists(home.resolve(".dyontop")));
    }

    @Test
    public void recordsSnapshotsInAnIsolatedLocalGitRepositoryWhenGitIsInstalled() throws Exception {
        Process git;
        try { git = new ProcessBuilder("git", "--version").redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); }
        catch (java.io.IOException unavailable) { Assume.assumeNoException(unavailable); return; }
        Assume.assumeTrue(git.waitFor() == 0);
        Path parent = folders.newFolder("git-test").toPath();
        var project = StudioAgentHistory.create(parent.resolve("Ontology project"), "Ontology project");
        var mirror = project.enableGit();
        var version = project.record(project.draft("latest"), "saved");
        assertFalse(version.path("gitPending").asBoolean());
        Path history = Path.of(mirror.path("git").asText());
        assertTrue(Files.isDirectory(history.resolve(".git")));
        assertFalse(Files.exists(project.project().resolve(".git")));
        var child = new ProcessBuilder("git", "-C", history.toString(), "rev-list", "--count", "HEAD").start();
        assertEquals("2", new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip());
        assertEquals(0, child.waitFor());
    }
}

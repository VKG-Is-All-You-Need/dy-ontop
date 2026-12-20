package it.unibz.inf.ontop.studio;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static it.unibz.inf.ontop.studio.StudioAgentProject.*;
import static it.unibz.inf.ontop.studio.StudioAgentProject.Placement.*;
import static org.junit.Assert.*;

public class StudioAgentProjectTest {
    private static final String SHARED_PATH = SHARED.paths.get(0);
    private static final String CLAUDE_PATH = CLAUDE.paths.get(0);

    @Rule public TemporaryFolder folders = new TemporaryFolder();

    @Test
    public void attachesOnlyRequestedProjectAndPreservesOtherFiles() throws Exception {
        Path project = folders.newFolder("Ontology project").toPath().toRealPath();
        Path sibling = folders.newFolder("Other project").toPath();
        Path unrelated = write(project.resolve(".agents/skills/unrelated/SKILL.md"), "other skill");
        Path config = write(project.resolve(".claude/settings.json"), "{}");
        Path archive = Files.write(project.resolve("workspace draft.zip"), archive("example:Booking"));
        assertFalse(preview(project, BOTH, false).path("attached").asBoolean());
        assertFalse(Files.exists(project.resolve(MANIFEST)));
        assertTrue(install(project, BOTH, archive, null).path("attached").asBoolean());
        assertEquals(archive, workspace(project));
        assertEquals("workspace draft.zip", status(project).path("workspace").asText());
        assertArrayEquals(skill(), Files.readAllBytes(project.resolve(SHARED_PATH)));
        assertArrayEquals(skill(), Files.readAllBytes(project.resolve(CLAUDE_PATH)));
        assertTrue(install(project, BOTH, archive, null).path("attached").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> install(project, SHARED, archive, null));
        Files.writeString(project.resolve(CLAUDE_PATH), "owner edited this");
        assertEquals(1, preview(project, SHARED, false).path("conflicts").size());
        assertEquals(CLAUDE_PATH, detach(project).path("preservedSkills").path(0).asText());
        assertFalse(Files.exists(project.resolve(SHARED_PATH)));
        assertFalse(Files.exists(project.resolve(MANIFEST)));
        assertEquals("owner edited this", Files.readString(project.resolve(CLAUDE_PATH)));
        assertEquals("other skill", Files.readString(unrelated));
        assertEquals("{}", Files.readString(config));
        assertTrue(Files.isRegularFile(archive));
        assertFalse(status(sibling).path("attached").asBoolean());
        assertFalse(Files.exists(sibling.resolve(".agents")));
    }

    @Test
    public void retainsAndReattachesTheStudioSnapshot() throws Exception {
        Path project = folders.newFolder().toPath();
        byte[] original = archive("example:Booking");
        install(project, SHARED, null, original);
        detach(project);
        assertTrue(preview(project, CLAUDE, true).path("existingSnapshot").asBoolean());
        install(project, CLAUDE, null, archive("example:Equipment"));
        assertArrayEquals(original, Files.readAllBytes(project.resolve(SNAPSHOT)));
        assertFalse(Files.exists(project.resolve(SHARED_PATH)));
        assertTrue(Files.exists(project.resolve(CLAUDE_PATH)));
    }

    @Test
    public void rejectsHomesExternalArchivesAndConflictingFiles() throws Exception {
        Path project = folders.newFolder("project").toPath();
        Path home = folders.newFolder("home").toPath();
        Path global = Files.createDirectories(home.resolve(".codex"));
        Path existing = write(global.resolve("config.toml"), "personal");
        String originalHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", home.toString());
            assertThrows(IllegalArgumentException.class, () -> preview(home, SHARED, true));
            assertThrows(IllegalArgumentException.class, () -> install(global, SHARED, null, archive("example:Booking")));
            assertEquals("personal", Files.readString(existing));
            assertFalse(Files.exists(global.resolve(".agents")));
        } finally {
            System.setProperty("user.home", originalHome);
        }
        Path outside = Files.write(home.resolve("outside.zip"), archive("example:Booking"));
        assertThrows(IllegalArgumentException.class, () -> install(project, SHARED, outside, null));
        var occupied = write(project.resolve(SHARED_PATH), "user's skill");
        assertEquals(SHARED_PATH, preview(project, SHARED, true).path("conflicts").path(0).asText());
        assertThrows(IllegalArgumentException.class, () -> install(project, SHARED, null, archive("example:Booking")));
        assertEquals("user's skill", Files.readString(occupied));
        assertFalse(Files.exists(project.resolve(MANIFEST)));
    }

    @Test
    public void rejectsLinkedSkillDirectoriesBeforeWritingAnyProjectFiles() throws Exception {
        Path project = folders.newFolder("project").toPath();
        Path home = folders.newFolder("home").toPath();
        Path global = Files.createDirectories(home.resolve(".agents"));
        Path existing = write(global.resolve("skills/user-owned/SKILL.md"), "personal");
        try {
            Files.createSymbolicLink(project.resolve(".agents"), global);
        } catch (IOException | UnsupportedOperationException inaccessible) {
            Assume.assumeNoException(inaccessible);
        }
        assertThrows(IllegalArgumentException.class, () -> install(project, BOTH, null, archive("example:Booking")));
        assertEquals("personal", Files.readString(existing));
        assertFalse(Files.exists(global.resolve("skills/dyontop-workspace")));
        assertFalse(Files.exists(project.resolve(".dyontop")));
        assertFalse(Files.exists(project.resolve(".claude")));
    }

    @Test
    public void cannotDetachAnAgentSetupWhichAnotherCallerIsChanging() throws Exception {
        Path project = folders.newFolder().toPath();
        install(project, BOTH, null, archive("example:Booking"));
        try (var channel = FileChannel.open(project.resolve(LOCK), StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertThrows(IOException.class, () -> detach(project));
        }
        assertTrue(status(project).path("attached").asBoolean());
        assertFalse(detach(project).path("attached").asBoolean());
    }

    private static byte[] archive(String type) throws IOException {
        var workspace = StudioRuntime.JSON.createObjectNode();
        workspace.putObject("documents").put("query", "SELECT ?object WHERE { ?object a " + type + " }");
        return StudioWorkspace.read(workspace).archive();
    }

    private static Path write(Path file, String value) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, value);
    }
}

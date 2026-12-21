package it.unibz.inf.ontop.studio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioBusinessSkillTest {
    @Rule public final TemporaryFolder files = new TemporaryFolder();
    private static final String BOOKING = "https://example.org/bookings/Booking";
    private static final StudioBusinessSkill.Binding CONFIRM =
            new StudioBusinessSkill.Binding("bookings", "confirmBooking", BOOKING, "1.0.0");

    @Test
    public void savesStandardProjectFilesAndReloadsTheBusinessReference() throws Exception {
        Path project = files.newFolder().toPath();
        var result = StudioBusinessSkill.prepare("确认预约", "审批预约: 设备组", CONFIRM).save(project, true);
        String id = result.path("skill").path("name").asText();
        Path shared = project.resolve(".agents/skills").resolve(id).resolve("SKILL.md");
        Path claude = project.resolve(".claude/skills").resolve(id).resolve("SKILL.md");
        String content = Files.readString(shared);
        assertTrue(content.startsWith("---\nname: " + id + "\ndescription: "));
        assertEquals(content, Files.readString(claude));
        assertTrue(content.contains("dyontop workspace preflight"));
        assertFalse(content.contains("--confirm"));
        assertEquals(0, StudioBusinessSkill.list(files.newFolder().toPath()).path("skills").size());
        var skill = StudioBusinessSkill.fromInfo(StudioBusinessSkill.list(project).path("skills").get(0));
        assertEquals(id, skill.name);
        assertEquals("确认预约", skill.title);
        assertEquals("审批预约: 设备组", skill.usage);
        assertTrue(skill.action.belongsTo("bookings"));
        assertFalse(skill.action.belongsTo("orders"));
        var type = JSON.createObjectNode().put("apiName", "confirmBooking").put("targetClassIri", BOOKING)
                .put("targetMode", "EXISTING").put("actionVersion", "1.0.0");
        assertTrue(skill.action.matches(type));
        assertFalse(skill.action.matches(type.put("actionVersion", "2.0.0")));
        assertFalse(skill.action.matches(type.put("actionVersion", "1.0.0").put("targetClassIri", "urn:other")));
    }

    @Test
    public void keepsUserFilesAndRollsBackAnIncompleteInstall() throws Exception {
        var project = files.newFolder().toPath();
        var existing = Files.createDirectories(project.resolve(".claude/skills/user-skill")).resolve("SKILL.md");
        Files.writeString(existing, "Keep this file");
        Files.writeString(project.resolve(".agents"), "Keep this local setting");
        var skill = StudioBusinessSkill.prepare("Confirm", "Review booking", CONFIRM);
        assertThrows(java.io.IOException.class, () -> skill.save(project, true));
        assertEquals("Keep this file", Files.readString(existing));
        assertEquals("Keep this local setting", Files.readString(project.resolve(".agents")));
        try (var children = Files.walk(project.resolve(".claude/skills"))) {
            assertEquals(1, children.filter(Files::isRegularFile).count());
        }
    }

    @Test
    public void ignoresInvalidOrRenamedActionSkillFiles() throws Exception {
        Path project = files.newFolder().toPath();
        var saved = StudioBusinessSkill.prepare("Confirm", "Review an open booking", CONFIRM).save(project, false).path("skill");
        var folder = project.resolve(".agents/skills");
        var renamed = Files.createDirectory(folder.resolve("dyontop-business-other-123456789abc"));
        Files.copy(folder.resolve(saved.path("name").asText()).resolve("SKILL.md"), renamed.resolve("SKILL.md"));
        var list = StudioBusinessSkill.list(project);
        assertEquals(1, list.path("skills").size());
        assertEquals(1, list.path("invalid").asInt());
        assertFalse(Files.exists(project.resolve(".claude")));
        assertEquals(StudioAgentGoal.SKILLS, StudioAgentGoal.local("使用业务 Skill"));
    }
}

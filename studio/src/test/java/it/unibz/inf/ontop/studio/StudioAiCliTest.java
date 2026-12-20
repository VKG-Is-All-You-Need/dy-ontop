package it.unibz.inf.ontop.studio;

import org.junit.Test;

import java.nio.file.Path;
import java.util.List;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider.*;
import static org.junit.Assert.*;

public class StudioAiCliTest {
    private static final String DRAFT = "{\"schemaVersion\":1,\"name\":\"Review\"}";

    @Test
    public void decodesEachProviderEnvelope() throws Exception {
        String quoted = StudioRuntime.JSON.writeValueAsString(DRAFT);
        assertEquals("Review", StudioAiCli.decode(CUSTOM, DRAFT).get("name").asText());
        assertEquals("Review", StudioAiCli.decode(CLAUDE, "{\"type\":\"result\",\"result\":" + quoted + "}").get("name").asText());
        assertEquals("Review", StudioAiCli.decode(GEMINI, "{\"response\":" + quoted + ",\"stats\":{}}").get("name").asText());
        String events = "{\"type\":\"thread.started\"}\n"
                + "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":" + quoted + "}}\n"
                + "{\"type\":\"turn.completed\"}\n";
        assertEquals("Review", StudioAiCli.decode(CODEX, events).get("name").asText());
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CODEX, events + "{\"type\":\"turn.failed\"}\n"));
    }

    @Test
    public void rejectsFailedResponsesAndAmbiguousJson() {
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CLAUDE, "{\"is_error\":true,\"result\":\"Error\"}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(GEMINI, "{\"error\":{\"message\":\"Failed\"}}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CUSTOM, DRAFT + DRAFT));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CUSTOM, "{\"name\":\"first\",\"name\":\"second\"}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CODEX, "{\"type\":\"turn.completed\"}"));
    }

    @Test
    public void confinesCodexToTheOfficialProviderAndExplicitSessionTools() throws Exception {
        var args = CODEX.arguments();
        assertTrue(args.containsAll(List.of("model_provider=\"openai\"", "--ephemeral", "--ignore-user-config", "--sandbox",
                "features.hooks=false", "features.shell_tool=false", "mcp_servers={}")));
        assertFalse(args.stream().anyMatch(arg -> arg.contains("base_url") || arg.equals("--trust") || arg.equals("--remote")));
        var folder = Path.of("project with spaces").toAbsolutePath();
        var options = StudioCodexBot.options(folder, folder.resolve("dyontop"), folder.resolve("studio-tools.json"),
                folder.resolve("schema.json"));
        assertTrue(options.get(1).startsWith("projects={\""));
        assertTrue(options.get(3).contains("args=[\"agent\",\"mcp\",\"--codex-context\","));
        assertFalse(options.get(3).contains("url="));
    }

    @Test
    public void treatsBotHandoffsAsReviewRequests() throws Exception {
        var response = StudioRuntime.JSON.createObjectNode().put("state", "NEEDS_YOU").put("next", "REVIEW").put("summary", "Review request");
        assertEquals("REVIEW", StudioCodexBot.result(response).path("next").asText());
        assertThrows(StudioAiCli.Failure.class, () -> StudioCodexBot.result(response.deepCopy().put("next", "APPLY")));
        assertThrows(StudioAiCli.Failure.class, () -> StudioCodexBot.result(response.deepCopy().put("state", "ANSWERED")));
    }
}

package it.unibz.inf.ontop.studio;

import org.junit.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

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
        assertEquals("Review", StudioAiCli.decode(CODEX, DRAFT).get("name").asText());
    }

    @Test
    public void rejectsFailedResponsesAndAmbiguousJson() {
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CLAUDE, "{\"is_error\":true,\"result\":\"Error\"}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(GEMINI, "{\"error\":{\"message\":\"Failed\"}}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CUSTOM, DRAFT + DRAFT));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CUSTOM, "{\"name\":\"first\",\"name\":\"second\"}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CODEX, DRAFT + "\n{}"));
    }

    @Test
    public void confinesCodexToTheOfficialProviderAndExplicitSessionTools() throws Exception {
        var args = CODEX.arguments();
        assertTrue(args.containsAll(List.of("model_provider=\"openai\"", "--ephemeral", "--ignore-user-config", "--sandbox",
                "features.hooks=false", "features.shell_tool=false", "mcp_servers={}")));
        assertFalse(args.stream().anyMatch(arg -> arg.contains("base_url") || arg.equals("--trust") || arg.equals("--remote")));
        assertEquals(Set.of("model_provider", "cli_auth_credentials_store", "web_search", "allow_login_shell",
                "project_root_markers", "mcp_servers", "features.shell_tool", "features.shell_snapshot", "features.hooks",
                "features.apps", "features.view_image", "features.multi_agent", "features.memories", "features.goals",
                "features.remote_plugin", "browser_use.default_origin_policy", "computer_use.default_app_access"),
                args.stream().filter(arg -> arg.contains("=")).map(arg -> arg.substring(0, arg.indexOf('='))).collect(Collectors.toSet()));
        var folder = Path.of("project with spaces").toAbsolutePath();
        var options = StudioCodexBot.options(folder, folder.resolve("dyontop"), folder.resolve("studio-tools.json"),
                folder.resolve("schema.json"));
        assertTrue(options.get(1).startsWith("projects={\""));
        assertTrue(options.get(3).contains("args=[\"agent\",\"mcp\",\"--session-context\","));
        assertFalse(options.get(3).contains("url="));
    }

    @Test
    public void bundlesRenamedAgentProcessHostAndAcceptsLegacyContextFlag() {
        assertNotNull(StudioAgentProcessHost.class.getResource("/dyontop/agent/agent-process-host.cjs"));
        assertNull(StudioAgentProcessHost.class.getResource("/dyontop/agent/orca-agent.cjs"));
        for (String flag : List.of("--session-context", "--codex-context")) {
            var out = new java.io.ByteArrayOutputStream();
            var failure = assertThrows(IllegalArgumentException.class, () ->
                    StudioAgentCli.run(new String[]{"agent", "mcp", flag, "/nonexistent/studio-tools.json"},
                            new java.io.PrintStream(out)));
            assertTrue(failure.getMessage(), failure.getMessage().contains("Studio-created local context"));
        }
    }

    @Test
    public void requiresOptionsInThePublicExecHelpBeforeSendingAPrompt() {
        String help = "  -s, --sandbox <MODE>\n      --skip-git-repo-check\n      --ignore-user-config\n      --ephemeral\n"
                + "      --json\n";
        assertTrue(StudioCodexCli.supportsExec(help, false));
        assertFalse(StudioCodexCli.supportsExec(help, true));
        assertTrue(StudioCodexCli.supportsExec(help + "      --output-schema <FILE>\n", true));
        assertFalse(StudioCodexCli.supportsExec(help.replace("--ignore-user-config", "--ignore-user-config-preview"), false));
    }

    @Test
    public void treatsBotHandoffsAsReviewRequests() throws Exception {
        var response = StudioRuntime.JSON.createObjectNode().put("state", "NEEDS_YOU").put("next", "REVIEW").put("summary", "Review request");
        assertEquals("REVIEW", StudioCodexBot.result(response).path("next").asText());
        assertThrows(StudioAiCli.Failure.class, () -> StudioCodexBot.result(response.deepCopy().put("next", "APPLY")));
        assertThrows(StudioAiCli.Failure.class, () -> StudioCodexBot.result(response.deepCopy().put("state", "ANSWERED")));
    }
}

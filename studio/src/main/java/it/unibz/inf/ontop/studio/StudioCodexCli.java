package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider.CODEX;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Uses the local Codex distribution for authentication and model requests. */
final class StudioCodexCli {
    private static final Pattern VERSION = Pattern.compile("(?m)^codex-cli (\\d[0-9A-Za-z.\\-+]{0,64})$");
    private static final Pattern PUBLIC_OPTION = Pattern.compile("(?m)^[ \\t]*(?:-[A-Za-z],\\s+)?(--[a-z][a-z-]+)(?=\\s|$)");
    private static final int PROBE_TIMEOUT = 6;
    private static final List<String> SESSION_OPTIONS = List.of("--sandbox", "--skip-git-repo-check", "--ignore-user-config",
            "--ephemeral", "--json");

    private StudioCodexCli() {}

    static List<String> execArguments() {
        // Use the public config.toml options. Orca also has settings for its embedded app server.
        return List.of("-a", "never", "-c", "model_provider=\"openai\"",
                "-c", "cli_auth_credentials_store=\"auto\"", "-c", "web_search=\"disabled\"",
                "-c", "allow_login_shell=false", "-c", "project_root_markers=[]", "-c", "mcp_servers={}",
                "-c", "features.shell_tool=false", "-c", "features.shell_snapshot=false", "-c", "features.hooks=false",
                "-c", "features.apps=false", "-c", "features.view_image=false", "-c", "features.multi_agent=false",
                "-c", "features.memories=false", "-c", "features.goals=false", "-c", "features.remote_plugin=false",
                "-c", "browser_use.default_origin_policy={access=\"deny\",uploads=\"deny\",downloads=\"deny\",full_cdp_access=\"deny\"}",
                "-c", "computer_use.default_app_access=\"deny\"",
                "exec", "--sandbox", "read-only", "--skip-git-repo-check", "--ignore-user-config", "--ephemeral");
    }

    static void requireExec(List<String> executable, Path directory, boolean structured) throws Exception {
        requireExec(executable, directory, structured, false);
    }

    static void requireExec(List<String> executable, Path directory, boolean structured, boolean image) throws Exception {
        var help = probe(executable, directory, "exec", "--help");
        if (help.exit != 0 || !supportsExec(help.output, structured) || image && !publicOptions(help.output).contains("--image")) {
            throw new StudioAiCli.Failure("upgrade");
        }
    }

    static boolean supportsExec(String help, boolean structured) {
        var advertised = publicOptions(help);
        return advertised.containsAll(SESSION_OPTIONS) && (!structured || advertised.contains("--output-schema"));
    }

    private static Set<String> publicOptions(String help) {
        return PUBLIC_OPTION.matcher(help).results().map(match -> match.group(1)).collect(Collectors.toSet());
    }

    static void requireSignIn(List<String> executable, Path directory) throws Exception {
        // The account probe checks saved login. An inherited API key can be used independently.
        if (!System.getenv().getOrDefault("OPENAI_API_KEY", "").isBlank()) return;
        String state;
        try {
            state = loginState(executable, directory);
        } catch (StudioAiCli.Failure unavailable) {
            return;
        }
        if (state.equals("signedOut")) throw new StudioAiCli.Failure(state);
    }

    static ObjectNode inspect(String override) throws Exception {
        var executable = StudioAiCli.find(CODEX, override);
        var result = JSON.createObjectNode().put("ok", true).put("provider", "codex");
        if (executable.isEmpty()) return result.put("state", "missing");
        var directory = Files.createTempDirectory("dyontop-codex-check-");
        try {
            var version = probe(executable, directory, "--version");
            var name = VERSION.matcher(version.output);
            if (version.exit != 0 || !name.find()) return result.put("state", "unrecognized");
            result.put("version", name.group(1));
            requireExec(executable, directory, true);
            return result.put("state", loginState(executable, directory));
        } catch (StudioAiCli.Failure failure) {
            return result.put("state", failure.reason.equals("upgrade") ? "upgrade" : "unknown");
        } finally {
            StudioAiCli.clean(directory);
        }
    }

    private static String loginState(List<String> executable, Path directory) throws Exception {
        var status = probe(executable, directory, "-c", "model_provider=\"openai\"",
                "-c", "cli_auth_credentials_store=\"auto\"", "login", "status");
        if (status.exit == 0) return "ready";
        return status.output.lines().anyMatch(line -> line.strip().equals("Not logged in")) ? "signedOut" : "unknown";
    }

    private static StudioAiCli.ProcessOutput probe(List<String> executable, Path directory, String... arguments) throws Exception {
        var command = new ArrayList<>(executable);
        command.addAll(List.of(arguments));
        return StudioAiCli.execute(StudioAiCli.process(CODEX, command, directory).redirectErrorStream(true), PROBE_TIMEOUT, 64 * 1024);
    }
}

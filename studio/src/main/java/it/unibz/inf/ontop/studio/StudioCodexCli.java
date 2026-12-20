package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider.CODEX;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Uses the local Codex distribution for authentication and model requests. */
final class StudioCodexCli {
    private static final Pattern VERSION = Pattern.compile("(?m)^codex-cli (\\d[0-9A-Za-z.\\-+]{0,64})$");
    private static final int PROBE_TIMEOUT = 6;
    // Ported from Orca's codexReadOnlyThreadConfig (MIT, a7598f09). The license is bundled.
    private static final List<String> DISABLED_FEATURES = List.of("hooks", "shell_tool", "unified_exec", "view_image",
            "image_generation", "apps", "browser_use", "in_app_browser", "computer_use", "multi_agent", "memories", "plugins");

    private StudioCodexCli() {}

    static List<String> execArguments() {
        var settings = new ArrayList<String>(List.of("-a", "never", "-c", "model_provider=\"openai\"",
                "-c", "cli_auth_credentials_store=\"auto\"", "-c", "web_search=\"disabled\"",
                "-c", "allow_login_shell=false", "-c", "project_root_markers=[]", "-c", "mcp_servers={}"));
        for (String feature : DISABLED_FEATURES) settings.addAll(List.of("-c", "features." + feature + "=false"));
        settings.addAll(List.of("exec", "--sandbox", "read-only", "--skip-git-repo-check", "--ignore-user-config",
                "--ephemeral", "--color", "never", "--json"));
        return settings;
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
            var help = probe(executable, directory, "exec", "--help");
            if (help.exit != 0 || !List.of("--json", "--sandbox", "--ignore-user-config", "--ephemeral", "--output-schema")
                    .stream().allMatch(help.output::contains)) return result.put("state", "upgrade");
            var status = probe(executable, directory, "-c", "model_provider=\"openai\"",
                    "-c", "cli_auth_credentials_store=\"auto\"", "login", "status");
            if (status.exit == 0) return result.put("state", "ready");
            return result.put("state", status.output.contains("Not logged in") ? "signedOut" : "unknown");
        } catch (StudioAiCli.Failure failure) {
            return result.put("state", "unknown");
        } finally {
            StudioAiCli.clean(directory);
        }
    }

    private static StudioAiCli.ProcessOutput probe(List<String> executable, Path directory, String... arguments) throws Exception {
        var command = new ArrayList<>(executable);
        command.addAll(List.of(arguments));
        return StudioAiCli.execute(StudioAiCli.process(CODEX, command, directory).redirectErrorStream(true), PROBE_TIMEOUT, 64 * 1024);
    }
}

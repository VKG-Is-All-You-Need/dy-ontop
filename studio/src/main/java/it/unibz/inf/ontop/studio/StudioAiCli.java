package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class StudioAiCli {
    static final int MAX_RESPONSE = 256 * 1024;
    private static final int TIMEOUT_SECONDS = 150;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final Set<String> ENVIRONMENT = Set.of(
            "PATH", "HOME", "USER", "LOGNAME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "SYSTEMROOT", "WINDIR",
            "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME",
            "HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY", "SSL_CERT_FILE", "SSL_CERT_DIR", "NODE_EXTRA_CA_CERTS",
            "CODEX_HOME", "OPENAI_API_KEY", "OPENAI_BASE_URL", "CLAUDE_CONFIG_DIR", "ANTHROPIC_API_KEY",
            "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_BASE_URL", "GEMINI_CLI_HOME", "GEMINI_API_KEY", "GOOGLE_API_KEY",
            "GOOGLE_CLOUD_PROJECT", "GOOGLE_CLOUD_LOCATION", "GOOGLE_APPLICATION_CREDENTIALS");

    enum Provider {
        CODEX("Codex", "codex", "@openai/codex"),
        CLAUDE("Claude Code", "claude", "@anthropic-ai/claude-code"),
        GEMINI("Gemini CLI", "gemini", "@google/gemini-cli"),
        CUSTOM("JSON stdio", "", "");

        final String label;
        final String command;
        final String npmPackage;

        Provider(String label, String command, String npmPackage) {
            this.label = label;
            this.command = command;
            this.npmPackage = npmPackage;
        }

        List<String> arguments() {
            switch (this) {
                case CODEX:
                    return List.of("-a", "never", "--disable", "shell_tool", "--disable", "unified_exec", "--disable", "hooks",
                            "-c", "web_search=\"disabled\"",
                            "exec", "--sandbox", "read-only", "--skip-git-repo-check", "--ignore-user-config", "--ephemeral",
                            "--color", "never", "--json", "-");
                case CLAUDE:
                    return List.of("--print", "--output-format", "json", "--tools", "", "--strict-mcp-config",
                            "--mcp-config", "{\"mcpServers\":{}}", "--setting-sources", "", "--no-session-persistence");
                case GEMINI:
                    return List.of("--output-format", "json", "--approval-mode", "plan", "--extensions", "none");
                default:
                    return List.of();
            }
        }

        @Override public String toString() { return label; }
    }

    static final class Failure extends IOException {
        final String reason;
        Failure(String reason) { super(reason); this.reason = reason; }
    }

    private StudioAiCli() {}

    static List<String> find(Provider provider, String override) {
        var folders = searchPath();
        if (!override.isBlank()) {
            try {
                var path = Path.of(override);
                if (!path.isAbsolute()) return List.of();
                if (executable(path)) return List.of(path.toString());
                if (WINDOWS && provider != Provider.CUSTOM && Files.isRegularFile(path)
                        && path.getFileName().toString().equalsIgnoreCase(provider.command + ".cmd")) {
                    return npmCommand(provider, path.getParent(), folders);
                }
            } catch (InvalidPathException e) {
                return List.of();
            }
            return List.of();
        }
        if (provider == Provider.CUSTOM) return List.of();
        for (var folder : folders) {
            var path = folder.resolve(provider.command + (WINDOWS ? ".exe" : ""));
            if (executable(path)) return List.of(path.toString());
            if (WINDOWS) {
                var npm = npmCommand(provider, folder, folders);
                if (!npm.isEmpty()) return npm;
            }
        }
        return List.of();
    }

    private static List<Path> searchPath() {
        var folders = new ArrayList<Path>();
        for (String part : System.getenv().getOrDefault("PATH", "").split(Pattern.quote(java.io.File.pathSeparator))) {
            try {
                var path = Path.of(part);
                if (path.isAbsolute()) folders.add(path);
            } catch (InvalidPathException ignored) {
                // An invalid PATH entry cannot identify a CLI.
            }
        }
        var home = Path.of(System.getProperty("user.home"));
        if (!WINDOWS) folders.addAll(List.of(home.resolve(".local/bin"), home.resolve(".claude/local"),
                Path.of("/opt/homebrew/bin"), Path.of("/usr/local/bin")));
        return folders;
    }

    static boolean installedOnPath(String command) {
        return searchPath().stream().anyMatch(folder -> executable(folder.resolve(command + (WINDOWS ? ".exe" : "")))
                || WINDOWS && Files.isRegularFile(folder.resolve(command + ".cmd")));
    }

    private static boolean executable(Path path) {
        return Files.isRegularFile(path) && (WINDOWS
                ? path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe")
                : Files.isExecutable(path));
    }

    private static List<String> npmCommand(Provider provider, Path folder, List<Path> search) {
        var npm = folder.resolve("node_modules").resolve(provider.npmPackage);
        var manifest = npm.resolve("package.json");
        try {
            if (!Files.isRegularFile(manifest) || Files.size(manifest) > 64 * 1024) return List.of();
            var bin = JSON.readTree(Files.readString(manifest)).path("bin");
            String entry = bin.isTextual() ? bin.asText() : bin.path(provider.command).asText();
            var file = npm.resolve(entry).normalize();
            if (!file.startsWith(npm.normalize()) || !Files.isRegularFile(file)) return List.of();
            if (executable(file)) return List.of(file.toString());
            if (!entry.endsWith(".js") && !entry.endsWith(".mjs") && !entry.endsWith(".cjs")) return List.of();
            var node = search.stream().map(path -> path.resolve("node.exe")).filter(StudioAiCli::executable).findFirst();
            return node.map(path -> List.of(path.toString(), file.toString())).orElseGet(List::of);
        } catch (IOException | InvalidPathException e) {
            return List.of();
        }
    }

    static ObjectNode generate(Provider provider, List<String> executable, String prompt) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var command = new ArrayList<>(executable);
        command.addAll(provider.arguments());
        var directory = Files.createTempDirectory("dyontop-ai-");
        Process process = null;
        try {
            var input = Files.writeString(directory.resolve("request.txt"), prompt, StandardCharsets.UTF_8);
            var builder = new ProcessBuilder(command).directory(directory.toFile())
                    .redirectInput(input.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().keySet().removeIf(key -> !ENVIRONMENT.contains(key.toUpperCase(Locale.ROOT)));
            builder.environment().put("PATH", searchPath().stream().map(Path::toString).distinct()
                    .collect(Collectors.joining(java.io.File.pathSeparator)));
            try {
                process = builder.start();
            } catch (IOException e) {
                throw new Failure("launch");
            }
            var child = process;
            var output = new FutureTask<>(() -> {
                try (var stream = child.getInputStream()) { return stream.readNBytes(MAX_RESPONSE + 1); }
            });
            var reader = new Thread(output, "studio-ai-output");
            reader.setDaemon(true);
            reader.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            while (!child.waitFor(150, TimeUnit.MILLISECONDS)) {
                if (output.isDone() && output.get().length > MAX_RESPONSE) throw new Failure("output");
                if (System.nanoTime() >= deadline) throw new Failure("timeout");
            }
            byte[] bytes;
            try {
                bytes = output.get(2, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new Failure("output");
            }
            if (bytes.length > MAX_RESPONSE) throw new Failure("output");
            if (child.exitValue() != 0) throw new Failure("provider");
            return decode(provider, new String(bytes, StandardCharsets.UTF_8));
        } finally {
            if (process != null && process.isAlive()) {
                var descendants = process.descendants().collect(Collectors.toList());
                descendants.forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                try { process.waitFor(1, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // A provider can keep its temporary directory open until its subprocess exits.
            }
        }
    }

    static ObjectNode decode(Provider provider, String output) throws IOException {
        try {
            if (provider == Provider.CUSTOM) return response(output);
            if (provider == Provider.CODEX) {
                String reply = "";
                for (String line : output.lines().collect(Collectors.toList())) {
                    if (line.isBlank()) continue;
                    var event = JSON.readTree(line);
                    if ("turn.failed".equals(event.path("type").asText())) throw new Failure("provider");
                    var item = event.path("item");
                    if ("item.completed".equals(event.path("type").asText())
                            && "agent_message".equals(item.path("type").asText())) reply = item.path("text").asText();
                }
                return response(reply);
            }
            var wrapper = JSON.readTree(output);
            if (wrapper == null || wrapper.path("is_error").asBoolean() || wrapper.hasNonNull("error")) {
                throw new Failure("provider");
            }
            return response(wrapper.path(provider == Provider.CLAUDE ? "result" : "response").asText());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new Failure("format");
        }
    }

    private static ObjectNode response(String text) throws IOException {
        String body = text.strip();
        if (body.startsWith("```json\n") && body.endsWith("\n```")) body = body.substring(8, body.length() - 4).strip();
        JsonNode result = JSON.readTree(body);
        if (result instanceof ObjectNode) return (ObjectNode) result;
        throw new Failure("format");
    }
}

package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class StudioAiCli {
    private static final int MAX_RESPONSE = 256 * 1024;
    private static final int TIMEOUT_SECONDS = 150;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final Set<String> ENVIRONMENT = Set.of(
            "PATH", "HOME", "USER", "LOGNAME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "SYSTEMROOT", "WINDIR",
            "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME",
            "HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY", "SSL_CERT_FILE", "SSL_CERT_DIR", "NODE_EXTRA_CA_CERTS",
            "CODEX_HOME", "OPENAI_API_KEY", "CLAUDE_CONFIG_DIR", "ANTHROPIC_API_KEY",
            "ANTHROPIC_AUTH_TOKEN", "GEMINI_CLI_HOME", "GEMINI_API_KEY", "GOOGLE_API_KEY",
            "GOOGLE_CLOUD_PROJECT", "GOOGLE_CLOUD_LOCATION", "GOOGLE_APPLICATION_CREDENTIALS");
    private static final Set<String> CODEX_ENVIRONMENT = Set.of(
            "PATH", "HOME", "USER", "LOGNAME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "SYSTEMROOT", "WINDIR",
            "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME",
            "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS", "CODEX_HOME", "OPENAI_API_KEY", "SSL_CERT_FILE", "SSL_CERT_DIR");
    private static final Set<String> TERMINAL_ENVIRONMENT = Set.of(
            "PATH", "HOME", "USER", "LOGNAME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "SYSTEMROOT", "WINDIR",
            "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL", "LC_CTYPE", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME",
            "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS", "TERM", "COLORTERM", "DISPLAY", "WAYLAND_DISPLAY", "XAUTHORITY",
            "SHELL", "COMSPEC", "PATHEXT", "SSL_CERT_FILE", "SSL_CERT_DIR", "NODE_EXTRA_CA_CERTS");
    private static final Map<Provider, Set<String>> TERMINAL_CREDENTIALS = Map.of(
            Provider.CODEX, Set.of("CODEX_HOME", "OPENAI_API_KEY"),
            Provider.CLAUDE, Set.of("CLAUDE_CONFIG_DIR", "ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN"),
            Provider.GEMINI, Set.of("GEMINI_CLI_HOME", "GEMINI_API_KEY", "GOOGLE_API_KEY", "GOOGLE_CLOUD_PROJECT",
                    "GOOGLE_CLOUD_LOCATION", "GOOGLE_APPLICATION_CREDENTIALS"));

    enum Provider {
        CODEX("Codex", "codex", "@openai/codex", "https://github.com/openai/codex#readme"),
        CLAUDE("Claude Code", "claude", "@anthropic-ai/claude-code", "https://code.claude.com/docs/en/setup"),
        GEMINI("Gemini CLI", "gemini", "@google/gemini-cli", "https://github.com/google-gemini/gemini-cli#installation"),
        ANTIGRAVITY("Antigravity (agy)", "agy", "", "https://antigravity.google/docs/getting-started?tab=cli"),
        OPENCODE("OpenCode", "opencode", "opencode-ai", "https://opencode.ai/docs/"),
        LOCAL("Other local CLI", "", "", ""),
        CUSTOM("JSON stdio", "", "", "");

        static final List<Provider> DRAFTING = List.of(CODEX, CLAUDE, GEMINI, CUSTOM);
        static final List<Provider> TERMINALS = List.of(CLAUDE, CODEX, ANTIGRAVITY, GEMINI, OPENCODE, LOCAL);

        final String label;
        final String command;
        final String npmPackage;
        final String docs;

        Provider(String label, String command, String npmPackage, String docs) {
            this.label = label;
            this.command = command;
            this.npmPackage = npmPackage;
            this.docs = docs;
        }

        List<String> arguments() {
            switch (this) {
                case CODEX:
                    return StudioCodexCli.execArguments();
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
        Failure(String reason) {
            super(failureMessage(reason));
            this.reason = reason;
        }

        private static String failureMessage(String reason) {
            switch (reason) {
                case "upgrade": return "Update the official Codex CLI to a version with the required exec options.";
                case "provider": return "The local AI CLI did not complete the request. Check its sign-in and version.";
                default: return reason;
            }
        }
    }

    private StudioAiCli() {}

    static List<String> find(Provider provider, String override) {
        var folders = searchPath(provider);
        if (!override.isBlank()) {
            try {
                var path = Path.of(override);
                if (!path.isAbsolute()) return List.of();
                if (executable(path)) return List.of(path.toString());
                if (WINDOWS && !provider.npmPackage.isEmpty() && Files.isRegularFile(path)
                        && path.getFileName().toString().equalsIgnoreCase(provider.command + ".cmd")) {
                    return npmCommand(provider, path.getParent(), folders);
                }
            } catch (InvalidPathException e) {
                return List.of();
            }
            return List.of();
        }
        if (provider.command.isEmpty()) return List.of();
        for (var folder : folders) {
            var path = folder.resolve(provider.command + (WINDOWS ? ".exe" : ""));
            if (executable(path)) return List.of(path.toString());
            if (WINDOWS && !provider.npmPackage.isEmpty()) {
                var npm = npmCommand(provider, folder, folders);
                if (!npm.isEmpty()) return npm;
            }
        }
        return List.of();
    }

    private static List<Path> searchPath(Provider provider) {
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
        if (WINDOWS) {
            addDirectory(folders, System.getenv("LOCALAPPDATA"), "Microsoft/WinGet/Links");
            folders.add(home.resolve(".local/bin"));
            if (!provider.npmPackage.isEmpty()) {
                addDirectory(folders, System.getenv("APPDATA"), "npm");
                addDirectory(folders, System.getenv("LOCALAPPDATA"), "Volta/bin");
                addDirectory(folders, System.getenv("ProgramFiles"), "nodejs");
            }
        } else {
            folders.addAll(List.of(home.resolve(".local/bin"), home.resolve(".claude/local"),
                    Path.of("/opt/homebrew/bin"), Path.of("/usr/local/bin")));
            if (provider == Provider.CODEX) folders.add(home.resolve(".cargo/bin"));
            if (provider == Provider.OPENCODE) folders.add(home.resolve(".opencode/bin"));
            if (!provider.npmPackage.isEmpty()) {
                folders.addAll(List.of(home.resolve(".volta/bin"), home.resolve(".nvm/current/bin")));
                var nvm = home.resolve(".nvm/versions/node");
                if (Files.isDirectory(nvm)) {
                    try (var versions = Files.list(nvm)) {
                        versions.filter(Files::isDirectory).filter(path -> path.getFileName().toString().matches("v\\d{1,7}\\.\\d{1,7}\\.\\d{1,7}"))
                                .sorted(Comparator.comparing(StudioAiCli::nodeVersion).reversed())
                                .map(path -> path.resolve("bin")).forEach(folders::add);
                    } catch (IOException ignored) {
                        // A version manager may be updating its installations.
                    }
                }
            }
        }
        return folders;
    }

    private static String nodeVersion(Path path) {
        var version = path.getFileName().toString().substring(1).split("\\.");
        return String.format(Locale.ROOT, "%08d%08d%08d", Integer.parseInt(version[0]),
                Integer.parseInt(version[1]), Integer.parseInt(version[2]));
    }

    private static void addDirectory(List<Path> folders, String base, String name) {
        if (base == null || base.isBlank()) return;
        try {
            var path = Path.of(base);
            if (path.isAbsolute()) folders.add(path.resolve(name));
        } catch (InvalidPathException ignored) {
            // Ignore malformed installation directories.
        }
    }

    static Path programOnPath(String command) {
        return searchPath(Provider.CUSTOM).stream().map(folder -> folder.resolve(command))
                .filter(StudioAiCli::executable).findFirst().orElse(null);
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
        var directory = Files.createTempDirectory("dyontop-ai-");
        try {
            return generate(provider, executable, prompt, directory, List.of());
        } finally {
            clean(directory);
        }
    }

    static ObjectNode generate(Provider provider, List<String> executable, String prompt, Path directory,
                               List<String> options) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!Provider.DRAFTING.contains(provider)) throw new Failure("provider");
        boolean codex = provider == Provider.CODEX;
        if (codex) StudioCodexCli.requireExec(executable, directory, options.contains("--output-schema"), options.contains("--image"));
        var command = new ArrayList<>(executable);
        command.addAll(provider.arguments());
        command.addAll(options);
        var finalMessage = directory.resolve("final-message.json");
        if (codex) command.addAll(List.of("--output-last-message", finalMessage.toString(), "-"));
        var input = Files.writeString(directory.resolve("request.txt"), prompt, StandardCharsets.UTF_8);
        var builder = process(provider, command, directory).redirectInput(input.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        if (codex) builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        var result = execute(builder, TIMEOUT_SECONDS, MAX_RESPONSE);
        if (result.exit != 0) throw new Failure("provider");
        return decode(provider, codex ? readFinalMessage(finalMessage) : result.output);
    }

    private static String readFinalMessage(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new Failure("format");
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_RESPONSE + 1);
            if (bytes.length > MAX_RESPONSE) throw new Failure("output");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    static ProcessBuilder process(Provider provider, List<String> command, Path directory) {
        var inherited = provider == Provider.CODEX ? CODEX_ENVIRONMENT : ENVIRONMENT;
        return process(provider, command, directory, inherited);
    }

    static ProcessBuilder interactiveProcess(Provider provider, List<String> command, Path directory) {
        var inherited = new HashSet<>(TERMINAL_ENVIRONMENT);
        inherited.addAll(TERMINAL_CREDENTIALS.getOrDefault(provider, Set.of()));
        return process(provider, command, directory, inherited).inheritIO();
    }

    private static ProcessBuilder process(Provider provider, List<String> command, Path directory, Set<String> inherited) {
        var builder = new ProcessBuilder(command).directory(directory.toFile());
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(key -> !inherited.contains(key.toUpperCase(Locale.ROOT)));
        var path = new ArrayList<Path>();
        path.add(Path.of(command.get(0)).getParent());
        path.addAll(searchPath(provider));
        environment.put("PATH", path.stream().map(Path::toString).distinct()
                .collect(Collectors.joining(java.io.File.pathSeparator)));
        return builder;
    }

    static final class ProcessOutput {
        final int exit;
        final String output;

        ProcessOutput(int exit, String output) {
            this.exit = exit;
            this.output = output;
        }
    }

    static ProcessOutput execute(ProcessBuilder builder, int timeoutSeconds, int limit) throws Exception {
        Process process = null;
        try {
            try {
                process = builder.start();
            } catch (IOException e) {
                throw new Failure("launch");
            }
            var child = process;
            child.getOutputStream().close();
            var output = new FutureTask<>(() -> {
                try (var stream = child.getInputStream()) { return stream.readNBytes(limit + 1); }
            });
            var reader = new Thread(output, "studio-ai-output");
            reader.setDaemon(true);
            reader.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (!child.waitFor(150, TimeUnit.MILLISECONDS)) {
                if (output.isDone() && output.get().length > limit) throw new Failure("output");
                if (System.nanoTime() >= deadline) throw new Failure("timeout");
            }
            byte[] bytes;
            try {
                bytes = output.get(2, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new Failure("output");
            }
            if (bytes.length > limit) throw new Failure("output");
            return new ProcessOutput(child.exitValue(), new String(bytes, StandardCharsets.UTF_8));
        } finally {
            if (process != null && process.isAlive()) {
                var descendants = process.descendants().collect(Collectors.toList());
                descendants.forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                try { process.waitFor(1, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
    }

    static void clean(Path directory) {
        try (var paths = Files.walk(directory)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A provider can keep its temporary directory open until its subprocess exits.
        }
    }

    static ObjectNode decode(Provider provider, String output) throws IOException {
        try {
            if (provider == Provider.CUSTOM || provider == Provider.CODEX) return response(output);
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

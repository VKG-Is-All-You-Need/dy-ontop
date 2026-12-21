package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider.CODEX;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** One local Bot turn with an ephemeral skill and a read-only stdio tool binding. */
final class StudioCodexBot {
    private static final String CONTEXT = "studio-tools.json";
    private static final String RUN_PREFIX = "dyontop-codex-bot-";
    private static final int CONTEXT_LIMIT = 2 * 1024 * 1024;
    private static final Set<String> NEXT = Set.of("NONE", "REVIEW", "GRAPH", "IMPORT", "BUILD", "DRAFT");

    private StudioCodexBot() {}

    static ObjectNode run(String override, String goal, ObjectNode workspace, String endpoint, String actionToken,
                          Path applicationData) throws Exception {
        return run(override, goal, workspace, endpoint, actionToken, applicationData, null, null, null);
    }

    static ObjectNode run(String override, String goal, ObjectNode workspace, String endpoint, String actionToken,
                          Path applicationData, Path project, Path uiSession, BufferedImage image) throws Exception {
        if (goal.isBlank() || goal.length() > 1600) throw new IllegalArgumentException("Enter a Bot request of up to 1,600 characters.");
        if (workspace == null) throw new IllegalArgumentException("Open a Studio workspace before starting the project Bot.");
        var executable = StudioAiCli.find(CODEX, override);
        if (executable.isEmpty()) return problem("missing", "Install the official Codex CLI and sign in with codex login.");
        var launcher = StudioAgentCli.localLauncher();
        if (launcher == null || launcher.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".bat")) {
            return problem("launcher", "Open the native Studio distribution to run the Codex project Bot.");
        }
        var run = Files.createTempDirectory(RUN_PREFIX).toRealPath();
        try {
            var working = Files.createDirectory(run.resolve("workspace"));
            var skills = Files.createDirectories(working.resolve(".agents/skills/dyontop-bot"));
            copyResource("/dyontop/agent/BOT-SKILL.md", skills.resolve("SKILL.md"));
            var schema = run.resolve("response.json");
            copyResource("/dyontop/agent/bot-response.json", schema);
            var context = run.resolve(CONTEXT);
            var payload = JSON.createObjectNode().put("schemaVersion", 1)
                    .put("endpoint", endpoint).put("actionToken", actionToken == null ? "" : actionToken)
                    .put("applicationData", applicationData.toAbsolutePath().normalize().toString());
            var scope = StudioProject.readWorkspace(workspace);
            scope.withObjectProperty("documents").retain("ontology", "mapping", "jdbc", "facts");
            payload.set("workspace", scope);
            if (project != null) payload.put("project", StudioAgentProject.root(project).toString());
            if (uiSession != null) payload.put("uiSession", uiSession.toString());
            byte[] data = JSON.writeValueAsBytes(payload);
            if (data.length > CONTEXT_LIMIT) throw new IllegalArgumentException("The Bot workspace exceeds its input limit.");
            // Only the Dy-Ontop stdio child reads this private session file. No credentials are put in Codex's input or environment.
            Files.write(context, data, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
            String prompt = "Use the $dyontop-bot skill. Reply in the user's language and finish with the required JSON response.\n\n"
                    + "User request:\n" + goal;
            try {
                var arguments = new ArrayList<>(options(working, launcher, context, schema));
                if (image != null) {
                    var attachment = run.resolve("studio-view.png");
                    if (!ImageIO.write(image, "PNG", attachment.toFile())) throw new IOException("Studio could not encode the screenshot.");
                    arguments.addAll(List.of("--image", attachment.toString()));
                }
                var reported = StudioAiCli.generate(CODEX, executable, prompt, working, arguments);
                return result(reported);
            } catch (StudioAiCli.Failure failure) {
                if (failure.reason.equals("upgrade")) return problem(failure.reason, failure.getMessage());
                if (!failure.reason.equals("provider")) return problem(failure.reason, "Codex could not return a valid Bot result.");
                var status = StudioCodexCli.inspect(override).path("state").asText();
                switch (status) {
                    case "signedOut": return problem(status, "Sign in using the official codex login command and try again.");
                    case "upgrade": return problem(status, "Update the official Codex CLI to use isolated Bot sessions.");
                    default: return problem("provider", "Codex could not complete this run. Check the connection, account limits and CLI status.");
                }
            }
        } finally {
            StudioAiCli.clean(run);
        }
    }

    static List<String> options(Path working, Path launcher, Path context, Path schema) throws IOException {
        // Adapted from Orca's per-invocation project trust override (MIT, a7598f09).
        // Trust applies only to the new, Studio-owned working directory so Codex can discover its native project skill.
        String projects = "projects={" + quote(working.toString()) + "={trust_level=\"trusted\"}}";
        String tools = "mcp_servers={dyontop={command=" + quote(launcher.toString()) + ",args=[\"agent\",\"mcp\",\"--codex-context\","
                + quote(context.toString()) + "],required=true,startup_timeout_sec=25,tool_timeout_sec=40}}";
        return List.of("-c", projects, "-c", tools, "--output-schema", schema.toString());
    }

    static ObjectNode readContext(Path file) throws IOException {
        var path = file.toAbsolutePath().normalize();
        var parent = path.getParent();
        if (parent == null || parent.getFileName() == null || !CONTEXT.equals(path.getFileName().toString())
                || !parent.getFileName().toString().startsWith(RUN_PREFIX) || !parent.equals(parent.toRealPath())) {
            throw new IllegalArgumentException("A Bot tool session must use a Studio-created local context.");
        }
        var context = JSON.readTree(StudioAgentProject.read(path, CONTEXT_LIMIT));
        if (!(context instanceof ObjectNode) || context.path("schemaVersion").asInt() != 1
                || !context.path("workspace").isObject() || !context.path("applicationData").isTextual()
                || !Path.of(context.path("applicationData").asText()).isAbsolute()) {
            throw new IllegalArgumentException("Invalid Studio Bot context.");
        }
        return (ObjectNode) context;
    }

    static ObjectNode result(ObjectNode response) throws StudioAiCli.Failure {
        String state = response.path("state").asText();
        String next = response.path("next").asText();
        String summary = response.path("summary").asText("").strip();
        if (!Set.of("ANSWERED", "NEEDS_YOU").contains(state) || !NEXT.contains(next)
                || (state.equals("ANSWERED") && !next.equals("NONE")) || !response.path("summary").isTextual()
                || summary.isBlank() || summary.length() > 5000 || response.size() != 3) throw new StudioAiCli.Failure("format");
        return JSON.createObjectNode().put("ok", true).put("state", state).put("next", next).put("summary", summary);
    }

    private static ObjectNode problem(String code, String message) {
        return JSON.createObjectNode().put("ok", false).put("code", code).put("message", message);
    }

    private static String quote(String value) throws IOException { return JSON.writeValueAsString(value); }

    private static void copyResource(String resource, Path output) throws IOException {
        try (var input = StudioCodexBot.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("The bundled Codex Bot resources are missing.");
            Files.copy(input, output);
        }
    }
}

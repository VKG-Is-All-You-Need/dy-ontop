package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static it.unibz.inf.ontop.studio.StudioWorkspaceTools.required;

/** Thin entry point for the command-line workspace client. Existing Ontop commands stay in their launcher. */
public final class StudioAgentCli {
    private static final Set<String> CONTEXT = Set.of("project", "workspace", "endpoint", "import-dir");

    private StudioAgentCli() {}

    public static void main(String[] args) {
        var output = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        System.setOut(System.err);
        try {
            // JDBC drivers may keep worker threads alive after the workspace and protocol stream close.
            System.exit(run(args, output));
        } catch (StudioToolValidationException e) {
            output.println(e.payload());
            System.exit(2);
        } catch (Exception e) {
            String message = message(e);
            output.println(JSON.createObjectNode().put("ok", false).put("message", message));
            System.exit(e instanceof IllegalArgumentException ? 2 : 1);
        }
    }

    static String message(Exception failure) {
        if (failure instanceof IllegalArgumentException || failure instanceof IOException) {
            String message = failure.getMessage();
            if (message != null && !message.isBlank()) return message.substring(0, Math.min(300, message.length()));
        }
        Throwable cursor = failure;
        while (cursor != null) {
            if (cursor instanceof java.sql.SQLException) {
                String sqlMsg = StudioToolValidationException.sanitizeSqlMessage(cursor.getMessage());
                if (!sqlMsg.isBlank()) {
                    return "SQL operation failed: " + sqlMsg;
                }
                break;
            }
            cursor = cursor.getCause();
        }
        return "The workspace operation failed (" + failure.getClass().getSimpleName() + ").";
    }

    static int run(String[] args, PrintStream output) throws Exception {
        if (args.length == 0 || args[0].equals("help") || args.length == 1 || args[1].equals("help")
                || Set.of("--help", "-h").contains(args[1])) {
            usage(args.length == 0 ? "" : args[0].equals("help") && args.length > 1 ? args[1] : args[0], output);
            return 0;
        }
        String command = args[1];
        if (args.length == 3 && Set.of("--help", "-h").contains(args[2])) {
            if (args[0].equals("workspace") && !command.equals("capabilities")) {
                var tool = StudioWorkspaceTools.Tool.command(command);
                output.println(tool.description);
                output.println("dyontop workspace " + command + " [--workspace file.zip | --project directory"
                        + (tool.arguments.contains("jdbc-file") ? " | --jdbc-file database.properties" : "") + "]"
                        + (tool.needsImportScope() ? " [--import-dir directory]" : "")
                        + (StudioWorkspaceTools.actionService(tool) ? " --endpoint URL" : ""));
                for (String name : tool.arguments) {
                    if (!name.equals("jdbc-file")) output.println("  --" + name + (name.equals("confirm") ? "" : " VALUE"));
                }
            } else usage(args[0], output);
            return 0;
        }
        if (args[0].equals("agent")) return agent(command, args, output);
        if (!args[0].equals("workspace")) throw new IllegalArgumentException("Choose an agent or workspace command.");
        if (command.equals("capabilities")) return print(output, StudioWorkspaceTools.capabilities());
        if (command.equals("project-ontology")) {
            var input = options(args, Set.of("project"));
            byte[] request = System.in.readNBytes(2 * StudioWorkspace.MAX_BYTES + 1);
            if (request.length > 2 * StudioWorkspace.MAX_BYTES) throw new IOException("The ontology request is too large");
            return print(output, StudioProjectOntology.command(Path.of(required(input, "project")), JSON.readTree(request)));
        }
        if (command.equals("project-sources")) {
            var input = options(args, Set.of("project"));
            byte[] request = System.in.readNBytes(256 * 1024 + 1);
            if (request.length > 256 * 1024) throw new IOException("The data sources request is too large");
            var registry = it.unibz.inf.ontop.studio.source.DataSourceRegistry.createDefault(StudioMain.dataDirectory());
            return print(output, registry.handleCommand(Path.of(required(input, "project")), JSON.readTree(request)));
        }
        if (command.equals("project-pipeline")) {
            var input = options(args, Set.of("project"));
            byte[] request = System.in.readNBytes(512 * 1024 + 1);
            if (request.length > 512 * 1024) throw new IOException("The pipeline request is too large");
            return print(output, it.unibz.inf.ontop.studio.datawindow.PipelineCommandHandler.handleCommand(
                    Path.of(required(input, "project")), JSON.readTree(request), StudioMain.dataDirectory()));
        }
        if (command.equals("project-modeler")) {
            var input = options(args, Set.of("project"));
            byte[] request = System.in.readNBytes(2 * StudioWorkspace.MAX_BYTES + 1);
            if (request.length > 2 * StudioWorkspace.MAX_BYTES) throw new IOException("The modeler request is too large");
            return print(output, it.unibz.inf.ontop.studio.modeler.ModelerCommandHandler.handleCommand(
                    Path.of(required(input, "project")), JSON.readTree(request), StudioMain.dataDirectory()));
        }
        if (command.equals("project-actions")) {
            var input = options(args, Set.of("project"));
            byte[] request = System.in.readNBytes(2 * StudioWorkspace.MAX_BYTES + 1);
            if (request.length > 2 * StudioWorkspace.MAX_BYTES) throw new IOException("The functions/actions request is too large");
            return print(output, it.unibz.inf.ontop.studio.function.FunctionActionCommandHandler.handleCommand(
                    Path.of(required(input, "project")), JSON.readTree(request), StudioMain.dataDirectory()));
        }
        var tool = StudioWorkspaceTools.Tool.command(command);
        var allowed = new HashSet<>(CONTEXT);
        allowed.addAll(tool.arguments);
        var input = options(args, allowed);
        try (var workspace = context(input, StudioWorkspaceTools.actionService(tool) || tool.canStartUnbound())) {
            return print(output, workspace.run(tool, input));
        }
    }

    private static int agent(String command, String[] args, PrintStream output) throws Exception {
        if (command.equals("ui-commands") || command.equals("ui-invoke")) {
            boolean invoke = command.equals("ui-invoke");
            var request = options(args, invoke ? Set.of("id", "catalog") : Set.of());
            request.put("operation", invoke ? "invoke" : "commands");
            return print(output, StudioUiBridge.call(StudioUiBridge.environment(), request));
        }
        if (Set.of("wiki-list", "wiki-read", "wiki-save").contains(command)) {
            var input = options(args, command.equals("wiki-list") ? Set.of("project") : command.equals("wiki-read")
                    ? Set.of("project", "title") : Set.of("project", "title", "markdown", "revision"));
            Path folder = project(input);
            switch (command) {
                case "wiki-list": return print(output, StudioWiki.list(folder));
                case "wiki-read": return print(output, StudioWiki.read(folder, required(input, "title")));
                default:
                    return print(output, StudioWiki.save(folder, required(input, "title"),
                            wikiMarkdown(input), required(input, "revision")));
            }
        }
        if (command.equals("skill")) {
            if (args.length != 2) throw new IllegalArgumentException("Use dyontop agent skill to print the skill.");
            output.print(new String(StudioAgentProject.skill(), StandardCharsets.UTF_8));
            return 0;
        }
        if (command.equals("codex-status")) {
            var input = options(args, Set.of("codex"));
            return print(output, StudioCodexCli.inspect(input.path("codex").asText("")));
        }
        if (command.equals("business-skills")) {
            return print(output, StudioBusinessSkill.list(project(options(args, Set.of("project")))));
        }
        if (command.equals("bot")) {
            var input = options(args, Set.of("project", "workspace", "endpoint", "codex", "goal"));
            try (var workspace = context(input, false)) {
                var draft = workspace.activeDraft();
                var endpoint = input.path("endpoint").asText(draft == null ? "" : draft.path("business").path("endpoint").asText());
                return print(output, StudioCodexBot.run(input.path("codex").asText(""), required(input, "goal"), draft,
                        endpoint, System.getenv("DYONTOP_ACTION_TOKEN"), StudioMain.dataDirectory(), wikiProject(input),
                        StudioUiBridge.environment(), null));
            }
        }
        if (command.equals("mcp")) {
            if (args.length > 2 && (args[2].equals("--session-context") || args[2].equals("--codex-context"))) {
                String contextFlag = args[2].substring(2);
                var input = options(args, Set.of(contextFlag));
                var context = StudioCodexBot.readContext(Path.of(required(input, contextFlag)));
                var draft = (ObjectNode) context.get("workspace");
                try (var workspace = new StudioWorkspaceTools(draft, context.path("endpoint").asText(),
                        context.path("actionToken").asText(), bundle(), null, null,
                        Path.of(context.path("applicationData").asText()))) {
                    new StudioAgentMcp(workspace, true, contextPath(context, "project"), contextPath(context, "uiSession"))
                            .serve(System.in, output);
                }
                return 0;
            }
            var input = options(args, CONTEXT);
            var session = StudioUiBridge.environment();
            if (session != null && !input.has("project") && !input.has("workspace") && !input.has("import-dir")) {
                input.put("project", project(input).toString());
            }
            try (var workspace = context(input, session != null)) {
                new StudioAgentMcp(workspace, false, wikiProject(input), session).serve(System.in, output);
            } catch (Exception failure) {
                System.err.println(message(failure));
                return 1;
            }
            return 0;
        }
        if (Set.of("create", "versions", "version", "save-version", "restore-version", "git-history").contains(command)) {
            return projectHistory(command, args, output);
        }
        Set<String> allowed = command.equals("preview") ? Set.of("project", "provider")
                : command.equals("install") ? Set.of("project", "workspace", "provider") : Set.of("project");
        var input = options(args, allowed);
        Path project = project(input);
        var placement = StudioAgentProject.Placement.parse(input.path("provider").asText("shared"));
        switch (command) {
            case "preview":
                return print(output, StudioAgentProject.preview(project, placement, false));
            case "install":
                Path archive = Path.of(required(input, "workspace"));
                return print(output, StudioAgentProject.install(project, placement,
                        archive.isAbsolute() ? archive : project.resolve(archive), null));
            case "status":
                return print(output, StudioAgentProject.status(project));
            case "detach":
                return print(output, StudioAgentProject.detach(project));
            default:
                throw new IllegalArgumentException("Unknown project Agent command. Use dyontop agent --help.");
        }
    }

    private static int projectHistory(String command, String[] args, PrintStream output) throws Exception {
        Set<String> available;
        switch (command) {
            case "create": available = Set.of("project", "name"); break;
            case "versions": available = Set.of("project", "limit", "offset"); break;
            case "version": available = Set.of("project", "revision"); break;
            case "save-version": available = Set.of("project", "workspace"); break;
            case "restore-version": available = Set.of("project", "revision", "out", "confirm"); break;
            default: available = Set.of("project"); break;
        }
        var input = options(args, available);
        var path = project(input).toAbsolutePath().normalize();
        if (command.equals("create")) {
            if (!input.has("project") || path.getFileName() == null) throw new IllegalArgumentException("Select a new --project folder.");
            var history = StudioAgentHistory.create(path, input.path("name").asText(path.getFileName().toString()));
            return print(output, JSON.createObjectNode().put("ok", true).put("project", history.project().toString())
                    .put("name", history.name()));
        }
        var history = StudioAgentHistory.open(path);
        switch (command) {
            case "versions": return print(output, history.history(input.path("limit").asInt(50), input.path("offset").asInt(0)));
            case "version": return print(output, history.version(input.path("revision").asText("latest")));
            case "save-version":
                var source = StudioAgentProject.local(history.project(), required(input, "workspace"));
                return print(output, history.record(StudioWorkspace.openArchive(source), "saved"));
            case "restore-version":
                if (input.path("confirm").asBoolean()) {
                    if (input.has("out")) throw new IllegalArgumentException("Choose a new export or confirm a project restoration.");
                    return print(output, history.restore(input.path("revision").asText("previous"), null));
                }
                Path destination = Path.of(required(input, "out")).toAbsolutePath().normalize();
                if (!destination.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                    throw new IllegalArgumentException("Choose a new workspace ZIP as the output.");
                }
                StudioAgentProject.allowExport(destination);
                byte[] bytes = StudioWorkspaceTools.cleanArchive(history.draft(input.path("revision").asText("latest")));
                Files.write(destination, bytes, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
                return print(output, JSON.createObjectNode().put("ok", true).put("workspace", destination.toString()));
            case "git-history": return print(output, history.enableGit());
            default: throw new IllegalArgumentException("Choose a project history command.");
        }
    }

    private static StudioWorkspaceTools context(ObjectNode input, boolean optional) throws Exception {
        if (input.has("workspace") && input.has("project")
                || input.has("jdbc-file") && (input.has("project") || input.has("workspace"))) {
            throw new IllegalArgumentException("Choose one data source: a workspace ZIP, a project or a JDBC properties file.");
        }
        Path archive = null;
        ObjectNode saved = null;
        if (input.has("workspace")) archive = Path.of(required(input, "workspace"));
        Path importDirectory = input.has("import-dir") ? StudioAgentProject.root(Path.of(required(input, "import-dir"))) : null;
        if (archive == null && !input.has("jdbc-file") && (!optional || input.has("project"))) {
            Path selected = input.has("project") || importDirectory == null ? project(input) : importDirectory;
            var ontology = input.has("project") ? StudioProjectOntology.open(selected) : null;
            if (ontology != null && ontology.configured()) {
                saved = ontology.draft();
            } else {
                var history = StudioAgentHistory.find(selected);
                if (history != null) saved = history.draft("latest");
                else archive = importDirectory == null && !optional ? StudioAgentProject.workspace(selected)
                        : StudioAgentProject.attachedWorkspace(selected);
            }
        }
        String password = System.getenv("DYONTOP_JDBC_PASSWORD");
        ObjectNode draft = input.has("jdbc-file") ? StudioWorkspaceTools.connectionDraft(input, password)
                : saved != null ? StudioWorkspaceTools.withPassword(saved, password)
                : archive == null ? null : StudioWorkspaceTools.withPassword(StudioWorkspace.openArchive(archive), password);
        String endpoint = input.path("endpoint").asText("");
        Path sourcesRoot = input.has("project") ? project(input) : importDirectory;
        return new StudioWorkspaceTools(draft, endpoint, System.getenv("DYONTOP_ACTION_TOKEN"), bundle(),
                importDirectory, password, StudioMain.dataDirectory(), sourcesRoot);
    }

    private static Path bundle() throws java.net.URISyntaxException {
        String assigned = System.getProperty("dyontop.home");
        if (assigned != null) return Path.of(assigned);
        return Path.of(StudioAgentCli.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent().getParent();
    }

    static Path localLauncher() {
        String system = System.getProperty("os.name");
        boolean windows = system.startsWith("Windows");
        String name = windows ? "dyontop.exe" : "dyontop";
        String application = System.getProperty("jpackage.app-path", "");
        String distribution = System.getProperty("dyontop.home", "");
        Path executable;
        if (!application.isBlank()) {
            executable = Path.of(application).toAbsolutePath().getParent().resolve(name);
        } else if (!distribution.isBlank()) {
            executable = Path.of(distribution).toAbsolutePath().resolve(windows ? "dyontop.bat" : "dyontop");
        } else {
            try {
                Path app = bundle();
                if (!Files.isRegularFile(app.resolve("workspace-cli.jar"))) return null;
                Path directory = app.getParent();
                if (system.startsWith("Mac")) directory = directory.resolve("MacOS");
                else if (!windows) directory = directory.getParent().resolve("bin");
                executable = directory.resolve(name);
            } catch (java.net.URISyntaxException invalid) {
                return null;
            }
        }
        return Files.isRegularFile(executable) ? executable : null;
    }

    private static Path project(ObjectNode input) {
        return Path.of(input.path("project").asText("."));
    }

    private static Path wikiProject(ObjectNode input) {
        return input.has("workspace") || input.has("import-dir") && !input.has("project") ? null : project(input);
    }

    private static Path contextPath(ObjectNode context, String field) {
        return context.path(field).isTextual() ? Path.of(context.path(field).asText()) : null;
    }

    static String wikiMarkdown(ObjectNode input) {
        if (!input.path("markdown").isTextual()) throw new IllegalArgumentException("Supply Markdown note text.");
        return input.path("markdown").asText();
    }

    private static ObjectNode options(String[] args, Set<String> allowed) throws IOException {
        var result = JSON.createObjectNode();
        for (int i = 2; i < args.length; i++) {
            String option = args[i];
            if (!option.startsWith("--") || !allowed.contains(option.substring(2)) || result.has(option.substring(2))) {
                throw new IllegalArgumentException("An option is unknown or repeated. See command help.");
            }
            String name = option.substring(2);
            if (name.equals("confirm")) {
                result.put(name, true);
                continue;
            }
            if (++i == args.length || args[i].startsWith("--")) throw new IllegalArgumentException("Supply a value for " + option + ".");
            String value = args[i];
            if (StudioWorkspaceTools.numeric(name)) {
                try { result.put(name, Integer.parseInt(value)); }
                catch (NumberFormatException e) { throw new IllegalArgumentException("Expected an integer for " + option + "."); }
            } else if (StudioWorkspaceTools.objectArgument(name)) {
                var node = JSON.readTree(value);
                if (node == null || !node.isObject()) throw new IllegalArgumentException("Supply a JSON parameter object.");
                result.set(name, node);
            } else result.put(name, value);
        }
        return result;
    }

    private static int print(PrintStream output, ObjectNode result) {
        output.println(result);
        return result.path("ok").asBoolean() ? 0 : 1;
    }

    private static void usage(String group, PrintStream output) {
        if (group.isEmpty() || group.equals("--help") || group.equals("-h") || group.equals("help")) {
            output.println("Dynamic Ontop Workspace CLI");
            output.println("  dyontop agent --help       Attach or inspect a project and start a stdio MCP server");
            output.println("  dyontop workspace --help   Explore a live ontology and work with its Actions");
        } else if (group.equals("agent")) {
            output.println("dyontop agent preview|install|status|detach [--project DIR] [--provider shared|claude|both]"
                    + "\n    install takes --workspace PROJECT_RELATIVE_ZIP"
                    + "\n    skill prints the project skill"
                    + "\n    business-skills [--project DIR] lists saved business Action skills"
                    + "\n    wiki-list [--project DIR]"
                    + "\n    wiki-read [--project DIR] --title TITLE"
                    + "\n    wiki-save [--project DIR] --title TITLE --markdown TEXT --revision (new | REVISION)"
                    + "\n    ui-commands lists commands in a Studio-launched Agent session"
                    + "\n    ui-invoke --id ID --catalog TOKEN requests one discovered Studio command"
                    + "\n    mcp starts a local stdio tool server [--project DIR | --workspace ZIP] [--import-dir DIR] [--endpoint URL]"
                    + "\n    codex-status [--codex EXECUTABLE]"
                    + "\n    bot [--project DIR | --workspace ZIP] [--endpoint URL] [--codex EXECUTABLE] --goal TEXT"
                    + "\n    create --project NEW_DIR [--name LABEL]"
                    + "\n    versions --project DIR [--limit N] [--offset N]"
                    + "\n    version --project DIR [--revision ID]"
                    + "\n    git-history --project DIR"
                    + "\n    save-version --project DIR --workspace PROJECT_RELATIVE_ZIP"
                    + "\n    restore-version --project DIR [--revision ID] (--out NEW_ZIP | --confirm)");
        } else {
            output.println("dyontop workspace capabilities");
            for (var tool : StudioWorkspaceTools.Tool.values()) output.printf("  %-18s %s%n", tool.command(), tool.description);
        }
    }
}

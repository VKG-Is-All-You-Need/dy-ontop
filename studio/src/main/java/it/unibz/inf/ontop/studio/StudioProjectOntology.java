package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioProjectOntology {
    static final String MANIFEST = "dyontop.json";
    private static final int MAX_MANIFEST = 16 * 1024;
    private static final Set<String> ROLES = Set.of("ontology", "mapping", "lenses", "shapes", "functions", "jdbc", "facts", "definitions",
            "writes", "workflows", "server", "identities", "query", "business");
    private static final Map<String, String> DEPLOYMENT_FILES = Map.ofEntries(
            Map.entry("ontology.file", "ontology"),
            Map.entry("obda.file", "mapping"),
            Map.entry("lenses.file", "lenses"),
            Map.entry("shapes.file", "shapes"),
            Map.entry("functions.file", "functions"),
            Map.entry("actions.file", "definitions"),
            Map.entry("action-mappings.file", "writes"),
            Map.entry("workflows.file", "workflows"),
            Map.entry("identities.file", "identities"));
    private final Path root;
    private final ObjectNode configuration;
    private final byte[] manifest;
    private final StudioAgentHistory history;

    private StudioProjectOntology(Path root, ObjectNode configuration, byte[] manifest, StudioAgentHistory history) {
        this.root = root;
        this.configuration = configuration;
        this.manifest = manifest;
        this.history = history;
    }

    static StudioProjectOntology open(Path directory) throws Exception {
        Path root = StudioAgentProject.root(directory);
        Path file = StudioAgentProject.local(root, MANIFEST);
        byte[] bytes = bytes(file, MAX_MANIFEST);
        if (bytes != null) {
            var config = parse(root, JSON.readTree(bytes));
            return new StudioProjectOntology(root, config, bytes,
                    config.has("workspace") ? null : StudioAgentHistory.find(root));
        }
        var config = empty();
        var history = StudioAgentHistory.find(root);
        if (history != null) return new StudioProjectOntology(root, config, null, history);
        Path archive = StudioAgentProject.attachedWorkspace(root);
        if (archive == null) {
            var conventional = StudioAgentProject.local(root, "workspace.zip");
            if (Files.isRegularFile(conventional, LinkOption.NOFOLLOW_LINKS)) archive = conventional;
        }
        if (archive != null) config.put("workspace", root.relativize(archive).toString().replace('\\', '/'));
        return new StudioProjectOntology(root, config, null, null);
    }

    boolean configured() {
        return history != null || configuration.has("workspace") || !configuration.path("files").isEmpty();
    }

    ObjectNode draft() throws Exception {
        var draft = archive();
        long size = draft.toString().getBytes(StandardCharsets.UTF_8).length;
        var bindings = configuration.path("files").fields();
        while (bindings.hasNext()) {
            var entry = bindings.next();
            String role = entry.getKey();
            if (role.equals("identities")) continue;
            String name = entry.getValue().asText();
            byte[] source = bytes(projectFile(root, name), StudioWorkspace.MAX_BYTES);
            if (source == null) throw new IOException("Project file is missing: " + name);
            size += source.length;
            if (size > StudioWorkspace.MAX_BYTES * 2L) throw new IOException("The ontology configuration is too large");
            String content = decode(source);
            if (role.equals("business")) draft.set("business", StudioProject.cleanSettings(JSON.readTree(content)));
            else draft.withObjectProperty("documents").put(role, content);
            if (role.equals("mapping")) draft.put("format", name.toLowerCase(Locale.ROOT).endsWith(".obda") ? "obda" : "r2rml");
            if (role.equals("jdbc")) resolveDuckDb(draft, StudioAgentProject.local(root, name).getParent());
        }
        return draft;
    }

    static ObjectNode command(Path directory, JsonNode input) throws Exception {
        if (input == null || !input.isObject()) throw new IllegalArgumentException("Supply a project configuration request.");
        var project = open(directory);
        switch (input.path("operation").asText()) {
            case "read": return project.status();
            case "save": return project.save(input.path("config"), input.path("revision").asText());
            case "read-file": return project.readFile(input.path("role").asText());
            case "save-file": return project.saveFile(input);
            case "save-role-file": return project.saveRoleFile(input);
            case "prepare-deployment": return project.prepareDeployment(Path.of(input.path("directory").asText()));
            default: throw new IllegalArgumentException("Unknown project ontology configuration operation.");
        }
    }

    private ObjectNode status() throws Exception {
        return JSON.createObjectNode().put("ok", true).put("configured", configured())
                .put("revision", revision(manifest))
                .put("graphAvailable", history != null || configuration.has("workspace")
                        || Set.of("ontology", "mapping", "facts").stream().anyMatch(configuration.path("files")::has))
                .set("config", configuration);
    }

    private ObjectNode save(JsonNode input, String expected) throws Exception {
        var config = parse(root, input);
        Path file = StudioAgentProject.local(root, MANIFEST);
        checkRevision(bytes(file, MAX_MANIFEST), expected);
        byte[] next = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(config);
        if (next.length > MAX_MANIFEST) throw new IOException("The ontology manifest is too large");
        replace(file, next);
        return open(root).status();
    }

    private ObjectNode readFile(String role) throws Exception {
        Path file = fileFor(role);
        byte[] current = file == null ? null : bytes(file, StudioWorkspace.MAX_BYTES);
        String content;
        if (current != null) content = decode(current);
        else {
            var draft = archive();
            var inherited = role.equals("business") ? draft.path("business") : draft.path("documents").path(role);
            content = inherited.isObject() ? JSON.writerWithDefaultPrettyPrinter().writeValueAsString(inherited)
                    : inherited.asText("");
        }
        return JSON.createObjectNode().put("ok", true).put("content", content).put("revision", revision(current))
                .put("inherited", current == null && !content.isEmpty());
    }

    private ObjectNode saveFile(JsonNode input) throws Exception {
        checkRevision(manifest, input.path("configRevision").asText());
        String role = input.path("role").asText();
        Path file = fileFor(role);
        if (file == null) throw new IllegalArgumentException("Set a project-relative path for this configuration file first.");
        var content = input.path("content");
        if (!content.isTextual()) throw new IllegalArgumentException("Supply configuration text.");
        byte[] next = content.asText().getBytes(StandardCharsets.UTF_8);
        if (next.length > StudioWorkspace.MAX_BYTES) throw new IOException("The project file exceeds 1 MiB");
        if (role.equals("business")) StudioProject.cleanSettings(JSON.readTree(next));
        checkRevision(bytes(file, StudioWorkspace.MAX_BYTES), input.path("revision").asText());
        Files.createDirectories(file.getParent());
        replace(fileFor(role), next);
        return readFile(role);
    }

    private ObjectNode saveRoleFile(JsonNode input) throws Exception {
        checkRevision(manifest, input.path("configRevision").asText(""));
        String role = input.path("role").asText("");
        if (!ROLES.contains(role)) throw new IllegalArgumentException("Choose a supported configuration file.");
        String requestedPath = input.has("path") && input.get("path").isTextual()
                ? input.get("path").asText("").trim() : "";
        String existingPath = configuration.path("files").path(role).asText("");
        String targetRel = requestedPath.isEmpty() ? existingPath : requestedPath.replace('\\', '/');
        if (targetRel.isEmpty()) {
            throw new IllegalArgumentException("Set a project-relative path for this configuration file first.");
        }
        Path targetFile = projectFile(root, targetRel);
        // Validate path uniqueness against workspace ZIP and other roles before writing any bytes.
        ObjectNode nextConfig = configuration.deepCopy();
        nextConfig.withObjectProperty("files").put(role, targetRel);
        parse(root, nextConfig);

        byte[] existingBytes = bytes(targetFile, StudioWorkspace.MAX_BYTES);
        if (input.has("revision") && existingBytes != null && !input.path("ignoreFileRevision").asBoolean(false)) {
            checkRevision(existingBytes, input.path("revision").asText(""));
        }

        byte[] next;
        if (input.has("content") && input.get("content").isTextual()) {
            next = input.get("content").asText().getBytes(StandardCharsets.UTF_8);
        } else if (existingBytes != null && !input.path("useInherited").asBoolean(false)) {
            next = existingBytes;
        } else {
            var draft = archive();
            var inherited = role.equals("business") ? draft.path("business") : draft.path("documents").path(role);
            String inheritedText = inherited.isObject()
                    ? JSON.writerWithDefaultPrettyPrinter().writeValueAsString(inherited)
                    : inherited.asText("");
            next = inheritedText.getBytes(StandardCharsets.UTF_8);
        }
        if (next.length > StudioWorkspace.MAX_BYTES) throw new IOException("The project file exceeds 1 MiB");
        if (role.equals("business") && next.length > 0) {
            String text = decode(next).trim();
            if (!text.isEmpty()) {
                StudioProject.cleanSettings(JSON.readTree(text));
            }
        }
        // Write file atomically FIRST so dyontop.json never points to a missing role file.
        Files.createDirectories(targetFile.getParent());
        replace(targetFile, next);

        if (!targetRel.equals(existingPath)) {
            byte[] manifestBytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(nextConfig);
            if (manifestBytes.length > MAX_MANIFEST) throw new IOException("The ontology manifest is too large");
            replace(StudioAgentProject.local(root, MANIFEST), manifestBytes);
        }

        var reloaded = open(root);
        ObjectNode out = JSON.createObjectNode()
                .put("ok", true)
                .put("role", role)
                .put("path", targetRel)
                .put("fileRevision", revision(next))
                .put("revision", revision(next))
                .put("content", decode(next))
                .put("inherited", false);
        out.set("status", reloaded.status());
        return out;
    }

    private ObjectNode prepareDeployment(Path directory) throws Exception {
        Path server = fileFor("server");
        if (server == null) throw new IllegalArgumentException("Set an Action deployment file in project configuration.");
        var settings = new Properties();
        try (var reader = new StringReader(decode(StudioAgentProject.read(server, StudioWorkspace.MAX_BYTES)))) {
            settings.load(reader);
        }
        for (var entry : DEPLOYMENT_FILES.entrySet()) {
            Path file = fileFor(entry.getValue());
            if (file == null && settings.containsKey(entry.getKey())) {
                Path selected = server.getParent().resolve(settings.getProperty(entry.getKey())).normalize();
                file = projectFile(root, root.relativize(selected).toString());
            }
            if (file != null) settings.setProperty(entry.getKey(), file.toString());
        }
        Path target = StudioAgentProject.root(directory).resolve("deployment.properties");
        try (var output = Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW)) {
            settings.store(output, null);
        }
        return JSON.createObjectNode().put("ok", true).put("deployment", target.toString());
    }

    private Path fileFor(String role) throws IOException {
        if (!ROLES.contains(role)) throw new IllegalArgumentException("Choose a supported configuration file.");
        String path = configuration.path("files").path(role).asText();
        return path.isEmpty() ? null : projectFile(root, path);
    }

    private ObjectNode archive() throws Exception {
        if (configuration.has("workspace")) {
            return StudioWorkspace.openArchive(projectFile(root, configuration.path("workspace").asText()));
        }
        if (history != null) return history.draft("latest");
        var draft = JSON.createObjectNode().put("format", "obda");
        draft.putObject("documents");
        return draft;
    }

    private static ObjectNode empty() {
        var config = JSON.createObjectNode().put("schemaVersion", 1);
        config.putObject("files");
        return config;
    }

    private static ObjectNode parse(Path root, JsonNode input) throws IOException {
        if (input == null || !input.isObject() || !input.path("schemaVersion").isIntegralNumber()
                || input.path("schemaVersion").asInt() != 1) {
            throw new IllegalArgumentException("dyontop.json requires schemaVersion 1.");
        }
        var keys = input.fieldNames();
        while (keys.hasNext()) {
            if (!Set.of("schemaVersion", "workspace", "files", "actionEndpoint").contains(keys.next())) {
                throw new IllegalArgumentException("Unknown setting in dyontop.json.");
            }
        }
        var result = empty();
        var paths = new HashSet<Path>();
        if (input.has("workspace")) {
            String path = relative(input.path("workspace"));
            if (!path.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                throw new IllegalArgumentException("Choose a Studio workspace ZIP within this project.");
            }
            paths.add(projectFile(root, path));
            result.put("workspace", path);
        }
        if (input.has("actionEndpoint")) {
            var address = input.path("actionEndpoint");
            if (!address.isTextual()) throw new IllegalArgumentException("Enter an Action service URL.");
            result.put("actionEndpoint", StudioActions.checkedEndpoint(address.asText()).toString());
        }
        if (input.has("files") && !input.path("files").isObject()) {
            throw new IllegalArgumentException("Set files to an object of project-relative paths.");
        }
        var files = input.path("files").fields();
        while (files.hasNext()) {
            var entry = files.next();
            String path = relative(entry.getValue());
            if (!ROLES.contains(entry.getKey()) || !paths.add(projectFile(root, path))) {
                throw new IllegalArgumentException("Choose a different project file for each supported role.");
            }
            result.withObjectProperty("files").put(entry.getKey(), path);
        }
        return result;
    }

    private static String relative(JsonNode path) {
        if (!path.isTextual() || path.asText().isBlank() || path.asText().length() > 1024) {
            throw new IllegalArgumentException("Enter a project-relative file path.");
        }
        return path.asText().replace('\\', '/');
    }

    private static Path projectFile(Path root, String name) throws IOException {
        Path relative = Path.of(name);
        for (Path part : relative) {
            if (part.toString().equalsIgnoreCase(".git") || part.toString().contains(":")) {
                throw new IllegalArgumentException("Choose an ontology configuration file inside the project.");
            }
        }
        Path file = StudioAgentProject.local(root, name);
        if (file.equals(root) || file.equals(root.resolve(MANIFEST))
                || file.equals(root.resolve(StudioAgentProject.MANIFEST))) {
            throw new IllegalArgumentException("Choose an ontology configuration file inside the project.");
        }
        return file;
    }

    private void resolveDuckDb(ObjectNode draft, Path directory) throws IOException {
        var settings = StudioProject.jdbc(draft.path("documents").path("jdbc").asText());
        String url = settings.getProperty("jdbc.url", "");
        String prefix = "jdbc:duckdb:";
        if (!url.startsWith(prefix)) return;
        String database = url.substring(prefix.length());
        if (database.isBlank() || database.equals(":memory:") || Path.of(database).isAbsolute()) return;
        Path path = projectFile(root, root.relativize(directory.resolve(database).normalize()).toString());
        settings.setProperty("jdbc.url", prefix + path);
        draft.withObjectProperty("documents").put("jdbc", StudioProject.store(settings));
    }

    private static byte[] bytes(Path path, int limit) throws IOException {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? StudioAgentProject.read(path, limit) : null;
    }

    private static String decode(byte[] source) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(source)).toString();
    }

    private static String revision(byte[] content) throws Exception {
        return content == null ? "" : Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static void checkRevision(byte[] current, String expected) throws Exception {
        if (!revision(current).equals(expected)) throw new IOException("This configuration changed on disk. Reload it and try again.");
    }

    private static void replace(Path file, byte[] content) throws IOException {
        Path stage = Files.createTempFile(file.getParent(), ".dyontop-", ".tmp");
        try {
            Files.write(stage, content);
            Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(stage);
        }
    }
}

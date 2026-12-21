package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Owns only the explicitly attached project's manifest and the recorded skill files. */
final class StudioAgentProject {
    static final String MANIFEST = ".dyontop/agent.json";
    static final String SNAPSHOT = ".dyontop/workspace.zip";
    static final String LOCK = ".dyontop/agent.lock";
    private static final String OWNER = "dyontop-project-agent";
    private static final String SHARED_SKILL = ".agents/skills/dyontop-workspace/SKILL.md";
    private static final String CLAUDE_SKILL = ".claude/skills/dyontop-workspace/SKILL.md";
    private static final int MAX_MANIFEST = 8192;
    private static final int MAX_SKILL = 32 * 1024;

    enum Placement {
        SHARED(List.of(SHARED_SKILL)), CLAUDE(List.of(CLAUDE_SKILL)), BOTH(List.of(SHARED_SKILL, CLAUDE_SKILL));

        final List<String> paths;
        Placement(List<String> paths) { this.paths = paths; }

        static Placement parse(String value) {
            switch (value.toLowerCase(Locale.ROOT)) {
                case "codex":
                case "gemini":
                case "opencode":
                case "shared": return SHARED;
                case "claude": return CLAUDE;
                case "both": return BOTH;
                default: throw new IllegalArgumentException("Choose shared, claude or both for skill placement.");
            }
        }
    }

    private StudioAgentProject() {}

    static byte[] skill() throws IOException {
        try (var input = StudioAgentProject.class.getResourceAsStream("/dyontop/agent/SKILL.md")) {
            if (input == null) throw new IOException("Dy-Ontop's workspace skill is missing from the bundle.");
            return input.readAllBytes();
        }
    }

    static ObjectNode preview(Path directory, Placement placement, boolean snapshot) throws Exception {
        Path root = root(directory);
        var result = JSON.createObjectNode().put("ok", true).put("project", root.toString()).put("scope", "project")
                .put("lock", LOCK);
        var manifest = manifest(root);
        var recorded = manifest == null ? placement : Placement.valueOf(manifest.path("placement").asText());
        var files = result.putArray("files");
        for (String path : recorded.paths) files.add(path);
        files.add(MANIFEST);
        if (manifest != null) files.add(manifest.path("workspace").asText());
        else if (snapshot) files.add(SNAPSHOT);
        Path saved = snapshot ? local(root, SNAPSHOT) : null;
        boolean existingSnapshot = saved != null && Files.isRegularFile(saved, LinkOption.NOFOLLOW_LINKS);
        result.put("existingSnapshot", existingSnapshot);
        var conflicts = result.putArray("conflicts");
        if (Files.exists(local(root, LOCK), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(local(root, LOCK), LinkOption.NOFOLLOW_LINKS)) conflicts.add(LOCK);
        if (manifest != null) {
            for (String path : recorded.paths) if (state(root, path, manifest).equals("changed")) conflicts.add(path);
            result.put("placement", recorded.name());
        } else {
            for (var file : files) {
                String name = file.asText();
                if (name.equals(SNAPSHOT) && existingSnapshot) continue;
                if (Files.exists(local(root, name), LinkOption.NOFOLLOW_LINKS)) conflicts.add(name);
            }
        }
        return result.put("attached", manifest != null);
    }

    static ObjectNode install(Path directory, Placement placement, Path workspace, byte[] snapshot) throws Exception {
        Path root = root(directory);
        var wanted = preview(root, placement, snapshot != null);
        if (!wanted.path("conflicts").isEmpty()) throw new IllegalArgumentException("Resolve project file conflicts before attaching the skill.");
        return locked(root, () -> attach(root, placement, workspace, snapshot));
    }

    private static ObjectNode attach(Path root, Placement placement, Path workspace, byte[] snapshot) throws Exception {
        String archive = SNAPSHOT;
        if (snapshot == null) {
            Path selected = workspace.toAbsolutePath().normalize();
            if (!selected.startsWith(root) || selected.equals(root)) throw new IllegalArgumentException("Choose a workspace ZIP within the selected project.");
            archive = root.relativize(selected).toString().replace(java.io.File.separatorChar, '/');
            StudioWorkspace.openArchive(local(root, archive));
        }
        var wanted = preview(root, placement, snapshot != null);
        if (!wanted.path("conflicts").isEmpty()) throw new IllegalArgumentException("Resolve project file conflicts before attaching the skill.");
        var existing = manifest(root);
        if (existing != null && !archive.equals(existing.path("workspace").asText())) {
            throw new IllegalArgumentException("This project already points to a different workspace. Detach it first.");
        }
        if (existing != null && !placement.name().equals(existing.path("placement").asText())) {
            throw new IllegalArgumentException("Detach the recorded skill before changing its placement.");
        }
        byte[] body = skill();
        if (existing != null && !digest(body).equals(existing.path("skillDigest").asText())) {
            throw new IllegalArgumentException("Detach the older recorded skill before installing this version.");
        }
        var created = new ArrayList<Path>();
        try {
            if (snapshot != null && existing == null) {
                if (wanted.path("existingSnapshot").asBoolean()) StudioWorkspace.openArchive(local(root, archive));
                else create(root, archive, snapshot, created);
            }
            if (!Files.isRegularFile(local(root, archive), LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("The project workspace ZIP is missing.");
            }
            for (String path : placement.paths) {
                if (!Files.exists(local(root, path), LinkOption.NOFOLLOW_LINKS)) create(root, path, body, created);
            }
            if (existing == null) {
                var record = JSON.createObjectNode().put("schemaVersion", 1).put("managedBy", OWNER)
                        .put("workspace", archive).put("placement", placement.name()).put("skillDigest", digest(body));
                Path launcher = StudioAgentCli.localLauncher();
                if (launcher != null) record.put("launcher", launcher.toString());
                create(root, MANIFEST, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(record), created);
            }
        } catch (Exception failure) {
            rollbackCreated(root, created, failure);
            throw failure;
        }
        return status(root);
    }

    static ObjectNode status(Path directory) throws Exception {
        Path root = root(directory);
        var result = JSON.createObjectNode().put("ok", true).put("project", root.toString()).put("scope", "project");
        var manifest = manifest(root);
        if (manifest == null) return result.put("attached", false);
        String archive = manifest.path("workspace").asText();
        result.put("attached", true).put("workspace", archive)
                .put("workspacePresent", Files.isRegularFile(local(root, archive), LinkOption.NOFOLLOW_LINKS));
        if (manifest.path("launcher").isTextual()) result.set("launcher", manifest.path("launcher"));
        var files = result.putArray("skills");
        for (var path : Placement.valueOf(manifest.path("placement").asText()).paths) {
            files.addObject().put("path", path).put("state", state(root, path, manifest));
        }
        result.put("mcpCommand", "dyontop agent mcp --project .");
        return result;
    }

    static ObjectNode detach(Path directory) throws Exception {
        Path root = root(directory);
        if (manifest(root) == null) return status(root);
        return locked(root, () -> remove(root));
    }

    private static ObjectNode remove(Path root) throws Exception {
        var manifest = manifest(root);
        if (manifest == null) return status(root);
        var preserved = JSON.createArrayNode();
        for (String name : Placement.valueOf(manifest.path("placement").asText()).paths) {
            String state = state(root, name, manifest);
            if (state.equals("managed")) Files.delete(local(root, name));
            else if (state.equals("changed")) preserved.add(name);
        }
        Files.delete(local(root, MANIFEST));
        var result = status(root).put("workspace", manifest.path("workspace").asText());
        result.set("preservedSkills", preserved);
        return result;
    }

    static ObjectNode locked(Path root, StudioRun.Work<ObjectNode> work) throws Exception {
        ensureDirectory(root, ".dyontop");
        Path lock = local(root, LOCK);
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            try (var acquired = channel.tryLock()) {
                if (acquired != null) return work.execute();
            } catch (OverlappingFileLockException ignored) {
                // Another caller in this process is changing the same project.
            }
        }
        throw new IOException("Another Dy-Ontop process is changing this project's Agent setup.");
    }

    static Path workspace(Path directory) throws Exception {
        var workspace = attachedWorkspace(directory);
        if (workspace == null) throw new IllegalArgumentException("Attach this project first or pass --workspace.");
        return workspace;
    }

    static Path attachedWorkspace(Path directory) throws Exception {
        Path root = root(directory);
        var manifest = manifest(root);
        return manifest == null ? null : local(root, manifest.path("workspace").asText());
    }

    static void allowExport(Path path) throws IOException {
        permitted(path);
        var parent = path.getParent();
        if (parent == null || !Files.isDirectory(parent) || !parent.toRealPath().equals(parent)) {
            throw new IllegalArgumentException("Choose an existing output directory with a direct path.");
        }
    }

    private static ObjectNode manifest(Path root) throws Exception {
        Path path = local(root, MANIFEST);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        var data = JSON.readTree(read(path, MAX_MANIFEST));
        if (!(data instanceof ObjectNode) || !OWNER.equals(data.path("managedBy").asText())
                || data.path("schemaVersion").asInt() != 1
                || !Set.of("SHARED", "CLAUDE", "BOTH").contains(data.path("placement").asText())
                || !data.path("skillDigest").asText().matches("[A-Za-z0-9_-]{43}")
                || !data.path("workspace").asText().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new IllegalArgumentException("The existing agent manifest is not managed by this version of Dy-Ontop.");
        }
        return (ObjectNode) data;
    }

    private static String state(Path root, String name, ObjectNode manifest) throws Exception {
        Path path = local(root, name);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return "missing";
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_SKILL) return "changed";
        return digest(read(path, MAX_SKILL)).equals(manifest.path("skillDigest").asText()) ? "managed" : "changed";
    }

    private static String digest(byte[] data) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(data));
    }

    static byte[] read(Path path, int limit) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Choose a regular input file.");
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("The input exceeds the allowed size.");
            return bytes;
        }
    }

    static void create(Path root, String name, byte[] bytes, List<Path> created) throws IOException {
        Path relative = Path.of(name);
        Path parent = relative.getParent();
        if (parent != null) {
            String partial = "";
            for (Path part : parent) {
                partial = partial.isEmpty() ? part.toString() : partial + "/" + part;
                ensureDirectory(root, partial);
            }
        }
        Path path = local(root, name);
        try (var output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            created.add(path);
            output.write(bytes);
        }
    }

    static void rollbackCreated(Path root, List<Path> created, Exception failure) {
        for (int i = created.size() - 1; i >= 0; i--) {
            try { Files.deleteIfExists(local(root, root.relativize(created.get(i)).toString())); }
            catch (Exception cleanup) { failure.addSuppressed(cleanup); }
        }
    }

    private static void ensureDirectory(Path root, String name) throws IOException {
        Path dir = local(root, name);
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.createDirectory(dir); }
            catch (FileAlreadyExistsException ignored) { /* Another caller created the directory. */ }
        }
        if (!Files.isDirectory(local(root, name), LinkOption.NOFOLLOW_LINKS)) throw new IOException("A project folder is blocked by a file.");
    }

    static Path root(Path directory) throws IOException {
        Path path = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("Select an existing project directory.");
        }
        Path real = path.toRealPath();
        Path home = physical(Path.of(System.getProperty("user.home")));
        if (home.startsWith(real)) throw new IllegalArgumentException("Select a project directory, rather than a home or system root.");
        permitted(real);
        return real;
    }

    static Path local(Path root, String name) throws IOException {
        var relative = Path.of(name);
        if (name.isBlank() || relative.isAbsolute() || !relative.normalize().equals(relative)) {
            throw new IllegalArgumentException("Project paths must stay inside the selected directory.");
        }
        Path path = root;
        for (Path segment : relative) {
            path = path.resolve(segment);
            if (!path.startsWith(root) || Files.isSymbolicLink(path)
                    || Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !path.toRealPath().equals(path)) {
                throw new IllegalArgumentException("Linked paths cannot be used for a project skill or workspace.");
            }
        }
        permitted(path);
        return path;
    }

    private static void permitted(Path path) {
        var homes = new ArrayList<Path>();
        homes.add(Path.of(System.getProperty("user.home")));
        for (String key : List.of("HOME", "USERPROFILE")) {
            String value = System.getenv(key);
            if (value != null && !value.isBlank()) homes.add(Path.of(value));
        }
        var roots = new ArrayList<Path>();
        for (Path home : homes) {
            for (String name : List.of(".codex", ".claude", ".gemini", ".agents", ".opencode", ".config")) roots.add(home.resolve(name));
        }
        for (String variable : List.of("CODEX_HOME", "CLAUDE_CONFIG_DIR", "GEMINI_CLI_HOME", "XDG_CONFIG_HOME")) {
            String configured = System.getenv(variable);
            if (configured != null && !configured.isBlank()) roots.add(Path.of(configured));
        }
        for (String variable : List.of("APPDATA", "LOCALAPPDATA")) {
            String data = System.getenv(variable);
            if (data != null && !data.isBlank()) {
                for (String name : List.of("OpenCode", "Claude", "Codex", "Gemini")) roots.add(Path.of(data, name));
            }
        }
        for (Path root : roots) {
            Path global = physical(root);
            if (path.startsWith(global) || global.startsWith(path)) {
                throw new IllegalArgumentException("A project skill cannot use a personal CLI configuration directory.");
            }
        }
    }

    private static Path physical(Path path) {
        try { return path.toRealPath(); }
        catch (IOException ignored) { return path.toAbsolutePath().normalize(); }
    }
}

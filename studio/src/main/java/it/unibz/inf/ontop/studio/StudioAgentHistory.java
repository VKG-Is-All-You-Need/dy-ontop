package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Local workspace versions. The artifacts contain configuration drafts, never a database backup. */
final class StudioAgentHistory {
    private static final String PROJECT = ".dyontop/project.json";
    private static final String VERSIONS = ".dyontop/versions";
    private static final String GIT = ".dyontop/git-history";
    private static final Pattern REVISION = Pattern.compile("[0-9]{13,17}-[a-f0-9-]{36}");
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _.-]{0,63}");
    private static final List<String> PARTS = List.of("ontology", "mapping", "jdbc", "business", "definitions", "writes",
            "workflows", "server", "query", "facts", "lenses", "shapes");
    private final Path project;
    private final String name;

    private StudioAgentHistory(Path project, String name) {
        this.project = project;
        this.name = name;
    }

    static StudioAgentHistory create(Path selected, String title) throws Exception {
        return create(selected, title, null);
    }

    static StudioAgentHistory create(Path selected, String title, ObjectNode initial) throws Exception {
        Path target = selected.toAbsolutePath().normalize();
        String name = checkedName(title);
        if (target.getFileName() == null) throw new IllegalArgumentException("Choose a new project folder.");
        checkedName(target.getFileName().toString());
        StudioAgentProject.allowExport(target);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("Choose a new project folder.");
        Path staging = Files.createTempDirectory(target.getParent(), ".dyontop-new-");
        try {
            Files.createDirectories(staging.resolve(VERSIONS));
            var id = UUID.randomUUID();
            var record = JSON.createObjectNode().put("schemaVersion", 1).put("name", name).put("id", id.toString());
            Files.write(staging.resolve(PROJECT), JSON.writeValueAsBytes(record));
            var draft = JSON.createObjectNode().put("format", "obda");
            draft.putObject("documents").put("ontology", "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                    + "<urn:dyontop:project:" + id + "> a owl:Ontology .\n");
            new StudioAgentHistory(staging, name).record(initial == null ? draft : initial, "created");
            Files.move(staging, target);
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) cleanup(staging);
        }
        return open(target);
    }

    static StudioAgentHistory open(Path selected) throws IOException {
        var result = find(selected);
        if (result == null) throw new IllegalArgumentException("Choose a project created in Studio.");
        return result;
    }

    static StudioAgentHistory find(Path selected) throws IOException {
        Path root = StudioAgentProject.root(selected);
        Path marker = StudioAgentProject.local(root, PROJECT);
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) return null;
        var data = JSON.readTree(StudioAgentProject.read(marker, 8192));
        if (data == null || data.path("schemaVersion").asInt() != 1 || !data.path("name").isTextual()) {
            throw new IllegalArgumentException("The project version record is not recognized.");
        }
        return new StudioAgentHistory(root, checkedName(data.path("name").asText()));
    }

    private static String checkedName(String value) {
        String name = value.strip();
        String base = name.split("\\.", 2)[0].toUpperCase(Locale.ROOT);
        if (!NAME.matcher(name).matches() || name.endsWith(".")
                || base.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) {
            throw new IllegalArgumentException("Choose a project name with letters, numbers, spaces, dashes or underscores.");
        }
        return name;
    }

    Path project() { return project; }
    String name() { return name; }

    ObjectNode record(ObjectNode draft, String event) throws Exception {
        return StudioAgentProject.locked(project, () -> save(StudioWorkspaceTools.cleanArchive(draft), event, null));
    }

    void recordChange(ObjectNode draft, String event) throws Exception {
        StudioAgentProject.locked(project, () -> {
            byte[] clean = StudioWorkspaceTools.cleanArchive(draft);
            if (!changes(draft("latest"), StudioWorkspace.readArchive(clean)).isEmpty()) save(clean, event, null);
            return null;
        });
    }

    ObjectNode restore(String revision, ObjectNode current) throws Exception {
        return StudioAgentProject.locked(project, () -> {
            Path source = archive(revision);
            byte[] target = bytes(source);
            StudioWorkspace.readArchive(target);
            if (current != null) {
                byte[] checkpoint = StudioWorkspaceTools.cleanArchive(current);
                if (!changes(draft("latest"), StudioWorkspace.readArchive(checkpoint)).isEmpty()) save(checkpoint, "saved", null);
            }
            return save(StudioWorkspaceTools.cleanArchive(StudioWorkspace.readArchive(target)), "restored",
                    source.getFileName().toString());
        });
    }

    private ObjectNode save(byte[] snapshot, String event, String restoredFrom) throws Exception {
        Instant now = Instant.now();
        var recent = revisions();
        long timestamp = recent.isEmpty() ? now.toEpochMilli()
                : Math.max(now.toEpochMilli(), Long.parseLong(recent.get(0).split("-", 2)[0]) + 1);
        String revision = timestamp + "-" + UUID.randomUUID();
        var info = JSON.createObjectNode().put("revision", revision).put("event", event).put("recordedAt", now.toString());
        if (restoredFrom != null) info.put("restoredFrom", restoredFrom);
        Path versions = StudioAgentProject.local(project, VERSIONS);
        Path staged = Files.createTempDirectory(versions, ".snapshot-");
        Path archive = StudioAgentProject.local(project, VERSIONS + "/" + revision);
        try {
            Files.write(staged.resolve("workspace.zip"), snapshot);
            Files.write(staged.resolve("version.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(info));
            Files.move(staged, archive);
        } finally {
            if (Files.exists(staged, LinkOption.NOFOLLOW_LINKS)) cleanup(staged);
        }
        Path git = StudioAgentProject.local(project, GIT);
        if (Files.isDirectory(git, LinkOption.NOFOLLOW_LINKS)) {
            try { mirror(git, archive, event); }
            catch (IOException failure) { info.put("gitPending", true); }
        }
        return info.put("ok", true);
    }

    ObjectNode history() throws IOException {
        return history(50, 0);
    }

    ObjectNode history(int limit, int offset) throws IOException {
        if (limit < 1 || limit > 50 || offset < 0) throw new IllegalArgumentException("Choose 1 to 50 versions and a positive offset or zero.");
        var result = JSON.createObjectNode().put("ok", true).put("name", name).put("offset", offset);
        var ordered = revisions();
        result.put("hasMore", (long) offset + limit < ordered.size());
        var entries = result.putArray("versions");
        for (int index = offset; index < ordered.size() && index - offset < limit; index++) {
            entries.add(info(archive(ordered.get(index))));
        }
        return result;
    }

    ObjectNode version(String requested) throws IOException {
        var saved = archive(requested);
        String revision = saved.getFileName().toString();
        var ordered = revisions();
        int index = ordered.indexOf(revision);
        if (index < 0) throw new IllegalArgumentException("Choose a saved project version.");
        String previous = index + 1 < ordered.size() ? ordered.get(index + 1) : null;
        var result = info(saved).put("ok", true);
        if (previous != null) result.put("previous", previous);
        return result.set("changes", changes(previous == null ? JSON.createObjectNode() : draft(previous),
                StudioWorkspace.readArchive(bytes(saved))));
    }

    private static ObjectNode info(Path archive) throws IOException {
        return (ObjectNode) JSON.readTree(StudioAgentProject.read(StudioAgentProject.local(archive, "version.json"), 8192));
    }

    private static ObjectNode changes(ObjectNode before, ObjectNode after) throws IOException {
        var result = JSON.createObjectNode();
        for (String part : PARTS) {
            var a = part.equals("business") ? before.path(part) : before.path("documents").path(part);
            var b = part.equals("business") ? after.path(part) : after.path("documents").path(part);
            boolean mappingFormatChanged = part.equals("mapping") && !a.isMissingNode() && !b.isMissingNode()
                    && !before.path("format").asText().equals(after.path("format").asText());
            boolean properties = part.equals("jdbc") || part.equals("server");
            if (!mappingFormatChanged && (Objects.equals(a, b) || properties && equivalentProperties(a, b))) continue;
            result.put(part, a.isMissingNode() ? "added" : b.isMissingNode() ? "removed" : "changed");
        }
        return result;
    }

    private static boolean equivalentProperties(JsonNode before, JsonNode after) throws IOException {
        var a = new java.util.Properties();
        var b = new java.util.Properties();
        a.load(new java.io.StringReader(before.asText("")));
        b.load(new java.io.StringReader(after.asText("")));
        return a.equals(b);
    }

    ObjectNode draft(String revision) throws IOException {
        return StudioWorkspace.readArchive(bytes(archive(revision)));
    }

    private static byte[] bytes(Path archive) throws IOException {
        return StudioAgentProject.read(StudioAgentProject.local(archive, "workspace.zip"), StudioWorkspace.MAX_BYTES);
    }

    private Path archive(String requested) throws IOException {
        String revision = requested;
        if (requested.equals("latest") || requested.equals("previous")) {
            var recent = revisions();
            int index = requested.equals("latest") ? 0 : 1;
            if (recent.size() <= index) throw new IllegalArgumentException("This project has no matching saved version yet.");
            revision = recent.get(index);
        }
        if (!REVISION.matcher(revision).matches()) throw new IllegalArgumentException("Choose a saved project version.");
        return StudioAgentProject.local(project, VERSIONS + "/" + revision);
    }

    private List<String> revisions() throws IOException {
        var versions = StudioAgentProject.local(project, VERSIONS);
        try (var files = Files.list(versions)) {
            return files.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).map(path -> path.getFileName().toString())
                    .filter(name -> REVISION.matcher(name).matches()).sorted(Comparator.reverseOrder())
                    .collect(java.util.stream.Collectors.toList());
        }
    }

    ObjectNode enableGit() throws Exception {
        return StudioAgentProject.locked(project, () -> {
            if (gitExecutable() == null) throw new IOException("Git is unavailable. Studio's built-in versions are ready to use.");
            Path directory = StudioAgentProject.local(project, GIT);
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(directory);
                try { git(directory, "init", "--quiet", "--template="); }
                catch (IOException | InterruptedException failure) {
                    try { cleanup(directory); }
                    catch (IOException cleanupFailure) { failure.addSuppressed(cleanupFailure); }
                    throw failure;
                }
            } else if (!Files.isDirectory(directory.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("The local Git history folder is occupied.");
            }
            mirror(directory, archive("latest"), "enable history");
            return JSON.createObjectNode().put("ok", true).put("git", directory.toString());
        });
    }

    private static void mirror(Path directory, Path snapshot, String event) throws Exception {
        if (!Files.isDirectory(StudioAgentProject.local(directory, ".git"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The project's Git history repository is unavailable.");
        }
        for (String name : List.of("workspace.zip", "version.json")) {
            var file = StudioAgentProject.local(snapshot, name);
            var destination = StudioAgentProject.local(directory, name);
            Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING);
        }
        git(directory, "add", "--", "workspace.zip", "version.json");
        git(directory, "commit", "--quiet", "--no-gpg-sign", "--allow-empty", "-m", "Dynamic Ontop " + event);
    }

    private static Path gitExecutable() {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        for (String item : System.getenv().getOrDefault("PATH", "").split(Pattern.quote(java.io.File.pathSeparator))) {
            Path path = Path.of(item);
            if (!path.isAbsolute()) continue;
            var file = path.resolve(windows ? "git.exe" : "git");
            if (Files.isRegularFile(file) && Files.isExecutable(file)) return file;
        }
        return null;
    }

    private static void git(Path directory, String... arguments) throws IOException, InterruptedException {
        Path executable = gitExecutable();
        if (executable == null) throw new IOException("Git is unavailable. Studio's built-in versions are ready to use.");
        var command = new java.util.ArrayList<>(List.of(executable.toString(), "-C", directory.toString(),
                "--git-dir=" + directory.resolve(".git"), "--work-tree=" + directory,
                "-c", "user.name=Dynamic Ontop Studio", "-c", "user.email=studio@dyontop.org",
                "-c", "core.hooksPath=" + directory.resolve(".disabled-hooks")));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve(".studio-empty-config").toString());
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        var process = builder.start();
        try {
            if (!process.waitFor(12, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("Git could not record the version. The Studio version is available.");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static void cleanup(Path directory) throws IOException {
        try (var files = Files.walk(directory)) {
            for (var file : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) {
                Files.deleteIfExists(file);
            }
        }
    }
}

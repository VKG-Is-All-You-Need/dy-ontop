package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Plans an import of files in one operator-selected directory before any connection or write. */
final class StudioWorkspaceImport {
    private static final int MAX_FILES = 128;
    private static final List<String> ROLES = List.of("archive", "ontology", "mapping", "jdbc", "database", "business",
            "definitions", "writes", "workflows", "server", "query");
    private static final Pattern WORKFLOW = Pattern.compile("(?m)^(actionTypes|agents|automations)\\s*:");
    private static final Pattern WRITES = Pattern.compile("(?m)^(mappings|relations|iriRules)\\s*:");
    private static final Set<String> ONTOLOGY_EXTENSIONS = Set.of("owl", "rdf", "xml", "ofn", "omn", "ttl");
    private final Map<String, Candidate> selected;
    private final ObjectNode preview;

    private StudioWorkspaceImport(Map<String, Candidate> selected, ObjectNode preview) {
        this.selected = selected;
        this.preview = preview;
    }

    private static final class Candidate {
        final Path path;
        final String role;
        final String format;
        final String text;
        final ObjectNode archive;

        Candidate(Path path, String role, String format, String text, ObjectNode archive) {
            this.path = path;
            this.role = role;
            this.format = format;
            this.text = text;
            this.archive = archive;
        }
    }

    static StudioWorkspaceImport inspect(Path location, JsonNode choices) throws IOException {
        if (!choices.isMissingNode() && !choices.isObject()) throw new IllegalArgumentException("Choose an object of source roles and filenames.");
        Path path = location.toAbsolutePath().normalize();
        List<Candidate> candidates;
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            var root = StudioAgentProject.root(path.getParent());
            var candidate = classify(StudioAgentProject.local(root, path.getFileName().toString()));
            candidates = candidate == null ? List.of() : List.of(candidate);
        } else candidates = scan(StudioAgentProject.root(path));
        var byRole = new LinkedHashMap<String, List<Candidate>>();
        var preview = JSON.createObjectNode().put("ok", true);
        var recognized = preview.putArray("files");
        for (var candidate : candidates) {
            byRole.computeIfAbsent(candidate.role, key -> new ArrayList<>()).add(candidate);
            var file = recognized.addObject().put("name", filename(candidate)).put("role", candidate.role);
            if (!candidate.format.isBlank()) file.put("format", candidate.format);
        }
        var picked = new LinkedHashMap<String, Candidate>();
        var keys = choices.fields();
        while (keys.hasNext()) {
            var item = keys.next();
            if (!ROLES.contains(item.getKey()) || !item.getValue().isTextual()) {
                throw new IllegalArgumentException("Select recognized import roles and filenames.");
            }
            var match = byRole.getOrDefault(item.getKey(), List.of()).stream()
                    .filter(candidate -> filename(candidate).equals(item.getValue().asText())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Select a recognized file for each import role."));
            picked.put(item.getKey(), match);
        }
        if (picked.containsKey("archive") && picked.size() > 1) {
            throw new IllegalArgumentException("Choose a workspace archive or its component files.");
        }
        if (choices.has("database") && (choices.has("jdbc") || choices.has("server"))) {
            throw new IllegalArgumentException("Choose one database connection source.");
        }

        boolean useArchive = picked.containsKey("archive") || picked.isEmpty() && byRole.keySet().equals(Set.of("archive"));
        var conflicts = preview.putArray("choose");
        for (String role : useArchive ? List.of("archive") : ROLES.subList(1, ROLES.size())) {
            if (picked.containsKey(role) || role.equals("database") && (picked.containsKey("jdbc") || picked.containsKey("server"))) continue;
            if (choices.has("database") && (role.equals("jdbc") || role.equals("server"))) continue;
            var matching = byRole.getOrDefault(role, List.of());
            if (matching.size() == 1) picked.put(role, matching.get(0));
            if (matching.size() > 1) {
                var options = conflicts.addObject().put("role", role).putArray("options");
                matching.forEach(candidate -> options.add(filename(candidate)));
            }
        }
        var selection = preview.putObject("selected");
        picked.forEach((role, candidate) -> selection.put(role, filename(candidate)));
        boolean connection = picked.containsKey("jdbc") || picked.containsKey("database")
                || picked.containsKey("server") && readProperties(picked.get("server").text).containsKey("jdbc.url");
        boolean mapping = picked.containsKey("mapping");
        var missing = preview.putArray("next");
        if (useArchive) preview.put("mode", "archive");
        else {
            preview.put("mode", mapping && connection ? "mapped" : connection ? "database" : "draft");
            if (!connection) missing.add("connection");
            if (!mapping) missing.add(connection ? "build-vkg" : "mapping");
        }
        preview.put("ready", !picked.isEmpty() && conflicts.isEmpty());
        return new StudioWorkspaceImport(picked, preview);
    }

    private static List<Candidate> scan(Path root) throws IOException {
        List<Path> files;
        try (var contents = Files.list(root)) {
            files = contents.filter(file -> !file.getFileName().toString().startsWith("."))
                    .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    .limit(MAX_FILES + 1L).sorted(Comparator.comparing(Path::getFileName))
                    .collect(java.util.stream.Collectors.toList());
        }
        if (files.size() > MAX_FILES) throw new IllegalArgumentException("Choose a folder with at most " + MAX_FILES + " input files.");
        var recognized = new ArrayList<Candidate>();
        for (Path file : files) {
            var candidate = classify(StudioAgentProject.local(root, file.getFileName().toString()));
            if (candidate != null) recognized.add(candidate);
        }
        return recognized;
    }

    private static Candidate classify(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String extension = name.substring(name.lastIndexOf('.') + 1);
        if (extension.equals("duckdb")) return new Candidate(file, "database", "duckdb", "", null);
        if (Files.size(file) > StudioWorkspace.MAX_BYTES) return null;
        if (extension.equals("zip")) {
            try {
                byte[] bytes = StudioAgentProject.read(file, StudioWorkspace.MAX_BYTES);
                return new Candidate(file, "archive", "", "", StudioWorkspace.readArchive(bytes));
            } catch (IllegalArgumentException | IOException unrecognized) {
                return null;
            }
        }
        if (!name.equals("business.json") && !ONTOLOGY_EXTENSIONS.contains(extension)
                && !Set.of("obda", "properties", "yaml", "yml", "rq", "sparql").contains(extension)) return null;
        String content;
        try {
            var bytes = StudioAgentProject.read(file, StudioWorkspace.MAX_BYTES);
            content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException malformed) {
            return null;
        }
        String role;
        String format = "";
        switch (extension) {
            case "obda": role = "mapping"; format = "obda"; break;
            case "rq": case "sparql": role = "query"; break;
            case "json":
                try { StudioProject.cleanSettings(JSON.readTree(content)); }
                catch (IOException | IllegalArgumentException malformed) { return null; }
                role = "business";
                break;
            case "properties":
                Properties properties;
                try { properties = readProperties(content); }
                catch (IllegalArgumentException malformed) { return null; }
                if (properties.containsKey("action-mappings.file") || properties.containsKey("listen.port")
                        || properties.containsKey("workflows.file")) role = "server";
                else if (properties.containsKey("jdbc.url")) role = "jdbc";
                else return null;
                break;
            case "yaml": case "yml":
                if (WORKFLOW.matcher(content).find()) role = "workflows";
                else if (WRITES.matcher(content).find()) role = "writes";
                else return null;
                break;
            default:
                if (extension.equals("ttl") && (name.endsWith(".r2rml.ttl") || content.contains("http://www.w3.org/ns/r2rml#"))) {
                    role = "mapping";
                    format = "r2rml";
                } else if (extension.equals("ttl") && content.contains("https://example.org/dy-ontop/action#")) role = "definitions";
                else role = "ontology";
        }
        return new Candidate(file, role, format, content, null);
    }

    ObjectNode preview() { return preview.deepCopy(); }

    ObjectNode draft() throws IOException {
        if (!preview.path("ready").asBoolean()) throw new IllegalArgumentException("Review the import and choose files for the unresolved roles.");
        if (selected.containsKey("archive")) return StudioProject.readWorkspace(selected.get("archive").archive);
        var draft = JSON.createObjectNode().put("format", selected.containsKey("mapping") ? selected.get("mapping").format : "obda");
        var documents = draft.putObject("documents");
        selected.forEach((role, candidate) -> {
            if (!role.equals("database") && !role.equals("business")) documents.put(role, candidate.text);
        });
        if (selected.containsKey("database")) {
            var properties = new Properties();
            properties.setProperty("jdbc.url", "jdbc:duckdb:" + selected.get("database").path.toString());
            properties.setProperty("jdbc.driver", "org.duckdb.DuckDBDriver");
            var text = new StringWriter();
            properties.store(text, null);
            documents.put("jdbc", text.toString());
        } else if (!documents.has("jdbc") && selected.containsKey("server")) {
            var jdbc = readProperties(selected.get("server").text);
            var connection = new Properties();
            jdbc.stringPropertyNames().stream().filter(name -> name.startsWith("jdbc."))
                    .forEach(name -> connection.setProperty(name, jdbc.getProperty(name)));
            if (connection.containsKey("jdbc.url")) {
                var text = new StringWriter();
                connection.store(text, null);
                documents.put("jdbc", text.toString());
            }
        }
        if (selected.containsKey("business") && documents.has("jdbc") && documents.has("mapping")) {
            draft.set("business", StudioProject.cleanSettings(JSON.readTree(selected.get("business").text)));
        }
        return StudioProject.readWorkspace(draft);
    }

    private static Properties readProperties(String input) throws IOException {
        var properties = new Properties();
        properties.load(new StringReader(input));
        return properties;
    }

    private static String filename(Candidate candidate) { return candidate.path.getFileName().toString(); }
}

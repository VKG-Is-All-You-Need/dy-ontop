package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.vocabulary.OWL;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;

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
import java.util.LinkedHashSet;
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
    private static final Set<String> DATA_EXTENSIONS = Set.of("csv", "json", "jsonl", "ndjson", "jsonld", "md", "txt", "nt", "nq", "trig");
    private final Map<String, Candidate> selected;
    private final List<Candidate> data;
    private final ObjectNode preview;

    private StudioWorkspaceImport(Map<String, Candidate> selected, List<Candidate> data, ObjectNode preview) {
        this.selected = selected;
        this.data = data;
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
        JsonNode normalizedChoices = choices == null || choices.isMissingNode()
                ? JSON.createObjectNode()
                : StudioToolValidationException.coerceJsonObject(choices, "sources", StudioWorkspace.MAX_BYTES);
        choices = normalizedChoices;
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
        boolean legacyTurtle = candidates.stream().noneMatch(file -> file.role.equals("ontology"))
                && candidates.stream().anyMatch(file -> Set.of("mapping", "jdbc", "server").contains(file.role));
        for (var input : candidates) {
            var candidate = turtleRole(input, choices, legacyTurtle);
            byRole.computeIfAbsent(candidate.role, key -> new ArrayList<>()).add(candidate);
            var file = recognized.addObject().put("name", filename(candidate)).put("role", candidate.role);
            if (!candidate.format.isBlank()) file.put("format", candidate.format);
        }
        var eligibleData = byRole.getOrDefault("data", List.of());
        byRole.remove("data");
        var picked = new LinkedHashMap<String, Candidate>();
        var keys = choices.fields();
        while (keys.hasNext()) {
            var item = keys.next();
            if (item.getKey().equals("data")) continue;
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
        var data = choices.has("data") ? selectData(choices.path("data"), eligibleData) : useArchive ? List.<Candidate>of() : eligibleData;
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
        if (!data.isEmpty()) {
            var files = selection.putArray("data");
            data.forEach(candidate -> files.add(filename(candidate)));
        }
        boolean connection = picked.containsKey("jdbc") || picked.containsKey("database")
                || picked.containsKey("server") && readProperties(picked.get("server").text).containsKey("jdbc.url");
        boolean mapping = picked.containsKey("mapping");
        var missing = preview.putArray("next");
        if (useArchive) preview.put("mode", "archive");
        else if (!data.isEmpty()) preview.put("mode", "local-facts");
        else {
            preview.put("mode", mapping && connection ? "mapped" : connection ? "database" : "draft");
            if (!connection) missing.add("connection");
            if (!mapping) missing.add(connection ? "build-vkg" : "mapping");
        }
        preview.put("ready", (!picked.isEmpty() || !data.isEmpty()) && conflicts.isEmpty());
        return new StudioWorkspaceImport(picked, data, preview);
    }

    private static Candidate turtleRole(Candidate candidate, JsonNode choices, boolean legacyTurtle) {
        if (!candidate.role.equals("data") || !candidate.format.equals("ttl")) return candidate;
        String name = filename(candidate);
        if (name.equals(choices.path("ontology").asText())) return new Candidate(candidate.path, "ontology", "", candidate.text, null);
        if (!legacyTurtle || name.toLowerCase(Locale.ROOT).endsWith(".facts.ttl")) return candidate;
        for (var file : choices.path("data")) if (name.equals(file.asText())) return candidate;
        return new Candidate(candidate.path, "ontology", "", candidate.text, null);
    }

    private static List<Candidate> selectData(JsonNode names, List<Candidate> eligible) {
        if (!names.isArray()) throw new IllegalArgumentException("Choose data files using an array of filenames.");
        var result = new LinkedHashSet<Candidate>();
        for (var name : names) {
            var candidate = eligible.stream().filter(item -> filename(item).equals(name.asText())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Choose a recognized data file in the selected folder."));
            if (!name.isTextual() || !result.add(candidate)) throw new IllegalArgumentException("Choose each data file once.");
        }
        return List.copyOf(result);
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
        if (StudioDocumentText.supports(extension)) return new Candidate(file, "data", extension, "", null);
        if (Files.size(file) > StudioWorkspace.MAX_BYTES) return null;
        if (extension.equals("zip")) {
            try {
                byte[] bytes = StudioAgentProject.read(file, StudioWorkspace.MAX_BYTES);
                return new Candidate(file, "archive", "", "", StudioWorkspace.readArchive(bytes));
            } catch (IllegalArgumentException | IOException unrecognized) {
                return null;
            }
        }
        if (!DATA_EXTENSIONS.contains(extension) && !ONTOLOGY_EXTENSIONS.contains(extension)
                && !Set.of("obda", "properties", "yaml", "yml", "rq", "sparql").contains(extension)) return null;
        String content;
        try {
            var bytes = StudioAgentProject.read(file, StudioWorkspace.MAX_BYTES);
            content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException malformed) {
            return null;
        }
        if (!name.equals("business.json") && DATA_EXTENSIONS.contains(extension)) {
            String format = extension.equals("ndjson") ? "jsonl" : extension;
            return new Candidate(file, "data", format, content, null);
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
                else if (extension.equals("ttl") && (name.endsWith(".facts.ttl") || isGraph(content))) {
                    role = "data";
                    format = "ttl";
                } else role = "ontology";
        }
        return new Candidate(file, role, format, content, null);
    }

    ObjectNode preview() { return preview.deepCopy(); }

    List<String> documentNames() {
        return data.stream().filter(file -> StudioDocumentText.supports(file.format)).map(StudioWorkspaceImport::filename)
                .collect(java.util.stream.Collectors.toList());
    }

    ObjectNode draft() throws IOException {
        return draft(null);
    }

    ObjectNode draft(ObjectNode base) throws IOException {
        if (!preview.path("ready").asBoolean()) throw new IllegalArgumentException("Review the import and choose files for the unresolved roles.");
        var draft = selected.isEmpty() && base != null ? base.deepCopy()
                : selected.containsKey("archive") ? selected.get("archive").archive.deepCopy() : componentDraft();
        if (!data.isEmpty()) {
            var inputs = new ArrayList<StudioSourceFacts.Input>();
            for (var file : data) {
                if (StudioDocumentText.supports(file.format)) {
                    try {
                        inputs.add(StudioSourceFacts.Input.document(filename(file), file.format,
                                StudioAgentProject.read(file.path, StudioDocumentText.MAX_FILE_BYTES)));
                    } catch (IOException | RuntimeException failure) {
                        String detail = failure instanceof IOException ? failure.getMessage() : "The document could not be read.";
                        throw new IOException(filename(file) + ". " + detail, failure);
                    }
                } else inputs.add(new StudioSourceFacts.Input(filename(file), file.format, file.text));
            }
            StudioSourceFacts.append(draft, inputs);
        }
        return StudioProject.readWorkspace(draft);
    }

    private ObjectNode componentDraft() throws IOException {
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
        return draft;
    }

    private static boolean isGraph(String turtle) {
        try {
            var graph = Rio.parse(new StringReader(turtle), "https://example.org/source/", RDFFormat.TURTLE);
            return !graph.isEmpty() && !graph.contains(null, RDF.TYPE, OWL.ONTOLOGY)
                    && !graph.contains(null, RDF.TYPE, OWL.CLASS) && !graph.contains(null, RDF.TYPE, RDFS.CLASS)
                    && !graph.contains(null, RDF.TYPE, OWL.OBJECTPROPERTY) && !graph.contains(null, RDF.TYPE, OWL.DATATYPEPROPERTY)
                    && !graph.contains(null, RDFS.SUBCLASSOF, null) && !graph.contains(null, RDFS.DOMAIN, null)
                    && !graph.contains(null, RDFS.RANGE, null) && !graph.contains(null, OWL.IMPORTS, null);
        } catch (IOException | org.eclipse.rdf4j.rio.RDFParseException failure) {
            return false; // The regular ontology validation reports malformed Turtle.
        }
    }

    private static Properties readProperties(String input) throws IOException {
        var properties = new Properties();
        properties.load(new StringReader(input));
        return properties;
    }

    private static String filename(Candidate candidate) { return candidate.path.getFileName().toString(); }
}

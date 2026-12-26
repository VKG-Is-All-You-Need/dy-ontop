package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Manages dyontop-sources.json with strict zero-secret rules, path confinement, and auto-discovery. */
public final class SourceManifestStore {
    public static final String MANIFEST = "dyontop-sources.json";
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final int MAX_DISCOVERY_DEPTH = 4;
    private static final int MAX_DISCOVERY_FILES = 200;

    private static final Pattern FORBIDDEN_SECRET_KEY = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|apikey|api_key|hmac|credential|private_key)");
    private static final Pattern SECRET_IN_URL = Pattern.compile(
            "[?&;](?:password|pwd|sslpassword|token)=|//[^/?#;]*@", Pattern.CASE_INSENSITIVE);
    private static final Set<String> SKIP_DIRS = Set.of(
            ".git", "node_modules", ".dyontop-studio", ".dyontop", "target", "build", "dist",
            ".venv", "venv", "__pycache__");
    private static final Set<String> SKIP_JSON_FILES = Set.of(
            "dyontop.json", "dyontop-sources.json", "business.json", "package.json",
            "package-lock.json", "tsconfig.json", "pnpm-lock.yaml");

    private static final Set<String> STRUCTURED_EXTS = Set.of("csv", "tsv", "parquet", "json", "jsonl", "ndjson");
    private static final Set<String> KG_EXTS = Set.of("ttl", "owl", "rdf", "nt", "nq", "trig", "jsonld");
    private static final Set<String> DOC_EXTS = Set.of("pdf", "docx", "doc", "md", "txt");

    private SourceManifestStore() {}

    public static final class LoadedManifest {
        public final List<SourceDescriptor> sources;
        public final List<String> ignoredPaths;
        public final String revision;
        public final boolean exists;

        LoadedManifest(List<SourceDescriptor> sources, List<String> ignoredPaths, String revision, boolean exists) {
            this.sources = sources;
            this.ignoredPaths = ignoredPaths == null ? List.of() : List.copyOf(ignoredPaths);
            this.revision = revision;
            this.exists = exists;
        }
    }

    public static LoadedManifest load(Path projectRoot, ObjectMapper mapper) throws Exception {
        Path file = StudioSourceSupport.projectLocalFile(projectRoot, MANIFEST);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return new LoadedManifest(List.of(), List.of(), "", false);
        }
        byte[] bytes = StudioSourceSupport.readProjectBytes(file, MAX_MANIFEST_BYTES);
        String rev = sha256Base64(bytes);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        JsonNode root = mapper.readTree(text);
        List<SourceDescriptor> parsed = parseManifest(projectRoot, root, mapper);
        List<String> ignored = parseIgnoredPaths(projectRoot, root);
        return new LoadedManifest(parsed, ignored, rev, true);
    }

    public static List<SourceDescriptor> listMerged(Path projectRoot, ObjectMapper mapper) throws Exception {
        LoadedManifest manifest = load(projectRoot, mapper);
        List<SourceDescriptor> merged = new ArrayList<>(manifest.sources);
        Set<String> coveredPaths = new HashSet<>(manifest.ignoredPaths);
        Set<String> coveredJdbcUrls = new HashSet<>();
        Set<String> seenIds = new HashSet<>();

        for (SourceDescriptor source : manifest.sources) {
            seenIds.add(source.id());
            String path = source.config().path("path").asText("");
            if (!path.isBlank()) {
                coveredPaths.add(normalizeRel(path));
            }
            String url = source.config().path("jdbcUrl").asText("");
            if (!url.isBlank()) {
                coveredJdbcUrls.add(url.strip());
            }
        }

        // Synthesize entries from dyontop.json / workspace ZIP without mutating dyontop.json.
        ObjectNode defaults = StudioSourceSupport.readProjectDefaults(projectRoot);
        if (defaults.has("jdbc")) {
            JsonNode jdbc = defaults.path("jdbc");
            String url = jdbc.path("jdbcUrl").asText("");
            if (!url.isBlank() && !coveredJdbcUrls.contains(url)) {
                ObjectNode config = mapper.createObjectNode()
                        .put("jdbcUrl", url)
                        .put("driver", jdbc.path("driver").asText(""))
                        .put("username", jdbc.path("username").asText(""));
                boolean needsAuth = url.startsWith("jdbc:postgresql:") || url.startsWith("jdbc:mysql:")
                        || url.startsWith("jdbc:mariadb:") || url.startsWith("jdbc:sqlserver:");
                SourceDescriptor.SecretRef secretRef = needsAuth
                        ? new SourceDescriptor.SecretRef("session", "project-jdbc")
                        : null;
                String id = "auto-vkg-primary";
                if (seenIds.add(id)) {
                    merged.add(new SourceDescriptor(id, "Workspace JDBC", SourceKind.VKG_RELATIONAL,
                            "jdbc", true, true, true, jdbc.path("origin").asText("dyontop.json"),
                            config, secretRef, needsAuth ? "auth-required" : "untested"));
                }
            }
        }
        if (defaults.has("facts")) {
            String id = "auto-kg-facts";
            if (seenIds.add(id)) {
                ObjectNode config = mapper.createObjectNode()
                        .put("kind", "workspace-facts")
                        .put("bytes", defaults.path("facts").path("bytes").asLong(0));
                merged.add(new SourceDescriptor(id, "Workspace RDF Facts Snapshot", SourceKind.EXTERNAL_KG,
                        "rdf-file", true, true, false, defaults.path("facts").path("origin").asText("workspace-zip"),
                        config, null, "untested"));
            }
        }

        // Auto-discover files on disk inside projectRoot.
        List<String> files = new ArrayList<>();
        walkFiles(projectRoot, projectRoot, 0, files);
        Collections.sort(files);
        for (String rel : files) {
            if (coveredPaths.contains(rel)) continue;
            SourceDescriptor discovered = classifyFile(rel, mapper);
            if (discovered != null && seenIds.add(discovered.id())) {
                merged.add(discovered);
            }
        }
        return merged;
    }

    public static ObjectNode listMergedJson(Path projectRoot, ObjectMapper mapper) throws Exception {
        LoadedManifest manifest = load(projectRoot, mapper);
        List<SourceDescriptor> merged = listMerged(projectRoot, mapper);
        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("manifestExists", manifest.exists)
                .put("revision", manifest.revision);
        ArrayNode ignoredArr = out.putArray("ignoredPaths");
        for (String p : manifest.ignoredPaths) {
            ignoredArr.add(p);
        }
        ObjectNode counts = out.putObject("counts");
        for (SourceKind kind : SourceKind.values()) {
            counts.put(kind.wireId(), 0);
        }
        ArrayNode arr = out.putArray("sources");
        for (SourceDescriptor descriptor : merged) {
            arr.add(descriptor.toJson(mapper));
            String key = descriptor.kind().wireId();
            counts.put(key, counts.path(key).asInt(0) + 1);
        }
        return out;
    }

    public static SourceDescriptor findById(Path projectRoot, String sourceId) throws Exception {
        for (SourceDescriptor descriptor : listMerged(projectRoot, StudioSourceSupport.json())) {
            if (descriptor.id().equals(sourceId)) {
                return descriptor;
            }
        }
        return null;
    }

    /** Returns false for bare in-memory DuckDB placeholders with no backing file, initScript, or mappings. */
    public static boolean isRunnableJdbcSource(Path projectRoot, SourceDescriptor jdbc) {
        if (jdbc == null) {
            return false;
        }
        String url = jdbc.config().path("jdbcUrl").asText("").strip();
        if (url.isBlank()) {
            return false;
        }
        if (url.startsWith("jdbc:duckdb:")) {
            String rest = url.substring("jdbc:duckdb:".length()).strip();
            boolean inMemory = rest.isEmpty() || rest.equals(":memory:") || rest.startsWith(":memory:?");
            try {
                ObjectNode draft = StudioSourceSupport.readProjectOntologyDraft(projectRoot);
                JsonNode docs = draft.path("documents");
                String jdbcText = docs.path("jdbc").asText("");
                java.util.Properties props = StudioSourceSupport.parseJdbcProperties(jdbcText);
                boolean hasInitScript = !props.getProperty("jdbc.initScript", "").isBlank();
                String mapping = docs.path("mapping").asText("");
                boolean hasMappings = mapping.contains("mappingId")
                        || mapping.contains("rr:logicalTable")
                        || mapping.contains("rr:TriplesMap");
                if (inMemory) {
                    return hasInitScript || hasMappings;
                }
                String filePart = rest.contains("?") ? rest.substring(0, rest.indexOf('?')) : rest;
                if (filePart.isBlank()) {
                    return hasInitScript || hasMappings;
                }
                Path candidate = Path.of(filePart);
                if (candidate.isAbsolute()) {
                    return Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) || hasInitScript;
                }
                Path local = StudioSourceSupport.projectLocalFile(projectRoot, filePart);
                return Files.isRegularFile(local, LinkOption.NOFOLLOW_LINKS) || hasInitScript;
            } catch (Exception ignored) {
                return false;
            }
        }
        return true;
    }

    public static ObjectNode save(Path projectRoot, JsonNode request, DataSourceRegistry registry,
                                  ObjectMapper mapper) throws Exception {
        LoadedManifest current = load(projectRoot, mapper);
        String expectedRevision = request.path("revision").asText("");
        if (!current.revision.equals(expectedRevision)) {
            throw new IOException("dyontop-sources.json changed on disk. Reload before saving.");
        }
        JsonNode manifestNode = request.has("manifest") ? request.path("manifest") : request;
        List<SourceDescriptor> descriptors = parseManifest(projectRoot, manifestNode, mapper);
        List<String> ignoredPaths = manifestNode.has("ignoredPaths")
                ? parseIgnoredPaths(projectRoot, manifestNode)
                : current.ignoredPaths;
        for (SourceDescriptor descriptor : descriptors) {
            registry.validate(projectRoot, descriptor);
        }
        ObjectNode payload = mapper.createObjectNode().put("schemaVersion", 1);
        ArrayNode sources = payload.putArray("sources");
        for (SourceDescriptor descriptor : descriptors) {
            sources.add(descriptor.toManifestJson(mapper));
        }
        if (!ignoredPaths.isEmpty()) {
            ArrayNode ignoredArr = payload.putArray("ignoredPaths");
            for (String p : ignoredPaths) {
                ignoredArr.add(p);
            }
        }
        byte[] bytes = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(payload);
        if (bytes.length > MAX_MANIFEST_BYTES) {
            throw new IOException("dyontop-sources.json exceeds 64 KiB.");
        }
        Path target = StudioSourceSupport.projectLocalFile(projectRoot, MANIFEST);
        Path temp = Files.createTempFile(projectRoot, ".dyontop-sources-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        return listMergedJson(projectRoot, mapper);
    }

    private static List<SourceDescriptor> parseManifest(Path projectRoot, JsonNode root, ObjectMapper mapper)
            throws IOException {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("dyontop-sources.json must be a JSON object.");
        }
        if (!root.path("schemaVersion").isIntegralNumber() || root.path("schemaVersion").asInt() != 1) {
            throw new IllegalArgumentException("dyontop-sources.json requires schemaVersion 1.");
        }
        JsonNode sourcesNode = root.path("sources");
        if (!sourcesNode.isArray()) {
            throw new IllegalArgumentException("dyontop-sources.json requires a sources array.");
        }
        List<SourceDescriptor> list = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode item : sourcesNode) {
            if (!item.isObject()) {
                throw new IllegalArgumentException("Each source entry must be a JSON object.");
            }
            rejectPlaintextSecrets(item, "");
            SourceKind kind = SourceKind.parse(item.path("category").asText(item.path("kind").asText("")));
            String adapter = item.path("adapter").asText(defaultAdapter(kind));
            ObjectNode config = item.path("config").isObject()
                    ? (ObjectNode) item.path("config").deepCopy()
                    : mapper.createObjectNode();
            String jdbcUrl = config.path("jdbcUrl").asText("");
            if (!jdbcUrl.isBlank() && SECRET_IN_URL.matcher(jdbcUrl).find()) {
                throw new IllegalArgumentException("Do not embed passwords or tokens in jdbcUrl; use secretRef.");
            }
            String relPath = config.path("path").asText("");
            if (!relPath.isBlank()) {
                StudioSourceSupport.projectLocalFile(projectRoot, relPath);
                config.put("path", normalizeRel(relPath));
            }
            SourceDescriptor descriptor = new SourceDescriptor(
                    item.path("id").asText(""),
                    item.path("label").asText(""),
                    kind,
                    adapter,
                    item.path("enabled").asBoolean(true),
                    false,
                    kind == SourceKind.VKG_RELATIONAL || kind == SourceKind.DUCKDB_STRUCTURED,
                    "manifest",
                    config,
                    SourceDescriptor.SecretRef.fromJson(item.get("secretRef")),
                    item.path("status").asText("untested"));
            if (!ids.add(descriptor.id())) {
                throw new IllegalArgumentException("Duplicate source id: " + descriptor.id());
            }
            list.add(descriptor);
        }
        return list;
    }

    private static List<String> parseIgnoredPaths(Path projectRoot, JsonNode root) throws IOException {
        if (root == null || !root.has("ignoredPaths")) return List.of();
        JsonNode node = root.path("ignoredPaths");
        if (!node.isArray()) {
            throw new IllegalArgumentException("dyontop-sources.json ignoredPaths must be an array.");
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : node) {
            if (!item.isTextual() || item.asText().isBlank()) continue;
            String rel = normalizeRel(item.asText());
            StudioSourceSupport.projectLocalFile(projectRoot, rel);
            if (seen.add(rel)) out.add(rel);
        }
        Collections.sort(out);
        return out;
    }

    static void rejectPlaintextSecrets(JsonNode node, String parentKey) {
        if (node == null || !node.isObject() && !node.isArray()) return;
        if (node.isArray()) {
            for (JsonNode child : node) {
                rejectPlaintextSecrets(child, parentKey);
            }
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey();
            if ("secretRef".equals(key)) {
                continue;
            }
            if (FORBIDDEN_SECRET_KEY.matcher(key).find()) {
                throw new IllegalArgumentException(
                        "Plaintext credentials are prohibited in dyontop-sources.json (key '" + key + "'); use secretRef.");
            }
            rejectPlaintextSecrets(entry.getValue(), key);
        }
    }

    private static String defaultAdapter(SourceKind kind) {
        switch (kind) {
            case VKG_RELATIONAL: return "jdbc";
            case DUCKDB_STRUCTURED: return "duckdb-file";
            case EXTERNAL_KG: return "rdf-file";
            case UNSTRUCTURED_CORPUS: return "document-text";
            default: throw new IllegalArgumentException("Unsupported source kind.");
        }
    }

    private static void walkFiles(Path root, Path current, int depth, List<String> out) {
        if (depth > MAX_DISCOVERY_DEPTH || out.size() >= MAX_DISCOVERY_FILES) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(current)) {
            List<Path> entries = new ArrayList<>();
            for (Path entry : stream) {
                entries.add(entry);
            }
            entries.sort(Comparator.comparing(p -> p.getFileName().toString()));
            for (Path entry : entries) {
                if (out.size() >= MAX_DISCOVERY_FILES) break;
                String name = entry.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (SKIP_DIRS.contains(lower) || Files.isSymbolicLink(entry)) continue;
                Path real;
                try {
                    real = entry.toRealPath();
                } catch (IOException ignored) {
                    continue;
                }
                if (!real.startsWith(root)) continue;
                if (Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)) {
                    walkFiles(root, real, depth + 1, out);
                } else if (Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                    out.add(normalizeRel(root.relativize(real).toString()));
                }
            }
        } catch (IOException ignored) {
            // Skip unreadable subdirectories.
        }
    }

    private static SourceDescriptor classifyFile(String rel, ObjectMapper mapper) {
        String lower = rel.toLowerCase(Locale.ROOT);
        String name = rel.contains("/") ? rel.substring(rel.lastIndexOf('/') + 1) : rel;
        String nameLower = name.toLowerCase(Locale.ROOT);
        int dot = nameLower.lastIndexOf('.');
        if (dot < 0) return null;
        String ext = nameLower.substring(dot + 1);
        if (ext.equals("json") && SKIP_JSON_FILES.contains(nameLower)) return null;
        if (nameLower.endsWith(".r2rml.ttl")) return null;

        String slug = rel.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-|-$", "").toLowerCase(Locale.ROOT);
        if (slug.length() > 72) slug = slug.substring(0, 72);
        String idHash = shortHash(rel);

        if (ext.equals("duckdb")) {
            ObjectNode config = mapper.createObjectNode()
                    .put("driver", "duckdb")
                    .put("jdbcUrl", "jdbc:duckdb:" + rel)
                    .put("path", rel);
            return new SourceDescriptor("auto-vkg-" + idHash, name, SourceKind.VKG_RELATIONAL,
                    "jdbc", true, true, true, "auto-discovered", config, null, "untested");
        }
        if (STRUCTURED_EXTS.contains(ext)) {
            ObjectNode config = mapper.createObjectNode()
                    .put("path", rel)
                    .put("format", ext.equals("ndjson") ? "jsonl" : ext)
                    .put("header", true);
            return new SourceDescriptor("auto-file-" + idHash, name, SourceKind.DUCKDB_STRUCTURED,
                    "duckdb-file", true, true, true, "auto-discovered", config, null, "untested");
        }
        if (KG_EXTS.contains(ext)) {
            ObjectNode config = mapper.createObjectNode()
                    .put("kind", "file")
                    .put("path", rel)
                    .put("format", ext);
            return new SourceDescriptor("auto-kg-" + idHash, name, SourceKind.EXTERNAL_KG,
                    "rdf-file", true, true, false, "auto-discovered", config, null, "untested");
        }
        if (DOC_EXTS.contains(ext)) {
            ObjectNode config = mapper.createObjectNode()
                    .put("path", rel)
                    .put("format", ext);
            return new SourceDescriptor("auto-doc-" + idHash, name, SourceKind.UNSTRUCTURED_CORPUS,
                    "document-text", true, true, false, "auto-discovered", config, null, "untested");
        }
        return null;
    }

    private static String normalizeRel(String path) {
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    private static String sha256Base64(byte[] content) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static String shortHash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

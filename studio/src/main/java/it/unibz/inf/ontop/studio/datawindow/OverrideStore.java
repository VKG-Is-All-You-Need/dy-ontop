package it.unibz.inf.ontop.studio.datawindow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.pipeline.OntopLensesCompilerVisitor;
import it.unibz.inf.ontop.studio.pipeline.PipelineSpec;
import it.unibz.inf.ontop.studio.pipeline.PipelineStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Idempotent row-level override store persisted at .dyontop/pipelines/<pipelineId>.overrides.json.
 * Entries are keyed and sorted by rowAnchorKey, and anchors outside the preview window are never pruned.
 */
public final class OverrideStore {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BYTES = 512 * 1024;
    private static final String SUFFIX = ".overrides.json";

    private OverrideStore() {}

    public static final class OverrideEntry {
        public final String rowAnchorKey;
        public final String nodeId;
        public final String keyDisplay;
        public final Map<String, String> keyValues;
        public final Map<String, String> expectedOriginalValues;
        public final Map<String, String> cellPatches;
        public final String decision; // "PATCH_AND_ACCEPT" | "REJECT_ROW"
        public final String updatedAt;

        public OverrideEntry(String rowAnchorKey, String nodeId, String keyDisplay,
                             Map<String, String> keyValues,
                             Map<String, String> expectedOriginalValues,
                             Map<String, String> cellPatches,
                             String decision, String updatedAt) {
            if (rowAnchorKey == null || rowAnchorKey.isBlank()) {
                throw new IllegalArgumentException("Override entry requires rowAnchorKey.");
            }
            if (!"PATCH_AND_ACCEPT".equals(decision) && !"REJECT_ROW".equals(decision)) {
                throw new IllegalArgumentException("Override decision must be PATCH_AND_ACCEPT or REJECT_ROW.");
            }
            this.rowAnchorKey = rowAnchorKey;
            this.nodeId = nodeId == null ? "" : nodeId;
            this.keyDisplay = keyDisplay == null ? rowAnchorKey : keyDisplay;
            this.keyValues = keyValues == null ? Map.of() : new LinkedHashMap<>(keyValues);
            this.expectedOriginalValues = expectedOriginalValues == null ? Map.of() : new LinkedHashMap<>(expectedOriginalValues);
            this.cellPatches = cellPatches == null ? Map.of() : new LinkedHashMap<>(cellPatches);
            this.decision = decision;
            this.updatedAt = updatedAt == null ? "" : updatedAt;
        }

        public ObjectNode toJson(ObjectMapper mapper) {
            ObjectNode out = mapper.createObjectNode()
                    .put("rowAnchorKey", rowAnchorKey)
                    .put("nodeId", nodeId)
                    .put("keyDisplay", keyDisplay)
                    .put("decision", decision)
                    .put("updatedAt", updatedAt);
            putStringMap(out, "keyValues", keyValues);
            putStringMap(out, "expectedOriginalValues", expectedOriginalValues);
            putStringMap(out, "cellPatches", cellPatches);
            return out;
        }

        public static OverrideEntry fromJson(JsonNode node) {
            return new OverrideEntry(
                    node.path("rowAnchorKey").asText(""),
                    node.path("nodeId").asText(""),
                    node.path("keyDisplay").asText(""),
                    readStringMap(node.path("keyValues")),
                    readStringMap(node.path("expectedOriginalValues")),
                    readStringMap(node.path("cellPatches")),
                    node.path("decision").asText("PATCH_AND_ACCEPT"),
                    node.path("updatedAt").asText(""));
        }
    }

    public static final class LoadedOverrides {
        public final Map<String, OverrideEntry> byAnchor;
        public final String revision;

        public LoadedOverrides(Map<String, OverrideEntry> byAnchor, String revision) {
            this.byAnchor = byAnchor;
            this.revision = revision;
        }
    }

    public static LoadedOverrides load(Path projectRoot, String pipelineId, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        if (!PipelineSpec.isValidPipelineId(pipelineId)) {
            throw new IllegalArgumentException("Invalid pipeline id: " + pipelineId);
        }
        Path file = overridesPath(root, pipelineId);
        TreeMap<String, OverrideEntry> sorted = new TreeMap<>();
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return new LoadedOverrides(sorted, "");
        }
        byte[] bytes = StudioSourceSupport.readProjectBytes(file, MAX_BYTES);
        String rev = PipelineStore.sha256Base64(bytes);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        JsonNode rootNode = mapper.readTree(text);
        if (rootNode == null || !rootNode.isObject() || rootNode.path("schemaVersion").asInt() != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Overrides file requires schemaVersion 1.");
        }
        JsonNode entries = rootNode.path("overrides");
        if (entries.isArray()) {
            for (JsonNode item : entries) {
                OverrideEntry entry = OverrideEntry.fromJson(item);
                sorted.put(entry.rowAnchorKey, entry);
            }
        }
        return new LoadedOverrides(sorted, rev);
    }

    public static LoadedOverrides upsert(Path projectRoot, String pipelineId, OverrideEntry entry,
                                         String expectedRevision, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        LoadedOverrides current = load(root, pipelineId, mapper);
        String expected = expectedRevision == null ? "" : expectedRevision;
        if (!current.revision.equals(expected)) {
            throw new IOException("Overrides file changed on disk. Reload before saving.");
        }
        TreeMap<String, OverrideEntry> next = new TreeMap<>(current.byAnchor);
        next.put(entry.rowAnchorKey, entry);
        return writeSorted(root, pipelineId, next, mapper);
    }

    public static LoadedOverrides revert(Path projectRoot, String pipelineId, String rowAnchorKey,
                                         String expectedRevision, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        LoadedOverrides current = load(root, pipelineId, mapper);
        String expected = expectedRevision == null ? "" : expectedRevision;
        if (!current.revision.equals(expected)) {
            throw new IOException("Overrides file changed on disk. Reload before saving.");
        }
        TreeMap<String, OverrideEntry> next = new TreeMap<>(current.byAnchor);
        next.remove(rowAnchorKey);
        return writeSorted(root, pipelineId, next, mapper);
    }

    private static LoadedOverrides writeSorted(Path root, String pipelineId,
                                               TreeMap<String, OverrideEntry> sorted,
                                               ObjectMapper mapper) throws Exception {
        StudioSourceSupport.ensureProjectDirectory(root, PipelineStore.PIPELINES_DIR);
        ObjectNode out = mapper.createObjectNode().put("schemaVersion", SCHEMA_VERSION).put("pipelineId", pipelineId);
        ArrayNode arr = out.putArray("overrides");
        for (OverrideEntry entry : sorted.values()) {
            arr.add(entry.toJson(mapper));
        }
        String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(out) + "\n";
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IOException("Overrides file exceeds 512 KiB.");
        }
        Path target = overridesPath(root, pipelineId);
        StudioSourceSupport.atomicWriteUtf8(target, json);
        return load(root, pipelineId, mapper);
    }

    public static Map<String, List<OntopLensesCompilerVisitor.OverrideRow>> toCompilerRows(LoadedOverrides loaded) {
        Map<String, List<OntopLensesCompilerVisitor.OverrideRow>> byNode = new LinkedHashMap<>();
        if (loaded == null) return byNode;
        for (OverrideEntry entry : loaded.byAnchor.values()) {
            if (entry.keyValues.isEmpty()) continue;
            byNode.computeIfAbsent(entry.nodeId, k -> new ArrayList<>())
                    .add(new OntopLensesCompilerVisitor.OverrideRow(
                            entry.rowAnchorKey,
                            entry.keyValues,
                            entry.cellPatches,
                            "REJECT_ROW".equals(entry.decision)));
        }
        return byNode;
    }

    public static Path overridesPath(Path root, String pipelineId) throws IOException {
        return StudioSourceSupport.projectLocalFile(root, PipelineStore.PIPELINES_DIR + "/" + pipelineId + SUFFIX);
    }

    private static void putStringMap(ObjectNode parent, String field, Map<String, String> map) {
        ObjectNode obj = parent.putObject(field);
        for (Map.Entry<String, String> e : new TreeMap<>(map).entrySet()) {
            if (e.getValue() == null) obj.putNull(e.getKey());
            else obj.put(e.getKey(), e.getValue());
        }
    }

    private static Map<String, String> readStringMap(JsonNode node) {
        Map<String, String> map = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                map.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asText());
            }
        }
        return map;
    }
}

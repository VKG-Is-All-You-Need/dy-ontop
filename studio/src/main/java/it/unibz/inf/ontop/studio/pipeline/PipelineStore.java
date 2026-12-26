package it.unibz.inf.ontop.studio.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.source.SourceDescriptor;
import it.unibz.inf.ontop.studio.source.SourceKind;
import it.unibz.inf.ontop.studio.source.SourceManifestStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persists declarative pipeline definitions and staged Agent drafts under .dyontop/pipelines/. */
public final class PipelineStore {
    public static final String PIPELINES_DIR = ".dyontop/pipelines";
    public static final String STARTER_ID = "starter-dual-track";
    private static final String PIPELINE_SUFFIX = ".pipeline.json";
    private static final String DRAFT_SUFFIX = ".pipeline.draft.json";

    private PipelineStore() {}

    public static final class LoadedPipeline {
        public final PipelineSpec spec;
        public final String revision;
        public final boolean synthesized;
        public final boolean hasDraft;
        public final String draftRevision;

        public LoadedPipeline(PipelineSpec spec, String revision, boolean synthesized,
                              boolean hasDraft, String draftRevision) {
            this.spec = spec;
            this.revision = revision;
            this.synthesized = synthesized;
            this.hasDraft = hasDraft;
            this.draftRevision = draftRevision;
        }
    }

    public static List<ObjectNode> list(Path projectRoot, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path dir = StudioSourceSupport.projectLocalFile(root, PIPELINES_DIR);
        List<ObjectNode> items = new ArrayList<>();
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path entry : stream) {
                    if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        names.add(entry.getFileName().toString());
                    }
                }
            }
            Collections.sort(names);
            for (String name : names) {
                if (!name.endsWith(PIPELINE_SUFFIX)) continue;
                String id = name.substring(0, name.length() - PIPELINE_SUFFIX.length());
                if (!PipelineSpec.isValidPipelineId(id)) continue;
                LoadedPipeline loaded = load(root, id, mapper);
                items.add(mapper.createObjectNode()
                        .put("id", loaded.spec.id)
                        .put("name", loaded.spec.name)
                        .put("revision", loaded.revision)
                        .put("semanticDigest", loaded.spec.semanticDigest(mapper))
                        .put("nodeCount", loaded.spec.nodes.size())
                        .put("edgeCount", loaded.spec.edges.size())
                        .put("synthesized", false)
                        .put("hasDraft", loaded.hasDraft));
            }
        }
        if (items.isEmpty()) {
            PipelineSpec starter = synthesizeStarter(root, mapper);
            boolean hasDraft = Files.isRegularFile(draftPath(root, starter.id), LinkOption.NOFOLLOW_LINKS);
            items.add(mapper.createObjectNode()
                    .put("id", starter.id)
                    .put("name", starter.name)
                    .put("revision", "")
                    .put("semanticDigest", starter.semanticDigest(mapper))
                    .put("nodeCount", starter.nodes.size())
                    .put("edgeCount", starter.edges.size())
                    .put("synthesized", true)
                    .put("hasDraft", hasDraft));
        }
        return items;
    }

    public static LoadedPipeline load(Path projectRoot, String pipelineId, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        if (!PipelineSpec.isValidPipelineId(pipelineId)) {
            throw new IllegalArgumentException("Invalid pipeline id: " + pipelineId);
        }
        Path file = pipelinePath(root, pipelineId);
        Path draft = draftPath(root, pipelineId);
        boolean hasDraft = Files.isRegularFile(draft, LinkOption.NOFOLLOW_LINKS);
        String draftRev = hasDraft ? sha256Base64(StudioSourceSupport.readProjectBytes(draft, PipelineSpec.MAX_BYTES)) : "";
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (STARTER_ID.equals(pipelineId)) {
                return new LoadedPipeline(synthesizeStarter(root, mapper), "", true, hasDraft, draftRev);
            }
            throw new IllegalArgumentException("Pipeline not found: " + pipelineId);
        }
        byte[] bytes = StudioSourceSupport.readProjectBytes(file, PipelineSpec.MAX_BYTES);
        String rev = sha256Base64(bytes);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        PipelineSpec spec = PipelineSpec.fromJson(mapper.readTree(text), mapper);
        return new LoadedPipeline(spec, rev, false, hasDraft, draftRev);
    }

    public static LoadedPipeline save(Path projectRoot, PipelineSpec spec, String expectedRevision,
                                      ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        StudioSourceSupport.ensureProjectDirectory(root, PIPELINES_DIR);
        Path target = pipelinePath(root, spec.id);
        String currentRev = "";
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            currentRev = sha256Base64(StudioSourceSupport.readProjectBytes(target, PipelineSpec.MAX_BYTES));
        }
        String expected = expectedRevision == null ? "" : expectedRevision;
        if (!currentRev.equals(expected)) {
            throw new IOException("Pipeline file changed on disk. Reload before saving.");
        }
        String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(spec.toJson(mapper)) + "\n";
        if (json.getBytes(StandardCharsets.UTF_8).length > PipelineSpec.MAX_BYTES) {
            throw new IOException("Pipeline definition exceeds 256 KiB.");
        }
        StudioSourceSupport.atomicWriteUtf8(target, json);
        return load(root, spec.id, mapper);
    }

    public static String saveDraft(Path projectRoot, String pipelineId, PipelineSpec proposal,
                                   String saveAsName, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        if (!PipelineSpec.isValidPipelineId(pipelineId)) {
            throw new IllegalArgumentException("Invalid pipeline id: " + pipelineId);
        }
        String effectiveName;
        if (saveAsName == null || saveAsName.isBlank()) {
            effectiveName = pipelineId + DRAFT_SUFFIX;
        } else {
            String trimmed = saveAsName.trim();
            if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..") || trimmed.startsWith(".")) {
                throw new IllegalArgumentException("Supply a plain draft filename or bare slug inside .dyontop/pipelines/ (no slashes, '..', or leading dot).");
            }
            if (trimmed.endsWith(DRAFT_SUFFIX)) {
                String stem = trimmed.substring(0, trimmed.length() - DRAFT_SUFFIX.length());
                if (stem.isEmpty() || !stem.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                    throw new IllegalArgumentException("Draft filename stem must match [A-Za-z0-9][A-Za-z0-9._-]{0,63} before " + DRAFT_SUFFIX + ".");
                }
                effectiveName = trimmed;
            } else if (trimmed.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,62}")) {
                effectiveName = trimmed + DRAFT_SUFFIX;
            } else {
                throw new IllegalArgumentException(
                        "Draft save-as must be a bare slug (e.g. 'draft', 'clean-v1') or end with " + DRAFT_SUFFIX + ".");
            }
        }
        StudioSourceSupport.ensureProjectDirectory(root, PIPELINES_DIR);
        Path target = StudioSourceSupport.projectLocalFile(root, PIPELINES_DIR + "/" + effectiveName);
        String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(proposal.toJson(mapper)) + "\n";
        if (json.getBytes(StandardCharsets.UTF_8).length > PipelineSpec.MAX_BYTES) {
            throw new IOException("Pipeline draft exceeds 256 KiB.");
        }
        StudioSourceSupport.atomicWriteUtf8(target, json);
        return root.relativize(target).toString().replace('\\', '/');
    }

    public static boolean delete(Path projectRoot, String pipelineId) throws IOException {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        if (!PipelineSpec.isValidPipelineId(pipelineId)) {
            throw new IllegalArgumentException("Invalid pipeline id: " + pipelineId);
        }
        boolean deleted = Files.deleteIfExists(pipelinePath(root, pipelineId));
        deleted |= Files.deleteIfExists(draftPath(root, pipelineId));
        deleted |= Files.deleteIfExists(StudioSourceSupport.projectLocalFile(root, PIPELINES_DIR + "/" + pipelineId + ".overrides.json"));
        return deleted;
    }

    public static LoadedPipeline rename(Path projectRoot, String oldId, String newName, ObjectMapper mapper) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        LoadedPipeline loaded = load(root, oldId, mapper);
        String cleanName = newName == null ? "" : newName.trim();
        if (cleanName.isEmpty() || cleanName.length() > 160) {
            throw new IllegalArgumentException("Pipeline name must be 1 to 160 characters.");
        }
        PipelineSpec renamed = new PipelineSpec(loaded.spec.id, cleanName, loaded.spec.description,
                loaded.spec.nodes, loaded.spec.edges, loaded.spec.layout);
        return save(root, renamed, loaded.revision, mapper);
    }

    public static Path pipelinePath(Path root, String pipelineId) throws IOException {
        return StudioSourceSupport.projectLocalFile(root, PIPELINES_DIR + "/" + pipelineId + PIPELINE_SUFFIX);
    }

    public static Path draftPath(Path root, String pipelineId) throws IOException {
        return StudioSourceSupport.projectLocalFile(root, PIPELINES_DIR + "/" + pipelineId + DRAFT_SUFFIX);
    }

    /**
     * Synthesizes a zero-destruction dual-track starter pipeline from the project's existing sources
     * and ontology vocabulary without mutating dyontop.json or writing any files to disk.
     */
    public static PipelineSpec synthesizeStarter(Path projectRoot, ObjectMapper mapper) throws Exception {
        List<SourceDescriptor> sources = SourceManifestStore.listMerged(projectRoot, mapper);
        ObjectNode vocab = StudioSourceSupport.readProjectOntologyVocabulary(projectRoot);
        String primaryClass = vocab.path("classes").size() > 0
                ? vocab.path("classes").get(0).path("iri").asText("https://example.org/maintenance/Equipment")
                : "https://example.org/maintenance/Equipment";

        SourceDescriptor structured = null;
        SourceDescriptor jdbc = null;
        SourceDescriptor doc = null;
        SourceDescriptor kg = null;
        for (SourceDescriptor src : sources) {
            if (src.kind() == SourceKind.DUCKDB_STRUCTURED) {
                if (structured == null || src.label().toLowerCase().contains("telemetry")) {
                    structured = src;
                }
            } else if (src.kind() == SourceKind.VKG_RELATIONAL && jdbc == null) {
                jdbc = src;
            } else if (src.kind() == SourceKind.UNSTRUCTURED_CORPUS && doc == null) {
                doc = src;
            } else if (src.kind() == SourceKind.EXTERNAL_KG && kg == null) {
                kg = src;
            }
        }

        List<PipelineSpec.PipelineNode> nodes = new ArrayList<>();
        List<PipelineSpec.PipelineEdge> edges = new ArrayList<>();
        Map<String, PipelineSpec.NodePosition> layout = new LinkedHashMap<>();

        SourceDescriptor sqlSrc = structured != null ? structured
                : (SourceManifestStore.isRunnableJdbcSource(projectRoot, jdbc) ? jdbc : null);
        if (sqlSrc != null) {
            boolean isTelemetry = sqlSrc.label().toLowerCase().contains("telemetry");
            ObjectNode srcCfg = mapper.createObjectNode().put("sourceId", sqlSrc.id());
            if (isTelemetry) {
                ArrayNode keys = srcCfg.putArray("keyColumns");
                keys.add("equipment_id").add("reading_ts");
            } else {
                srcCfg.putArray("keyColumns");
            }
            nodes.add(new PipelineSpec.PipelineNode("src_sql", "source", "sql-relation", sqlSrc.label(), srcCfg));
            layout.put("src_sql", new PipelineSpec.NodePosition(40, 40));

            ObjectNode ruleCfg = mapper.createObjectNode().put("operator", "project-filter");
            ruleCfg.putArray("addedColumns");
            ruleCfg.putArray("hiddenColumns");
            if (isTelemetry) {
                ruleCfg.put("filterExpression", "status <> 'alert'");
                ruleCfg.putArray("keyColumns").add("equipment_id").add("reading_ts");
                ruleCfg.putArray("nonNullColumns").add("equipment_id").add("temperature_c");
            } else {
                ruleCfg.put("filterExpression", "");
                ruleCfg.putArray("keyColumns");
                ruleCfg.putArray("nonNullColumns");
            }
            nodes.add(new PipelineSpec.PipelineNode("rule_clean", "rule-transform", "sql-relation",
                    isTelemetry ? "Filter Alert & Null Check" : "Project & Clean", ruleCfg));
            layout.put("rule_clean", new PipelineSpec.NodePosition(330, 40));

            ObjectNode outCfg = mapper.createObjectNode()
                    .put("track", "vkg-lenses")
                    .put("targetClassIri", primaryClass)
                    .put("iriTemplate", isTelemetry
                            ? "https://example.org/maintenance/telemetry/{equipment_id}/{reading_ts}"
                            : "https://example.org/dy-ontop/entity/{id}");
            ArrayNode propMaps = outCfg.putArray("propertyMappings");
            ArrayNode shaclRules = outCfg.putArray("shaclRules");
            if (isTelemetry) {
                propMaps.addObject()
                        .put("column", "equipment_id")
                        .put("propertyIri", "http://www.w3.org/2000/01/rdf-schema#label");
                propMaps.addObject()
                        .put("column", "temperature_c")
                        .put("propertyIri", "https://example.org/maintenance/temperatureC")
                        .put("datatype", "http://www.w3.org/2001/XMLSchema#double");
                propMaps.addObject()
                        .put("column", "vibration_mm_s")
                        .put("propertyIri", "https://example.org/maintenance/vibrationMmS")
                        .put("datatype", "http://www.w3.org/2001/XMLSchema#double");
                propMaps.addObject()
                        .put("column", "status")
                        .put("propertyIri", "https://example.org/maintenance/status");
                shaclRules.addObject()
                        .put("column", "temperature_c")
                        .put("propertyIri", "https://example.org/maintenance/temperatureC")
                        .put("datatype", "http://www.w3.org/2001/XMLSchema#double")
                        .put("minCount", 1)
                        .put("minInclusive", -50.0)
                        .put("maxInclusive", 200.0);
                outCfg.putArray("keyColumns").add("equipment_id").add("reading_ts");
                outCfg.putArray("nonNullColumns").add("equipment_id").add("temperature_c");
            }
            nodes.add(new PipelineSpec.PipelineNode("out_vkg", "ontology-output", "sql-relation",
                    "Ontop Lenses & SHACL", outCfg));
            layout.put("out_vkg", new PipelineSpec.NodePosition(640, 40));

            edges.add(new PipelineSpec.PipelineEdge("e_sql_1", "src_sql", "rule_clean", "sql-relation"));
            edges.add(new PipelineSpec.PipelineEdge("e_sql_2", "rule_clean", "out_vkg", "sql-relation"));
        }

        SourceDescriptor rdfSrc = doc != null ? doc : kg;
        if (rdfSrc != null) {
            ObjectNode docCfg = mapper.createObjectNode().put("sourceId", rdfSrc.id());
            nodes.add(new PipelineSpec.PipelineNode("src_doc", "source", "rdf-facts", rdfSrc.label(), docCfg));
            layout.put("src_doc", new PipelineSpec.NodePosition(40, 190));

            ObjectNode extractCfg = mapper.createObjectNode().put("mode", "grounded-local");
            nodes.add(new PipelineSpec.PipelineNode("ext_doc", "llm-extract", "rdf-facts", "Grounded Extract", extractCfg));
            layout.put("ext_doc", new PipelineSpec.NodePosition(290, 190));

            ObjectNode revCfg = mapper.createObjectNode()
                    .put("requireVerbatimQuote", true)
                    .put("autoPropertyShapes", true);
            nodes.add(new PipelineSpec.PipelineNode("rev_doc", "human-review", "rdf-facts", "Evidence Review Gate", revCfg));
            layout.put("rev_doc", new PipelineSpec.NodePosition(530, 190));

            ObjectNode provCfg = mapper.createObjectNode()
                    .put("track", "prov-facts")
                    .put("targetClassIri", primaryClass)
                    .put("iriTemplate", "");
            nodes.add(new PipelineSpec.PipelineNode("out_prov", "ontology-output", "rdf-facts", "facts.nq + PROV-O", provCfg));
            layout.put("out_prov", new PipelineSpec.NodePosition(770, 190));

            edges.add(new PipelineSpec.PipelineEdge("e_rdf_1", "src_doc", "ext_doc", "rdf-facts"));
            edges.add(new PipelineSpec.PipelineEdge("e_rdf_2", "ext_doc", "rev_doc", "rdf-facts"));
            edges.add(new PipelineSpec.PipelineEdge("e_rdf_3", "rev_doc", "out_prov", "rdf-facts"));
        }

        if (nodes.isEmpty()) {
            ObjectNode srcCfg = mapper.createObjectNode().put("sourceId", "");
            nodes.add(new PipelineSpec.PipelineNode("src_empty", "source", "sql-relation", "Select Data Source", srcCfg));
            layout.put("src_empty", new PipelineSpec.NodePosition(40, 60));
            ObjectNode outCfg = mapper.createObjectNode()
                    .put("track", "vkg-lenses")
                    .put("targetClassIri", primaryClass)
                    .put("iriTemplate", "https://example.org/dy-ontop/entity/{id}");
            nodes.add(new PipelineSpec.PipelineNode("out_vkg", "ontology-output", "sql-relation", "Ontop Lenses & SHACL", outCfg));
            layout.put("out_vkg", new PipelineSpec.NodePosition(360, 60));
            edges.add(new PipelineSpec.PipelineEdge("e_empty", "src_empty", "out_vkg", "sql-relation"));
        }

        return new PipelineSpec(
                STARTER_ID,
                "Dual-Track Starter Pipeline",
                "Zero-destruction starter DAG pairing Ontop Lenses (SQL pushdown) with grounded document provenance (PROV-O).",
                nodes,
                edges,
                layout);
    }

    public static String sha256Base64(byte[] bytes) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}

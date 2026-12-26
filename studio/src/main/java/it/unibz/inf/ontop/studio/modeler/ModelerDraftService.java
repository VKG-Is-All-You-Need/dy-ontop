package it.unibz.inf.ontop.studio.modeler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.StudioToolValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Manages modeler read-only inspection (zero write), draft staging under .dyontop/modeler/,
 * semantic diff, and 3-topology optimistic-CAS atomic publish (FILES / ZIP / UNBOUND).
 */
public final class ModelerDraftService {
    public static final String MODELER_DIR = ".dyontop/modeler";
    public static final String SESSION_FILE = ".dyontop/modeler/session.json";
    public static final String DRAFT_ONTOLOGY = ".dyontop/modeler/ontology.draft.ttl";
    public static final String DRAFT_MAPPING_OBDA = ".dyontop/modeler/mapping.draft.obda";
    public static final String DRAFT_MAPPING_R2RML = ".dyontop/modeler/mapping.draft.r2rml.ttl";
    public static final String DRAFT_SHAPES = ".dyontop/modeler/shapes.draft.ttl";
    private static final int MAX_DRAFT_BYTES = 1024 * 1024;

    private ModelerDraftService() {}

    public static final class BaselineSnapshot {
        public final String topology; // FILES | ZIP | UNBOUND
        public final ObjectNode status;
        public final ObjectNode draft; // resolved active workspace draft
        public final String configRevision;
        public final String workspaceZipPath;
        public final String workspaceZipSha256;
        public final String mappingFormat; // obda | r2rml
        public final String ontologyText;
        public final String mappingText;
        public final String shapesText;
        public final Map<String, String> baseDigests;

        BaselineSnapshot(String topology, ObjectNode status, ObjectNode draft,
                         String configRevision, String workspaceZipPath, String workspaceZipSha256,
                         String mappingFormat, String ontologyText, String mappingText, String shapesText,
                         Map<String, String> baseDigests) {
            this.topology = topology;
            this.status = status;
            this.draft = draft;
            this.configRevision = configRevision;
            this.workspaceZipPath = workspaceZipPath;
            this.workspaceZipSha256 = workspaceZipSha256;
            this.mappingFormat = mappingFormat;
            this.ontologyText = ontologyText;
            this.mappingText = mappingText;
            this.shapesText = shapesText;
            this.baseDigests = baseDigests;
        }
    }

    public static BaselineSnapshot readBaseline(Path projectRoot) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectNode status = StudioSourceSupport.readProjectOntologyStatus(root);
        ObjectNode config = status.path("config").isObject() ? (ObjectNode) status.path("config") : StudioSourceSupport.json().createObjectNode();
        String configRevision = status.path("revision").asText("");
        JsonNode files = config.path("files");
        String zipRel = config.path("workspace").asText("");
        boolean hasFileRoles = files.has("ontology") || files.has("mapping") || files.has("shapes");
        boolean hasZip = !zipRel.isBlank();

        String topology;
        if (hasFileRoles) topology = "FILES";
        else if (hasZip) topology = "ZIP";
        else topology = "UNBOUND";

        String zipSha = "";
        if (hasZip) {
            Path zipPath = StudioSourceSupport.projectLocalFile(root, zipRel);
            if (Files.isRegularFile(zipPath, LinkOption.NOFOLLOW_LINKS)) {
                zipSha = sha256Base64(StudioSourceSupport.readProjectBytes(zipPath, MAX_DRAFT_BYTES));
            }
        }

        ObjectNode fullDraft = StudioSourceSupport.readProjectOntologyDraft(root);
        String format = fullDraft.path("format").asText("obda");
        String ont = fullDraft.path("documents").path("ontology").asText("");
        String map = fullDraft.path("documents").path("mapping").asText("");
        String shp = fullDraft.path("documents").path("shapes").asText("");

        Map<String, String> digests = new LinkedHashMap<>();
        digests.put("configRevision", configRevision);
        digests.put("workspaceZipSha256", zipSha);
        digests.put("ontologySha256", sha256Text(ont));
        digests.put("mappingSha256", sha256Text(map));
        digests.put("shapesSha256", sha256Text(shp));

        return new BaselineSnapshot(topology, status, fullDraft, configRevision, zipRel, zipSha,
                format, ont, map, shp, digests);
    }

    public static ObjectNode loadScene(Path projectRoot, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        BaselineSnapshot base = readBaseline(root);
        JsonNode session = readSessionIfExists(root);
        boolean hasDraft = session != null;

        String activeOnt = base.ontologyText;
        String activeMap = base.mappingText;
        String activeShp = base.shapesText;
        boolean reformattedFallback = false;
        Set<String> modifiedRoles = new LinkedHashSet<>();
        String draftRevision = "";
        ObjectNode layout = mapper.createObjectNode();

        if (hasDraft) {
            draftRevision = session.path("draftRevision").asText("");
            reformattedFallback = session.path("reformattedFallback").asBoolean(false);
            if (session.path("layout").isObject()) {
                layout = (ObjectNode) session.path("layout").deepCopy();
            }
            for (JsonNode r : session.path("modifiedRoles")) {
                modifiedRoles.add(r.asText());
            }
            String dOnt = readDraftFileIfExists(root, DRAFT_ONTOLOGY);
            if (dOnt != null) activeOnt = dOnt;
            String dMap = readDraftFileIfExists(root, mappingDraftPath(base.mappingFormat));
            if (dMap != null) activeMap = dMap;
            String dShp = readDraftFileIfExists(root, DRAFT_SHAPES);
            if (dShp != null) activeShp = dShp;
        }

        ObjectNode baseScene = TBoxGraphProjector.project(
                base.ontologyText, base.mappingText, "r2rml".equals(base.mappingFormat), base.shapesText, mapper);
        ObjectNode draftScene = hasDraft
                ? TBoxGraphProjector.project(activeOnt, activeMap, "r2rml".equals(base.mappingFormat), activeShp, mapper)
                : baseScene;
        ObjectNode annotated = hasDraft
                ? ModelerSemanticDiffer.annotateDiff(baseScene, draftScene, mapper)
                : baseScene;

        boolean hasBaseConflict = false;
        if (hasDraft) {
            JsonNode storedBase = session.path("baseDigests");
            for (Map.Entry<String, String> e : base.baseDigests.entrySet()) {
                if (!storedBase.path(e.getKey()).asText("").equals(e.getValue())) {
                    hasBaseConflict = true;
                    break;
                }
            }
        }

        annotated.put("ok", true)
                .put("hasDraft", hasDraft)
                .put("topology", base.topology)
                .put("workspaceZip", base.workspaceZipPath)
                .put("draftRevision", draftRevision)
                .put("reformattedFallback", reformattedFallback)
                .put("baseConflict", hasBaseConflict)
                .put("graphAvailable", base.status.path("graphAvailable").asBoolean(false));
        ObjectNode bd = annotated.putObject("baseDigests");
        for (Map.Entry<String, String> e : base.baseDigests.entrySet()) bd.put(e.getKey(), e.getValue());
        ArrayNode mr = annotated.putArray("modifiedRoles");
        for (String r : modifiedRoles) mr.add(r);
        annotated.set("layout", layout);
        return annotated;
    }

    public static ObjectNode readDiff(Path projectRoot) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        BaselineSnapshot base = readBaseline(root);
        JsonNode session = readSessionIfExists(root);
        boolean hasDraft = session != null;

        String draftOnt = hasDraft ? coalesce(readDraftFileIfExists(root, DRAFT_ONTOLOGY), base.ontologyText) : base.ontologyText;
        String draftMap = hasDraft ? coalesce(readDraftFileIfExists(root, mappingDraftPath(base.mappingFormat)), base.mappingText) : base.mappingText;
        String draftShp = hasDraft ? coalesce(readDraftFileIfExists(root, DRAFT_SHAPES), base.shapesText) : base.shapesText;

        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("hasDraft", hasDraft)
                .put("topology", base.topology)
                .put("mappingFormat", base.mappingFormat)
                .put("draftRevision", hasDraft ? session.path("draftRevision").asText("") : "")
                .put("reformattedFallback", hasDraft && session.path("reformattedFallback").asBoolean(false));
        out.putObject("ontology").put("original", base.ontologyText).put("modified", draftOnt)
                .put("changed", !base.ontologyText.equals(draftOnt));
        out.putObject("mapping").put("original", base.mappingText).put("modified", draftMap)
                .put("changed", !base.mappingText.equals(draftMap));
        out.putObject("shapes").put("original", base.shapesText).put("modified", draftShp)
                .put("changed", !base.shapesText.equals(draftShp));
        return out;
    }

    public static ObjectNode buildCandidateWorkspaceDraft(Path projectRoot) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        BaselineSnapshot base = readBaseline(root);
        JsonNode session = readSessionIfExists(root);
        ObjectNode candidate = base.draft.deepCopy();
        if (session != null) {
            String dOnt = readDraftFileIfExists(root, DRAFT_ONTOLOGY);
            if (dOnt != null) candidate.withObjectProperty("documents").put("ontology", dOnt);
            String dMap = readDraftFileIfExists(root, mappingDraftPath(base.mappingFormat));
            if (dMap != null) candidate.withObjectProperty("documents").put("mapping", dMap);
            String dShp = readDraftFileIfExists(root, DRAFT_SHAPES);
            if (dShp != null) candidate.withObjectProperty("documents").put("shapes", dShp);
        }
        return candidate;
    }

    private static final List<String> ALLOWED_OPS = List.of(
            "UPSERT_CLASS", "REMOVE_CLASS",
            "UPSERT_OBJECT_PROPERTY", "REMOVE_OBJECT_PROPERTY",
            "UPSERT_DATA_PROPERTY", "REMOVE_DATA_PROPERTY",
            "UPSERT_SHAPE", "REMOVE_SHAPE",
            "UPSERT_MAPPING", "REMOVE_MAPPING",
            "RESTORE_CLASS", "RESTORE_EDGE");
    private static final List<String> ALLOWED_NODE_KINDS = List.of(
            "ENTITY_CLASS", "REIFIED_RELATION_CLASS", "REIFIED_RELATION");
    private static final Set<String> APPLY_OPS_KEYS = Set.of("operation", "ops", "layout");
    private static final String MODELER_EXPECTED_SHAPE =
            "{ops: [{op, ...}], layout?: {[nodeId]: {x, y}}}. Valid op values: " + String.join(", ", ALLOWED_OPS) + ".";

    public static ObjectNode applyOps(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        ArrayNode validationErrors = mapper.createArrayNode();
        if (request == null || !request.isObject()) {
            validationErrors.add(StudioToolValidationException.errorItem("", request == null ? "null" : request.getNodeType().name(),
                    "Ontology proposal must be a JSON object with an ops array.", null));
            throw StudioToolValidationException.validationErrors(
                    "Ontology proposal must be a JSON object.", validationErrors, modelerAllowedValues(mapper), MODELER_EXPECTED_SHAPE);
        }
        var reqFields = request.fieldNames();
        while (reqFields.hasNext()) {
            String key = reqFields.next();
            if (!APPLY_OPS_KEYS.contains(key)) {
                validationErrors.add(StudioToolValidationException.errorItem(key, key,
                        "Unknown top-level field '" + key + "' in ontology proposal.", List.of("ops", "layout")));
            }
        }
        boolean hasLayout = request.path("layout").isObject() && request.path("layout").size() > 0;
        JsonNode opsNode = request.get("ops");
        boolean hasOps = opsNode != null && opsNode.isArray() && opsNode.size() > 0;
        if (opsNode != null && !opsNode.isArray()) {
            validationErrors.add(StudioToolValidationException.errorItem("ops", opsNode.getNodeType().name(),
                    "Field 'ops' must be an array of edit operations.", null));
        } else if (!hasOps && !hasLayout) {
            validationErrors.add(StudioToolValidationException.errorItem("ops", "[]",
                    "Ontology proposal contains no operations and no layout changes. Supply at least one item in 'ops'.",
                    ALLOWED_OPS));
        }
        if (hasOps) {
            for (int i = 0; i < opsNode.size(); i++) {
                JsonNode rawOp = opsNode.get(i);
                String opPath = "ops[" + i + "]";
                if (!rawOp.isObject()) {
                    validationErrors.add(StudioToolValidationException.errorItem(opPath, rawOp.getNodeType().name(),
                            "Each entry in ops must be an object.", null));
                    continue;
                }
                String opType = rawOp.path("op").asText("").trim();
                if (!ALLOWED_OPS.contains(opType)) {
                    validationErrors.add(StudioToolValidationException.errorItem(opPath + ".op", opType,
                            "Unsupported ontology op '" + opType + "'. Choose one of: " + String.join(", ", ALLOWED_OPS) + ".",
                            ALLOWED_OPS));
                    continue;
                }
                validateModelerOp(rawOp, opType, opPath, validationErrors);
            }
        }
        if (validationErrors.size() > 0) {
            throw StudioToolValidationException.validationErrors(
                    "Invalid ontology proposal (" + validationErrors.size() + " error(s)): "
                            + validationErrors.get(0).path("message").asText(),
                    validationErrors, modelerAllowedValues(mapper), MODELER_EXPECTED_SHAPE);
        }

        BaselineSnapshot base = readBaseline(root);
        JsonNode existingSession = readSessionIfExists(root);

        String ontText = existingSession != null
                ? coalesce(readDraftFileIfExists(root, DRAFT_ONTOLOGY), base.ontologyText) : base.ontologyText;
        String mapText = existingSession != null
                ? coalesce(readDraftFileIfExists(root, mappingDraftPath(base.mappingFormat)), base.mappingText) : base.mappingText;
        String shpText = existingSession != null
                ? coalesce(readDraftFileIfExists(root, DRAFT_SHAPES), base.shapesText) : base.shapesText;
        boolean reformattedFallback = existingSession != null && existingSession.path("reformattedFallback").asBoolean(false);
        Set<String> modifiedRoles = new LinkedHashSet<>();
        if (existingSession != null) {
            for (JsonNode r : existingSession.path("modifiedRoles")) modifiedRoles.add(r.asText());
        }
        ObjectNode layout = existingSession != null && existingSession.path("layout").isObject()
                ? (ObjectNode) existingSession.path("layout").deepCopy() : mapper.createObjectNode();

        if (request.path("layout").isObject()) {
            layout.setAll((ObjectNode) request.path("layout"));
        }

        // Convert JSON edit operations
        List<OntologyTurtleCodec.ModelEditOp> ontOps = new ArrayList<>();
        List<OntologyTurtleCodec.ShapeEditOp> shpOps = new ArrayList<>();
        List<ObdaDocumentCodec.TriplesMapPatch> mapPatches = new ArrayList<>();
        Map<String, String> newMapPrefixes = new LinkedHashMap<>();

        if (hasOps) {
            for (JsonNode rawOp : opsNode) {
                String opType = rawOp.path("op").asText("").trim();
                if ("UPSERT_CLASS".equals(opType) || "REMOVE_CLASS".equals(opType)
                        || "UPSERT_OBJECT_PROPERTY".equals(opType) || "REMOVE_OBJECT_PROPERTY".equals(opType)
                        || "UPSERT_DATA_PROPERTY".equals(opType) || "REMOVE_DATA_PROPERTY".equals(opType)) {
                    OntologyTurtleCodec.ModelEditOp op = parseModelEditOp(rawOp, opType);
                    ontOps.add(op);
                    // Dual OWL2 + SHACL cardinality synchronization
                    if ("UPSERT_CLASS".equals(opType)) {
                        OntologyTurtleCodec.ShapeEditOp shapeOp = buildShapeOpForClass(op);
                        if (shapeOp != null) shpOps.add(shapeOp);
                    } else if ("REMOVE_CLASS".equals(opType)) {
                        OntologyTurtleCodec.ShapeEditOp rmShape = new OntologyTurtleCodec.ShapeEditOp();
                        rmShape.kind = OntologyTurtleCodec.ShapeEditOp.Kind.REMOVE_SHAPE;
                        rmShape.targetClassIri = op.iri;
                        shpOps.add(rmShape);
                    }
                } else if ("UPSERT_SHAPE".equals(opType) || "REMOVE_SHAPE".equals(opType)) {
                    shpOps.add(parseShapeOp(rawOp, opType));
                } else if ("UPSERT_MAPPING".equals(opType) || "REMOVE_MAPPING".equals(opType)) {
                    ObdaDocumentCodec.TriplesMapPatch patch = parseMappingPatch(rawOp, opType);
                    mapPatches.add(patch);
                } else if ("RESTORE_CLASS".equals(opType)) {
                    // Restore class from baseline Turtle spans into draft
                    String restoreIri = rawOp.path("iri").asText("");
                    OntologyTurtleCodec.ParsedOntology baseOnt = OntologyTurtleCodec.parseOntology(base.ontologyText);
                    for (OntologyTurtleCodec.SubjectSpan sp : baseOnt.spanIndex.spans) {
                        if (sp.subjectIri.equals(restoreIri)) {
                            ontText = ontText + (ontText.endsWith("\n\n") || ontText.isEmpty() ? "" : "\n\n")
                                    + base.ontologyText.substring(sp.commentStart, sp.endOffset) + "\n";
                            modifiedRoles.add("ontology");
                            break;
                        }
                    }
                } else if ("RESTORE_EDGE".equals(opType)) {
                    String restoreProp = rawOp.path("propertyIri").asText("");
                    OntologyTurtleCodec.ParsedOntology baseOnt = OntologyTurtleCodec.parseOntology(base.ontologyText);
                    for (OntologyTurtleCodec.SubjectSpan sp : baseOnt.spanIndex.spans) {
                        if (sp.subjectIri.equals(restoreProp)) {
                            ontText = ontText + (ontText.endsWith("\n\n") || ontText.isEmpty() ? "" : "\n\n")
                                    + base.ontologyText.substring(sp.commentStart, sp.endOffset) + "\n";
                            modifiedRoles.add("ontology");
                            break;
                        }
                    }
                }
            }
        }

        if (!ontOps.isEmpty()) {
            OntologyTurtleCodec.PatchResult ontRes = OntologyTurtleCodec.applyOntologyOperations(
                    ontText, ontOps, Locale.getDefault());
            ontText = ontRes.turtle;
            reformattedFallback = reformattedFallback || ontRes.reformattedFallback;
            modifiedRoles.add("ontology");
            // Share ontology prefixes with mapping file
            OntologyTurtleCodec.ParsedOntology parsed = OntologyTurtleCodec.parseOntology(ontText);
            newMapPrefixes.putAll(parsed.prefixes);
        }
        if (!shpOps.isEmpty()) {
            OntologyTurtleCodec.PatchResult shpRes = OntologyTurtleCodec.applyShaclOperations(shpText, shpOps);
            shpText = shpRes.turtle;
            reformattedFallback = reformattedFallback || shpRes.reformattedFallback;
            modifiedRoles.add("shapes");
        }
        if (!mapPatches.isEmpty()) {
            if ("r2rml".equals(base.mappingFormat)) {
                throw new IllegalArgumentException("Direct mapping patching currently supports OBDA (.obda); edit R2RML source via raw editor.");
            }
            if (newMapPrefixes.isEmpty()) {
                newMapPrefixes.putAll(OntologyTurtleCodec.parseOntology(ontText).prefixes);
            }
            mapText = ObdaDocumentCodec.upsertOrRemoveMappings(mapText, newMapPrefixes, mapPatches);
            modifiedRoles.add("mapping");
        }

        return writeDraftSession(root, base, existingSession, ontText, mapText, shpText,
                modifiedRoles, reformattedFallback, layout, dataDir);
    }

    public static ObjectNode saveRaw(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        BaselineSnapshot base = readBaseline(root);
        JsonNode existingSession = readSessionIfExists(root);

        String role = request.path("role").asText("");
        String content = request.path("content").asText("");
        if (!Set.of("ontology", "mapping", "shapes").contains(role)) {
            throw new IllegalArgumentException("Choose ontology, mapping, or shapes.");
        }
        if (content.getBytes(StandardCharsets.UTF_8).length > MAX_DRAFT_BYTES) {
            throw new IllegalArgumentException("Draft exceeds 1 MiB limit.");
        }
        // Validate syntax immediately before staging
        if ("ontology".equals(role)) {
            OntologyTurtleCodec.verifyOntologyRoundTrip(content);
        } else if ("shapes".equals(role)) {
            OntologyTurtleCodec.verifyShaclRoundTrip(content);
        } else if ("mapping".equals(role) && !"r2rml".equals(base.mappingFormat)) {
            ObdaDocumentCodec.verifyObdaRoundTrip(content);
        }

        String ontText = existingSession != null ? coalesce(readDraftFileIfExists(root, DRAFT_ONTOLOGY), base.ontologyText) : base.ontologyText;
        String mapText = existingSession != null ? coalesce(readDraftFileIfExists(root, mappingDraftPath(base.mappingFormat)), base.mappingText) : base.mappingText;
        String shpText = existingSession != null ? coalesce(readDraftFileIfExists(root, DRAFT_SHAPES), base.shapesText) : base.shapesText;

        Set<String> modifiedRoles = new LinkedHashSet<>();
        if (existingSession != null) {
            for (JsonNode r : existingSession.path("modifiedRoles")) modifiedRoles.add(r.asText());
        }
        ObjectNode layout = existingSession != null && existingSession.path("layout").isObject()
                ? (ObjectNode) existingSession.path("layout").deepCopy() : StudioSourceSupport.json().createObjectNode();

        if ("ontology".equals(role)) ontText = content;
        else if ("mapping".equals(role)) mapText = content;
        else shpText = content;
        modifiedRoles.add(role);

        return writeDraftSession(root, base, existingSession, ontText, mapText, shpText,
                modifiedRoles, false, layout, dataDir);
    }

    private static ObjectNode writeDraftSession(Path root,
                                                BaselineSnapshot base,
                                                JsonNode existingSession,
                                                String ontText,
                                                String mapText,
                                                String shpText,
                                                Set<String> modifiedRoles,
                                                boolean reformattedFallback,
                                                ObjectNode layout,
                                                Path dataDir) throws Exception {
        StudioSourceSupport.ensureProjectDirectory(root, MODELER_DIR);
        if (modifiedRoles.contains("ontology")) {
            StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_ONTOLOGY), ontText);
        }
        if (modifiedRoles.contains("mapping")) {
            StudioSourceSupport.atomicWriteUtf8(
                    StudioSourceSupport.projectLocalFile(root, mappingDraftPath(base.mappingFormat)), mapText);
        }
        if (modifiedRoles.contains("shapes")) {
            StudioSourceSupport.atomicWriteUtf8(StudioSourceSupport.projectLocalFile(root, DRAFT_SHAPES), shpText);
        }

        // Preserve original baseDigests across multi-step draft edits so drift since draft start is detected!
        ObjectNode baseDigestsNode = StudioSourceSupport.json().createObjectNode();
        if (existingSession != null && existingSession.path("baseDigests").isObject()) {
            baseDigestsNode.setAll((ObjectNode) existingSession.path("baseDigests"));
        } else {
            for (Map.Entry<String, String> e : base.baseDigests.entrySet()) {
                baseDigestsNode.put(e.getKey(), e.getValue());
            }
        }

        String draftRevision = sha256Text(ontText + "\0" + mapText + "\0" + shpText + "\0" + String.join(",", modifiedRoles));
        ObjectNode session = StudioSourceSupport.json().createObjectNode()
                .put("schemaVersion", 1)
                .put("topology", base.topology)
                .put("draftRevision", draftRevision)
                .put("reformattedFallback", reformattedFallback);
        session.set("baseDigests", baseDigestsNode);
        ArrayNode mr = session.putArray("modifiedRoles");
        for (String r : modifiedRoles) mr.add(r);
        session.set("layout", layout);

        StudioSourceSupport.atomicWriteUtf8(
                StudioSourceSupport.projectLocalFile(root, SESSION_FILE),
                StudioSourceSupport.json().writerWithDefaultPrettyPrinter().writeValueAsString(session) + "\n");

        return loadScene(root, dataDir);
    }

    public static ObjectNode publish(Path projectRoot, JsonNode request, Path dataDir) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        ObjectMapper mapper = StudioSourceSupport.json();
        JsonNode session = readSessionIfExists(root);
        if (session == null) {
            return mapper.createObjectNode().put("ok", false).put("code", "NO_DRAFT")
                    .put("message", "No staged modeler draft to publish.");
        }

        String expectedDraftRev = request.path("expectedDraftRevision").asText("");
        String actualDraftRev = session.path("draftRevision").asText("");
        if (!expectedDraftRev.isEmpty() && !expectedDraftRev.equals(actualDraftRev)) {
            return mapper.createObjectNode().put("ok", false).put("code", "STALE_DRAFT_REVISION")
                    .put("message", "The staged draft changed. Reload before publishing.");
        }

        // CAS baseline digest verification
        BaselineSnapshot live = readBaseline(root);
        JsonNode storedBase = session.path("baseDigests");
        for (Map.Entry<String, String> e : live.baseDigests.entrySet()) {
            String recorded = storedBase.path(e.getKey()).asText("");
            if (!recorded.equals(e.getValue())) {
                return mapper.createObjectNode().put("ok", false).put("code", "BASE_CONFLICT")
                        .put("message", "Project baseline changed on disk (" + e.getKey() + "). Reload or discard draft before publishing.");
            }
        }
        if (request.path("expectedBaseDigests").isObject()) {
            JsonNode expBase = request.path("expectedBaseDigests");
            for (Map.Entry<String, String> e : live.baseDigests.entrySet()) {
                if (expBase.has(e.getKey()) && !expBase.path(e.getKey()).asText("").equals(e.getValue())) {
                    return mapper.createObjectNode().put("ok", false).put("code", "BASE_CONFLICT")
                            .put("message", "Baseline digest mismatch (" + e.getKey() + "). Reload before publishing.");
                }
            }
        }

        // Re-validate before atomic commit
        ObjectNode candidate = buildCandidateWorkspaceDraft(root);
        RelationCatalogResolver.Catalog catalog = RelationCatalogResolver.resolve(root, candidate, dataDir);
        ObjectNode validation = ModelerValidator.validate(root, candidate, catalog, dataDir);
        if (!validation.path("valid").asBoolean(false)) {
            return mapper.createObjectNode().put("ok", false).put("code", "VALIDATION_FAILED")
                    .put("message", "Resolve validation errors before publishing.")
                    .set("validation", validation);
        }

        Set<String> modifiedRoles = new LinkedHashSet<>();
        for (JsonNode r : session.path("modifiedRoles")) modifiedRoles.add(r.asText());

        String dOnt = readDraftFileIfExists(root, DRAFT_ONTOLOGY);
        String dMap = readDraftFileIfExists(root, mappingDraftPath(live.mappingFormat));
        String dShp = readDraftFileIfExists(root, DRAFT_SHAPES);

        // 3-topology atomic publish
        if ("FILES".equals(live.topology)) {
            ObjectNode config = live.status.path("config").isObject()
                    ? (ObjectNode) live.status.path("config").deepCopy()
                    : mapper.createObjectNode().put("schemaVersion", 1);
            ObjectNode files = config.withObjectProperty("files");
            boolean manifestChanged = false;
            String baseDir = files.has("ontology") ? parentDir(files.path("ontology").asText()) : "";

            if (modifiedRoles.contains("ontology") && dOnt != null) {
                String rel = files.path("ontology").asText(joinRel(baseDir, "model.ttl"));
                if (!files.has("ontology")) { files.put("ontology", rel); manifestChanged = true; }
                publishFileAtomic(root, rel, dOnt);
            }
            if (modifiedRoles.contains("mapping") && dMap != null) {
                String defaultMapName = "r2rml".equals(live.mappingFormat) ? "read.r2rml.ttl" : "read.obda";
                String rel = files.path("mapping").asText(joinRel(baseDir, defaultMapName));
                if (!files.has("mapping")) { files.put("mapping", rel); manifestChanged = true; }
                publishFileAtomic(root, rel, dMap);
            }
            if (modifiedRoles.contains("shapes") && dShp != null) {
                String rel = files.path("shapes").asText(joinRel(baseDir, "shapes.ttl"));
                if (!files.has("shapes")) { files.put("shapes", rel); manifestChanged = true; }
                publishFileAtomic(root, rel, dShp);
            }
            if (manifestChanged) {
                StudioSourceSupport.saveProjectOntologyStatus(root, config, live.configRevision);
            }
        } else if ("ZIP".equals(live.topology)) {
            // Branch B: update ONLY modified entries inside the .zip preserving jdbc.initScript verbatim
            // and WITHOUT injecting files.ontology/mapping/shapes into dyontop.json!
            Path zipPath = StudioSourceSupport.projectLocalFile(root, live.workspaceZipPath);
            ObjectNode archiveDraft = StudioSourceSupport.openWorkspaceArchive(zipPath);
            if (modifiedRoles.contains("ontology") && dOnt != null) {
                archiveDraft.withObjectProperty("documents").put("ontology", dOnt);
            }
            if (modifiedRoles.contains("mapping") && dMap != null) {
                archiveDraft.withObjectProperty("documents").put("mapping", dMap);
            }
            if (modifiedRoles.contains("shapes") && dShp != null) {
                if (dShp.isBlank()) {
                    archiveDraft.withObjectProperty("documents").remove("shapes");
                } else {
                    archiveDraft.withObjectProperty("documents").put("shapes", dShp);
                }
            }
            byte[] nextZip = StudioSourceSupport.buildWorkspaceArchivePreservingJdbc(archiveDraft);
            Path tmp = Files.createTempFile(zipPath.getParent(), ".dyontop-zip-", ".zip.tmp");
            try {
                Files.write(tmp, nextZip);
                Files.move(tmp, zipPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } else {
            // Branch C: fresh unbound project
            StudioSourceSupport.ensureProjectDirectory(root, "ontology");
            ObjectNode config = live.status.path("config").isObject()
                    ? (ObjectNode) live.status.path("config").deepCopy()
                    : mapper.createObjectNode().put("schemaVersion", 1);
            ObjectNode files = config.withObjectProperty("files");
            if (modifiedRoles.contains("ontology") && dOnt != null && !dOnt.isBlank()) {
                publishFileAtomic(root, "ontology/model.ttl", dOnt);
                files.put("ontology", "ontology/model.ttl");
            }
            if (modifiedRoles.contains("mapping") && dMap != null && !dMap.isBlank()) {
                publishFileAtomic(root, "ontology/read.obda", dMap);
                files.put("mapping", "ontology/read.obda");
            }
            if (modifiedRoles.contains("shapes") && dShp != null && !dShp.isBlank()) {
                publishFileAtomic(root, "ontology/shapes.ttl", dShp);
                files.put("shapes", "ontology/shapes.ttl");
            }
            StudioSourceSupport.saveProjectOntologyStatus(root, config, live.configRevision);
        }

        // Snapshot into StudioAgentHistory when active
        try {
            StudioSourceSupport.recordProjectHistoryIfActive(root, candidate, "modeler-published");
        } catch (Exception ignored) {
            // Optional history snapshot must not undo a completed atomic publish.
        }

        discard(root);
        ObjectNode out = mapper.createObjectNode()
                .put("ok", true)
                .put("topology", live.topology);
        ArrayNode mr = out.putArray("publishedRoles");
        for (String r : modifiedRoles) mr.add(r);
        out.set("validation", validation);
        return out;
    }

    public static ObjectNode discard(Path projectRoot) throws IOException {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Path modelerDir = StudioSourceSupport.projectLocalFile(root, MODELER_DIR);
        if (Files.isDirectory(modelerDir, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(modelerDir)) {
                for (Path entry : stream.collect(java.util.stream.Collectors.toList())) {
                    Files.deleteIfExists(entry);
                }
            }
            Files.deleteIfExists(modelerDir);
        }
        Path dyDir = modelerDir.getParent();
        if (dyDir != null && Files.isDirectory(dyDir, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(dyDir)) {
                if (stream.findAny().isEmpty()) {
                    Files.deleteIfExists(dyDir);
                }
            }
        }
        return StudioSourceSupport.json().createObjectNode().put("ok", true).put("discarded", true);
    }

    private static void publishFileAtomic(Path root, String relativePath, String content) throws IOException {
        Path target = StudioSourceSupport.projectLocalFile(root, relativePath);
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".dyontop-pub-", ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static ObjectNode modelerAllowedValues(ObjectMapper mapper) {
        ObjectNode av = mapper.createObjectNode();
        av.set("ops", StudioToolValidationException.toArrayNode(ALLOWED_OPS));
        av.set("nodeKinds", StudioToolValidationException.toArrayNode(ALLOWED_NODE_KINDS));
        return av;
    }

    private static void validateModelerOp(JsonNode rawOp, String opType, String opPath, ArrayNode errs) {
        switch (opType) {
            case "UPSERT_CLASS":
                if (rawOp.path("iri").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".iri", "",
                            opType + " requires non-blank 'iri'.", null));
                }
                if (rawOp.has("nodeKind")) {
                    String nk = rawOp.path("nodeKind").asText("").trim();
                    if (!ALLOWED_NODE_KINDS.contains(nk)) {
                        errs.add(StudioToolValidationException.errorItem(opPath + ".nodeKind", nk,
                                "Unsupported nodeKind '" + nk + "'.", ALLOWED_NODE_KINDS));
                    }
                }
                break;
            case "REMOVE_CLASS":
            case "UPSERT_OBJECT_PROPERTY":
            case "REMOVE_OBJECT_PROPERTY":
            case "UPSERT_DATA_PROPERTY":
            case "REMOVE_DATA_PROPERTY":
            case "RESTORE_CLASS":
                if (rawOp.path("iri").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".iri", "",
                            opType + " requires non-blank 'iri'.", null));
                }
                break;
            case "RESTORE_EDGE":
                if (rawOp.path("propertyIri").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".propertyIri", "",
                            "RESTORE_EDGE requires non-blank 'propertyIri'.", null));
                }
                break;
            case "UPSERT_SHAPE":
                if (rawOp.path("targetClassIri").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".targetClassIri", "",
                            "UPSERT_SHAPE requires non-blank 'targetClassIri'.", null));
                }
                break;
            case "REMOVE_SHAPE":
                if (rawOp.path("targetClassIri").asText("").isBlank() && rawOp.path("shapeIri").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath, "",
                            "REMOVE_SHAPE requires 'targetClassIri' or 'shapeIri'.", null));
                }
                break;
            case "UPSERT_MAPPING":
                if (rawOp.path("mappingId").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".mappingId", "",
                            "UPSERT_MAPPING requires non-blank 'mappingId'.", null));
                }
                if (rawOp.path("subjectTemplate").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".subjectTemplate", "",
                            "UPSERT_MAPPING requires non-blank 'subjectTemplate'.", null));
                }
                if (rawOp.path("classIri").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".classIri", "",
                            "UPSERT_MAPPING requires non-blank 'classIri'.", null));
                }
                if (rawOp.path("sourceSql").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".sourceSql", "",
                            "UPSERT_MAPPING requires non-blank 'sourceSql'.", null));
                }
                break;
            case "REMOVE_MAPPING":
                if (rawOp.path("mappingId").asText("").isBlank()) {
                    errs.add(StudioToolValidationException.errorItem(opPath + ".mappingId", "",
                            "REMOVE_MAPPING requires non-blank 'mappingId'.", null));
                }
                break;
            default:
                break;
        }
    }

    private static OntologyTurtleCodec.ModelEditOp parseModelEditOp(JsonNode n, String opType) {
        OntologyTurtleCodec.ModelEditOp op = new OntologyTurtleCodec.ModelEditOp();
        op.kind = OntologyTurtleCodec.ModelEditOp.Kind.valueOf(opType);
        op.iri = n.path("iri").asText("");
        op.nodeKind = n.path("nodeKind").asText("ENTITY_CLASS");
        op.label = n.has("label") ? n.path("label").asText("") : null;
        op.description = n.has("description") ? n.path("description").asText("") : null;
        if (n.path("superClassIris").isArray()) {
            for (JsonNode s : n.path("superClassIris")) {
                if (s.isTextual()) op.superClassIris.add(s.asText());
            }
        } else {
            op.superClassIris = null;
        }
        if (n.path("attributes").isArray()) {
            for (JsonNode a : n.path("attributes")) {
                OntologyTurtleCodec.AttributeSpec spec = new OntologyTurtleCodec.AttributeSpec();
                spec.propertyIri = a.path("propertyIri").asText("");
                spec.label = a.has("label") ? a.path("label").asText("") : null;
                spec.description = a.has("description") ? a.path("description").asText("") : null;
                spec.datatypeIri = a.path("datatypeIri").asText("http://www.w3.org/2001/XMLSchema#string");
                spec.minCount = a.has("minCount") && a.path("minCount").isIntegralNumber() ? a.path("minCount").asInt() : null;
                spec.maxCount = a.has("maxCount") && a.path("maxCount").isIntegralNumber() ? a.path("maxCount").asInt() : null;
                spec.minInclusive = a.has("minInclusive") && a.path("minInclusive").isNumber() ? a.path("minInclusive").asDouble() : null;
                spec.maxInclusive = a.has("maxInclusive") && a.path("maxInclusive").isNumber() ? a.path("maxInclusive").asDouble() : null;
                spec.minLength = a.has("minLength") && a.path("minLength").isIntegralNumber() ? a.path("minLength").asInt() : null;
                spec.maxLength = a.has("maxLength") && a.path("maxLength").isIntegralNumber() ? a.path("maxLength").asInt() : null;
                if (a.path("inValues").isArray()) {
                    for (JsonNode iv : a.path("inValues")) {
                        if (iv.isTextual() && !iv.asText().isBlank()) spec.inValues.add(iv.asText().strip());
                    }
                }
                spec.message = a.path("message").asText("");
                spec.pattern = a.path("pattern").asText("");
                op.attributes.add(spec);
            }
        }
        if (n.path("participantRoles").isArray()) {
            for (JsonNode r : n.path("participantRoles")) {
                OntologyTurtleCodec.RoleSpec spec = new OntologyTurtleCodec.RoleSpec();
                spec.propertyIri = r.path("propertyIri").asText("");
                spec.label = r.has("label") ? r.path("label").asText("") : null;
                spec.description = r.has("description") ? r.path("description").asText("") : null;
                spec.targetClassIri = r.path("targetClassIri").asText("");
                spec.minCount = r.has("minCount") && r.path("minCount").isIntegralNumber() ? r.path("minCount").asInt() : null;
                spec.maxCount = r.has("maxCount") && r.path("maxCount").isIntegralNumber() ? r.path("maxCount").asInt() : null;
                op.participantRoles.add(spec);
            }
        }
        op.domainIri = n.path("domainIri").asText("");
        op.rangeIri = n.path("rangeIri").asText("");
        op.reifiedRole = n.path("reifiedRole").asBoolean(false);
        op.minCount = n.has("minCount") && n.path("minCount").isIntegralNumber() ? n.path("minCount").asInt() : null;
        op.maxCount = n.has("maxCount") && n.path("maxCount").isIntegralNumber() ? n.path("maxCount").asInt() : null;
        return op;
    }

    private static OntologyTurtleCodec.ShapeEditOp buildShapeOpForClass(OntologyTurtleCodec.ModelEditOp classOp) {
        OntologyTurtleCodec.ShapeEditOp sop = new OntologyTurtleCodec.ShapeEditOp();
        sop.kind = OntologyTurtleCodec.ShapeEditOp.Kind.UPSERT_SHAPE;
        sop.targetClassIri = classOp.iri;
        for (OntologyTurtleCodec.AttributeSpec attr : classOp.attributes) {
            if (attr.minCount == null && attr.maxCount == null
                    && attr.minInclusive == null && attr.maxInclusive == null
                    && attr.minLength == null && attr.maxLength == null
                    && (attr.inValues == null || attr.inValues.isEmpty())
                    && (attr.message == null || attr.message.isBlank())
                    && (attr.pattern == null || attr.pattern.isBlank())) {
                continue;
            }
            OntologyTurtleCodec.ShapePropertySpec sp = new OntologyTurtleCodec.ShapePropertySpec();
            sp.pathIri = attr.propertyIri;
            sp.datatypeIri = attr.datatypeIri;
            sp.minCount = attr.minCount;
            sp.maxCount = attr.maxCount;
            sp.minInclusive = attr.minInclusive;
            sp.maxInclusive = attr.maxInclusive;
            sp.minLength = attr.minLength;
            sp.maxLength = attr.maxLength;
            if (attr.inValues != null) sp.inValues.addAll(attr.inValues);
            sp.message = attr.message;
            sp.pattern = attr.pattern;
            sop.properties.add(sp);
        }
        for (OntologyTurtleCodec.RoleSpec role : classOp.participantRoles) {
            if (role.minCount == null && role.maxCount == null) continue;
            OntologyTurtleCodec.ShapePropertySpec sp = new OntologyTurtleCodec.ShapePropertySpec();
            sp.pathIri = role.propertyIri;
            sp.classIri = role.targetClassIri;
            sp.minCount = role.minCount;
            sp.maxCount = role.maxCount;
            sop.properties.add(sp);
        }
        return sop.properties.isEmpty() ? null : sop;
    }

    private static OntologyTurtleCodec.ShapeEditOp parseShapeOp(JsonNode n, String opType) {
        OntologyTurtleCodec.ShapeEditOp op = new OntologyTurtleCodec.ShapeEditOp();
        op.kind = OntologyTurtleCodec.ShapeEditOp.Kind.valueOf(opType);
        op.targetClassIri = n.path("targetClassIri").asText("");
        op.shapeIri = n.path("shapeIri").asText("");
        for (JsonNode p : n.path("properties")) {
            OntologyTurtleCodec.ShapePropertySpec sp = new OntologyTurtleCodec.ShapePropertySpec();
            sp.pathIri = p.path("pathIri").asText("");
            sp.datatypeIri = p.path("datatypeIri").asText("");
            sp.classIri = p.path("classIri").asText("");
            sp.minCount = p.has("minCount") && p.path("minCount").isIntegralNumber() ? p.path("minCount").asInt() : null;
            sp.maxCount = p.has("maxCount") && p.path("maxCount").isIntegralNumber() ? p.path("maxCount").asInt() : null;
            sp.minInclusive = p.has("minInclusive") && p.path("minInclusive").isNumber() ? p.path("minInclusive").asDouble() : null;
            sp.maxInclusive = p.has("maxInclusive") && p.path("maxInclusive").isNumber() ? p.path("maxInclusive").asDouble() : null;
            sp.minLength = p.has("minLength") && p.path("minLength").isIntegralNumber() ? p.path("minLength").asInt() : null;
            sp.maxLength = p.has("maxLength") && p.path("maxLength").isIntegralNumber() ? p.path("maxLength").asInt() : null;
            if (p.path("inValues").isArray()) {
                for (JsonNode iv : p.path("inValues")) {
                    if (iv.isTextual() && !iv.asText().isBlank()) sp.inValues.add(iv.asText().strip());
                }
            }
            sp.message = p.path("message").asText("");
            sp.pattern = p.path("pattern").asText("");
            op.properties.add(sp);
        }
        return op;
    }

    private static ObdaDocumentCodec.TriplesMapPatch parseMappingPatch(JsonNode n, String opType) {
        ObdaDocumentCodec.TriplesMapPatch patch = new ObdaDocumentCodec.TriplesMapPatch();
        patch.kind = "REMOVE_MAPPING".equals(opType)
                ? ObdaDocumentCodec.TriplesMapPatch.Kind.REMOVE
                : ObdaDocumentCodec.TriplesMapPatch.Kind.UPSERT;
        patch.mappingId = n.path("mappingId").asText("");
        patch.subjectTemplate = n.path("subjectTemplate").asText("");
        patch.classIri = n.path("classIri").asText("");
        patch.sourceSql = n.path("sourceSql").asText("");
        for (JsonNode b : n.path("propertyBindings")) {
            patch.propertyBindings.add(new ObdaDocumentCodec.PropertyBinding(
                    b.path("propertyIri").asText(""),
                    b.path("column").asText(""),
                    b.path("datatypeIri").asText(""),
                    b.path("objectProperty").asBoolean(false),
                    b.path("targetIriTemplate").asText("")));
        }
        return patch;
    }

    private static JsonNode readSessionIfExists(Path root) throws IOException {
        Path p = StudioSourceSupport.projectLocalFile(root, SESSION_FILE);
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null;
        return StudioSourceSupport.json().readTree(StudioSourceSupport.readProjectBytes(p, 256 * 1024));
    }

    private static String readDraftFileIfExists(Path root, String rel) throws IOException {
        Path p = StudioSourceSupport.projectLocalFile(root, rel);
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null;
        return new String(StudioSourceSupport.readProjectBytes(p, MAX_DRAFT_BYTES), StandardCharsets.UTF_8);
    }

    private static String mappingDraftPath(String format) {
        return "r2rml".equals(format) ? DRAFT_MAPPING_R2RML : DRAFT_MAPPING_OBDA;
    }

    private static String parentDir(String rel) {
        int slash = rel.lastIndexOf('/');
        return slash > 0 ? rel.substring(0, slash) : "";
    }

    private static String joinRel(String dir, String name) {
        return dir == null || dir.isBlank() ? name : dir + "/" + name;
    }

    private static String coalesce(String a, String b) {
        return a != null ? a : b;
    }

    private static String sha256Text(String text) throws Exception {
        return sha256Base64((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Base64(byte[] bytes) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}

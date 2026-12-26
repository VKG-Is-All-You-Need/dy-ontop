package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/**
 * Deterministic, cross-provider-safe JSON Schema builder for all 37 static MCP workspace tools
 * and 5 session tools. Uses only universal keywords (type, description, properties, required,
 * enum, items, minimum, maximum, additionalProperties:false on closed objects) and omits
 * additionalProperties on open dynamic maps. Zero dynamic project data enters any schema.
 */
final class StudioMcpSchemas {
    private static final List<String> EDIT_MODEL_KINDS = List.of("OBJECT", "LINK", "FIELD");
    private static final List<String> IMPORT_ROLES = List.of(
            "archive", "ontology", "mapping", "jdbc", "database", "business",
            "definitions", "writes", "workflows", "server", "query");
    private static final List<String> PIPELINE_BUFFERS = List.of(
            "errorReview", "primary", "filtered", "originalShadow",
            "error", "review", "filter", "original");
    private static final List<String> PIPELINE_NODE_KINDS = List.of(
            "source", "rule-transform", "llm-extract", "human-review", "ontology-output");
    private static final List<String> PIPELINE_TRACKS = List.of("sql-relation", "rdf-facts");
    private static final List<String> ONTOLOGY_VIEWS = List.of("summary", "tbox", "mappings", "shapes", "draft_diff");
    private static final List<String> ONTOLOGY_OPS = List.of(
            "UPSERT_CLASS", "REMOVE_CLASS",
            "UPSERT_OBJECT_PROPERTY", "REMOVE_OBJECT_PROPERTY",
            "UPSERT_DATA_PROPERTY", "REMOVE_DATA_PROPERTY",
            "UPSERT_SHAPE", "REMOVE_SHAPE",
            "UPSERT_MAPPING", "REMOVE_MAPPING",
            "RESTORE_CLASS", "RESTORE_EDGE");
    private static final List<String> ONTOLOGY_NODE_KINDS = List.of(
            "ENTITY_CLASS", "REIFIED_RELATION_CLASS", "REIFIED_RELATION");
    private static final List<String> FUNCTION_ACTION_VIEWS = List.of(
            "summary", "functions", "actions", "test_suites", "draft_diff");
    private static final List<String> FUNCTION_ACTION_OPS = List.of(
            "UPSERT_FUNCTION", "REMOVE_FUNCTION", "SET_CONCURRENCY_MODE",
            "UPSERT_VISUAL_ACTION", "REMOVE_ACTION");
    private static final List<String> FUNCTION_KINDS = List.of("DERIVED_PROPERTY", "PRECONDITION_GUARD");
    private static final List<String> FUNCTION_INPUT_SOURCE_KINDS = List.of("PROPERTY_IRI", "ACTION_PARAM");
    private static final List<String> FUNCTION_RETURN_DATATYPES = List.of(
            "http://www.w3.org/2001/XMLSchema#decimal",
            "http://www.w3.org/2001/XMLSchema#integer",
            "http://www.w3.org/2001/XMLSchema#string",
            "http://www.w3.org/2001/XMLSchema#boolean",
            "http://www.w3.org/2001/XMLSchema#dateTime",
            "http://www.w3.org/2001/XMLSchema#date");
    private static final List<String> PUSHDOWN_MODES = List.of("AUTO", "MEMORY_ONLY");
    private static final List<String> CONCURRENCY_MODES = List.of(
            "KEY_AND_ROW_VERSION", "KEY_AND_MODIFIED_ORIGINALS", "KEY_ONLY");
    private static final List<String> EXPECTED_OUTCOMES = List.of(
            "HAPPY_PATH", "FUNCTION_GUARD_REJECT", "SPARQL_GUARD_REJECT",
            "NULL_ORIGINAL_MATCH", "CONCURRENT_MODIFICATION_CONFLICT", "SHACL_VIOLATION");

    private StudioMcpSchemas() {}

    static ObjectNode forWorkspaceTool(StudioWorkspaceTools.Tool tool) {
        ObjectNode schema = closedObject();
        ObjectNode props = (ObjectNode) schema.get("properties");
        ArrayNode req = (ArrayNode) schema.get("required");

        switch (tool) {
            case IMPORT_PREVIEW:
                props.set("sources", importSourcesSchema());
                break;
            case IMPORT:
                props.set("sources", importSourcesSchema());
                addString(props, "save-as",
                        "New .zip filename (no directory separators or leading dot) to write inside the selected import directory.");
                req.add("save-as");
                break;
            case DOCUMENT_REVIEW:
            case DRIVERS:
            case INFO:
            case SCHEMA:
            case VALIDATE:
            case SOURCES_LIST:
            case PIPELINE_LIST:
            case ACTION_TYPES:
            case CATALOG:
                break;
            case GRAPH:
                addString(props, "class", "Optional ontology class IRI to center the graph view.");
                addString(props, "search", "Optional text filter matching object labels or IRIs.");
                break;
            case OBJECTS:
                addString(props, "class", "Optional ontology class IRI; defaults to the workspace primary class.");
                addInteger(props, "page", "Zero-based page index (default 0).", 0, 10000);
                addInteger(props, "limit", "Maximum objects per page (default 25).", 1, 99);
                break;
            case OBJECT:
            case NEIGHBORS:
                addString(props, "class", "Optional ontology class IRI; defaults to the workspace primary class.");
                addString(props, "iri", "Exact instance IRI to inspect.");
                req.add("iri");
                break;
            case QUERY:
            case PLAN:
                addString(props, "query",
                        "Read-only SPARQL query (max 128 KiB). SERVICE federation clauses are disallowed.");
                req.add("query");
                break;
            case TABLES:
                addInteger(props, "limit", "Maximum tables to return (default 50).", 1, 100);
                addInteger(props, "offset", "Zero-based table list offset (default 0).", 0, 100000);
                break;
            case TABLE:
                addString(props, "table", "Table display name returned by workspace_tables.");
                req.add("table");
                break;
            case BUILD_VKG:
                addString(props, "tables", "Comma-separated table display names returned by workspace_tables.");
                addString(props, "primary", "Optional primary table display name; defaults to the first listed table.");
                addString(props, "name", "Optional display name for the generated knowledge graph workspace.");
                props.set("proposal", buildVkgProposalSchema());
                addString(props, "save-as",
                        "New .zip filename (no directory separators or leading dot) to write inside the selected import directory.");
                req.add("tables").add("save-as");
                break;
            case EDIT_MODEL:
                addEnumString(props, "kind", "Ontology entity kind to create or update (case-insensitive).", EDIT_MODEL_KINDS);
                addString(props, "name", "Business display name (1 to 100 characters).");
                addString(props, "iri", "Optional existing entity IRI to rename or annotate instead of creating a new entity.");
                addString(props, "description", "Optional rdfs:comment description (up to 1000 characters).");
                addString(props, "from", "Existing domain class IRI (required when creating a new LINK or FIELD).");
                addString(props, "to", "Existing range class IRI for LINK, or xsd:* datatype IRI for FIELD.");
                addString(props, "save-as",
                        "New .zip filename (no directory separators or leading dot) to write inside the selected import directory.");
                req.add("kind").add("name").add("save-as");
                break;
            case DRAFT_ACTION:
                addString(props, "class", "Optional target ontology class IRI; defaults to the workspace primary class.");
                addString(props, "table", "Qualified relational table name (schema.table) from workspace_tables.");
                props.set("proposal", draftActionProposalSchema());
                addString(props, "save-as",
                        "New .zip filename (no directory separators or leading dot) to write inside the selected import directory.");
                req.add("table").add("proposal").add("save-as");
                break;
            case CONFIGURE:
                addString(props, "class", "Primary ontology class IRI for the workspace.");
                addString(props, "name", "Optional workspace display name.");
                addString(props, "title-property", "Optional datatype property IRI used for object labels.");
                addString(props, "ontology", "Published ontology API name (required when linking a published Action).");
                addString(props, "action", "Published Action API name (requires a live --endpoint Action service).");
                addString(props, "save-as",
                        "New .zip filename (no directory separators or leading dot) to write inside the selected import directory.");
                req.add("class").add("save-as");
                break;
            case SUGGEST:
                addString(props, "iri",
                        "Target object IRI. Requires a live --endpoint Action service; offline contracts use workspace_function_action_inspect.");
                req.add("iri");
                break;
            case PREFLIGHT:
                addString(props, "ontology", "Optional published ontology API name; defaults to the workspace setting.");
                addString(props, "action",
                        "Published Action API name. Requires a live --endpoint Action service; offline contracts use workspace_function_action_inspect.");
                addOpenMap(props, "parameters",
                        "Open key/value JSON object mapping Action input parameter names to typed JSON values (no nested secrets).");
                req.add("action").add("parameters");
                break;
            case HISTORY:
                addInteger(props, "limit", "Maximum execution history entries to return (default 25).", 1, 99);
                addInteger(props, "offset", "Zero-based history offset (default 0).", 0, 100000);
                break;
            case RECEIPT:
                addString(props, "id", "Execution ID returned by a committed Action. Requires a live --endpoint Action service.");
                req.add("id");
                break;
            case AGENT_PLAN:
                addString(props, "agent", "Published Agent API name. Requires a live --endpoint Action service.");
                addOpenMap(props, "parameters",
                        "Open key/value JSON object mapping Agent input parameter names to typed JSON values.");
                req.add("agent").add("parameters");
                break;
            case AUTOMATION_RUNS:
                addInteger(props, "limit", "Maximum automation run entries to return (default 25).", 1, 99);
                break;
            case SOURCE_CATALOG:
                addString(props, "source-id", "Source id returned by workspace_sources_list.");
                req.add("source-id");
                break;
            case SOURCE_SAMPLE:
                addString(props, "source-id", "Source id returned by workspace_sources_list.");
                addString(props, "table", "Optional relational table name when sampling a JDBC source.");
                addInteger(props, "limit", "Maximum sample rows, triples, or document sections (default 25).", 1, 50);
                req.add("source-id");
                break;
            case PIPELINE_INSPECT:
                addString(props, "pipeline-id", "Pipeline id returned by workspace_pipeline_list (for example starter-dual-track).");
                addString(props, "node-id", "Optional pipeline node id from spec.nodes[].id to focus buffer inspection.");
                addEnumString(props, "buffer",
                        "Semantic DataWindow buffer to inspect (default errorReview). Canonical values: errorReview, primary, filtered, originalShadow (aliases error, review, filter, original).",
                        PIPELINE_BUFFERS);
                addInteger(props, "limit", "Maximum buffer rows to return (default 25).", 1, 50);
                req.add("pipeline-id");
                break;
            case PIPELINE_PROPOSE:
                addString(props, "pipeline-id", "Pipeline id returned by workspace_pipeline_list.");
                props.set("proposal", pipelineProposalSchema());
                addString(props, "save-as",
                        "Plain draft filename ending with .pipeline.draft.json or a bare slug such as 'draft' (auto-appends .pipeline.draft.json) inside .dyontop/pipelines/.");
                req.add("pipeline-id").add("proposal").add("save-as");
                break;
            case ONTOLOGY_INSPECT:
                addEnumString(props, "view", "Ontology view to return (default summary).", ONTOLOGY_VIEWS);
                addString(props, "focus-iri", "Optional class or property IRI filter when view is tbox.");
                break;
            case ONTOLOGY_PROPOSE:
                props.set("proposal", ontologyProposalSchema());
                addString(props, "save-as",
                        "Plain draft label (no slashes or leading dot); stages changes under .dyontop/modeler/ without publishing.");
                req.add("proposal").add("save-as");
                break;
            case FUNCTION_ACTION_INSPECT:
                addEnumString(props, "view", "Function/Action view to return (default summary).", FUNCTION_ACTION_VIEWS);
                addString(props, "focus-id", "Optional function id (exact) or actionIri substring filter.");
                break;
            case FUNCTION_ACTION_PROPOSE:
                props.set("proposal", functionActionProposalSchema());
                addString(props, "save-as",
                        "Plain draft label (no slashes or leading dot); stages changes under .dyontop/actions/ without publishing.");
                req.add("proposal").add("save-as");
                break;
            default:
                break;
        }
        return schema;
    }

    static ObjectNode forSessionTool(StudioAgentMcp.SessionTool tool) {
        ObjectNode schema = closedObject();
        ObjectNode props = (ObjectNode) schema.get("properties");
        ArrayNode req = (ArrayNode) schema.get("required");
        switch (tool) {
            case UI_COMMANDS:
                break;
            case UI_INVOKE:
                addString(props, "id", "Command or control id returned by studio_commands.");
                addString(props, "catalog", "Exact catalog token returned by the latest studio_commands call.");
                req.add("id").add("catalog");
                break;
            case WIKI_LIST:
                break;
            case WIKI_READ:
                addString(props, "title", "Project Wiki note title returned by wiki_list.");
                req.add("title");
                break;
            case WIKI_SAVE:
                addString(props, "title", "Project Wiki note title.");
                addString(props, "markdown", "Full Markdown content for the note.");
                addString(props, "revision", "Literal 'new' for a new note, or the exact revision returned by wiki_read.");
                req.add("title").add("markdown").add("revision");
                break;
        }
        return schema;
    }

    private static ObjectNode importSourcesSchema() {
        ObjectNode obj = closedObjectWithDescription(
                "Optional map from import role to filename inside the selected import directory.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        for (String role : IMPORT_ROLES) {
            addString(p, role, "Filename assigned to the '" + role + "' import role.");
        }
        ObjectNode data = p.putObject("data")
                .put("type", "array")
                .put("description", "Array of unstructured document, structured table, or RDF data filenames to include.");
        data.putObject("items").put("type", "string").put("description", "Filename inside the selected import directory.");
        return obj;
    }

    private static ObjectNode buildVkgProposalSchema() {
        ObjectNode obj = closedObjectWithDescription(
                "Optional business naming proposal for generated object types and relationships.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        ArrayNode req = (ArrayNode) obj.get("required");
        addInteger(p, "schemaVersion", "Must be 1.", 1, 1);
        addString(p, "name", "Display title for the generated graph workspace (1 to 100 characters).");
        ObjectNode labels = p.putObject("labels")
                .put("type", "array")
                .put("description", "List of 1 to 64 business label overrides for generated ontology IRIs.");
        ObjectNode labelItem = closedObjectWithDescription("Single entity label override.");
        ObjectNode lp = (ObjectNode) labelItem.get("properties");
        ArrayNode lreq = (ArrayNode) labelItem.get("required");
        addString(lp, "iri", "Exact generated class or property IRI.");
        addString(lp, "name", "Human-readable business name (1 to 100 characters).");
        addString(lp, "description", "Concise description (up to 400 characters).");
        lreq.add("iri").add("name").add("description");
        labels.set("items", labelItem);
        req.add("schemaVersion").add("name").add("labels");
        return obj;
    }

    private static ObjectNode draftActionProposalSchema() {
        ObjectNode obj = closedObjectWithDescription(
                "Structured 14-field PostgreSQL state-transition Action draft (no SQL strings).");
        ObjectNode p = (ObjectNode) obj.get("properties");
        ArrayNode req = (ArrayNode) obj.get("required");
        addInteger(p, "schemaVersion", "Must be 1.", 1, 1);
        addString(p, "name", "ASCII Action API identifier matching [A-Za-z][A-Za-z_0-9]{0,63}.");
        addString(p, "label", "Display name (1 to 100 characters).");
        addString(p, "role", "Execution role matching [A-Za-z_][A-Za-z0-9_.:-]{0,63}.");
        addString(p, "tenantColumn", "Text primary-key column holding tenant identity.");
        addString(p, "tenantProperty", "Exact ontology datatype property IRI mapped to tenantColumn.");
        addString(p, "keyColumn", "Primary-key column holding object identity.");
        addString(p, "keyProperty", "Exact ontology datatype property IRI mapped to keyColumn.");
        addString(p, "versionColumn", "Integer optimistic-lock version column.");
        addString(p, "versionProperty", "Exact ontology datatype property IRI mapped to versionColumn.");
        addString(p, "statusColumn", "Text status column to transition.");
        addString(p, "statusProperty", "Exact ontology datatype property IRI mapped to statusColumn.");
        addString(p, "fromStatus", "Required current status value (distinct from toStatus, no backslashes).");
        addString(p, "toStatus", "Target status value (distinct from fromStatus, no backslashes).");
        for (String field : List.of("schemaVersion", "name", "label", "role", "tenantColumn", "tenantProperty",
                "keyColumn", "keyProperty", "versionColumn", "versionProperty", "statusColumn", "statusProperty",
                "fromStatus", "toStatus")) {
            req.add(field);
        }
        return obj;
    }

    private static ObjectNode pipelineProposalSchema() {
        ObjectNode obj = closedObjectWithDescription(
                "Pipeline proposal in EITHER full-DAG mode (nodes and edges) OR incremental patch mode (upsertNodes, removeNodeIds, upsertEdges, removeEdgeIds). Do not mix both modes. Never embed plaintext credentials.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addInteger(p, "schemaVersion", "Optional schema version; must be 1 when provided.", 1, 1);
        addString(p, "id", "Optional pipeline id matching [a-z0-9][a-z0-9_-]{0,62}; defaults to pipeline-id.");
        addString(p, "name", "Optional pipeline display name (up to 160 characters).");
        addString(p, "description", "Optional pipeline description.");
        p.putObject("nodes")
                .put("type", "array")
                .put("description", "Full-DAG replacement list of pipeline nodes (max 64). Use with edges.")
                .set("items", pipelineNodeSchema(false));
        p.putObject("edges")
                .put("type", "array")
                .put("description", "Full-DAG replacement list of directed acyclic edges (max 128). Use with nodes.")
                .set("items", pipelineEdgeSchema());
        p.putObject("upsertNodes")
                .put("type", "array")
                .put("description", "Incremental patch: nodes to add or merge by id onto the baseline pipeline. Existing nodes inherit omitted kind, track, label, and unmodified config keys.")
                .set("items", pipelineNodeSchema(true));
        p.putObject("removeNodeIds")
                .put("type", "array")
                .put("description", "Incremental patch: node ids to delete along with their incident edges.")
                .putObject("items").put("type", "string").put("description", "Existing pipeline node id.");
        p.putObject("upsertEdges")
                .put("type", "array")
                .put("description", "Incremental patch: edges to add or replace by id or (source,target).")
                .set("items", pipelineEdgeSchema());
        p.putObject("removeEdgeIds")
                .put("type", "array")
                .put("description", "Incremental patch: edge ids to delete.")
                .putObject("items").put("type", "string").put("description", "Existing pipeline edge id.");
        addOpenMap(p, "layout",
                "Optional open map from node id to {x, y} canvas coordinates (excluded from semantic digest).");
        return obj;
    }

    private static ObjectNode pipelineNodeSchema(boolean patchMode) {
        ObjectNode node = closedObjectWithDescription(patchMode
                ? "Node to add or partially merge onto the baseline pipeline by id."
                : "Complete pipeline DAG node.");
        ObjectNode p = (ObjectNode) node.get("properties");
        ArrayNode req = (ArrayNode) node.get("required");
        addString(p, "id", "Node identifier matching [A-Za-z0-9][A-Za-z0-9._-]{0,63}.");
        addEnumString(p, "kind",
                "Node kind. Filtering/projection uses 'rule-transform' with config.operator='project-filter'.",
                PIPELINE_NODE_KINDS);
        addEnumString(p, "track",
                "Pipeline track. Optional; defaults to 'rdf-facts' for llm-extract/human-review and 'sql-relation' otherwise.",
                PIPELINE_TRACKS);
        addString(p, "label", "Node display label (1 to 160 characters).");
        addOpenMap(p, "config",
                "Open node configuration map. For rule-transform: operator enum is [project-filter, join, flatten, union, sql], filterExpression (SQL predicate), addedColumns ([{name,expression}]), hiddenColumns, keyColumns, nonNullColumns, query (SQLLens only), flattenedColumn/newColumn (FlattenLens), alignedColumns/makeDistinct/provenanceColumn (UnionLens), columnPrefixes (JoinLens). For source: sourceId, optional table and keyColumns. For ontology-output: track ('vkg-lenses' or 'prov-facts'), targetClassIri, iriTemplate, propertyMappings, shaclRules, shaclShapesFile. For llm-extract: mode ('grounded-local'). For human-review: requireVerbatimQuote, autoPropertyShapes.");
        req.add("id");
        if (!patchMode) {
            req.add("kind").add("label");
        }
        return node;
    }

    private static ObjectNode pipelineEdgeSchema() {
        ObjectNode edge = closedObjectWithDescription(
                "Directed acyclic edge connecting two distinct pipeline nodes. Use source/target (or unambiguous aliases from/to).");
        ObjectNode p = (ObjectNode) edge.get("properties");
        addString(p, "id", "Optional edge id; defaults to '<source>-><target>'.");
        addString(p, "source", "Upstream node id.");
        addString(p, "target", "Downstream node id (must differ from source).");
        addString(p, "from", "Optional alias for source when source is omitted.");
        addString(p, "to", "Optional alias for target when target is omitted.");
        addEnumString(p, "track",
                "Edge track. Optional; inherits source node's track when omitted.",
                PIPELINE_TRACKS);
        return edge;
    }

    private static ObjectNode ontologyProposalSchema() {
        ObjectNode obj = closedObjectWithDescription(
                "Conceptual ontology, OBDA mapping, and SHACL staging proposal (staged in .dyontop/modeler/, never auto-published).");
        ObjectNode p = (ObjectNode) obj.get("properties");
        ArrayNode req = (ArrayNode) obj.get("required");
        ObjectNode ops = p.putObject("ops")
                .put("type", "array")
                .put("description", "Non-empty ordered list of ontology/SHACL/OBDA edit operations.");
        ops.set("items", ontologyOpSchema());
        addOpenMap(p, "layout",
                "Optional open map from node IRI/id to {x, y} TBox diagram coordinates.");
        req.add("ops");
        return obj;
    }

    private static ObjectNode ontologyOpSchema() {
        ObjectNode op = closedObjectWithDescription(
                "Single modeler edit operation. Required fields depend on op (unknown op values and blank mappingIds are rejected).");
        ObjectNode p = (ObjectNode) op.get("properties");
        ArrayNode req = (ArrayNode) op.get("required");
        addEnumString(p, "op", "Operation type to apply.", ONTOLOGY_OPS);
        addString(p, "iri", "Target class or property IRI (required for *_CLASS, *_PROPERTY, RESTORE_CLASS).");
        addEnumString(p, "nodeKind", "Optional class kind for UPSERT_CLASS (default ENTITY_CLASS).", ONTOLOGY_NODE_KINDS);
        addString(p, "label", "Optional rdfs:label text.");
        addString(p, "description", "Optional rdfs:comment text.");
        p.putObject("superClassIris").put("type", "array")
                .put("description", "Optional superclass IRIs for UPSERT_CLASS.")
                .putObject("items").put("type", "string").put("description", "Absolute superclass IRI.");
        p.putObject("attributes").put("type", "array")
                .put("description", "Optional owned datatype attributes for UPSERT_CLASS (dual-syncs OWL2 + SHACL).")
                .set("items", attributeSpecSchema());
        p.putObject("participantRoles").put("type", "array")
                .put("description", "Optional N-ary participant roles for REIFIED_RELATION_CLASS.")
                .set("items", roleSpecSchema());
        addString(p, "domainIri", "Optional domain class IRI for UPSERT_OBJECT_PROPERTY or UPSERT_DATA_PROPERTY.");
        addString(p, "rangeIri", "Optional range class or XSD datatype IRI for property upsert.");
        addBoolean(p, "reifiedRole", "Optional flag marking an object property as a reified relation role.");
        addInteger(p, "minCount", "Optional minimum cardinality constraint.", 0, 10000);
        addInteger(p, "maxCount", "Optional maximum cardinality constraint.", 0, 10000);
        addString(p, "propertyIri", "Property IRI for RESTORE_EDGE.");
        addString(p, "targetClassIri", "Target class IRI for UPSERT_SHAPE or REMOVE_SHAPE.");
        addString(p, "shapeIri", "Optional explicit SHACL NodeShape IRI.");
        p.putObject("properties").put("type", "array")
                .put("description", "SHACL property shapes for UPSERT_SHAPE.")
                .set("items", shapePropertySpecSchema());
        addString(p, "mappingId", "Required OBDA mappingId for UPSERT_MAPPING or REMOVE_MAPPING.");
        addString(p, "subjectTemplate", "Subject IRI template (e.g. https://example.org/eq/{id}) for UPSERT_MAPPING.");
        addString(p, "classIri", "Target rdf:type class IRI for UPSERT_MAPPING.");
        addString(p, "sourceSql", "SQL SELECT source query for UPSERT_MAPPING (OBDA only; R2RML uses raw editor).");
        p.putObject("propertyBindings").put("type", "array")
                .put("description", "Property column bindings for UPSERT_MAPPING.")
                .set("items", propertyBindingSchema());
        req.add("op");
        return op;
    }

    private static ObjectNode attributeSpecSchema() {
        ObjectNode obj = closedObjectWithDescription("Owned datatype property spec for UPSERT_CLASS.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addString(p, "propertyIri", "Absolute datatype property IRI.");
        addString(p, "label", "Optional rdfs:label.");
        addString(p, "description", "Optional rdfs:comment.");
        addString(p, "datatypeIri", "XSD datatype IRI (default xsd:string).");
        addInteger(p, "minCount", "Optional SHACL/OWL minCount.", 0, 10000);
        addInteger(p, "maxCount", "Optional SHACL/OWL maxCount.", 0, 10000);
        addNumber(p, "minInclusive", "Optional numeric lower bound.");
        addNumber(p, "maxInclusive", "Optional numeric upper bound.");
        addInteger(p, "minLength", "Optional SHACL sh:minLength.", 0, 10000);
        addInteger(p, "maxLength", "Optional SHACL sh:maxLength.", 0, 10000);
        p.putObject("inValues").put("type", "array")
                .put("description", "Optional SHACL sh:in allowed literal values.")
                .putObject("items").put("type", "string").put("description", "Allowed literal value.");
        addString(p, "message", "Optional SHACL sh:message validation message.");
        addString(p, "pattern", "Optional SHACL regex pattern.");
        ((ArrayNode) obj.get("required")).add("propertyIri");
        return obj;
    }

    private static ObjectNode roleSpecSchema() {
        ObjectNode obj = closedObjectWithDescription("Participant role spec for N-ary reified relations.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addString(p, "propertyIri", "Absolute object property IRI for the role.");
        addString(p, "label", "Optional rdfs:label.");
        addString(p, "description", "Optional rdfs:comment.");
        addString(p, "targetClassIri", "Absolute target participant class IRI.");
        addInteger(p, "minCount", "Optional minCount.", 0, 10000);
        addInteger(p, "maxCount", "Optional maxCount.", 0, 10000);
        ((ArrayNode) obj.get("required")).add("propertyIri").add("targetClassIri");
        return obj;
    }

    private static ObjectNode shapePropertySpecSchema() {
        ObjectNode obj = closedObjectWithDescription("SHACL sh:property constraint specification.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addString(p, "pathIri", "Absolute sh:path property IRI.");
        addString(p, "datatypeIri", "Optional sh:datatype IRI.");
        addString(p, "classIri", "Optional sh:class IRI.");
        addInteger(p, "minCount", "Optional sh:minCount.", 0, 10000);
        addInteger(p, "maxCount", "Optional sh:maxCount.", 0, 10000);
        addNumber(p, "minInclusive", "Optional sh:minInclusive bound.");
        addNumber(p, "maxInclusive", "Optional sh:maxInclusive bound.");
        addInteger(p, "minLength", "Optional sh:minLength bound.", 0, 10000);
        addInteger(p, "maxLength", "Optional sh:maxLength bound.", 0, 10000);
        p.putObject("inValues").put("type", "array")
                .put("description", "Optional sh:in allowed literal values.")
                .putObject("items").put("type", "string").put("description", "Allowed literal value.");
        addString(p, "message", "Optional sh:message validation message.");
        addString(p, "pattern", "Optional sh:pattern regex.");
        ((ArrayNode) obj.get("required")).add("pathIri");
        return obj;
    }

    private static ObjectNode propertyBindingSchema() {
        ObjectNode obj = closedObjectWithDescription("OBDA property binding for UPSERT_MAPPING.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addString(p, "propertyIri", "Absolute predicate IRI.");
        addString(p, "column", "SQL column name supplying the literal or template value.");
        addString(p, "datatypeIri", "Optional XSD datatype IRI for literal bindings.");
        addBoolean(p, "objectProperty", "True to emit an IRI object via targetIriTemplate; false for literal.");
        addString(p, "targetIriTemplate", "IRI template (e.g. https://example.org/site/{site_id}) when objectProperty is true.");
        ((ArrayNode) obj.get("required")).add("propertyIri").add("column");
        return obj;
    }

    private static ObjectNode functionActionProposalSchema() {
        ObjectNode obj = closedObjectWithDescription(
                "Offline Ontology Functions, Action contracts, and DuckDB rollback test-suite draft proposal (staged under .dyontop/actions/). Supply at least one key; unknown keys are rejected.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addString(p, "functionsText", "Optional full functions.json document text (schemaVersion: 1).");
        p.set("upsertFunction", ontologyFunctionSpecSchema("Single Ontology Function spec to insert or replace by id."));
        addString(p, "removeFunctionId", "Function id to remove from the staged functions.json draft.");
        addString(p, "actionsTtl", "Optional full actions.ttl Turtle definitions document text.");
        addString(p, "writesYaml", "Optional full writes.yaml write-mapping document text.");
        addString(p, "shapesText", "Optional full shapes.ttl SHACL postcondition document text.");
        addString(p, "ontologyText", "Optional full ontology Turtle document text.");
        addString(p, "mappingText", "Optional full OBDA/R2RML read-mapping document text.");
        p.set("testSuite", actionTestSuiteSchema());
        p.putObject("ops")
                .put("type", "array")
                .put("description", "Optional ordered edit operations applied to the staged draft.")
                .set("items", functionActionOpSchema());
        return obj;
    }

    private static ObjectNode functionActionOpSchema() {
        ObjectNode op = closedObjectWithDescription("Single function/action draft edit operation.");
        ObjectNode p = (ObjectNode) op.get("properties");
        ArrayNode req = (ArrayNode) op.get("required");
        addEnumString(p, "op", "Operation type.", FUNCTION_ACTION_OPS);
        addOpenMap(p, "spec",
                "Function spec (UPSERT_FUNCTION) or visual Action contract spec (UPSERT_VISUAL_ACTION).");
        addString(p, "id", "Function id required for REMOVE_FUNCTION.");
        addString(p, "actionIri", "Exact Action IRI to update or remove (SET_CONCURRENCY_MODE, REMOVE_ACTION).");
        addString(p, "actionVersion", "Optional Action version for REMOVE_ACTION.");
        addEnumString(p, "concurrencyMode", "Concurrency mode required for SET_CONCURRENCY_MODE.", CONCURRENCY_MODES);
        req.add("op");
        return op;
    }

    private static ObjectNode ontologyFunctionSpecSchema(String description) {
        ObjectNode fn = closedObjectWithDescription(description);
        ObjectNode p = (ObjectNode) fn.get("properties");
        ArrayNode req = (ArrayNode) fn.get("required");
        addString(p, "id", "Function id matching [a-z][a-z0-9_]{0,62}.");
        addEnumString(p, "kind", "Function kind.", FUNCTION_KINDS);
        addString(p, "targetClassIri", "Absolute ontology class IRI that this function attaches to.");
        addString(p, "outputPropertyIri", "Absolute datatype property IRI (required for DERIVED_PROPERTY).");
        addEnumString(p, "returnDatatype",
                "Return XSD datatype IRI (PRECONDITION_GUARD must return xsd:boolean).",
                FUNCTION_RETURN_DATATYPES);
        addOpenMap(p, "inputs",
                "Open map from variable name ([A-Za-z_][A-Za-z0-9_]{0,62}) to {sourceKind: 'PROPERTY_IRI'|'ACTION_PARAM', sourceRef, datatype?}.");
        addString(p, "expression", "Deterministic EvalEx sandbox expression referencing declared input variables.");
        addEnumString(p, "pushdownMode", "SQL/SPARQL pushdown mode (default AUTO).", PUSHDOWN_MODES);
        addString(p, "violationCode",
                "Required for PRECONDITION_GUARD; uppercase identifier matching [A-Z][A-Z0-9_]{1,63}.");
        addString(p, "messageTemplate",
                "Optional failure message template (up to 500 chars; allowed placeholders: input var names, {id}, {violationCode}).");
        addString(p, "label", "Optional display label (up to 160 chars).");
        addString(p, "description", "Optional description (up to 500 chars).");
        req.add("id").add("kind").add("targetClassIri").add("returnDatatype").add("expression");
        return fn;
    }

    private static ObjectNode actionTestSuiteSchema() {
        ObjectNode suite = closedObjectWithDescription("Declarative DuckDB rollback boundary test suite.");
        ObjectNode p = (ObjectNode) suite.get("properties");
        ArrayNode req = (ArrayNode) suite.get("required");
        addInteger(p, "schemaVersion", "Must be 1.", 1, 1);
        addString(p, "id", "Test suite identifier.");
        addString(p, "actionIri", "Target Action IRI under test.");
        addString(p, "actionVersion", "Action version string (default 1.0.0).");
        addString(p, "dataSource", "Logical data source name (default orders).");
        addString(p, "targetTable", "Optional structured table name (schema.table) used when fixtureSchemaSql is omitted.");
        p.putObject("fixtureColumns").put("type", "array")
                .put("description", "Optional structured fixture table columns used to compile DuckDB CREATE TABLE DDL.")
                .set("items", fixtureColumnSchema());
        p.putObject("fixtureSchemaSql").put("type", "array")
                .put("description", "DDL statements creating sandbox DuckDB schema and tables.")
                .putObject("items").put("type", "string").put("description", "Single SQL DDL statement.");
        p.putObject("cases").put("type", "array")
                .put("description", "Boundary test cases executed with rollback isolation.")
                .set("items", testCaseSchema());
        req.add("schemaVersion").add("id").add("actionIri").add("cases");
        return suite;
    }

    private static ObjectNode testCaseSchema() {
        ObjectNode tc = closedObjectWithDescription("Single Action sandbox boundary test case.");
        ObjectNode p = (ObjectNode) tc.get("properties");
        ArrayNode req = (ArrayNode) tc.get("required");
        addString(p, "id", "Unique test case id.");
        addString(p, "label", "Optional human-readable label.");
        addString(p, "targetIri", "Target instance IRI.");
        addString(p, "tenantId", "Optional tenant id (default north).");
        addString(p, "actorId", "Optional actor id (default sandbox-tester).");
        p.putObject("roles").put("type", "array")
                .put("description", "Caller role list.")
                .putObject("items").put("type", "string").put("description", "Role name.");
        addOpenMap(p, "inputs", "Open map from Action parameter name to lexical string value.");
        addOpenMap(p, "inputDatatypes", "Open map from Action parameter name to optional XSD datatype IRI.");
        p.putObject("seedSql").put("type", "array")
                .put("description", "INSERT statements seeding sandbox fixtures.")
                .putObject("items").put("type", "string").put("description", "Single SQL seed statement.");
        p.putObject("seedRows").put("type", "array")
                .put("description", "Optional structured seed rows (column -> value or null) used when seedSql is omitted.")
                .putObject("items").put("type", "object").put("description", "Column name to lexical value (or null) map.");
        addString(p, "concurrentMutationSql",
                "Optional SQL mutation executed between preflight and apply for CONCURRENT_MODIFICATION_CONFLICT tests.");
        addOpenMap(p, "concurrentRowPatch",
                "Optional structured column-to-value patch simulating a concurrent database edit before apply.");
        addEnumString(p, "expectedOutcome", "Expected sandbox execution outcome.", EXPECTED_OUTCOMES);
        addString(p, "expectedViolationCode", "Optional expected guard violation code.");
        p.putObject("expectedConflictColumns").put("type", "array")
                .put("description", "Expected conflicting column names for concurrent conflict cases.")
                .putObject("items").put("type", "string").put("description", "SQL column name.");
        req.add("id").add("targetIri").add("expectedOutcome");
        return tc;
    }

    private static ObjectNode fixtureColumnSchema() {
        ObjectNode obj = closedObjectWithDescription("Structured sandbox fixture column definition.");
        ObjectNode p = (ObjectNode) obj.get("properties");
        addString(p, "name", "Lowercase SQL column identifier.");
        addString(p, "sqlType", "Safe DuckDB column type (for example VARCHAR, INTEGER, DECIMAL(10, 2)).");
        addBoolean(p, "primaryKey", "True when the column is part of the fixture table primary key.");
        ((ArrayNode) obj.get("required")).add("name").add("sqlType");
        return obj;
    }

    private static ObjectNode closedObject() {
        ObjectNode schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        schema.putObject("properties");
        schema.putArray("required");
        return schema;
    }

    private static ObjectNode closedObjectWithDescription(String description) {
        ObjectNode schema = JSON.createObjectNode()
                .put("type", "object")
                .put("description", description)
                .put("additionalProperties", false);
        schema.putObject("properties");
        schema.putArray("required");
        return schema;
    }

    private static void addString(ObjectNode properties, String name, String description) {
        properties.putObject(name).put("type", "string").put("description", description);
    }

    private static void addBoolean(ObjectNode properties, String name, String description) {
        properties.putObject(name).put("type", "boolean").put("description", description);
    }

    private static void addNumber(ObjectNode properties, String name, String description) {
        properties.putObject(name).put("type", "number").put("description", description);
    }

    private static void addInteger(ObjectNode properties, String name, String description, int min, int max) {
        properties.putObject(name).put("type", "integer").put("description", description)
                .put("minimum", min).put("maximum", max);
    }

    private static void addEnumString(ObjectNode properties, String name, String description, List<String> values) {
        ObjectNode prop = properties.putObject(name).put("type", "string").put("description", description);
        ArrayNode arr = prop.putArray("enum");
        for (String v : values) {
            arr.add(v);
        }
    }

    private static void addOpenMap(ObjectNode properties, String name, String description) {
        // Deliberately omit additionalProperties for cross-provider dynamic key/value map compatibility.
        properties.putObject(name).put("type", "object").put("description", description);
    }
}

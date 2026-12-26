package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.algebra.Service;
import org.eclipse.rdf4j.query.algebra.helpers.AbstractQueryModelVisitor;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** The command surface shared by the local CLI, stdio tools and Studio's Agent panel. */
final class StudioWorkspaceTools implements AutoCloseable {
    private static final Set<String> FILE_ARGUMENTS = Set.of("file", "out", "inputs", "review", "spec", "labels", "jdbc-file");
    private static final Set<String> NUMERIC_ARGUMENTS = Set.of("page", "limit", "offset");
    private static final int MAX_INPUT = 128 * 1024;

    enum Tool {
        IMPORT_PREVIEW("Recognize workspace, database, CSV, JSON, PDF, Word, text and RDF files in the selected import directory", true, "sources"),
        IMPORT("Prepare a workspace from recognized files and select its draft", true, "sources", "out", "save-as"),
        DOCUMENT_REVIEW("Suggest object and relationship alignments from imported text evidence", true),
        DOCUMENT_ACCEPT("Export the selected document facts from the exact local review", false,
                "review-id", "include", "confirm", "out"),
        GRAPH_SOURCE("Preview a user-selected SPARQL or Neo4j snapshot, or export an unchanged reviewed snapshot", false,
                "graph-kind", "graph-url", "graph-database", "graph-user", "review-id", "include", "confirm", "out"),
        DRIVERS("List available JDBC drivers and their installation status", true),
        INSTALL_DRIVER("Install a catalog JDBC driver in Studio's driver store", false, "driver", "confirm"),
        INFO("Check the selected workspace and its available documents", true),
        SCHEMA("Inspect object types, fields and relationships", true),
        GRAPH("Explore the live graph", true, "class", "search"),
        OBJECTS("List live objects for a class", true, "class", "page", "limit"),
        OBJECT("Read an object's properties", true, "class", "iri"),
        NEIGHBORS("Follow an object's incoming and outgoing links", true, "class", "iri"),
        QUERY("Run a read-only SPARQL query", true, "query", "file"),
        PORTAL_FILES("Prepare files for the Ontop query portal", false, "out-dir"),
        PLAN("Reformulate SPARQL into a SQL plan", true, "query", "file"),
        VALIDATE("Validate the ontology, mappings and available Action drafts", true),
        TABLES("List tables at the selected JDBC source", true, "limit", "offset", "jdbc-file"),
        TABLE("Inspect table columns and primary keys", true, "table", "jdbc-file"),
        BUILD_VKG("Generate a workspace from JDBC keys and relationships", true, "tables", "primary", "name", "jdbc-file", "labels", "proposal", "out", "save-as"),
        EDIT_MODEL("Create or name an ontology entity in a new draft", true, "kind", "name", "iri", "description", "from", "to", "out", "save-as"),
        DRAFT_ACTION("Compile a versioned status transition draft", true, "class", "table", "spec", "proposal", "out", "save-as"),
        CONFIGURE("Set the primary object type and optionally link a published Action", true,
                "class", "name", "title-property", "ontology", "action", "out", "save-as"),
        ACTION_TYPES("List versioned Action types for the current identity", true),
        CATALOG("Read published Actions, Agents and automations", true),
        SUGGEST("Check eligible Actions for an object", true, "iri"),
        PREFLIGHT("Review a published Action and its current object version", true, "ontology", "action", "parameters", "inputs", "out"),
        APPLY("Submit a reviewed Action with its original idempotency key", false, "review", "confirm"),
        HISTORY("List authorized execution history", true, "limit", "offset"),
        RECEIPT("Read an execution receipt", true, "id"),
        AGENT_PLAN("Prepare a published Agent's reviewed plan", true, "agent", "parameters", "inputs"),
        AGENT_CONFIRM("Confirm a previously reviewed Agent plan", false, "agent", "id", "confirm"),
        AUTOMATION_RUNS("Read authorized automation history", true, "limit"),
        SOURCES_LIST("List registered and auto-discovered project data sources across all four categories", true),
        SOURCE_CATALOG("Inspect schema, column statistics, RDF vocabulary or document anchors for a project data source", true, "source-id"),
        SOURCE_SAMPLE("Preview bounded sample records, triples or anchored sections for a project data source", true, "source-id", "table", "limit"),
        PIPELINE_LIST("List declarative dual-track pipelines and staged drafts in this project", true),
        PIPELINE_INSPECT("Inspect bounded 4-buffer Semantic DataWindow rows and column quality for a pipeline node", true, "pipeline-id", "node-id", "buffer", "limit"),
        PIPELINE_PROPOSE("Stage a proposed pipeline draft, run 200-row validation diff, and return before/after error counts", true, "pipeline-id", "proposal", "save-as"),
        ONTOLOGY_INSPECT("Inspect conceptual TBox classes, N-ary relations, properties, SHACL shapes, mappings and staged draft diff", true, "view", "focus-iri"),
        ONTOLOGY_PROPOSE("Stage a proposed conceptual ontology, mapping and SHACL draft and return semantic validation results", true, "proposal", "save-as"),
        FUNCTION_ACTION_INSPECT("Inspect Ontology Functions, Action concurrency matrices, pushdown previews, draft diff and boundary test suites", true, "view", "focus-id"),
        FUNCTION_ACTION_PROPOSE("Stage a proposed Ontology Function, Action contract or test-suite draft and run offline validation and DuckDB rollback suite", true, "proposal", "save-as");

        final String description;
        final boolean mcp;
        final List<String> arguments;

        Tool(String description, boolean mcp, String... arguments) {
            this.description = description;
            this.mcp = mcp;
            this.arguments = List.of(arguments);
        }

        String command() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
        String mcpName() { return "workspace_" + name().toLowerCase(Locale.ROOT); }
        boolean writesDraft() { return arguments.contains("save-as"); }
        boolean needsImportScope() { return writesDraft() && this != PIPELINE_PROPOSE && this != ONTOLOGY_PROPOSE && this != FUNCTION_ACTION_PROPOSE || this == IMPORT_PREVIEW; }
        boolean canStartUnbound() {
            return this == IMPORT_PREVIEW || this == IMPORT || this == GRAPH_SOURCE || this == DRIVERS || this == INSTALL_DRIVER
                    || this == SOURCES_LIST || this == SOURCE_CATALOG || this == SOURCE_SAMPLE
                    || this == PIPELINE_LIST || this == PIPELINE_INSPECT || this == PIPELINE_PROPOSE
                    || this == ONTOLOGY_INSPECT || this == ONTOLOGY_PROPOSE
                    || this == FUNCTION_ACTION_INSPECT || this == FUNCTION_ACTION_PROPOSE;
        }
        boolean availableInMcp(boolean importScope) { return mcp && (!needsImportScope() || importScope); }
        boolean readOnlyInMcp() { return !writesDraft() && this != AGENT_PLAN; }

        static Tool command(String name) {
            for (var tool : values()) if (tool.command().equals(name)) return tool;
            throw new IllegalArgumentException("Unknown workspace command. Use dyontop workspace capabilities.");
        }

        ObjectNode schema() {
            return StudioMcpSchemas.forWorkspaceTool(this);
        }
    }

    private static final Set<Tool> REMOTE = EnumSet.of(Tool.ACTION_TYPES, Tool.CATALOG, Tool.SUGGEST, Tool.PREFLIGHT,
            Tool.APPLY, Tool.HISTORY, Tool.RECEIPT, Tool.AGENT_PLAN, Tool.AGENT_CONFIRM, Tool.AUTOMATION_RUNS);

    private ObjectNode workspace;
    private final StudioRuntime runtime;
    private final boolean ownsRuntime;
    private final Path importDirectory;
    private final Path projectDirectory;
    private final Path applicationDataDirectory;
    private final String databasePassword;
    private final StudioQuery query;
    private final StudioObjectReader objects;
    private final StudioOntologyData graph;
    private final StudioActions actions;
    private final StudioRun trace = new StudioRun(event -> {});

    StudioWorkspaceTools(ObjectNode workspace, String endpoint, String actionToken, Path bundle, Path importDirectory,
                         String databasePassword) {
        this(workspace, endpoint, actionToken, bundle, importDirectory, databasePassword, StudioMain.dataDirectory());
    }

    StudioWorkspaceTools(ObjectNode workspace, String endpoint, String actionToken, Path bundle, Path importDirectory,
                         String databasePassword, Path applicationData) {
        this(workspace, endpoint, actionToken, bundle, importDirectory, databasePassword, applicationData, importDirectory);
    }

    StudioWorkspaceTools(ObjectNode workspace, String endpoint, String actionToken, Path bundle, Path importDirectory,
                         String databasePassword, Path applicationData, Path projectDirectory) {
        this(workspace, endpoint, actionToken, new StudioRuntime(8090, workspace == null ? emptyWorkspace() : workspace,
                "", bundle, applicationData), true, importDirectory, databasePassword, applicationData, projectDirectory);
    }

    StudioWorkspaceTools(ObjectNode workspace, String endpoint, String actionToken, StudioRuntime runtime, Path importDirectory) {
        this(workspace, endpoint, actionToken, runtime, false, importDirectory, null, runtime.applicationData(), importDirectory);
    }

    private StudioWorkspaceTools(ObjectNode workspace, String endpoint, String actionToken, StudioRuntime runtime,
                                 boolean ownsRuntime, Path importDirectory, String databasePassword,
                                 Path applicationData, Path projectDirectory) {
        this.workspace = workspace;
        this.runtime = runtime;
        this.ownsRuntime = ownsRuntime;
        this.importDirectory = importDirectory;
        this.projectDirectory = projectDirectory;
        this.applicationDataDirectory = applicationData;
        this.databasePassword = databasePassword;
        query = runtime.openWorkspaceQuery();
        objects = new StudioObjectReader(runtime, query);
        graph = new StudioOntologyData(runtime, query, new StudioBusinessClient(runtime, query));
        actions = endpoint.isBlank() ? null : new StudioActions(endpoint, actionToken);
    }

    boolean hasImportScope() { return importDirectory != null; }
    ObjectNode activeDraft() { return workspace == null ? null : workspace.deepCopy(); }

    static boolean actionService(Tool tool) { return REMOTE.contains(tool); }

    static ObjectNode capabilities() {
        var result = JSON.createObjectNode().put("ok", true).put("schemaVersion", 1);
        var commands = result.putArray("commands");
        for (var tool : Tool.values()) {
            var command = commands.addObject().put("name", tool.command()).put("description", tool.description)
                    .put("mcp", tool.mcp).put("mcpImportScope", tool.needsImportScope()).put("actionService", actionService(tool));
            var arguments = command.putArray("arguments");
            tool.arguments.forEach(arguments::add);
        }
        return result;
    }

    ObjectNode run(Tool tool, ObjectNode input) throws Exception {
        if (actionService(tool)) return remote(tool, input);
        if (tool == Tool.IMPORT_PREVIEW) return importPlan(input).preview();
        if (tool == Tool.IMPORT) {
            var plan = importPlan(input);
            return export(input, withPassword(plan.draft(workspace), databasePassword)).set("import", plan.preview());
        }
        if (tool == Tool.GRAPH_SOURCE) {
            String kind = required(input, "graph-kind").toLowerCase(Locale.ROOT);
            if (!Set.of("sparql", "neo4j").contains(kind)) throw new IllegalArgumentException("Choose sparql or neo4j.");
            var source = StudioGraphSource.fetch(StudioGraphSource.Kind.valueOf(kind.toUpperCase(Locale.ROOT)),
                    required(input, "graph-url"), input.path("graph-database").asText("neo4j"),
                    input.path("graph-user").asText(), java.util.Objects.toString(System.getenv("DYONTOP_GRAPH_PASSWORD"), ""));
            var plan = StudioKnowledgeReview.graph(workspace == null ? emptyWorkspace() : workspace, source);
            return input.has("out") ? saveKnowledge(input, plan) : plan.preview();
        }
        if (tool == Tool.DRIVERS) return JSON.createObjectNode().put("ok", true).set("drivers", runtime.drivers());
        if (tool == Tool.INSTALL_DRIVER) {
            confirmed(input);
            return runtime.run(StudioRuntime.Operation.DRIVER, JSON.createObjectNode().put("id", required(input, "driver")), trace);
        }
        if (tool == Tool.SOURCES_LIST || tool == Tool.SOURCE_CATALOG || tool == Tool.SOURCE_SAMPLE) {
            Path root = projectDirectory != null ? projectDirectory : importDirectory;
            if (root == null) throw new IllegalArgumentException("Start with --project or --import-dir to inspect data sources.");
            var registry = it.unibz.inf.ontop.studio.source.DataSourceRegistry.createDefault(applicationDataDirectory);
            var req = input.deepCopy();
            req.put("operation", tool == Tool.SOURCES_LIST ? "list" : tool == Tool.SOURCE_CATALOG ? "catalog" : "sample");
            return registry.handleCommand(root, req);
        }
        if (tool == Tool.PIPELINE_LIST || tool == Tool.PIPELINE_INSPECT || tool == Tool.PIPELINE_PROPOSE) {
            Path root = projectDirectory != null ? projectDirectory : importDirectory;
            if (root == null) throw new IllegalArgumentException("Start with --project or --import-dir to inspect pipelines.");
            if (tool == Tool.PIPELINE_LIST) {
                return it.unibz.inf.ontop.studio.datawindow.PipelineCommandHandler.list(root, JSON);
            }
            if (tool == Tool.PIPELINE_INSPECT) {
                return it.unibz.inf.ontop.studio.datawindow.PipelineCommandHandler.inspect(
                        root, required(input, "pipeline-id"),
                        input.path("node-id").asText(""),
                        input.path("buffer").asText("errorReview"),
                        integer(input, "limit", 25, 1, 50),
                        applicationDataDirectory);
            }
            return it.unibz.inf.ontop.studio.datawindow.PipelineCommandHandler.propose(
                    root, required(input, "pipeline-id"),
                    input.path("proposal"),
                    required(input, "save-as"),
                    applicationDataDirectory);
        }
        if (tool == Tool.ONTOLOGY_INSPECT || tool == Tool.ONTOLOGY_PROPOSE) {
            Path root = projectDirectory != null ? projectDirectory : importDirectory;
            if (root == null) throw new IllegalArgumentException("Start with --project or --import-dir to inspect or propose ontology drafts.");
            if (tool == Tool.ONTOLOGY_INSPECT) {
                return it.unibz.inf.ontop.studio.modeler.ModelerCommandHandler.mcpInspect(
                        root, input.path("view").asText("summary"),
                        input.path("focus-iri").asText(""),
                        applicationDataDirectory);
            }
            return it.unibz.inf.ontop.studio.modeler.ModelerCommandHandler.mcpPropose(
                    root, input.path("proposal"),
                    required(input, "save-as"),
                    applicationDataDirectory);
        }
        if (tool == Tool.FUNCTION_ACTION_INSPECT || tool == Tool.FUNCTION_ACTION_PROPOSE) {
            Path root = projectDirectory != null ? projectDirectory : importDirectory;
            if (root == null) throw new IllegalArgumentException("Start with --project or --import-dir to inspect or propose functions/actions.");
            if (tool == Tool.FUNCTION_ACTION_INSPECT) {
                return it.unibz.inf.ontop.studio.function.FunctionActionCommandHandler.mcpInspect(
                        root, input.path("view").asText("summary"),
                        input.path("focus-id").asText(""),
                        applicationDataDirectory);
            }
            return it.unibz.inf.ontop.studio.function.FunctionActionCommandHandler.mcpPropose(
                    root, input.path("proposal"),
                    required(input, "save-as"),
                    applicationDataDirectory);
        }
        if (tool == Tool.BUILD_VKG) {
            var draft = buildDraft(input);
            return export(input, draft.workspace()).put("name", draft.name()).put("classIri", draft.classIri());
        }
        if (workspace == null) throw new IllegalArgumentException("Pass --workspace or attach the current project.");
        switch (tool) {
            case DOCUMENT_REVIEW: case DOCUMENT_ACCEPT:
                var review = StudioKnowledgeReview.documents(null, workspace, List.of(), objects, trace, null);
                return tool == Tool.DOCUMENT_ACCEPT ? saveKnowledge(input, review) : review.preview();
            case INFO:
                var result = JSON.createObjectNode().put("ok", true).put("format", workspace.path("format").asText("obda"));
                var business = workspace.path("business");
                for (String field : List.of("name", "classIri", "objectLabel", "ontology", "action", "readOnly")) {
                    if (business.has(field)) result.set(field, business.get(field).deepCopy());
                }
                var documents = result.putArray("documents");
                workspace.path("documents").fieldNames().forEachRemaining(name -> {
                    if (!workspace.path("documents").path(name).asText().isBlank()) documents.add(name);
                });
                return result;
            case TABLES:
                var tables = StudioTableImport.tables(runtime, jdbc(workspace)).path("tables");
                int offset = integer(input, "offset", 0, 0, 100000);
                int max = integer(input, "limit", 50, 1, 100);
                var tableList = JSON.createObjectNode().put("ok", true).put("hasNext", tables.size() > offset + max);
                var items = tableList.putArray("tables");
                for (int i = offset; i < Math.min(tables.size(), offset + max); i++) items.add(tables.path(i));
                if (tables.size() == 0) {
                    tableList.put("hint", "No relational tables in the active JDBC connection; call workspace_sources_list to inspect project files, documents, and RDF sources.");
                }
                return tableList;
            case TABLE:
                Properties connection = jdbc(workspace);
                return StudioTableImport.describeTable(runtime, connection, table(connection, required(input, "table")));
            case SCHEMA:
                return StudioModelDraft.describe(workspace);
            case OBJECTS:
                return objects.page(workspace, classIri(input), titleProperty(), integer(input, "page", 0, 0, 10000),
                        integer(input, "limit", 25, 1, 99), trace);
            case OBJECT:
                return objects.detail(workspace, classIri(input), titleProperty(), required(input, "iri"), trace);
            case NEIGHBORS:
                String type = classIri(input);
                String iri = required(input, "iri");
                objects.detail(workspace, type, titleProperty(), iri, trace);
                return graph.neighborhood(readProject(type), JSON.createObjectNode().put("type", type).put("iri", iri), trace);
            case GRAPH:
                var schema = graph.schema(workspace, trace);
                String primary = optional(input, "class", workspace.path("business").path("classIri").asText());
                if (primary.isBlank()) primary = schema.path("nodes").path(0).path("iri").asText();
                if (primary.isBlank()) return schema;
                return graph.graph(readProject(primary), schema.path("nodes"), input.path("class").asText(), input.path("search").asText(), trace);
            case QUERY: case PLAN:
                String sparql = query(input);
                var draft = workspace.deepCopy().put("mode", tool.command());
                draft.withObjectProperty("documents").put("query", sparql);
                return query.run(draft, trace, null);
            case PORTAL_FILES:
                return StudioPortalFiles.prepare(workspace, Path.of(required(input, "out-dir")));
            case VALIDATE:
                return query.run(workspace.deepCopy().put("mode", "validate"), trace, null);
            case EDIT_MODEL:
                return editModel(input);
            case DRAFT_ACTION:
                return draftAction(input);
            case CONFIGURE:
                return configure(input);
            default:
                throw new IllegalArgumentException("Unsupported workspace operation.");
        }
    }

    private ObjectNode saveKnowledge(ObjectNode input, StudioKnowledgeReview.Plan review) throws Exception {
        confirmed(input);
        if (!review.revision.equals(required(input, "review-id"))) {
            throw new IllegalArgumentException("The source or workspace changed. Review the current snapshot before exporting.");
        }
        String selection = input.path("include").asText("all");
        var ids = selection.equals("all") ? review.choices.stream().map(choice -> choice.id)
                .collect(java.util.stream.Collectors.toSet())
                : selection.equals("none") ? Set.<String>of() : Set.of(selection.split(","));
        return export(input, review.accept(ids)).put("reviewId", review.revision);
    }

    private StudioWorkspaceImport importPlan(ObjectNode input) throws IOException {
        if (importDirectory == null) throw new IllegalArgumentException("Start with --import-dir to select files for import.");
        return StudioWorkspaceImport.inspect(importDirectory, input.path("sources"));
    }

    private ObjectNode remote(Tool tool, ObjectNode input) throws Exception {
        if (actions == null) {
            String msg = "No live Action service endpoint (--endpoint) is connected to this session. "
                    + "For offline Ontology Functions, Action contracts, concurrency matrices, and DuckDB test suites, "
                    + "call workspace_function_action_inspect or workspace_function_action_propose. "
                    + "For workspace schema and offline validation, call workspace_ontology_inspect, workspace_info, or workspace_validate. "
                    + "To run live catalog, preflight, or history queries, start or connect the Action service in Studio (or relaunch MCP with --endpoint).";
            var payload = JSON.createObjectNode()
                    .put("ok", false)
                    .put("code", "ENDPOINT_REQUIRED")
                    .put("message", msg);
            payload.putArray("offlineAlternatives")
                    .add("workspace_function_action_inspect")
                    .add("workspace_function_action_propose")
                    .add("workspace_ontology_inspect")
                    .add("workspace_info")
                    .add("workspace_validate");
            throw new StudioToolValidationException(payload);
        }
        switch (tool) {
            case CATALOG: return actions.run(JSON.createObjectNode().put("catalog", true), trace);
            case SUGGEST: return actions.run(JSON.createObjectNode().put("suggestTarget", required(input, "iri")), trace);
            case ACTION_TYPES: case RECEIPT: return actions.inspect(tool.command(), input);
            case HISTORY: case AUTOMATION_RUNS:
                var range = JSON.createObjectNode().put("limit", integer(input, "limit", 25, 1, 99))
                        .put("offset", integer(input, "offset", 0, 0, 100000));
                return actions.inspect(tool.command(), range);
            case AGENT_PLAN:
                return actions.agentPlan(JSON.createObjectNode().put("agent", required(input, "agent"))
                        .set("parameters", parameters(input)), false);
            case AGENT_CONFIRM:
                confirmed(input);
                return actions.agentPlan(input, true);
            case PREFLIGHT:
                return review(input);
            case APPLY:
                return apply(input);
            default:
                throw new IllegalArgumentException("Unsupported Action service operation.");
        }
    }

    private ObjectNode review(ObjectNode input) throws Exception {
        String ontology = optional(input, "ontology", workspace == null ? "" : workspace.path("business").path("ontology").asText());
        if (ontology.isBlank()) throw new IllegalArgumentException("Pass the published ontology API name with --ontology.");
        var request = JSON.createObjectNode().put("ontology", ontology).put("action", required(input, "action"));
        request.set("parameters", parameters(input));
        var response = actions.run(request, trace);
        if (!response.path("ok").asBoolean()) return response;
        if (!response.path("actionRevision").asText().matches("[A-Za-z0-9_-]{43}")) {
            throw new IOException("The Action service did not supply a review revision.");
        }
        var review = request.deepCopy().put("schemaVersion", 1).put("endpoint", actions.origin())
                .put("key", UUID.randomUUID().toString()).put("actionRevision", response.path("actionRevision").asText());
        if (response.has("reviewedVersion")) review.set("reviewedVersion", response.get("reviewedVersion"));
        if (input.has("out")) write(Path.of(required(input, "out")), ".json", JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(review));
        response.set("review", review);
        return response;
    }

    private ObjectNode apply(ObjectNode input) throws Exception {
        confirmed(input);
        var review = jsonFile(input, "review");
        var expected = Set.of("schemaVersion", "endpoint", "ontology", "action", "parameters", "key", "actionRevision", "reviewedVersion");
        var names = review.fieldNames();
        while (names.hasNext()) if (!expected.contains(names.next())) throw new IllegalArgumentException("Unknown field in the Action review.");
        if (review.path("schemaVersion").asInt() != 1 || !actions.origin().equals(review.path("endpoint").asText())
                || !review.path("actionRevision").asText().matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("Use a review issued for this Action service.");
        }
        var response = actions.run(review.deepCopy().put("execute", true), trace);
        return response.put("idempotencyKey", review.path("key").asText());
    }

    StudioProject buildDraft(ObjectNode input) throws Exception {
        var draft = emptyWorkspace();
        var documents = draft.withObjectProperty("documents");
        var existing = StudioWorkspace.read(requireWorkspace());
        documents.put("jdbc", existing.get("jdbc"));
        if (existing.has("facts")) documents.put("facts", existing.get("facts"));
        var jdbc = jdbc(draft);
        var choices = availableTables(jdbc);
        var selected = new LinkedHashSet<JsonNode>();
        for (String name : required(input, "tables").split(",", -1)) selected.add(table(choices, name.strip()));
        var primary = table(choices, optional(input, "primary", selected.iterator().next().path("display").asText()));
        var mapping = StudioTableImport.graphMapping(runtime, jdbc, List.copyOf(selected), primary, "", "");
        String classIri = mapping.path("classIri").asText();
        documents.put("ontology", mapping.path("ontology").asText()).put("mapping", mapping.path("mapping").asText())
                .put("query", "SELECT ?object WHERE { ?object a " + StudioObjectReader.term(classIri) + " } LIMIT 50");
        String name = optional(input, "name", StudioObjectReader.humanize(primary.path("name").asText()));
        if (input.has("labels") || input.has("proposal")) {
            var renamed = StudioAiDraft.graphProposal(draft, StudioAiDraft.model(draft, false), classIri,
                    proposal(input, "labels"), Locale.getDefault());
            name = renamed.name;
            draft = renamed.workspace;
        }
        var project = StudioProject.readOnly(draft, name, classIri);
        if (!new StudioBusinessClient(runtime, query).validate(project, trace).path("ok").asBoolean()) {
            throw new IOException("The generated workspace could not read its mapped objects.");
        }
        return project;
    }

    private ObjectNode editModel(ObjectNode input) throws Exception {
        String rawKind = required(input, "kind").strip();
        String upper = rawKind.toUpperCase(Locale.ROOT);
        if (!List.of("OBJECT", "LINK", "FIELD").contains(upper)) {
            throw StudioToolValidationException.invalidEnum(
                    "kind",
                    rawKind,
                    "Unsupported model entity kind '" + rawKind + "'. Choose OBJECT, LINK, or FIELD.",
                    List.of("OBJECT", "LINK", "FIELD"));
        }
        var kind = StudioModelDraft.Kind.valueOf(upper);
        var changed = StudioModelDraft.edit(workspace, kind, input.path("iri").asText(), required(input, "name"),
                input.path("description").asText(), input.path("from").asText(), input.path("to").asText(), Locale.getDefault());
        var draft = workspace.deepCopy();
        draft.withObjectProperty("documents").put("ontology", changed.path("ontology").asText());
        return export(input, draft);
    }

    private ObjectNode draftAction(ObjectNode input) throws Exception {
        var jdbc = jdbc(workspace);
        var table = table(jdbc, required(input, "table"));
        var metadata = StudioTableImport.actionTable(runtime, jdbc, table);
        var proposal = StudioAiDraft.actionProposal(workspace, StudioAiDraft.model(workspace, true), classIri(input),
                metadata, proposal(input, "spec"));
        var result = export(input, proposal.workspace).put("name", proposal.name);
        var details = result.putArray("details");
        proposal.details.forEach(details::add);
        return result;
    }

    private ObjectNode configure(ObjectNode input) throws Exception {
        var business = JSON.createObjectNode().put("classIri", classIri(input)).put("name", input.path("name").asText())
                .put("titleProperty", input.path("title-property").asText())
                .put("jdbcPasswordRequired", workspace.path("business").path("jdbcPasswordRequired").asBoolean());
        if (input.has("action")) {
            if (actions == null) throw new IllegalArgumentException("Pass --endpoint to link a published Action.");
            business.put("endpoint", actions.origin()).put("action", required(input, "action"))
                    .put("ontology", required(input, "ontology"));
        } else business.put("readOnly", true);
        var project = new StudioProject(workspace, business, "");
        if (!new StudioBusinessClient(runtime, query).validate(project, trace).path("ok").asBoolean()) {
            throw new IOException("The chosen object type could not be read through the current mapping.");
        }
        return export(input, project.workspace()).put("classIri", project.classIri()).put("name", project.name());
    }

    private ObjectNode export(ObjectNode input, ObjectNode draft) throws Exception {
        Path path;
        if (input.has("save-as")) {
            if (input.has("out") || importDirectory == null) throw new IllegalArgumentException("Choose one output in the selected import directory.");
            String name = required(input, "save-as");
            if (name.startsWith(".") || name.contains("/") || name.contains("\\")) {
                throw new IllegalArgumentException("Supply a new ZIP filename within the selected import directory.");
            }
            path = StudioAgentProject.local(importDirectory, name);
        } else path = Path.of(required(input, "out")).toAbsolutePath().normalize();
        byte[] archive = cleanArchive(draft);
        write(path, ".zip", archive);
        workspace = draft;
        return JSON.createObjectNode().put("ok", true).put("workspace", path.toString());
    }

    static byte[] cleanArchive(ObjectNode draft) throws Exception {
        var clean = StudioProject.readWorkspace(draft);
        var source = StudioWorkspace.read(clean);
        var documents = clean.withObjectProperty("documents");
        var business = clean.path("business") instanceof ObjectNode ? (ObjectNode) clean.path("business") : JSON.createObjectNode();
        if (source.has("jdbc")) documents.put("jdbc", StudioProject.jdbcForArchive(source.get("jdbc"), business));
        if (source.has("server")) {
            var deployment = source.properties("server");
            new ArrayList<>(deployment.stringPropertyNames()).forEach(name -> {
                String key = name.toLowerCase(Locale.ROOT);
                if (key.contains("password") || key.contains("token") || key.contains("secret") || key.contains("hmac")) {
                    deployment.remove(name);
                }
            });
            documents.put("server", StudioProject.jdbcForArchive(store(deployment), JSON.createObjectNode()));
        }
        byte[] bytes = StudioWorkspace.read(clean).archive();
        StudioWorkspace.readArchive(bytes);
        return bytes;
    }

    static ObjectNode withPassword(ObjectNode draft, String password) throws Exception {
        var clean = StudioProject.readWorkspace(draft);
        if (password != null && !password.isEmpty() && StudioWorkspace.read(clean).has("jdbc")) {
            var properties = jdbc(clean);
            properties.setProperty("jdbc.password", password);
            clean.withObjectProperty("documents").put("jdbc", store(properties));
        }
        return clean;
    }

    private static ObjectNode proposal(ObjectNode input, String fileArgument) throws IOException {
        if (!input.has("proposal")) return jsonFile(input, fileArgument);
        if (input.has(fileArgument)) {
            throw new IllegalArgumentException("Supply one structured proposal.");
        }
        return StudioToolValidationException.coerceJsonObject(input.get("proposal"), "proposal", MAX_INPUT);
    }

    static ObjectNode connectionDraft(ObjectNode input, String password) throws Exception {
        var draft = emptyWorkspace();
        draft.withObjectProperty("documents").put("jdbc", file(input, "jdbc-file", MAX_INPUT));
        return withPassword(draft, password);
    }

    private static String store(Properties properties) throws IOException {
        var output = new StringWriter();
        properties.store(output, null);
        return output.toString();
    }

    private static void write(Path file, String suffix, byte[] bytes) throws IOException {
        Path path = file.toAbsolutePath().normalize();
        StudioAgentProject.allowExport(path);
        if (!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix)) {
            throw new IllegalArgumentException("Choose an output file ending with " + suffix + ".");
        }
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private StudioProject readProject(String primary) {
        return StudioProject.readOnly(workspace, workspace.path("business").path("name").asText("Workspace"), primary)
                .withTitleProperty(titleProperty());
    }

    private Map<String, JsonNode> availableTables(Properties jdbc) throws Exception {
        var choices = new LinkedHashMap<String, JsonNode>();
        for (var table : StudioTableImport.tables(runtime, jdbc).path("tables")) choices.put(table.path("display").asText(), table);
        return choices;
    }

    private JsonNode table(Properties jdbc, String name) throws Exception { return table(availableTables(jdbc), name); }

    private static JsonNode table(Map<String, JsonNode> choices, String name) {
        if (choices.isEmpty()) {
            throw new IllegalArgumentException(
                    "The active workspace JDBC connection exposes no relational tables (for example a local-facts archive). "
                            + "Call workspace_sources_list to inspect project CSV, Parquet, JSON, DuckDB, document, and RDF sources.");
        }
        var table = choices.get(name);
        if (table == null) {
            throw new IllegalArgumentException("Choose a table from the workspace's JDBC metadata (call workspace_tables to list available tables).");
        }
        return table;
    }

    private static Properties jdbc(ObjectNode draft) throws IOException {
        var properties = StudioWorkspace.read(draft).properties("jdbc");
        if (properties.getProperty("jdbc.url", "").isBlank()) {
            throw new IllegalArgumentException(
                    "The active workspace has no relational JDBC URL configured. Call workspace_sources_list to inspect project files, documents, and RDF sources.");
        }
        return properties;
    }

    private ObjectNode requireWorkspace() {
        if (workspace == null) throw new IllegalArgumentException("Pass --jdbc-file or select an existing workspace.");
        return workspace;
    }

    private String titleProperty() { return workspace.path("business").path("titleProperty").asText(); }

    private String classIri(ObjectNode input) {
        String value = optional(input, "class", workspace.path("business").path("classIri").asText());
        if (value.isBlank()) throw new IllegalArgumentException("Pass the object type IRI with --class.");
        StudioObjectReader.term(value);
        return value;
    }

    private String query(ObjectNode input) throws Exception {
        if (input.has("file") && input.has("query")) throw new IllegalArgumentException("Provide one query text or file.");
        String value = input.has("file") ? file(input, "file", MAX_INPUT) : optional(input, "query", StudioWorkspace.read(workspace).get("query"));
        if (value.isBlank() || value.length() > MAX_INPUT) throw new IllegalArgumentException("Provide a bounded read SPARQL query.");
        QueryParserUtil.parseQuery(QueryLanguage.SPARQL, value, null).getTupleExpr().visit(new AbstractQueryModelVisitor<RuntimeException>() {
            @Override public void meet(Service service) {
                throw new IllegalArgumentException("Workspace queries may only read the configured data source.");
            }
        });
        return value;
    }

    private static JsonNode parameters(ObjectNode input) throws IOException {
        if (input.has("parameters") && input.has("inputs")) throw new IllegalArgumentException("Supply one parameter object.");
        var value = input.has("inputs") ? jsonFile(input, "inputs") : input.path("parameters");
        if (value.isMissingNode() || value.isNull()) {
            throw new IllegalArgumentException("Supply a JSON object for 'parameters'.");
        }
        return StudioToolValidationException.coerceJsonObject(value, "parameters", MAX_INPUT);
    }

    private static ObjectNode jsonFile(ObjectNode input, String key) throws IOException {
        var node = JSON.readTree(file(input, key, MAX_INPUT));
        if (!(node instanceof ObjectNode)) throw new IllegalArgumentException("Choose a JSON object for " + key + ".");
        return (ObjectNode) node;
    }

    private static String file(ObjectNode input, String key, int limit) throws IOException {
        return new String(StudioAgentProject.read(Path.of(required(input, key)), limit), StandardCharsets.UTF_8);
    }

    private static void confirmed(ObjectNode input) {
        if (!input.path("confirm").asBoolean()) throw new IllegalArgumentException("This operation requires explicit --confirm.");
    }

    static String required(JsonNode input, String key) {
        String value = optional(input, key, "");
        if (value.isBlank()) throw new IllegalArgumentException("Supply --" + key + ".");
        return value;
    }

    static String optional(JsonNode input, String key, String fallback) {
        if (!input.has(key)) return fallback;
        if (!input.path(key).isTextual()) throw new IllegalArgumentException("Expected text for " + key + ".");
        return input.path(key).asText();
    }

    private static int integer(JsonNode input, String key, int fallback, int min, int max) {
        if (!input.has(key)) return fallback;
        var node = input.path(key);
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.asInt() < min || node.asInt() > max) {
            throw new IllegalArgumentException("Choose " + key + " from " + min + " to " + max + ".");
        }
        return node.asInt();
    }

    static boolean numeric(String key) { return NUMERIC_ARGUMENTS.contains(key); }
    static boolean fileArgument(String key) { return FILE_ARGUMENTS.contains(key); }
    static boolean objectArgument(String key) { return Set.of("parameters", "sources", "proposal").contains(key); }

    static ObjectNode emptyWorkspace() {
        var workspace = JSON.createObjectNode().put("format", "obda");
        workspace.putObject("documents");
        return workspace;
    }

    @Override public void close() {
        if (ownsRuntime) runtime.close();
        else runtime.closeWorkspaceQuery(query);
    }
}

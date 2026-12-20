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
        INFO("Check the selected workspace and its available documents", true),
        SCHEMA("Inspect object types, fields and relationships", true),
        GRAPH("Explore the live graph", true, "class", "search"),
        OBJECTS("List live objects for a class", true, "class", "page", "limit"),
        OBJECT("Read an object's properties", true, "class", "iri"),
        NEIGHBORS("Follow an object's incoming and outgoing links", true, "class", "iri"),
        QUERY("Run a read-only SPARQL query", true, "query", "file"),
        PLAN("Reformulate SPARQL into a SQL plan", true, "query", "file"),
        VALIDATE("Validate the ontology, mappings and available Action drafts", true),
        TABLES("List tables at the selected JDBC source", true, "limit", "offset", "jdbc-file"),
        TABLE("Inspect table columns and primary keys", true, "table", "jdbc-file"),
        BUILD_VKG("Generate a workspace from JDBC keys and relationships", false, "tables", "primary", "name", "jdbc-file", "labels", "out"),
        EDIT_MODEL("Create or name an ontology entity in a new draft", false, "kind", "name", "iri", "description", "from", "to", "out"),
        DRAFT_ACTION("Compile a versioned status transition draft", false, "class", "table", "spec", "out"),
        ACTION_TYPES("List versioned Action types for the current identity", true),
        CATALOG("Read published Actions, Agents and automations", true),
        SUGGEST("Check eligible Actions for an object", true, "iri"),
        PREFLIGHT("Review a published Action and its current object version", true, "ontology", "action", "parameters", "inputs", "out"),
        APPLY("Submit a reviewed Action with its original idempotency key", false, "review", "confirm"),
        HISTORY("List authorized execution history", true, "limit", "offset"),
        RECEIPT("Read an execution receipt", true, "id"),
        AGENT_PLAN("Prepare a published Agent's reviewed plan", false, "agent", "parameters", "inputs"),
        AGENT_CONFIRM("Confirm a previously reviewed Agent plan", false, "agent", "id", "confirm"),
        AUTOMATION_RUNS("Read authorized automation history", true, "limit");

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

        static Tool command(String name) {
            for (var tool : values()) if (tool.command().equals(name)) return tool;
            throw new IllegalArgumentException("Unknown workspace command. Use dyontop workspace capabilities.");
        }

        ObjectNode schema() {
            var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
            var properties = schema.putObject("properties");
            for (String key : arguments) {
                if (FILE_ARGUMENTS.contains(key)) continue;
                properties.putObject(key).put("type", NUMERIC_ARGUMENTS.contains(key) ? "integer"
                        : key.equals("parameters") ? "object" : "string");
            }
            var required = schema.putArray("required");
            switch (this) {
                case OBJECT: case NEIGHBORS: case SUGGEST: required.add("iri"); break;
                case QUERY: case PLAN: required.add("query"); break;
                case TABLE: required.add("table"); break;
                case PREFLIGHT: required.add("action").add("parameters"); break;
                case RECEIPT: required.add("id"); break;
                default: break;
            }
            return schema;
        }
    }

    private static final Set<Tool> REMOTE = EnumSet.of(Tool.ACTION_TYPES, Tool.CATALOG, Tool.SUGGEST, Tool.PREFLIGHT,
            Tool.APPLY, Tool.HISTORY, Tool.RECEIPT, Tool.AGENT_PLAN, Tool.AGENT_CONFIRM, Tool.AUTOMATION_RUNS);

    private final ObjectNode workspace;
    private final StudioRuntime runtime;
    private final StudioQuery query;
    private final StudioObjectReader objects;
    private final StudioOntologyData graph;
    private final StudioActions actions;
    private final StudioRun trace = new StudioRun(event -> {});

    StudioWorkspaceTools(ObjectNode workspace, String endpoint, String actionToken, Path bundle) {
        this.workspace = workspace;
        var initial = workspace == null ? emptyWorkspace() : workspace;
        runtime = new StudioRuntime(8090, initial, "", bundle, StudioMain.dataDirectory());
        query = runtime.openWorkspaceQuery();
        objects = new StudioObjectReader(runtime, query);
        graph = new StudioOntologyData(runtime, query, new StudioBusinessClient(runtime, query));
        actions = endpoint.isBlank() ? null : new StudioActions(endpoint, actionToken);
    }

    static boolean actionService(Tool tool) { return REMOTE.contains(tool); }

    static ObjectNode capabilities() {
        var result = JSON.createObjectNode().put("ok", true).put("schemaVersion", 1);
        var commands = result.putArray("commands");
        for (var tool : Tool.values()) {
            var command = commands.addObject().put("name", tool.command()).put("description", tool.description)
                    .put("mcp", tool.mcp).put("actionService", actionService(tool));
            var arguments = command.putArray("arguments");
            tool.arguments.forEach(arguments::add);
        }
        return result;
    }

    ObjectNode run(Tool tool, ObjectNode input) throws Exception {
        if (actionService(tool)) return remote(tool, input);
        if (tool == Tool.BUILD_VKG) return build(input);
        if (workspace == null) throw new IllegalArgumentException("Pass --workspace or attach the current project.");
        switch (tool) {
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
            case VALIDATE:
                return query.run(workspace.deepCopy().put("mode", "validate"), trace, null);
            case EDIT_MODEL:
                return editModel(input);
            case DRAFT_ACTION:
                return draftAction(input);
            default:
                throw new IllegalArgumentException("Unsupported workspace operation.");
        }
    }

    private ObjectNode remote(Tool tool, ObjectNode input) throws Exception {
        if (actions == null) throw new IllegalArgumentException("Pass the trusted Action service address with --endpoint.");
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

    private ObjectNode build(ObjectNode input) throws Exception {
        var draft = emptyWorkspace();
        var documents = draft.withObjectProperty("documents");
        documents.put("jdbc", StudioWorkspace.read(requireWorkspace()).get("jdbc"));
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
        if (input.has("labels")) {
            var renamed = StudioAiDraft.graphProposal(draft, StudioAiDraft.model(draft, false), classIri,
                    jsonFile(input, "labels"), Locale.getDefault());
            name = renamed.name;
            draft = renamed.workspace;
        }
        var project = StudioProject.readOnly(draft, name, classIri);
        if (!new StudioBusinessClient(runtime, query).validate(project, trace).path("ok").asBoolean()) {
            throw new IOException("The generated workspace could not read its mapped objects.");
        }
        return export(input, project.workspace()).put("name", name).put("classIri", classIri);
    }

    private ObjectNode editModel(ObjectNode input) throws Exception {
        var kind = StudioModelDraft.Kind.valueOf(required(input, "kind").toUpperCase(Locale.ROOT));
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
                metadata, jsonFile(input, "spec"));
        var result = export(input, proposal.workspace).put("name", proposal.name);
        var details = result.putArray("details");
        proposal.details.forEach(details::add);
        return result;
    }

    private static ObjectNode export(ObjectNode input, ObjectNode draft) throws Exception {
        Path path = Path.of(required(input, "out")).toAbsolutePath().normalize();
        byte[] archive = cleanArchive(draft);
        write(path, ".zip", archive);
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
        if (password != null && !password.isEmpty()) {
            var properties = jdbc(clean);
            properties.setProperty("jdbc.password", password);
            clean.withObjectProperty("documents").put("jdbc", store(properties));
        }
        return clean;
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
        var table = choices.get(name);
        if (table == null) throw new IllegalArgumentException("Choose a table from the workspace's JDBC metadata.");
        return table;
    }

    private static Properties jdbc(ObjectNode draft) throws IOException {
        var properties = StudioWorkspace.read(draft).properties("jdbc");
        if (properties.getProperty("jdbc.url", "").isBlank()) throw new IllegalArgumentException("The workspace needs a JDBC URL.");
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
        if (!value.isObject()) throw new IllegalArgumentException("Supply JSON Action parameters with --inputs.");
        return value;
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

    private static ObjectNode emptyWorkspace() {
        var workspace = JSON.createObjectNode().put("format", "obda");
        workspace.putObject("documents");
        return workspace;
    }

    @Override public void close() { runtime.close(); }
}

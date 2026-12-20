package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static it.unibz.inf.ontop.studio.StudioWorkspaceTools.Tool.*;

/** Local JSON-RPC stdio for one workspace. Tool arguments cannot select a different workspace or endpoint. */
final class StudioAgentMcp {
    private static final int MAX_LINE = 256 * 1024;
    private static final int MAX_RESULT = 512 * 1024;
    private static final String PROTOCOL = "2025-06-18";
    private static final Set<String> VERSIONS = Set.of("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25");
    private static final Set<StudioWorkspaceTools.Tool> BOT_TOOLS = Set.of(INFO, SCHEMA, GRAPH, OBJECTS, OBJECT, NEIGHBORS,
            TABLES, TABLE, ACTION_TYPES, CATALOG, SUGGEST, PREFLIGHT, HISTORY, RECEIPT, AUTOMATION_RUNS);
    private final StudioWorkspaceTools workspace;
    private final boolean bot;

    StudioAgentMcp(StudioWorkspaceTools workspace) { this(workspace, false); }

    StudioAgentMcp(StudioWorkspaceTools workspace, boolean bot) {
        this.workspace = workspace;
        this.bot = bot;
    }

    private boolean available(StudioWorkspaceTools.Tool tool) {
        return bot ? BOT_TOOLS.contains(tool) : tool.availableInMcp(workspace.hasImportScope());
    }

    void serve(InputStream input, PrintStream output) throws IOException {
        var stream = new BufferedInputStream(input);
        byte[] line;
        while ((line = readLine(stream)) != null) {
            if (line.length == 0) continue;
            ObjectNode response;
            try {
                response = dispatch(JSON.readTree(line));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                response = error(null, -32700, "Invalid JSON-RPC input.");
            }
            if (response != null) {
                output.println(response);
                output.flush();
                if (output.checkError()) break;
            }
        }
    }

    private ObjectNode dispatch(JsonNode request) {
        if (request == null || !request.isObject() || !"2.0".equals(request.path("jsonrpc").asText())
                || !request.path("method").isTextual()) return error(null, -32600, "Invalid JSON-RPC request.");
        var id = request.get("id");
        if (id == null) return null; // Notifications have no response and cannot invoke tools.
        if (!id.isTextual() && !id.isNumber()) return error(null, -32600, "Invalid JSON-RPC request ID.");
        String method = request.path("method").asText();
        var params = request.path("params");
        switch (method) {
            case "initialize":
                String asked = params.path("protocolVersion").asText();
                var init = JSON.createObjectNode().put("protocolVersion", VERSIONS.contains(asked) ? asked : PROTOCOL);
                init.putObject("serverInfo").put("name", "dyontop-workspace").put("version", "1");
                init.putObject("capabilities").putObject("tools").put("listChanged", false);
                return success(id, init);
            case "ping": return success(id, JSON.createObjectNode());
            case "tools/list": return success(id, tools());
            case "tools/call":
                try { return success(id, call(params)); }
                catch (IllegalArgumentException failure) { return error(id, -32602, StudioAgentCli.message(failure)); }
            default: return error(id, -32601, "Unsupported JSON-RPC method.");
        }
    }

    private ObjectNode tools() {
        var result = JSON.createObjectNode();
        var tools = result.putArray("tools");
        for (var tool : StudioWorkspaceTools.Tool.values()) {
            if (!available(tool)) continue;
            var item = tools.addObject().put("name", tool.mcpName()).put("description", tool.description);
            item.set("inputSchema", tool.schema());
            item.putObject("annotations").put("readOnlyHint", tool.readOnlyInMcp()).put("destructiveHint", false);
        }
        return result;
    }

    private ObjectNode call(JsonNode params) {
        String name = params.path("name").asText();
        StudioWorkspaceTools.Tool selected = null;
        for (var tool : StudioWorkspaceTools.Tool.values()) {
            if (available(tool) && tool.mcpName().equals(name)) selected = tool;
        }
        if (selected == null) throw new IllegalArgumentException("Unknown workspace tool.");
        var given = params.path("arguments");
        if (!given.isMissingNode() && !given.isObject()) throw new IllegalArgumentException("Tool arguments require an object.");
        var arguments = given.isObject() ? (ObjectNode) given : JSON.createObjectNode();
        var fields = arguments.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!selected.arguments.contains(field) || StudioWorkspaceTools.fileArgument(field)) {
                throw new IllegalArgumentException("The tool does not accept one of the supplied arguments.");
            }
        }
        ObjectNode data;
        try {
            data = workspace.run(selected, arguments);
        } catch (Exception failure) {
            data = JSON.createObjectNode().put("ok", false).put("message", bot
                    ? "The workspace tool could not read the requested data. Check the connection or selection in Studio."
                    : StudioAgentCli.message(failure));
        }
        String serialized = data.toString();
        if (serialized.getBytes(StandardCharsets.UTF_8).length > MAX_RESULT) {
            data = JSON.createObjectNode().put("ok", false).put("message", "Narrow the result or use the paginated CLI.");
            serialized = data.toString();
        }
        var result = JSON.createObjectNode().put("isError", !data.path("ok").asBoolean());
        result.putArray("content").addObject().put("type", "text").put("text", serialized);
        return result;
    }

    private static ObjectNode success(JsonNode id, ObjectNode result) {
        var response = envelope(id);
        response.set("result", result);
        return response;
    }

    private static ObjectNode error(JsonNode id, int code, String reason) {
        var response = envelope(id);
        response.putObject("error").put("code", code).put("message", reason);
        return response;
    }

    private static ObjectNode envelope(JsonNode id) {
        var response = JSON.createObjectNode().put("jsonrpc", "2.0");
        if (id == null) response.putNull("id"); else response.set("id", id);
        return response;
    }

    private static byte[] readLine(InputStream stream) throws IOException {
        var line = new ByteArrayOutputStream();
        int value;
        while ((value = stream.read()) != -1 && value != '\n') {
            if (line.size() >= MAX_LINE) throw new IOException("The MCP message exceeds the input limit.");
            line.write(value);
        }
        return value == -1 && line.size() == 0 ? null : line.toByteArray();
    }
}

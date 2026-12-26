package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

/** Locks StudioAgentMcp initialize.instructions, tools/list order, provider-safe schema rules, and digest stability. */
public class StudioMcpSchemaSnapshotTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static final Set<String> FORBIDDEN_SCHEMA_KEYWORDS = Set.of(
            "$ref", "$defs", "definitions", "$schema",
            "oneOf", "anyOf", "allOf", "not", "if", "then", "else",
            "patternProperties", "prefixItems", "const");
    private static final Set<String> ENUM_REQUIRED_PROPERTIES = Set.of(
            "buffer", "view", "kind", "op", "concurrencyMode", "expectedOutcome");

    @Test
    public void toolsListOrderAndSchemasAreDeterministicProviderSafeAndExposeInstructions() throws Exception {
        Path project = temp.newFolder("project").toPath();
        Path data = temp.newFolder("data").toPath();
        Path uiSession = temp.newFile("ui-session.json").toPath();

        String[] firstPair = captureInitializeAndTools(project, data, false, null, null);
        String[] secondPair = captureInitializeAndTools(project, data, false, null, null);
        assertEquals("initialize output must be byte-for-byte deterministic", firstPair[0], secondPair[0]);
        assertEquals("tools/list output must be byte-for-byte deterministic", firstPair[1], secondPair[1]);

        String instructions = JSON.readTree(firstPair[0]).path("result").path("instructions").asText("");
        assertFalse("initialize.result.instructions must be non-empty", instructions.isBlank());
        assertTrue("instructions must mention inspect", instructions.contains("inspect"));
        assertTrue("instructions must mention propose", instructions.contains("propose"));
        assertTrue("instructions must mention .dyontop", instructions.contains(".dyontop"));
        assertTrue("instructions must mention save-as", instructions.contains("save-as"));

        JsonNode parsed = JSON.readTree(firstPair[1]);
        List<String> names = new ArrayList<>();
        for (JsonNode tool : parsed.path("result").path("tools")) {
            names.add(tool.path("name").asText());
            validateProviderSafeSchema(tool.path("name").asText(), tool.path("inputSchema"), "$");
        }
        assertFalse("workspace_apply must never be exposed via MCP", names.contains("workspace_apply"));
        assertFalse("workspace_ontology_publish must never be exposed via MCP", names.contains("workspace_ontology_publish"));
        assertFalse("workspace_function_action_publish must never be exposed via MCP", names.contains("workspace_function_action_publish"));
        int total = names.size();
        assertEquals("Expected 37 standard MCP tools", 37, total);
        assertEquals("workspace_sources_list", names.get(total - 10));
        assertEquals("workspace_source_catalog", names.get(total - 9));
        assertEquals("workspace_source_sample", names.get(total - 8));
        assertEquals("workspace_pipeline_list", names.get(total - 7));
        assertEquals("workspace_pipeline_inspect", names.get(total - 6));
        assertEquals("workspace_pipeline_propose", names.get(total - 5));
        assertEquals("workspace_ontology_inspect", names.get(total - 4));
        assertEquals("workspace_ontology_propose", names.get(total - 3));
        assertEquals("workspace_function_action_inspect", names.get(total - 2));
        assertEquals("workspace_function_action_propose", names.get(total - 1));
        for (int i = total - 10; i < total - 5; i++) {
            assertTrue("Read-only source/pipeline MCP tools must set readOnlyHint=true: " + names.get(i),
                    parsed.path("result").path("tools").get(i).path("annotations").path("readOnlyHint").asBoolean());
        }
        assertFalse("workspace_pipeline_propose stages a draft and must set readOnlyHint=false",
                parsed.path("result").path("tools").get(total - 5).path("annotations").path("readOnlyHint").asBoolean());
        assertTrue("workspace_ontology_inspect must set readOnlyHint=true",
                parsed.path("result").path("tools").get(total - 4).path("annotations").path("readOnlyHint").asBoolean());
        assertFalse("workspace_ontology_propose stages a draft and must set readOnlyHint=false",
                parsed.path("result").path("tools").get(total - 3).path("annotations").path("readOnlyHint").asBoolean());
        assertTrue("workspace_function_action_inspect must set readOnlyHint=true",
                parsed.path("result").path("tools").get(total - 2).path("annotations").path("readOnlyHint").asBoolean());
        assertFalse("workspace_function_action_propose stages a draft and must set readOnlyHint=false",
                parsed.path("result").path("tools").get(total - 1).path("annotations").path("readOnlyHint").asBoolean());

        String standardDigest = sha256Hex(firstPair[1]);
        String[] botPair = captureInitializeAndTools(project, data, true, null, null);
        assertFalse("bot initialize.result.instructions must be non-empty",
                JSON.readTree(botPair[0]).path("result").path("instructions").asText("").isBlank());
        String botTools = botPair[1];
        JsonNode botParsed = JSON.readTree(botTools);
        assertEquals("Expected 22 bot MCP tools", 22, botParsed.path("result").path("tools").size());
        for (JsonNode tool : botParsed.path("result").path("tools")) {
            validateProviderSafeSchema(tool.path("name").asText(), tool.path("inputSchema"), "$");
        }
        String botDigest = sha256Hex(botTools);
        assertEquals("Bot tools/list must also be deterministic", botDigest,
                sha256Hex(captureInitializeAndTools(project, data, true, null, null)[1]));
        assertTrue(botTools.contains("workspace_sources_list"));
        assertTrue(botTools.contains("workspace_source_catalog"));
        assertTrue(botTools.contains("workspace_source_sample"));
        assertTrue(botTools.contains("workspace_pipeline_list"));
        assertTrue(botTools.contains("workspace_pipeline_inspect"));
        assertTrue(botTools.contains("workspace_ontology_inspect"));
        assertTrue(botTools.contains("workspace_function_action_inspect"));
        assertFalse("workspace_pipeline_propose must NOT be exposed to bot tools", botTools.contains("workspace_pipeline_propose"));
        assertFalse("workspace_ontology_propose must NOT be exposed to bot tools", botTools.contains("workspace_ontology_propose"));
        assertFalse("workspace_ontology_publish must NOT be exposed to bot tools", botTools.contains("workspace_ontology_publish"));
        assertFalse("workspace_function_action_propose must NOT be exposed to bot tools", botTools.contains("workspace_function_action_propose"));
        assertFalse("workspace_function_action_publish must NOT be exposed to bot tools", botTools.contains("workspace_function_action_publish"));
        assertFalse("workspace_apply must NOT be exposed to bot tools", botTools.contains("workspace_apply"));

        // Verify all 5 SessionTools also obey provider-safe schema rules.
        String[] sessionPair = captureInitializeAndTools(project, data, false, project, uiSession);
        JsonNode sessionTools = JSON.readTree(sessionPair[1]).path("result").path("tools");
        assertEquals("Expected 37 workspace + 5 session tools", 42, sessionTools.size());
        for (JsonNode tool : sessionTools) {
            validateProviderSafeSchema(tool.path("name").asText(), tool.path("inputSchema"), "$");
        }

        // Lock digests once verified during this run (printed on mismatch for explicit review).
        String expectedStandard = System.getProperty("dyontop.test.printMcpDigest") != null ? standardDigest : EXPECTED_STANDARD_DIGEST;
        String expectedBot = System.getProperty("dyontop.test.printMcpDigest") != null ? botDigest : EXPECTED_BOT_DIGEST;
        System.out.println("MCP_TOOLS_STANDARD_SHA256=" + standardDigest);
        System.out.println("MCP_TOOLS_BOT_SHA256=" + botDigest);
        if (!expectedStandard.isEmpty()) {
            assertEquals("Standard MCP tools/list SHA-256 drifted: " + standardDigest, expectedStandard, standardDigest);
        }
        if (!expectedBot.isEmpty()) {
            assertEquals("Bot MCP tools/list SHA-256 drifted: " + botDigest, expectedBot, botDigest);
        }
    }

    private static final String EXPECTED_STANDARD_DIGEST = "17db066234b2e8936f3f91f3c772986298e047d0ace525ff9587e2558da76508";
    private static final String EXPECTED_BOT_DIGEST = "26d02e157c957f745a559d77e1f815e7e3c20bb7443ab5dcd312cb737fe57d26";

    private static void validateProviderSafeSchema(String toolName, JsonNode schema, String path) {
        assertTrue(toolName + " " + path + " must be a JSON object schema", schema.isObject());
        Iterator<String> fieldIt = schema.fieldNames();
        while (fieldIt.hasNext()) {
            String key = fieldIt.next();
            assertFalse(toolName + " " + path + " uses forbidden JSON Schema keyword: " + key,
                    FORBIDDEN_SCHEMA_KEYWORDS.contains(key));
        }
        JsonNode typeNode = schema.get("type");
        assertNotNull(toolName + " " + path + " must declare 'type'", typeNode);
        assertTrue(toolName + " " + path + " 'type' must be a single string, not array", typeNode.isTextual());
        String type = typeNode.asText();

        if ("object".equals(type)) {
            if (schema.has("properties")) {
                assertTrue(toolName + " " + path + " closed object must set additionalProperties=false",
                        schema.has("additionalProperties") && !schema.get("additionalProperties").asBoolean());
                JsonNode props = schema.get("properties");
                assertTrue(toolName + " " + path + " properties must be an object", props.isObject());
                Iterator<Map.Entry<String, JsonNode>> entries = props.fields();
                while (entries.hasNext()) {
                    Map.Entry<String, JsonNode> entry = entries.next();
                    String propName = entry.getKey();
                    JsonNode propSchema = entry.getValue();
                    String propPath = path + "." + propName;
                    assertFalse(toolName + " " + propPath + " must have a non-empty description",
                            propSchema.path("description").asText("").isBlank());
                    if (ENUM_REQUIRED_PROPERTIES.contains(propName) && "string".equals(propSchema.path("type").asText())) {
                        assertTrue(toolName + " " + propPath + " must define a non-empty string enum",
                                propSchema.path("enum").isArray() && propSchema.path("enum").size() > 0);
                    }
                    validateProviderSafeSchema(toolName, propSchema, propPath);
                }
                if (schema.has("required")) {
                    assertTrue(toolName + " " + path + " required must be an array", schema.get("required").isArray());
                    for (JsonNode reqItem : schema.get("required")) {
                        assertTrue(toolName + " " + path + " required field missing from properties: " + reqItem.asText(),
                                props.has(reqItem.asText()));
                    }
                }
            } else {
                // Open dynamic map: must describe keys/values and omit additionalProperties.
                assertFalse(toolName + " " + path + " bare object must include description",
                        schema.path("description").asText("").isBlank());
                assertFalse(toolName + " " + path + " open dynamic map must omit additionalProperties",
                        schema.has("additionalProperties"));
            }
        } else if ("array".equals(type)) {
            assertTrue(toolName + " " + path + " array must specify items object schema",
                    schema.has("items") && schema.get("items").isObject());
            validateProviderSafeSchema(toolName, schema.get("items"), path + "[]");
        }
    }

    private static String[] captureInitializeAndTools(Path project, Path data, boolean bot,
                                                        Path wikiProject, Path uiSession) throws Exception {
        String input = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}\n";
        var out = new ByteArrayOutputStream();
        try (var tools = new StudioWorkspaceTools(null, "", "", project, project, null, data, project)) {
            new StudioAgentMcp(tools, bot, wikiProject, uiSession)
                    .serve(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(out, true, StandardCharsets.UTF_8));
        }
        String[] lines = out.toString(StandardCharsets.UTF_8).strip().split("\\R");
        assertEquals(2, lines.length);
        return lines;
    }

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}

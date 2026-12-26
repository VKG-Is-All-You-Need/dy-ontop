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
import java.util.List;
import java.util.Locale;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

/** Locks StudioAgentMcp tools/list order and schema digest to protect prompt-prefix KV cache stability. */
public class StudioMcpSchemaSnapshotTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void toolsListOrderAndSchemasAreDeterministicAndExposeReadOnlySourceTools() throws Exception {
        Path project = temp.newFolder("project").toPath();
        Path data = temp.newFolder("data").toPath();
        String first = captureToolsList(project, data, false);
        String second = captureToolsList(project, data, false);
        assertEquals("tools/list output must be byte-for-byte deterministic", first, second);

        JsonNode parsed = JSON.readTree(first);
        List<String> names = new ArrayList<>();
        for (JsonNode tool : parsed.path("result").path("tools")) {
            names.add(tool.path("name").asText());
        }
        assertFalse("workspace_apply must never be exposed via MCP", names.contains("workspace_apply"));
        int total = names.size();
        assertTrue(total >= 6);
        assertEquals("workspace_sources_list", names.get(total - 6));
        assertEquals("workspace_source_catalog", names.get(total - 5));
        assertEquals("workspace_source_sample", names.get(total - 4));
        assertEquals("workspace_pipeline_list", names.get(total - 3));
        assertEquals("workspace_pipeline_inspect", names.get(total - 2));
        assertEquals("workspace_pipeline_propose", names.get(total - 1));
        for (int i = total - 6; i < total - 1; i++) {
            assertTrue("New read-only source/pipeline MCP tools must set readOnlyHint=true: " + names.get(i),
                    parsed.path("result").path("tools").get(i).path("annotations").path("readOnlyHint").asBoolean());
        }
        assertFalse("workspace_pipeline_propose stages a draft and must set readOnlyHint=false",
                parsed.path("result").path("tools").get(total - 1).path("annotations").path("readOnlyHint").asBoolean());

        String standardDigest = sha256Hex(first);
        String botTools = captureToolsList(project, data, true);
        String botDigest = sha256Hex(botTools);
        assertEquals("Bot tools/list must also be deterministic", botDigest, sha256Hex(captureToolsList(project, data, true)));
        assertTrue(botTools.contains("workspace_sources_list"));
        assertTrue(botTools.contains("workspace_source_catalog"));
        assertTrue(botTools.contains("workspace_source_sample"));
        assertTrue(botTools.contains("workspace_pipeline_list"));
        assertTrue(botTools.contains("workspace_pipeline_inspect"));
        assertFalse("workspace_pipeline_propose must NOT be exposed to bot tools", botTools.contains("workspace_pipeline_propose"));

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

    private static final String EXPECTED_STANDARD_DIGEST = "c9674ec14ea70717bf65d716e14078f7a94114da3cfa8a1efb56e45b2ef3f521";
    private static final String EXPECTED_BOT_DIGEST = "00830fe08d2c8ef6a8d605720f97b8c50d56d0306b5fbbf2a0d2daeea3b72a93";

    private static String captureToolsList(Path project, Path data, boolean bot) throws Exception {
        String input = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}\n";
        var out = new ByteArrayOutputStream();
        try (var tools = new StudioWorkspaceTools(null, "", "", project, project, null, data, project)) {
            new StudioAgentMcp(tools, bot, null, null)
                    .serve(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(out, true, StandardCharsets.UTF_8));
        }
        String[] lines = out.toString(StandardCharsets.UTF_8).strip().split("\\R");
        assertEquals(2, lines.length);
        return lines[1];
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

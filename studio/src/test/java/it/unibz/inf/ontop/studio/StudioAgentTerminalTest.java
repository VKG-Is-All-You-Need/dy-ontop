package it.unibz.inf.ontop.studio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider.*;
import static org.junit.Assert.*;

public class StudioAgentTerminalTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void opensThePublicInteractiveCommandInTheSelectedDirectory() throws Exception {
        Path directory = temporary.newFolder("Business project").toPath();
        String binary = directory.resolve("agy").toString();
        var agy = StudioAgentTerminal.agentProcess(ANTIGRAVITY, List.of(binary), directory);
        assertEquals(List.of(binary), agy.command());
        assertEquals(directory.toFile(), agy.directory());
        assertEquals(ProcessBuilder.Redirect.INHERIT, agy.redirectInput());
        assertEquals(ProcessBuilder.Redirect.INHERIT, agy.redirectOutput());
        assertFalse(agy.environment().keySet().stream().map(key -> key.toUpperCase(Locale.ROOT))
                .anyMatch(key -> key.endsWith("_PROXY") || key.equals("DYONTOP_STUDIO_ACTION_TOKEN")));
        assertTrue(TERMINALS.contains(ANTIGRAVITY));
        assertFalse(DRAFTING.contains(ANTIGRAVITY));

        var codex = StudioAgentTerminal.agentProcess(CODEX, List.of(directory.resolve("codex").toString()), directory);
        assertTrue(codex.command().contains("model_provider=\"openai\""));
        assertFalse(codex.command().contains("exec"));
        assertFalse(codex.command().contains("--ignore-user-config"));
        assertFalse(codex.environment().containsKey("OPENAI_BASE_URL"));
    }

    @Test
    public void remembersTheTerminalChoiceSeparatelyFromDrafting() throws Exception {
        Path directory = temporary.newFolder().toPath();
        String binary = directory.resolve("agy").toString();
        StudioPreferences.load(directory).withAi(GEMINI, "").withTerminal(ANTIGRAVITY, binary).save(directory);
        var prefs = StudioPreferences.load(directory);
        assertEquals(GEMINI, prefs.aiProvider);
        assertEquals(ANTIGRAVITY, prefs.terminalProvider);
        assertEquals(binary, prefs.aiPaths.get(ANTIGRAVITY));
    }

    @Test
    public void quotesTerminalArgumentsWithSpacesAndApostrophes() {
        assertEquals("#!/bin/sh\n/bin/rm -f -- \"$0\"\nexec '/A Project/java' '/owner'\\''s project'\n",
                StudioAgentTerminal.macCommandFile(List.of("/A Project/java", "/owner's project")));
        var powershell = Path.of("PowerShell.exe");
        var invocation = StudioAgentTerminal.windowsTerminal(powershell,
                List.of("C:\\Studio App\\java.exe", "D:\\Owner's files", "D:\\"));
        String script = new String(Base64.getDecoder().decode(invocation.get(4)), StandardCharsets.UTF_16LE);
        assertEquals("Start-Process -ErrorAction Stop -FilePath 'C:\\Studio App\\java.exe'"
                + " -ArgumentList '\"D:\\Owner''s files\" \"D:\\\\\"'", script);
    }
}

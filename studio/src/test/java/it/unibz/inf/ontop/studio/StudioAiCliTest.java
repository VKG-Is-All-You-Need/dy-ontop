package it.unibz.inf.ontop.studio;

import org.junit.Test;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider.*;
import static org.junit.Assert.*;

public class StudioAiCliTest {
    private static final String DRAFT = "{\"schemaVersion\":1,\"name\":\"Review\"}";

    @Test
    public void decodesEachProviderEnvelope() throws Exception {
        String quoted = StudioRuntime.JSON.writeValueAsString(DRAFT);
        assertEquals("Review", StudioAiCli.decode(CUSTOM, DRAFT).get("name").asText());
        assertEquals("Review", StudioAiCli.decode(CLAUDE, "{\"type\":\"result\",\"result\":" + quoted + "}").get("name").asText());
        assertEquals("Review", StudioAiCli.decode(GEMINI, "{\"response\":" + quoted + ",\"stats\":{}}").get("name").asText());
        String events = "{\"type\":\"thread.started\"}\n"
                + "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":" + quoted + "}}\n"
                + "{\"type\":\"turn.completed\"}\n";
        assertEquals("Review", StudioAiCli.decode(CODEX, events).get("name").asText());
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CODEX, events + "{\"type\":\"turn.failed\"}\n"));
    }

    @Test
    public void rejectsFailedResponsesAndAmbiguousJson() {
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CLAUDE, "{\"is_error\":true,\"result\":\"Error\"}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(GEMINI, "{\"error\":{\"message\":\"Failed\"}}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CUSTOM, DRAFT + DRAFT));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CUSTOM, "{\"name\":\"first\",\"name\":\"second\"}"));
        assertThrows(StudioAiCli.Failure.class, () -> StudioAiCli.decode(CODEX, "{\"type\":\"turn.completed\"}"));
    }
}

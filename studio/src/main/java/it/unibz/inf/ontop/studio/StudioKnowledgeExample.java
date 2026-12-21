package it.unibz.inf.ontop.studio;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** The built-in maintenance example uses the same parsers and review as user documents. */
final class StudioKnowledgeExample {
    static StudioKnowledgeReview.Plan prepare(StudioRun trace) throws Exception {
        var base = JSON.createObjectNode().put("format", "obda");
        base.putObject("documents").put("ontology", text("maintenance.ttl"));
        StudioSourceFacts.append(base, List.of(new StudioSourceFacts.Input(
                "Equipment register.facts.ttl", "ttl", text("equipment.facts.ttl"))));
        var staged = base.deepCopy();
        var pdf = "Site installation.pdf";
        var word = "Service handover.docx";
        StudioSourceFacts.append(staged, List.of(StudioSourceFacts.Input.document(pdf, "pdf", bytes(pdf)),
                StudioSourceFacts.Input.document(word, "docx", bytes(word))));
        return StudioKnowledgeReview.documents(base, staged, List.of(pdf, word), null, trace, null);
    }

    private static String text(String name) throws IOException { return new String(bytes(name), StandardCharsets.UTF_8); }

    private static byte[] bytes(String name) throws IOException {
        try (var input = StudioKnowledgeExample.class.getResourceAsStream("/dyontop/studio/maintenance/" + name)) {
            if (input == null) throw new IOException("The built-in maintenance example is incomplete.");
            return input.readAllBytes();
        }
    }
}

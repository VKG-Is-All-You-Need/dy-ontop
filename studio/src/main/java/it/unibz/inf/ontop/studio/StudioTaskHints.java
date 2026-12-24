package it.unibz.inf.ontop.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.stream.Collectors;

/** The Agent can describe only controls registered by the desktop. */
final class StudioTaskHints {
    enum Topic {
        ASSISTANT("assistant", "assistant.source", "assistant.goal", "assistant.normal"),
        IMPORT("assistant", "assistant.source", "assistant.normal"),
        SETUP("setup", "setup.files", "setup.jdbc", "setup.graph"),
        GRAPH("ontology", "graph.types", "graph.search", "graph.details"),
        ACTION("ontology", "graph.details", "graph.search"),
        RECEIPT("assistant", "assistant.receipt", "assistant.goal"),
        INBOX("business", "inbox.queue", "inbox.open"),
        DESIGN("design", "design.entities", "design.add"),
        DIAGNOSTICS("workbench", "diagnostics.editor"),
        AUTOMATION("automation", "automation.menu");

        final String view;
        final List<String> targets;

        Topic(String view, String... targets) {
            this.view = view;
            this.targets = List.of(targets);
        }
    }

    static final class Step {
        final String target;
        final String title;
        final String instruction;

        Step(String target, String title, String instruction) {
            this.target = target;
            this.title = title;
            this.instruction = instruction;
        }
    }

    private static final java.util.Map<String, String> TARGETS = java.util.Map.ofEntries(
            java.util.Map.entry("assistant.source", "studio.assistant.choose"),
            java.util.Map.entry("assistant.goal", "studio.assistant.goal"),
            java.util.Map.entry("assistant.normal", "studio.assistant.open"),
            java.util.Map.entry("assistant.receipt", "studio.assistant.receipt"),
            java.util.Map.entry("setup.files", "studio.setup.zip"),
            java.util.Map.entry("setup.jdbc", "studio.setup.jdbcUrl"),
            java.util.Map.entry("setup.graph", "studio.setup.generateGraph"),
            java.util.Map.entry("graph.types", "studio.ontology.types"),
            java.util.Map.entry("graph.search", "studio.ontology.search"),
            java.util.Map.entry("graph.details", "studio.ontology.details"),
            java.util.Map.entry("inbox.queue", "studio.business.queue"),
            java.util.Map.entry("inbox.open", "studio.business.start"),
            java.util.Map.entry("design.entities", "studio.design.entities"),
            java.util.Map.entry("design.add", "studio.design.add"),
            java.util.Map.entry("diagnostics.editor", "studio.config.editor"),
            java.util.Map.entry("automation.menu", "studio.nav.automation"));

    private StudioTaskHints() {}

    static Topic topic(String request, String view) {
        String goal = request.toLowerCase(Locale.ROOT);
        if (goal.contains("回执") || goal.contains("receipt")) return Topic.RECEIPT;
        if (goal.contains("常规") || goal.contains("jdbc") || goal.contains("database settings")) return Topic.SETUP;
        if (goal.contains("导入") || goal.contains("import") || goal.contains("资料")) return Topic.IMPORT;
        if (goal.contains("自动化") || goal.contains("automation")) return Topic.AUTOMATION;
        if (goal.contains("待办") || goal.contains("queue") || goal.contains("inbox")) return Topic.INBOX;
        if (goal.contains("诊断") || goal.contains("sparql") || goal.contains("diagnostics")) return Topic.DIAGNOSTICS;
        if (goal.contains("设计") || goal.contains("建模") || goal.contains("design")) return Topic.DESIGN;
        if (goal.contains("action") || goal.contains("动作") || goal.contains("审批")) return Topic.ACTION;
        if (goal.contains("本体") || goal.contains("graph") || goal.contains("图谱")) return Topic.GRAPH;
        switch (view) {
            case "setup": return Topic.SETUP;
            case "ontology": return Topic.GRAPH;
            case "business": return Topic.INBOX;
            case "automation": return Topic.AUTOMATION;
            case "design": return Topic.DESIGN;
            case "workbench": return Topic.DIAGNOSTICS;
            default: return Topic.ASSISTANT;
        }
    }

    static List<Step> local(Topic topic, Locale locale) { return local(topic, locale, ""); }

    static List<Step> local(Topic topic, Locale locale, String request) {
        var words = ResourceBundle.getBundle("dyontop.studio.coach", locale);
        var local = new ArrayList<Step>();
        var quotation = java.util.regex.Pattern.compile("[「“]([^」”\\p{Cntrl}]{1,180})[」”]").matcher(request);
        String note = quotation.find() ? quotation.group(1).strip() : "";
        for (String key : topic.targets) {
            String description = words.getString(key + ".text");
            if (local.isEmpty() && !note.isBlank()) description += "\n" + words.getString("note") + " · " + note;
            local.add(new Step(TARGETS.get(key), words.getString(key + ".title"), description));
        }
        return local;
    }

    static List<Step> generate(Topic topic, Locale locale, String goal, StudioAiCli.Provider provider, String executable) throws Exception {
        var local = local(topic, locale, goal);
        var command = StudioAiCli.find(provider, executable);
        if (command.isEmpty()) return local;
        var targets = new ArrayList<String>();
        for (int i = 0; i < topic.targets.size(); i++) {
            var step = local.get(i);
            targets.add(topic.targets.get(i) + " | " + step.title + " | " + step.instruction);
        }
        var answer = StudioAiCli.generate(provider, command,
                "Write an on-screen walkthrough for Dynamic Ontop Studio in " + locale.toLanguageTag()
                        + ". Select one to three listed targets. Describe their documented behavior and label user-supplied notes. "
                        + "Return a JSON object with schemaVersion 1 and steps, an array of objects with target and text. "
                        + "Each text must be one short sentence at most 180 characters.\n" + String.join("\n", targets)
                        + "\nUser goal:\n" + goal);
        var result = new ArrayList<Step>();
        var used = new java.util.HashSet<String>();
        var steps = answer.path("steps");
        if (answer.path("schemaVersion").asInt() != 1 || !steps.isArray() || steps.size() > 3) return local;
        for (var requested : steps) {
            String key = requested.path("target").asText();
            String sentence = requested.path("text").asText().strip();
            int index = topic.targets.indexOf(key);
            if (index < 0 || sentence.isBlank() || sentence.length() > 180
                    || sentence.chars().anyMatch(Character::isISOControl) || !used.add(key)) return local;
            var base = local.get(index);
            result.add(new Step(base.target, base.title, sentence));
        }
        return result.isEmpty() ? local : result;
    }
}

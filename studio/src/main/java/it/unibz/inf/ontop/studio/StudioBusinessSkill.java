package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** A project Agent Skill whose reusable part is a reference to one versioned business Action. */
final class StudioBusinessSkill {
    private static final String SHARED = ".agents/skills";
    private static final String CLAUDE = ".claude/skills";
    private static final Pattern ID = Pattern.compile("dyontop-business-[a-z0-9]+(?:-[a-z0-9]+)*-[a-f0-9]{12}");
    private static final String API_NAME = "[A-Za-z][A-Za-z0-9_-]{0,63}";
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    final String name;
    final String title;
    final String usage;
    final Binding action;
    private final Instant saved;

    static final class Binding {
        final String ontology;
        final String apiName;
        final String classIri;
        final String version;

        Binding(String ontology, String apiName, String classIri, String version) {
            if ((!ontology.isEmpty() && !ontology.matches(API_NAME)) || !apiName.matches(API_NAME)
                    || !version.matches("[A-Za-z0-9][A-Za-z0-9.+_-]{0,127}")
                    || !URI.create(text(classIri, 1024)).isAbsolute()) {
                throw new IllegalArgumentException("The skill requires a named, versioned Action and an object type.");
            }
            this.ontology = ontology;
            this.apiName = apiName;
            this.classIri = classIri.strip();
            this.version = version;
        }

        static Binding published(StudioProject project, JsonNode action) {
            return new Binding(project.ontology(), action.path("apiName").asText(),
                    action.path("targetClassIri").asText(project.classIri()), action.path("actionVersion").asText());
        }

        boolean belongsTo(String currentOntology) { return ontology.isEmpty() || ontology.equals(currentOntology); }

        boolean matches(JsonNode type) {
            return apiName.equals(type.path("apiName").asText()) && classIri.equals(type.path("targetClassIri").asText())
                    && version.equals(type.path("actionVersion").asText()) && !"CREATE".equals(type.path("targetMode").asText());
        }
    }

    private StudioBusinessSkill(String name, String title, String usage, Binding action, Instant saved) {
        this.name = name;
        this.title = text(title, 120);
        this.usage = text(usage, 300);
        this.action = action;
        this.saved = saved;
    }

    static StudioBusinessSkill prepare(String title, String usage, Binding action) {
        return new StudioBusinessSkill(name(action.apiName), title, usage, action, Instant.now());
    }

    ObjectNode save(Path directory, boolean claude) throws Exception {
        var root = StudioAgentProject.root(directory);
        byte[] source = markdown().getBytes(StandardCharsets.UTF_8);
        return StudioAgentProject.locked(root, () -> {
            var created = new ArrayList<Path>();
            try {
                if (claude) StudioAgentProject.create(root, file(CLAUDE), source, created);
                StudioAgentProject.create(root, file(SHARED), source, created);
                return JSON.createObjectNode().put("ok", true).set("skill", info());
            } catch (Exception failure) {
                StudioAgentProject.rollbackCreated(root, created, failure);
                throw failure;
            }
        });
    }

    static ObjectNode list(Path directory) throws IOException {
        var root = StudioAgentProject.root(directory);
        var folder = StudioAgentProject.local(root, SHARED);
        var result = JSON.createObjectNode().put("ok", true);
        var response = result.putArray("skills");
        if (!Files.exists(folder)) return result.put("invalid", 0);
        var skills = new ArrayList<StudioBusinessSkill>();
        int invalid = 0;
        try (var paths = Files.list(folder)) {
            for (var path : paths.filter(candidate -> ID.matcher(candidate.getFileName().toString()).matches())
                    .collect(Collectors.toList())) {
                try { skills.add(read(root, path.getFileName().toString())); }
                catch (IOException | IllegalArgumentException | DateTimeParseException malformed) { invalid++; }
            }
        }
        skills.stream().sorted(Comparator.comparing((StudioBusinessSkill skill) -> skill.saved).reversed()
                .thenComparing(skill -> skill.name)).map(StudioBusinessSkill::info).forEach(response::add);
        return result.put("invalid", invalid);
    }

    private static StudioBusinessSkill read(Path root, String name) throws IOException {
        String source = new String(StudioAgentProject.read(StudioAgentProject.local(root, file(SHARED, name)), 16 * 1024),
                StandardCharsets.UTF_8).replace("\r\n", "\n");
        int delimiter = source.indexOf("\n---\n", 4);
        if (!source.startsWith("---\n") || delimiter < 0) throw new IOException("Invalid project Skill frontmatter.");
        JsonNode header = YAML.readTree(source.substring(4, delimiter));
        if (header == null || !name.equals(header.path("name").asText()) || !header.path("description").isTextual()) {
            throw new IOException("The project Skill name or description is missing.");
        }
        JsonNode meta = header.path("metadata");
        if (!(meta instanceof ObjectNode) || !"dy-ontop".equals(meta.path("managed-by").asText())
                || !"1".equals(meta.path("schema-version").asText())) {
            throw new IOException("This Skill has no supported Dynamic Ontop Action reference.");
        }
        return fromInfo(((ObjectNode) meta).deepCopy().put("name", name));
    }

    static StudioBusinessSkill fromInfo(JsonNode fields) {
        String name = fields.path("name").asText();
        if (!ID.matcher(name).matches() || name.length() > 64) throw new IllegalArgumentException("Invalid Skill name.");
        var action = new Binding(fields.path("ontology").asText(), fields.path("action").asText(),
                fields.path("class-iri").asText(), fields.path("action-version").asText());
        return new StudioBusinessSkill(name, fields.path("title").asText(), fields.path("usage").asText(), action,
                Instant.parse(fields.path("saved-at").asText()));
    }

    private ObjectNode info() {
        return JSON.createObjectNode().put("name", name).put("title", title).put("usage", usage)
                .put("ontology", action.ontology).put("action", action.apiName).put("class-iri", action.classIri)
                .put("action-version", action.version).put("saved-at", saved.toString());
    }

    private String markdown() {
        var out = new StringBuilder("---\nname: ").append(name).append("\ndescription: ").append(quote(title + ". " + usage))
                .append("\nmetadata:\n  managed-by: dy-ontop\n  schema-version: \"1\"\n");
        info().without("name").fields().forEachRemaining(field -> out.append("  ").append(field.getKey()).append(": ")
                .append(quote(field.getValue().asText())).append('\n'));
        return out.append("---\n\n# Review a business Action\n\n")
                .append("1. Use this project's Dynamic Ontop workspace. Read the Action name, object class and expected version from the metadata.\n")
                .append("2. Check `dyontop workspace catalog` for the published ontology and Action version. If the Action is missing or the version differs, ask the user to check the publication.\n")
                .append("3. Find a fresh object of the saved class with `dyontop workspace objects`. Ask the user to choose if the target is ambiguous, then read it with `dyontop workspace object`.\n")
                .append("4. Use `dyontop workspace suggest` and `dyontop workspace preflight` with today's object and inputs. Explain any blockers.\n")
                .append("5. For writes, hand off to this Skill in Studio for review and confirmation. Show the execution receipt after a confirmed submit.\n")
                .toString();
    }

    private String file(String directory) { return file(directory, name); }
    private static String file(String directory, String name) { return directory + "/" + name + "/SKILL.md"; }

    private static String name(String action) {
        String slug = action.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        slug = slug.substring(0, Math.min(32, slug.length())).replaceAll("-+$", "");
        return "dyontop-business-" + slug + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static String text(String value, int limit) {
        String clean = value.strip();
        if (clean.isEmpty() || clean.length() > limit || clean.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("The skill needs a short title, usage and object type.");
        }
        return clean;
    }

    private static String quote(String value) { return JSON.getNodeFactory().textNode(value).toString(); }
}

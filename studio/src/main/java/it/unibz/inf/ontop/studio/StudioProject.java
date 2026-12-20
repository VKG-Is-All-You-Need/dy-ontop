package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.util.Properties;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** The saved selection and the credentials for the current desktop session. */
final class StudioProject {
    private static final String INITIALIZATION_SCRIPT = "jdbc.initScript";
    private static final Pattern SECRET_IN_URL = Pattern.compile(
            "[?&;](?:password|pwd|sslpassword)=|//[^/?#;]*@", Pattern.CASE_INSENSITIVE);
    private final ObjectNode workspace;
    private final ObjectNode settings;
    private final String token;

    StudioProject(ObjectNode workspace, ObjectNode settings, String token) {
        var draft = StudioWorkspace.read(workspace);
        if (!draft.has("mapping") || jdbc(draft.get("jdbc")).getProperty("jdbc.url", "").isBlank()) {
            throw new IllegalArgumentException("Choose a data connection and mapping for the business workspace");
        }
        this.settings = cleanSettings(settings);
        this.workspace = readWorkspace(workspace);
        this.workspace.set("business", this.settings);
        this.token = token == null ? "" : token.strip();
        if (!this.token.isEmpty() && !this.token.matches("[!-~]{1,512}")) {
            throw new IllegalArgumentException("Invalid Action service token");
        }
    }

    ObjectNode workspace() { return workspace.deepCopy(); }
    ObjectNode settings() { return settings.deepCopy(); }
    String token() { return token; }
    String name() { return settings.path("name").asText(); }
    String classIri() { return settings.path("classIri").asText(); }
    String objectLabel() { return settings.path("objectLabel").asText(); }
    String action() { return settings.path("action").asText(); }
    String actionName() { return action(); }
    String actionLabel() { return settings.path("actionLabel").asText(); }
    String ontology() { return settings.path("ontology").asText(); }
    String endpoint() { return settings.path("endpoint").asText(); }
    String titleProperty() { return settings.path("titleProperty").asText(); }
    boolean readOnly() { return settings.path("readOnly").asBoolean(); }

    static StudioProject readOnly(ObjectNode workspace, String name, String objectType) {
        var settings = JSON.createObjectNode().put("name", name).put("classIri", objectType).put("readOnly", true);
        return new StudioProject(workspace, settings, "");
    }

    StudioProject forObjectAction(String classIri, String objectLabel, String action, String actionLabel) {
        return new StudioProject(workspace, settings.deepCopy().put("classIri", classIri).put("objectLabel", objectLabel)
                .put("action", action).put("actionLabel", actionLabel), token);
    }

    StudioProject withOntology(String document) {
        var draft = workspace();
        draft.withObjectProperty("documents").put("ontology", document);
        return new StudioProject(draft, settings, token);
    }

    StudioProject withTitleProperty(String iri) {
        return new StudioProject(workspace, settings.deepCopy().put("titleProperty", iri), token);
    }

    boolean needsJdbcPassword() {
        return settings.path("jdbcPasswordRequired").asBoolean()
                && jdbc(workspace.path("documents").path("jdbc").asText()).getProperty("jdbc.password", "").isEmpty();
    }

    StudioProject withCredentials(String databasePassword, String actionToken) throws IOException {
        ObjectNode documents = workspace.deepCopy();
        if (databasePassword != null) {
            var properties = jdbc(documents.path("documents").path("jdbc").asText());
            properties.setProperty("jdbc.password", databasePassword);
            documents.withObjectProperty("documents").put("jdbc", store(properties));
        }
        return new StudioProject(documents, settings, actionToken);
    }

    static ObjectNode cleanSettings(JsonNode input) {
        if (input == null || !input.isObject()) throw new IllegalArgumentException("Invalid business workspace settings");
        if (input.has("schemaVersion") && (!input.path("schemaVersion").isIntegralNumber()
                || input.path("schemaVersion").asInt() != 1)) {
            throw new IllegalArgumentException("Unsupported business workspace version");
        }
        String targetClass = iri(text(input, "classIri", 1024), false);
        boolean readOnly = input.path("readOnly").asBoolean(false);
        String action = readOnly ? "" : apiName(input, "action");
        String ontology = readOnly ? "" : apiName(input, "ontology");
        var endpoint = readOnly ? "" : StudioActions.checkedEndpoint(text(input, "endpoint", 1024)).toString();
        String property = iri(text(input, "titleProperty", 1024), true);
        var cleaned = JSON.createObjectNode().put("schemaVersion", 1)
                .put("name", fallback(text(input, "name", 120), readOnly ? displayName(targetClass) : ontology))
                .put("classIri", targetClass)
                .put("objectLabel", fallback(text(input, "objectLabel", 120), displayName(targetClass)))
                .put("action", action).put("actionLabel", fallback(text(input, "actionLabel", 120), displayName(action)))
                .put("ontology", ontology).put("endpoint", endpoint).put("titleProperty", property)
                .put("jdbcPasswordRequired", input.path("jdbcPasswordRequired").asBoolean(false));
        if (readOnly) cleaned.put("readOnly", true);
        return cleaned;
    }

    static String jdbcForArchive(String source, ObjectNode business) throws IOException {
        var properties = jdbc(source);
        String url = properties.getProperty("jdbc.url", "");
        if (SECRET_IN_URL.matcher(url).find()) {
            throw new IllegalArgumentException("Put the database password in its own field before saving this workspace");
        }
        boolean hadScript = properties.remove(INITIALIZATION_SCRIPT) != null;
        String password = (String) properties.remove("jdbc.password");
        boolean hadPassword = password != null && !password.isEmpty();
        if (hadPassword) business.put("jdbcPasswordRequired", true);
        return hadScript || hadPassword ? store(properties) : source;
    }

    static ObjectNode readWorkspace(ObjectNode input) {
        var workspace = input.deepCopy();
        workspace.remove("localExample");
        if (workspace.path("documents") instanceof ObjectNode) {
            var documents = (ObjectNode) workspace.path("documents");
            var properties = jdbc(documents.path("jdbc").asText());
            // Business discovery and reads must not run an imported workspace's initialization SQL.
            if (properties.remove(INITIALIZATION_SCRIPT) != null) {
                try {
                    documents.put("jdbc", store(properties));
                } catch (IOException e) {
                    throw new IllegalArgumentException("Could not prepare the business connection settings", e);
                }
            }
        }
        return workspace;
    }

    private static Properties jdbc(String source) {
        var properties = new Properties();
        try (var reader = new StringReader(source)) {
            properties.load(reader);
            return properties;
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read the database connection settings", e);
        }
    }

    private static String store(Properties properties) throws IOException {
        var output = new StringWriter();
        properties.store(output, null);
        return output.toString();
    }

    private static String text(JsonNode input, String key, int limit) {
        var value = input.path(key);
        if (value.isMissingNode() || value.isNull()) return "";
        if (!value.isTextual() || value.asText().length() > limit || value.asText().chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid business workspace field " + key);
        }
        return value.asText().strip();
    }

    private static String apiName(JsonNode input, String key) {
        String value = text(input, key, 64);
        if (!value.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Choose a published ontology and Action");
        }
        return value;
    }

    private static String iri(String value, boolean optional) {
        if (optional && value.isEmpty()) return value;
        try {
            if (URI.create(value).isAbsolute() && !value.matches(".*[<>\"{}|^`\\\\].*")) return value;
        } catch (IllegalArgumentException ignored) {
            // Report a business setting error without echoing the imported value.
        }
        throw new IllegalArgumentException("Choose an absolute ontology class or property IRI");
    }

    private static String fallback(String value, String defaultValue) { return value.isEmpty() ? defaultValue : value; }

    private static String displayName(String value) {
        int split = Math.max(Math.max(value.lastIndexOf('/'), value.lastIndexOf('#')), value.lastIndexOf(':'));
        var part = split + 1 < value.length() ? value.substring(split + 1) : value;
        return part.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').replace('-', ' ');
    }
}

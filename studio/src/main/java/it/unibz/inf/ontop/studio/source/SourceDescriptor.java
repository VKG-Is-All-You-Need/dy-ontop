package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Declarative, secret-free descriptor for a registered or auto-discovered data source. */
public final class SourceDescriptor {
    public static final class SecretRef {
        private final String kind;
        private final String alias;

        public SecretRef(String kind, String alias) {
            if (kind == null || !("session".equals(kind) || "env".equals(kind) || "profile".equals(kind))) {
                throw new IllegalArgumentException("secretRef.kind must be session, env or profile.");
            }
            if (alias == null || !alias.matches("[A-Za-z0-9._-]{1,64}")) {
                throw new IllegalArgumentException("secretRef.alias must be a safe symbolic identifier.");
            }
            this.kind = kind;
            this.alias = alias;
        }

        public String kind() { return kind; }
        public String alias() { return alias; }

        public ObjectNode toJson(ObjectMapper mapper) {
            return mapper.createObjectNode().put("kind", kind).put("alias", alias);
        }

        public static SecretRef fromJson(JsonNode node) {
            if (node == null || node.isNull() || node.isMissingNode()) return null;
            if (!node.isObject()) {
                throw new IllegalArgumentException("secretRef must be an object with kind and alias.");
            }
            return new SecretRef(node.path("kind").asText(""), node.path("alias").asText(""));
        }
    }

    private final String id;
    private final String label;
    private final SourceKind kind;
    private final String adapter;
    private final boolean enabled;
    private final boolean autoDiscovered;
    private final boolean pushdownCapable;
    private final String origin;
    private final ObjectNode config;
    private final SecretRef secretRef;
    private final String status;

    public SourceDescriptor(String id, String label, SourceKind kind, String adapter,
                            boolean enabled, boolean autoDiscovered, boolean pushdownCapable,
                            String origin, ObjectNode config, SecretRef secretRef, String status) {
        if (id == null || !id.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("Invalid source id.");
        }
        if (label == null || label.isBlank() || label.length() > 160) {
            throw new IllegalArgumentException("Provide a source label up to 160 characters.");
        }
        if (kind == null) {
            throw new IllegalArgumentException("Provide a source category.");
        }
        if (adapter == null || adapter.isBlank() || !adapter.matches("[a-z0-9-]{2,48}")) {
            throw new IllegalArgumentException("Invalid source adapter identifier.");
        }
        this.id = id;
        this.label = label.strip();
        this.kind = kind;
        this.adapter = adapter;
        this.enabled = enabled;
        this.autoDiscovered = autoDiscovered;
        this.pushdownCapable = pushdownCapable;
        this.origin = origin == null || origin.isBlank() ? "manifest" : origin;
        this.config = config == null ? new ObjectMapper().createObjectNode() : config.deepCopy();
        this.secretRef = secretRef;
        this.status = status == null || status.isBlank() ? "untested" : status;
    }

    public String id() { return id; }
    public String label() { return label; }
    public SourceKind kind() { return kind; }
    public String adapter() { return adapter; }
    public boolean enabled() { return enabled; }
    public boolean autoDiscovered() { return autoDiscovered; }
    public boolean pushdownCapable() { return pushdownCapable; }
    public String origin() { return origin; }
    public ObjectNode config() { return config.deepCopy(); }
    public SecretRef secretRef() { return secretRef; }
    public String status() { return status; }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode()
                .put("id", id)
                .put("label", label)
                .put("category", kind.wireId())
                .put("adapter", adapter)
                .put("enabled", enabled)
                .put("autoDiscovered", autoDiscovered)
                .put("pushdownCapable", pushdownCapable)
                .put("origin", origin)
                .put("status", status);
        node.set("config", config.deepCopy());
        if (secretRef != null) {
            node.set("secretRef", secretRef.toJson(mapper));
        } else {
            node.putNull("secretRef");
        }
        return node;
    }

    public ObjectNode toManifestJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode()
                .put("id", id)
                .put("label", label)
                .put("category", kind.wireId())
                .put("adapter", adapter)
                .put("enabled", enabled)
                .put("status", status);
        node.set("config", config.deepCopy());
        if (secretRef != null) {
            node.set("secretRef", secretRef.toJson(mapper));
        } else {
            node.putNull("secretRef");
        }
        return node;
    }
}

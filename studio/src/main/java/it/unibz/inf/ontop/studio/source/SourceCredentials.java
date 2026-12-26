package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Session-scoped credential supplied exclusively via subprocess environment variables. */
public final class SourceCredentials {
    private static final SourceCredentials EMPTY = new SourceCredentials("", "");

    private final String secret;
    private final String resolvedFrom;

    public SourceCredentials(String secret, String resolvedFrom) {
        this.secret = secret == null ? "" : secret;
        this.resolvedFrom = resolvedFrom == null ? "" : resolvedFrom;
    }

    public static SourceCredentials empty() { return EMPTY; }

    public String secret() { return secret; }
    public boolean present() { return !secret.isEmpty(); }
    public String resolvedFrom() { return resolvedFrom; }

    public static SourceCredentials fromEnvironment(SourceDescriptor descriptor) {
        String direct = System.getenv("DYONTOP_SOURCE_SECRET");
        if (direct != null && !direct.isEmpty()) {
            return new SourceCredentials(direct, "session");
        }
        if (descriptor != null && descriptor.kind() == SourceKind.VKG_RELATIONAL) {
            String jdbc = System.getenv("DYONTOP_JDBC_PASSWORD");
            if (jdbc != null && !jdbc.isEmpty()) {
                return new SourceCredentials(jdbc, "session");
            }
        }
        if (descriptor != null && descriptor.kind() == SourceKind.EXTERNAL_KG) {
            String graph = System.getenv("DYONTOP_GRAPH_PASSWORD");
            if (graph != null && !graph.isEmpty()) {
                return new SourceCredentials(graph, "session");
            }
        }
        return EMPTY;
    }

    /** Utility for building safe metadata without ever exposing the raw secret. */
    public ObjectNode statusMetadata(ObjectMapper mapper) {
        return mapper.createObjectNode()
                .put("credentialSupplied", present())
                .put("credentialSource", resolvedFrom);
    }
}

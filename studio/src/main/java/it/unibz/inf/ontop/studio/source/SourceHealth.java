package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Connectivity and readiness report produced by a connector probe. */
public final class SourceHealth {
    private final boolean ok;
    private final String status;
    private final long latencyMs;
    private final String summary;
    private final boolean pushdownCapable;
    private final ObjectNode metrics;

    public SourceHealth(boolean ok, String status, long latencyMs, String summary,
                        boolean pushdownCapable, ObjectNode metrics) {
        this.ok = ok;
        this.status = status;
        this.latencyMs = Math.max(0L, latencyMs);
        this.summary = summary == null ? "" : summary;
        this.pushdownCapable = pushdownCapable;
        this.metrics = metrics == null ? new ObjectMapper().createObjectNode() : metrics.deepCopy();
    }

    public boolean ok() { return ok; }
    public String status() { return status; }
    public long latencyMs() { return latencyMs; }
    public String summary() { return summary; }
    public boolean pushdownCapable() { return pushdownCapable; }
    public ObjectNode metrics() { return metrics.deepCopy(); }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode()
                .put("ok", ok)
                .put("status", status)
                .put("latencyMs", latencyMs)
                .put("summary", summary)
                .put("pushdownCapable", pushdownCapable);
        node.set("metrics", metrics.deepCopy());
        return node;
    }
}

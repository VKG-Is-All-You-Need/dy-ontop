package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Structured metadata and quality profile returned by a connector catalog call. */
public final class SourceCatalog {
    private final boolean ok;
    private final String sourceId;
    private final SourceKind kind;
    private final String adapter;
    private final boolean pushdownCapable;
    private final String summary;
    private final ArrayNode items;
    private final ObjectNode metrics;

    public SourceCatalog(boolean ok, String sourceId, SourceKind kind, String adapter,
                         boolean pushdownCapable, String summary, ArrayNode items, ObjectNode metrics) {
        ObjectMapper mapper = new ObjectMapper();
        this.ok = ok;
        this.sourceId = sourceId;
        this.kind = kind;
        this.adapter = adapter;
        this.pushdownCapable = pushdownCapable;
        this.summary = summary == null ? "" : summary;
        this.items = items == null ? mapper.createArrayNode() : items.deepCopy();
        this.metrics = metrics == null ? mapper.createObjectNode() : metrics.deepCopy();
    }

    public boolean ok() { return ok; }
    public String sourceId() { return sourceId; }
    public SourceKind kind() { return kind; }
    public String adapter() { return adapter; }
    public boolean pushdownCapable() { return pushdownCapable; }
    public String summary() { return summary; }
    public ArrayNode items() { return items.deepCopy(); }
    public ObjectNode metrics() { return metrics.deepCopy(); }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode()
                .put("ok", ok)
                .put("sourceId", sourceId)
                .put("category", kind.wireId())
                .put("adapter", adapter)
                .put("pushdownCapable", pushdownCapable)
                .put("summary", summary);
        node.set("items", items.deepCopy());
        node.set("metrics", metrics.deepCopy());
        return node;
    }
}

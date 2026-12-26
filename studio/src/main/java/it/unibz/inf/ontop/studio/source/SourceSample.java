package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/** Bounded read-only preview of records, RDF triples, or document evidence anchors. */
public final class SourceSample {
    private final boolean ok;
    private final String sourceId;
    private final SourceKind kind;
    private final List<String> columns;
    private final ArrayNode rows;
    private final long totalRows;
    private final boolean truncated;
    private final ArrayNode quality;

    public SourceSample(boolean ok, String sourceId, SourceKind kind, List<String> columns,
                        ArrayNode rows, long totalRows, boolean truncated, ArrayNode quality) {
        ObjectMapper mapper = new ObjectMapper();
        this.ok = ok;
        this.sourceId = sourceId;
        this.kind = kind;
        this.columns = columns == null ? List.of() : List.copyOf(columns);
        this.rows = rows == null ? mapper.createArrayNode() : rows.deepCopy();
        this.totalRows = totalRows;
        this.truncated = truncated;
        this.quality = quality == null ? mapper.createArrayNode() : quality.deepCopy();
    }

    public boolean ok() { return ok; }
    public String sourceId() { return sourceId; }
    public SourceKind kind() { return kind; }
    public List<String> columns() { return columns; }
    public ArrayNode rows() { return rows.deepCopy(); }
    public long totalRows() { return totalRows; }
    public boolean truncated() { return truncated; }
    public ArrayNode quality() { return quality.deepCopy(); }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode()
                .put("ok", ok)
                .put("sourceId", sourceId)
                .put("category", kind.wireId())
                .put("totalRows", totalRows)
                .put("truncated", truncated);
        ArrayNode colArray = node.putArray("columns");
        for (String col : columns) {
            colArray.add(col);
        }
        node.set("rows", rows.deepCopy());
        node.set("quality", quality.deepCopy());
        return node;
    }
}

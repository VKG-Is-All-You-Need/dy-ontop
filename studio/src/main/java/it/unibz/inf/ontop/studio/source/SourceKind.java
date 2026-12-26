package it.unibz.inf.ontop.studio.source;

import java.util.Locale;

/** Canonical classification of data sources supported by Dynamic Ontop Studio. */
public enum SourceKind {
    VKG_RELATIONAL("vkg-jdbc", "VKG relational", "VKG 关系虚拟源"),
    DUCKDB_STRUCTURED("structured-file", "Structured file", "结构化文件 (DuckDB)"),
    EXTERNAL_KG("kg-source", "KG source", "KG 图谱源"),
    UNSTRUCTURED_CORPUS("unstructured-doc", "Unstructured corpus", "非结构化文档集");

    private final String wireId;
    private final String labelEn;
    private final String labelZh;

    SourceKind(String wireId, String labelEn, String labelZh) {
        this.wireId = wireId;
        this.labelEn = labelEn;
        this.labelZh = labelZh;
    }

    public String wireId() { return wireId; }
    public String labelEn() { return labelEn; }
    public String labelZh() { return labelZh; }

    public static SourceKind parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Supply a source category.");
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        for (SourceKind kind : values()) {
            if (kind.wireId.equals(normalized) || kind.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("Unsupported source category: " + raw);
    }
}

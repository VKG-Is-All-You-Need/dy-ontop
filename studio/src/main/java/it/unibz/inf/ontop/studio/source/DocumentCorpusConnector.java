package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Connector for unstructured document evidence corpora (PDF, DOCX, DOC, Markdown, TXT). */
public final class DocumentCorpusConnector implements DataSourceConnector {
    private static final int MAX_DOC_BYTES = 16 * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;
    private static final int EXCERPT_CHARS = 240;

    @Override public String adapterId() { return "document-text"; }
    @Override public SourceKind kind() { return SourceKind.UNSTRUCTURED_CORPUS; }
    @Override public boolean supportsAdapter(String adapter) { return "document-text".equals(adapter); }

    @Override
    public void validateConfig(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        resolveSafeFile(projectRoot, descriptor);
    }

    @Override
    public SourceHealth probe(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        long start = System.currentTimeMillis();
        ParsedDoc doc = parse(projectRoot, descriptor);
        ObjectNode metrics = mapper.createObjectNode()
                .put("sectionCount", doc.sections.size())
                .put("totalChars", doc.totalChars)
                .put("sha256", doc.sha256)
                .put("fileBytes", doc.bytes);
        return new SourceHealth(true, "ready", System.currentTimeMillis() - start,
                "Extracted " + doc.sections.size() + " anchored section(s).", false, metrics);
    }

    @Override
    public SourceCatalog catalog(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        ParsedDoc doc = parse(projectRoot, descriptor);
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < Math.min(doc.sections.size(), 100); i++) {
            Map.Entry<String, String> sec = doc.sections.get(i);
            String excerpt = sec.getValue().length() > EXCERPT_CHARS
                    ? sec.getValue().substring(0, EXCERPT_CHARS) + "…"
                    : sec.getValue();
            items.addObject()
                    .put("location", sec.getKey())
                    .put("chars", sec.getValue().length())
                    .put("excerpt", excerpt);
        }
        ObjectNode metrics = mapper.createObjectNode()
                .put("sectionCount", doc.sections.size())
                .put("totalChars", doc.totalChars)
                .put("sha256", doc.sha256)
                .put("fileBytes", doc.bytes);
        return new SourceCatalog(true, descriptor.id(), kind(), adapterId(), false,
                doc.sections.size() + " anchored section(s), " + doc.totalChars + " chars.", items, metrics);
    }

    @Override
    public SourceSample sample(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials,
                               String itemName, int limit) throws Exception {
        ObjectMapper mapper = StudioSourceSupport.json();
        ParsedDoc doc = parse(projectRoot, descriptor);
        ArrayNode rows = mapper.createArrayNode();
        ArrayNode quality = mapper.createArrayNode();
        int count = Math.min(doc.sections.size(), limit);
        for (int i = 0; i < count; i++) {
            Map.Entry<String, String> sec = doc.sections.get(i);
            String excerpt = sec.getValue().length() > 360
                    ? sec.getValue().substring(0, 360) + "…"
                    : sec.getValue();
            rows.addArray().add(sec.getKey()).add(excerpt).add(String.valueOf(sec.getValue().length()));
            quality.addObject().put("location", sec.getKey()).put("chars", sec.getValue().length());
        }
        return new SourceSample(true, descriptor.id(), kind(),
                List.of("location", "excerpt", "chars"), rows, doc.sections.size(),
                doc.sections.size() > count, quality);
    }

    private static final class ParsedDoc {
        final String sha256;
        final long bytes;
        final int totalChars;
        final List<Map.Entry<String, String>> sections;

        ParsedDoc(String sha256, long bytes, int totalChars, List<Map.Entry<String, String>> sections) {
            this.sha256 = sha256;
            this.bytes = bytes;
            this.totalChars = totalChars;
            this.sections = sections;
        }
    }

    private static Path resolveSafeFile(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        String relPath = descriptor.config().path("path").asText("");
        if (relPath.isBlank()) {
            throw new IllegalArgumentException("Provide a project-relative document path.");
        }
        Path file = StudioSourceSupport.projectLocalFile(projectRoot, relPath);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Document file not found: " + relPath);
        }
        return file;
    }

    private static ParsedDoc parse(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        Path file = resolveSafeFile(projectRoot, descriptor);
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String format = descriptor.config().path("format").asText("");
        if (format.isBlank()) {
            int dot = name.lastIndexOf('.');
            format = dot >= 0 ? name.substring(dot + 1) : "txt";
        }
        format = format.toLowerCase(Locale.ROOT);
        boolean binaryDoc = "pdf".equals(format) || "docx".equals(format) || "doc".equals(format);
        byte[] content = StudioSourceSupport.readProjectBytes(file, binaryDoc ? MAX_DOC_BYTES : MAX_TEXT_BYTES);
        String sha256 = hexSha256(content);
        List<Map.Entry<String, String>> sections = binaryDoc
                ? StudioSourceSupport.readDocumentSections(format, content)
                : splitTextSections(new String(content, StandardCharsets.UTF_8), "md".equals(format));
        int totalChars = 0;
        for (Map.Entry<String, String> sec : sections) {
            totalChars += sec.getValue().length();
        }
        return new ParsedDoc(sha256, content.length, totalChars, sections);
    }

    private static List<Map.Entry<String, String>> splitTextSections(String content, boolean markdown) {
        String[] lines = content.split("\\R", -1);
        List<Map.Entry<String, String>> out = new ArrayList<>();
        StringBuilder block = new StringBuilder();
        int start = 0;
        for (int i = 0; i <= lines.length; i++) {
            boolean heading = i < lines.length && markdown && lines[i].matches("^#{1,6}\\s+.*");
            if (block.length() > 0 && (i == lines.length || lines[i].isBlank() || heading)) {
                out.add(Map.entry("Lines " + (start + 1) + "-" + i, block.toString().stripTrailing()));
                block.setLength(0);
            }
            if (i < lines.length && !lines[i].isBlank()) {
                if (block.length() == 0) start = i;
                block.append(lines[i]).append('\n');
            }
        }
        return out;
    }

    private static String hexSha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}

package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Project notes. Only note names, never filesystem paths, can be used as link targets. */
final class StudioWiki {
    private static final String WIKI = ".dyontop/wiki";
    private static final int MAX_NOTES = 128;
    private static final int MAX_BYTES = 16 * 1024;
    private static final Pattern INVALID_NAME = Pattern.compile("[/\\\\:*?\"<>|#\\[\\]\\p{C}]");
    private static final Pattern DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(?:\\..*)?");
    private static final Parser MARKDOWN = Parser.builder().build();

    private StudioWiki() {}

    static ObjectNode list(Path project) throws Exception {
        var result = JSON.createObjectNode().put("ok", true);
        var notes = result.putArray("notes");
        index(StudioAgentProject.root(project)).values().forEach(note -> notes.addObject().put("title", note.title));
        return result;
    }

    static ObjectNode read(Path project, String name) throws Exception {
        var notes = index(StudioAgentProject.root(project));
        String key = key(name);
        var note = notes.get(key);
        if (note == null) return JSON.createObjectNode().put("ok", false).put("message", "Wiki note not found.");
        var result = JSON.createObjectNode().put("ok", true).put("title", note.title)
                .put("markdown", note.markdown).put("revision", note.revision);
        var outgoing = result.putArray("links");
        references(note.markdown).forEach(link -> {
            var target = notes.get(key(link.target));
            outgoing.addObject().put("title", target == null ? link.target : target.title)
                    .put("label", link.label).put("exists", target != null);
        });
        var backlinks = result.putArray("backlinks");
        notes.forEach((id, candidate) -> {
            if (!id.equals(key) && references(candidate.markdown).stream().anyMatch(link -> key(link.target).equals(key))) {
                backlinks.add(candidate.title);
            }
        });
        return result;
    }

    static ObjectNode save(Path project, String name, String markdown, String revision) throws Exception {
        Path root = StudioAgentProject.root(project);
        String title = title(name);
        String key = key(title);
        byte[] data = ("# " + title + "\n\n" + markdown).getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_BYTES) throw new IllegalArgumentException("A Wiki note can contain up to 16 KiB.");
        return StudioAgentProject.locked(root, () -> {
            var notes = index(root);
            var existing = notes.get(key);
            if (!(existing == null ? "new" : existing.revision).equals(revision)) {
                throw new IllegalArgumentException("The Wiki note changed. Reopen it before saving.");
            }
            if (existing == null && notes.size() >= MAX_NOTES) throw new IllegalArgumentException("This Wiki is full.");
            StudioAgentProject.ensureDirectory(root, WIKI);
            Path output = StudioAgentProject.local(root, WIKI + "/" + key + ".md");
            var temporary = Files.createTempFile(output.getParent(), ".note-", ".tmp");
            try {
                Files.write(temporary, data);
                if (existing == null) Files.move(temporary, output);
                else Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            return JSON.createObjectNode().put("ok", true).put("title", title).put("revision", StudioAgentProject.digest(data));
        });
    }

    static List<Reference> references(String markdown) {
        var links = new LinkedHashMap<String, Reference>();
        MARKDOWN.parse(markdown).accept(new AbstractVisitor() {
            @Override public void visit(Link link) { /* Wiki links are in prose, not inside Markdown links. */ }
            @Override public void visit(Image image) { /* Skip image labels. */ }
            @Override public void visit(Text text) { addReferences(text.getLiteral(), links); }
        });
        return List.copyOf(links.values());
    }

    // Port of Orca's parseMarkdownDocLink and splitMarkdownDocLinkText (MIT, 5052fabc).
    private static void addReferences(String text, Map<String, Reference> links) {
        for (int from = 0; from < text.length(); ) {
            int start = text.indexOf("[[", from);
            if (start < 0) return;
            int end = text.indexOf("]]", start + 2);
            if (end < 0) return;
            from = end + 2;
            String body = text.substring(start + 2, end);
            if (body.contains("[") || body.contains("]") || body.contains("\n") || body.contains("\r")) continue;
            int separator = body.indexOf('|');
            String target = (separator < 0 ? body : body.substring(0, separator)).strip();
            String label = separator < 0 ? target : body.substring(separator + 1).strip();
            if (!label.isEmpty() && valid(target)) links.putIfAbsent(key(target), new Reference(title(target), label));
        }
    }

    private static Map<String, Note> index(Path root) throws Exception {
        var notes = new TreeMap<String, Note>();
        Path directory = StudioAgentProject.local(root, WIKI);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return notes;
        try (var files = Files.newDirectoryStream(directory, "*.md")) {
            for (Path file : files) {
                String filename = file.getFileName().toString();
                String key = filename.substring(0, filename.length() - 3);
                if (!valid(key) || !key(key).equals(key) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                if (notes.size() >= MAX_NOTES) throw new IOException("This Wiki exceeds its note limit.");
                byte[] data = StudioAgentProject.read(StudioAgentProject.local(root, WIKI + "/" + filename), MAX_BYTES);
                String markdown = new String(data, StandardCharsets.UTF_8);
                String title = key;
                int end = markdown.indexOf("\n\n");
                if (markdown.startsWith("# ") && end > 2) {
                    String heading = markdown.substring(2, end).strip();
                    if (valid(heading) && key(heading).equals(key)) {
                        title = heading;
                        markdown = markdown.substring(end + 2);
                    }
                }
                notes.put(key, new Note(title, markdown, StudioAgentProject.digest(data)));
            }
        }
        return notes;
    }

    private static boolean valid(String value) {
        return !value.isBlank() && value.length() <= 72 && value.toLowerCase(Locale.ROOT).length() <= 72
                && !value.startsWith(".") && !value.endsWith(".")
                && !INVALID_NAME.matcher(value).find() && !DEVICE.matcher(value).matches();
    }

    private static String title(String value) {
        String normalized = Normalizer.normalize(value.strip(), Normalizer.Form.NFC);
        if (!valid(normalized)) throw new IllegalArgumentException("Choose a note title of 1 to 72 characters without path symbols.");
        return normalized;
    }

    private static String key(String value) { return Normalizer.normalize(title(value).toLowerCase(Locale.ROOT), Normalizer.Form.NFC); }

    static final class Reference {
        final String target;
        final String label;

        Reference(String target, String label) { this.target = target; this.label = label; }
    }

    private static final class Note {
        final String title;
        final String markdown;
        final String revision;

        Note(String title, String markdown, String revision) {
            this.title = title;
            this.markdown = markdown;
            this.revision = revision;
        }
    }
}

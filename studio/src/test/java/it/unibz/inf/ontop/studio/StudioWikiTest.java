package it.unibz.inf.ontop.studio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;

import static org.junit.Assert.*;

public class StudioWikiTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void linksFollowUnicodeNamesAndUseMarkdownProse() throws Exception {
        var project = temporary.newFolder().toPath();
        StudioWiki.save(project, "Café", "Contact room services.", "new");
        StudioWiki.save(project, "业务手册", "[[Cafe\u0301|接待处]] and [[Missing]]\n\n"
                + "`[[Inline code]]` and [ordinary link [[Ignored]]](https://example.org)\n\n"
                + "```text\n[[Code block]]\n```", "new");
        var guide = StudioWiki.read(project, "业务手册");
        var links = guide.path("links");
        assertEquals(2, links.size());
        assertEquals("Café", links.get(0).path("title").asText());
        assertEquals("接待处", links.get(0).path("label").asText());
        assertTrue(links.get(0).path("exists").asBoolean());
        assertFalse(links.get(1).path("exists").asBoolean());
        assertEquals("业务手册", StudioWiki.read(project, "CAFÉ").path("backlinks").get(0).asText());
        assertEquals(2, StudioWiki.list(project).path("notes").size());
    }

    @Test public void updatesRequireLatestRevisionAndStayInProject() throws Exception {
        var project = temporary.newFolder().toPath();
        var other = temporary.newFolder().toPath();
        String old = StudioWiki.save(project, "Shipping", "[[A]]", "new").path("revision").asText();
        StudioWiki.save(project, "Shipping", "[[B]]", old);
        assertThrows(IllegalArgumentException.class, () -> StudioWiki.save(project, "SHIPPING", "old", old));
        assertThrows(IllegalArgumentException.class, () -> StudioWiki.save(project, "Shipping", "duplicate", "new"));
        assertThrows(IllegalArgumentException.class, () -> StudioWiki.save(project, "../Warehouse", "escape", "new"));
        assertThrows(IllegalArgumentException.class, () -> StudioWiki.save(project, "CON.txt", "device", "new"));
        assertEquals("[[B]]", StudioWiki.read(project, "Shipping").path("markdown").asText());
        assertFalse(StudioWiki.read(other, "Shipping").path("ok").asBoolean());
        assertFalse(Files.exists(other.resolve(".dyontop")));
    }
}

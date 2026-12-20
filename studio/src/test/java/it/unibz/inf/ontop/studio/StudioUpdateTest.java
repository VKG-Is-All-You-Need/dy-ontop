package it.unibz.inf.ontop.studio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.UTF_8;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static org.junit.Assert.*;

public class StudioUpdateTest {
    private static final String CHANNEL = "dyontop-studio-v0.1.0-preview.";
    private static final String SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void selectsTheLatestPublishedAndVerifiedAssetForTheInstalledPlatform() throws Exception {
        var feed = JSON.createArrayNode();
        release(feed, 12, "windows-x64.zip", false, true);
        release(feed, 10, "macos-arm64.zip", false, true);
        release(feed, 16, "macos-arm64.zip", true, true);
        release(feed, 14, "macos-arm64.zip", false, false);
        release(feed, 11, "macos-arm64.zip", false, true);
        release(feed, 13, "macos-x64.zip", false, true);
        release(feed, 12, "windows-x64.msi", false, true);
        release(feed, 9, "windows-x64.zip", false, true);

        assertEquals(CHANNEL + "11", StudioUpdate.choose(feed, CHANNEL + "9", "macos-arm64", "portable").tag);
        assertEquals(CHANNEL + "12-windows-x64.msi", StudioUpdate.choose(feed, CHANNEL + "9", "windows-x64", "msi").name);
        assertEquals(CHANNEL + "12-windows-x64.zip", StudioUpdate.choose(feed, CHANNEL + "9", "windows-x64", "portable").name);
        assertNull(StudioUpdate.choose(feed, CHANNEL + "11", "macos-arm64", "portable"));
    }

    private static void release(com.fasterxml.jackson.databind.node.ArrayNode feed, int number, String platform,
                                boolean draft, boolean verified) {
        String tag = CHANNEL + number;
        feed.addObject().put("tag_name", tag).put("draft", draft).put("prerelease", true).putArray("assets")
                .addObject().put("name", tag + "-" + platform).put("state", "uploaded")
                .put("size", 3).put("digest", verified ? "sha256:" + SHA : "");
    }

    @Test public void enforcesThePublishedSizeAndDigestBeforeInstallation() throws Exception {
        Path directory = folder.newFolder().toPath();
        var candidate = new StudioUpdate.Candidate(CHANNEL + "12", "studio.zip", SHA, 3);
        Path accepted = directory.resolve("verified.zip");
        StudioUpdate.receive(new ByteArrayInputStream("abc".getBytes(UTF_8)), accepted, candidate);
        assertEquals("abc", Files.readString(accepted));
        assertThrows(IOException.class, () -> StudioUpdate.receive(new ByteArrayInputStream("abd".getBytes(UTF_8)),
                directory.resolve("altered.zip"), candidate));
        assertThrows(IOException.class, () -> StudioUpdate.receive(new ByteArrayInputStream("abcde".getBytes(UTF_8)),
                directory.resolve("oversized.zip"), candidate));
    }

    @Test public void changesTheApplicationBundleAndRetainsThePreviousCopyAndUserData() throws Exception {
        Path directory = folder.newFolder().toPath();
        Path app = Files.createDirectory(directory.resolve("Dy-Ontop Studio"));
        Files.writeString(app.resolve("version"), "previous");
        Files.writeString(app.resolve("user-export"), "keep");
        Path data = Files.writeString(directory.resolve("workspace.zip"), "workspace contents");
        Path next = Files.createDirectory(directory.resolve("prepared"));
        Files.writeString(next.resolve("version"), "new");

        Path backup = StudioUpdateInstall.replaceImage(app, next);
        assertEquals("new", Files.readString(app.resolve("version")));
        assertEquals("previous", Files.readString(backup.resolve("version")));
        assertEquals("keep", Files.readString(backup.resolve("user-export")));
        assertEquals("workspace contents", Files.readString(data));
        assertFalse(Files.exists(next));
    }
}

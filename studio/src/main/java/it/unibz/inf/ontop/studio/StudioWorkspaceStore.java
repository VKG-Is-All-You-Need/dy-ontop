package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Atomically remembers the editor layout and existing portable, credential-free workspace archives. */
final class StudioWorkspaceStore {
    static final String FILENAME = "desktop-workspaces.zip";
    private static final String MANIFEST = "studio-workspaces.json";
    private static final String PROJECTS = "projects/";
    private static final int MAX_CATALOG_BYTES = 32 * StudioWorkspace.MAX_BYTES;
    private static final int MAX_LAYOUT_BYTES = 256 * 1024;

    private final Path catalogue;
    private final Map<UUID, byte[]> archives = new LinkedHashMap<>();

    StudioWorkspaceStore(Path applicationData) {
        catalogue = applicationData.resolve(FILENAME);
    }

    Path path() { return catalogue; }
    Set<UUID> savedWorkspaces() { return new LinkedHashSet<>(archives.keySet()); }

    ObjectNode load() throws IOException {
        if (!Files.exists(catalogue)) return JSON.createObjectNode();
        if (Files.size(catalogue) > MAX_CATALOG_BYTES) throw new IOException("The saved workspace catalogue is too large");
        var loaded = new LinkedHashMap<UUID, byte[]>();
        ObjectNode manifest = null;
        int remaining = MAX_CATALOG_BYTES;
        try (var zip = new ZipInputStream(Files.newInputStream(catalogue))) {
            ZipEntry entry;
            int entries = 0;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > 1024) throw new IOException("Too many saved workspaces");
                String name = entry.getName();
                int lengthLimit = name.equals(MANIFEST) ? MAX_LAYOUT_BYTES : StudioWorkspace.MAX_BYTES;
                byte[] bytes = zip.readNBytes(Math.min(remaining, lengthLimit) + 1);
                if (bytes.length > remaining || bytes.length > lengthLimit) throw new IOException("The saved workspace catalogue is too large");
                remaining -= bytes.length;
                if (MANIFEST.equals(name) && manifest == null) {
                    var json = JSON.readTree(bytes);
                    if (!json.isObject()) throw new IOException("Invalid workspace catalogue");
                    manifest = (ObjectNode) json;
                } else if (name.startsWith(PROJECTS) && name.endsWith(".zip")) {
                    UUID id = UUID.fromString(name.substring(PROJECTS.length(), name.length() - 4));
                    var workspace = StudioWorkspace.readArchive(bytes);
                    if (!workspace.has("business") || loaded.putIfAbsent(id, StudioWorkspace.read(workspace).archive()) != null) {
                        throw new IOException("Invalid saved workspace entry");
                    }
                } else {
                    throw new IOException("Unexpected file in the workspace catalogue");
                }
            }
        }
        if (manifest == null || manifest.path("schemaVersion").asInt() != 1) throw new IOException("Unsupported workspace catalogue");
        archives.clear();
        archives.putAll(loaded);
        return manifest;
    }

    ObjectNode workspace(UUID id) throws IOException {
        var archive = archives.get(id);
        return archive == null ? null : StudioWorkspace.readArchive(archive);
    }

    void saveProject(UUID id, byte[] bytes, StudioDockLayout layout, Map<UUID, Path> histories) throws IOException {
        byte[] old = archives.put(id, bytes);
        try {
            save(layout, histories);
        } catch (IOException | RuntimeException e) {
            if (old == null) archives.remove(id); else archives.put(id, old);
            throw e;
        }
    }

    void save(StudioDockLayout layout, Map<UUID, Path> histories) throws IOException {
        var manifest = JSON.createObjectNode().put("schemaVersion", 1);
        manifest.set("layout", layout.save());
        var projects = manifest.putObject("historyProjects");
        histories.forEach((id, path) -> projects.put(id.toString(), path.toString()));
        var ids = manifest.putArray("workspaceIds");
        var known = savedWorkspaces();
        known.addAll(layout.openWorkspaces());
        known.addAll(histories.keySet());
        known.forEach(id -> ids.add(id.toString()));
        byte[] state = JSON.writeValueAsBytes(manifest);
        long total = archives.values().stream().mapToLong(bytes -> bytes.length).sum() + state.length;
        if (total > MAX_CATALOG_BYTES || state.length > MAX_LAYOUT_BYTES) throw new IOException("The saved workspace catalogue is too large");

        Files.createDirectories(catalogue.getParent());
        Path staging = Files.createTempFile(catalogue.getParent(), ".desktop-workspaces-", ".zip");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(staging))) {
                write(zip, MANIFEST, state);
                for (var entry : archives.entrySet()) write(zip, PROJECTS + entry.getKey() + ".zip", entry.getValue());
            }
            if (Files.size(staging) > MAX_CATALOG_BYTES) throw new IOException("The saved workspace catalogue is too large");
            Files.move(staging, catalogue, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static void write(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }
}

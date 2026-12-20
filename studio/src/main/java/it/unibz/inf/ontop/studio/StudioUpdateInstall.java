package it.unibz.inf.ontop.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Runs from a temporary copy of the bundled runtime after Studio has saved and exited. */
public final class StudioUpdateInstall {
    static final String RESULT = "studio-update-result";

    private StudioUpdateInstall() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 8) throw new IllegalArgumentException("Expected a prepared Studio update.");
        long parent = Long.parseLong(args[0]);
        var studio = ProcessHandle.of(parent);
        if (studio.isPresent()) studio.get().onExit().get(2, TimeUnit.MINUTES);
        Path payload = Path.of(args[2]);
        Path root = Path.of(args[3]);
        Path launcher = Path.of(args[4]);
        Path result = Path.of(args[5]);
        Path directory = Path.of(args[6]);
        Path previous = null;
        try {
            switch (args[1]) {
                case "msi": installMsi(payload, root); break;
                case "portable": previous = replaceImage(root, payload); break;
                default: throw new IOException("Unsupported Studio package type.");
            }
            Files.writeString(result, "updated");
            launch(launcher, directory, args[7]);
        } catch (Exception failure) {
            failure.printStackTrace();
            if (previous != null) {
                Files.move(root, payload);
                Files.move(previous, root);
            }
            Files.writeString(result, "failed");
            launch(launcher, directory, args[7]);
            throw failure;
        } finally {
            if (args[1].equals("portable")) {
                if (!Files.exists(payload)) Files.deleteIfExists(payload.getParent());
            } else Files.deleteIfExists(payload);
        }
    }

    static Path replaceImage(Path current, Path next) throws IOException {
        if (!Files.isDirectory(current) || !Files.isDirectory(next) || next.startsWith(current)) {
            throw new IOException("The Studio applications must be in separate directories.");
        }
        Path backup = current.resolveSibling(".dyontop-previous-" + UUID.randomUUID());
        Files.move(current, backup);
        try {
            Files.move(next, current);
        } catch (IOException failure) {
            try { Files.move(backup, current); }
            catch (IOException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
        return backup;
    }

    private static void installMsi(Path file, Path root) throws IOException, InterruptedException {
        String installer = Path.of(System.getenv("SystemRoot"), "System32", "msiexec.exe").toString();
        var process = new ProcessBuilder(installer, "/i", file.toString(), "/passive", "/norestart",
                "INSTALLDIR=" + root).inheritIO().start();
        int status = process.waitFor();
        if (status != 0 && status != 3010) throw new IOException("Windows Installer returned " + status + ".");
    }

    private static void launch(Path launcher, Path directory, String actionPort) throws IOException {
        var cwd = Files.isDirectory(directory) ? directory : launcher.getParent();
        new ProcessBuilder(List.of(launcher.toString(), "--action-port", actionPort)).directory(cwd.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }
}

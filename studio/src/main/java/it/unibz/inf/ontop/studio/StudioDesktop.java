package it.unibz.inf.ontop.studio;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;

/** Launches the desktop workbench directly against the Studio runtime. */
public final class StudioDesktop {
    private StudioDesktop() {}

    public static void main(String[] args) throws Exception {
        int actionPort = 8090;
        Path applicationData = StudioMain.dataDirectory();
        var preferences = StudioPreferences.load(applicationData);
        Locale locale = preferences.locale();
        var workspaceFiles = new ArrayList<Path>();
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 == args.length) throw new IllegalArgumentException("Missing value for " + args[i]);
            switch (args[i]) {
                case "--action-port": actionPort = Integer.parseInt(args[i + 1]); break;
                case "--workspace": workspaceFiles.add(Path.of(args[i + 1])); break;
                case "--language": locale = Locale.forLanguageTag(args[i + 1]); break;
                default: throw new IllegalArgumentException("Unknown desktop option " + args[i]);
            }
        }
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("Dynamic Ontop Studio needs a graphical desktop session");
        }
        Locale.setDefault(locale);
        var text = new StudioText(locale);
        try {
            Path bundle = Path.of(StudioDesktop.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .getParent().getParent();
            System.setProperty("logback.configurationFile", bundle.resolve("log/logback.xml").toString());
            var workspace = StudioWorkspace.sample(bundle);
            var installed = updateInstallation(bundle);
            var runtime = new StudioRuntime(actionPort, workspace, System.getenv("DYONTOP_STUDIO_ACTION_TOKEN"),
                    bundle, applicationData);
            Runtime.getRuntime().addShutdownHook(new Thread(runtime::close, "studio-shutdown"));
            SwingUtilities.invokeLater(() -> {
                StudioLook.install(preferences.appearance);
                new StudioDesktopWindow(runtime, text, bundle.resolve("studio-icon.png"), workspaceFiles, preferences, installed).setVisible(true);
            });
        } catch (Exception e) {
            SwingUtilities.invokeAndWait(() -> JOptionPane.showMessageDialog(null, e.getMessage(),
                    text.get("app.title"), JOptionPane.ERROR_MESSAGE));
            System.exit(1);
        }
    }

    private static StudioUpdate updateInstallation(Path bundle) {
        try { return StudioUpdate.installed(bundle); }
        catch (java.io.IOException | IllegalArgumentException invalidMetadata) { return null; }
    }
}

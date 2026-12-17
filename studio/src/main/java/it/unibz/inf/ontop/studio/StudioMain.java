package it.unibz.inf.ontop.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

public final class StudioMain {
    private StudioMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && (args[0].equals("help") || Set.of("-h", "--help").contains(args[1]))) {
            System.out.println("dyontop studio [--port 8120] [--action-port 8090] [--workspace workspace.zip]\n"
                    + "Launch Studio on localhost. The Action port points to a running local dyontop action service.\n"
                    + "DYONTOP_STUDIO_ACTION_TOKEN optionally supplies the local Action token at startup.");
            return;
        }
        int port = 8120;
        int actionPort = 8090;
        Path workspaceFile = null;
        for (int i = 1; i < args.length; i += 2) {
            if (i + 1 == args.length) throw new IllegalArgumentException("Missing value for " + args[i]);
            switch (args[i]) {
                case "--port": port = port(args[i + 1], 0); break;
                case "--action-port": actionPort = port(args[i + 1], 1); break;
                case "--workspace": workspaceFile = Path.of(args[i + 1]); break;
                default: throw new IllegalArgumentException("Unknown Studio option " + args[i]);
            }
        }
        Path bundle = Path.of(System.getProperty("dyontop.home", "."));
        var workspace = workspaceFile == null ? StudioWorkspace.sample(bundle) : StudioWorkspace.openArchive(workspaceFile);
        var server = new StudioServer(port, actionPort, workspace.put("startupWorkspace", workspaceFile != null),
                System.getenv("DYONTOP_STUDIO_ACTION_TOKEN"));
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        server.start();
        System.out.printf("Dy-Ontop Studio http://127.0.0.1:%d/%n", server.port());
    }

    private static int port(String value, int min) {
        int port = Integer.parseInt(value);
        if (port < min || port > 65535) throw new IllegalArgumentException("Invalid port " + value);
        return port;
    }
}

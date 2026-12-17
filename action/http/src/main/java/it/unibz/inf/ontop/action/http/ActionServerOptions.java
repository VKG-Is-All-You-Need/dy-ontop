package it.unibz.inf.ontop.action.http;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

final class ActionServerOptions {
    private static final Map<String, String> SETTINGS = Map.of(
            "--host", "listen.host",
            "--port", "listen.port",
            "--db-url", "jdbc.url",
            "--db-user", "jdbc.user",
            "--pool-size", "jdbc.pool-size",
            "--workflows-file", "workflows.file",
            "--poll-interval-ms", "workflow.poll-interval-ms");

    final Path configuration;
    final boolean check;
    private final Map<String, String> overrides;

    private ActionServerOptions(Path configuration, boolean check, Map<String, String> overrides) {
        this.configuration = configuration;
        this.check = check;
        this.overrides = Map.copyOf(overrides);
    }

    static boolean requestsHelp(String[] args) {
        if (args.length == 1) return isHelp(args[0]);
        return args.length == 2 && ((args[0].equals("action") && isHelp(args[1]))
                || (args[0].equals("help") && args[1].equals("action")));
    }

    private static boolean isHelp(String value) {
        return value.equals("--help") || value.equals("-h");
    }

    static void printUsage() {
        System.out.println("Usage: dyontop action --config <server.properties> [options]\n"
                + "  --check                   Validate the configuration and exit\n"
                + "  --host <address>          Override listen.host\n"
                + "  --port <port>             Override listen.port (0 chooses an available port)\n"
                + "  --db-url <jdbc:postgresql:...>  Override jdbc.url\n"
                + "  --db-user <user>          Override jdbc.user\n"
                + "  --pool-size <count>       Override jdbc.pool-size\n"
                + "  --workflows-file <path>   Override workflows.file, relative to server.properties\n"
                + "  --poll-interval-ms <ms>   Override workflow.poll-interval-ms");
    }

    static ActionServerOptions parse(String[] args) {
        var values = new LinkedHashMap<String, String>();
        boolean check = false;
        int start = args.length > 0 && args[0].equals("action") ? 1 : 0;
        for (int index = start; index < args.length; index++) {
            String argument = args[index];
            if (argument.equals("--check")) {
                if (check) throw new IllegalArgumentException("Repeated option --check");
                check = true;
            } else if (argument.startsWith("--")) {
                String[] token = argument.split("=", 2);
                String option = token[0];
                if (!option.equals("--config") && !SETTINGS.containsKey(option))
                    throw new IllegalArgumentException("Unknown Action server option " + option);
                if (token.length == 1 && (index + 1 == args.length || args[index + 1].startsWith("--")))
                    throw new IllegalArgumentException("Expected a value for " + option);
                add(values, option, token.length == 2 ? token[1] : args[++index]);
            } else {
                add(values, "--config", argument);
            }
        }
        String config = values.remove("--config");
        if (config == null) throw new IllegalArgumentException("Use --config <server.properties> to start the Action server");

        var overrides = new LinkedHashMap<String, String>();
        values.forEach((option, value) -> overrides.put(SETTINGS.get(option), value));
        return new ActionServerOptions(Path.of(config).toAbsolutePath().normalize(), check, overrides);
    }

    private static void add(Map<String, String> values, String option, String value) {
        if (value.isBlank()) throw new IllegalArgumentException("Expected a value for " + option);
        if (values.putIfAbsent(option, value) != null) throw new IllegalArgumentException("Repeated option " + option);
    }

    Properties applyTo(Properties properties) {
        var combined = new Properties();
        combined.putAll(properties);
        combined.putAll(overrides);
        return combined;
    }
}

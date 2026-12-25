package it.unibz.inf.ontop.studio;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Starts the vendored agent process host with Studio's existing workspace and provider boundaries. */
final class StudioAgentProcessHost {
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final String NODE = WINDOWS ? "node.exe" : "node";
    private static final int BRIDGE_OUTPUT_LIMIT = 2 * 1024 * 1024;

    private StudioAgentProcessHost() {}

    static String run(StudioAiCli.Provider provider, List<String> command, String input,
                      Path directory, int timeoutSeconds, int maxOutputBytes) throws Exception {
        var node = node();
        if (node == null) throw new StudioAiCli.Failure("runtime");
        var script = directory.resolve("agent-process-host.cjs");
        try (var resource = StudioAgentProcessHost.class.getResourceAsStream("/dyontop/agent/agent-process-host.cjs")) {
            if (resource == null) throw new StudioAiCli.Failure("runtime");
            Files.copy(resource, script);
        }
        boolean codex = provider == StudioAiCli.Provider.CODEX;
        var request = JSON.createObjectNode()
                .put("input", input)
                .put("outputFormat", codex ? "codex-jsonl" : "raw")
                .put("timeoutMs", timeoutSeconds * 1000)
                .put("maxOutputBytes", codex ? 4 * 1024 * 1024 : maxOutputBytes);
        var arguments = request.putArray("command");
        command.forEach(arguments::add);
        var spec = directory.resolve("agent-request.json");
        JSON.writeValue(spec.toFile(), request);
        var bridge = StudioAiCli.process(provider, List.of(node.toString(), script.toString()), directory);
        var result = StudioAiCli.execute(bridge.redirectInput(spec.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD), timeoutSeconds + 12, BRIDGE_OUTPUT_LIMIT);
        if (result.exit != 0) throw new StudioAiCli.Failure("launch", result.exit);
        var reply = JSON.readTree(result.output);
        if (reply == null) throw new StudioAiCli.Failure("format");
        if (reply.hasNonNull("error")) {
            var exit = reply.path("exitCode");
            throw new StudioAiCli.Failure(reply.path("error").asText(), exit.isInt() ? exit.asInt() : null);
        }
        var body = reply.path("reply").asText();
        if (body.getBytes(StandardCharsets.UTF_8).length > maxOutputBytes)
            throw new StudioAiCli.Failure("output");
        return body;
    }

    private static Path node() throws java.net.URISyntaxException {
        var source = Path.of(StudioAgentProcessHost.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var bundled = source.getParent().resolve("agent-runtime").resolve(NODE);
        return Files.isRegularFile(bundled) && (WINDOWS || Files.isExecutable(bundled))
                ? bundled : StudioAiCli.programOnPath(NODE);
    }
}

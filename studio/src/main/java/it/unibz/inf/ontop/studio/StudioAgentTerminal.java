package it.unibz.inf.ontop.studio;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.studio.StudioAiCli.Provider;

/** Hands the selected native CLI a real terminal, including input, resizing, and its own login. */
public final class StudioAgentTerminal {
    private StudioAgentTerminal() {}

    static void open(Provider provider, List<String> executable, Path directory, Path applicationData, Locale locale, Path session)
            throws IOException, InterruptedException, URISyntaxException {
        var folder = directory.toRealPath();
        if (!Files.isDirectory(folder)) throw new IOException("directory");
        var os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        var helper = helper(provider, executable, folder, locale, os.startsWith("windows"), session);
        if (os.startsWith("mac")) {
            Files.createDirectories(applicationData);
            var file = Files.createTempFile(applicationData, "open-agent-", ".command",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            try {
                Files.writeString(file, macCommandFile(helper));
                start(List.of("/usr/bin/open", "-a", "Terminal", file.toString()));
            } catch (IOException e) {
                Files.deleteIfExists(file);
                throw e;
            }
        } else if (os.startsWith("windows")) {
            String systemRoot = System.getenv("SystemRoot");
            if (systemRoot == null) throw new IOException("terminal");
            var powershell = Path.of(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            start(windowsTerminal(powershell, helper));
        } else {
            openLinuxTerminal(helper);
        }
    }

    private static List<String> helper(Provider provider, List<String> executable, Path directory, Locale locale, boolean windows,
                                       Path session)
            throws URISyntaxException {
        var java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        var location = Path.of(StudioAgentTerminal.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var launcher = location.getParent().resolve("../desktop.jar").normalize();
        String classpath = Files.isRegularFile(launcher) ? launcher.toString()
                : Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator)))
                        .map(path -> Path.of(path).toAbsolutePath().toString()).collect(Collectors.joining(File.pathSeparator));
        var command = new ArrayList<>(List.of(java.toString(), "-cp", classpath, StudioAgentTerminal.class.getName(),
                provider.name(), locale.toLanguageTag(), directory.toString(), session.toString()));
        command.addAll(executable);
        return command;
    }

    private static void openLinuxTerminal(List<String> helper) throws IOException, InterruptedException {
        IOException failure = new IOException("terminal");
        for (String name : List.of("xfce4-terminal", "gnome-terminal", "konsole", "x-terminal-emulator", "xterm")) {
            Path terminal = StudioAiCli.programOnPath(name);
            if (terminal == null) continue;
            var command = new ArrayList<String>();
            command.add(terminal.toString());
            switch (name) {
                case "xfce4-terminal": command.addAll(List.of("--disable-server", "--execute")); break;
                case "gnome-terminal": command.addAll(List.of("--wait", "--")); break;
                case "konsole": command.addAll(List.of("--separate", "-e")); break;
                default: command.add("-e");
            }
            command.addAll(helper);
            try {
                start(command);
                return;
            } catch (IOException error) {
                failure = error;
            }
        }
        throw failure;
    }

    static String macCommandFile(List<String> helper) {
        return "#!/bin/sh\n/bin/rm -f -- \"$0\"\nexec " + helper.stream()
                .map(argument -> "'" + argument.replace("'", "'\\''") + "'").collect(Collectors.joining(" ")) + "\n";
    }

    static List<String> windowsTerminal(Path powershell, List<String> helper) {
        // Start-Process takes a single Windows argument string. These arguments are paths or identifiers.
        String arguments = helper.subList(1, helper.size()).stream().map(StudioAgentTerminal::windowsArgument)
                .collect(Collectors.joining(" "));
        String script = "Start-Process -ErrorAction Stop -FilePath " + powershellLiteral(helper.get(0))
                + " -ArgumentList " + powershellLiteral(arguments);
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        return List.of(powershell.toString(), "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded);
    }

    private static String windowsArgument(String argument) {
        if (argument.indexOf('"') >= 0) throw new IllegalArgumentException("Invalid Windows argument");
        int tail = argument.length();
        while (tail > 0 && argument.charAt(tail - 1) == '\\') tail--;
        return '"' + argument + "\\".repeat(argument.length() - tail) + '"';
    }

    private static String powershellLiteral(String value) { return "'" + value.replace("'", "''") + "'"; }

    private static void start(List<String> command) throws IOException, InterruptedException {
        var launcher = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (launcher.waitFor(500, TimeUnit.MILLISECONDS) && launcher.exitValue() != 0) throw new IOException("terminal");
    }

    static ProcessBuilder agentProcess(Provider provider, List<String> executable, Path directory) {
        if (!Provider.TERMINALS.contains(provider) || executable.isEmpty()) throw new IllegalArgumentException("Agent CLI");
        var command = new ArrayList<>(executable);
        if (provider == Provider.CODEX) {
            // Public CLI configuration with the defaults from the official distribution.
            command.addAll(List.of("-c", "model_provider=\"openai\"", "-c", "openai_base_url=\"https://api.openai.com/v1\"",
                    "-c", "chatgpt_base_url=\"https://chatgpt.com/backend-api/\""));
        }
        var process = StudioAiCli.interactiveProcess(provider, command, directory);
        var environment = process.environment();
        var studioCli = StudioAgentCli.localLauncher();
        if (studioCli != null) environment.put("PATH", studioCli.getParent() + File.pathSeparator + environment.get("PATH"));
        return process;
    }

    /** The desktop starts this entry point inside the chosen terminal. */
    public static void main(String[] args) {
        if (args.length < 5) throw new IllegalArgumentException("Agent CLI and directory are required");
        var provider = Provider.valueOf(args[0]);
        var words = ResourceBundle.getBundle("dyontop.studio.agent-launcher", Locale.forLanguageTag(args[1]));
        int exit = 1;
        try {
            var process = agentProcess(provider, Arrays.asList(args).subList(4, args.length), Path.of(args[2]));
            process.environment().put(StudioUiBridge.ENV, args[3]);
            exit = process.start().waitFor();
            if (exit != 0) System.err.printf(words.getString("terminal.exit") + "%n", exit);
        } catch (IOException e) {
            System.err.println(words.getString("terminal.failed"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (exit != 0 && System.console() != null) System.console().readLine("%s", words.getString("terminal.close"));
        System.exit(exit);
    }
}

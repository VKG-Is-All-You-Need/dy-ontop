package it.unibz.inf.ontop.cli;

import com.github.rvesse.airline.annotations.Command;
import it.unibz.inf.ontop.cli.utils.EnvCli;

public final class DyOntop {
    private DyOntop() {
    }

    public static void main(String... args) {
        var cli = EnvCli.wrap(Ontop.commandBuilder("dyontop", "Dynamic Ontop ontology CLI")
                .withCommands(Version.class, DyOntopDemo.class).build());
        if (args.length == 1 && isHelp(args[0])) {
            args = new String[]{"help"};
        } else if (args.length == 2 && isHelp(args[1])) {
            args = new String[]{"help", args[0]};
        }
        int status = Ontop.run(cli, args);
        if (status != 0) System.exit(status);
        if (args.length == 0 || (args.length == 1 && args[0].equals("help"))) {
            System.out.println("\nApps\n    dyontop studio           Open the configuration and testing workspace"
                    + "\n    dyontop workspace       Inspect, query, and draft against a Studio workspace"
                    + "\n    dyontop agent           Attach a project skill or serve local stdio tools"
                    + "\n    dyontop action --help    Start the PostgreSQL Action server");
        }
    }

    private static boolean isHelp(String option) {
        return option.equals("--help") || option.equals("-h");
    }

    @Command(name = "--version", description = "Show the Dynamic Ontop version")
    public static final class Version implements OntopCommand {
        @Override
        public void run() {
            OntopVersion.printVersion("dyontop");
        }
    }
}

package it.unibz.inf.ontop.cli;

import com.github.rvesse.airline.Cli;
import com.github.rvesse.airline.builder.CliBuilder;
import com.github.rvesse.airline.parser.errors.*;
import it.unibz.inf.ontop.cli.utils.EnvCli;


public class Ontop {

    public static void main(String... args) {
        run(getOntopCommandCLI(), args);
    }

    static int run(Cli<OntopCommand> cli, String... args) {
        String launcher = cli.getMetadata().getName();
        try {
            cli.parse(args.length == 0 ? new String[]{"help"} : args).run();
            return 0;
        } catch (ParseCommandMissingException e) {
            return run(cli, "help");
        } catch (ParseArgumentsUnexpectedException | ParseOptionMissingException | ParseArgumentsIllegalValueException e) {
            System.err.println("Error: " + e.getMessage());
            String commandName = args[0];
            System.err.format("Run `%s help %s` to see the help for the command `%s`%n", launcher, commandName, commandName);
        } catch (ParseException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.format("Run `%s help` to see the help%n", launcher);
        } catch (Exception e) {
            e.printStackTrace();
            throw new AssertionError();
        }
        return 2;
    }

    static Cli<OntopCommand> getOntopCommandCLI() {
        return EnvCli.wrap(commandBuilder("ontop", "Ontop system for Ontology based Data Access")
                .withCommand(OntopVersion.class).build());
    }

    static CliBuilder<OntopCommand> commandBuilder(String launcher, String description) {
        //noinspection unchecked
        CliBuilder<OntopCommand> builder = Cli.<OntopCommand>builder(launcher)
                .withDescription(description)
                .withCommands(
                        /**
                         * visible commands
                         */
                        OntopHelp.class,
                        OntopQuery.class,
                        OntopMaterialize.class,
                        OntopBootstrap.class,
                        OntopValidate.class,
                        OntopEndpoint.class,
                        OntopExtractDBMetadata.class,
                        /**
                         * hidden commands
                         */
                        OntopCompile.class
                );


        builder.withGroup("mapping")
                .withDescription("Manipulate mapping files")
                .withCommand(OntopOBDAToR2RML.class)
                .withCommand(OntopR2RMLToOBDA.class)
                .withCommand(OntopR2RMLPrettify.class)
                .withCommand(OntopMappingV1ToV3.class);

        return builder;
    }

}

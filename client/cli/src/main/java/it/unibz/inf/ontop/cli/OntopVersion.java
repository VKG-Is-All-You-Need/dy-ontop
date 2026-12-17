package it.unibz.inf.ontop.cli;

import com.github.rvesse.airline.annotations.Command;
import it.unibz.inf.ontop.utils.VersionInfo;

@Command(name = "--version",
        description = "Show version of ontop")
public class OntopVersion implements OntopCommand{

    @Override
    public void run() {
        printVersion("ontop");
    }

    static void printVersion(String launcher) {
        System.out.printf("%s version %s%n", launcher, VersionInfo.getVersionInfo());
    }
}

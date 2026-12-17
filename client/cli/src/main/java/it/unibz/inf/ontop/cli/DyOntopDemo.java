package it.unibz.inf.ontop.cli;

import com.github.rvesse.airline.annotations.Command;
import com.github.rvesse.airline.annotations.Option;

import java.nio.file.Path;

@Command(name = "demo", description = "Start the bundled order ontology with embedded DuckDB")
public final class DyOntopDemo implements OntopCommand {
    @Option(name = "--host", description = "Bind address (default 127.0.0.1)")
    private String host = "127.0.0.1";

    @Option(name = "--port", description = "SPARQL port (default 8080)")
    private int port = 8080;

    @Option(name = "--db-file", description = "DuckDB file to reuse or create (default in-memory database)")
    private String databaseFile;

    @Override
    public void run() {
        Path example = Path.of(System.getProperty("dyontop.home", "."), "examples", "orders-duckdb");
        var endpoint = new OntopEndpoint();
        endpoint.owlFile = example.resolve("orders.ttl").toString();
        endpoint.mappingFile = example.resolve("orders.obda").toString();
        endpoint.propertiesFile = example.resolve("orders.properties").toString();
        endpoint.portalFile = example.resolve("orders.toml").toString();
        endpoint.host = host;
        endpoint.port = port;
        if (databaseFile != null)
            endpoint.dbUrl = "jdbc:duckdb:" + Path.of(databaseFile).toAbsolutePath().normalize();
        endpoint.run();
    }
}

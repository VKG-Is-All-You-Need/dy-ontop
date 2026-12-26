package it.unibz.inf.ontop.action.http;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import it.unibz.inf.ontop.action.ActionPrincipal;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.ActionService;
import it.unibz.inf.ontop.action.WorkflowConfiguration;
import it.unibz.inf.ontop.action.WorkflowService;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class ActionServerMain {
    private ActionServerMain() {
    }

    public static void main(String[] args) throws Exception {
        if (ActionServerOptions.requestsHelp(args)) {
            ActionServerOptions.printUsage();
            return;
        }
        ActionServerOptions options;
        try {
            options = ActionServerOptions.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println("Run `dyontop action --help` for startup options");
            System.exit(2);
            return;
        }
        Path file = options.configuration;
        Path directory = file.getParent();
        Properties settings = options.applyTo(read(file));
        String url = required(settings, "jdbc.url");
        String user = required(settings, "jdbc.user");
        String password = System.getenv().getOrDefault("DY_ACTION_JDBC_PASSWORD", "");
        String encodedKey = System.getenv("DY_ACTION_HMAC_KEY");
        if (encodedKey == null) {
            throw new IllegalArgumentException("Set DY_ACTION_HMAC_KEY to a base64 encoded deployment key");
        }
        byte[] key = Base64.getDecoder().decode(encodedKey);

        Properties queryProperties = new Properties();
        queryProperties.setProperty("jdbc.url", url);
        queryProperties.setProperty("jdbc.user", user);
        queryProperties.setProperty("jdbc.password", password);
        queryProperties.setProperty("jdbc.driver", "org.postgresql.Driver");
        queryProperties.setProperty("ontop.cache.query.size", "0");
        queryProperties.setProperty("ontop.queryLogging", "false");
        queryProperties.setProperty("ontop.authorization", "true");
        var builder = OntopSQLOWLAPIConfiguration.defaultBuilder().properties(queryProperties)
                .ontologyFile(resolve(directory, settings, "ontology.file").toFile());
        Path mapping = resolve(directory, settings, "obda.file");
        if (mapping.getFileName().toString().endsWith(".obda")) {
            builder.nativeOntopMappingFile(mapping.toFile());
        } else {
            builder.r2rmlMappingFile(mapping.toFile());
        }
        if (!settings.getProperty("lenses.file", "").isBlank()) {
            builder.lensesFile(resolve(directory, settings, "lenses.file").toFile());
        }
        var configuration = builder.build();
        var ontology = configuration.loadInputOntology().orElseThrow();
        FunctionCatalog functions = FunctionCatalog.empty();
        if (!settings.getProperty("functions.file", "").isBlank()) {
            try (var fnStream = Files.newInputStream(resolve(directory, settings, "functions.file"))) {
                functions = FunctionCatalog.load(fnStream);
            }
        }
        String shapesTurtle = "";
        if (!settings.getProperty("shapes.file", "").isBlank()) {
            shapesTurtle = Files.readString(resolve(directory, settings, "shapes.file"));
        }
        ActionRegistry registry;
        try (var definitions = Files.newInputStream(resolve(directory, settings, "actions.file"));
             var mappings = Files.newInputStream(resolve(directory, settings, "action-mappings.file"))) {
            registry = ActionRegistry.load(required(settings, "data-source"), definitions, mappings, functions);
        }
        registry.validateVocabulary(names(ontology.classesInSignature(Imports.INCLUDED)),
                names(Stream.concat(ontology.dataPropertiesInSignature(Imports.INCLUDED),
                        ontology.objectPropertiesInSignature(Imports.INCLUDED))));
        Map<String, ActionPrincipal> identities = identities(read(resolve(directory, settings, "identities.file")));
        WorkflowConfiguration workflowConfiguration = loadWorkflows(directory, settings, registry);

        var poolConfig = new HikariConfig();
        poolConfig.setJdbcUrl(url);
        poolConfig.setUsername(user);
        poolConfig.setPassword(password);
        poolConfig.setAutoCommit(true);
        poolConfig.setMaximumPoolSize(positiveSetting(settings, "jdbc.pool-size", 8));
        poolConfig.setConnectionTimeout(5_000);
        poolConfig.setConnectionInitSql("SET statement_timeout = " + positiveSetting(settings, "jdbc.statement-timeout-ms", 30_000)
                + "; SET lock_timeout = " + positiveSetting(settings, "jdbc.lock-timeout-ms", 10_000));
        var pool = new HikariDataSource(poolConfig);
        try {
            registry.validateDatabase(pool);
            var service = new ActionService(pool, configuration, registry, key, shapesTurtle);
            var workflows = workflowConfiguration == null ? null
                    : new WorkflowService(pool, service, workflowConfiguration, identities.values());
            if (workflows != null) workflows.checkSchema();
            var address = new InetSocketAddress(settings.getProperty("listen.host", "127.0.0.1"),
                    Integer.parseInt(settings.getProperty("listen.port", "8090")));
            int pollInterval = positiveSetting(settings, "workflow.poll-interval-ms", 500);
            if (options.check) {
                new BearerAuthentication(identities);
                pool.close();
                System.out.println("Dynamic Ontop deployment configuration validated");
                return;
            }
            var server = new ActionHttpServer(address, service, identities, workflows);
            try {
                if (workflows != null) workflows.start(pollInterval);
                server.start();
            } catch (Exception e) {
                server.close();
                if (workflows != null) workflows.close();
                throw e;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                if (workflows != null) workflows.close();
                pool.close();
            }));
            System.out.println("Dynamic Ontop Action API listening on " + server.getAddress());
        } catch (Exception e) {
            pool.close();
            throw e;
        }
    }

    private static WorkflowConfiguration loadWorkflows(Path directory, Properties settings, ActionRegistry registry)
            throws IOException {
        if (!settings.containsKey("workflows.file")) return null;
        try (var input = Files.newInputStream(resolve(directory, settings, "workflows.file"))) {
            return WorkflowConfiguration.load(input, registry);
        }
    }

    private static Set<String> names(Stream<? extends OWLEntity> entities) {
        return entities.map(entity -> entity.getIRI().toString()).collect(Collectors.toSet());
    }

    private static Map<String, ActionPrincipal> identities(Properties configuration) {
        var result = new LinkedHashMap<String, ActionPrincipal>();
        for (String digest : configuration.stringPropertyNames()) {
            String[] fields = configuration.getProperty(digest).split("\\|", -1);
            if (fields.length != 3 || fields[0].isBlank() || fields[1].isBlank() || fields[2].isBlank()) {
                throw new IllegalArgumentException("An identity must have tenant|actor|role1,role2 fields");
            }
            var roles = Set.of(fields[2].split(",", -1));
            if (roles.stream().anyMatch(role -> !role.matches("[A-Za-z_][A-Za-z0-9_.:-]{0,63}"))) {
                throw new IllegalArgumentException("Invalid identity role");
            }
            result.put(digest, new ActionPrincipal(fields[0], fields[1], roles));
        }
        return result;
    }

    private static Properties read(Path file) throws IOException {
        var properties = new Properties() {
            @Override
            public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate configuration key in " + file.getFileName());
                }
                return super.put(key, value);
            }
        };
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        return properties;
    }

    private static Path resolve(Path directory, Properties properties, String key) {
        return directory.resolve(required(properties, key)).normalize();
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing setting " + key);
        }
        return value;
    }

    private static int positiveSetting(Properties properties, String key, int defaultValue) {
        int value = Integer.parseInt(properties.getProperty(key, Integer.toString(defaultValue)));
        if (value <= 0) {
            throw new IllegalArgumentException(key + " must be positive");
        }
        return value;
    }
}

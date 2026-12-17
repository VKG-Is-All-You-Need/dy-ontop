package it.unibz.inf.ontop.action.http;

import org.junit.Test;

import java.nio.file.Path;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ActionServerOptionsTest {
    @Test
    public void commandLineOverridesTheDeploymentProperties() {
        var options = ActionServerOptions.parse(new String[]{"action", "--config", "config files/server.properties",
                "--host", "127.0.0.1", "--port=8099", "--check", "--workflows-file", "orders.yml",
                "--db-url=jdbc:postgresql://localhost/orders?sslmode=require"});
        var deployment = new Properties();
        deployment.setProperty("listen.port", "8090");
        deployment.setProperty("identities.file", "users.properties");
        var settings = options.applyTo(deployment);

        assertEquals(Path.of("config files/server.properties").toAbsolutePath(), options.configuration);
        assertTrue(options.check);
        assertEquals("127.0.0.1", settings.getProperty("listen.host"));
        assertEquals("8099", settings.getProperty("listen.port"));
        assertEquals("orders.yml", settings.getProperty("workflows.file"));
        assertEquals("jdbc:postgresql://localhost/orders?sslmode=require", settings.getProperty("jdbc.url"));
        assertEquals("users.properties", settings.getProperty("identities.file"));
        assertEquals("8090", deployment.getProperty("listen.port"));
    }

    @Test
    public void acceptsTheStandaloneJarSyntax() {
        assertTrue(ActionServerOptions.parse(new String[]{"--check", "server.properties"}).check);
        assertEquals(Path.of("server.properties").toAbsolutePath(),
                ActionServerOptions.parse(new String[]{"server.properties"}).configuration);
        assertTrue(ActionServerOptions.requestsHelp(new String[]{"help", "action"}));
    }

    @Test
    public void rejectsUnknownRepeatedAndIncompleteOptions() {
        assertThrows(IllegalArgumentException.class,
                () -> ActionServerOptions.parse(new String[]{"--config=config.properties", "--port"}));
        assertThrows(IllegalArgumentException.class,
                () -> ActionServerOptions.parse(new String[]{"--config=config.properties", "--port=81", "--port=82"}));
        assertThrows(IllegalArgumentException.class,
                () -> ActionServerOptions.parse(new String[]{"--config=config.properties", "--unknown=1"}));
    }
}

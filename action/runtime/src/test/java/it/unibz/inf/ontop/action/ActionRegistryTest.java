package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.JDBCType;
import java.util.Objects;
import java.util.Set;

import static org.junit.Assert.*;

public class ActionRegistryTest {
    private static final String ORDERS = "https://example.org/orders/";

    @Test
    public void publishesNamedVersionsAndSemanticTypes() throws Exception {
        var registry = load(resource("order-actions.ttl"), resource("order-actions.yaml"));
        var caller = new ActionPrincipal("north", "editor", Set.of("order_editor"));
        var types = registry.list(caller);
        assertEquals(2, types.size());
        assertEquals(ORDERS + "createOrder", types.get(0).getActionIri());
        assertEquals(ORDERS + "Order", types.get(0).getTargetClass());
        assertEquals("CREATE", types.get(0).getTargetMode());
        assertEquals("note", types.get(0).getInputs().get(0).getName());
        assertEquals(XSD.INTEGER.stringValue(), types.get(0).getInputs().get(1).getDatatype());
        assertThrows(IllegalArgumentException.class, () -> registry.validateVocabulary(Set.of(), Set.of()));
        registry.validateVocabulary(Set.of(ORDERS + "Order"), Set.of(ORDERS + "tenant",
                ORDERS + "orderId", ORDERS + "rowVersion", ORDERS + "status"));
    }

    @Test
    public void rejectsUnknownPoliciesYamlFieldsAndAliases() throws IOException {
        String yaml = resource("order-actions.yaml");
        String ttl = resource("order-actions.ttl");
        assertThrows(IllegalArgumentException.class, () -> load(ttl.replace("ex:editOrderPolicy", "ex:unknown"), yaml));
        assertThrows(IllegalArgumentException.class, () -> load(ttl, yaml + "unexpected: true\n"));
        assertThrows(IOException.class, () -> load(ttl, yaml + "schemaVersion: 1\n"));
        assertThrows(IllegalArgumentException.class, () -> load(ttl, yaml.replace("[order_editor]", "&editor [order_editor]")));
        assertThrows(IllegalArgumentException.class, () -> load(ttl, yaml.replace("schemaVersion: 1", "schemaVersion: 2")));
    }

    @Test
    public void rejectsUnsafeQueriesAndSqlEvenInAdministratorTemplates() throws IOException {
        String yaml = resource("order-actions.yaml");
        String ttl = resource("order-actions.ttl");
        assertThrows(IllegalArgumentException.class,
                () -> load(ttl, yaml.replace("row_version = ? AND status", "row_version = 7 AND status")));
        assertThrows(IllegalArgumentException.class,
                () -> load(ttl, yaml.replace("tenant_id = ? AND order_id = ?", "tenant_id = ? OR order_id = ?")));
        assertThrows(IllegalArgumentException.class,
                () -> load(ttl, yaml.replace("VALUES (?, ?, 'created')", "VALUES (?, ?, 'created'); COMMIT")));
        assertThrows(IllegalArgumentException.class,
                () -> load(ttl, yaml.replace("?target a ex:Order ; ex:tenant ?tenant ;", "?target a ex:Order ; ex:other ?tenant ;")));
        assertThrows(IllegalArgumentException.class,
                () -> load(ttl.replace("ASK {", "ASK { SERVICE <https://example.org/remote> { ?x ?p ?o }"), yaml));
    }

    @Test
    public void canonicalizesRdfValuesAndChecksJdbcWidths() {
        var values = ValueType.RDF;
        assertEquals("1", ValueType.INTEGER.canonical(values.createLiteral("+001", XSD.INTEGER)).stringValue());
        assertEquals("true", ValueType.BOOLEAN.canonical(values.createLiteral("1", XSD.BOOLEAN)).stringValue());
        assertEquals("1.25", ValueType.DECIMAL.canonical(values.createLiteral("1.2500", XSD.DECIMAL)).stringValue());
        var dateTime = ValueType.DATETIME.canonical(values.createLiteral("2026-01-01T02:00:00+02:00", XSD.DATETIME));
        assertEquals("2026-01-01T00:00:00Z", dateTime.stringValue());
        assertThrows(ArithmeticException.class, () -> ValueType.jdbcValue(values.createLiteral("2147483648", XSD.INTEGER),
                JDBCType.INTEGER));
        assertThrows(RuntimeException.class, () -> ValueType.DATETIME.canonical(values.createLiteral("2026-01-01T02:00:00", XSD.DATETIME)));
    }

    static ActionRegistry load(String ttl, String yaml) throws IOException {
        return ActionRegistry.load("orders", new ByteArrayInputStream(ttl.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
    }

    static String resource(String name) throws IOException {
        try (InputStream input = Objects.requireNonNull(ActionRegistryTest.class.getResourceAsStream(name), name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

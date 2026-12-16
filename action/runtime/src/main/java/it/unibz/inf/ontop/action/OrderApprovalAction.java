package it.unibz.inf.ontop.action;

import it.unibz.inf.ontop.exception.OBDASpecificationException;
import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Objects;

/** Convenience entry point for the original order approval contract. */
public final class OrderApprovalAction {
    public static final String ACTION_IRI = "https://example.org/orders/approveOrder";
    public static final String VERSION = "1.0.0";
    public static final String REQUIRED_ROLE = "order_approver";

    private final ActionService service;

    public OrderApprovalAction(DataSource dataSource, OntopStandaloneSQLConfiguration ontology, byte[] digestKey)
            throws OBDASpecificationException {
        this.service = new ActionService(dataSource, ontology, loadOrderActions(), digestKey);
    }

    public OrderApprovalResult approve(ActionPrincipal principal, String targetIri, String idempotencyKey, String note)
            throws ActionExecutionException {
        Map<String, Value> inputs = note == null ? Map.of() : Map.of("note", ValueType.RDF.createLiteral(note));
        ActionResult result = service.execute(principal, ACTION_IRI, VERSION, targetIri, idempotencyKey, inputs);
        return new OrderApprovalResult(result.getExecutionId(), ((Literal) result.getTargetKey()).longValue(),
                result.getRowVersion());
    }

    private static ActionRegistry loadOrderActions() {
        try (InputStream definitions = exampleResource("order-actions.ttl");
             InputStream mappings = exampleResource("order-actions.yaml")) {
            return ActionRegistry.load("orders", definitions, mappings);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load the bundled order Actions", e);
        }
    }

    private static InputStream exampleResource(String name) {
        return Objects.requireNonNull(OrderApprovalAction.class.getResourceAsStream(name), name);
    }
}

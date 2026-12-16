package it.unibz.inf.ontop.action;

import com.google.common.collect.ImmutableMap;
import it.unibz.inf.ontop.answering.connection.TransactionalQueryExecutor;
import it.unibz.inf.ontop.answering.reformulation.QueryReformulator;
import it.unibz.inf.ontop.evaluator.impl.QueryContextImpl;
import it.unibz.inf.ontop.exception.OBDASpecificationException;
import it.unibz.inf.ontop.exception.OntopQueryEngineException;
import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import it.unibz.inf.ontop.model.term.RDFLiteralConstant;
import it.unibz.inf.ontop.query.RDF4JQueryFactory;
import it.unibz.inf.ontop.query.resultset.OntopBindingSet;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.impl.MapBindingSet;
import org.eclipse.rdf4j.query.parser.ParsedBooleanQuery;
import org.eclipse.rdf4j.query.parser.ParsedTupleQuery;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import java.util.UUID;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.BINDING_ERROR;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.EXECUTION_FAILED;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.FORBIDDEN;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.INVALID_INPUT;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.OUTCOME_UNKNOWN;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.PRECONDITION_FAILED;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.TARGET_UNAVAILABLE;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.WRITE_CONFLICT;

/**
 * The published order approval Action. The data source must supply clean writable connections to the same
 * PostgreSQL primary used by the Ontop configuration. The caller supplies an authenticated principal and a
 * deployment HMAC key that stays stable across retries.
 */
public final class OrderApprovalAction {
    public static final String ACTION_IRI = "https://example.org/orders/approveOrder";
    public static final String VERSION = "1.0.0";
    public static final String REQUIRED_ROLE = "order_approver";

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderApprovalAction.class);
    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();
    private static final String XSD_INTEGER = "http://www.w3.org/2001/XMLSchema#integer";
    private static final String SELECT = readTemplate("approval-bindings.rq");
    private static final String ASK = readTemplate("approval-pending.rq");
    private static final String UPDATE = readTemplate("approval-update.sql");
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final DataSource dataSource;
    private final SecretKeySpec digestKey;
    private final TransactionalQueryExecutor queryExecutor;
    private final QueryReformulator reformulator;
    private final RDF4JQueryFactory queryFactory;
    private final ParsedTupleQuery parsedSelect;
    private final ParsedBooleanQuery parsedAsk;

    public OrderApprovalAction(DataSource dataSource, OntopStandaloneSQLConfiguration ontology, byte[] digestKey)
            throws OBDASpecificationException {
        if (digestKey.length < 32) {
            throw new IllegalArgumentException("The request digest key must contain at least 32 bytes");
        }
        this.dataSource = Objects.requireNonNull(dataSource);
        this.digestKey = new SecretKeySpec(digestKey, HMAC_ALGORITHM);
        this.reformulator = ontology.loadQueryReformulator();
        this.queryExecutor = ontology.getInjector().getInstance(TransactionalQueryExecutor.class);
        this.queryFactory = ontology.getInjector().getInstance(RDF4JQueryFactory.class);
        this.parsedSelect = QueryParserUtil.parseTupleQuery(QueryLanguage.SPARQL, SELECT, null);
        this.parsedAsk = QueryParserUtil.parseBooleanQuery(QueryLanguage.SPARQL, ASK, null);
    }

    /** Approves a pending order. An absent note is stored as SQL NULL. */
    public OrderApprovalResult approve(ActionPrincipal principal, String targetIri, String idempotencyKey, String note)
            throws ActionExecutionException {
        if (principal == null || !principal.hasRole(REQUIRED_ROLE)) {
            throw new ActionExecutionException(FORBIDDEN, "Order approval requires the order_approver role");
        }
        validateText(principal.getTenantId(), "tenantId", 128, false);
        validateText(principal.getActorId(), "actorId", 128, false);
        validateText(idempotencyKey, "idempotencyKey", 128, false);
        if (note != null) {
            validateText(note, "note", 500, true);
        }
        IRI target = parseTarget(targetIri);
        byte[] digest = requestDigest(targetIri, note);

        OrderApprovalResult confirmed = null;
        try (Connection connection = dataSource.getConnection()) {
            int originalIsolation = begin(connection);
            OrderApprovalResult result;
            try {
                result = execute(connection, principal, target, idempotencyKey, note, digest);
            } catch (ActionExecutionException e) {
                rollback(connection, originalIsolation, e);
                throw e;
            } catch (SQLException | OntopQueryEngineException | RuntimeException e) {
                ActionExecutionException failure = new ActionExecutionException(EXECUTION_FAILED,
                        "Order approval could not complete", e);
                rollback(connection, originalIsolation, failure);
                throw failure;
            }

            try {
                connection.commit();
            } catch (SQLException e) {
                discard(connection, e);
                throw new ActionExecutionException(OUTCOME_UNKNOWN,
                        "The approval commit could not be confirmed. Retry with the same idempotency key", e);
            }
            confirmed = result;
            restore(connection, originalIsolation);
            return result;
        } catch (SQLException e) {
            if (confirmed != null) {
                LOGGER.warn("Connection cleanup failed after committing order approval {}", confirmed.getExecutionId());
                return confirmed;
            }
            throw new ActionExecutionException(EXECUTION_FAILED, "Order approval could not open a transaction", e);
        }
    }

    private OrderApprovalResult execute(Connection connection, ActionPrincipal principal, IRI target,
                                        String idempotencyKey, String note, byte[] digest)
            throws SQLException, OntopQueryEngineException, ActionExecutionException {
        UUID executionId = UUID.randomUUID();
        if (!OrderApprovalExecutionStore.reserve(connection, principal, idempotencyKey, executionId,
                target.stringValue(), digest)) {
            return OrderApprovalExecutionStore.replay(connection, principal, idempotencyKey, digest);
        }

        var bindings = new MapBindingSet();
        bindings.addBinding("target", target);
        bindings.addBinding("tenant", RDF.createLiteral(principal.getTenantId()));
        var context = reformulator.getQueryContextFactory().create(ImmutableMap.of(
                QueryContextImpl.USER_HTTP_HEADER_LOWERCASE, principal.getActorId(),
                QueryContextImpl.ROLES_HTTP_HEADER_LOWERCASE, REQUIRED_ROLE));
        var select = queryFactory.createSelectQuery(SELECT, parsedSelect, bindings);
        var rows = queryExecutor.executeSelect(connection, reformulator, select, context, 2);
        if (rows.isEmpty()) {
            throw new ActionExecutionException(TARGET_UNAVAILABLE, "The order is unavailable");
        }
        if (rows.size() != 1) {
            throw new ActionExecutionException(BINDING_ERROR, "The order binding must return exactly one row");
        }
        long orderId = readInteger(rows.get(0), "orderId");
        long version = readInteger(rows.get(0), "rowVersion");
        if (version < 0) {
            throw new ActionExecutionException(BINDING_ERROR, "The mapped order version must be nonnegative");
        }
        var ask = queryFactory.createAskQuery(ASK, parsedAsk, bindings);
        if (!queryExecutor.executeAsk(connection, reformulator, ask, context)) {
            throw new ActionExecutionException(PRECONDITION_FAILED, "The order is no longer pending approval");
        }

        updateOrder(connection, principal.getTenantId(), orderId, version, note);
        var result = new OrderApprovalResult(executionId, orderId, Math.addExact(version, 1));
        OrderApprovalExecutionStore.auditSuccess(connection, result, version);
        return result;
    }

    private static void updateOrder(Connection connection, String tenantId, long orderId, long version, String note)
            throws SQLException, ActionExecutionException {
        try (PreparedStatement statement = connection.prepareStatement(UPDATE)) {
            if (note == null) {
                statement.setNull(1, Types.VARCHAR);
            } else {
                statement.setString(1, note);
            }
            statement.setString(2, tenantId);
            statement.setLong(3, orderId);
            statement.setLong(4, version);
            int changed = statement.executeUpdate();
            if (changed == 0) {
                throw new ActionExecutionException(WRITE_CONFLICT, "The order changed before approval");
            }
            if (changed != 1) {
                throw new ActionExecutionException(EXECUTION_FAILED, "Approval must update exactly one order");
            }
        }
    }

    private static long readInteger(OntopBindingSet row, String name) throws OntopQueryEngineException,
            ActionExecutionException {
        var term = row.getConstant(name);
        if (!(term instanceof RDFLiteralConstant)
                || !XSD_INTEGER.equals(((RDFLiteralConstant) term).getType().getIRI().getIRIString())) {
            throw new ActionExecutionException(BINDING_ERROR, "Expected an xsd:integer binding for " + name);
        }
        try {
            return Long.parseLong(term.getValue());
        } catch (NumberFormatException e) {
            throw new ActionExecutionException(BINDING_ERROR, "The integer binding is outside the BIGINT range for " + name);
        }
    }

    private static int begin(Connection connection) throws SQLException {
        try {
            if (!connection.getAutoCommit()) {
                throw new SQLException("The DataSource must supply clean connections with autocommit enabled");
            }
            int originalIsolation = connection.getTransactionIsolation();
            if (originalIsolation != Connection.TRANSACTION_READ_COMMITTED) {
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            }
            connection.setAutoCommit(false);
            return originalIsolation;
        } catch (SQLException e) {
            discard(connection, e);
            throw e;
        }
    }

    private static void rollback(Connection connection, int originalIsolation, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            failure.addSuppressed(e);
            discard(connection, e);
            return;
        }
        try {
            restore(connection, originalIsolation);
        } catch (SQLException e) {
            failure.addSuppressed(e);
        }
    }

    private static void restore(Connection connection, int originalIsolation) throws SQLException {
        try {
            connection.setAutoCommit(true);
            if (originalIsolation != Connection.TRANSACTION_READ_COMMITTED) {
                connection.setTransactionIsolation(originalIsolation);
            }
        } catch (SQLException e) {
            discard(connection, e);
            throw e;
        }
    }

    private static void discard(Connection connection, SQLException failure) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    private byte[] requestDigest(String targetIri, String note) throws ActionExecutionException {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(digestKey);
            digestField(mac, ACTION_IRI);
            digestField(mac, VERSION);
            digestField(mac, targetIri);
            digestField(mac, note);
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new ActionExecutionException(EXECUTION_FAILED, "Could not fingerprint the approval request", e);
        }
    }

    private static void digestField(Mac mac, String value) {
        byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
        mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes == null ? -1 : bytes.length).array());
        if (bytes != null) {
            mac.update(bytes);
        }
    }

    private static IRI parseTarget(String targetIri) throws ActionExecutionException {
        validateText(targetIri, "targetIri", 2048, false);
        try {
            if (!URI.create(targetIri).isAbsolute()) {
                throw new ActionExecutionException(INVALID_INPUT, "targetIri must be an absolute IRI");
            }
            return RDF.createIRI(targetIri);
        } catch (IllegalArgumentException e) {
            throw new ActionExecutionException(INVALID_INPUT, "targetIri is malformed");
        }
    }

    private static void validateText(String value, String field, int maxLength, boolean allowBlank)
            throws ActionExecutionException {
        if (value == null || (!allowBlank && value.isBlank()) || value.indexOf('\0') >= 0
                || value.codePointCount(0, value.length()) > maxLength
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new ActionExecutionException(INVALID_INPUT, "Invalid " + field);
        }
    }

    private static String readTemplate(String name) {
        try (InputStream input = OrderApprovalAction.class.getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("Missing order approval template " + name);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load order approval template " + name, e);
        }
    }
}

package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class ActionRequestDigest {
    private static final String ALGORITHM = "HmacSHA256";
    private final SecretKeySpec key;

    ActionRequestDigest(byte[] key) {
        TurtleActions.require(key.length >= 32, "The Action digest key must contain at least 32 bytes");
        this.key = new SecretKeySpec(key, ALGORITHM);
    }

    byte[] current(ActionPlan.Definition definition, String target, Map<String, Value> inputs, Long expectedVersion)
            throws ActionExecutionException {
        var fields = new ArrayList<>(List.of("dy-action-request-v1", definition.iri, definition.version, target));
        if (expectedVersion != null) {
            fields.add("expectedVersion");
            fields.add(Long.toString(expectedVersion));
        }
        inputs.keySet().stream().sorted().forEach(name -> {
            Value value = inputs.get(name);
            fields.add(name);
            fields.add(value instanceof IRI ? "IRI" : ((Literal) value).getDatatype().stringValue());
            fields.add(value.stringValue());
        });
        return fingerprint(fields);
    }

    byte[] legacyApproval(ActionPlan.Definition definition, String target, Map<String, Value> inputs)
            throws ActionExecutionException {
        if (!definition.iri.equals(OrderApprovalAction.ACTION_IRI) || !definition.version.equals(OrderApprovalAction.VERSION)
                || inputs.size() > 1 || !inputs.isEmpty() && !inputs.containsKey("note")) {
            return null;
        }
        var fields = new ArrayList<>(List.of(definition.iri, definition.version, target));
        Value note = inputs.get("note");
        fields.add(note == null ? null : note.stringValue());
        return fingerprint(fields);
    }

    private byte[] fingerprint(List<String> fields) throws ActionExecutionException {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            for (String field : fields) {
                byte[] bytes = field == null ? null : field.getBytes(StandardCharsets.UTF_8);
                mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes == null ? -1 : bytes.length).array());
                if (bytes != null) {
                    mac.update(bytes);
                }
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new ActionExecutionException(ActionExecutionException.Code.EXECUTION_FAILED,
                    "Could not fingerprint the Action request", e);
        }
    }
}

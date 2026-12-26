package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

/** Structured validation exception carrying a full JSON payload without CLI 300-character truncation. */
public final class StudioToolValidationException extends IllegalArgumentException {
    private static final ObjectMapper STRICT_JSON = new ObjectMapper(
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern TEMP_PATH_PATTERN = Pattern.compile(
            "(?:/tmp|[A-Za-z]:\\\\[^\\s'\"]*)/?dyontop-[A-Za-z0-9._/\\\\-]+");
    private static final Pattern URL_CREDENTIAL_PATTERN = Pattern.compile(
            "://[^/\\s:@]+:[^/\\s@]+@");

    private final ObjectNode payload;

    public StudioToolValidationException(ObjectNode payload) {
        super(payload == null ? "Validation failed." : payload.path("message").asText("Validation failed."));
        ObjectNode copy = payload == null ? StudioRuntime.JSON.createObjectNode() : payload.deepCopy();
        copy.put("ok", false);
        if (!copy.has("code") || copy.path("code").asText("").isBlank()) {
            copy.put("code", "VALIDATION_ERROR");
        }
        if (!copy.has("message") || copy.path("message").asText("").isBlank()) {
            copy.put("message", "Validation failed.");
        }
        this.payload = copy;
    }

    public ObjectNode payload() {
        return payload.deepCopy();
    }

    public static StudioToolValidationException invalidEnum(String path,
                                                            String rejectedValue,
                                                            String message,
                                                            List<String> allowedValues) {
        ObjectNode node = StudioRuntime.JSON.createObjectNode()
                .put("ok", false)
                .put("code", "INVALID_ENUM")
                .put("message", message);
        ArrayNode errors = node.putArray("errors");
        errors.add(errorItem(path, rejectedValue, message, allowedValues));
        ArrayNode allowed = node.putArray("allowedValues");
        if (allowedValues != null) {
            for (String v : allowedValues) {
                allowed.add(v);
            }
        }
        return new StudioToolValidationException(node);
    }

    public static StudioToolValidationException validationErrors(String message,
                                                                 ArrayNode errors,
                                                                 JsonNode allowedValues,
                                                                 String expectedShape) {
        return validationErrors("VALIDATION_ERROR", message, errors, allowedValues, expectedShape);
    }

    public static StudioToolValidationException validationErrors(String code,
                                                                 String message,
                                                                 ArrayNode errors,
                                                                 JsonNode allowedValues,
                                                                 String expectedShape) {
        ObjectNode node = StudioRuntime.JSON.createObjectNode()
                .put("ok", false)
                .put("code", (code == null || code.isBlank()) ? "VALIDATION_ERROR" : code)
                .put("message", message);
        node.set("errors", errors == null ? StudioRuntime.JSON.createArrayNode() : errors.deepCopy());
        if (allowedValues != null && !allowedValues.isNull() && !allowedValues.isMissingNode()) {
            node.set("allowedValues", allowedValues.deepCopy());
        }
        if (expectedShape != null && !expectedShape.isBlank()) {
            node.put("expectedShape", expectedShape);
        }
        return new StudioToolValidationException(node);
    }

    public static ObjectNode errorItem(String path,
                                       String rejectedValue,
                                       String message,
                                       List<String> allowedValues) {
        ObjectNode item = StudioRuntime.JSON.createObjectNode()
                .put("path", path == null ? "" : path)
                .put("rejectedValue", rejectedValue == null ? "" : rejectedValue)
                .put("message", message == null ? "" : message);
        if (allowedValues != null && !allowedValues.isEmpty()) {
            ArrayNode allowed = item.putArray("allowedValues");
            for (String v : allowedValues) {
                allowed.add(v);
            }
        }
        return item;
    }

    public static ArrayNode toArrayNode(List<String> values) {
        ArrayNode arr = StudioRuntime.JSON.createArrayNode();
        if (values != null) {
            for (String v : values) {
                arr.add(v);
            }
        }
        return arr;
    }

    public static ObjectNode coerceJsonObject(JsonNode raw, String field, int maxBytes) {
        if (raw == null || raw.isMissingNode() || raw.isNull()) {
            String msg = "Supply a JSON object for '" + field + "'.";
            ArrayNode errors = StudioRuntime.JSON.createArrayNode();
            errors.add(errorItem(field, "null", msg, null));
            throw validationErrors("INVALID_JSON_OBJECT", msg, errors, null, "JSON object for '" + field + "'");
        }
        if (raw.isObject()) {
            int size = raw.toString().getBytes(StandardCharsets.UTF_8).length;
            if (size > maxBytes) {
                String msg = "Field '" + field + "' exceeds maximum size of " + maxBytes + " bytes (got " + size + ").";
                ArrayNode errors = StudioRuntime.JSON.createArrayNode();
                errors.add(errorItem(field, size + " bytes", msg, null));
                throw validationErrors("PAYLOAD_TOO_LARGE", msg, errors, null, null);
            }
            return (ObjectNode) raw;
        }
        if (raw.isTextual()) {
            String text = raw.textValue();
            int size = text.getBytes(StandardCharsets.UTF_8).length;
            if (size > maxBytes) {
                String msg = "Field '" + field + "' exceeds maximum size of " + maxBytes + " bytes (got " + size + ").";
                ArrayNode errors = StudioRuntime.JSON.createArrayNode();
                errors.add(errorItem(field, size + " bytes", msg, null));
                throw validationErrors("PAYLOAD_TOO_LARGE", msg, errors, null, null);
            }
            JsonNode parsed;
            try {
                parsed = STRICT_JSON.readTree(text);
            } catch (JsonProcessingException e) {
                String detail = e.getOriginalMessage() == null ? e.getMessage() : e.getOriginalMessage();
                String msg = "Field '" + field + "' contained invalid JSON text: " + sanitizeSqlMessage(detail);
                ArrayNode errors = StudioRuntime.JSON.createArrayNode();
                errors.add(errorItem(field, previewValue(text), msg, null));
                throw validationErrors("INVALID_JSON_OBJECT", msg, errors, null, "JSON object for '" + field + "'");
            }
            if (parsed == null || !parsed.isObject()) {
                String got = parsed == null ? "null" : parsed.getNodeType().name();
                String msg = "Field '" + field + "' JSON text must decode to an object (got " + got + ").";
                ArrayNode errors = StudioRuntime.JSON.createArrayNode();
                errors.add(errorItem(field, previewValue(text), msg, null));
                throw validationErrors("INVALID_JSON_OBJECT", msg, errors, null, "JSON object for '" + field + "'");
            }
            return (ObjectNode) parsed;
        }
        String got = raw.getNodeType().name();
        String msg = "Expected a JSON object for '" + field + "' (got " + got + ").";
        ArrayNode errors = StudioRuntime.JSON.createArrayNode();
        errors.add(errorItem(field, got, msg, null));
        throw validationErrors("INVALID_JSON_OBJECT", msg, errors, null, "JSON object for '" + field + "'");
    }

    public static String sanitizeSqlMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = TEMP_PATH_PATTERN.matcher(raw).replaceAll("<preview-db>");
        cleaned = URL_CREDENTIAL_PATTERN.matcher(cleaned).replaceAll("://[redacted]@");
        cleaned = cleaned.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').replaceAll("\\s+", " ").strip();
        return cleaned.length() > 500 ? cleaned.substring(0, 497) + "..." : cleaned;
    }

    private static String previewValue(String value) {
        if (value == null) return "";
        String cleaned = value.replace('\r', ' ').replace('\n', ' ').strip();
        return cleaned.length() > 120 ? cleaned.substring(0, 117) + "..." : cleaned;
    }
}

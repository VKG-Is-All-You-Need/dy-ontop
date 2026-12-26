package it.unibz.inf.ontop.action.function;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Immutable catalog of Ontology Functions parsed from strict functions.json (schemaVersion: 1). */
public final class FunctionCatalog {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BYTES = 1024 * 1024;
    private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "functions");
    private static final Set<String> SPEC_FIELDS = Set.of(
            "id", "kind", "targetClassIri", "outputPropertyIri", "returnDatatype", "inputs",
            "expression", "pushdownMode", "violationCode", "messageTemplate", "label", "description");
    private static final Set<String> INPUT_FIELDS = Set.of("sourceKind", "sourceRef", "datatype");
    private static final Set<String> STANDARD_PROPERTIES = Set.of(
            RDFS.LABEL.stringValue(), RDFS.COMMENT.stringValue(), RDF.TYPE.stringValue());
    private static final ObjectMapper JSON = new ObjectMapper(
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final FunctionCatalog EMPTY = new FunctionCatalog(Map.of());

    private final Map<String, OntologyFunctionSpec> functions;

    private FunctionCatalog(Map<String, OntologyFunctionSpec> functions) {
        this.functions = Collections.unmodifiableMap(new LinkedHashMap<>(functions));
    }

    public static FunctionCatalog empty() {
        return EMPTY;
    }

    public static FunctionCatalog of(Collection<OntologyFunctionSpec> specs) {
        if (specs == null || specs.isEmpty()) {
            return EMPTY;
        }
        Map<String, OntologyFunctionSpec> map = new LinkedHashMap<>();
        for (OntologyFunctionSpec spec : specs) {
            if (map.putIfAbsent(spec.getId(), spec) != null) {
                throw new IllegalArgumentException("Duplicate function id: " + spec.getId());
            }
        }
        return new FunctionCatalog(map);
    }

    public static FunctionCatalog load(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("functions.json exceeds 1 MiB");
        }
        return parse(new String(bytes, StandardCharsets.UTF_8));
    }

    public static FunctionCatalog parse(String jsonText) throws IOException {
        if (jsonText == null || jsonText.isBlank()) {
            return EMPTY;
        }
        byte[] bytes = jsonText.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("functions.json exceeds 1 MiB");
        }
        JsonNode root = JSON.readTree(bytes);
        requireFields(root, ROOT_FIELDS, "functions.json");
        JsonNode sv = root.get("schemaVersion");
        if (sv == null || !sv.isIntegralNumber() || sv.asInt() != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported functions.json schemaVersion");
        }
        JsonNode list = root.get("functions");
        if (list == null || !list.isArray()) {
            throw new IllegalArgumentException("functions.json requires a functions array");
        }
        Map<String, OntologyFunctionSpec> parsed = new LinkedHashMap<>();
        for (JsonNode item : list) {
            OntologyFunctionSpec spec = parseSpec(item);
            if (parsed.putIfAbsent(spec.getId(), spec) != null) {
                throw new IllegalArgumentException("Duplicate function id: " + spec.getId());
            }
        }
        return new FunctionCatalog(parsed);
    }

    public static OntologyFunctionSpec parseSpec(JsonNode node) {
        requireFields(node, SPEC_FIELDS, "function");
        String id = requiredText(node, "id");
        FunctionKind kind = FunctionKind.valueOf(requiredText(node, "kind"));
        String targetClass = requiredText(node, "targetClassIri");
        String outputProp = optionalText(node, "outputPropertyIri");
        var returnDt = OntologyFunctionSpec.parseSupportedDatatype(requiredText(node, "returnDatatype"));
        String expression = requiredText(node, "expression");
        String pmRaw = optionalText(node, "pushdownMode");
        PushdownMode pushdownMode = pmRaw.isEmpty() ? PushdownMode.AUTO : PushdownMode.valueOf(pmRaw);
        String violationCode = optionalText(node, "violationCode");
        String messageTemplate = optionalText(node, "messageTemplate");
        String label = optionalText(node, "label");
        String description = optionalText(node, "description");

        Map<String, OntologyFunctionSpec.InputBinding> inputs = new LinkedHashMap<>();
        JsonNode inputsNode = node.get("inputs");
        if (inputsNode != null && !inputsNode.isNull()) {
            if (!inputsNode.isObject()) {
                throw new IllegalArgumentException("Function inputs must be an object for " + id);
            }
            var fields = inputsNode.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                String varName = entry.getKey();
                JsonNode bindingNode = entry.getValue();
                requireFields(bindingNode, INPUT_FIELDS, "input " + varName);
                OntologyFunctionSpec.InputSourceKind sourceKind =
                        OntologyFunctionSpec.InputSourceKind.valueOf(requiredText(bindingNode, "sourceKind"));
                String sourceRef = requiredText(bindingNode, "sourceRef");
                String datatype = optionalText(bindingNode, "datatype");
                inputs.put(varName, new OntologyFunctionSpec.InputBinding(varName, sourceKind, sourceRef, datatype));
            }
        }
        return new OntologyFunctionSpec(id, kind, targetClass, outputProp, returnDt, inputs, expression,
                pushdownMode, violationCode, messageTemplate, label, description);
    }

    public String toJson() throws IOException {
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(toJsonNode()) + "\n";
    }

    public ObjectNode toJsonNode() {
        ObjectNode root = JSON.createObjectNode().put("schemaVersion", SCHEMA_VERSION);
        ArrayNode arr = root.putArray("functions");
        for (OntologyFunctionSpec spec : functions.values()) {
            arr.add(specToJson(spec));
        }
        return root;
    }

    public static ObjectNode specToJson(OntologyFunctionSpec spec) {
        ObjectNode out = JSON.createObjectNode()
                .put("id", spec.getId())
                .put("kind", spec.getKind().name())
                .put("targetClassIri", spec.getTargetClassIri());
        if (!spec.getOutputPropertyIri().isEmpty()) {
            out.put("outputPropertyIri", spec.getOutputPropertyIri());
        }
        out.put("returnDatatype", spec.getReturnDatatype().stringValue());
        ObjectNode inputs = out.putObject("inputs");
        for (OntologyFunctionSpec.InputBinding b : spec.getInputs().values()) {
            ObjectNode bNode = inputs.putObject(b.getVarName())
                    .put("sourceKind", b.getSourceKind().name())
                    .put("sourceRef", b.getSourceRef());
            if (!b.getDatatype().isEmpty()) {
                bNode.put("datatype", b.getDatatype());
            }
        }
        out.put("expression", spec.getExpression())
                .put("pushdownMode", spec.getPushdownMode().name());
        if (!spec.getViolationCode().isEmpty()) {
            out.put("violationCode", spec.getViolationCode());
        }
        if (!spec.getMessageTemplate().isEmpty()) {
            out.put("messageTemplate", spec.getMessageTemplate());
        }
        out.put("label", spec.getLabel());
        if (!spec.getDescription().isEmpty()) {
            out.put("description", spec.getDescription());
        }
        return out;
    }

    public void validateVocabulary(Set<String> classes, Set<String> properties) {
        for (OntologyFunctionSpec spec : functions.values()) {
            if (!classes.contains(spec.getTargetClassIri())) {
                throw new IllegalArgumentException(
                        "Function '" + spec.getId() + "' references unknown target class " + spec.getTargetClassIri());
            }
            if (spec.getKind() == FunctionKind.DERIVED_PROPERTY
                    && !properties.contains(spec.getOutputPropertyIri())) {
                throw new IllegalArgumentException(
                        "Derived function '" + spec.getId() + "' references unknown output property "
                                + spec.getOutputPropertyIri());
            }
            for (OntologyFunctionSpec.InputBinding binding : spec.getInputs().values()) {
                if (binding.getSourceKind() == OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI
                        && !STANDARD_PROPERTIES.contains(binding.getSourceRef())
                        && !properties.contains(binding.getSourceRef())) {
                    throw new IllegalArgumentException(
                            "Function '" + spec.getId() + "' input '" + binding.getVarName()
                                    + "' references unknown property " + binding.getSourceRef());
                }
            }
        }
    }

    public boolean isEmpty() { return functions.isEmpty(); }
    public int size() { return functions.size(); }
    public Optional<OntologyFunctionSpec> get(String id) { return Optional.ofNullable(functions.get(id)); }
    public List<OntologyFunctionSpec> all() { return new ArrayList<>(functions.values()); }

    public List<OntologyFunctionSpec> derivedForClass(String targetClassIri) {
        return functions.values().stream()
                .filter(f -> f.getKind() == FunctionKind.DERIVED_PROPERTY && f.getTargetClassIri().equals(targetClassIri))
                .collect(Collectors.toUnmodifiableList());
    }

    public List<OntologyFunctionSpec> guardsForClass(String targetClassIri) {
        return functions.values().stream()
                .filter(f -> f.getKind() == FunctionKind.PRECONDITION_GUARD && f.getTargetClassIri().equals(targetClassIri))
                .collect(Collectors.toUnmodifiableList());
    }

    private static void requireFields(JsonNode node, Set<String> allowed, String context) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Expected JSON object for " + context);
        }
        var names = node.fieldNames();
        while (names.hasNext()) {
            String field = names.next();
            if (!allowed.contains(field)) {
                throw new IllegalArgumentException("Unknown field '" + field + "' in " + context);
            }
        }
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing required text field: " + field);
        }
        return value.textValue();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return "";
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException("Expected text field: " + field);
        }
        return value.textValue();
    }
}

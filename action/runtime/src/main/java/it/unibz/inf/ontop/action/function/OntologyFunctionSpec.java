package it.unibz.inf.ontop.action.function;

import com.ezylang.evalex.Expression;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Immutable specification of a deterministic Ontology Function (computed field or precondition guard). */
public final class OntologyFunctionSpec {
    public enum InputSourceKind {
        PROPERTY_IRI,
        ACTION_PARAM
    }

    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Pattern VAR_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,62}");
    private static final Pattern PARAM_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]{0,62})}");
    public static final Set<IRI> SUPPORTED_DATATYPES = Set.of(
            XSD.DECIMAL, XSD.INTEGER, XSD.STRING, XSD.BOOLEAN, XSD.DATETIME, XSD.DATE);

    public static final class InputBinding {
        private final String varName;
        private final InputSourceKind sourceKind;
        private final String sourceRef;
        private final String datatype;

        public InputBinding(String varName, InputSourceKind sourceKind, String sourceRef, String datatype) {
            if (varName == null || !VAR_PATTERN.matcher(varName).matches()
                    || EvalExSandboxConfiguration.isBuiltInConstant(varName)) {
                throw new IllegalArgumentException("Invalid function input variable name: " + varName);
            }
            this.varName = varName;
            this.sourceKind = Objects.requireNonNull(sourceKind, "sourceKind");
            if (sourceRef == null || sourceRef.isBlank()) {
                throw new IllegalArgumentException("Input binding sourceRef must not be blank for " + varName);
            }
            if (sourceKind == InputSourceKind.PROPERTY_IRI) {
                requireAbsoluteIri(sourceRef, "input property IRI for " + varName);
            } else if (!PARAM_PATTERN.matcher(sourceRef).matches()) {
                throw new IllegalArgumentException("Invalid action parameter reference: " + sourceRef);
            }
            this.sourceRef = sourceRef;
            this.datatype = datatype == null ? "" : datatype.strip();
        }

        public String getVarName() { return varName; }
        public InputSourceKind getSourceKind() { return sourceKind; }
        public String getSourceRef() { return sourceRef; }
        public String getDatatype() { return datatype; }
    }

    private final String id;
    private final FunctionKind kind;
    private final String targetClassIri;
    private final String outputPropertyIri;
    private final IRI returnDatatype;
    private final Map<String, InputBinding> inputs;
    private final String expression;
    private final Expression compiledExpression;
    private final PushdownMode pushdownMode;
    private final String violationCode;
    private final String messageTemplate;
    private final String label;
    private final String description;

    public OntologyFunctionSpec(String id,
                                FunctionKind kind,
                                String targetClassIri,
                                String outputPropertyIri,
                                IRI returnDatatype,
                                Map<String, InputBinding> inputs,
                                String expression,
                                PushdownMode pushdownMode,
                                String violationCode,
                                String messageTemplate,
                                String label,
                                String description) {
        if (id == null || !ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("Function id must match [a-z][a-z0-9_]{0,62}: " + id);
        }
        this.id = id;
        this.kind = Objects.requireNonNull(kind, "kind");
        requireAbsoluteIri(targetClassIri, "targetClassIri");
        this.targetClassIri = targetClassIri;
        if (kind == FunctionKind.DERIVED_PROPERTY) {
            requireAbsoluteIri(outputPropertyIri, "outputPropertyIri");
            this.outputPropertyIri = outputPropertyIri;
        } else {
            this.outputPropertyIri = outputPropertyIri == null ? "" : outputPropertyIri.strip();
            if (!this.outputPropertyIri.isEmpty()) {
                requireAbsoluteIri(this.outputPropertyIri, "outputPropertyIri");
            }
        }
        if (returnDatatype == null || !SUPPORTED_DATATYPES.contains(returnDatatype)) {
            throw new IllegalArgumentException("Unsupported returnDatatype: " + returnDatatype);
        }
        if (kind == FunctionKind.PRECONDITION_GUARD && !XSD.BOOLEAN.equals(returnDatatype)) {
            throw new IllegalArgumentException("PRECONDITION_GUARD must return xsd:boolean");
        }
        this.returnDatatype = returnDatatype;

        Map<String, InputBinding> ordered = new LinkedHashMap<>();
        if (inputs != null) {
            for (Map.Entry<String, InputBinding> entry : inputs.entrySet()) {
                InputBinding binding = Objects.requireNonNull(entry.getValue(), "input binding");
                if (!binding.getVarName().equals(entry.getKey())) {
                    throw new IllegalArgumentException("Input map key must match binding varName: " + entry.getKey());
                }
                ordered.put(entry.getKey(), binding);
            }
        }
        this.inputs = Collections.unmodifiableMap(ordered);
        this.expression = expression == null ? "" : expression.strip();
        this.compiledExpression = EvalExSandboxConfiguration.parseAndValidate(this.expression, this.inputs.keySet());
        this.pushdownMode = pushdownMode == null ? PushdownMode.AUTO : pushdownMode;

        if (kind == FunctionKind.PRECONDITION_GUARD) {
            if (violationCode == null || !CODE_PATTERN.matcher(violationCode).matches()) {
                throw new IllegalArgumentException("PRECONDITION_GUARD requires violationCode matching [A-Z][A-Z0-9_]{1,63}");
            }
            this.violationCode = violationCode;
        } else {
            this.violationCode = violationCode == null ? "" : violationCode.strip();
        }
        this.messageTemplate = messageTemplate == null ? "" : messageTemplate;
        if (this.messageTemplate.length() > 500 || this.messageTemplate.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("messageTemplate exceeds 500 characters");
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(this.messageTemplate);
        while (matcher.find()) {
            String placeholder = matcher.group(1);
            if (!this.inputs.containsKey(placeholder)
                    && !"id".equals(placeholder)
                    && !"violationCode".equals(placeholder)) {
                throw new IllegalArgumentException("Unknown messageTemplate placeholder {" + placeholder + "}");
            }
        }
        String trimmedLabel = label == null ? "" : label.strip();
        if (trimmedLabel.length() > 160) {
            throw new IllegalArgumentException("Function label exceeds 160 characters");
        }
        this.label = trimmedLabel.isEmpty() ? id : trimmedLabel;
        String trimmedDesc = description == null ? "" : description.strip();
        if (trimmedDesc.length() > 500) {
            throw new IllegalArgumentException("Function description exceeds 500 characters");
        }
        this.description = trimmedDesc;
    }

    public static IRI parseSupportedDatatype(String iriString) {
        if (iriString == null || iriString.isBlank()) {
            throw new IllegalArgumentException("returnDatatype must not be blank");
        }
        IRI iri = RDF.createIRI(iriString.strip());
        if (!SUPPORTED_DATATYPES.contains(iri)) {
            throw new IllegalArgumentException("Unsupported returnDatatype: " + iriString);
        }
        return iri;
    }

    private static void requireAbsoluteIri(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 2048 || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Expected absolute IRI for " + field);
        }
        URI uri = URI.create(value);
        if (!uri.isAbsolute()) {
            throw new IllegalArgumentException("Expected absolute IRI for " + field + ": " + value);
        }
        RDF.createIRI(value);
    }

    public String getId() { return id; }
    public FunctionKind getKind() { return kind; }
    public String getTargetClassIri() { return targetClassIri; }
    public String getOutputPropertyIri() { return outputPropertyIri; }
    public IRI getReturnDatatype() { return returnDatatype; }
    public Map<String, InputBinding> getInputs() { return inputs; }
    public String getExpression() { return expression; }
    public Expression getCompiledExpression() { return compiledExpression; }
    public PushdownMode getPushdownMode() { return pushdownMode; }
    public String getViolationCode() { return violationCode; }
    public String getMessageTemplate() { return messageTemplate; }
    public String getLabel() { return label; }
    public String getDescription() { return description; }
}

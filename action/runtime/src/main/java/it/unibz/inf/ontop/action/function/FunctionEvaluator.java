package it.unibz.inf.ontop.action.function;

import com.ezylang.evalex.EvaluationException;
import com.ezylang.evalex.Expression;
import com.ezylang.evalex.data.DataAccessorIfc;
import com.ezylang.evalex.data.EvaluationValue;
import com.ezylang.evalex.parser.ParseException;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Authoritative deterministic evaluator for Ontology Functions over RDF4J Values. */
public final class FunctionEvaluator {
    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]{0,62})}");

    private FunctionEvaluator() {}

    public static final class GuardOutcome {
        private final boolean passed;
        private final String functionId;
        private final String violationCode;
        private final String message;

        public GuardOutcome(boolean passed, String functionId, String violationCode, String message) {
            this.passed = passed;
            this.functionId = functionId;
            this.violationCode = violationCode;
            this.message = message;
        }

        public boolean isPassed() { return passed; }
        public String getFunctionId() { return functionId; }
        public String getViolationCode() { return violationCode; }
        public String getMessage() { return message; }
    }

    public static Literal evaluateDerived(OntologyFunctionSpec spec, Map<String, Value> bindings) {
        EvaluationValue raw = evaluateRaw(spec, bindings);
        if (raw == null || raw.isNullValue()) {
            return null;
        }
        return normalizeOutput(raw, spec.getReturnDatatype());
    }

    public static GuardOutcome evaluateGuard(OntologyFunctionSpec spec, Map<String, Value> bindings) {
        if (spec.getKind() != FunctionKind.PRECONDITION_GUARD) {
            throw new IllegalArgumentException("Expected PRECONDITION_GUARD function: " + spec.getId());
        }
        EvaluationValue raw = evaluateRaw(spec, bindings);
        boolean passed = raw != null && !raw.isNullValue() && raw.isBooleanValue() && Boolean.TRUE.equals(raw.getBooleanValue());
        String msg = passed ? "" : renderMessage(spec, bindings);
        return new GuardOutcome(passed, spec.getId(), spec.getViolationCode(), msg);
    }

    public static EvaluationValue evaluateRaw(OntologyFunctionSpec spec, Map<String, Value> bindings) {
        Map<String, EvaluationValue> typedValues = new LinkedHashMap<>();
        for (String varName : spec.getInputs().keySet()) {
            Value value = bindings == null ? null : bindings.get(varName);
            typedValues.put(varName, toEvaluationValue(varName, value));
        }
        StrictDataAccessor accessor = new StrictDataAccessor(spec.getInputs().keySet(), typedValues);
        try {
            Expression expr = spec.getCompiledExpression().copy(accessor);
            return expr.evaluate();
        } catch (EvaluationException | ParseException e) {
            throw new IllegalArgumentException(
                    "Function '" + spec.getId() + "' evaluation failed: " + e.getMessage(), e);
        }
    }

    public static String renderMessage(OntologyFunctionSpec spec, Map<String, Value> bindings) {
        String template = spec.getMessageTemplate();
        if (template == null || template.isBlank()) {
            return spec.getViolationCode() + ": precondition " + spec.getId() + " failed";
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement;
            if ("id".equals(key)) {
                replacement = spec.getId();
            } else if ("violationCode".equals(key)) {
                replacement = spec.getViolationCode();
            } else {
                Value val = bindings == null ? null : bindings.get(key);
                replacement = val == null ? "null" : val.stringValue();
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static EvaluationValue toEvaluationValue(String varName, Value value) {
        if (value == null) {
            return EvaluationValue.nullValue();
        }
        if (value instanceof IRI) {
            String text = value.stringValue();
            checkLength(varName, text);
            return EvaluationValue.stringValue(text);
        }
        if (value instanceof Literal) {
            Literal lit = (Literal) value;
            IRI dt = lit.getDatatype();
            String label = lit.getLabel();
            checkLength(varName, label);
            if (XSD.BOOLEAN.equals(dt)) {
                String norm = label.strip().toLowerCase(Locale.ROOT);
                if ("true".equals(norm) || "1".equals(norm)) {
                    return EvaluationValue.booleanValue(Boolean.TRUE);
                }
                if ("false".equals(norm) || "0".equals(norm)) {
                    return EvaluationValue.booleanValue(Boolean.FALSE);
                }
                throw new IllegalArgumentException("Invalid boolean input for " + varName + ": " + label);
            }
            if (XSD.DECIMAL.equals(dt) || XSD.INTEGER.equals(dt) || XSD.INT.equals(dt) || XSD.LONG.equals(dt)
                    || XSD.SHORT.equals(dt) || XSD.BYTE.equals(dt) || XSD.DOUBLE.equals(dt) || XSD.FLOAT.equals(dt)
                    || XSD.NON_NEGATIVE_INTEGER.equals(dt) || XSD.POSITIVE_INTEGER.equals(dt)) {
                return EvaluationValue.numberValue(new BigDecimal(label.strip()));
            }
            if (XSD.DATETIME.equals(dt)) {
                Instant instant = OffsetDateTime.parse(label.strip()).toInstant();
                return EvaluationValue.dateTimeValue(instant);
            }
            if (XSD.DATE.equals(dt)) {
                Instant instant = LocalDate.parse(label.strip()).atStartOfDay(ZoneOffset.UTC).toInstant();
                return EvaluationValue.dateTimeValue(instant);
            }
            return EvaluationValue.stringValue(label);
        }
        String text = value.stringValue();
        checkLength(varName, text);
        return EvaluationValue.stringValue(text);
    }

    private static Literal normalizeOutput(EvaluationValue raw, IRI datatype) {
        if (XSD.BOOLEAN.equals(datatype)) {
            if (!raw.isBooleanValue()) {
                throw new IllegalArgumentException("Expected boolean result, got " + raw.getDataType());
            }
            return RDF.createLiteral(Boolean.TRUE.equals(raw.getBooleanValue()));
        }
        if (XSD.DECIMAL.equals(datatype)) {
            BigDecimal bd = requireNumber(raw);
            String formatted = formatDecimal(bd);
            return RDF.createLiteral(formatted, XSD.DECIMAL);
        }
        if (XSD.INTEGER.equals(datatype)) {
            BigDecimal bd = requireNumber(raw);
            BigDecimal rounded = bd.setScale(0, RoundingMode.HALF_EVEN);
            return RDF.createLiteral(rounded.toBigIntegerExact().toString(), XSD.INTEGER);
        }
        if (XSD.STRING.equals(datatype)) {
            String s = raw.getStringValue();
            if (s.length() > EvalExSandboxConfiguration.MAX_STRING_LENGTH) {
                throw new IllegalArgumentException("Function string output exceeds limit");
            }
            return RDF.createLiteral(s, XSD.STRING);
        }
        if (XSD.DATETIME.equals(datatype)) {
            Instant instant = requireInstant(raw);
            String iso = instant.atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            return RDF.createLiteral(iso, XSD.DATETIME);
        }
        if (XSD.DATE.equals(datatype)) {
            Instant instant = requireInstant(raw);
            String iso = instant.atOffset(ZoneOffset.UTC).toLocalDate().toString();
            return RDF.createLiteral(iso, XSD.DATE);
        }
        throw new IllegalArgumentException("Unsupported output datatype: " + datatype);
    }

    private static BigDecimal requireNumber(EvaluationValue raw) {
        if (raw.isNumberValue()) {
            return raw.getNumberValue();
        }
        if (raw.isStringValue()) {
            return new BigDecimal(raw.getStringValue().strip());
        }
        throw new IllegalArgumentException("Expected numeric result, got " + raw.getDataType());
    }

    private static Instant requireInstant(EvaluationValue raw) {
        if (raw.isDateTimeValue()) {
            return raw.getDateTimeValue();
        }
        if (raw.isStringValue()) {
            String s = raw.getStringValue().strip();
            if (s.length() == 10) {
                return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant();
            }
            return OffsetDateTime.parse(s).toInstant();
        }
        throw new IllegalArgumentException("Expected date/dateTime result, got " + raw.getDataType());
    }

    public static String formatDecimal(BigDecimal bd) {
        if (bd.compareTo(BigDecimal.ZERO) == 0) {
            return "0";
        }
        return bd.stripTrailingZeros().toPlainString();
    }

    private static void checkLength(String varName, String text) {
        if (text != null && text.length() > EvalExSandboxConfiguration.MAX_STRING_LENGTH) {
            throw new IllegalArgumentException(
                    "Input '" + varName + "' exceeds " + EvalExSandboxConfiguration.MAX_STRING_LENGTH + " characters");
        }
    }

    private static final class StrictDataAccessor implements DataAccessorIfc {
        private final Set<String> allowed;
        private final Map<String, EvaluationValue> values;

        StrictDataAccessor(Set<String> allowed, Map<String, EvaluationValue> values) {
            this.allowed = Collections.unmodifiableSet(allowed);
            this.values = Collections.unmodifiableMap(values);
        }

        @Override
        public EvaluationValue getData(String variable) {
            if (!allowed.contains(variable)) {
                throw new IllegalArgumentException("Dynamic variable resolution is disabled: " + variable);
            }
            EvaluationValue v = values.get(variable);
            return v == null ? EvaluationValue.nullValue() : v;
        }

        @Override
        public void setData(String variable, EvaluationValue value) {
            throw new UnsupportedOperationException("Expressions are pure and read-only");
        }
    }
}

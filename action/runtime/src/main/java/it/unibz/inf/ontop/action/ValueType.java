package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.datatypes.XMLDatatypeUtil;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

enum ValueType {
    RESOURCE(null), STRING(XSD.STRING), BOOLEAN(XSD.BOOLEAN), INTEGER(XSD.INTEGER),
    DECIMAL(XSD.DECIMAL), DATE(XSD.DATE), DATETIME(XSD.DATETIME);

    static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();
    final IRI datatype;

    ValueType(IRI datatype) {
        this.datatype = datatype;
    }

    static ValueType forDatatype(IRI datatype) {
        for (ValueType type : values()) {
            if (datatype.equals(type.datatype)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unsupported Action datatype " + datatype);
    }

    static IRI iri(String value) {
        if (!validText(value, 2048) || !URI.create(value).isAbsolute()) {
            throw new IllegalArgumentException("Expected an absolute IRI");
        }
        return RDF.createIRI(value);
    }

    static boolean validText(String value, int maxLength) {
        return value != null && value.indexOf('\0') < 0 && value.codePointCount(0, value.length()) <= maxLength
                && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    Value canonical(Value value) {
        if (this == RESOURCE && value instanceof IRI) {
            return iri(value.stringValue());
        }
        if (!(value instanceof Literal) || datatype == null || !datatype.equals(((Literal) value).getDatatype())) {
            throw new IllegalArgumentException("Unexpected RDF term type");
        }
        String text = value.stringValue();
        if (!validText(text, 4096) || !XMLDatatypeUtil.isValidValue(text, datatype)) {
            throw new IllegalArgumentException("Invalid RDF literal");
        }
        switch (this) {
            case INTEGER:
                text = new BigInteger(text.strip()).toString();
                break;
            case DECIMAL:
                text = new BigDecimal(text.strip()).stripTrailingZeros().toPlainString();
                break;
            case BOOLEAN:
                text = XMLDatatypeUtil.normalizeBoolean(text);
                break;
            case DATE:
                text = LocalDate.parse(text).toString();
                break;
            case DATETIME:
                text = OffsetDateTime.parse(text).withOffsetSameInstant(ZoneOffset.UTC)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                break;
            default:
                break;
        }
        return RDF.createLiteral(text, datatype);
    }

    Value validate(Value value, ActionPlan.Parameter parameter) {
        Value canonical = canonical(value);
        if (canonical.stringValue().codePointCount(0, canonical.stringValue().length()) > parameter.maxLength
                || (!parameter.allowed.isEmpty() && !parameter.allowed.contains(canonical))) {
            throw new IllegalArgumentException("Value violates the parameter constraints");
        }
        if (parameter.min != null || parameter.max != null) {
            BigDecimal number = new BigDecimal(canonical.stringValue());
            if ((parameter.min != null && number.compareTo(parameter.min) < 0)
                    || (parameter.max != null && number.compareTo(parameter.max) > 0)) {
                throw new IllegalArgumentException("Value is outside the parameter bounds");
            }
        }
        return canonical;
    }

    boolean supports(JDBCType type) {
        switch (this) {
            case STRING:
            case RESOURCE:
                return type == JDBCType.VARCHAR;
            case BOOLEAN:
                return type == JDBCType.BOOLEAN;
            case INTEGER:
                return type == JDBCType.INTEGER || type == JDBCType.BIGINT;
            case DECIMAL:
                return type == JDBCType.DECIMAL || type == JDBCType.NUMERIC;
            case DATE:
                return type == JDBCType.DATE;
            case DATETIME:
                return type == JDBCType.TIMESTAMP_WITH_TIMEZONE;
            default:
                throw new IllegalStateException();
        }
    }

    static ValueType of(Value value) {
        if (value instanceof IRI) {
            return RESOURCE;
        }
        if (value instanceof Literal) {
            return forDatatype(((Literal) value).getDatatype());
        }
        throw new IllegalArgumentException("Expected an IRI or a typed literal");
    }

    static Object jdbcValue(Value value, JDBCType type) {
        String text = value.stringValue();
        switch (type) {
            case VARCHAR: return text;
            case INTEGER: return new BigInteger(text).intValueExact();
            case BIGINT: return new BigInteger(text).longValueExact();
            case DECIMAL:
            case NUMERIC: return new BigDecimal(text);
            case BOOLEAN: return Boolean.valueOf(text.toLowerCase(Locale.ROOT));
            case DATE: return LocalDate.parse(text);
            case TIMESTAMP_WITH_TIMEZONE: return OffsetDateTime.parse(text);
            default: throw new IllegalArgumentException("Unsupported JDBC type " + type);
        }
    }

    static void bind(PreparedStatement statement, int index, JDBCType type, Object value) throws SQLException {
        if (value == null) {
            statement.setNull(index, type.getVendorTypeNumber());
        } else {
            statement.setObject(index, value, type.getVendorTypeNumber());
        }
    }
}

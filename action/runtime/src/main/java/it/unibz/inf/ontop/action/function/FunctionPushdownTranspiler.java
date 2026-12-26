package it.unibz.inf.ontop.action.function;

import com.ezylang.evalex.parser.ASTNode;
import com.ezylang.evalex.parser.ParseException;
import com.ezylang.evalex.parser.Token;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** AST-based pushdown transpiler from sandboxed EvalEx expressions to SQL and SPARQL BIND. */
public final class FunctionPushdownTranspiler {
    private static final Pattern SPARQL_VAR = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private FunctionPushdownTranspiler() {}

    public static Optional<String> toSqlExpression(OntologyFunctionSpec spec,
                                                   Map<String, String> varToQuotedCol,
                                                   String sqlDialect) {
        if (spec == null || spec.getPushdownMode() == PushdownMode.MEMORY_ONLY) {
            return Optional.empty();
        }
        ASTNode root;
        try {
            root = spec.getCompiledExpression().getAbstractSyntaxTree();
        } catch (ParseException e) {
            return Optional.empty();
        }
        if (root == null) {
            return Optional.empty();
        }
        String dialect = sqlDialect == null ? "duckdb" : sqlDialect.toLowerCase(Locale.ROOT);
        return visitSql(root, spec, varToQuotedCol, dialect);
    }

    public static Optional<String> toSparqlBind(OntologyFunctionSpec spec,
                                                Map<String, String> varToSparqlVar,
                                                String targetVar) {
        if (spec == null || spec.getPushdownMode() == PushdownMode.MEMORY_ONLY) {
            return Optional.empty();
        }
        String cleanTarget = stripVarPrefix(targetVar);
        if (!SPARQL_VAR.matcher(cleanTarget).matches()) {
            return Optional.empty();
        }
        ASTNode root;
        try {
            root = spec.getCompiledExpression().getAbstractSyntaxTree();
        } catch (ParseException e) {
            return Optional.empty();
        }
        if (root == null) {
            return Optional.empty();
        }
        return visitSparql(root, spec, varToSparqlVar).map(expr -> "BIND(" + expr + " AS ?" + cleanTarget + ")");
    }

    private static Optional<String> visitSql(ASTNode node,
                                             OntologyFunctionSpec spec,
                                             Map<String, String> varToCol,
                                             String dialect) {
        Token token = node.getToken();
        String val = token.getValue();
        List<ASTNode> params = node.getParameters();
        switch (token.getType()) {
            case NUMBER_LITERAL:
                return Optional.of(val);
            case STRING_LITERAL:
                return Optional.of(sqlStringLiteral(val));
            case VARIABLE_OR_CONSTANT: {
                String upper = val.toUpperCase(Locale.ROOT);
                if ("TRUE".equals(upper) || "FALSE".equals(upper) || "NULL".equals(upper)) {
                    return Optional.of(upper);
                }
                OntologyFunctionSpec.InputBinding binding = spec.getInputs().get(val);
                if (binding == null || binding.getSourceKind() != OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                    return Optional.empty();
                }
                String col = varToCol == null ? null : varToCol.get(val);
                if (col == null || col.isBlank()) {
                    return Optional.empty();
                }
                return Optional.of(col);
            }
            case PREFIX_OPERATOR: {
                if (params.size() != 1) return Optional.empty();
                Optional<String> operand = visitSql(params.get(0), spec, varToCol, dialect);
                if (operand.isEmpty()) return Optional.empty();
                if ("+".equals(val)) return Optional.of("(+" + operand.get() + ")");
                if ("-".equals(val)) return Optional.of("(-" + operand.get() + ")");
                if ("!".equals(val)) return Optional.of("(NOT " + operand.get() + ")");
                return Optional.empty();
            }
            case INFIX_OPERATOR: {
                if (params.size() != 2) return Optional.empty();
                Optional<String> left = visitSql(params.get(0), spec, varToCol, dialect);
                Optional<String> right = visitSql(params.get(1), spec, varToCol, dialect);
                if (left.isEmpty() || right.isEmpty()) return Optional.empty();
                String sqlOp;
                switch (val) {
                    case "+": case "-": case "*": case "/": case "%":
                    case "<": case "<=": case ">": case ">=":
                        sqlOp = val;
                        break;
                    case "==":
                        sqlOp = "=";
                        break;
                    case "!=":
                        sqlOp = "<>";
                        break;
                    case "&&":
                        sqlOp = "AND";
                        break;
                    case "||":
                        sqlOp = "OR";
                        break;
                    default:
                        return Optional.empty();
                }
                return Optional.of("(" + left.get() + " " + sqlOp + " " + right.get() + ")");
            }
            case FUNCTION: {
                String fn = val.toUpperCase(Locale.ROOT);
                List<String> args = new ArrayList<>(params.size());
                for (ASTNode p : params) {
                    Optional<String> rendered = visitSql(p, spec, varToCol, dialect);
                    if (rendered.isEmpty()) return Optional.empty();
                    args.add(rendered.get());
                }
                switch (fn) {
                    case "IF":
                        if (args.size() != 3) return Optional.empty();
                        return Optional.of("(CASE WHEN " + args.get(0) + " THEN " + args.get(1)
                                + " ELSE " + args.get(2) + " END)");
                    case "COALESCE":
                        if (args.isEmpty()) return Optional.empty();
                        return Optional.of("COALESCE(" + String.join(", ", args) + ")");
                    case "UPPER":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("UPPER(" + args.get(0) + ")");
                    case "LOWER":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("LOWER(" + args.get(0) + ")");
                    case "ABS":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("ABS(" + args.get(0) + ")");
                    case "STR_LEN":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("LENGTH(" + args.get(0) + ")");
                    case "ROUND":
                        if (args.size() != 2) return Optional.empty();
                        if ("postgresql".equals(dialect)) {
                            return Optional.of("ROUND(CAST(" + args.get(0) + " AS NUMERIC), " + args.get(1) + ")");
                        }
                        return Optional.of("ROUND(" + args.get(0) + ", " + args.get(1) + ")");
                    case "MIN":
                        if (args.size() != 2) return Optional.empty();
                        return Optional.of("LEAST(" + args.get(0) + ", " + args.get(1) + ")");
                    case "MAX":
                        if (args.size() != 2) return Optional.empty();
                        return Optional.of("GREATEST(" + args.get(0) + ", " + args.get(1) + ")");
                    default:
                        return Optional.empty();
                }
            }
            default:
                return Optional.empty();
        }
    }

    private static Optional<String> visitSparql(ASTNode node,
                                                OntologyFunctionSpec spec,
                                                Map<String, String> varToSparqlVar) {
        Token token = node.getToken();
        String val = token.getValue();
        List<ASTNode> params = node.getParameters();
        switch (token.getType()) {
            case NUMBER_LITERAL:
                return Optional.of(val);
            case STRING_LITERAL:
                return Optional.of(sparqlStringLiteral(val));
            case VARIABLE_OR_CONSTANT: {
                String upper = val.toUpperCase(Locale.ROOT);
                if ("TRUE".equals(upper)) return Optional.of("true");
                if ("FALSE".equals(upper)) return Optional.of("false");
                if ("NULL".equals(upper)) return Optional.empty();
                OntologyFunctionSpec.InputBinding binding = spec.getInputs().get(val);
                if (binding == null || binding.getSourceKind() != OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI) {
                    return Optional.empty();
                }
                String rawVar = varToSparqlVar == null ? null : varToSparqlVar.get(val);
                String cleanVar = stripVarPrefix(rawVar);
                if (!SPARQL_VAR.matcher(cleanVar).matches()) {
                    return Optional.empty();
                }
                return Optional.of("?" + cleanVar);
            }
            case PREFIX_OPERATOR: {
                if (params.size() != 1) return Optional.empty();
                Optional<String> operand = visitSparql(params.get(0), spec, varToSparqlVar);
                if (operand.isEmpty()) return Optional.empty();
                if ("+".equals(val) || "-".equals(val) || "!".equals(val)) {
                    return Optional.of("(" + val + operand.get() + ")");
                }
                return Optional.empty();
            }
            case INFIX_OPERATOR: {
                if (params.size() != 2 || "%".equals(val)) return Optional.empty();
                Optional<String> left = visitSparql(params.get(0), spec, varToSparqlVar);
                Optional<String> right = visitSparql(params.get(1), spec, varToSparqlVar);
                if (left.isEmpty() || right.isEmpty()) return Optional.empty();
                String spOp;
                switch (val) {
                    case "+": case "-": case "*": case "/":
                    case "<": case "<=": case ">": case ">=":
                    case "!=": case "&&": case "||":
                        spOp = val;
                        break;
                    case "==":
                        spOp = "=";
                        break;
                    default:
                        return Optional.empty();
                }
                return Optional.of("(" + left.get() + " " + spOp + " " + right.get() + ")");
            }
            case FUNCTION: {
                String fn = val.toUpperCase(Locale.ROOT);
                List<String> args = new ArrayList<>(params.size());
                for (ASTNode p : params) {
                    Optional<String> rendered = visitSparql(p, spec, varToSparqlVar);
                    if (rendered.isEmpty()) return Optional.empty();
                    args.add(rendered.get());
                }
                switch (fn) {
                    case "IF":
                        if (args.size() != 3) return Optional.empty();
                        return Optional.of("IF(" + args.get(0) + ", " + args.get(1) + ", " + args.get(2) + ")");
                    case "COALESCE":
                        if (args.isEmpty()) return Optional.empty();
                        return Optional.of("COALESCE(" + String.join(", ", args) + ")");
                    case "UPPER":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("UCASE(" + args.get(0) + ")");
                    case "LOWER":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("LCASE(" + args.get(0) + ")");
                    case "ABS":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("ABS(" + args.get(0) + ")");
                    case "STR_LEN":
                        if (args.size() != 1) return Optional.empty();
                        return Optional.of("STRLEN(" + args.get(0) + ")");
                    case "STR_CONTAINS":
                        if (args.size() != 2) return Optional.empty();
                        return Optional.of("CONTAINS(" + args.get(0) + ", " + args.get(1) + ")");
                    case "STR_STARTS_WITH":
                        if (args.size() != 2) return Optional.empty();
                        return Optional.of("STRSTARTS(" + args.get(0) + ", " + args.get(1) + ")");
                    case "MIN":
                        if (args.size() != 2) return Optional.empty();
                        return Optional.of("IF(" + args.get(0) + " <= " + args.get(1) + ", "
                                + args.get(0) + ", " + args.get(1) + ")");
                    case "MAX":
                        if (args.size() != 2) return Optional.empty();
                        return Optional.of("IF(" + args.get(0) + " >= " + args.get(1) + ", "
                                + args.get(0) + ", " + args.get(1) + ")");
                    case "ROUND": {
                        if (args.size() != 2) return Optional.empty();
                        ASTNode scaleNode = params.get(1);
                        if (scaleNode.getToken().getType() != Token.TokenType.NUMBER_LITERAL) {
                            return Optional.empty();
                        }
                        int scale;
                        try {
                            scale = new BigDecimal(scaleNode.getToken().getValue()).intValueExact();
                        } catch (ArithmeticException | NumberFormatException e) {
                            return Optional.empty();
                        }
                        if (scale == 0) {
                            return Optional.of("ROUND(" + args.get(0) + ")");
                        }
                        if (scale >= 1 && scale <= 6) {
                            long factor = 1L;
                            for (int i = 0; i < scale; i++) factor *= 10L;
                            return Optional.of("(ROUND(" + args.get(0) + " * " + factor + ") / " + factor + ".0)");
                        }
                        return Optional.empty();
                    }
                    default:
                        return Optional.empty();
                }
            }
            default:
                return Optional.empty();
        }
    }

    private static String stripVarPrefix(String name) {
        if (name == null) return "";
        String s = name.strip();
        if (s.startsWith("?") || s.startsWith("$")) return s.substring(1);
        return s;
    }

    private static String sqlStringLiteral(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static String sparqlStringLiteral(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c); break;
            }
        }
        sb.append('"');
        return sb.toString();
    }
}

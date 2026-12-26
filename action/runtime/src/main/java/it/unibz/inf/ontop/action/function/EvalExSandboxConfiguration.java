package it.unibz.inf.ontop.action.function;

import com.ezylang.evalex.Expression;
import com.ezylang.evalex.config.ExpressionConfiguration;
import com.ezylang.evalex.config.MapBasedFunctionDictionary;
import com.ezylang.evalex.config.MapBasedOperatorDictionary;
import com.ezylang.evalex.data.EvaluationValue;
import com.ezylang.evalex.functions.AbstractFunction;
import com.ezylang.evalex.functions.FunctionParameter;
import com.ezylang.evalex.functions.basic.AbsFunction;
import com.ezylang.evalex.functions.basic.CoalesceFunction;
import com.ezylang.evalex.functions.basic.IfFunction;
import com.ezylang.evalex.functions.basic.MaxFunction;
import com.ezylang.evalex.functions.basic.MinFunction;
import com.ezylang.evalex.functions.basic.RoundFunction;
import com.ezylang.evalex.operators.arithmetic.InfixDivisionOperator;
import com.ezylang.evalex.operators.arithmetic.InfixMinusOperator;
import com.ezylang.evalex.operators.arithmetic.InfixModuloOperator;
import com.ezylang.evalex.operators.arithmetic.InfixMultiplicationOperator;
import com.ezylang.evalex.operators.arithmetic.InfixPlusOperator;
import com.ezylang.evalex.operators.arithmetic.PrefixMinusOperator;
import com.ezylang.evalex.operators.arithmetic.PrefixPlusOperator;
import com.ezylang.evalex.operators.booleans.InfixAndOperator;
import com.ezylang.evalex.operators.booleans.InfixEqualsOperator;
import com.ezylang.evalex.operators.booleans.InfixGreaterEqualsOperator;
import com.ezylang.evalex.operators.booleans.InfixGreaterOperator;
import com.ezylang.evalex.operators.booleans.InfixLessEqualsOperator;
import com.ezylang.evalex.operators.booleans.InfixLessOperator;
import com.ezylang.evalex.operators.booleans.InfixNotEqualsOperator;
import com.ezylang.evalex.operators.booleans.InfixOrOperator;
import com.ezylang.evalex.operators.booleans.PrefixNotOperator;
import com.ezylang.evalex.parser.ASTNode;
import com.ezylang.evalex.parser.ParseException;
import com.ezylang.evalex.parser.Token;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Frozen deterministic EvalEx 3.8.0 configuration with strict operator/function allowlists. */
public final class EvalExSandboxConfiguration {
    public static final int MAX_AST_NODES = 128;
    public static final int MAX_EXPRESSION_LENGTH = 4096;
    public static final int MAX_STRING_LENGTH = 4096;
    public static final Set<String> BUILT_IN_CONSTANTS = Set.of("TRUE", "FALSE", "NULL");

    public static final ExpressionConfiguration INSTANCE = buildFrozen();

    private EvalExSandboxConfiguration() {}

    @SuppressWarnings("unchecked")
    private static ExpressionConfiguration buildFrozen() {
        var operators = MapBasedOperatorDictionary.ofOperators(
                Map.entry("+", new PrefixPlusOperator()),
                Map.entry("-", new PrefixMinusOperator()),
                Map.entry("!", new PrefixNotOperator()),
                Map.entry("+", new InfixPlusOperator()),
                Map.entry("-", new InfixMinusOperator()),
                Map.entry("*", new InfixMultiplicationOperator()),
                Map.entry("/", new InfixDivisionOperator()),
                Map.entry("%", new InfixModuloOperator()),
                Map.entry("==", new InfixEqualsOperator()),
                Map.entry("!=", new InfixNotEqualsOperator()),
                Map.entry("<", new InfixLessOperator()),
                Map.entry("<=", new InfixLessEqualsOperator()),
                Map.entry(">", new InfixGreaterOperator()),
                Map.entry(">=", new InfixGreaterEqualsOperator()),
                Map.entry("&&", new InfixAndOperator()),
                Map.entry("||", new InfixOrOperator()));

        var functions = MapBasedFunctionDictionary.ofFunctions(
                Map.entry("IF", new IfFunction()),
                Map.entry("COALESCE", new CoalesceFunction()),
                Map.entry("MIN", new MinFunction()),
                Map.entry("MAX", new MaxFunction()),
                Map.entry("ABS", new AbsFunction()),
                Map.entry("ROUND", new RoundFunction()),
                Map.entry("STR_LEN", new StrLenFunction()),
                Map.entry("STR_CONTAINS", new StrContainsFunction()),
                Map.entry("STR_STARTS_WITH", new StrStartsWithFunction()),
                Map.entry("UPPER", new UpperFunction()),
                Map.entry("LOWER", new LowerFunction()));

        return ExpressionConfiguration.builder()
                .operatorDictionary(operators)
                .functionDictionary(functions)
                .mathContext(MathContext.DECIMAL128)
                .arraysAllowed(false)
                .structuresAllowed(false)
                .binaryAllowed(false)
                .implicitMultiplicationAllowed(false)
                .singleQuoteStringLiteralsAllowed(true)
                .allowOverwriteConstants(false)
                .lenientMode(false)
                .zoneId(ZoneOffset.UTC)
                .locale(Locale.ROOT)
                .maxRecursionDepth(64)
                .defaultConstants(Map.of(
                        "TRUE", EvaluationValue.booleanValue(Boolean.TRUE),
                        "FALSE", EvaluationValue.booleanValue(Boolean.FALSE),
                        "NULL", EvaluationValue.nullValue()))
                .build();
    }

    public static Expression parseAndValidate(String expressionText, Set<String> allowedVariables) {
        if (expressionText == null || expressionText.isBlank()) {
            throw new IllegalArgumentException("Expression must not be blank");
        }
        if (expressionText.length() > MAX_EXPRESSION_LENGTH || expressionText.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Expression exceeds " + MAX_EXPRESSION_LENGTH + " characters");
        }
        Expression expr = new Expression(expressionText, INSTANCE);
        List<ASTNode> allNodes;
        Set<String> usedVariables;
        try {
            expr.validate();
            allNodes = expr.getAllASTNodes();
            usedVariables = expr.getUsedVariables();
        } catch (ParseException e) {
            throw new IllegalArgumentException("Invalid expression syntax: " + e.getMessage(), e);
        }
        if (allNodes.isEmpty() || allNodes.size() > MAX_AST_NODES) {
            throw new IllegalArgumentException(
                    "Expression AST node count (" + allNodes.size() + ") exceeds limit of " + MAX_AST_NODES);
        }
        for (ASTNode node : allNodes) {
            Token token = node.getToken();
            if (token.getType() == Token.TokenType.STRING_LITERAL
                    && token.getValue() != null
                    && token.getValue().length() > MAX_STRING_LENGTH) {
                throw new IllegalArgumentException("String literal exceeds " + MAX_STRING_LENGTH + " characters");
            }
        }
        for (String var : usedVariables) {
            if (isBuiltInConstant(var)) {
                continue;
            }
            if (allowedVariables == null || !allowedVariables.contains(var)) {
                throw new IllegalArgumentException("Undeclared variable in expression: " + var);
            }
        }
        return expr;
    }

    public static boolean isBuiltInConstant(String name) {
        return name != null && BUILT_IN_CONSTANTS.contains(name.toUpperCase(Locale.ROOT));
    }

    private static void checkStringLength(String s) {
        if (s != null && s.length() > MAX_STRING_LENGTH) {
            throw new IllegalArgumentException("String input exceeds " + MAX_STRING_LENGTH + " characters");
        }
    }

    @FunctionParameter(name = "value")
    static final class StrLenFunction extends AbstractFunction {
        @Override
        public EvaluationValue evaluate(Expression expression, Token functionToken, EvaluationValue... parameterValues) {
            EvaluationValue arg = parameterValues[0];
            if (arg == null || arg.isNullValue()) {
                return EvaluationValue.nullValue();
            }
            String s = arg.getStringValue();
            checkStringLength(s);
            return EvaluationValue.numberValue(BigDecimal.valueOf(s.codePointCount(0, s.length())));
        }
    }

    @FunctionParameter(name = "text")
    @FunctionParameter(name = "substring")
    static final class StrContainsFunction extends AbstractFunction {
        @Override
        public EvaluationValue evaluate(Expression expression, Token functionToken, EvaluationValue... parameterValues) {
            EvaluationValue a = parameterValues[0];
            EvaluationValue b = parameterValues[1];
            if (a == null || a.isNullValue() || b == null || b.isNullValue()) {
                return EvaluationValue.booleanValue(Boolean.FALSE);
            }
            String text = a.getStringValue();
            String sub = b.getStringValue();
            checkStringLength(text);
            checkStringLength(sub);
            return EvaluationValue.booleanValue(text.contains(sub));
        }
    }

    @FunctionParameter(name = "text")
    @FunctionParameter(name = "prefix")
    static final class StrStartsWithFunction extends AbstractFunction {
        @Override
        public EvaluationValue evaluate(Expression expression, Token functionToken, EvaluationValue... parameterValues) {
            EvaluationValue a = parameterValues[0];
            EvaluationValue b = parameterValues[1];
            if (a == null || a.isNullValue() || b == null || b.isNullValue()) {
                return EvaluationValue.booleanValue(Boolean.FALSE);
            }
            String text = a.getStringValue();
            String prefix = b.getStringValue();
            checkStringLength(text);
            checkStringLength(prefix);
            return EvaluationValue.booleanValue(text.startsWith(prefix));
        }
    }

    @FunctionParameter(name = "value")
    static final class UpperFunction extends AbstractFunction {
        @Override
        public EvaluationValue evaluate(Expression expression, Token functionToken, EvaluationValue... parameterValues) {
            EvaluationValue arg = parameterValues[0];
            if (arg == null || arg.isNullValue()) {
                return EvaluationValue.nullValue();
            }
            String s = arg.getStringValue();
            checkStringLength(s);
            return EvaluationValue.stringValue(s.toUpperCase(Locale.ROOT));
        }
    }

    @FunctionParameter(name = "value")
    static final class LowerFunction extends AbstractFunction {
        @Override
        public EvaluationValue evaluate(Expression expression, Token functionToken, EvaluationValue... parameterValues) {
            EvaluationValue arg = parameterValues[0];
            if (arg == null || arg.isNullValue()) {
                return EvaluationValue.nullValue();
            }
            String s = arg.getStringValue();
            checkStringLength(s);
            return EvaluationValue.stringValue(s.toLowerCase(Locale.ROOT));
        }
    }
}

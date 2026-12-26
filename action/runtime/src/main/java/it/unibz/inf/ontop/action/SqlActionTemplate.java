package it.unibz.inf.ontop.action;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static it.unibz.inf.ontop.action.TurtleActions.require;

/** Parses the supported DML subset and verifies the physical tenant, target, and concurrency predicates. */
final class SqlActionTemplate {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*|\\-?[0-9]+(?:\\.[0-9]+)?"
            + "|'(?:[^'\\\\\\x00]|'')*'|[?.(),=+;]");
    private static final Pattern WORD = Pattern.compile("[a-z_][a-z_0-9]{0,62}");
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(?:\\.[0-9]+)?");

    final ActionPlan.Operation operation;
    final String table;
    private final Map<String, Expression> assignments;
    private final Map<String, Expression> conditions;
    private final int slotCount;

    private SqlActionTemplate(ActionPlan.Operation operation, String table, Map<String, Expression> assignments,
                              Map<String, Expression> conditions, int slotCount) {
        this.operation = operation;
        this.table = table;
        this.assignments = assignments;
        this.conditions = conditions;
        this.slotCount = slotCount;
    }

    static SqlActionTemplate parse(String sql) {
        return new Parser(sql).parse();
    }

    Set<String> columns() {
        var columns = new HashSet<>(assignments.keySet());
        columns.addAll(conditions.keySet());
        assignments.values().stream().filter(value -> value.kind == Kind.INCREMENT)
                .map(value -> value.text).forEach(columns::add);
        return Set.copyOf(columns);
    }

    Map<String, Integer> conditionSlotIndexes() {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<String, Expression> entry : conditions.entrySet()) {
            Expression expr = entry.getValue();
            if (expr.kind == Kind.SLOT || expr.kind == Kind.NULL_SAFE_SLOT) {
                result.put(entry.getKey(), expr.index);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    Set<String> nullSafeColumns() {
        Set<String> result = new HashSet<>();
        for (Map.Entry<String, Expression> entry : conditions.entrySet()) {
            if (entry.getValue().kind == Kind.NULL_SAFE_SLOT) {
                result.add(entry.getKey());
            }
        }
        return Set.copyOf(result);
    }

    Long verify(Relation relation, ActionPlan.Definition action, List<ActionPlan.Slot> slots, boolean primary) {
        return verify(relation, action, Map.of(), slots, primary);
    }

    Long verify(Relation relation, ActionPlan.Definition action, Map<String, String> expectedOriginals,
                List<ActionPlan.Slot> slots, boolean primary) {
        require(slotCount == slots.size(), "SQL parameter count does not match the ordered slots");
        if (operation == ActionPlan.Operation.INSERT) {
            requireSlot(assignments.get(relation.tenant), slots, "tenant");
            requireSlot(assignments.get(relation.key), slots, action.key);
        } else {
            requireSlot(conditions.get(relation.tenant), slots, "tenant");
            requireSlot(conditions.get(relation.key), slots, action.key);
            require(!assignments.containsKey(relation.tenant) && !assignments.containsKey(relation.key),
                    "DML must preserve the tenant and target key");
        }
        if (!primary) {
            require(relation.version == null, "A secondary relation must be a dependent relation without a target version");
            return null;
        }

        if (action.mode == ActionPlan.Mode.CREATE) {
            require(operation == ActionPlan.Operation.INSERT, "Create requires an initial INSERT");
            if (relation.version == null) {
                return 0L;
            }
            Expression version = assignments.get(relation.version);
            require(version != null && version.kind == Kind.LITERAL && version.text.matches("[0-9]+"),
                    "Create must explicitly set a nonnegative initial version");
            return Long.valueOf(version.text);
        }

        require(operation != ActionPlan.Operation.INSERT, "An existing target requires a guarded UPDATE or DELETE");
        ActionPlan.UpdateConcurrencyMode mode = action.concurrencyMode;
        if (mode == ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION) {
            require(relation.version != null, "The primary relation requires a version column");
            requireSlot(conditions.get(relation.version), slots, action.rowVersion);
            if (operation == ActionPlan.Operation.UPDATE) {
                Expression version = assignments.get(relation.version);
                require(version != null && version.kind == Kind.INCREMENT && version.text.equals(relation.version),
                        "The primary UPDATE must increment the target version by one");
            }
        } else if (mode == ActionPlan.UpdateConcurrencyMode.KEY_AND_MODIFIED_ORIGINALS) {
            require(expectedOriginals != null && !expectedOriginals.isEmpty(),
                    "KEY_AND_MODIFIED_ORIGINALS requires at least one expectedOriginals column predicate");
            for (Map.Entry<String, String> entry : expectedOriginals.entrySet()) {
                requireNullSafeSlot(conditions.get(entry.getKey()), slots, entry.getValue(), entry.getKey());
            }
            if (relation.version != null && action.rowVersion != null && conditions.containsKey(relation.version)) {
                requireSlot(conditions.get(relation.version), slots, action.rowVersion);
            }
        } else if (mode == ActionPlan.UpdateConcurrencyMode.KEY_ONLY) {
            // Tenant and target key predicates are already enforced above.
        } else {
            throw new IllegalArgumentException("Unsupported concurrency mode: " + mode);
        }
        return null;
    }

    private static void requireSlot(Expression expression, List<ActionPlan.Slot> slots, String parameter) {
        require(expression != null && expression.kind == Kind.SLOT && slots.get(expression.index).parameter.equals(parameter),
                "SQL must bind " + parameter + " in its required column");
    }

    private static void requireNullSafeSlot(Expression expression, List<ActionPlan.Slot> slots,
                                            String parameter, String column) {
        require(expression != null
                        && expression.kind == Kind.NULL_SAFE_SLOT
                        && slots.get(expression.index).parameter.equals(parameter),
                "SQL must guard column " + column + " with IS NOT DISTINCT FROM ? bound to " + parameter);
    }

    static String identifier(String name) {
        require(WORD.matcher(name).matches(), "Invalid unquoted SQL identifier " + name);
        return name;
    }

    static final class Relation {
        final String tenant;
        final String key;
        final String version;

        Relation(String tenant, String key, String version) {
            this.tenant = identifier(tenant);
            this.key = identifier(key);
            this.version = version == null ? null : identifier(version);
            require(!tenant.equals(key) && !tenant.equals(version) && !key.equals(version),
                    "Tenant, key and version columns must be distinct");
        }
    }

    private enum Kind { LITERAL, SLOT, NULL_SAFE_SLOT, INCREMENT }

    private static final class Expression {
        final Kind kind;
        final int index;
        final String text;

        private Expression(Kind kind, int index, String text) {
            this.kind = kind;
            this.index = index;
            this.text = text;
        }
    }

    private static final class Parser {
        private final List<String> tokens = new ArrayList<>();
        private int position;
        private int slots;

        Parser(String sql) {
            var matcher = TOKEN.matcher(sql);
            int offset = 0;
            while (offset < sql.length()) {
                if (Character.isWhitespace(sql.charAt(offset))) {
                    offset++;
                    continue;
                }
                matcher.region(offset, sql.length());
                require(matcher.lookingAt(), "Unsupported SQL token at character " + offset);
                String token = matcher.group();
                tokens.add(token.startsWith("'") ? token : token.toLowerCase(Locale.ROOT));
                offset = matcher.end();
            }
        }

        SqlActionTemplate parse() {
            ActionPlan.Operation operation = ActionPlan.Operation.valueOf(take().toUpperCase(Locale.ROOT));
            if (operation == ActionPlan.Operation.INSERT) {
                expect("into");
            } else if (operation == ActionPlan.Operation.DELETE) {
                expect("from");
            }
            String schema = identifier(take());
            expect(".");
            String relation = schema + "." + identifier(take());
            Map<String, Expression> assignments = Map.of();
            Map<String, Expression> conditions = Map.of();
            if (operation == ActionPlan.Operation.INSERT) {
                assignments = insertValues();
            } else {
                if (operation == ActionPlan.Operation.UPDATE) {
                    expect("set");
                    assignments = comparisons(",", true, false);
                }
                expect("where");
                conditions = comparisons("and", false, true);
            }
            match(";");
            require(position == tokens.size(), "Only one INSERT, UPDATE or DELETE in the supported SQL subset is allowed");
            return new SqlActionTemplate(operation, relation, assignments, conditions, slots);
        }

        private Map<String, Expression> insertValues() {
            var columns = new ArrayList<String>();
            expect("(");
            do {
                columns.add(identifier(take()));
            } while (match(","));
            expect(")");
            expect("values");
            expect("(");
            var values = new LinkedHashMap<String, Expression>();
            for (String column : columns) {
                if (!values.isEmpty()) {
                    expect(",");
                }
                put(values, column, expression(false));
            }
            expect(")");
            return values;
        }

        private Map<String, Expression> comparisons(String separator, boolean allowIncrement, boolean allowNullSafe) {
            var expressions = new LinkedHashMap<String, Expression>();
            do {
                String column = identifier(take());
                if (allowNullSafe && match("is")) {
                    expect("not");
                    expect("distinct");
                    expect("from");
                    expect("?");
                    put(expressions, column, new Expression(Kind.NULL_SAFE_SLOT, slots++, null));
                } else {
                    expect("=");
                    put(expressions, column, expression(allowIncrement));
                }
            } while (match(separator));
            return expressions;
        }

        private Expression expression(boolean allowIncrement) {
            String token = take();
            if (token.equals("?")) {
                return new Expression(Kind.SLOT, slots++, null);
            }
            if (token.startsWith("'") || NUMBER.matcher(token).matches()
                    || token.equals("null") || token.equals("true") || token.equals("false")) {
                return new Expression(Kind.LITERAL, -1, token);
            }
            require(allowIncrement && WORD.matcher(token).matches(), "Unsupported SQL value expression");
            expect("+");
            expect("1");
            return new Expression(Kind.INCREMENT, -1, token);
        }

        private static void put(Map<String, Expression> expressions, String column, Expression value) {
            require(expressions.putIfAbsent(column, value) == null, "Duplicate SQL column " + column);
        }

        private String take() {
            require(position < tokens.size(), "Unexpected end of SQL template");
            return tokens.get(position++);
        }

        private void expect(String token) {
            require(match(token), "Expected SQL token " + token);
        }

        private boolean match(String token) {
            if (position < tokens.size() && tokens.get(position).equals(token)) {
                position++;
                return true;
            }
            return false;
        }
    }
}

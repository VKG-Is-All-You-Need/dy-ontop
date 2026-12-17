package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.query.parser.ParsedBooleanQuery;
import org.eclipse.rdf4j.query.parser.ParsedTupleQuery;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ActionPlan {
    enum Mode { EXISTING, CREATE }
    enum Operation { INSERT, UPDATE, DELETE }

    final Definition definition;
    final Set<String> roles;
    final String iriTemplate;
    final Selection selection;
    final List<Step> steps;

    ActionPlan(Definition definition, Set<String> roles, String iriTemplate, Selection selection, List<Step> steps) {
        this.definition = definition;
        this.roles = Set.copyOf(roles);
        this.iriTemplate = iriTemplate;
        this.selection = selection;
        this.steps = List.copyOf(steps);
    }

    static final class Definition {
        final String iri;
        final String version;
        final IRI targetClass;
        final Mode mode;
        final String key;
        final String rowVersion;
        final IRI tenantPredicate;
        final IRI keyPredicate;
        final IRI versionPredicate;
        final String iriRule;
        final String policy;
        final Map<String, Parameter> parameters;
        final List<Guard> guards;

        Definition(String iri, String version, IRI targetClass, Mode mode, String key, String rowVersion,
                   IRI tenantPredicate, IRI keyPredicate, IRI versionPredicate, String iriRule, String policy,
                   Map<String, Parameter> parameters, List<Guard> guards) {
            this.iri = iri;
            this.version = version;
            this.targetClass = targetClass;
            this.mode = mode;
            this.key = key;
            this.rowVersion = rowVersion;
            this.tenantPredicate = tenantPredicate;
            this.keyPredicate = keyPredicate;
            this.versionPredicate = versionPredicate;
            this.iriRule = iriRule;
            this.policy = policy;
            this.parameters = Map.copyOf(parameters);
            this.guards = List.copyOf(guards);
        }

        List<String> identity() {
            return List.of(iri, version);
        }
    }

    static final class Parameter {
        final String name;
        final ValueType type;
        final boolean derived;
        final boolean required;
        final int maxLength;
        final BigDecimal min;
        final BigDecimal max;
        final Set<Value> allowed;

        Parameter(String name, ValueType type, boolean derived, boolean required, int maxLength,
                  BigDecimal min, BigDecimal max, Set<Value> allowed) {
            this.name = name;
            this.type = type;
            this.derived = derived;
            this.required = required;
            this.maxLength = maxLength;
            this.min = min;
            this.max = max;
            this.allowed = Set.copyOf(allowed);
        }
    }

    static final class Guard {
        final String name;
        final String sparql;
        final ParsedBooleanQuery query;
        final Set<String> inputs;

        Guard(String name, String sparql, ParsedBooleanQuery query, Set<String> inputs) {
            this.name = name;
            this.sparql = sparql;
            this.query = query;
            this.inputs = Set.copyOf(inputs);
        }
    }

    static final class Selection {
        final String sparql;
        final ParsedTupleQuery query;
        final Set<String> inputs;
        final Map<String, String> outputs;

        Selection(String sparql, ParsedTupleQuery query, Set<String> inputs, Map<String, String> outputs) {
            this.sparql = sparql;
            this.query = query;
            this.inputs = Set.copyOf(inputs);
            this.outputs = Map.copyOf(outputs);
        }
    }

    static final class Step {
        final String id;
        final Operation operation;
        final String table;
        final Set<String> columns;
        final String sql;
        final List<Slot> slots;
        final int min;
        final int max;
        final Long initialVersion;

        Step(String id, SqlActionTemplate template, String sql, List<Slot> slots, int min, int max, Long initialVersion) {
            this.id = id;
            this.operation = template.operation;
            this.table = template.table;
            this.columns = template.columns();
            this.sql = sql;
            this.slots = List.copyOf(slots);
            this.min = min;
            this.max = max;
            this.initialVersion = initialVersion;
        }
    }

    static final class Slot {
        final String parameter;
        final JDBCType type;

        Slot(String parameter, JDBCType type) {
            this.parameter = parameter;
            this.type = type;
        }
    }
}

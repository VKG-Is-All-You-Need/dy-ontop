package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

final class TurtleActions {
    private static final String NS = "https://example.org/dy-ontop/action#";
    static final Set<String> RESERVED = Set.of("target", "tenant", "actor");
    private final Model graph;

    private TurtleActions(Model graph) {
        this.graph = graph;
    }

    static Map<List<String>, ActionPlan.Definition> read(InputStream input) throws IOException {
        var reader = new TurtleActions(Rio.parse(input, NS, RDFFormat.TURTLE));
        var definitions = new LinkedHashMap<List<String>, ActionPlan.Definition>();
        for (Resource node : reader.graph.filter(null, RDF.TYPE, dy("Action")).subjects()) {
            ActionPlan.Definition definition = reader.readDefinition(node);
            require(definitions.putIfAbsent(definition.identity(), definition) == null,
                    "Duplicate Action " + definition.identity());
        }
        require(!definitions.isEmpty(), "The Turtle file must declare at least one Action");
        return definitions;
    }

    private ActionPlan.Definition readDefinition(Resource node) {
        properties(node, "actionIri", "version", "target", "policy", "parameter", "preconditions", "functionGuard");
        String action = iri(one(node, "actionIri")).stringValue();
        String version = string(one(node, "version"));
        require(version.matches("[A-Za-z0-9][A-Za-z0-9_.+-]{0,63}"), "Invalid version for " + action);
        String policy = iri(one(node, "policy")).stringValue();
        Map<String, ActionPlan.Parameter> parameters = new LinkedHashMap<>();
        for (Value value : values(node, "parameter")) {
            ActionPlan.Parameter parameter = readParameter(resource(value));
            require(parameters.putIfAbsent(parameter.name, parameter) == null, "Duplicate parameter " + parameter.name);
        }
        List<ActionPlan.Guard> guards = guards(resource(one(node, "preconditions")));
        List<String> functionGuards = readFunctionGuards(node);

        Resource target = resource(one(node, "target"));
        IRI targetClass = iri(one(target, "class"));
        String key = name(string(one(target, "keyParameter")));
        var keyParameter = parameters.get(key);
        require(keyParameter != null && keyParameter.required && (keyParameter.type == ValueType.INTEGER
                || keyParameter.type == ValueType.STRING || keyParameter.type == ValueType.RESOURCE),
                "The target key must be a required integer, string or IRI parameter");

        Value mode = one(target, "mode");
        if (mode.equals(dy("Create"))) {
            properties(target, "class", "mode", "keyParameter", "iriRule");
            require(parameters.values().stream().noneMatch(p -> p.derived), "Create parameters must come from the input");
            return new ActionPlan.Definition(action, version, targetClass, ActionPlan.Mode.CREATE,
                    ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION, key, null,
                    null, null, null, iri(one(target, "iriRule")).stringValue(), policy, parameters, guards,
                    functionGuards);
        }

        require(mode.equals(dy("Existing")), "Unsupported target mode");
        properties(target, "class", "mode", "keyParameter", "versionParameter", "tenantPredicate", "keyPredicate",
                "versionPredicate", "concurrencyMode");
        ActionPlan.UpdateConcurrencyMode concurrencyMode = readConcurrencyMode(optional(target, "concurrencyMode"));

        IRI tenantPredicate = iri(one(target, "tenantPredicate"));
        IRI keyPredicate = iri(one(target, "keyPredicate"));
        require(!tenantPredicate.equals(keyPredicate), "Target predicates must be distinct");

        Value versionParamNode = optional(target, "versionParameter");
        Value versionPredNode = optional(target, "versionPredicate");
        String versionParameter = null;
        IRI versionPredicate = null;

        if (concurrencyMode == ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION) {
            require(versionParamNode != null && versionPredNode != null,
                    "KEY_AND_ROW_VERSION requires versionParameter and versionPredicate");
        } else {
            require((versionParamNode == null) == (versionPredNode == null),
                    "Provide both versionParameter and versionPredicate, or omit both");
        }

        if (versionParamNode != null) {
            versionParameter = name(string(versionParamNode));
            var rowVersion = parameters.get(versionParameter);
            require(rowVersion != null && rowVersion.type == ValueType.INTEGER && rowVersion.required && rowVersion.derived
                    && keyParameter.derived && !key.equals(versionParameter),
                    "Existing targets require distinct derived key and integer version parameters");
            versionPredicate = iri(versionPredNode);
            require(!tenantPredicate.equals(versionPredicate) && !keyPredicate.equals(versionPredicate),
                    "Target predicates must be distinct");
        } else {
            require(keyParameter.derived, "Existing targets require a derived key parameter");
        }

        return new ActionPlan.Definition(action, version, targetClass, ActionPlan.Mode.EXISTING, concurrencyMode,
                key, versionParameter, tenantPredicate, keyPredicate, versionPredicate, null, policy, parameters, guards,
                functionGuards);
    }

    private ActionPlan.UpdateConcurrencyMode readConcurrencyMode(Value node) {
        if (node == null) {
            return ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION;
        }
        if (node.equals(dy("KeyAndRowVersion"))) {
            return ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION;
        }
        if (node.equals(dy("KeyAndModifiedOriginals"))) {
            return ActionPlan.UpdateConcurrencyMode.KEY_AND_MODIFIED_ORIGINALS;
        }
        if (node.equals(dy("KeyOnly"))) {
            return ActionPlan.UpdateConcurrencyMode.KEY_ONLY;
        }
        throw new IllegalArgumentException("Unsupported dy:concurrencyMode " + node);
    }

    private List<String> readFunctionGuards(Resource node) {
        Set<Value> raw = values(node, "functionGuard");
        if (raw.isEmpty()) {
            return List.of();
        }
        var result = new ArrayList<String>();
        var seen = new HashSet<String>();
        boolean allLiterals = raw.stream().allMatch(v -> v instanceof Literal);
        if (allLiterals) {
            var sorted = raw.stream().map(TurtleActions::string).sorted().collect(Collectors.toList());
            for (String id : sorted) {
                require(id.matches("[a-z][a-z0-9_]{0,62}"), "Invalid functionGuard id " + id);
                require(seen.add(id), "Duplicate functionGuard " + id);
                result.add(id);
            }
            return result;
        }
        Resource list = resource(single(raw, "functionGuard"));
        var visited = new HashSet<Resource>();
        while (!RDF.NIL.equals(list)) {
            require(visited.add(list), "Cyclic functionGuard list");
            String id = string(single(graph.filter(list, RDF.FIRST, null).objects(), "rdf:first"));
            require(id.matches("[a-z][a-z0-9_]{0,62}"), "Invalid functionGuard id " + id);
            require(seen.add(id), "Duplicate functionGuard " + id);
            result.add(id);
            list = resource(single(graph.filter(list, RDF.REST, null).objects(), "rdf:rest"));
        }
        return result;
    }

    private ActionPlan.Parameter readParameter(Resource node) {
        properties(node, "name", "source", "datatype", "termKind", "required", "maxLength", "minInclusive",
                "maxInclusive", "allowedValue");
        String name = name(string(one(node, "name")));
        require(!RESERVED.contains(name), "Reserved parameter " + name);
        Value source = one(node, "source");
        require(source.equals(dy("Derived")) || source.equals(dy("Input")), "Unsupported parameter source");
        Value datatype = optional(node, "datatype");
        Value term = optional(node, "termKind");
        require((datatype != null && term == null) || (datatype == null && dy("IRI").equals(term)),
                "Define either a datatype or the IRI term kind for " + name);
        ValueType type = datatype == null ? ValueType.RESOURCE : ValueType.forDatatype(iri(datatype));
        Literal required = literal(one(node, "required"));
        require(XSD.BOOLEAN.equals(required.getDatatype()), "The required flag must be a boolean");
        int maxLength = optional(node, "maxLength") == null ? 4096 : literal(one(node, "maxLength")).intValue();
        require(maxLength >= 0 && maxLength <= 4096, "Invalid maximum parameter length");
        BigDecimal min = bound(optional(node, "minInclusive"));
        BigDecimal max = bound(optional(node, "maxInclusive"));
        require(min == null && max == null || type == ValueType.INTEGER || type == ValueType.DECIMAL,
                "Numeric bounds require a numeric parameter");
        require(min == null || max == null || min.compareTo(max) <= 0, "Parameter bounds are reversed");
        var allowed = values(node, "allowedValue").stream().map(type::canonical).collect(Collectors.toSet());
        return new ActionPlan.Parameter(name, type, source.equals(dy("Derived")), required.booleanValue(),
                maxLength, min, max, allowed);
    }

    private List<ActionPlan.Guard> guards(Resource list) {
        var result = new ArrayList<ActionPlan.Guard>();
        var seen = new HashSet<Resource>();
        var names = new HashSet<String>();
        while (!RDF.NIL.equals(list)) {
            require(seen.add(list), "Cyclic precondition list");
            Resource guard = resource(single(graph.filter(list, RDF.FIRST, null).objects(), "rdf:first"));
            properties(guard, "name", "ask", "uses");
            String name = name(string(one(guard, "name")));
            require(names.add(name), "Duplicate precondition " + name);
            String sparql = string(one(guard, "ask"));
            Set<String> uses = values(guard, "uses").stream().map(TurtleActions::string).map(TurtleActions::name)
                    .collect(Collectors.toSet());
            result.add(new ActionPlan.Guard(name, sparql,
                    QueryParserUtil.parseBooleanQuery(QueryLanguage.SPARQL, sparql, null), uses));
            list = resource(single(graph.filter(list, RDF.REST, null).objects(), "rdf:rest"));
        }
        return result;
    }

    private void properties(Resource node, String... allowed) {
        Set<IRI> permitted = java.util.Arrays.stream(allowed).map(TurtleActions::dy).collect(Collectors.toSet());
        permitted.add(RDF.TYPE);
        require(permitted.containsAll(graph.filter(node, null, null).predicates()), "Unexpected properties on " + node);
    }

    private Set<Value> values(Resource node, String property) {
        return graph.filter(node, dy(property), null).objects();
    }

    private Value one(Resource node, String property) {
        return single(values(node, property), property);
    }

    private Value optional(Resource node, String property) {
        Set<Value> values = values(node, property);
        return values.isEmpty() ? null : single(values, property);
    }

    private static Value single(Set<Value> values, String property) {
        require(values.size() == 1, "Expected one " + property);
        return values.iterator().next();
    }

    private static BigDecimal bound(Value value) {
        return value == null ? null : literal(value).decimalValue();
    }

    private static Literal literal(Value value) {
        require(value instanceof Literal, "Expected an RDF literal");
        return (Literal) value;
    }

    private static String string(Value value) {
        require(XSD.STRING.equals(literal(value).getDatatype()), "Expected an xsd:string literal");
        return value.stringValue();
    }

    private static IRI iri(Value value) {
        require(value instanceof IRI, "Expected an IRI");
        return ValueType.iri(value.stringValue());
    }

    private static Resource resource(Value value) {
        require(value instanceof Resource, "Expected an RDF resource");
        return (Resource) value;
    }

    private static IRI dy(String local) {
        return ValueType.RDF.createIRI(NS, local);
    }

    static String name(String value) {
        require(value.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"), "Invalid name " + value);
        return value;
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(Objects.requireNonNull(message));
        }
    }
}

package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.query.algebra.And;
import org.eclipse.rdf4j.query.algebra.Bound;
import org.eclipse.rdf4j.query.algebra.Compare;
import org.eclipse.rdf4j.query.algebra.Filter;
import org.eclipse.rdf4j.query.algebra.Join;
import org.eclipse.rdf4j.query.algebra.LeftJoin;
import org.eclipse.rdf4j.query.algebra.Not;
import org.eclipse.rdf4j.query.algebra.Or;
import org.eclipse.rdf4j.query.algebra.Projection;
import org.eclipse.rdf4j.query.algebra.QueryModelNode;
import org.eclipse.rdf4j.query.algebra.QueryRoot;
import org.eclipse.rdf4j.query.algebra.SameTerm;
import org.eclipse.rdf4j.query.algebra.SingletonSet;
import org.eclipse.rdf4j.query.algebra.Slice;
import org.eclipse.rdf4j.query.algebra.StatementPattern;
import org.eclipse.rdf4j.query.algebra.TupleExpr;
import org.eclipse.rdf4j.query.algebra.ValueConstant;
import org.eclipse.rdf4j.query.algebra.Var;
import org.eclipse.rdf4j.query.algebra.helpers.AbstractQueryModelVisitor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.action.TurtleActions.require;

final class SparqlActionTemplates {
    private SparqlActionTemplates() {
    }

    static void verifySelection(ActionPlan.Definition definition, ActionPlan.Selection selection) {
        require(selection.query.getDataset() == null, "An Action SELECT must use the configured default dataset");
        TupleExpr root = unwrapRoot(selection.query.getTupleExpr());
        require(root instanceof Projection, "An Action SELECT requires a plain projection");
        Projection projection = (Projection) root;
        var projectionNames = projection.getProjectionElemList().getElements().stream()
                .map(element -> {
                    require(element.getProjectionAlias().isEmpty() && element.getSourceExpression() == null,
                            "Action SELECT projections must be plain variables");
                    return element.getName();
                }).collect(Collectors.toSet());
        var outputs = new HashSet<>(selection.outputs.values());
        var expected = definition.parameters.values().stream().filter(parameter -> parameter.derived)
                .map(parameter -> parameter.name).collect(Collectors.toSet());
        require(projectionNames.equals(outputs) && projectionNames.size() == projection.getProjectionElemList().getElements().size()
                && outputs.size() == selection.outputs.size()
                && selection.outputs.keySet().equals(expected), "SELECT must project exactly the declared derived bindings");
        require(selection.inputs.containsAll(Set.of("target", "tenant")), "SELECT must bind target and tenant");
        require(outputs.stream().noneMatch(name -> TurtleActions.RESERVED.contains(name)
                || definition.parameters.containsKey(name) && !definition.parameters.get(name).derived),
                "SELECT cannot derive an input or a reserved variable");
        verifyVariables(projection.getArg(), definition, selection.inputs, outputs, false);

        var mandatory = new ArrayList<StatementPattern>();
        mandatoryPatterns(projection.getArg(), mandatory);
        require(mandatory.stream().anyMatch(p -> anchored(p, RDF.TYPE) && definition.targetClass.equals(p.getObjectVar().getValue())),
                "SELECT is missing its required target class pattern");
        require(requireVariable(mandatory, definition.tenantPredicate, "tenant")
                && requireVariable(mandatory, definition.keyPredicate, selection.outputs.get(definition.key))
                && (definition.versionPredicate == null || definition.rowVersion == null
                        || requireVariable(mandatory, definition.versionPredicate, selection.outputs.get(definition.rowVersion))),
                "SELECT is missing a required tenant, key or version pattern");
    }

    static void verifyGuard(ActionPlan.Definition definition, ActionPlan.Guard guard) {
        require(guard.query.getDataset() == null, "An Action ASK must use the configured default dataset");
        TupleExpr root = unwrapRoot(guard.query.getTupleExpr());
        // RDF4J represents ASK's existence test as a slice of one.
        if (root instanceof Slice) {
            Slice slice = (Slice) root;
            require(slice.getOffset() <= 0 && slice.getLimit() == 1, "Unsupported ASK slice");
            root = slice.getArg();
        }
        verifyVariables(root, definition, guard.inputs, Set.of(), true);
    }

    private static void verifyVariables(TupleExpr root, ActionPlan.Definition definition, Set<String> external,
                                        Set<String> outputs, boolean allowDerived) {
        for (String name : external) {
            var parameter = definition.parameters.get(name);
            require(TurtleActions.RESERVED.contains(name) || parameter != null && parameter.required
                    && (allowDerived || !parameter.derived), "Unavailable or optional external variable " + name);
        }
        var seen = new HashSet<String>();
        root.visit(new AbstractQueryModelVisitor<RuntimeException>() {
            @Override
            protected void meetNode(QueryModelNode node) {
                require(node instanceof Join || node instanceof LeftJoin || node instanceof Filter
                        || node instanceof StatementPattern || node instanceof Var || node instanceof ValueConstant
                        || node instanceof Compare || node instanceof And || node instanceof Or || node instanceof Not
                        || node instanceof SameTerm || node instanceof Bound || node instanceof SingletonSet,
                        "Unsupported Action query expression " + node.getClass().getSimpleName());
                super.meetNode(node);
            }

            @Override
            public void meet(StatementPattern node) {
                require(node.getScope() == StatementPattern.Scope.DEFAULT_CONTEXTS && node.getContextVar() == null,
                        "Action query patterns must use the default graph");
                super.meet(node);
            }

            @Override
            public void meet(Var node) {
                if (!node.hasValue() && !node.isAnonymous()) {
                    String name = node.getName();
                    seen.add(name);
                    require(!TurtleActions.RESERVED.contains(name) && !definition.parameters.containsKey(name)
                            || external.contains(name) || outputs.contains(name), "Undeclared external variable " + name);
                }
                super.meet(node);
            }
        });
        require(seen.containsAll(external) && seen.containsAll(outputs), "Action query has unused external or output variables");
    }

    private static TupleExpr unwrapRoot(TupleExpr root) {
        return root instanceof QueryRoot ? ((QueryRoot) root).getArg() : root;
    }

    private static void mandatoryPatterns(TupleExpr tree, List<StatementPattern> patterns) {
        if (tree instanceof StatementPattern) {
            patterns.add((StatementPattern) tree);
        } else if (tree instanceof Join) {
            mandatoryPatterns(((Join) tree).getLeftArg(), patterns);
            mandatoryPatterns(((Join) tree).getRightArg(), patterns);
        } else if (tree instanceof LeftJoin) {
            mandatoryPatterns(((LeftJoin) tree).getLeftArg(), patterns);
        } else if (tree instanceof Filter) {
            mandatoryPatterns(((Filter) tree).getArg(), patterns);
        }
    }

    private static boolean requireVariable(List<StatementPattern> patterns, IRI predicate, String variable) {
        return patterns.stream().anyMatch(p -> anchored(p, predicate) && named(p.getObjectVar(), variable));
    }

    private static boolean anchored(StatementPattern pattern, IRI predicate) {
        return named(pattern.getSubjectVar(), "target") && predicate.equals(pattern.getPredicateVar().getValue());
    }

    private static boolean named(Var variable, String name) {
        return !variable.hasValue() && name.equals(variable.getName());
    }
}

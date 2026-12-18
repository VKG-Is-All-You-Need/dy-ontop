package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Extends the packaged orders model with the links and governed supplier actions used by Studio. */
final class StudioProcurementExample {
    static final String ORDERS = "https://example.org/orders/";
    private static final String ACTION = "https://example.org/dy-ontop/action#";
    private static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";

    private StudioProcurementExample() {}

    static String ontology(String original) throws IOException {
        return original + "\n" + resource("inbox.ttl") + "\n" + resource("procurement.ttl");
    }

    static String mapping(String original) throws IOException {
        String mapping = original.stripTrailing();
        if (!mapping.endsWith("]]")) throw new IOException("The packaged order mapping is incomplete");
        return mapping.replace("[PrefixDeclaration]", "[PrefixDeclaration]\nrdfs: http://www.w3.org/2000/01/rdf-schema#")
                .replaceFirst("\\]\\]$", "") + "\n" + resource("inbox.mapping") + "\n" + resource("procurement.mapping") + "]]\n";
    }

    static void prepare(Path bundle, Path directory) throws IOException {
        Path example = bundle.resolve("action/examples/orders");
        Path plans = bundle.resolve("action/runtime/src/main/resources/it/unibz/inf/ontop/action");
        Files.writeString(directory.resolve("orders.ttl"), ontology(Files.readString(example.resolve("orders.ttl"))));
        Files.writeString(directory.resolve("orders.obda"), mapping(Files.readString(example.resolve("orders.obda"))));
        var model = Rio.parse(new StringReader(Files.readString(plans.resolve("order-actions.ttl"))
                + "\n" + resource("procurement-actions.ttl")), RDFFormat.TURTLE);
        var terms = SimpleValueFactory.getInstance();
        var approval = terms.createIRI(ORDERS, "approveOrderV1");
        var preconditions = terms.createIRI(ACTION, "preconditions");
        var previous = model.filter(approval, preconditions, null).objects().stream().findFirst()
                .filter(Resource.class::isInstance).map(Resource.class::cast)
                .orElseThrow(() -> new IOException("The packaged approval has no precondition list"));
        var head = terms.createBNode();
        model.remove(approval, preconditions, previous);
        model.add(approval, preconditions, head);
        model.add(head, terms.createIRI(RDF, "first"), terms.createIRI(ORDERS, "linkedSupplierAvailable"));
        model.add(head, terms.createIRI(RDF, "rest"), previous);
        try (var writer = Files.newBufferedWriter(directory.resolve("actions.ttl"))) {
            Rio.write(model, writer, RDFFormat.TURTLE);
        }

        var yaml = new YAMLMapper();
        var writes = (ObjectNode) yaml.readTree(plans.resolve("order-actions.yaml").toFile());
        var patch = yaml.readTree(resource("procurement-writes.yaml"));
        ((ObjectNode) writes.path("relations")).setAll((ObjectNode) patch.path("relations"));
        ((ObjectNode) writes.path("policies")).setAll((ObjectNode) patch.path("policies"));
        patch.path("mappings").forEach(writes.withArray("mappings")::add);
        yaml.writeValue(directory.resolve("writes.yaml").toFile(), writes);

        var workflows = (ObjectNode) yaml.readTree(example.resolve("workflows.yaml").toFile());
        var actions = yaml.readTree(resource("procurement-workflows.yaml"));
        ((ObjectNode) workflows.path("actionTypes")).setAll((ObjectNode) actions.path("actionTypes"));
        yaml.writeValue(directory.resolve("workflows.yaml").toFile(), workflows);
    }

    static String resource(String file) throws IOException {
        try (var stream = StudioProcurementExample.class.getResourceAsStream("/dyontop/examples/" + file)) {
            if (stream == null) throw new IOException("The packaged example is missing " + file);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.hash.Hashing;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.RFC4180ParserBuilder;
import com.opencsv.exceptions.CsvValidationException;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.DCTERMS;
import org.eclipse.rdf4j.model.vocabulary.OWL;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDFS;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.rio.helpers.AbstractRDFHandler;
import org.eclipse.rdf4j.rio.helpers.BasicParserSettings;
import org.eclipse.rdf4j.rio.helpers.StatementCollector;
import org.eclipse.rdf4j.rio.jsonld.JSONLDSettings;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/** Materializes reviewed local inputs as a bounded fact snapshot alongside virtual mappings. */
final class StudioSourceFacts {
    static final String NS = "https://example.org/dy-ontop/source/";
    private static final int MAX_FACTS = 6000;
    private static final int MAX_DEPTH = 24;
    private static final SimpleValueFactory VALUES = SimpleValueFactory.getInstance();
    private static final IRI SOURCE = iri("model/Source");
    private static final IRI DOCUMENT = iri("model/Document");
    private static final IRI SECTION = iri("model/Section");
    static final IRI TEXT = iri("model/text");
    static final IRI LOCATION = iri("model/evidenceLocation");
    private static final IRI HAS_SECTION = iri("model/hasSection");
    private static final IRI START_LINE = iri("model/startLine");
    private static final IRI END_LINE = iri("model/endLine");
    static final IRI FILE_NAME = iri("model/fileName");
    private static final String EMPTY_MAPPING = "[MappingDeclaration] @collection [[\n]]\n";
    private final Model assertions = new LinkedHashModel();
    private final Model schema = new LinkedHashModel();
    private final Map<IRI, String> types = new LinkedHashMap<>();
    private IRI primary;

    static final class Input {
        final String name;
        final String format;
        final String content;
        final String revision;
        final List<StudioDocumentText.Section> sections;

        Input(String name, String format, String content) {
            this(name, format, content, "", List.of());
        }

        private Input(String name, String format, String content, String revision, List<StudioDocumentText.Section> sections) {
            this.name = name;
            this.format = format;
            this.content = content;
            this.revision = revision;
            this.sections = sections;
        }

        static Input document(String name, String format, byte[] contents) throws IOException {
            return new Input(name, format, "", Hashing.sha256().hashBytes(contents).toString(),
                    StudioDocumentText.read(format, contents));
        }
    }

    static void append(ObjectNode draft, List<Input> inputs) throws IOException {
        var documents = draft.withObjectProperty("documents");
        var facts = existing(draft);
        int bytes = 0;
        for (var input : inputs) {
            bytes += input.content.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > StudioWorkspace.MAX_BYTES) throw new IllegalArgumentException("The selected data files exceed 1 MiB.");
            try {
                facts.append(input);
            } catch (IOException | RuntimeException failure) {
                throw new IllegalArgumentException("Could not import " + input.name + ". " + failure.getMessage(), failure);
            }
        }
        facts.finish(draft, documents, inputs.get(0).name);
    }

    static ObjectNode stageGraph(ObjectNode base, StudioGraphSource.Snapshot snapshot) throws IOException {
        if (snapshot.facts.isEmpty()) throw new IOException("The graph source returned no data.");
        var draft = base.deepCopy();
        var facts = existing(draft);
        snapshot.facts.forEach(facts::include);
        var source = VALUES.createIRI(snapshot.sourceIri);
        facts.add(source, RDF.TYPE, SOURCE);
        facts.add(source, RDFS.LABEL, VALUES.createLiteral(snapshot.name));
        facts.type(SOURCE, "Data source");
        facts.finish(draft, draft.withObjectProperty("documents"), snapshot.name);
        return draft;
    }

    static ObjectNode appendReviewed(ObjectNode base, Model approved) throws IOException {
        var draft = base.deepCopy();
        var facts = existing(draft);
        approved.forEach(facts::include);
        facts.finish(draft, draft.withObjectProperty("documents"), "Source review");
        return StudioProject.readWorkspace(draft);
    }

    static Model snapshot(ObjectNode draft) throws IOException {
        String text = draft.path("documents").path("facts").asText();
        var model = new LinkedHashModel();
        if (!text.isBlank()) {
            Rio.createParser(RDFFormat.NQUADS).set(BasicParserSettings.PRESERVE_BNODE_IDS, true)
                    .setRDFHandler(new StatementCollector(model)).parse(new StringReader(text), NS);
        }
        return model;
    }

    private static StudioSourceFacts existing(ObjectNode draft) throws IOException {
        var facts = new StudioSourceFacts();
        snapshot(draft).forEach(facts::include);
        return facts;
    }

    private void append(Input input) throws IOException {
        var source = iri("file/" + encoded(input.name) + (input.revision.isEmpty() ? "" : "/" + input.revision));
        add(source, RDF.TYPE, SOURCE);
        add(source, FILE_NAME, VALUES.createLiteral(input.name));
        add(source, RDFS.LABEL, VALUES.createLiteral(input.name));
        type(SOURCE, "Data source");
        switch (input.format) {
            case "csv":
                readCsv(input, source);
                break;
            case "json": case "jsonl":
                readJson(input, source);
                break;
            case "md": case "txt":
                readText(input, source);
                break;
            case "pdf": case "docx": case "doc":
                var doc = document(input.name, source);
                int order = 0;
                for (var part : input.sections) {
                    var evidence = section(doc, source, ++order, part.location, part.text);
                    add(evidence, LOCATION, VALUES.createLiteral(part.location));
                }
                break;
            default:
                readGraph(input);
        }
    }

    private void readCsv(Input input, IRI source) throws IOException {
        var recordType = iri("schema/" + encoded(input.name) + "/Record");
        type(recordType, input.name + " record");
        var parser = new RFC4180ParserBuilder().build();
        try (var csv = new CSVReaderBuilder(new StringReader(input.content)).withCSVParser(parser).build()) {
            String[] columns = csv.readNext();
            if (columns == null || columns.length > 128) throw new IllegalArgumentException("Supply a CSV header of up to 128 columns.");
            var names = new HashSet<String>();
            for (String column : columns) {
                if (column.isBlank() || !names.add(column)) throw new IllegalArgumentException("Use distinct, nonempty CSV column names.");
            }
            int position = 0;
            String[] row;
            while ((row = csv.readNext()) != null) {
                if (row.length != columns.length) throw new IllegalArgumentException("Each CSV row needs one value per header column.");
                var data = JSON.createObjectNode();
                for (int i = 0; i < row.length; i++) data.put(columns[i], row[i]);
                record(source, recordType, ++position, data);
            }
        } catch (CsvValidationException failure) {
            throw new IOException("CSV contains a malformed record.", failure);
        }
    }

    private void readJson(Input input, IRI source) throws IOException {
        var recordType = iri("schema/" + encoded(input.name) + "/Record");
        type(recordType, input.name + " record");
        var parser = JSON.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        int row = 0;
        if (input.format.equals("jsonl")) {
            for (String line : input.content.split("\\R")) {
                if (!line.isBlank()) record(source, recordType, ++row, parser.readTree(line));
            }
        } else {
            JsonNode data = parser.readTree(input.content);
            if (data == null || data.isMissingNode()) throw new IllegalArgumentException("Supply a JSON value.");
            if (data.isArray()) {
                for (var item : data) record(source, recordType, ++row, item);
            } else record(source, recordType, 1, data);
        }
    }

    private void record(IRI source, IRI recordType, int row, JsonNode value) {
        var subject = VALUES.createIRI(source.stringValue() + "/record/" + row);
        add(subject, RDF.TYPE, recordType);
        add(subject, DCTERMS.SOURCE, source);
        String name = value.path("name").asText(value.path("title").asText("Record " + row));
        add(subject, RDFS.LABEL, VALUES.createLiteral(name));
        if (primary == null) primary = recordType;
        fields(subject, recordType, value, 0);
    }

    private void fields(IRI subject, IRI recordType, JsonNode node, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("The JSON nesting exceeds 24 levels.");
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                emit(subject, recordType, field.getKey(), field.getValue(), "", depth);
            }
        } else emit(subject, recordType, "value", node, "", depth);
    }

    private void emit(IRI subject, IRI recordType, String name, JsonNode node, String suffix, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("The JSON nesting exceeds 24 levels.");
        if (node.isNull()) return;
        String key = encoded(name);
        var property = VALUES.createIRI(recordType.stringValue() + "/property/" + key);
        if (node.isArray()) {
            for (int index = 0; index < node.size(); index++) {
                emit(subject, recordType, name, node.get(index), suffix + "/" + (index + 1), depth + 1);
            }
            return;
        }
        if (node.isObject()) {
            var nested = VALUES.createIRI(subject.stringValue() + "/field/" + key + suffix);
            var nestedType = VALUES.createIRI(recordType.stringValue() + "/object/" + key);
            type(nestedType, name);
            add(nested, RDF.TYPE, nestedType);
            var caption = node.path("name").asText(node.path("title").asText(name));
            add(nested, RDFS.LABEL, VALUES.createLiteral(caption));
            add(subject, property, nested);
            fields(nested, nestedType, node, depth + 1);
        } else {
            Value literal = node.isBoolean() ? VALUES.createLiteral(node.booleanValue())
                    : node.isIntegralNumber() ? VALUES.createLiteral(node.bigIntegerValue())
                    : node.isFloatingPointNumber() ? VALUES.createLiteral(node.decimalValue())
                    : VALUES.createLiteral(node.asText());
            add(subject, property, literal);
        }
    }

    private void readText(Input input, IRI source) {
        var document = document(input.name, source);
        String[] lines = input.content.split("\\R", -1);
        StringBuilder block = new StringBuilder();
        int start = 0;
        int order = 0;
        for (int i = 0; i <= lines.length; i++) {
            boolean heading = i < lines.length && input.format.equals("md") && lines[i].matches("^#{1,6}\\s+.*");
            if (block.length() != 0 && (i == lines.length || lines[i].isBlank() || heading)) {
                String headingText = lines[start].replaceFirst("^#{1,6}\\s+", "").strip();
                String label = lines[start].startsWith("#") && !headingText.isBlank() ? headingText : "Section " + (order + 1);
                var evidence = section(document, source, ++order, label, block.toString().stripTrailing());
                add(evidence, LOCATION, VALUES.createLiteral("Lines " + (start + 1) + "–" + i));
                add(evidence, START_LINE, VALUES.createLiteral(start + 1));
                add(evidence, END_LINE, VALUES.createLiteral(i));
                block.setLength(0);
            }
            if (i < lines.length && !lines[i].isBlank()) {
                if (block.length() == 0) start = i;
                block.append(lines[i]).append('\n');
            }
        }
    }

    private IRI document(String name, IRI source) {
        var document = VALUES.createIRI(source.stringValue() + "/document");
        type(DOCUMENT, "Document");
        type(SECTION, "Document section");
        schema.add(HAS_SECTION, RDF.TYPE, OWL.OBJECTPROPERTY);
        schema.add(HAS_SECTION, RDFS.DOMAIN, DOCUMENT);
        schema.add(HAS_SECTION, RDFS.RANGE, SECTION);
        add(document, RDF.TYPE, DOCUMENT);
        add(document, RDFS.LABEL, VALUES.createLiteral(name));
        add(document, DCTERMS.SOURCE, source);
        if (primary == null) primary = DOCUMENT;
        return document;
    }

    private IRI section(IRI document, IRI source, int order, String label, String text) {
        var section = VALUES.createIRI(document.stringValue() + "/section/" + order);
        add(section, RDF.TYPE, SECTION);
        add(section, RDFS.LABEL, VALUES.createLiteral(label));
        add(section, DCTERMS.SOURCE, source);
        add(section, TEXT, VALUES.createLiteral(text));
        add(document, HAS_SECTION, section);
        return section;
    }

    private void readGraph(Input input) throws IOException {
        RDFFormat format = switchFormat(input.format);
        var parser = Rio.createParser(format);
        if (format.equals(RDFFormat.JSONLD)) {
            parser.set(JSONLDSettings.SECURE_MODE, true).set(JSONLDSettings.WHITELIST, Set.of());
        }
        parser.setRDFHandler(new AbstractRDFHandler() {
            @Override public void handleStatement(Statement statement) { include(statement); }
        });
        parser.parse(new StringReader(input.content), iri("file/" + encoded(input.name) + "/").stringValue());
    }

    private void include(Statement statement) {
        assertions.add(statement);
        bounded();
        if (statement.getSubject() instanceof IRI && statement.getPredicate().equals(RDF.TYPE)
                && statement.getObject() instanceof IRI) {
            var entity = (IRI) statement.getObject();
            String namespace = entity.getNamespace();
            if (!Set.of(OWL.NAMESPACE, RDF.NAMESPACE, RDFS.NAMESPACE).contains(namespace)) {
                type(entity, StudioObjectReader.humanize(entity.stringValue()));
                if (primary == null) primary = entity;
            }
        }
    }

    private static RDFFormat switchFormat(String format) {
        switch (format) {
            case "nt": return RDFFormat.NTRIPLES;
            case "nq": return RDFFormat.NQUADS;
            case "trig": return RDFFormat.TRIG;
            case "jsonld": return RDFFormat.JSONLD;
            default: return RDFFormat.TURTLE;
        }
    }

    private void finish(ObjectNode draft, ObjectNode documents, String name) {
        var output = new StringWriter();
        Rio.write(assertions, output, RDFFormat.NQUADS);
        documents.put("facts", output.toString());
        if (documents.path("ontology").asText().isBlank()) {
            types.forEach((type, label) -> {
                schema.add(type, RDF.TYPE, OWL.CLASS);
                schema.add(type, RDFS.LABEL, VALUES.createLiteral(label));
            });
            var model = new StringWriter();
            Rio.write(schema, model, RDFFormat.TURTLE);
            documents.put("ontology", model.toString());
        }
        if (documents.path("mapping").asText().isBlank()) {
            draft.put("format", "obda");
            documents.put("mapping", EMPTY_MAPPING);
        }
        if (documents.path("jdbc").asText().isBlank()) {
            documents.put("jdbc", "jdbc.url=jdbc:duckdb:\njdbc.driver=org.duckdb.DuckDBDriver\n");
        }
        if (documents.path("query").asText().isBlank()) {
            documents.put("query", "SELECT ?subject ?property ?value WHERE { ?subject ?property ?value } LIMIT 50");
        }
        if (!draft.has("business")) {
            String display = name.length() > 120 ? name.substring(0, 120) : name;
            var settings = StudioProject.readOnly(draft, display, (primary == null ? SOURCE : primary).stringValue());
            draft.set("business", settings.workspace().get("business"));
        }
        long bytes = draft.path("business").toString().getBytes(StandardCharsets.UTF_8).length;
        for (var item : documents) bytes += item.asText().getBytes(StandardCharsets.UTF_8).length;
        if (bytes > StudioWorkspace.MAX_BYTES) throw new IllegalArgumentException("The generated workspace exceeds 1 MiB. Select fewer files.");
    }

    private void type(IRI iri, String label) { types.putIfAbsent(iri, label); }

    private void add(Resource subject, IRI predicate, Value value) {
        assertions.add(subject, predicate, value);
        bounded();
    }

    private void bounded() {
        if (assertions.size() > MAX_FACTS) throw new IllegalArgumentException("The import exceeds 6,000 facts. Select fewer files.");
    }

    private static IRI iri(String suffix) { return VALUES.createIRI(NS + suffix); }
    static String encoded(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }
}

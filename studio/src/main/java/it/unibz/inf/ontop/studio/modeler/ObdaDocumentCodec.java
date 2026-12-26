package it.unibz.inf.ontop.studio.modeler;

import com.google.common.collect.ImmutableList;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import it.unibz.inf.ontop.injection.TargetQueryParserFactory;
import it.unibz.inf.ontop.model.atom.RDFAtomPredicate;
import it.unibz.inf.ontop.model.term.DBConstant;
import it.unibz.inf.ontop.model.term.IRIConstant;
import it.unibz.inf.ontop.model.term.ImmutableFunctionalTerm;
import it.unibz.inf.ontop.model.term.ImmutableTerm;
import it.unibz.inf.ontop.model.term.RDFLiteralConstant;
import it.unibz.inf.ontop.model.term.Variable;
import it.unibz.inf.ontop.model.term.functionsymbol.RDFTermFunctionSymbol;
import it.unibz.inf.ontop.model.term.functionsymbol.db.DBTypeConversionFunctionSymbol;
import it.unibz.inf.ontop.model.term.functionsymbol.db.IRIStringTemplateFunctionSymbol;
import it.unibz.inf.ontop.model.type.RDFDatatype;
import it.unibz.inf.ontop.model.type.TermTypeInference;
import it.unibz.inf.ontop.model.vocabulary.RDF;
import it.unibz.inf.ontop.spec.mapping.PrefixManager;
import it.unibz.inf.ontop.spec.mapping.TargetAtom;
import it.unibz.inf.ontop.spec.mapping.parser.TargetQueryParser;
import it.unibz.inf.ontop.spec.mapping.pp.SQLPPMapping;
import it.unibz.inf.ontop.spec.mapping.pp.SQLPPTriplesMap;
import it.unibz.inf.ontop.spec.mapping.serializer.impl.TargetQueryRenderer;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.rio.Rio;
import org.eclipse.rdf4j.rio.WriterConfig;
import org.eclipse.rdf4j.rio.helpers.BasicWriterSettings;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lossless OBDA (.obda) line-span codec + R2RML (.r2rml.ttl) read compatibility.
 * Preserves `;` comments, `[PrefixDeclaration]`, `[SourceDeclaration]`, and untouched stanzas byte-for-byte.
 */
public final class ObdaDocumentCodec {
    private static final Pattern SLOT_RE = Pattern.compile("\\{([^{}]+)}");
    private static final Pattern FROM_REL_RE = Pattern.compile(
            "\\bFROM\\s+(\"(?:[^\"]|\"\")+\"(?:\\s*\\.\\s*\"(?:[^\"]|\"\")+\")*|[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SELECT_PROJECTION_RE = Pattern.compile(
            "(?is)^\\s*SELECT\\s+(?:DISTINCT\\s+)?(.+?)\\s+FROM\\s+");

    private ObdaDocumentCodec() {}

    public static final class PropertyBinding {
        public String propertyIri;
        public String column;
        public String datatypeIri;
        public boolean objectProperty;
        public String targetIriTemplate;

        public PropertyBinding() {}

        public PropertyBinding(String propertyIri, String column, String datatypeIri,
                               boolean objectProperty, String targetIriTemplate) {
            this.propertyIri = propertyIri;
            this.column = column;
            this.datatypeIri = datatypeIri;
            this.objectProperty = objectProperty;
            this.targetIriTemplate = targetIriTemplate;
        }
    }

    public static final class ParsedTriplesMap {
        public final String mappingId;
        public final String sourceSql;
        public final String rawTarget;
        public final String subjectTemplate;
        public final List<String> classIris;
        public final List<PropertyBinding> propertyBindings;
        public final String relationRef;
        public final String sourceType; // BASE_TABLE | ONTOP_LENS

        ParsedTriplesMap(String mappingId, String sourceSql, String rawTarget, String subjectTemplate,
                         List<String> classIris, List<PropertyBinding> propertyBindings,
                         String relationRef, String sourceType) {
            this.mappingId = mappingId;
            this.sourceSql = sourceSql;
            this.rawTarget = rawTarget;
            this.subjectTemplate = subjectTemplate;
            this.classIris = classIris;
            this.propertyBindings = propertyBindings;
            this.relationRef = relationRef;
            this.sourceType = sourceType;
        }
    }

    public static final class ParsedMappings {
        public final String format; // obda | r2rml
        public final Map<String, String> prefixes; // without trailing colon
        public final List<ParsedTriplesMap> triplesMaps;
        public final String parseError;

        ParsedMappings(String format, Map<String, String> prefixes,
                       List<ParsedTriplesMap> triplesMaps, String parseError) {
            this.format = format;
            this.prefixes = prefixes;
            this.triplesMaps = triplesMaps;
            this.parseError = parseError;
        }
    }

    public static final class TriplesMapPatch {
        public enum Kind { UPSERT, REMOVE }

        public Kind kind;
        public String mappingId;
        public String subjectTemplate;
        public String classIri;
        public String sourceSql;
        public List<PropertyBinding> propertyBindings = new ArrayList<>();
    }

    public static final class StanzaSpan {
        public final String mappingId;
        public final int commentStart;
        public final int stanzaStart;
        public final int endOffset;

        StanzaSpan(String mappingId, int commentStart, int stanzaStart, int endOffset) {
            this.mappingId = mappingId;
            this.commentStart = commentStart;
            this.stanzaStart = stanzaStart;
            this.endOffset = endOffset;
        }
    }

    public static final class ObdaSpanIndex {
        public final int prefixTagLineEnd; // -1 if absent
        public final int prefixSectionEnd; // offset where new prefixes insert
        public final int mappingSectionStart; // offset of [MappingDeclaration]
        public final int endCollectionOffset; // offset of ]]
        public final Map<String, String> declaredPrefixes; // without trailing colon
        public final Map<String, StanzaSpan> stanzas;

        ObdaSpanIndex(int prefixTagLineEnd, int prefixSectionEnd, int mappingSectionStart,
                      int endCollectionOffset, Map<String, String> declaredPrefixes,
                      Map<String, StanzaSpan> stanzas) {
            this.prefixTagLineEnd = prefixTagLineEnd;
            this.prefixSectionEnd = prefixSectionEnd;
            this.mappingSectionStart = mappingSectionStart;
            this.endCollectionOffset = endCollectionOffset;
            this.declaredPrefixes = declaredPrefixes;
            this.stanzas = stanzas;
        }
    }

    public static ParsedMappings parse(String mappingText, boolean isR2rml) {
        if (mappingText == null || mappingText.isBlank()) {
            return new ParsedMappings(isR2rml ? "r2rml" : "obda", new LinkedHashMap<>(), List.of(), null);
        }
        try {
            OntopSQLOWLAPIConfiguration.Builder<?> builder = OntopSQLOWLAPIConfiguration.defaultBuilder()
                    .jdbcDriver("dummy").jdbcUrl("dummy").jdbcUser("").jdbcPassword("");
            if (isR2rml) {
                builder.r2rmlMappingReader(new StringReader(mappingText));
            } else {
                builder.nativeOntopMappingReader(new StringReader(mappingText));
            }
            OntopSQLOWLAPIConfiguration cfg = builder.build();
            SQLPPMapping pp = cfg.loadProvidedPPMapping();
            Map<String, String> prefixes = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : pp.getPrefixManager().getPrefixMap().entrySet()) {
                String k = entry.getKey();
                if (k.endsWith(":")) k = k.substring(0, k.length() - 1);
                prefixes.put(k, entry.getValue());
            }
            TargetQueryRenderer renderer = new TargetQueryRenderer(pp.getPrefixManager());
            List<ParsedTriplesMap> maps = new ArrayList<>();
            for (SQLPPTriplesMap tm : pp.getTripleMaps()) {
                String sql = tm.getSourceQuery().getSQL();
                String rawTarget = tm.getOptionalTargetString().orElseGet(() -> renderer.encode(tm.getTargetAtoms()));
                String subjectTemplate = "";
                Set<String> classIris = new LinkedHashSet<>();
                List<PropertyBinding> bindings = new ArrayList<>();
                for (TargetAtom atom : tm.getTargetAtoms()) {
                    RDFAtomPredicate pred = (RDFAtomPredicate) atom.getProjectionAtom().getPredicate();
                    ImmutableTerm sTerm = pred.getSubject(atom.getSubstitutedTerms());
                    ImmutableTerm pTerm = pred.getProperty(atom.getSubstitutedTerms());
                    ImmutableTerm oTerm = pred.getObject(atom.getSubstitutedTerms());
                    if (subjectTemplate.isEmpty()) {
                        subjectTemplate = extractTemplateOrIri(sTerm);
                    }
                    String pIri = extractIri(pTerm);
                    if (RDF.TYPE.getIRIString().equals(pIri)) {
                        String cls = extractIri(oTerm);
                        if (!cls.isEmpty()) classIris.add(cls);
                    } else if (!pIri.isEmpty()) {
                        bindings.add(extractBinding(pIri, oTerm));
                    }
                }
                String relRef = extractRelationFromSql(sql);
                String sourceType = isLensRelationSql(sql) ? "ONTOP_LENS" : "BASE_TABLE";
                maps.add(new ParsedTriplesMap(
                        tm.getId(), sql, rawTarget, subjectTemplate,
                        new ArrayList<>(classIris), bindings, relRef, sourceType));
            }
            return new ParsedMappings(isR2rml ? "r2rml" : "obda", prefixes, maps, null);
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new ParsedMappings(isR2rml ? "r2rml" : "obda", new LinkedHashMap<>(), List.of(), msg);
        }
    }

    public static String upsertOrRemoveMappings(String baseObda,
                                                Map<String, String> newPrefixes,
                                                List<TriplesMapPatch> patches) throws Exception {
        String source = baseObda == null ? "" : baseObda;
        if (patches == null || patches.isEmpty()) {
            return source;
        }
        ObdaSpanIndex index = indexObda(source);
        Map<String, String> effectivePrefixes = new LinkedHashMap<>(index.declaredPrefixes);
        Map<String, String> prefixesToInsert = new LinkedHashMap<>();
        if (newPrefixes != null) {
            for (Map.Entry<String, String> e : newPrefixes.entrySet()) {
                String k = e.getKey().endsWith(":") ? e.getKey().substring(0, e.getKey().length() - 1) : e.getKey();
                if (!effectivePrefixes.containsKey(k)) {
                    prefixesToInsert.put(k, e.getValue());
                    effectivePrefixes.put(k, e.getValue());
                }
            }
        }
        // Standard prefixes when creating fresh OBDA
        if (source.isBlank()) {
            addDefaultPrefix(effectivePrefixes, prefixesToInsert, "rdfs", "http://www.w3.org/2000/01/rdf-schema#");
            addDefaultPrefix(effectivePrefixes, prefixesToInsert, "xsd", "http://www.w3.org/2001/XMLSchema#");
        }

        // Handle completely empty OBDA file cleanly
        if (source.isBlank() || index.mappingSectionStart < 0 || index.endCollectionOffset < 0) {
            StringBuilder fresh = new StringBuilder();
            fresh.append("[PrefixDeclaration]\n");
            for (Map.Entry<String, String> e : effectivePrefixes.entrySet()) {
                fresh.append(e.getKey()).append(":\t").append(e.getValue()).append('\n');
            }
            fresh.append("\n[MappingDeclaration] @collection [[\n");
            for (TriplesMapPatch patch : patches) {
                if (patch == null || patch.kind == TriplesMapPatch.Kind.REMOVE) continue;
                fresh.append(renderStanza(patch, effectivePrefixes)).append('\n');
            }
            fresh.append("]]\n");
            String rendered = fresh.toString();
            verifyObdaRoundTrip(rendered);
            return rendered;
        }

        // Surgical span patching preserving `;` comments and untouched stanzas byte-for-byte
        List<int[]> removeRanges = new ArrayList<>();
        List<String> editTexts = new ArrayList<>();
        List<String> insertedStanzas = new ArrayList<>();

        // 1. Insert missing prefixes inside [PrefixDeclaration]
        if (!prefixesToInsert.isEmpty()) {
            StringBuilder pAdd = new StringBuilder();
            for (Map.Entry<String, String> e : prefixesToInsert.entrySet()) {
                pAdd.append(e.getKey()).append(":\t").append(e.getValue()).append('\n');
            }
            if (index.prefixTagLineEnd >= 0) {
                removeRanges.add(new int[]{index.prefixSectionEnd, index.prefixSectionEnd});
                editTexts.add(pAdd.toString());
            } else {
                removeRanges.add(new int[]{index.mappingSectionStart, index.mappingSectionStart});
                editTexts.add("[PrefixDeclaration]\n" + pAdd + "\n");
            }
        }

        // 2. Patch/remove/insert mappingId stanzas
        for (TriplesMapPatch patch : patches) {
            if (patch == null) continue;
            if (patch.mappingId == null || patch.mappingId.isBlank()) {
                throw new IllegalArgumentException("OBDA mapping patch requires a non-blank mappingId.");
            }
            StanzaSpan existing = index.stanzas.get(patch.mappingId.strip());
            if (patch.kind == TriplesMapPatch.Kind.REMOVE) {
                if (existing != null) {
                    removeRanges.add(new int[]{existing.commentStart, existing.endOffset});
                    editTexts.add("");
                }
            } else {
                String stanza = renderStanza(patch, effectivePrefixes);
                if (existing != null) {
                    removeRanges.add(new int[]{existing.stanzaStart, existing.endOffset});
                    editTexts.add(stanza);
                } else {
                    insertedStanzas.add(stanza);
                }
            }
        }

        if (!insertedStanzas.isEmpty()) {
            StringBuilder appendBlock = new StringBuilder();
            String beforeEnd = source.substring(0, index.endCollectionOffset);
            if (!beforeEnd.endsWith("\n")) {
                appendBlock.append("\n\n");
            } else if (!beforeEnd.endsWith("\n\n") && !beforeEnd.stripTrailing().endsWith("[[")) {
                appendBlock.append('\n');
            }
            for (String s : insertedStanzas) {
                appendBlock.append(s).append('\n');
            }
            removeRanges.add(new int[]{index.endCollectionOffset, index.endCollectionOffset});
            editTexts.add(appendBlock.toString());
        }

        // Apply back-to-front
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < removeRanges.size(); i++) order.add(i);
        order.sort((a, b) -> Integer.compare(removeRanges.get(b)[0], removeRanges.get(a)[0]));
        StringBuilder out = new StringBuilder(source);
        for (int idx : order) {
            int[] range = removeRanges.get(idx);
            out.replace(range[0], range[1], editTexts.get(idx));
        }
        String result = new String(out.toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        if (!source.contains("[SourceDeclaration]")) {
            verifyObdaRoundTrip(result);
        }
        return result;
    }

    public static void verifyObdaRoundTrip(String obdaText) throws Exception {
        if (obdaText == null || obdaText.isBlank()) return;
        OntopSQLOWLAPIConfiguration cfg = OntopSQLOWLAPIConfiguration.defaultBuilder()
                .nativeOntopMappingReader(new StringReader(obdaText))
                .jdbcDriver("dummy").jdbcUrl("dummy").jdbcUser("").jdbcPassword("")
                .build();
        cfg.loadProvidedPPMapping();
    }

    /**
     * Canonical rendering of a TriplesMap stanza using Ontop's TargetQueryParser + TargetQueryRenderer
     * whenever prefixes cover target terms cleanly.
     */
    private static String renderStanza(TriplesMapPatch patch, Map<String, String> prefixes) {
        String id = patch.mappingId.strip();
        String subj = patch.subjectTemplate.strip();
        StringBuilder rawTarget = new StringBuilder();
        rawTarget.append('<').append(subj).append("> a <").append(patch.classIri.strip()).append('>');
        if (patch.propertyBindings != null) {
            for (PropertyBinding b : patch.propertyBindings) {
                if (b == null || b.propertyIri == null || b.propertyIri.isBlank()) continue;
                rawTarget.append(" ; <").append(b.propertyIri.strip()).append("> ");
                if (b.objectProperty) {
                    String objTpl = (b.targetIriTemplate != null && !b.targetIriTemplate.isBlank())
                            ? b.targetIriTemplate.strip()
                            : "{" + b.column.strip() + "}";
                    rawTarget.append('<').append(objTpl).append('>');
                } else {
                    rawTarget.append('{').append(b.column.strip()).append('}');
                    if (b.datatypeIri != null && !b.datatypeIri.isBlank()
                            && !"http://www.w3.org/2001/XMLSchema#string".equals(b.datatypeIri.strip())
                            && !"http://www.w3.org/2000/01/rdf-schema#Literal".equals(b.datatypeIri.strip())) {
                        rawTarget.append("^^<").append(b.datatypeIri.strip()).append('>');
                    }
                }
            }
        }
        rawTarget.append(" .");

        String finalTarget = canonicalizeTargetWithOntop(rawTarget.toString(), prefixes);
        String sql = patch.sourceSql.strip()
                .replace("\r\n", "\n")
                .replace("\n", "\n\t\t\t");
        return "mappingId\t" + id + "\n"
                + "target\t\t" + finalTarget + "\n"
                + "source\t\t" + sql + "\n";
    }

    private static String canonicalizeTargetWithOntop(String rawTarget, Map<String, String> prefixes) {
        try {
            Map<String, String> withColon = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : prefixes.entrySet()) {
                String k = e.getKey().endsWith(":") ? e.getKey() : e.getKey() + ":";
                withColon.put(k, e.getValue());
            }
            OntopSQLOWLAPIConfiguration cfg = OntopSQLOWLAPIConfiguration.defaultBuilder()
                    .nativeOntopMappingReader(new StringReader("[PrefixDeclaration]\n\n[MappingDeclaration] @collection [[\n]]\n"))
                    .jdbcDriver("dummy").jdbcUrl("dummy").jdbcUser("").jdbcPassword("")
                    .build();
            PrefixManager pm = cfg.getSpecificationFactory().createPrefixManager(com.google.common.collect.ImmutableMap.copyOf(withColon));
            TargetQueryParser parser = cfg.getInjector().getInstance(TargetQueryParserFactory.class).createParser(pm);
            ImmutableList<TargetAtom> atoms = parser.parse(rawTarget);
            String rendered = new TargetQueryRenderer(pm).encode(atoms).strip();
            return rendered.isEmpty() ? rawTarget : rendered;
        } catch (Exception ignored) {
            return rawTarget;
        }
    }

    public static ObdaSpanIndex indexObda(String text) {
        int len = text.length();
        int prefixTagLineEnd = -1;
        int prefixSectionEnd = 0;
        int mappingSectionStart = -1;
        int endCollectionOffset = -1;
        Map<String, String> prefixes = new LinkedHashMap<>();
        Map<String, StanzaSpan> stanzas = new LinkedHashMap<>();

        boolean inPrefixes = false;
        boolean inMappings = false;
        int curCommentStart = -1;
        int curStanzaStart = -1;
        String curMappingId = null;

        int pos = 0;
        while (pos < len) {
            int lineStart = pos;
            int nl = text.indexOf('\n', pos);
            int lineEnd = nl < 0 ? len : nl + 1;
            String rawLine = nl < 0 ? text.substring(pos) : text.substring(pos, nl);
            String trimmed = rawLine.strip();
            pos = lineEnd;

            if (trimmed.contains("[PrefixDeclaration]")) {
                inPrefixes = true;
                inMappings = false;
                prefixTagLineEnd = lineEnd;
                prefixSectionEnd = lineEnd;
                continue;
            }
            if (trimmed.contains("[MappingDeclaration]")) {
                inPrefixes = false;
                inMappings = true;
                mappingSectionStart = lineStart;
                curCommentStart = -1;
                curStanzaStart = -1;
                curMappingId = null;
                continue;
            }
            if (inPrefixes) {
                if (trimmed.isEmpty()) {
                    prefixSectionEnd = lineStart;
                    inPrefixes = false;
                } else if (!trimmed.startsWith(";")) {
                    String[] toks = trimmed.split("[\\t ]+", 2);
                    if (toks.length == 2) {
                        String key = toks[0].endsWith(":") ? toks[0].substring(0, toks[0].length() - 1) : toks[0];
                        prefixes.put(key, toks[1].strip());
                    }
                    prefixSectionEnd = lineEnd;
                }
                continue;
            }
            if (inMappings) {
                if (trimmed.equals("]]")) {
                    if (curMappingId != null) {
                        int attach = curCommentStart >= 0 ? curCommentStart : curStanzaStart;
                        stanzas.put(curMappingId, new StanzaSpan(curMappingId, attach, curStanzaStart, lineStart));
                    }
                    endCollectionOffset = lineStart;
                    inMappings = false;
                    continue;
                }
                if (trimmed.isEmpty()) {
                    if (curMappingId != null) {
                        int attach = curCommentStart >= 0 ? curCommentStart : curStanzaStart;
                        stanzas.put(curMappingId, new StanzaSpan(curMappingId, attach, curStanzaStart, lineEnd));
                        curMappingId = null;
                        curStanzaStart = -1;
                    }
                    curCommentStart = -1;
                    continue;
                }
                if (trimmed.startsWith(";")) {
                    if (curMappingId == null && curCommentStart < 0) {
                        curCommentStart = lineStart;
                    }
                    continue;
                }
                if (curMappingId == null) {
                    String[] toks = rawLine.split("[\\t ]+", 2);
                    if (toks.length >= 2 && "mappingId".equals(toks[0].strip())) {
                        curMappingId = toks[1].strip();
                        curStanzaStart = lineStart;
                    }
                }
            }
        }
        return new ObdaSpanIndex(prefixTagLineEnd, prefixSectionEnd, mappingSectionStart,
                endCollectionOffset, prefixes, stanzas);
    }

    public static Set<String> extractTemplateSlots(String template) {
        Set<String> slots = new LinkedHashSet<>();
        if (template == null) return slots;
        Matcher m = SLOT_RE.matcher(template);
        while (m.find()) {
            String name = m.group(1).strip();
            if (!name.isEmpty()) slots.add(name);
        }
        return slots;
    }

    public static String extractRelationFromSql(String sql) {
        if (sql == null) return "";
        Matcher m = FROM_REL_RE.matcher(sql);
        if (m.find()) {
            return m.group(1).strip();
        }
        return "";
    }

    public static boolean isLensRelationSql(String sql) {
        if (sql == null) return false;
        String lower = sql.toLowerCase(Locale.ROOT);
        return lower.contains("\"lenses\".") || lower.contains("lenses.\"p_") || lower.contains("lenses.p_");
    }

    public static Set<String> extractSelectColumns(String sql) {
        Set<String> cols = new LinkedHashSet<>();
        if (sql == null || sql.isBlank()) return cols;
        Matcher m = SELECT_PROJECTION_RE.matcher(sql);
        if (!m.find()) return cols;
        String proj = m.group(1).strip();
        if ("*".equals(proj)) return cols; // wildcard means defer to relation catalog
        List<String> parts = splitTopLevelCommas(proj);
        for (String raw : parts) {
            String item = raw.strip();
            if (item.isEmpty()) continue;
            // Check AS alias
            Matcher asM = Pattern.compile("(?is)\\bAS\\s+(\"(?:[^\"]|\"\")+\"|[A-Za-z_][A-Za-z0-9_]*)$").matcher(item);
            if (asM.find()) {
                cols.add(stripQuotes(asM.group(1)));
                continue;
            }
            // Otherwise trailing identifier
            Matcher colM = Pattern.compile("(\"(?:[^\"]|\"\")+\"|[A-Za-z_][A-Za-z0-9_]*)$").matcher(item);
            if (colM.find()) {
                cols.add(stripQuotes(colM.group(1)));
            }
        }
        return cols;
    }

    private static List<String> splitTopLevelCommas(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean inStr = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'') inStr = !inStr;
            else if (!inStr) {
                if (c == '(') depth++;
                else if (c == ')' && depth > 0) depth--;
                else if (c == ',' && depth == 0) {
                    out.add(text.substring(start, i));
                    start = i + 1;
                }
            }
        }
        out.add(text.substring(start));
        return out;
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return s;
    }

    private static void addDefaultPrefix(Map<String, String> effective, Map<String, String> toInsert,
                                         String prefix, String ns) {
        if (!effective.containsKey(prefix)) {
            effective.put(prefix, ns);
            toInsert.put(prefix, ns);
        }
    }

    private static String extractTemplateOrIri(ImmutableTerm term) {
        if (term instanceof IRIConstant) {
            return ((IRIConstant) term).getIRI().getIRIString();
        }
        if (term instanceof ImmutableFunctionalTerm) {
            ImmutableFunctionalTerm ift = (ImmutableFunctionalTerm) term;
            if (ift.getFunctionSymbol() instanceof RDFTermFunctionSymbol) {
                ImmutableTerm lex = ift.getTerm(0);
                if (lex instanceof ImmutableFunctionalTerm) {
                    ImmutableFunctionalTerm lexFn = (ImmutableFunctionalTerm) lex;
                    if (lexFn.getFunctionSymbol() instanceof IRIStringTemplateFunctionSymbol) {
                        IRIStringTemplateFunctionSymbol sym = (IRIStringTemplateFunctionSymbol) lexFn.getFunctionSymbol();
                        String tpl = sym.getTemplate().toString();
                        // Replace {} placeholders with variable names in order
                        StringBuilder sb = new StringBuilder();
                        int argIdx = 0;
                        int i = 0;
                        while (i < tpl.length()) {
                            if (i + 1 < tpl.length() && tpl.charAt(i) == '{' && tpl.charAt(i + 1) == '}') {
                                ImmutableTerm arg = argIdx < lexFn.getTerms().size() ? lexFn.getTerm(argIdx) : null;
                                argIdx++;
                                String varName = arg instanceof Variable ? ((Variable) arg).getName() : "v" + argIdx;
                                sb.append('{').append(varName).append('}');
                                i += 2;
                            } else {
                                sb.append(tpl.charAt(i));
                                i++;
                            }
                        }
                        return sb.toString();
                    }
                }
                if (lex instanceof Variable) {
                    return "{" + ((Variable) lex).getName() + "}";
                }
            }
        }
        if (term instanceof Variable) {
            return "{" + ((Variable) term).getName() + "}";
        }
        return term.toString();
    }

    private static String extractIri(ImmutableTerm term) {
        if (term instanceof IRIConstant) {
            return ((IRIConstant) term).getIRI().getIRIString();
        }
        return "";
    }

    private static PropertyBinding extractBinding(String propIri, ImmutableTerm oTerm) {
        if (oTerm instanceof IRIConstant) {
            return new PropertyBinding(propIri, "", "", true, ((IRIConstant) oTerm).getIRI().getIRIString());
        }
        if (oTerm instanceof ImmutableFunctionalTerm) {
            ImmutableFunctionalTerm ift = (ImmutableFunctionalTerm) oTerm;
            ImmutableTerm uncast = DBTypeConversionFunctionSymbol.uncast(ift);
            if (uncast instanceof Variable) {
                return new PropertyBinding(propIri, ((Variable) uncast).getName(), "", false, "");
            }
            if (ift.getFunctionSymbol() instanceof RDFTermFunctionSymbol) {
                ImmutableTerm lex = ift.getTerm(0);
                ImmutableTerm uncastLex = lex instanceof ImmutableFunctionalTerm
                        ? DBTypeConversionFunctionSymbol.uncast((ImmutableFunctionalTerm) lex) : lex;
                Optional<RDFDatatype> dt = ift.inferType()
                        .flatMap(TermTypeInference::getTermType)
                        .filter(t -> t instanceof RDFDatatype)
                        .map(t -> (RDFDatatype) t);
                if (dt.isPresent()) {
                    String col = uncastLex instanceof Variable ? ((Variable) uncastLex).getName()
                            : (uncastLex instanceof DBConstant ? ((DBConstant) uncastLex).getValue() : "");
                    return new PropertyBinding(propIri, col, dt.get().getIRI().getIRIString(), false, "");
                }
                // IRI template / object property
                String tpl = extractTemplateOrIri(ift);
                Set<String> slots = extractTemplateSlots(tpl);
                String firstCol = slots.isEmpty() ? "" : slots.iterator().next();
                return new PropertyBinding(propIri, firstCol, "", true, tpl);
            }
        }
        if (oTerm instanceof Variable) {
            return new PropertyBinding(propIri, ((Variable) oTerm).getName(), "", false, "");
        }
        if (oTerm instanceof RDFLiteralConstant) {
            RDFLiteralConstant lit = (RDFLiteralConstant) oTerm;
            return new PropertyBinding(propIri, "", lit.getType().getIRI().getIRIString(), false, "");
        }
        return new PropertyBinding(propIri, "", "", false, "");
    }

    /** Utility kept for clean R2RML serialization when generating from scratch. */
    public static String writeR2rmlModel(Model model) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WriterConfig cfg = new WriterConfig();
        cfg.set(BasicWriterSettings.PRETTY_PRINT, true);
        cfg.set(BasicWriterSettings.INLINE_BLANK_NODES, true);
        Rio.write(model, out, RDFFormat.TURTLE, cfg);
        return out.toString(StandardCharsets.UTF_8);
    }

    public static Model parseR2rmlModel(String text) throws Exception {
        Model m = new LinkedHashModel();
        if (text == null || text.isBlank()) return m;
        var parser = Rio.createParser(RDFFormat.TURTLE);
        parser.setRDFHandler(new org.eclipse.rdf4j.rio.helpers.StatementCollector(m));
        parser.parse(new StringReader(text), "https://example.org/base/");
        return m;
    }
}

package it.unibz.inf.ontop.studio.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import it.unibz.inf.ontop.action.ActionExecutionException;
import it.unibz.inf.ontop.action.ActionPrincipal;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.ActionService;
import it.unibz.inf.ontop.action.PreflightDryRunResult;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/** Runs Action boundary test suites inside an isolated temporary DuckDB sandbox with unconditional rollback verification. */
public final class ActionSandboxRunner {
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();
    private static final byte[] SANDBOX_DIGEST_KEY = new byte[32];

    static {
        new SecureRandom().nextBytes(SANDBOX_DIGEST_KEY);
    }

    private ActionSandboxRunner() {}

    public static ObjectNode runSuite(String ontologyTtl,
                                      String mappingText,
                                      boolean isR2rml,
                                      String shapesTtl,
                                      FunctionCatalog functions,
                                      String actionsTtl,
                                      String writesYaml,
                                      ActionTestSuiteSpec suite) {
        ObjectMapper mapper = StudioSourceSupport.json();
        ArrayNode resultsArr = mapper.createArrayNode();
        int passed = 0;
        int failed = 0;
        Path tempDir = null;
        try {
            Class.forName("org.duckdb.DuckDBDriver");
            tempDir = Files.createTempDirectory("dyontop-action-sandbox-");
            Path dbFile = tempDir.resolve("sandbox.duckdb");
            String jdbcUrl = "jdbc:duckdb:" + dbFile.toAbsolutePath();
            DataSource ds = new SimpleDriverDataSource(jdbcUrl);

            String duckdbWrites = rewriteDialectToDuckDb(writesYaml);
            ActionRegistry registry = ActionRegistry.load(
                    suite.dataSource,
                    new ByteArrayInputStream(actionsTtl.getBytes(StandardCharsets.UTF_8)),
                    new ByteArrayInputStream(duckdbWrites.getBytes(StandardCharsets.UTF_8)),
                    functions == null ? FunctionCatalog.empty() : functions);

            Properties props = new Properties();
            props.setProperty("jdbc.url", jdbcUrl);
            props.setProperty("jdbc.driver", "org.duckdb.DuckDBDriver");
            props.setProperty("ontop.cache.query.size", "0");
            props.setProperty("ontop.queryLogging", "false");

            for (ActionTestSuiteSpec.TestCaseSpec tc : suite.cases) {
                var builder = OntopSQLOWLAPIConfiguration.defaultBuilder()
                        .properties(props)
                        .ontologyReader(new StringReader(ontologyTtl));
                if (isR2rml) {
                    builder.r2rmlMappingReader(new StringReader(mappingText));
                } else {
                    builder.nativeOntopMappingReader(new StringReader(mappingText));
                }
                OntopSQLOWLAPIConfiguration ontopCfg = builder.build();
                ObjectNode caseResult = runSingleCase(ds, ontopCfg, registry, shapesTtl, suite, tc, mapper);
                resultsArr.add(caseResult);
                if (caseResult.path("passed").asBoolean(false)) passed++;
                else failed++;
            }
            return mapper.createObjectNode()
                    .put("ok", true)
                    .put("suiteId", suite.id)
                    .put("actionIri", suite.actionIri)
                    .put("allPassed", failed == 0 && passed > 0)
                    .put("passedCount", passed)
                    .put("failedCount", failed)
                    .put("totalCount", passed + failed)
                    .set("cases", resultsArr);
        } catch (Exception e) {
            return mapper.createObjectNode()
                    .put("ok", false)
                    .put("suiteId", suite.id)
                    .put("allPassed", false)
                    .put("passedCount", passed)
                    .put("failedCount", failed + 1)
                    .put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                    .set("cases", resultsArr);
        } finally {
            if (tempDir != null) {
                deleteRecursively(tempDir);
            }
        }
    }

    private static ObjectNode runSingleCase(DataSource ds,
                                            OntopSQLOWLAPIConfiguration ontopCfg,
                                            ActionRegistry registry,
                                            String shapesTtl,
                                            ActionTestSuiteSpec suite,
                                            ActionTestSuiteSpec.TestCaseSpec tc,
                                            ObjectMapper mapper) {
        try {
            // Fresh schema + seed rows for each isolated boundary case.
            List<String> schemaSql = suite.effectiveFixtureSchemaSql();
            List<String> seedSql = suite.effectiveSeedSql(tc);
            String concurrentSql = suite.effectiveConcurrentMutationSql(tc);
            try (Connection setup = ds.getConnection(); Statement st = setup.createStatement()) {
                for (String ddl : schemaSql) {
                    st.execute(ddl);
                }
                for (String seed : seedSql) {
                    st.execute(seed);
                }
            }

            ActionRegistry.ActionType actionType = registry.describe(suite.actionIri, suite.actionVersion)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Action not found in registry: " + suite.actionIri + "@" + suite.actionVersion));
            registry.validateDatabase(ds);

            ActionService service = new ActionService(ds, ontopCfg, registry, SANDBOX_DIGEST_KEY, shapesTtl);
            ActionPrincipal principal = new ActionPrincipal(tc.tenantId, tc.actorId, new LinkedHashSet<>(tc.roles));
            Map<String, Value> inputs = parseTypedInputs(actionType, tc);

            String beforeSnapshot = dumpTableState(ds, schemaSql);
            Map<String, Value> pinnedOriginals = null;
            Long expectedVersion = null;
            if (concurrentSql != null && !concurrentSql.isBlank()) {
                Map<String, Value> snap = service.captureOriginalSnapshot(
                        principal, suite.actionIri, suite.actionVersion, tc.targetIri, inputs);
                pinnedOriginals = new LinkedHashMap<>();
                for (Map.Entry<String, Value> e : snap.entrySet()) {
                    if ("__syntheticRowVersion".equals(e.getKey())) {
                        expectedVersion = Long.valueOf(e.getValue().stringValue());
                    } else {
                        pinnedOriginals.put(e.getKey(), e.getValue());
                    }
                }
                try (Connection mutator = ds.getConnection(); Statement st = mutator.createStatement()) {
                    st.execute(concurrentSql);
                }
                beforeSnapshot = dumpTableState(ds, schemaSql);
            }

            PreflightDryRunResult dryRun = service.preflightDryRun(
                    principal, suite.actionIri, suite.actionVersion, tc.targetIri, inputs,
                    expectedVersion, pinnedOriginals, shapesTtl);

            String afterSnapshot = dumpTableState(ds, schemaSql);
            boolean zeroResidue = beforeSnapshot.equals(afterSnapshot);

            ActionTestSuiteSpec.ExpectedOutcome actual = classifyOutcome(dryRun, tc.expectedOutcome);
            boolean outcomeMatches = actual == tc.expectedOutcome;
            boolean codeMatches = tc.expectedViolationCode.isEmpty()
                    || dryRun.getGuardFailures().stream()
                    .anyMatch(gf -> tc.expectedViolationCode.equals(gf.get("code")))
                    || dryRun.getMessage().contains(tc.expectedViolationCode);
            boolean conflictColsMatch = tc.expectedConflictColumns.isEmpty()
                    || dryRun.getConflictColumns().containsAll(tc.expectedConflictColumns);
            boolean casePassed = zeroResidue && outcomeMatches && codeMatches && conflictColsMatch;

            ObjectNode out = mapper.createObjectNode()
                    .put("id", tc.id)
                    .put("label", tc.label)
                    .put("passed", casePassed)
                    .put("zeroResidue", zeroResidue)
                    .put("expectedOutcome", tc.expectedOutcome.name())
                    .put("actualOutcome", actual.name())
                    .put("concurrencyMode", dryRun.getConcurrencyMode().name())
                    .put("errorCode", dryRun.getErrorCode())
                    .put("message", dryRun.getMessage());
            out.set("dryRun", dryRun.toJson());
            ArrayNode cc = out.putArray("conflictColumns");
            dryRun.getConflictColumns().forEach(cc::add);
            return out;
        } catch (Exception e) {
            return mapper.createObjectNode()
                    .put("id", tc.id)
                    .put("label", tc.label)
                    .put("passed", false)
                    .put("zeroResidue", true)
                    .put("expectedOutcome", tc.expectedOutcome.name())
                    .put("actualOutcome", "ERROR")
                    .put("errorCode", e instanceof ActionExecutionException
                            ? ((ActionExecutionException) e).getCode().name() : "SANDBOX_ERROR")
                    .put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private static ActionTestSuiteSpec.ExpectedOutcome classifyOutcome(
            PreflightDryRunResult dryRun,
            ActionTestSuiteSpec.ExpectedOutcome expectedHint) {
        if (dryRun.isValid()) {
            boolean hasNullOriginal = dryRun.getResolvedOriginals().values().stream().anyMatch(v -> v == null);
            if (hasNullOriginal && expectedHint == ActionTestSuiteSpec.ExpectedOutcome.NULL_ORIGINAL_MATCH) {
                return ActionTestSuiteSpec.ExpectedOutcome.NULL_ORIGINAL_MATCH;
            }
            return ActionTestSuiteSpec.ExpectedOutcome.HAPPY_PATH;
        }
        String code = dryRun.getErrorCode();
        if ("WRITE_CONFLICT".equals(code)) {
            return ActionTestSuiteSpec.ExpectedOutcome.CONCURRENT_MODIFICATION_CONFLICT;
        }
        if ("SHACL_POSTCONDITION_FAILED".equals(code)) {
            return ActionTestSuiteSpec.ExpectedOutcome.SHACL_VIOLATION;
        }
        if ("PRECONDITION_FAILED".equals(code)) {
            boolean isSparql = dryRun.getGuardFailures().stream()
                    .anyMatch(gf -> "SPARQL_GUARD".equals(gf.get("code")));
            return isSparql
                    ? ActionTestSuiteSpec.ExpectedOutcome.SPARQL_GUARD_REJECT
                    : ActionTestSuiteSpec.ExpectedOutcome.FUNCTION_GUARD_REJECT;
        }
        return ActionTestSuiteSpec.ExpectedOutcome.FUNCTION_GUARD_REJECT;
    }

    private static Map<String, Value> parseTypedInputs(ActionRegistry.ActionType actionType,
                                                       ActionTestSuiteSpec.TestCaseSpec tc) {
        Map<String, ActionRegistry.Parameter> schema = new LinkedHashMap<>();
        for (ActionRegistry.Parameter p : actionType.getInputs()) {
            schema.put(p.getName(), p);
        }
        Map<String, Value> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : tc.inputs.entrySet()) {
            ActionRegistry.Parameter p = schema.get(e.getKey());
            if (p != null) {
                out.put(e.getKey(), p.parse(e.getValue()));
            } else {
                String dt = tc.inputDatatypes.getOrDefault(e.getKey(), "http://www.w3.org/2001/XMLSchema#string");
                out.put(e.getKey(), RDF.createLiteral(e.getValue(), RDF.createIRI(dt)));
            }
        }
        return out;
    }

    static String rewriteDialectToDuckDb(String writesYaml) throws IOException {
        JsonNode root = YAML.readTree(writesYaml);
        if (root != null && root.isObject() && root.path("mappings").isArray()) {
            for (JsonNode m : root.path("mappings")) {
                if (m.isObject()) {
                    ((ObjectNode) m).put("dialect", "duckdb");
                }
            }
            return YAML.writeValueAsString(root);
        }
        return writesYaml;
    }

    private static String dumpTableState(DataSource ds, List<String> fixtureSchemaSql) throws SQLException {
        Set<String> tables = new LinkedHashSet<>();
        for (String ddl : fixtureSchemaSql) {
            var matcher = java.util.regex.Pattern.compile(
                    "(?i)CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([a-z_][a-z_0-9]*\\.[a-z_][a-z_0-9]*)").matcher(ddl);
            if (matcher.find()) {
                tables.add(matcher.group(1));
            }
        }
        StringBuilder sb = new StringBuilder();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            for (String tbl : tables) {
                sb.append(tbl).append(':');
                try (ResultSet rs = st.executeQuery("SELECT * FROM " + tbl + " ORDER BY 1, 2")) {
                    int cols = rs.getMetaData().getColumnCount();
                    while (rs.next()) {
                        sb.append('[');
                        for (int i = 1; i <= cols; i++) {
                            if (i > 1) sb.append(',');
                            Object v = rs.getObject(i);
                            sb.append(v == null ? "<NULL>" : v.toString());
                        }
                        sb.append(']');
                    }
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static void deleteRecursively(Path dir) {
        try (var stream = Files.walk(dir)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
            for (Path p : paths) {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private static final class SimpleDriverDataSource implements DataSource {
        private final String url;

        SimpleDriverDataSource(String url) {
            this.url = url;
        }

        @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(url); }
        @Override public Connection getConnection(String u, String p) throws SQLException { return getConnection(); }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) {}
        @Override public void setLoginTimeout(int seconds) {}
        @Override public int getLoginTimeout() { return 0; }
        @Override public Logger getParentLogger() { return Logger.getGlobal(); }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("Not a wrapper"); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}

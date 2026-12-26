package it.unibz.inf.ontop.action;

import it.unibz.inf.ontop.action.function.EvalExSandboxConfiguration;
import it.unibz.inf.ontop.action.function.FunctionCatalog;
import it.unibz.inf.ontop.action.function.FunctionEvaluator;
import it.unibz.inf.ontop.action.function.FunctionKind;
import it.unibz.inf.ontop.action.function.FunctionPushdownTranspiler;
import it.unibz.inf.ontop.action.function.OntologyFunctionSpec;
import it.unibz.inf.ontop.action.function.PushdownMode;
import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;

import static org.junit.Assert.*;

/** Tests deterministic EvalEx functions, AST pushdown transpilation, optimistic-lock modes, and DuckDB savepoint preflight. */
public class OntologyFunctionAndLockTest {
    private static final SimpleValueFactory RDF = SimpleValueFactory.getInstance();
    private static final String NS = "https://example.org/maint/";

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void enforcesSandboxAllowlistLimitsAndCaseSensitiveStrings() {
        var expr = EvalExSandboxConfiguration.parseAndValidate(
                "IF(STR_CONTAINS(UPPER(code), 'PUMP') && STR_STARTS_WITH(code, 'P-') && STR_LEN(code) >= 4, +10 + -2, 0)",
                Set.of("code"));
        assertNotNull(expr);

        assertThrows(IllegalArgumentException.class,
                () -> EvalExSandboxConfiguration.parseAndValidate("undeclaredVar + 1", Set.of("temp")));
        assertThrows(IllegalArgumentException.class,
                () -> EvalExSandboxConfiguration.parseAndValidate("SQRT(temp)", Set.of("temp")));

        StringBuilder tooManyNodes = new StringBuilder("1");
        for (int i = 0; i < 80; i++) {
            tooManyNodes.append(" + 1");
        }
        assertThrows(IllegalArgumentException.class,
                () -> EvalExSandboxConfiguration.parseAndValidate(tooManyNodes.toString(), Set.of()));

        String longLiteral = "'" + "a".repeat(4097) + "'";
        assertThrows(IllegalArgumentException.class,
                () -> EvalExSandboxConfiguration.parseAndValidate(longLiteral, Set.of()));

        OntologyFunctionSpec containsSpec = new OntologyFunctionSpec(
                "case_sensitive_contains",
                FunctionKind.PRECONDITION_GUARD,
                NS + "Equipment",
                "",
                XSD.BOOLEAN,
                Map.of("tag", new OntologyFunctionSpec.InputBinding(
                        "tag", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, NS + "tag", XSD.STRING.stringValue())),
                "STR_CONTAINS(tag, 'Alert') && !STR_CONTAINS(tag, 'alert')",
                PushdownMode.AUTO,
                "CASE_MISMATCH",
                "Tag {tag} must contain capitalized Alert.",
                "Case sensitive check",
                "Verifies custom STR_CONTAINS stays case-sensitive.");
        assertTrue(FunctionEvaluator.evaluateGuard(containsSpec, Map.of("tag", RDF.createLiteral("Pump Alert"))).isPassed());
        var rejected = FunctionEvaluator.evaluateGuard(containsSpec, Map.of("tag", RDF.createLiteral("Pump alert")));
        assertFalse(rejected.isPassed());
        assertEquals("CASE_MISMATCH", rejected.getViolationCode());
        assertEquals("Tag Pump alert must contain capitalized Alert.", rejected.getMessage());
    }

    @Test
    public void evaluatesDerivedTypesDeterministicallyAndTranspilesAstSafely() {
        var inputs = new LinkedHashMap<String, OntologyFunctionSpec.InputBinding>();
        inputs.put("temp", new OntologyFunctionSpec.InputBinding(
                "temp", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, NS + "temperatureC", XSD.DECIMAL.stringValue()));
        OntologyFunctionSpec derived = new OntologyFunctionSpec(
                "thermal_risk_score",
                FunctionKind.DERIVED_PROPERTY,
                NS + "Equipment",
                NS + "thermalRiskScore",
                XSD.DECIMAL,
                inputs,
                "IF(COALESCE(temp, 0) > 80, ROUND((COALESCE(temp, 0) - 40) * 1.5, 2), ROUND(COALESCE(temp, 0) * 0.5, 2))",
                PushdownMode.AUTO,
                "",
                "",
                "Thermal Risk Score",
                "Deterministic score.");

        Literal hot = FunctionEvaluator.evaluateDerived(derived,
                Map.of("temp", RDF.createLiteral("100.0", XSD.DECIMAL)));
        assertNotNull(hot);
        assertEquals(XSD.DECIMAL, hot.getDatatype());
        assertEquals(0, new java.math.BigDecimal("90").compareTo(hot.decimalValue()));

        Literal nullTemp = FunctionEvaluator.evaluateDerived(derived, Map.of());
        assertNotNull(nullTemp);
        assertEquals(0, new java.math.BigDecimal("0").compareTo(nullTemp.decimalValue()));

        String sqlPg = FunctionPushdownTranspiler.toSqlExpression(derived, Map.of("temp", "temperature_c"), "postgresql")
                .orElseThrow();
        String sqlDuck = FunctionPushdownTranspiler.toSqlExpression(derived, Map.of("temp", "temperature_c"), "duckdb")
                .orElseThrow();
        assertTrue("Expected CASE WHEN SQL pushdown: " + sqlPg, sqlPg.contains("CASE WHEN"));
        assertTrue("Expected COALESCE SQL pushdown: " + sqlDuck, sqlDuck.contains("COALESCE("));
        assertTrue("Expected ROUND SQL pushdown: " + sqlDuck, sqlDuck.contains("ROUND("));

        String sparql = FunctionPushdownTranspiler.toSparqlBind(derived, Map.of("temp", "temp"), "risk")
                .orElseThrow();
        assertTrue("Expected BIND(... AS ?risk): " + sparql, sparql.startsWith("BIND(") && sparql.endsWith(" AS ?risk)"));

        OntologyFunctionSpec memoryOnly = new OntologyFunctionSpec(
                "memory_only_score", FunctionKind.DERIVED_PROPERTY, NS + "Equipment", NS + "thermalRiskScore",
                XSD.INTEGER, inputs, "ROUND(COALESCE(temp, 0), 0)", PushdownMode.MEMORY_ONLY, "", "", "", "");
        assertTrue(FunctionPushdownTranspiler.toSqlExpression(memoryOnly, Map.of("temp", "temperature_c"), "duckdb").isEmpty());
        assertTrue(FunctionPushdownTranspiler.toSparqlBind(memoryOnly, Map.of("temp", "temp"), "risk").isEmpty());

        var paramInputs = Map.of("delta", new OntologyFunctionSpec.InputBinding(
                "delta", OntologyFunctionSpec.InputSourceKind.ACTION_PARAM, "delta", XSD.DECIMAL.stringValue()));
        OntologyFunctionSpec actionParamFn = new OntologyFunctionSpec(
                "param_only_fn", FunctionKind.DERIVED_PROPERTY, NS + "Equipment", NS + "thermalRiskScore",
                XSD.DECIMAL, paramInputs, "ABS(delta)", PushdownMode.AUTO, "", "", "", "");
        assertTrue(FunctionPushdownTranspiler.toSqlExpression(actionParamFn, Map.of(), "postgresql").isEmpty());
        assertTrue(FunctionPushdownTranspiler.toSparqlBind(actionParamFn, Map.of(), "out").isEmpty());

        OntologyFunctionSpec dateSpec = new OntologyFunctionSpec(
                "echo_date", FunctionKind.DERIVED_PROPERTY, NS + "Equipment", NS + "inspectedOn",
                XSD.DATE, Map.of("d", new OntologyFunctionSpec.InputBinding(
                        "d", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, NS + "inspectedOn", XSD.DATE.stringValue())),
                "d", PushdownMode.MEMORY_ONLY, "", "", "", "");
        Literal d = FunctionEvaluator.evaluateDerived(dateSpec, Map.of("d", RDF.createLiteral("2026-12-26", XSD.DATE)));
        assertEquals(XSD.DATE, d.getDatatype());
        assertEquals("2026-12-26", d.getLabel());
    }

    @Test
    public void keepsLegacyOrderActionsDefaultingToKeyAndRowVersion() throws Exception {
        ActionRegistry registry = ActionRegistryTest.load(
                ActionRegistryTest.resource("order-actions.ttl"),
                ActionRegistryTest.resource("order-actions.yaml"));
        var caller = new ActionPrincipal("north", "editor", Set.of("order_editor"));
        for (ActionRegistry.ActionType type : registry.list(caller)) {
            assertEquals(ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION, type.getConcurrencyMode());
            assertFalse(type.isWeakConcurrency());
        }
    }

    @Test
    public void executesNullSafeModifiedOriginalsConflictDiagnosisAndShaclRollbackOnDuckDb() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        Path dbFile = temp.newFolder("duck").toPath().resolve("maint.duckdb");
        String jdbcUrl = "jdbc:duckdb:" + dbFile.toAbsolutePath();
        DataSource ds = new SimpleDuckDataSource(jdbcUrl);
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA ops");
            st.execute("CREATE TABLE ops.equipment (tenant_id VARCHAR, equipment_id VARCHAR, temperature_c DECIMAL(10, 2), last_note VARCHAR, status VARCHAR, PRIMARY KEY (tenant_id, equipment_id))");
            st.execute("INSERT INTO ops.equipment VALUES ('north', 'P-17', 72.0, NULL, 'READY')");
        }

        String ont = "@prefix ex: <" + NS + "> .\n"
                + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "ex:Maint a owl:Ontology .\n"
                + "ex:Equipment a owl:Class .\n"
                + "ex:tenant a owl:DatatypeProperty ; rdfs:domain ex:Equipment ; rdfs:range xsd:string .\n"
                + "ex:equipmentId a owl:DatatypeProperty ; rdfs:domain ex:Equipment ; rdfs:range xsd:string .\n"
                + "ex:temperatureC a owl:DatatypeProperty ; rdfs:domain ex:Equipment ; rdfs:range xsd:decimal .\n"
                + "ex:lastNote a owl:DatatypeProperty ; rdfs:domain ex:Equipment ; rdfs:range xsd:string .\n"
                + "ex:status a owl:DatatypeProperty ; rdfs:domain ex:Equipment ; rdfs:range xsd:string .\n";

        String obda = "[PrefixDeclaration]\n"
                + "ex:\t" + NS + "\n"
                + "xsd:\thttp://www.w3.org/2001/XMLSchema#\n\n"
                + "[MappingDeclaration] @collection [[\n"
                + "mappingId\teq-read\n"
                + "target\t\tex:eq/{tenant_id}/{equipment_id} a ex:Equipment ; ex:tenant {tenant_id}^^xsd:string ; "
                + "ex:equipmentId {equipment_id}^^xsd:string ; ex:temperatureC {temperature_c}^^xsd:decimal ; "
                + "ex:lastNote {last_note}^^xsd:string ; ex:status {status}^^xsd:string .\n"
                + "source\t\tSELECT tenant_id, equipment_id, temperature_c, last_note, status FROM ops.equipment\n"
                + "]]\n";

        String shapes = "@prefix ex: <" + NS + "> .\n"
                + "@prefix sh: <http://www.w3.org/ns/shacl#> .\n"
                + "ex:TempShape a sh:NodeShape ; sh:targetClass ex:Equipment ; "
                + "sh:property [ sh:path ex:temperatureC ; sh:maxInclusive 150.0 ; sh:message \"Max 150 C\" ] .\n";

        FunctionCatalog functions = FunctionCatalog.of(List.of(
                new OntologyFunctionSpec("thermal_risk", FunctionKind.DERIVED_PROPERTY, NS + "Equipment",
                        NS + "thermalRisk", XSD.DECIMAL,
                        Map.of("temp", new OntologyFunctionSpec.InputBinding(
                                "temp", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, NS + "temperatureC", XSD.DECIMAL.stringValue())),
                        "ROUND(temp * 0.5, 2)", PushdownMode.AUTO, "", "", "Risk", ""),
                new OntologyFunctionSpec("safe_temp_guard", FunctionKind.PRECONDITION_GUARD, NS + "Equipment",
                        "", XSD.BOOLEAN,
                        Map.of("temp", new OntologyFunctionSpec.InputBinding(
                                "temp", OntologyFunctionSpec.InputSourceKind.PROPERTY_IRI, NS + "temperatureC", XSD.DECIMAL.stringValue())),
                        "temp < 120", PushdownMode.AUTO, "OVERHEAT", "Temp {temp} exceeds 120", "Safe", "")));

        String actionsTtl = "@prefix dy: <https://example.org/dy-ontop/action#> .\n"
                + "@prefix ex: <" + NS + "> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "ex:dispatchV1 a dy:Action ;\n"
                + "    dy:actionIri ex:dispatch ;\n"
                + "    dy:version \"1.0.0\" ;\n"
                + "    dy:target ex:targetEq ;\n"
                + "    dy:policy ex:pol ;\n"
                + "    dy:functionGuard ( \"safe_temp_guard\" ) ;\n"
                + "    dy:parameter ex:pId, ex:pOT, ex:pON, ex:pOS, ex:pNT, ex:pNote, ex:pStat ;\n"
                + "    dy:preconditions ( [ dy:name \"notRetired\" ; dy:uses \"target\", \"tenant\" ; dy:ask \"PREFIX ex: <" + NS + "> ASK { ?target a ex:Equipment ; ex:tenant ?tenant ; ex:status ?s . FILTER(?s != 'RETIRED') }\" ] ) .\n"
                + "ex:targetEq dy:class ex:Equipment ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyAndModifiedOriginals ; "
                + "dy:tenantPredicate ex:tenant ; dy:keyPredicate ex:equipmentId ; dy:keyParameter \"equipmentId\" .\n"
                + "ex:pId dy:name \"equipmentId\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n"
                + "ex:pOT dy:name \"origTemp\" ; dy:source dy:Derived ; dy:datatype xsd:decimal ; dy:required false .\n"
                + "ex:pON dy:name \"origNote\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required false .\n"
                + "ex:pOS dy:name \"origStatus\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required false .\n"
                + "ex:pNT dy:name \"nextTemp\" ; dy:source dy:Input ; dy:datatype xsd:decimal ; dy:required true .\n"
                + "ex:pNote dy:name \"note\" ; dy:source dy:Input ; dy:datatype xsd:string ; dy:required false .\n"
                + "ex:pStat dy:name \"targetStatus\" ; dy:source dy:Input ; dy:datatype xsd:string ; dy:required true .\n";

        String writesYaml = "schemaVersion: 1\n"
                + "relations:\n"
                + "  ops.equipment:\n"
                + "    tenantColumn: tenant_id\n"
                + "    keyColumn: equipment_id\n"
                + "policies:\n"
                + "  " + NS + "pol:\n"
                + "    roles: [eng]\n"
                + "mappings:\n"
                + "  - actionIri: " + NS + "dispatch\n"
                + "    actionVersion: \"1.0.0\"\n"
                + "    dataSource: maint\n"
                + "    dialect: duckdb\n"
                + "    expectedOriginals:\n"
                + "      temperature_c: origTemp\n"
                + "      last_note: origNote\n"
                + "      status: origStatus\n"
                + "    bindings:\n"
                + "      inputs: [target, tenant]\n"
                + "      outputs:\n"
                + "        equipmentId: equipmentId\n"
                + "        origTemp: origTemp\n"
                + "        origNote: origNote\n"
                + "        origStatus: origStatus\n"
                + "      select: |\n"
                + "        PREFIX ex: <" + NS + ">\n"
                + "        SELECT ?equipmentId ?origTemp ?origNote ?origStatus WHERE {\n"
                + "          ?target a ex:Equipment ; ex:tenant ?tenant ; ex:equipmentId ?equipmentId .\n"
                + "          OPTIONAL { ?target ex:temperatureC ?origTemp . }\n"
                + "          OPTIONAL { ?target ex:lastNote ?origNote . }\n"
                + "          OPTIONAL { ?target ex:status ?origStatus . }\n"
                + "        }\n"
                + "    steps:\n"
                + "      - id: upd\n"
                + "        operation: UPDATE\n"
                + "        sql: |\n"
                + "          UPDATE ops.equipment SET status = ?, last_note = ?, temperature_c = ?\n"
                + "          WHERE tenant_id = ? AND equipment_id = ?\n"
                + "            AND temperature_c IS NOT DISTINCT FROM ?\n"
                + "            AND last_note IS NOT DISTINCT FROM ?\n"
                + "            AND status IS NOT DISTINCT FROM ?\n"
                + "        parameters:\n"
                + "          - { parameter: targetStatus, jdbcType: VARCHAR }\n"
                + "          - { parameter: note, jdbcType: VARCHAR, onAbsent: setNull }\n"
                + "          - { parameter: nextTemp, jdbcType: DECIMAL }\n"
                + "          - { parameter: tenant, jdbcType: VARCHAR }\n"
                + "          - { parameter: equipmentId, jdbcType: VARCHAR }\n"
                + "          - { parameter: origTemp, jdbcType: DECIMAL, onAbsent: setNull }\n"
                + "          - { parameter: origNote, jdbcType: VARCHAR, onAbsent: setNull }\n"
                + "          - { parameter: origStatus, jdbcType: VARCHAR, onAbsent: setNull }\n"
                + "        expectedRows: { min: 1, max: 1 }\n";

        ActionRegistry registry = ActionRegistry.load("maint",
                new ByteArrayInputStream(actionsTtl.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(writesYaml.getBytes(StandardCharsets.UTF_8)),
                functions);
        registry.validateDatabase(ds);

        Properties props = new Properties();
        props.setProperty("jdbc.url", jdbcUrl);
        props.setProperty("jdbc.driver", "org.duckdb.DuckDBDriver");
        OntopStandaloneSQLConfiguration ontop = OntopStandaloneSQLConfiguration.defaultBuilder()
                .properties(props)
                .nativeOntopMappingReader(new StringReader(obda))
                .build();
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        ActionService service = new ActionService(ds, ontop, registry, key, shapes);
        ActionPrincipal principal = new ActionPrincipal("north", "alice", Set.of("eng"));
        String target = NS + "eq/north/P-17";

        // 1. Null-safe happy path + synthetic version 0 + derived field + zero residue.
        Map<String, Value> okInputs = Map.of(
                "nextTemp", RDF.createLiteral("80.0", XSD.DECIMAL),
                "note", RDF.createLiteral("Checked"),
                "targetStatus", RDF.createLiteral("DISPATCHED"));
        PreflightDryRunResult happy = service.preflightDryRun(
                principal, NS + "dispatch", "1.0.0", target, okInputs, null, null, shapes);
        assertTrue(happy.getMessage(), happy.isValid());
        assertTrue(happy.isRolledBack());
        assertEquals(Long.valueOf(0L), happy.getReviewedVersion());
        assertEquals(ActionPlan.UpdateConcurrencyMode.KEY_AND_MODIFIED_ORIGINALS, happy.getConcurrencyMode());
        assertTrue(happy.getResolvedOriginals().containsKey("last_note") && happy.getResolvedOriginals().get("last_note") == null);
        assertFalse(happy.getComputedFields().isEmpty());
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT status, temperature_c FROM ops.equipment WHERE equipment_id = 'P-17'")) {
            assertTrue(rs.next());
            assertEquals("READY", rs.getString(1));
        }

        // 2. SHACL postcondition violation rolls back cleanly.
        Map<String, Value> badTempInputs = Map.of(
                "nextTemp", RDF.createLiteral("180.0", XSD.DECIMAL),
                "targetStatus", RDF.createLiteral("DISPATCHED"));
        PreflightDryRunResult shaclFail = service.preflightDryRun(
                principal, NS + "dispatch", "1.0.0", target, badTempInputs, null, null, shapes);
        assertFalse(shaclFail.isValid());
        assertEquals("SHACL_POSTCONDITION_FAILED", shaclFail.getErrorCode());

        // 3. Concurrent modification conflict attributes exact diverged columns.
        Map<String, Value> pinned = new LinkedHashMap<>();
        pinned.put("origTemp", RDF.createLiteral("72.0", XSD.DECIMAL));
        pinned.put("origNote", null);
        pinned.put("origStatus", RDF.createLiteral("READY"));
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("UPDATE ops.equipment SET temperature_c = 95.5, status = 'COOLING' WHERE equipment_id = 'P-17'");
        }
        PreflightDryRunResult conflict = service.preflightDryRun(
                principal, NS + "dispatch", "1.0.0", target, okInputs, 0L, pinned, shapes);
        assertFalse(conflict.isValid());
        assertEquals("WRITE_CONFLICT", conflict.getErrorCode());
        assertTrue("Expected temperature_c & status in conflictColumns: " + conflict.getConflictColumns(),
                conflict.getConflictColumns().containsAll(List.of("temperature_c", "status")));

        // 4. Function guard rejects overheat before SPARQL ASK guard.
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("UPDATE ops.equipment SET temperature_c = 135.0, status = 'RETIRED' WHERE equipment_id = 'P-17'");
        }
        PreflightDryRunResult guardFail = service.preflightDryRun(
                principal, NS + "dispatch", "1.0.0", target, okInputs, null, null, shapes);
        assertFalse(guardFail.isValid());
        assertEquals("PRECONDITION_FAILED", guardFail.getErrorCode());
        assertEquals("OVERHEAT", guardFail.getGuardFailures().get(0).get("code"));

        // 5. SPARQL ASK guard rejects when function guard passes.
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("UPDATE ops.equipment SET temperature_c = 72.0, status = 'RETIRED' WHERE equipment_id = 'P-17'");
        }
        PreflightDryRunResult askFail = service.preflightDryRun(
                principal, NS + "dispatch", "1.0.0", target, okInputs, null, null, shapes);
        assertFalse(askFail.isValid());
        assertEquals("PRECONDITION_FAILED", askFail.getErrorCode());
        assertEquals("SPARQL_GUARD", askFail.getGuardFailures().get(0).get("code"));

        // 6. Target concurrently deleted reports TARGET_UNAVAILABLE.
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DELETE FROM ops.equipment WHERE equipment_id = 'P-17'");
        }
        ActionPlan plan = registry.get(NS + "dispatch", "1.0.0", principal);
        try (Connection conn = ds.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Directly verify diagnose path via pinned originals doesn't exist by checking preflightDryRun missing target.
                PreflightDryRunResult missing = service.preflightDryRun(
                        principal, NS + "dispatch", "1.0.0", target, okInputs, 0L, pinned, shapes);
                assertFalse(missing.isValid());
                assertEquals("TARGET_UNAVAILABLE", missing.getErrorCode());
                assertNotNull(plan);
            } finally {
                conn.rollback();
            }
        }
    }

    @Test
    public void flagsKeyOnlyActionsAsWeakConcurrency() throws Exception {
        String ttl = "@prefix dy: <https://example.org/dy-ontop/action#> .\n"
                + "@prefix ex: <" + NS + "> .\n"
                + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
                + "ex:pingV1 a dy:Action ; dy:actionIri ex:ping ; dy:version \"1.0.0\" ; "
                + "dy:target ex:t ; dy:policy ex:p ; dy:parameter ex:k, ex:s ; dy:preconditions () .\n"
                + "ex:t dy:class ex:Equipment ; dy:mode dy:Existing ; dy:concurrencyMode dy:KeyOnly ; "
                + "dy:tenantPredicate ex:tenant ; dy:keyPredicate ex:equipmentId ; dy:keyParameter \"equipmentId\" .\n"
                + "ex:k dy:name \"equipmentId\" ; dy:source dy:Derived ; dy:datatype xsd:string ; dy:required true .\n"
                + "ex:s dy:name \"status\" ; dy:source dy:Input ; dy:datatype xsd:string ; dy:required true .\n";
        String yaml = "schemaVersion: 1\n"
                + "relations: { ops.equipment: { tenantColumn: tenant_id, keyColumn: equipment_id } }\n"
                + "policies: { " + NS + "p: { roles: [eng] } }\n"
                + "mappings:\n"
                + "  - actionIri: " + NS + "ping\n"
                + "    actionVersion: \"1.0.0\"\n"
                + "    dataSource: maint\n"
                + "    dialect: duckdb\n"
                + "    bindings:\n"
                + "      inputs: [target, tenant]\n"
                + "      outputs: { equipmentId: equipmentId }\n"
                + "      select: \"PREFIX ex: <" + NS + "> SELECT ?equipmentId WHERE { ?target a ex:Equipment ; ex:tenant ?tenant ; ex:equipmentId ?equipmentId . }\"\n"
                + "    steps:\n"
                + "      - id: u\n"
                + "        operation: UPDATE\n"
                + "        sql: \"UPDATE ops.equipment SET status = ? WHERE tenant_id = ? AND equipment_id = ?\"\n"
                + "        parameters:\n"
                + "          - { parameter: status, jdbcType: VARCHAR }\n"
                + "          - { parameter: tenant, jdbcType: VARCHAR }\n"
                + "          - { parameter: equipmentId, jdbcType: VARCHAR }\n"
                + "        expectedRows: { min: 1, max: 1 }\n";
        ActionRegistry reg = ActionRegistry.load("maint",
                new ByteArrayInputStream(ttl.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
        ActionRegistry.ActionType type = reg.describe(NS + "ping", "1.0.0").orElseThrow();
        assertEquals(ActionPlan.UpdateConcurrencyMode.KEY_ONLY, type.getConcurrencyMode());
        assertTrue(type.isWeakConcurrency());
    }

    private static final class SimpleDuckDataSource implements DataSource {
        private final String jdbcUrl;
        SimpleDuckDataSource(String jdbcUrl) { this.jdbcUrl = jdbcUrl; }
        @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(jdbcUrl); }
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

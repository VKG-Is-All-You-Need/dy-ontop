package it.unibz.inf.ontop.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Structured outcome of a transactional savepoint rollback preflight dry-run. */
public final class PreflightDryRunResult {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String status;
    private final boolean valid;
    private final String errorCode;
    private final String message;
    private final ActionPlan.UpdateConcurrencyMode concurrencyMode;
    private final boolean weakConcurrencyWarning;
    private final Long reviewedVersion;
    private final List<String> sqlPreview;
    private final Map<String, String> resolvedOriginals;
    private final Map<String, String> computedFields;
    private final Map<String, Integer> affectedRowsByStep;
    private final List<String> conflictColumns;
    private final List<Map<String, String>> guardFailures;
    private final List<String> shaclViolations;
    private final boolean rolledBack;

    public PreflightDryRunResult(String status,
                                 boolean valid,
                                 String errorCode,
                                 String message,
                                 ActionPlan.UpdateConcurrencyMode concurrencyMode,
                                 boolean weakConcurrencyWarning,
                                 Long reviewedVersion,
                                 List<String> sqlPreview,
                                 Map<String, String> resolvedOriginals,
                                 Map<String, String> computedFields,
                                 Map<String, Integer> affectedRowsByStep,
                                 List<String> conflictColumns,
                                 List<Map<String, String>> guardFailures,
                                 List<String> shaclViolations,
                                 boolean rolledBack) {
        this.status = status;
        this.valid = valid;
        this.errorCode = errorCode == null ? "" : errorCode;
        this.message = message == null ? "" : message;
        this.concurrencyMode = concurrencyMode == null ? ActionPlan.UpdateConcurrencyMode.KEY_AND_ROW_VERSION : concurrencyMode;
        this.weakConcurrencyWarning = weakConcurrencyWarning;
        this.reviewedVersion = reviewedVersion;
        this.sqlPreview = sqlPreview == null ? List.of() : List.copyOf(sqlPreview);
        this.resolvedOriginals = resolvedOriginals == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(resolvedOriginals));
        this.computedFields = computedFields == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(computedFields));
        this.affectedRowsByStep = affectedRowsByStep == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(affectedRowsByStep));
        this.conflictColumns = conflictColumns == null ? List.of() : List.copyOf(conflictColumns);
        this.guardFailures = guardFailures == null ? List.of() : List.copyOf(guardFailures);
        this.shaclViolations = shaclViolations == null ? List.of() : List.copyOf(shaclViolations);
        this.rolledBack = rolledBack;
    }

    public String getStatus() { return status; }
    public boolean isValid() { return valid; }
    public String getErrorCode() { return errorCode; }
    public String getMessage() { return message; }
    public ActionPlan.UpdateConcurrencyMode getConcurrencyMode() { return concurrencyMode; }
    public boolean isWeakConcurrencyWarning() { return weakConcurrencyWarning; }
    public Long getReviewedVersion() { return reviewedVersion; }
    public List<String> getSqlPreview() { return sqlPreview; }
    public Map<String, String> getResolvedOriginals() { return resolvedOriginals; }
    public Map<String, String> getComputedFields() { return computedFields; }
    public Map<String, Integer> getAffectedRowsByStep() { return affectedRowsByStep; }
    public List<String> getConflictColumns() { return conflictColumns; }
    public List<Map<String, String>> getGuardFailures() { return guardFailures; }
    public List<String> getShaclViolations() { return shaclViolations; }
    public boolean isRolledBack() { return rolledBack; }

    public ObjectNode toJson() {
        ObjectNode out = JSON.createObjectNode()
                .put("status", status)
                .put("valid", valid)
                .put("errorCode", errorCode)
                .put("message", message)
                .put("concurrencyMode", concurrencyMode.name())
                .put("weakConcurrencyWarning", weakConcurrencyWarning)
                .put("rolledBack", rolledBack);
        if (reviewedVersion != null) {
            out.put("reviewedVersion", reviewedVersion.toString());
        }
        ArrayNode sqlArr = out.putArray("sqlPreview");
        sqlPreview.forEach(sqlArr::add);
        ObjectNode origNode = out.putObject("resolvedOriginals");
        resolvedOriginals.forEach((k, v) -> {
            if (v == null) origNode.putNull(k);
            else origNode.put(k, v);
        });
        ObjectNode compNode = out.putObject("computedFields");
        computedFields.forEach((k, v) -> {
            if (v == null) compNode.putNull(k);
            else compNode.put(k, v);
        });
        ObjectNode rowsNode = out.putObject("affectedRowsByStep");
        affectedRowsByStep.forEach(rowsNode::put);
        ArrayNode ccArr = out.putArray("conflictColumns");
        conflictColumns.forEach(ccArr::add);
        ArrayNode gfArr = out.putArray("guardFailures");
        for (Map<String, String> gf : guardFailures) {
            ObjectNode item = gfArr.addObject();
            gf.forEach(item::put);
        }
        ArrayNode svArr = out.putArray("shaclViolations");
        shaclViolations.forEach(svArr::add);
        return out;
    }
}

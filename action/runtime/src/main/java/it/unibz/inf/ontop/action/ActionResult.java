package it.unibz.inf.ontop.action;

import org.eclipse.rdf4j.model.Value;

import java.util.Map;
import java.util.UUID;

/** The committed result shared by the first successful execution and all matching retries. */
public final class ActionResult {
    private final UUID executionId;
    private final String actionIri;
    private final String actionVersion;
    private final String targetIri;
    private final Value targetKey;
    private final Long previousVersion;
    private final Long rowVersion;
    private final Map<String, Integer> affectedRows;

    ActionResult(UUID executionId, String actionIri, String actionVersion, String targetIri, Value targetKey,
                 Long previousVersion, Long rowVersion, Map<String, Integer> affectedRows) {
        this.executionId = executionId;
        this.actionIri = actionIri;
        this.actionVersion = actionVersion;
        this.targetIri = targetIri;
        this.targetKey = targetKey;
        this.previousVersion = previousVersion;
        this.rowVersion = rowVersion;
        this.affectedRows = Map.copyOf(affectedRows);
    }

    public UUID getExecutionId() { return executionId; }
    public String getActionIri() { return actionIri; }
    public String getActionVersion() { return actionVersion; }
    public String getTargetIri() { return targetIri; }
    public Value getTargetKey() { return targetKey; }
    public Long getPreviousVersion() { return previousVersion; }
    public Long getRowVersion() { return rowVersion; }
    public Map<String, Integer> getAffectedRows() { return affectedRows; }
}

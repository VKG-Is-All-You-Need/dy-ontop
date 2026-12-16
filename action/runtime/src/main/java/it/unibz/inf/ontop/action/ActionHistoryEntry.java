package it.unibz.inf.ontop.action;

import java.time.Instant;
import java.util.UUID;

public final class ActionHistoryEntry {
    private final UUID executionId;
    private final String actionIri;
    private final String actionVersion;
    private final String targetIri;
    private final String actorId;
    private final String status;
    private final String errorCode;
    private final Instant recordedAt;
    private final ActionResult result;

    ActionHistoryEntry(UUID executionId, String actionIri, String actionVersion, String targetIri, String actorId,
                       String status, String errorCode, Instant recordedAt, ActionResult result) {
        this.executionId = executionId;
        this.actionIri = actionIri;
        this.actionVersion = actionVersion;
        this.targetIri = targetIri;
        this.actorId = actorId;
        this.status = status;
        this.errorCode = errorCode;
        this.recordedAt = recordedAt;
        this.result = result;
    }

    public UUID getExecutionId() { return executionId; }
    public String getActionIri() { return actionIri; }
    public String getActionVersion() { return actionVersion; }
    public String getTargetIri() { return targetIri; }
    public String getActorId() { return actorId; }
    public String getStatus() { return status; }
    public String getErrorCode() { return errorCode; }
    public Instant getRecordedAt() { return recordedAt; }
    public ActionResult getResult() { return result; }
}

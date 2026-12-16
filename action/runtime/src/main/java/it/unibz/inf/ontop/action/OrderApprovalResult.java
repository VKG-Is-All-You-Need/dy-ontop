package it.unibz.inf.ontop.action;

import java.util.UUID;

public final class OrderApprovalResult {
    private final UUID executionId;
    private final long orderId;
    private final long rowVersion;

    OrderApprovalResult(UUID executionId, long orderId, long rowVersion) {
        this.executionId = executionId;
        this.orderId = orderId;
        this.rowVersion = rowVersion;
    }

    public UUID getExecutionId() {
        return executionId;
    }

    public long getOrderId() {
        return orderId;
    }

    public long getRowVersion() {
        return rowVersion;
    }
}

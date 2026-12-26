package it.unibz.inf.ontop.action;

import java.util.Collections;
import java.util.List;

public final class ActionExecutionException extends Exception {
    public enum Code {
        INVALID_INPUT,
        FORBIDDEN,
        ACTION_UNAVAILABLE,
        EXECUTION_UNAVAILABLE,
        TARGET_UNAVAILABLE,
        BINDING_ERROR,
        PRECONDITION_FAILED,
        WRITE_CONFLICT,
        IDEMPOTENCY_CONFLICT,
        SHACL_POSTCONDITION_FAILED,
        EXECUTION_FAILED,
        OUTCOME_UNKNOWN
    }

    private final Code code;
    private final List<String> conflictColumns;
    private final String violationCode;

    ActionExecutionException(Code code, String message) {
        this(code, message, null, List.of(), "");
    }

    ActionExecutionException(Code code, String message, Exception cause) {
        this(code, message, cause, List.of(), "");
    }

    ActionExecutionException(Code code, String message, List<String> conflictColumns) {
        this(code, message, null, conflictColumns, "");
    }

    ActionExecutionException(Code code, String message, String violationCode) {
        this(code, message, null, List.of(), violationCode);
    }

    private ActionExecutionException(Code code, String message, Exception cause,
                                     List<String> conflictColumns, String violationCode) {
        super(message, cause);
        this.code = code;
        this.conflictColumns = conflictColumns == null
                ? List.of()
                : Collections.unmodifiableList(conflictColumns);
        this.violationCode = violationCode == null ? "" : violationCode;
    }

    public Code getCode() {
        return code;
    }

    public List<String> getConflictColumns() {
        return conflictColumns;
    }

    public String getViolationCode() {
        return violationCode;
    }
}

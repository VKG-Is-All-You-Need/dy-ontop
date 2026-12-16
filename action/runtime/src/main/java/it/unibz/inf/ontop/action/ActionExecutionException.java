package it.unibz.inf.ontop.action;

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
        EXECUTION_FAILED,
        OUTCOME_UNKNOWN
    }

    private final Code code;

    ActionExecutionException(Code code, String message) {
        this(code, message, null);
    }

    ActionExecutionException(Code code, String message, Exception cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}

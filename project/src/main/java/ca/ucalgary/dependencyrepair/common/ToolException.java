package ca.ucalgary.dependencyrepair.common;

/** Failure of an external tool or service (Revapi, PMD, Maven, LLM). {@code code} is a stable machine-readable reason. */
public class ToolException extends Exception {
    public final String code;

    public ToolException(String code, String message) {
        super(message);
        this.code = code;
    }

    public ToolException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}

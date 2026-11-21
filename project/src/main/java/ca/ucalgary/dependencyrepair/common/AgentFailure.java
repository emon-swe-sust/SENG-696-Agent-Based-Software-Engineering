package ca.ucalgary.dependencyrepair.common;

/** The agent tried the operation and it failed: sent back as an ACL FAILURE. */
public class AgentFailure extends Exception {
    public final String code;

    public AgentFailure(String code, String message) {
        super(message);
        this.code = code;
    }

    public AgentFailure(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}

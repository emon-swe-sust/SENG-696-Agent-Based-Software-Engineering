package ca.ucalgary.dependencyrepair.common;

import ca.ucalgary.dependencyrepair.util.Json;

import java.util.Map;

/** The agent will not perform the request (stale revision, policy violation...): sent back as an ACL REFUSE. */
public class AgentRefusal extends Exception {
    public final String code;
    public final Map<String, Object> details;

    public AgentRefusal(String code, String message) {
        this(code, message, Json.map());
    }

    public AgentRefusal(String code, String message, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.details = details;
    }
}

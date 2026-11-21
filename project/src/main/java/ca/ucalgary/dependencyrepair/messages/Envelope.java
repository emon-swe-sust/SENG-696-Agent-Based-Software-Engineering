package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Content of every ACL message exchanged between agents: execution id, unique request id, operation name,
 * the workspace revision the request/result refers to (when files are involved) and a JSON payload.
 * The ACL conversation id is carried by the ACL message itself.
 */
public record Envelope(String executionId, String requestId, String operation, String revision,
                       Map<String, Object> payload) implements Jsonable {

    public Envelope {
        if (payload == null) payload = new LinkedHashMap<>();
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("executionId", executionId);
        m.put("requestId", requestId);
        m.put("operation", operation);
        if (revision != null) m.put("revision", revision);
        m.put("payload", payload);
        return m;
    }

    public String toJson() {
        return Json.write(toMap());
    }

    public static Envelope fromJson(String json) {
        Map<String, Object> m = Json.parseObject(json);
        String exec = Json.str(m, "executionId");
        String req = Json.str(m, "requestId");
        String op = Json.str(m, "operation");
        if (req == null || op == null) {
            throw new Json.JsonException("Envelope requires requestId and operation");
        }
        Map<String, Object> p = Json.obj(m, "payload");
        return new Envelope(exec, req, op, Json.str(m, "revision"), p == null ? new LinkedHashMap<>() : p);
    }
}

package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;

/**
 * Final result of the Dependency Repair Agent. {@code status} is one of SUCCESS_NO_REPAIR_NEEDED, SUCCESS_REPAIRED,
 * EXHAUSTED, INFRA_FAILURE, INSUFFICIENT_VALIDATION, CONTEXT_FAILURE, ERROR.
 */
public record RepairOutcome(String status, boolean success, String validationId, String finalRevision,
                            int repairAttempts, String message) implements Jsonable {

    @Override
    public Map<String, Object> toMap() {
        return Json.map("status", status, "success", success, "validationId", validationId,
                "finalRevision", finalRevision, "repairAttempts", repairAttempts, "message", message);
    }

    public static RepairOutcome fromMap(Map<String, Object> m) {
        return new RepairOutcome(Json.str(m, "status"), Json.bool(m, "success", false), Json.str(m, "validationId"),
                Json.str(m, "finalRevision"), Json.integer(m, "repairAttempts", 0), Json.str(m, "message"));
    }
}

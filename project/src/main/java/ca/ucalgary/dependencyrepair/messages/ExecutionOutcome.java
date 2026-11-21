package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;

/** Terminal result of one execution, returned to the developer. */
public record ExecutionOutcome(String executionId, String outcome, String message,
                               String acceptedPath, String acceptedRevision, Prediction prediction)
        implements Jsonable {

    /** Outcome codes. */
    public static final String PREDICTION_COMPLETE = "PREDICTION_COMPLETE";
    public static final String ACCEPTED_NO_REPAIR_NEEDED = "ACCEPTED_NO_REPAIR_NEEDED";
    public static final String ACCEPTED_REPAIRED = "ACCEPTED_REPAIRED";
    public static final String REJECTED_REPAIR_EXHAUSTED = "REJECTED_REPAIR_EXHAUSTED";
    public static final String REJECTED_REPAIR_FAILED = "REJECTED_REPAIR_FAILED";
    public static final String BASELINE_FAILED = "BASELINE_FAILED";
    public static final String INSUFFICIENT_VALIDATION = "INSUFFICIENT_VALIDATION";
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String ANALYSIS_FAILED = "ANALYSIS_FAILED";
    public static final String PREDICTION_FAILED = "PREDICTION_FAILED";
    public static final String INFRASTRUCTURE_FAILED = "INFRASTRUCTURE_FAILED";
    public static final String EXECUTION_FAILED = "EXECUTION_FAILED";

    public boolean accepted() {
        return ACCEPTED_NO_REPAIR_NEEDED.equals(outcome) || ACCEPTED_REPAIRED.equals(outcome);
    }

    @Override
    public Map<String, Object> toMap() {
        return Json.map("executionId", executionId, "outcome", outcome, "message", message,
                "acceptedPath", acceptedPath, "acceptedRevision", acceptedRevision,
                "prediction", prediction == null ? null : prediction.toMap());
    }
}

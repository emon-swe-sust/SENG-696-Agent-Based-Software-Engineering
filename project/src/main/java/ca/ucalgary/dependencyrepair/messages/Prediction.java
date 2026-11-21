package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.List;
import java.util.Map;

/**
 * Compatibility assessment. The confidence is model-reported and uncalibrated; the prediction is an
 * assessment, not proof of build correctness.
 */
public record Prediction(String classification, double confidence, String explanation, List<String> evidence,
                         String modelId) implements Jsonable {

    public static final String BREAKING = "breaking";
    public static final String SAFE = "safe";

    @Override
    public Map<String, Object> toMap() {
        return Json.map("classification", classification, "confidence", confidence, "explanation", explanation,
                "evidence", evidence, "modelId", modelId);
    }

    public static Prediction fromMap(Map<String, Object> m) {
        return new Prediction(Json.str(m, "classification"), Json.dbl(m, "confidence", 0), Json.str(m, "explanation"),
                Json.strList(m, "evidence"), Json.str(m, "modelId"));
    }
}

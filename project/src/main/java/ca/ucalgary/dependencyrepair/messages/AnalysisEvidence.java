package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;

/** Groups the API and usage results (plus update metadata) supplied to prediction and repair. */
public record AnalysisEvidence(DependencyUpdate update, ApiAnalysisResult api, UsageResult usage)
        implements Jsonable {

    @Override
    public Map<String, Object> toMap() {
        return Json.map("update", update.toMap(), "api", api.toMap(), "usage", usage.toMap());
    }

    public static AnalysisEvidence fromMap(Map<String, Object> m) {
        return new AnalysisEvidence(DependencyUpdate.fromMap(Json.obj(m, "update")),
                ApiAnalysisResult.fromMap(Json.obj(m, "api")), UsageResult.fromMap(Json.obj(m, "usage")));
    }
}

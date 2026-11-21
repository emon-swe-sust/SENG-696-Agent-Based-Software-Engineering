package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Structured API analysis result. A COMPLETE result with zero changes means "no API differences found";
 * failures are never expressed as an empty result (they are FAILURE messages).
 */
public record ApiAnalysisResult(String status, DependencyUpdate update, int totalEntries, int droppedNonBreaking,
                                List<ApiChange> changes, String oldJar, String newJar, String toolVersions)
        implements Jsonable {

    public static final String COMPLETE = "COMPLETE";

    public boolean isComplete() {
        return COMPLETE.equals(status);
    }

    @Override
    public Map<String, Object> toMap() {
        List<Object> ch = new ArrayList<>();
        for (ApiChange c : changes) ch.add(c.toMap());
        return Json.map("status", status, "update", update.toMap(), "totalEntries", totalEntries,
                "droppedNonBreaking", droppedNonBreaking, "changes", ch, "oldJar", oldJar, "newJar", newJar,
                "toolVersions", toolVersions);
    }

    public static ApiAnalysisResult fromMap(Map<String, Object> m) {
        List<ApiChange> ch = new ArrayList<>();
        for (Map<String, Object> c : Json.objList(m, "changes")) ch.add(ApiChange.fromMap(c));
        return new ApiAnalysisResult(Json.str(m, "status"), DependencyUpdate.fromMap(Json.obj(m, "update")),
                Json.integer(m, "totalEntries", ch.size()), Json.integer(m, "droppedNonBreaking", 0), ch,
                Json.str(m, "oldJar"), Json.str(m, "newJar"), Json.str(m, "toolVersions"));
    }
}

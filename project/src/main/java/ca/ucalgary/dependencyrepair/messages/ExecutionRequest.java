package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;

/** A developer's request: project path, dependency coordinates, versions and execution mode (UC-O trigger). */
public record ExecutionRequest(String projectPath, String groupId, String artifactId, String currentVersion,
                               String targetVersion, Mode mode, Integer repairLimit) implements Jsonable {

    @Override
    public Map<String, Object> toMap() {
        return Json.map("projectPath", projectPath, "groupId", groupId, "artifactId", artifactId,
                "currentVersion", currentVersion, "targetVersion", targetVersion, "mode", mode.name(),
                "repairLimit", repairLimit);
    }

    public DependencyUpdate toUpdate() {
        return new DependencyUpdate(groupId, artifactId, currentVersion, targetVersion,
                DependencyUpdate.classify(currentVersion, targetVersion), "compile");
    }

    /** Returns a human-readable reason if the request is malformed, otherwise null. */
    public String validate() {
        if (blank(projectPath)) return "projectPath is required";
        if (blank(groupId) || blank(artifactId)) return "dependency groupId and artifactId are required";
        if (blank(currentVersion) || blank(targetVersion)) return "currentVersion and targetVersion are required";
        if (currentVersion.equals(targetVersion)) return "currentVersion and targetVersion are identical";
        if (mode == null) return "mode is required";
        if (repairLimit != null && repairLimit < 1) return "repairLimit must be >= 1";
        return null;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}

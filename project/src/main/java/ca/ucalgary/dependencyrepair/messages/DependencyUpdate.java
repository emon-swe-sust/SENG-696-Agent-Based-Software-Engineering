package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dependency update metadata: coordinates, versions, update type (major/minor/patch) and scope. */
public record DependencyUpdate(String groupId, String artifactId, String currentVersion, String targetVersion,
                               String updateType, String scope) implements Jsonable {

    public String coordinates() {
        return groupId + ":" + artifactId;
    }

    @Override
    public Map<String, Object> toMap() {
        return Json.map("groupId", groupId, "artifactId", artifactId, "currentVersion", currentVersion,
                "targetVersion", targetVersion, "updateType", updateType, "scope", scope);
    }

    public static DependencyUpdate fromMap(Map<String, Object> m) {
        return new DependencyUpdate(Json.str(m, "groupId"), Json.str(m, "artifactId"), Json.str(m, "currentVersion"),
                Json.str(m, "targetVersion"), Json.str(m, "updateType"), Json.str(m, "scope"));
    }

    private static final Pattern NUM = Pattern.compile("^(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?");

    /** Classifies a version bump as major/minor/patch/unknown by comparing leading numeric components. */
    public static String classify(String from, String to) {
        Matcher a = NUM.matcher(from == null ? "" : from.trim());
        Matcher b = NUM.matcher(to == null ? "" : to.trim());
        if (!a.find() || !b.find()) return "unknown";
        for (int i = 1; i <= 3; i++) {
            long x = a.group(i) == null ? 0 : Long.parseLong(a.group(i));
            long y = b.group(i) == null ? 0 : Long.parseLong(b.group(i));
            if (x != y) return i == 1 ? "major" : i == 2 ? "minor" : "patch";
        }
        return "patch";
    }
}

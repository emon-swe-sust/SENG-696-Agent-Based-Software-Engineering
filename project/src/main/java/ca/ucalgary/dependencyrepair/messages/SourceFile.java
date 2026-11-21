package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;

/** A project file (path relative to the project root) with its content, as supplied to prediction and repair. */
public record SourceFile(String path, String content, boolean truncated) implements Jsonable {

    @Override
    public Map<String, Object> toMap() {
        return Json.map("path", path, "content", content, "truncated", truncated);
    }

    public static SourceFile fromMap(Map<String, Object> m) {
        return new SourceFile(Json.str(m, "path"), Json.str(m, "content", ""), Json.bool(m, "truncated", false));
    }
}

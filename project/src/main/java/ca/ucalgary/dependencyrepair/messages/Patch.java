package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A candidate source-code patch. It names the workspace revision it was written against; the Orchestrator
 * rejects it if that revision is no longer current. Each change is either a set of exact-match edits or the
 * complete new file content.
 */
public record Patch(String baseRevision, String rationale, List<FileChange> changes) implements Jsonable {

    public record Edit(String find, String replace) implements Jsonable {
        @Override
        public Map<String, Object> toMap() {
            return Json.map("find", find, "replace", replace);
        }
    }

    /** {@code newContent} is non-null for full replacement; otherwise {@code edits} is used. */
    public record FileChange(String path, String newContent, List<Edit> edits) implements Jsonable {
        @Override
        public Map<String, Object> toMap() {
            List<Object> e = new ArrayList<>();
            for (Edit x : edits) e.add(x.toMap());
            return newContent != null ? Json.map("path", path, "newContent", newContent)
                    : Json.map("path", path, "edits", e);
        }
    }

    @Override
    public Map<String, Object> toMap() {
        List<Object> c = new ArrayList<>();
        for (FileChange f : changes) c.add(f.toMap());
        return Json.map("baseRevision", baseRevision, "rationale", rationale, "changes", c);
    }

    public static Patch fromMap(Map<String, Object> m) {
        List<FileChange> out = new ArrayList<>();
        for (Map<String, Object> c : Json.objList(m, "changes")) {
            String path = Json.str(c, "path");
            if (path == null || path.isBlank()) throw new Json.JsonException("change without path");
            String content = c.containsKey("newContent") ? Json.str(c, "newContent") : null;
            List<Edit> edits = new ArrayList<>();
            for (Map<String, Object> e : Json.objList(c, "edits")) {
                String find = Json.str(e, "find");
                if (find == null || find.isEmpty()) throw new Json.JsonException("edit without 'find' for " + path);
                edits.add(new Edit(find, Json.str(e, "replace", "")));
            }
            if (content == null && edits.isEmpty()) {
                throw new Json.JsonException("change for " + path + " has neither newContent nor edits");
            }
            out.add(new FileChange(path, content, edits));
        }
        if (out.isEmpty()) throw new Json.JsonException("patch contains no changes");
        return new Patch(Json.str(m, "baseRevision"), Json.str(m, "rationale"), out);
    }

    public List<String> paths() {
        List<String> p = new ArrayList<>();
        for (FileChange f : changes) p.add(f.path());
        return p;
    }
}

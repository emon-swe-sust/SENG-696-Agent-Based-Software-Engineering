package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.Map;

/**
 * A single reference to the updated dependency in client source: file, line, kind (import, type, constructor,
 * method, field), referenced symbol and surrounding code. {@code resolved=false} marks references that could not
 * be attributed to the dependency reliably (reported as uncertain rather than assumed).
 */
public record UsageRecord(String file, int line, String kind, String symbol, String snippet, boolean resolved)
        implements Jsonable {

    @Override
    public Map<String, Object> toMap() {
        return Json.map("file", file, "line", line, "kind", kind, "symbol", symbol, "snippet", snippet,
                "resolved", resolved);
    }

    public static UsageRecord fromMap(Map<String, Object> m) {
        return new UsageRecord(Json.str(m, "file"), Json.integer(m, "line", 0), Json.str(m, "kind"),
                Json.str(m, "symbol"), Json.str(m, "snippet"), Json.bool(m, "resolved", true));
    }
}

package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.LinkedHashMap;
import java.util.Map;

/** One normalised Revapi difference between the current and the target library version. */
public record ApiChange(String code, String binarySeverity, String sourceSeverity, String semanticSeverity,
                        String oldElement, String newElement, String elementType, String description)
        implements Jsonable {

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        put(m, "code", code);
        put(m, "binarySeverity", binarySeverity);
        put(m, "sourceSeverity", sourceSeverity);
        put(m, "semanticSeverity", semanticSeverity);
        put(m, "oldElement", oldElement);
        put(m, "newElement", newElement);
        put(m, "elementType", elementType);
        put(m, "description", description);
        return m;
    }

    private static void put(Map<String, Object> m, String k, String v) {
        if (v != null && !v.isEmpty()) m.put(k, v);
    }

    public static ApiChange fromMap(Map<String, Object> m) {
        return new ApiChange(Json.str(m, "code"), Json.str(m, "binarySeverity"), Json.str(m, "sourceSeverity"),
                Json.str(m, "semanticSeverity"), Json.str(m, "oldElement"), Json.str(m, "newElement"),
                Json.str(m, "elementType"), Json.str(m, "description"));
    }

    /** Source-breaking per Revapi: BREAKING or POTENTIALLY_BREAKING source compatibility. */
    public boolean isSourceBreaking() {
        return "BREAKING".equals(sourceSeverity) || "POTENTIALLY_BREAKING".equals(sourceSeverity);
    }

    /** The element a client would reference, preferring the old element (what disappeared / changed). */
    public String subject() {
        return oldElement != null && !oldElement.isEmpty() ? oldElement : newElement;
    }
}

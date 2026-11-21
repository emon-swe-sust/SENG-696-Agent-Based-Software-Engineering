package ca.ucalgary.dependencyrepair.util;

import java.util.Map;

/** Implemented by message DTOs so they can be serialised by {@link Json}. */
public interface Jsonable {
    Map<String, Object> toMap();
}

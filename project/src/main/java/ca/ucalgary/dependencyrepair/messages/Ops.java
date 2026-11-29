package ca.ucalgary.dependencyrepair.messages;

import java.util.Map;

/** Operation names (the request vocabulary of the interaction protocols) and Directory Facilitator service types. */
public final class Ops {
    private Ops() {}

    public static final String ANALYZE_API = "ANALYZE_API";
    public static final String ANALYZE_USAGE = "ANALYZE_USAGE";
    public static final String PREDICT = "PREDICT";
    public static final String REPAIR = "REPAIR";
    public static final String GET_FILES = "GET_FILES";
    public static final String APPLY_PATCH = "APPLY_PATCH";
    public static final String VALIDATE = "VALIDATE";

    private static final Map<String, String> PURPOSES = Map.of(
            ANALYZE_API, "get the Revapi diff between the old and new library jar",
            ANALYZE_USAGE, "get the PMD scan of how the project uses the library",
            PREDICT, "ask the LLM whether this update is breaking or safe",
            REPAIR, "run the LLM patch loop until the build passes",
            GET_FILES, "read source files from the working copy",
            APPLY_PATCH, "apply an edit to the working copy",
            VALIDATE, "run Maven and classify the build result");

    /** One short line on why this operation is called, for the inter-agent communication log. */
    public static String purpose(String operation) {
        return PURPOSES.getOrDefault(operation, "(no description)");
    }

    /** Service types registered with the Directory Facilitator. */
    public static final class Services {
        private Services() {}

        public static final String ORCHESTRATION = "orchestration";
        public static final String API_ANALYSIS = "api-analysis";
        public static final String USAGE_ANALYSIS = "client-usage-analysis";
        public static final String PREDICTION = "breaking-change-prediction";
        public static final String REPAIR = "dependency-repair";
        public static final String VALIDATION = "build-validation";
    }
}

package ca.ucalgary.dependencyrepair.messages;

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

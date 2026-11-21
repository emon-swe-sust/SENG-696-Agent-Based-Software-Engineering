package ca.ucalgary.dependencyrepair.messages;

/** Execution mode requested by the developer. */
public enum Mode {
    /** Analyse and predict only; the dependency is never changed. */
    PREDICTION_ONLY,
    /** Predict, then update the dependency in an isolated copy and repair/validate it. */
    UPDATE_AND_REPAIR;

    public static Mode parse(String s) {
        if (s == null) return UPDATE_AND_REPAIR;
        String n = s.trim().toUpperCase().replace('-', '_');
        return switch (n) {
            case "PREDICT", "PREDICTION", "PREDICTION_ONLY" -> PREDICTION_ONLY;
            case "REPAIR", "UPDATE", "UPDATE_AND_REPAIR" -> UPDATE_AND_REPAIR;
            default -> throw new IllegalArgumentException("Unknown mode '" + s + "' (use prediction-only or update-and-repair)");
        };
    }
}

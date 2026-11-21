package ca.ucalgary.dependencyrepair.common;

/** Configurable adapter to an LLM service. Agents only depend on this interface, never on a vendor. */
public interface LlmClient {

    record Response(String text, String modelId, Integer promptTokens, Integer completionTokens) {}

    /**
     * Sends one system+user prompt pair and returns the raw model text.
     *
     * @throws ToolException when the service is unavailable, not configured or rejects the request
     */
    Response complete(String systemPrompt, String userPrompt) throws ToolException;

    /** Identifier of the configured model, recorded with every prediction. */
    String modelId();
}

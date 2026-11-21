package ca.ucalgary.dependencyrepair.agent.prediction;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AgentRefusal;
import ca.ucalgary.dependencyrepair.common.BaseAgent;
import ca.ucalgary.dependencyrepair.common.LlmClient;
import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.messages.AnalysisEvidence;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.util.Json;

import java.util.Map;

/**
 * Breaking Change Prediction Agent (UC-P): validates the evidence, builds the structured prompt, asks the configured
 * LLM for a verdict (breaking | safe) with confidence and explanation, and validates the response. Malformed responses
 * are retried within a limit; if the service stays unavailable the agent fails rather than inventing a classification.
 * The prediction is an assessment, not proof of build correctness; the confidence is model-reported.
 */
public class BreakingChangePredictionAgent extends BaseAgent {
    private String systemPrompt;

    @Override
    protected String serviceType() {
        return Ops.Services.PREDICTION;
    }

    @Override
    protected void onStart() {
        systemPrompt = PredictionPrompts.resource("/prompts/prediction_system.txt");
    }

    @Override
    protected Out handle(Envelope req) throws AgentFailure, AgentRefusal {
        if (!Ops.PREDICT.equals(req.operation())) {
            throw new AgentRefusal("UNSUPPORTED_OPERATION", "BreakingChangePredictionAgent does not support " + req.operation());
        }
        Map<String, Object> ev = Json.obj(req.payload(), "evidence");
        if (ev == null) throw new AgentFailure("INVALID_REQUEST", "payload.evidence is required");
        AnalysisEvidence evidence;
        try {
            evidence = AnalysisEvidence.fromMap(ev);
        } catch (RuntimeException e) {
            throw new AgentFailure("INVALID_EVIDENCE", "evidence could not be read: " + e.getMessage());
        }
        if (!evidence.api().isComplete()) throw new AgentFailure("INCOMPLETE_EVIDENCE", "API analysis is incomplete");
        if (!evidence.usage().isComplete()) throw new AgentFailure("INCOMPLETE_EVIDENCE", "usage analysis is incomplete");
        if (!evidence.api().update().coordinates().equals(evidence.update().coordinates())
                || !evidence.api().update().targetVersion().equals(evidence.update().targetVersion())
                || !evidence.api().update().currentVersion().equals(evidence.update().currentVersion())) {
            throw new AgentFailure("INCONSISTENT_EVIDENCE", "API analysis refers to a different dependency update");
        }

        String user = PredictionPrompts.predictionUserPrompt(evidence, ctx.config.getInt("prompt.maxChars", 600000));
        ToolException last = null;
        for (int attempt = 0; attempt <= ctx.llmMalformedRetries(); attempt++) {
            try {
                LlmClient.Response r = ctx.llm.complete(systemPrompt, user);
                Prediction p = PredictionPrompts.parsePrediction(r.text(), ctx.llm.modelId());
                return Out.of(p.toMap());
            } catch (ToolException e) {
                last = e;
                if (!e.code.equals("MALFORMED")) break; // service unavailable / not configured: retrying here will not help
            }
        }
        throw new AgentFailure(last == null ? "PREDICTION_FAILED" : last.code,
                "no valid prediction could be obtained: " + (last == null ? "" : last.getMessage()));
    }
}

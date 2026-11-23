package ca.ucalgary.dependencyrepair.common;

import ca.ucalgary.dependencyrepair.agent.apianalysis.ApiDiffTool;
import ca.ucalgary.dependencyrepair.agent.orchestrator.WorkspaceManager;
import ca.ucalgary.dependencyrepair.agent.usageanalysis.UsageTool;
import ca.ucalgary.dependencyrepair.agent.validation.BuildTool;
import ca.ucalgary.dependencyrepair.bootstrap.AppConfig;
import ca.ucalgary.dependencyrepair.messages.ExecutionOutcome;
import ca.ucalgary.dependencyrepair.messages.ExecutionRequest;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Shared services handed to every agent as its single start-up argument (all six agents run in one JADE container).
 * Revapi, PMD, Maven and the LLM stay plain tool adapters behind interfaces; they are not agents.
 */
public final class AppContext {
    public final AppConfig config;
    public final WorkspaceManager workspaces;
    public final ApiDiffTool apiTool;
    public final UsageTool usageTool;
    public final BuildTool buildTool;
    public final LlmClient llm;

    /**
     * Run-time (in-memory only, nothing is saved) ledger of validations produced by the Build Validation Agent. The
     * Orchestrator uses it to verify the Repair Agent's success claim.
     */
    public final ConcurrentMap<String, ValidationResult> validations = new ConcurrentHashMap<>();

    /** Developer requests waiting for the Orchestrator. */
    public final BlockingQueue<Submission> submissions = new LinkedBlockingQueue<>();

    public record Submission(ExecutionRequest request, CompletableFuture<ExecutionOutcome> result) {}

    public AppContext(AppConfig config, WorkspaceManager workspaces,
                      ApiDiffTool apiTool, UsageTool usageTool, BuildTool buildTool, LlmClient llm) {
        this.config = config;
        this.workspaces = workspaces;
        this.apiTool = apiTool;
        this.usageTool = usageTool;
        this.buildTool = buildTool;
        this.llm = llm;
    }

    public boolean requireTests() {
        return config.getBool("validation.requireTests", false);
    }

    public int repairLimit() {
        return config.getInt("repair.maxAttempts", 5);
    }

    public int externalRetries() {
        return config.getInt("retry.external", 2);
    }

    public int llmMalformedRetries() {
        return config.getInt("retry.llmMalformed", 2);
    }

    public int contextRounds() {
        return config.getInt("context.maxRounds", 3);
    }

    public long requestTimeoutSeconds() {
        return config.getInt("agent.requestTimeoutSeconds", 1800);
    }
}

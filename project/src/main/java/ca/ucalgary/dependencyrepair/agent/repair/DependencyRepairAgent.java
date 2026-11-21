package ca.ucalgary.dependencyrepair.agent.repair;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AgentRefusal;
import ca.ucalgary.dependencyrepair.common.BaseAgent;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.RepairOutcome;

import java.util.Set;

/**
 * Dependency Repair Agent (UC-R): receives the evidence for an update whose target version is already applied in the
 * workspace, validates it directly with the Build Validation Agent, and iteratively asks the LLM for patches, requesting
 * extra files / focused usage analysis through the Orchestrator and validating every applied patch, until the build
 * passes or the repair limit is reached. The loop itself lives in {@link RepairEngine}.
 */
public class DependencyRepairAgent extends BaseAgent {
    private String systemPrompt;

    @Override
    protected String serviceType() {
        return Ops.Services.REPAIR;
    }

    @Override
    protected Set<String> requiredServices() {
        return Set.of(Ops.Services.ORCHESTRATION, Ops.Services.VALIDATION);
    }

    @Override
    protected void onStart() {
        systemPrompt = RepairPrompts.resource("/prompts/repair_system.txt");
    }

    @Override
    protected Out handle(Envelope req) throws AgentFailure, AgentRefusal {
        if (!Ops.REPAIR.equals(req.operation())) {
            throw new AgentRefusal("UNSUPPORTED_OPERATION", "DependencyRepairAgent does not support " + req.operation());
        }
        RepairOutcome outcome = new RepairEngine(this, ctx, systemPrompt).run(req);
        return new Out(outcome.finalRevision(), outcome.toMap());
    }
}

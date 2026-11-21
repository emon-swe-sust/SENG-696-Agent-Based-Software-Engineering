package ca.ucalgary.dependencyrepair.agent.orchestrator;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AgentRefusal;
import ca.ucalgary.dependencyrepair.common.AppContext;
import ca.ucalgary.dependencyrepair.common.BaseAgent;
import ca.ucalgary.dependencyrepair.common.Reply;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.Patch;
import ca.ucalgary.dependencyrepair.util.Json;

import jade.core.behaviours.CyclicBehaviour;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Orchestrator Agent (UC-O). Runs the execution workflow ({@link ExecutionCoordinator}) and, while it does, serves the
 * Dependency Repair Agent: controlled file reads, relayed focused usage analysis and patch application (it is the only
 * agent that modifies the workspace). It also accepts or rejects the final result.
 */
public class OrchestratorAgent extends BaseAgent {
    private final Semaphore oneExecutionAtATime = new Semaphore(1);
    private final Map<String, DependencyUpdate> activeUpdates = new ConcurrentHashMap<>();
    private ExecutionCoordinator coordinator;

    @Override
    protected String serviceType() {
        return Ops.Services.ORCHESTRATION;
    }

    @Override
    protected Set<String> requiredServices() {
        return Set.of(Ops.Services.API_ANALYSIS, Ops.Services.USAGE_ANALYSIS, Ops.Services.PREDICTION,
                Ops.Services.REPAIR, Ops.Services.VALIDATION);
    }

    void registerActive(String executionId, DependencyUpdate update) {
        activeUpdates.put(executionId, update);
    }

    void unregisterActive(String executionId) {
        activeUpdates.remove(executionId);
    }

    @Override
    protected void onStart() {
        coordinator = new ExecutionCoordinator(this, ctx);
        addBehaviour(new CyclicBehaviour(this) {
            @Override
            public void action() {
                AppContext.Submission s = ctx.submissions.poll();
                if (s == null) {
                    block(200);
                    return;
                }
                pool().submit(() -> run(s));
            }
        });
    }

    private void run(AppContext.Submission s) {
        try {
            oneExecutionAtATime.acquire(); // the prototype analyses one dependency update at a time
            try {
                awaitRequiredServices();
                s.result().complete(coordinator.run(s.request()));
            } finally {
                oneExecutionAtATime.release();
            }
        } catch (Throwable t) {
            s.result().completeExceptionally(t);
        }
    }

    // ------------------------------------------------------------------ services for the Repair Agent

    @Override
    protected Out handle(Envelope req) throws AgentFailure, AgentRefusal {
        String exec = req.executionId();
        if (exec == null) throw new AgentFailure("INVALID_REQUEST", "executionId is required");
        try {
            switch (req.operation()) {
                case Ops.GET_FILES: {
                    List<String> paths = Json.strList(req.payload(), "paths");
                    int max = Json.integer(req.payload(), "maxChars", 60000);
                    List<Object> files = new ArrayList<>();
                    for (WorkspaceManager.FileContent f : ctx.workspaces.readFiles(exec, paths, max)) {
                        files.add(Json.map("path", f.path(), "exists", f.exists(), "content", f.content(),
                                "truncated", f.truncated()));
                    }
                    return new Out(ctx.workspaces.currentRevision(exec), Json.map("files", files));
                }
                case Ops.ANALYZE_USAGE: {
                    // relay a focused usage-analysis request to the Client Usage Analysis Agent
                    Reply r = call(Ops.Services.USAGE_ANALYSIS, Ops.ANALYZE_USAGE, exec, req.revision(), req.payload());
                    if (r.isInform()) return new Out(r.envelope().revision(), r.payload());
                    throw new AgentFailure(r.code(), r.message());
                }
                case Ops.APPLY_PATCH: {
                    Patch patch;
                    try {
                        patch = Patch.fromMap(req.payload());
                    } catch (RuntimeException e) {
                        throw new AgentRefusal("MALFORMED_PATCH", "patch could not be read: " + e.getMessage());
                    }
                    DependencyUpdate update = activeUpdates.get(exec);
                    if (update == null) throw new AgentFailure("UNKNOWN_EXECUTION", "no active execution " + exec);
                    WorkspaceManager.PatchResult pr = ctx.workspaces.applyPatch(exec, req.requestId(), patch, update);
                    if (!pr.applied()) {
                        throw new AgentRefusal(pr.code(), pr.message(), Json.map("currentRevision", pr.currentRevision()));
                    }
                    return new Out(pr.revision(), pr.toMap());
                }
                default:
                    throw new AgentRefusal("UNSUPPORTED_OPERATION", "OrchestratorAgent does not support " + req.operation());
            }
        } catch (WorkspaceManager.WorkspaceException e) {
            throw new AgentRefusal(e.code, e.getMessage());
        }
    }
}

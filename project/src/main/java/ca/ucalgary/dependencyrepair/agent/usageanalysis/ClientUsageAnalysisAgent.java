package ca.ucalgary.dependencyrepair.agent.usageanalysis;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AgentRefusal;
import ca.ucalgary.dependencyrepair.common.BaseAgent;
import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.agent.orchestrator.WorkspaceManager;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Client Usage Analysis Agent (UC-U): runs PMD over a specific workspace revision, extracts where and how the client
 * uses the dependency and returns structured evidence tied to that revision. Focused requests restrict the analysis to
 * selected files or symbols. Unresolvable references are reported as uncertain; parsing failures or tooling problems
 * produce an INCOMPLETE result that the requesting workflow must not build on.
 */
public class ClientUsageAnalysisAgent extends BaseAgent {

    @Override
    protected String serviceType() {
        return Ops.Services.USAGE_ANALYSIS;
    }

    @Override
    protected Out handle(Envelope req) throws AgentFailure, AgentRefusal {
        if (!Ops.ANALYZE_USAGE.equals(req.operation())) {
            throw new AgentRefusal("UNSUPPORTED_OPERATION", "ClientUsageAnalysisAgent does not support " + req.operation());
        }
        String exec = req.executionId();
        String revision = req.revision();
        Map<String, Object> u = Json.obj(req.payload(), "update");
        if (exec == null || revision == null || u == null) {
            throw new AgentFailure("INVALID_REQUEST", "executionId, revision and payload.update are required");
        }
        DependencyUpdate update = DependencyUpdate.fromMap(u);
        List<String> files = Json.strList(req.payload(), "files");
        List<String> symbols = Json.strList(req.payload(), "symbols");

        try {
            ctx.workspaces.reserveRevision(exec, revision);
        } catch (WorkspaceManager.WorkspaceException e) {
            throw new AgentRefusal(e.code, e.getMessage(), Json.map("currentRevision", safeRevision(exec)));
        }
        try {
            UsageResult r = ctx.usageTool.analyze(new UsageTool.Request(ctx.workspaces.directory(exec), revision, update, files, symbols));
            return new Out(revision, r.toMap());
        } catch (ToolException e) {
            List<String> uncertain = new ArrayList<>();
            uncertain.add("analysis could not be completed: " + e.getMessage());
            UsageResult incomplete = new UsageResult(UsageResult.INCOMPLETE, revision, List.of(), List.of(), List.of(),
                    List.of(), uncertain, e.code + ": " + e.getMessage(), files, "unavailable");
            return new Out(revision, incomplete.toMap());
        } finally {
            ctx.workspaces.releaseRevision(exec);
        }
    }

    private String safeRevision(String exec) {
        try {
            return ctx.workspaces.currentRevision(exec);
        } catch (RuntimeException e) {
            return null;
        }
    }
}

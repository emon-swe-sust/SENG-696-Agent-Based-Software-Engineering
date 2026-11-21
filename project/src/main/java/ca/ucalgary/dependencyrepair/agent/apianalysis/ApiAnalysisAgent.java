package ca.ucalgary.dependencyrepair.agent.apianalysis;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AgentRefusal;
import ca.ucalgary.dependencyrepair.common.BaseAgent;
import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.util.Json;

import java.util.Map;

/**
 * API Analysis Agent (UC-A): resolves the JARs of the current and target versions and uses Revapi to extract the API
 * differences. It must distinguish "no API differences found" (COMPLETE with an empty list) from "analysis could not
 * be completed" (FAILURE with a reason).
 */
public class ApiAnalysisAgent extends BaseAgent {

    @Override
    protected String serviceType() {
        return Ops.Services.API_ANALYSIS;
    }

    @Override
    protected Out handle(Envelope req) throws AgentFailure, AgentRefusal {
        if (!Ops.ANALYZE_API.equals(req.operation())) {
            throw new AgentRefusal("UNSUPPORTED_OPERATION", "ApiAnalysisAgent does not support " + req.operation());
        }
        Map<String, Object> u = Json.obj(req.payload(), "update");
        if (u == null) throw new AgentFailure("INVALID_REQUEST", "payload.update is required");
        DependencyUpdate update = DependencyUpdate.fromMap(u);
        if (blank(update.groupId()) || blank(update.artifactId()) || blank(update.currentVersion())
                || blank(update.targetVersion())) {
            throw new AgentFailure("INVALID_REQUEST", "dependency coordinates and both versions are required");
        }
        try {
            ApiAnalysisResult r = ctx.apiTool.analyze(update);
            return Out.of(r.toMap());
        } catch (ToolException e) {
            throw new AgentFailure(e.code, e.getMessage(), e);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}

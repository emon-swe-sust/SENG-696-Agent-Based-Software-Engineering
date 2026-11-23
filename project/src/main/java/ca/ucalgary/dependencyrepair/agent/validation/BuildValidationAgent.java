package ca.ucalgary.dependencyrepair.agent.validation;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AgentRefusal;
import ca.ucalgary.dependencyrepair.common.BaseAgent;
import ca.ucalgary.dependencyrepair.agent.orchestrator.WorkspaceManager;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import java.nio.file.Path;

/**
 * Build Validation Agent (UC-V): compiles and tests exactly one workspace revision with Maven and returns structured
 * evidence. The revision is reserved against modification while the build runs and the result identifies the revision it
 * validated. A zero exit code alone is never sufficient: tests must have executed and must not have been bypassed.
 */
public class BuildValidationAgent extends BaseAgent {

    @Override
    protected String serviceType() {
        return Ops.Services.VALIDATION;
    }

    @Override
    protected Out handle(Envelope req) throws AgentFailure, AgentRefusal {
        if (!Ops.VALIDATE.equals(req.operation())) {
            throw new AgentRefusal("UNSUPPORTED_OPERATION", "BuildValidationAgent does not support " + req.operation());
        }
        String exec = req.executionId();
        String revision = req.revision();
        if (exec == null || revision == null) throw new AgentFailure("INVALID_REQUEST", "executionId and revision are required");
        String kind = Json.str(req.payload(), "kind", "CANDIDATE");
        String attemptId = Json.str(req.payload(), "attemptId");

        try {
            ctx.workspaces.reserveRevision(exec, revision);
        } catch (WorkspaceManager.WorkspaceException e) {
            String current;
            try {
                current = ctx.workspaces.currentRevision(exec);
            } catch (RuntimeException ex) {
                current = null;
            }
            throw new AgentRefusal(e.code, e.getMessage(), Json.map("currentRevision", current));
        }
        try {
            Path dir = ctx.workspaces.directory(exec);
            BuildTool.Report r = ctx.buildTool.build(dir);
            String validationId = Fs.newId("val");
            String status = MavenBuildAdapter.classify(r, ctx.requireTests());

            Path log = ctx.workspaces.executionDir(exec).resolve("logs").resolve(validationId + ".log");
            Fs.writeString(log, "$ " + r.command() + "\n# revision " + revision + " kind " + kind + "\n\n" + r.output());

            boolean hasStructured = !r.compileErrors().isEmpty() || !r.testFailures().isEmpty();
            String excerpt = status.equals(ValidationResult.PASSED) ? null
                    : Fs.tail(r.output(), hasStructured ? 25 : 100);
            String note = switch (status) {
                case ValidationResult.INSUFFICIENT -> "no tests were executed or tests were bypassed: not sufficient for automatic acceptance";
                case ValidationResult.INFRA_FAILURE -> r.timedOut() ? "build timed out" : !r.started() ? "build tool could not be started" : "dependency resolution or environment problem";
                default -> null;
            };
            boolean passed = status.equals(ValidationResult.PASSED);
            ValidationResult v = new ValidationResult(validationId, exec, attemptId, revision, kind, status,
                    r.started() && !r.timedOut() ? r.exitCode() : null, r.executed(), r.failed(), r.errored(), r.skipped(),
                    passed, r.compileErrors(), r.testFailures(), excerpt, log.toString(), note);
            ctx.validations.put(v.validationId(), v);
            return new Out(revision, v.toMap());
        } finally {
            ctx.workspaces.releaseRevision(exec);
        }
    }
}

package ca.ucalgary.dependencyrepair.agent.orchestrator;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AppContext;
import ca.ucalgary.dependencyrepair.common.Reply;
import ca.ucalgary.dependencyrepair.messages.AnalysisEvidence;
import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.ExecutionOutcome;
import ca.ucalgary.dependencyrepair.messages.ExecutionRequest;
import ca.ucalgary.dependencyrepair.messages.Mode;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.messages.RepairOutcome;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * The Orchestrator's workflow (UC-O), one state per step of the detailed design:
 * Received -> Analyzing -> Predicting -> PredictionComplete | BaselineValidating -> UpdateValidating/Repairing -> Accepted | Rejected.
 * <ul>
 *   <li>Initial API and usage analyses must both complete before prediction; failure ends the execution with an explicit
 *       analysis-failure outcome (never classified breaking/non-breaking).</li>
 *   <li>The original project is never modified: everything happens in an isolated working copy.</li>
 *   <li>The final validation claim of the Repair Agent is verified against the validation result held by the Build Validation Agent and the current
 *       workspace revision before the updated copy is accepted.</li>
 * </ul>
 */
final class ExecutionCoordinator {
    private final OrchestratorAgent agent;
    private final AppContext ctx;

    ExecutionCoordinator(OrchestratorAgent agent, AppContext ctx) {
        this.agent = agent;
        this.ctx = ctx;
    }

    private static final class Failed extends Exception {
        final String outcome;

        Failed(String outcome, String message) {
            super(message);
            this.outcome = outcome;
        }
    }

    /** Mutable record of what happened, of the run. */
    private static final class Run {
        String executionId;
        ExecutionRequest request;
        ApiAnalysisResult api;
        UsageResult usage;
        Prediction prediction;
        ValidationResult baseline;
        RepairOutcome repair;
        ValidationResult finalBuild;
        boolean mispredictedSafe;
        String acceptedRevision;
        String acceptedPath;
    }

    ExecutionOutcome run(ExecutionRequest request) {
        java.time.Instant started = java.time.Instant.now();
        String invalid = request.validate();
        DependencyUpdate update = invalid == null ? request.toUpdate() : null;
        Path project = invalid == null ? Path.of(request.projectPath()).toAbsolutePath().normalize() : null;
        if (invalid == null) invalid = WorkspaceManager.validateProject(project, update);
        if (invalid != null) {
            String msg = "request rejected: " + invalid;
            report(new RunReport.Data(null, request, started, java.time.Instant.now(), null, null, null, null, null, null, false,
                    ExecutionOutcome.INVALID_REQUEST, msg, null, null));
            return new ExecutionOutcome(null, ExecutionOutcome.INVALID_REQUEST, msg, null, null, null);
        }

        Run run = new Run();
        run.request = request;
        run.executionId = Fs.newId("exe");
        String exec = run.executionId;
        int limit = request.repairLimit() != null ? request.repairLimit() : ctx.repairLimit();
        agent.registerActive(exec, update);

        String outcome;
        String message;
        try {
            outcome = execute(run, update, project, limit);
            message = outcomeMessage(run, outcome);
            if (run.mispredictedSafe) {
                message += " (The prediction was 'safe', but the updated project failed its build, so repair was started.)";
            }
        } catch (Failed f) {
            outcome = f.outcome;
            message = f.getMessage();
        } catch (AgentFailure f) {
            outcome = ExecutionOutcome.EXECUTION_FAILED;
            message = f.code + ": " + f.getMessage();
        } catch (RuntimeException e) {
            outcome = ExecutionOutcome.EXECUTION_FAILED;
            message = "unexpected failure: " + e;
        } finally {
            agent.unregisterActive(exec);
        }

        // a rejected / failed candidate is never promoted; the original project must be untouched in every case
        boolean accepted = ExecutionOutcome.ACCEPTED_REPAIRED.equals(outcome) || ExecutionOutcome.ACCEPTED_NO_REPAIR_NEEDED.equals(outcome);
        try {
            if (!accepted && !ExecutionOutcome.PREDICTION_COMPLETE.equals(outcome)) ctx.workspaces.retainOrReject(exec, false);
            if (!ctx.workspaces.originalUnchanged(exec)) {
                message += " WARNING: the original project was modified outside the system during the execution.";
            }
        } catch (RuntimeException ignored) {
            // workspace may not exist (failure before creation)
        }

        report(new RunReport.Data(exec, request, started, java.time.Instant.now(), run.api, run.usage, run.prediction,
                run.baseline, run.finalBuild, run.repair, run.mispredictedSafe, outcome, message, run.acceptedPath, run.acceptedRevision));
        return new ExecutionOutcome(exec, outcome, message, run.acceptedPath, run.acceptedRevision, run.prediction);
    }

    /** Saves the per-run report; a report problem never changes the outcome of the run. */
    private void report(RunReport.Data data) {
        try {
            Path file = RunReport.write(ctx.config.getPath("report.dir", "report"), data);
            System.err.println("[report] " + RunReport.relative(file.toString()));
        } catch (RuntimeException e) {
            System.err.println("[report] could not write the report: " + e.getMessage());
        }
    }

    private String execute(Run run, DependencyUpdate update, Path project, int limit) throws Failed, AgentFailure {
        String exec = run.executionId;
        String rev0 = ctx.workspaces.createWorkingCopy(exec, project);

        // ---- Analyzing: API analysis and usage analysis, both must complete
        Future<Reply> apiF = agent.pool().submit(() -> agent.call(Ops.Services.API_ANALYSIS, Ops.ANALYZE_API, exec, rev0,
                Json.map("update", update.toMap())));
        Future<Reply> usageF = agent.pool().submit(() -> agent.call(Ops.Services.USAGE_ANALYSIS, Ops.ANALYZE_USAGE, exec, rev0,
                Json.map("update", update.toMap(), "files", java.util.List.of(), "symbols", java.util.List.of())));
        Reply apiReply = await(apiF);
        Reply usageReply = await(usageF);

        if (!apiReply.isInform()) {
            throw new Failed(ExecutionOutcome.ANALYSIS_FAILED, "API analysis failed (" + apiReply.describe() + "); not classified as breaking or non-breaking");
        }
        run.api = ApiAnalysisResult.fromMap(apiReply.payload());
        if (!usageReply.isInform()) {
            throw new Failed(ExecutionOutcome.ANALYSIS_FAILED, "usage analysis failed (" + usageReply.describe() + "); not classified as breaking or non-breaking");
        }
        run.usage = UsageResult.fromMap(usageReply.payload());
        if (!run.api.isComplete() || !run.usage.isComplete()) {
            throw new Failed(ExecutionOutcome.ANALYSIS_FAILED, "analysis incomplete: "
                    + (run.usage.isComplete() ? "API analysis" : "usage analysis: " + run.usage.failureReason()));
        }

        // ---- Predicting
        AnalysisEvidence evidence = new AnalysisEvidence(update, run.api, run.usage);
        Reply pr = agent.call(Ops.Services.PREDICTION, Ops.PREDICT, exec, rev0, Json.map("evidence", evidence.toMap()));
        if (!pr.isInform()) {
            throw new Failed(ExecutionOutcome.PREDICTION_FAILED, "prediction failed (" + pr.describe() + ")");
        }
        run.prediction = Prediction.fromMap(pr.payload());

        if (request(run).mode() == Mode.PREDICTION_ONLY) return ExecutionOutcome.PREDICTION_COMPLETE;

        // ---- Baseline validation of the ORIGINAL dependency version
        run.baseline = validate(exec, rev0, "BASELINE");
        switch (run.baseline.status()) {
            case ValidationResult.PASSED -> { /* continue */ }
            case ValidationResult.INFRA_FAILURE -> throw new Failed(ExecutionOutcome.INFRASTRUCTURE_FAILED,
                    "baseline validation could not run: " + run.baseline.note());
            case ValidationResult.INSUFFICIENT -> throw new Failed(ExecutionOutcome.INSUFFICIENT_VALIDATION,
                    "the project has no executed tests (or tests are bypassed): updates cannot be accepted automatically");
            default -> throw new Failed(ExecutionOutcome.BASELINE_FAILED,
                    "the project does not build/pass with the original dependency (" + run.baseline.summary()
                            + "): reported separately from update-induced failures");
        }

        // ---- Apply the target version in the working copy and start the repair workflow
        String rev1;
        try {
            rev1 = ctx.workspaces.applyDependencyUpdate(exec, update);
        } catch (WorkspaceManager.WorkspaceException e) {
            throw new Failed(ExecutionOutcome.INVALID_REQUEST, "target version could not be applied: " + e.getMessage());
        }
        // ---- Predicted safe: build the updated copy once; repair is only started when the prediction was wrong
        if (Prediction.SAFE.equals(run.prediction.classification())) {
            ValidationResult updated = validate(exec, rev1, "UPDATED");
            run.finalBuild = updated;
            switch (updated.status()) {
                case ValidationResult.PASSED -> {
                    Path accepted = ctx.workspaces.retainOrReject(exec, true);
                    run.acceptedPath = accepted.toString();
                    run.acceptedRevision = rev1;
                    return ExecutionOutcome.ACCEPTED_NO_REPAIR_NEEDED;
                }
                case ValidationResult.INFRA_FAILURE -> throw new Failed(ExecutionOutcome.INFRASTRUCTURE_FAILED,
                        "the build of the updated project could not run: " + updated.note());
                case ValidationResult.INSUFFICIENT -> throw new Failed(ExecutionOutcome.INSUFFICIENT_VALIDATION,
                        "the updated project executed no tests (or tests are bypassed): it cannot be accepted automatically");
                default -> run.mispredictedSafe = true;   // predicted safe, but the build fails: go on to repair
            }
        }

        // ---- Predicted breaking (or the safe prediction was wrong): repair loop
        long repairTimeout = ctx.config.getInt("agent.repairTimeoutSeconds", 14400);
        Reply rr = agent.call(Ops.Services.REPAIR, Ops.REPAIR, exec, rev1, Json.map("evidence", evidence.toMap(),
                "prediction", run.prediction.toMap(), "baseline", run.baseline.toMap(),
                "repairLimit", limitOf(run)), repairTimeout, 0);
        if (!rr.isInform()) {
            throw new Failed(ExecutionOutcome.REJECTED_REPAIR_FAILED, "repair workflow failed (" + rr.describe() + ")");
        }
        run.repair = RepairOutcome.fromMap(rr.payload());

        // ---- Verify the claim, then accept or reject
        if (run.repair.success() && verified(exec, run.repair)) {
            if (run.repair.repairAttempts() > 0) {
                // independent final build of the repaired copy, run again from scratch
                ValidationResult fin = validate(exec, ctx.workspaces.currentRevision(exec), "FINAL");
                run.finalBuild = fin;
                if (!ValidationResult.PASSED.equals(fin.status())
                        || (ctx.requireTests() && (fin.executed() == null || fin.executed() <= 0))) {
                    throw new Failed(ExecutionOutcome.REJECTED_REPAIR_FAILED,
                            "the final build of the repaired project did not pass (" + fin.summary() + ")");
                }
            } else {
                run.finalBuild = ctx.validations.get(run.repair.validationId());
            }
            Path accepted = ctx.workspaces.retainOrReject(exec, true);
            run.acceptedPath = accepted.toString();
            run.acceptedRevision = run.repair.finalRevision();
            return run.repair.repairAttempts() == 0 ? ExecutionOutcome.ACCEPTED_NO_REPAIR_NEEDED : ExecutionOutcome.ACCEPTED_REPAIRED;
        }
        if (run.repair.success()) {
            throw new Failed(ExecutionOutcome.REJECTED_REPAIR_FAILED,
                    "the reported successful validation could not be verified against the current workspace revision");
        }
        return switch (run.repair.status()) {
            case "EXHAUSTED" -> ExecutionOutcome.REJECTED_REPAIR_EXHAUSTED;
            case "INSUFFICIENT_VALIDATION" -> ExecutionOutcome.INSUFFICIENT_VALIDATION;
            case "INFRA_FAILURE" -> ExecutionOutcome.INFRASTRUCTURE_FAILED;
            default -> ExecutionOutcome.REJECTED_REPAIR_FAILED;
        };
    }

    private ExecutionRequest request(Run run) {
        return run.request;
    }

    private Integer limitOf(Run run) {
        return run.request.repairLimit() != null ? run.request.repairLimit() : ctx.repairLimit();
    }

    private boolean verified(String exec, RepairOutcome r) {
        ValidationResult row = r.validationId() == null ? null : ctx.validations.get(r.validationId());
        if (row == null) return false;
        String current = ctx.workspaces.currentRevision(exec);
        return ValidationResult.PASSED.equals(row.status())
                && exec.equals(row.executionId())
                && current.equals(row.revision())
                && current.equals(r.finalRevision())
                && (!ctx.requireTests() || (row.executed() != null && row.executed() > 0));
    }

    /** Builds and tests the current workspace through the Build Validation Agent (retrying infrastructure failures). */
    private ValidationResult validate(String exec, String rev, String kind) throws AgentFailure, Failed {
        ValidationResult last = null;
        for (int i = 0; i <= ctx.externalRetries(); i++) {
            Reply r = agent.call(Ops.Services.VALIDATION, Ops.VALIDATE, exec, rev, Json.map("kind", kind),
                    ctx.requestTimeoutSeconds(), 0);
            if (!r.isInform()) throw new Failed(ExecutionOutcome.INFRASTRUCTURE_FAILED, "validation unavailable: " + r.describe());
            last = ValidationResult.fromMap(r.payload());
            if (!ValidationResult.INFRA_FAILURE.equals(last.status())) return last;
        }
        return last;
    }

    private Reply await(Future<Reply> f) throws AgentFailure {
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentFailure("INTERRUPTED", "interrupted while waiting for an analysis");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof AgentFailure af) throw af;
            throw new AgentFailure("INTERNAL_ERROR", String.valueOf(e.getCause()));
        }
    }

    private String outcomeMessage(Run run, String outcome) {
        return switch (outcome) {
            case ExecutionOutcome.PREDICTION_COMPLETE -> "prediction: " + run.prediction.classification()
                    + " (confidence " + run.prediction.confidence() + "); the dependency was not changed";
            case ExecutionOutcome.ACCEPTED_NO_REPAIR_NEEDED -> "the update builds and passes the tests as is; validated copy retained";
            case ExecutionOutcome.ACCEPTED_REPAIRED -> "the update was repaired in " + run.repair.repairAttempts()
                    + " attempt(s) and validated; repaired copy retained";
            case ExecutionOutcome.REJECTED_REPAIR_EXHAUSTED, ExecutionOutcome.REJECTED_REPAIR_FAILED,
                 ExecutionOutcome.INSUFFICIENT_VALIDATION, ExecutionOutcome.INFRASTRUCTURE_FAILED ->
                    run.repair == null ? outcome : run.repair.message();
            default -> outcome;
        };
    }
}

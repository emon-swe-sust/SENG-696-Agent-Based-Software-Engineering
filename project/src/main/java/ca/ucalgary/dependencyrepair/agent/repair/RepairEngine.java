package ca.ucalgary.dependencyrepair.agent.repair;

import ca.ucalgary.dependencyrepair.common.AgentFailure;
import ca.ucalgary.dependencyrepair.common.AppContext;
import ca.ucalgary.dependencyrepair.common.Reply;
import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.messages.AnalysisEvidence;
import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.messages.Patch;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.messages.RepairOutcome;
import ca.ucalgary.dependencyrepair.messages.SourceFile;
import ca.ucalgary.dependencyrepair.messages.UsageRecord;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The bounded repair loop of the Dependency Repair Agent (UC-R):
 * <pre>
 * validate updated build -> passes? done (no repair needed)
 * repeat until the limit:
 *   gather current files (+ extra context on request) -> LLM patch -> submit to Orchestrator with expected revision
 *   -> validate the acknowledged revision -> passes? done
 * </pre>
 * Rejected/malformed patches consume an attempt; infrastructure failures are retried separately and never consume a
 * source-repair attempt; asking for more context does not consume an attempt (bounded by context.maxRounds).
 */
final class RepairEngine {
    private final DependencyRepairAgent agent;
    private final AppContext ctx;
    private final String systemPrompt;

    RepairEngine(DependencyRepairAgent agent, AppContext ctx, String systemPrompt) {
        this.agent = agent;
        this.ctx = ctx;
        this.systemPrompt = systemPrompt;
    }

    RepairOutcome run(Envelope req) throws AgentFailure {
        String exec = req.executionId();
        String rev = req.revision();
        Map<String, Object> p = req.payload();
        if (exec == null || rev == null) throw new AgentFailure("INVALID_REQUEST", "executionId and revision are required");
        Map<String, Object> evMap = Json.obj(p, "evidence");
        if (evMap == null) throw new AgentFailure("INVALID_REQUEST", "payload.evidence is required");
        AnalysisEvidence evidence = AnalysisEvidence.fromMap(evMap);
        DependencyUpdate update = evidence.update();
        ApiAnalysisResult api = evidence.api();
        UsageResult usage = evidence.usage();
        Map<String, Object> pm = Json.obj(p, "prediction");
        Prediction prediction = pm == null ? null : Prediction.fromMap(pm);
        int limit = Json.integer(p, "repairLimit", ctx.repairLimit());

        List<String> history = new ArrayList<>();
        List<String> extra = new ArrayList<>();
        int incompleteAnalyses = 0;

        // 1. validate the updated project BEFORE generating any patch
        ValidationResult v = validate(exec, rev, "UPDATED", null);
        RepairOutcome early = terminal(v, 0, rev);
        if (early != null) return early;
        if (v.passed()) {
            return new RepairOutcome("SUCCESS_NO_REPAIR_NEEDED", true, v.validationId(), rev, 0,
                    "the updated dependency builds and passes the tests without source repair");
        }

        int attempts = 0;
        while (attempts < limit) {
            attempts++;
            String attemptId = Fs.newId("att");
            RepairPrompts.RepairDirective directive = null;
            String failureNote = null;
            Set<String> requested = new LinkedHashSet<>();

            for (int round = 0; round <= ctx.contextRounds(); round++) {
                Map<String, String> files = fetchFiles(exec, rev, selectFiles(v, usage, requested));
                RepairPrompts.RepairContext rc = new RepairPrompts.RepairContext(update, api.changes(), usage, rev, files, v,
                        history, extra, prediction);
                String prompt = RepairPrompts.repairUserPrompt(rc, ctx.config.getInt("prompt.maxChars", 600000));
                try {
                    directive = askLlm(prompt);
                } catch (ToolException e) {
                    if (!e.code.equals("MALFORMED")) {
                        return new RepairOutcome("INFRA_FAILURE", false, null, rev, attempts - 1,
                                "the LLM service is unavailable: " + e.getMessage());
                    }
                    failureNote = "the model did not return a usable response: " + e.getMessage();
                    directive = null;
                    break;
                }
                if (directive.isPatch()) break;

                // request_context: serve it and ask again (does not consume the attempt)
                if (round == ctx.contextRounds()) {
                    failureNote = "no patch produced after " + ctx.contextRounds() + " context request round(s)";
                    directive = null;
                    break;
                }
                requested.addAll(directive.requestFiles());
                if (!directive.usageFiles().isEmpty() || !directive.usageSymbols().isEmpty()) {
                    UsageResult focused = focusedUsage(exec, rev, update, directive.usageFiles(), directive.usageSymbols());
                    if (focused == null || !focused.isComplete()) {
                        incompleteAnalyses++;
                        String why = focused == null ? "no result" : String.valueOf(focused.failureReason());
                        extra.add("Focused usage analysis was incomplete (" + why + "); do not rely on it.");
                        if (incompleteAnalyses >= 2) {
                            return new RepairOutcome("CONTEXT_FAILURE", false, null, rev, attempts - 1,
                                    "focused usage analysis stayed incomplete, so no patch can be justified: " + why);
                        }
                    } else {
                        extra.add(describeUsage(focused));
                        for (SourceFile f : focused.files()) requested.add(f.path());
                    }
                }
            }

            if (directive == null || !directive.isPatch()) {
                history.add("attempt " + attempts + ": no patch (" + failureNote + ")");
                continue;
            }

            // 2. submit the patch to the Orchestrator against the revision it was written for
            Patch patch = new Patch(rev, directive.analysis(), directive.changes());
            Reply ack = agent.call(Ops.Services.ORCHESTRATION, Ops.APPLY_PATCH, exec, rev, patch.toMap());
            if (!ack.isInform()) {
                String code = ack.code();
                history.add("attempt " + attempts + ": patch rejected (" + code + "): " + ack.message());
                if ("STALE_REVISION".equals(code)) {
                    String current = Json.str(ack.payload(), "currentRevision", null);
                    if (current != null && !current.equals(rev)) {
                        rev = current;
                        v = validate(exec, rev, "CANDIDATE", attemptId);
                        RepairOutcome t = terminal(v, attempts, rev);
                        if (t != null) return t;
                        if (v.passed()) {
                            return new RepairOutcome("SUCCESS_REPAIRED", true, v.validationId(), rev, attempts,
                                    "the workspace already built successfully at its current revision");
                        }
                    }
                }
                continue;
            }
            String newRev = ack.envelope().revision();
            String patchPath = Json.str(ack.payload(), "patchPath", null);
            List<String> changed = Json.strList(ack.payload(), "changedPaths");
            rev = newRev;
            usage = refreshUsage(exec, rev, update, usage, changed, extra);

            // 3. validate the acknowledged revision
            v = validate(exec, rev, "CANDIDATE", attemptId);
            RepairOutcome t = terminal(v, attempts, rev);
            if (t != null) {
                return t;
            }
            if (v.passed()) {
                return new RepairOutcome("SUCCESS_REPAIRED", true, v.validationId(), rev, attempts,
                        "build and tests pass after " + attempts + " repair attempt(s)");
            }
            history.add("attempt " + attempts + ": patch applied (" + String.join(", ", changed) + ") but validation "
                    + v.summary() + (v.compileErrors().isEmpty() ? "" : "; first error: "
                    + v.compileErrors().get(0).file() + ":" + v.compileErrors().get(0).line() + " " + v.compileErrors().get(0).message()));
        }
        return new RepairOutcome("EXHAUSTED", false, v.validationId(), rev, attempts,
                "the repair limit of " + limit + " attempt(s) was reached without a passing build");
    }

    // ------------------------------------------------------------------ helpers

    /** Maps validation states that end the repair loop; null means "keep going". */
    private RepairOutcome terminal(ValidationResult v, int attempts, String rev) {
        return switch (v.status()) {
            case ValidationResult.INFRA_FAILURE -> new RepairOutcome("INFRA_FAILURE", false, v.validationId(), rev, attempts,
                    "validation infrastructure failure after retries: " + v.note());
            case ValidationResult.INSUFFICIENT -> new RepairOutcome("INSUFFICIENT_VALIDATION", false, v.validationId(), rev,
                    attempts, "the build cannot be validated automatically: " + v.note());
            default -> null;
        };
    }

    /** Requests validation, retrying infrastructure failures (each retry is a new validation record; no repair attempt is used). */
    private ValidationResult validate(String exec, String rev, String kind, String attemptId) throws AgentFailure {
        ValidationResult last = null;
        for (int i = 0; i <= ctx.externalRetries(); i++) {
            Reply r = agent.call(Ops.Services.VALIDATION, Ops.VALIDATE, exec, rev,
                    Json.map("kind", kind, "attemptId", attemptId), ctx.requestTimeoutSeconds(), 0);
            if (!r.isInform()) throw new AgentFailure("VALIDATION_UNAVAILABLE", r.describe());
            last = ValidationResult.fromMap(r.payload());
            if (!ValidationResult.INFRA_FAILURE.equals(last.status())) return last;
        }
        return last;
    }

    private RepairPrompts.RepairDirective askLlm(String prompt) throws ToolException {
        ToolException last = null;
        for (int i = 0; i <= ctx.llmMalformedRetries(); i++) {
            try {
                return RepairPrompts.parseRepair(ctx.llm.complete(systemPrompt, prompt).text());
            } catch (ToolException e) {
                last = e;
                if (!e.code.equals("MALFORMED")) throw e;
            }
        }
        throw last;
    }

    private Set<String> selectFiles(ValidationResult v, UsageResult usage, Set<String> requested) {
        Set<String> s = new LinkedHashSet<>();
        if (v != null) {
            for (ValidationResult.CompileError e : v.compileErrors()) {
                if (s.size() >= 10) break;
                s.add(e.file());
            }
        }
        int n = 0;
        for (SourceFile f : usage.files()) {
            if (n++ >= 10) break;
            s.add(f.path());
        }
        s.addAll(requested);
        List<String> capped = new ArrayList<>(s);
        return new LinkedHashSet<>(capped.subList(0, Math.min(25, capped.size())));
    }

    private Map<String, String> fetchFiles(String exec, String rev, Set<String> paths) throws AgentFailure {
        Map<String, String> out = new LinkedHashMap<>();
        if (paths.isEmpty()) return out;
        Reply r = agent.call(Ops.Services.ORCHESTRATION, Ops.GET_FILES, exec, rev,
                Json.map("paths", new ArrayList<>(paths), "maxChars", ctx.config.getInt("usage.maxFileChars", 60000)));
        if (!r.isInform()) throw new AgentFailure("CONTEXT_UNAVAILABLE", "could not read project files: " + r.describe());
        for (Map<String, Object> f : Json.objList(r.payload(), "files")) {
            if (Json.bool(f, "exists", false)) {
                out.put(Json.str(f, "path"), Json.str(f, "content", ""));
            }
        }
        return out;
    }

    private UsageResult focusedUsage(String exec, String rev, DependencyUpdate update, List<String> files, List<String> symbols)
            throws AgentFailure {
        Reply r = agent.call(Ops.Services.ORCHESTRATION, Ops.ANALYZE_USAGE, exec, rev,
                Json.map("update", update.toMap(), "files", files, "symbols", symbols));
        if (!r.isInform()) return null;
        return UsageResult.fromMap(r.payload());
    }

    /**
     * After a patch, the evidence for the changed files is refreshed at the new revision before it is reused.
     * If the refresh cannot complete, the stale records for those files are dropped (current contents are fetched anyway).
     */
    private UsageResult refreshUsage(String exec, String rev, DependencyUpdate update, UsageResult old, List<String> changed,
                                     List<String> extra) {
        List<String> javaFiles = new ArrayList<>();
        for (String c : changed) if (c.endsWith(".java")) javaFiles.add(c);
        if (javaFiles.isEmpty()) return old;
        UsageResult fresh = null;
        try {
            fresh = focusedUsage(exec, rev, update, javaFiles, List.of());
        } catch (AgentFailure ignored) {
            // fall through: treated as not refreshed
        }
        List<UsageRecord> usages = new ArrayList<>();
        for (UsageRecord u : old.usages()) if (!javaFiles.contains(u.file())) usages.add(u);
        List<SourceFile> files = new ArrayList<>();
        for (SourceFile f : old.files()) if (!javaFiles.contains(f.path())) files.add(f);
        if (fresh != null && fresh.isComplete()) {
            usages.addAll(fresh.usages());
            files.addAll(fresh.files());
            extra.add("Usage evidence for " + javaFiles + " was refreshed at revision " + rev + "; all other records still refer to revision "
                    + old.revision() + ".");
        } else {
            extra.add("Usage evidence for " + javaFiles + " could not be refreshed after the last patch and was dropped; rely on the current file contents.");
        }
        return new UsageResult(old.status(), old.revision(), old.searchedPackages(), usages, files, old.configFiles(),
                old.uncertain(), old.failureReason(), old.scope(), old.tool());
    }

    private static String describeUsage(UsageResult r) {
        StringBuilder sb = new StringBuilder("Focused usage analysis (revision " + r.revision() + ", tool " + r.tool() + "):\n");
        int n = 0;
        for (UsageRecord u : r.usages()) {
            if (n++ >= 40) break;
            sb.append("- ").append(u.file()).append(':').append(u.line()).append(' ').append(u.kind()).append(' ')
                    .append(u.symbol()).append(u.resolved() ? "" : " (uncertain)").append('\n');
        }
        return sb.toString();
    }
}

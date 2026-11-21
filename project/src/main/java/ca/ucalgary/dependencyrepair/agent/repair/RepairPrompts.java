package ca.ucalgary.dependencyrepair.agent.repair;

import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.messages.AnalysisEvidence;
import ca.ucalgary.dependencyrepair.messages.ApiChange;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Patch;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.messages.SourceFile;
import ca.ucalgary.dependencyrepair.messages.UsageRecord;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Prompt construction and strict parsing of the Dependency Repair agent's LLM exchange. */
public final class RepairPrompts {
    private RepairPrompts() {}

    public static String resource(String path) {
        try (InputStream in = RepairPrompts.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read resource " + path, e);
        }
    }

    // ------------------------------------------------------------------ repair

    /** What the model asked for: a patch, or more context. */
    public record RepairDirective(String action, String analysis, List<Patch.FileChange> changes,
                                  List<String> requestFiles, List<String> usageFiles, List<String> usageSymbols) {
        public boolean isPatch() {
            return "patch".equals(action);
        }
    }

    public static RepairDirective parseRepair(String text) throws ToolException {
        String json = Json.extractFirstObject(text);
        if (json == null) throw new ToolException("MALFORMED", "LLM response contains no JSON object");
        Map<String, Object> m = Json.parseObject(json);
        String action = Json.str(m, "action", m.containsKey("changes") ? "patch" : "").trim().toLowerCase();
        String analysis = Json.str(m, "analysis", "");
        if (action.equals("patch")) {
            Patch p;
            try {
                p = Patch.fromMap(Json.map("baseRevision", null, "rationale", analysis, "changes", m.get("changes")));
            } catch (Json.JsonException | ClassCastException e) {
                throw new ToolException("MALFORMED", "invalid patch: " + e.getMessage());
            }
            return new RepairDirective("patch", analysis, p.changes(), List.of(), List.of(), List.of());
        }
        if (action.equals("request_context")) {
            Map<String, Object> ua = Json.obj(m, "requestUsageAnalysis");
            List<String> files = Json.strList(m, "requestFiles");
            List<String> uf = ua == null ? List.of() : Json.strList(ua, "files");
            List<String> us = ua == null ? List.of() : Json.strList(ua, "symbols");
            if (files.isEmpty() && uf.isEmpty() && us.isEmpty()) {
                throw new ToolException("MALFORMED", "request_context without any requested file or analysis");
            }
            return new RepairDirective("request_context", analysis, List.of(), files, uf, us);
        }
        throw new ToolException("MALFORMED", "'action' must be 'patch' or 'request_context'");
    }

    /** Everything the repair prompt is built from (kept by the Repair Agent across attempts). */
    public record RepairContext(DependencyUpdate update, List<ApiChange> apiChanges, UsageResult usage,
                                String currentRevision, Map<String, String> currentFiles, ValidationResult lastValidation,
                                List<String> history, List<String> extraContext, Prediction prediction) {}

    public static String repairUserPrompt(RepairContext c, int maxChars) {
        StringBuilder sb = new StringBuilder();
        DependencyUpdate u = c.update();
        sb.append("## Dependency update\n- ").append(u.coordinates()).append(": ").append(u.currentVersion())
                .append(" -> ").append(u.targetVersion()).append(" (").append(u.updateType()).append(")\n");
        if (c.prediction() != null) {
            sb.append("- Earlier prediction: ").append(c.prediction().classification()).append(" (confidence ")
                    .append(c.prediction().confidence()).append(")\n");
        }

        sb.append("\n## API differences (source-breaking, from Revapi)\n");
        if (c.apiChanges().isEmpty()) {
            sb.append("None reported (the failure may stem from behavioural or transitive changes).\n");
        } else {
            List<Object> arr = new ArrayList<>();
            int n = 0;
            for (ApiChange a : c.apiChanges()) {
                if (n++ >= 300) break;
                arr.add(a.toMap());
            }
            sb.append("```json\n").append(Json.pretty(arr)).append("\n```\n");
        }

        UsageResult us = c.usage();
        sb.append("\n## Usage evidence (collected at revision ").append(us.revision())
                .append(us.revision() != null && us.revision().equals(c.currentRevision()) ? ", current"
                        : "; the CURRENT revision is " + c.currentRevision() + " so line numbers and snippets may be stale")
                .append(")\n");
        int shown = 0;
        for (UsageRecord r : us.usages()) {
            if (shown++ >= 400) break;
            sb.append("- ").append(r.file()).append(':').append(r.line()).append(' ').append(r.kind()).append(' ')
                    .append(r.symbol()).append(r.resolved() ? "" : " (uncertain)").append('\n');
        }

        for (String extra : c.extraContext()) sb.append("\n## Additional context\n").append(extra).append('\n');

        ValidationResult v = c.lastValidation();
        sb.append("\n## Latest build/test diagnostics (current revision ").append(c.currentRevision()).append(")\n");
        if (v == null) {
            sb.append("No validation result yet.\n");
        } else {
            sb.append(v.summary()).append('\n');
            for (ValidationResult.CompileError e : v.compileErrors()) {
                sb.append("- COMPILE ").append(e.file()).append(':').append(e.line()).append(':').append(e.column())
                        .append(' ').append(e.message()).append('\n');
            }
            for (ValidationResult.TestFailure t : v.testFailures()) {
                sb.append("- TEST ").append(t.testClass()).append('#').append(t.testName()).append(": ")
                        .append(t.message()).append('\n');
            }
            if (v.compileErrors().isEmpty() && v.testFailures().isEmpty() && v.logExcerpt() != null) {
                sb.append("Log excerpt:\n").append(v.logExcerpt()).append('\n');
            }
        }

        if (!c.history().isEmpty()) {
            sb.append("\n## Earlier repair attempts\n");
            for (String h : c.history()) sb.append("- ").append(h).append('\n');
        }

        sb.append("\n## Current file contents (revision ").append(c.currentRevision()).append(")\n");
        Map<String, String> files = new LinkedHashMap<>(c.currentFiles());
        for (Map.Entry<String, String> f : files.entrySet()) {
            sb.append("\n===== ").append(f.getKey()).append(" =====\n").append(f.getValue()).append('\n');
        }
        sb.append("\nRespond with only the JSON object described in the system prompt.");
        return Fs.truncate(sb.toString(), maxChars);
    }
}

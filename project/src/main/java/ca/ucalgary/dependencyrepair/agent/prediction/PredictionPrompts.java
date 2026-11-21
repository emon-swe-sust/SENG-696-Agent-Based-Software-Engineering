package ca.ucalgary.dependencyrepair.agent.prediction;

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

/** Prompt construction and strict parsing of the Breaking Change Prediction agent's LLM exchange. */
public final class PredictionPrompts {
    private PredictionPrompts() {}

    public static String resource(String path) {
        try (InputStream in = PredictionPrompts.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read resource " + path, e);
        }
    }

    // ------------------------------------------------------------------ prediction

    public static String predictionUserPrompt(AnalysisEvidence ev, int maxChars) {
        DependencyUpdate u = ev.update();
        StringBuilder sb = new StringBuilder();
        sb.append("## Dependency Update Information\n");
        sb.append("- Language: java\n");
        sb.append("- Package: ").append(u.coordinates()).append('\n');
        sb.append("- Previous version: ").append(u.currentVersion()).append('\n');
        sb.append("- New version: ").append(u.targetVersion()).append('\n');
        sb.append("- Update type: ").append(u.updateType()).append('\n');
        if (u.scope() != null) sb.append("- Scope/dependency type: ").append(u.scope()).append('\n');

        sb.append("\n## API Diff (source-breaking changes between the two versions)\n");
        if (ev.api().changes().isEmpty()) {
            sb.append("Revapi completed and found no source-breaking API differences (")
                    .append(ev.api().totalEntries()).append(" difference(s) in total, all non-breaking).\n");
        } else {
            List<Object> arr = new ArrayList<>();
            for (ApiChange c : ev.api().changes()) arr.add(c.toMap());
            sb.append("```json\n").append(Json.pretty(arr)).append("\n```\n");
        }

        UsageResult us = ev.usage();
        sb.append("\n## Project Usage Evidence (collected with ").append(us.tool()).append(" at revision ")
                .append(us.revision()).append(")\n");
        if (us.usages().isEmpty()) sb.append("No references to the dependency's packages were found in the Java sources.\n");
        for (UsageRecord r : us.usages()) {
            sb.append("- ").append(r.file()).append(':').append(r.line()).append(' ').append(r.kind()).append(' ')
                    .append(r.symbol()).append(r.resolved() ? "" : " (uncertain)").append('\n');
        }
        if (!us.uncertain().isEmpty()) {
            sb.append("\nUncertain / unresolved items:\n");
            for (String s : us.uncertain()) sb.append("- ").append(s).append('\n');
        }
        sb.append("\nThe following are the contents of all project files that reference the updated dependency, plus the "
                + "build files (pom.xml).\n");
        for (SourceFile f : us.files()) appendFile(sb, f);
        for (SourceFile f : us.configFiles()) appendFile(sb, f);

        sb.append("\nBased on the above, determine whether this dependency upgrade breaks the project. "
                + "Respond with only the JSON object described in the system prompt.");
        return Fs.truncate(sb.toString(), maxChars);
    }

    private static void appendFile(StringBuilder sb, SourceFile f) {
        sb.append("\n===== ").append(f.path()).append(f.truncated() ? " (truncated)" : "").append(" =====\n");
        sb.append(f.content()).append('\n');
    }

    /** Parses and validates the prediction JSON; throws {@code MALFORMED} when it is not usable. */
    public static Prediction parsePrediction(String text, String modelId) throws ToolException {
        String json = Json.extractFirstObject(text);
        if (json == null) throw new ToolException("MALFORMED", "LLM response contains no JSON object");
        Map<String, Object> m = Json.parseObject(json);
        String verdict = Json.str(m, "verdict");
        if (verdict == null) throw new ToolException("MALFORMED", "missing 'verdict'");
        verdict = verdict.trim().toLowerCase();
        if (!verdict.equals("breaking") && !verdict.equals("safe")) {
            throw new ToolException("MALFORMED", "verdict must be 'breaking' or 'safe', was '" + verdict + "'");
        }
        Object c = m.get("confidence");
        double conf;
        if (c instanceof Number n) conf = n.doubleValue();
        else if (c instanceof String s) {
            try {
                conf = Double.parseDouble(s.trim().replace("%", ""));
            } catch (NumberFormatException e) {
                throw new ToolException("MALFORMED", "confidence is not a number: " + s);
            }
        } else throw new ToolException("MALFORMED", "missing 'confidence'");
        if (conf > 1.0 && conf <= 100.0) conf = conf / 100.0;
        if (conf < 0.0 || conf > 1.0 || Double.isNaN(conf)) throw new ToolException("MALFORMED", "confidence out of range");
        String reasoning = Json.str(m, "reasoning", "");
        return new Prediction(verdict, conf, reasoning, Json.strList(m, "evidence"), modelId);
    }
}

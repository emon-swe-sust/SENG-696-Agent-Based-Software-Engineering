package ca.ucalgary.dependencyrepair.agent.orchestrator;

import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.ApiChange;
import ca.ucalgary.dependencyrepair.messages.ExecutionRequest;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.messages.RepairOutcome;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.util.Fs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Writes one Markdown report per run into the report folder (default {@code ./report}). The project is always
 * identified by its path relative to the folder the program was started from.
 */
final class RunReport {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter HUMAN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z").withZone(ZoneId.systemDefault());

    /** Everything that is known about a run when it ends; any part may be null when the run stopped early. */
    record Data(String executionId, ExecutionRequest request, Instant started, Instant finished, ApiAnalysisResult api,
                UsageResult usage, Prediction prediction, ValidationResult baseline, ValidationResult finalBuild,
                RepairOutcome repair, boolean mispredictedSafe, String outcome,
                String message, String acceptedPath, String acceptedRevision) {}

    private RunReport() {}

    /** Path relative to the working directory (never absolute when both are on the same root). */
    static String relative(String path) {
        if (path == null) return null;
        try {
            Path cwd = Path.of("").toAbsolutePath().normalize();
            Path p = Path.of(path).toAbsolutePath().normalize();
            return cwd.relativize(p).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return path;
        }
    }

    static Path write(Path reportDir, Data d) {
        ExecutionRequest r = d.request();
        String projectRel = r == null ? "unknown" : relative(r.projectPath());
        String name = r == null ? "unknown" : Path.of(r.projectPath()).getFileName() == null ? "project"
                : Path.of(r.projectPath()).getFileName().toString();
        String file = STAMP.format(d.started()) + "_" + name.replaceAll("[^A-Za-z0-9._-]", "_") + "_"
                + (d.executionId() == null ? "no-execution" : d.executionId()) + ".md";

        StringBuilder sb = new StringBuilder();
        sb.append("# Run report: ").append(name).append("\n\n");
        sb.append("| | |\n|---|---|\n");
        sb.append("| Project folder (relative) | `").append(projectRel).append("` |\n");
        if (r != null) {
            sb.append("| Dependency | `").append(r.groupId()).append(':').append(r.artifactId()).append("` |\n");
            sb.append("| Update | `").append(r.currentVersion()).append("` -> `").append(r.targetVersion()).append("` |\n");
            sb.append("| Mode | ").append(r.mode()).append(" |\n");
        }
        sb.append("| Execution id | ").append(d.executionId()).append(" |\n");
        sb.append("| Started | ").append(HUMAN.format(d.started())).append(" |\n");
        sb.append("| Duration | ").append(Duration.between(d.started(), d.finished()).toSeconds()).append(" s |\n");
        sb.append("| **Outcome** | **").append(d.outcome()).append("** |\n\n");
        sb.append(d.message() == null ? "" : d.message()).append("\n\n");

        sb.append("## Prediction\n\n");
        if (d.prediction() == null) {
            sb.append("Not available (the run stopped before a prediction was made).\n\n");
        } else {
            Prediction p = d.prediction();
            sb.append("- Classification: **").append(p.classification()).append("** (model-reported confidence ")
                    .append(p.confidence()).append(", uncalibrated)\n");
            sb.append("- Model: ").append(p.modelId()).append("\n");
            sb.append("- Explanation: ").append(p.explanation()).append("\n");
            if (p.evidence() != null && !p.evidence().isEmpty()) {
                sb.append("- Evidence:\n");
                for (String e : p.evidence()) sb.append("  - ").append(e).append("\n");
            }
            sb.append("\n");
        }

        sb.append("## API analysis (Revapi)\n\n");
        if (d.api() == null) {
            sb.append("Not available.\n\n");
        } else {
            ApiAnalysisResult a = d.api();
            sb.append("Status ").append(a.status()).append("; ").append(a.totalEntries()).append(" difference(s) reported, ")
                    .append(a.droppedNonBreaking()).append(" non-breaking dropped, ").append(a.changes().size()).append(" kept.\n\n");
            int shown = 0;
            for (ApiChange c : a.changes()) {
                if (shown++ == 25) {
                    sb.append("- ... ").append(a.changes().size() - 25).append(" more\n");
                    break;
                }
                sb.append("- `").append(c.code()).append("` (source: ").append(c.sourceSeverity()).append(") ")
                        .append(c.oldElement() != null ? c.oldElement() : c.newElement()).append("\n");
            }
            sb.append("\n");
        }

        sb.append("## Client usage analysis\n\n");
        if (d.usage() == null) {
            sb.append("Not available.\n\n");
        } else {
            UsageResult u = d.usage();
            sb.append("Status ").append(u.status()).append(" (tool: ").append(u.tool()).append("); ").append(u.usages().size())
                    .append(" reference(s) in ").append(u.files().size()).append(" file(s).\n\n");
            u.files().forEach(f -> sb.append("- `").append(f.path()).append("`\n"));
            sb.append("\n");
        }

        sb.append("## Validation and repair\n\n");
        sb.append("- Baseline (original version): ").append(d.baseline() == null ? "not run" : d.baseline().summary()).append("\n");
        if (d.repair() == null) {
            sb.append("- Repair: not run\n");
        } else {
            sb.append("- Repair: ").append(d.repair().status()).append(", ").append(d.repair().repairAttempts())
                    .append(" attempt(s) - ").append(d.repair().message()).append("\n");
        }
        sb.append("- Final build of the updated/repaired copy: ").append(d.finalBuild() == null ? "not run" : d.finalBuild().summary()).append("\n");
        if (d.mispredictedSafe()) {
            sb.append("- Note: the prediction was `safe`, but the updated project failed its build, so repair was started.\n");
        }
        sb.append("- Accepted copy (relative): ").append(d.acceptedPath() == null ? "none" : "`" + relative(d.acceptedPath()) + "`").append("\n");
        if (d.acceptedRevision() != null) sb.append("- Accepted revision: ").append(d.acceptedRevision()).append("\n");
        if (d.executionId() != null) {
            sb.append("- Logs and patches: `executions/").append(d.executionId()).append("/`\n");
        }
        sb.append("\nThe original project folder is never modified by the run.\n");

        Path out = reportDir.resolve(file);
        Fs.writeString(out, sb.toString());
        return out;
    }
}

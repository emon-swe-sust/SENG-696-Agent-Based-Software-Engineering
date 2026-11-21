package ca.ucalgary.dependencyrepair.agent.usageanalysis;

import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.UsageResult;

import java.nio.file.Path;
import java.util.List;

/** Locates client references to the updated dependency (implemented with PMD). */
public interface UsageTool {

    /**
     * @param projectDir workspace directory of the revision being analysed
     * @param revision   workspace revision token (recorded in the result)
     * @param files      optional scope: only these project-relative files (empty = whole project)
     * @param symbols    optional extra simple names (classes/methods) to look for; matches that cannot be
     *                   attributed to the dependency are reported as uncertain
     */
    record Request(Path projectDir, String revision, DependencyUpdate update, List<String> files, List<String> symbols) {}

    /** Parsing failures or missing tooling produce an INCOMPLETE result (not an exception) whenever evidence exists. */
    UsageResult analyze(Request request) throws ToolException;
}

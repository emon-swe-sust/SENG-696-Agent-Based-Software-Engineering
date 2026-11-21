package ca.ucalgary.dependencyrepair.agent.apianalysis;

import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;

/** Compares two versions of a library and reports API differences (implemented with Revapi). */
public interface ApiDiffTool {
    /**
     * @throws ToolException when the analysis could not be completed (missing artifacts, tool error, timeout).
     *                       "No differences" is a COMPLETE result with an empty change list, never an exception.
     */
    ApiAnalysisResult analyze(DependencyUpdate update) throws ToolException;
}

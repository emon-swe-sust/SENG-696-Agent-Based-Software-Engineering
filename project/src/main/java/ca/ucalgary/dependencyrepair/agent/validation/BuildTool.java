package ca.ucalgary.dependencyrepair.agent.validation;

import ca.ucalgary.dependencyrepair.messages.ValidationResult;

import java.nio.file.Path;

/** Compiles and tests a workspace (implemented with Maven). */
public interface BuildTool {

    /** Raw outcome of one build invocation, before it is turned into a {@link ValidationResult}. */
    record Report(boolean started, boolean timedOut, int exitCode, String output, Integer executed, Integer failed,
                  Integer errored, Integer skipped, java.util.List<ValidationResult.CompileError> compileErrors,
                  java.util.List<ValidationResult.TestFailure> testFailures, String command) {}

    Report build(Path workspaceDir);
}

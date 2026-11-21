package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Structured build/test evidence for exactly one workspace revision.
 * Status values: PASSED, COMPILE_FAILED, TEST_FAILED, BUILD_FAILED, INSUFFICIENT (no tests executed or tests
 * bypassed), INFRA_FAILURE (timeout, missing tool, dependency resolution; never triggers source repair).
 */
public record ValidationResult(String validationId, String executionId, String attemptId, String revision,
                               String kind, String status, Integer exitCode, Integer executed, Integer failed,
                               Integer errored, Integer skipped, boolean acceptanceSatisfied,
                               List<CompileError> compileErrors, List<TestFailure> testFailures,
                               String logExcerpt, String diagnosticsPath, String note) implements Jsonable {

    public static final String PASSED = "PASSED";
    public static final String COMPILE_FAILED = "COMPILE_FAILED";
    public static final String TEST_FAILED = "TEST_FAILED";
    public static final String BUILD_FAILED = "BUILD_FAILED";
    public static final String INSUFFICIENT = "INSUFFICIENT";
    public static final String INFRA_FAILURE = "INFRA_FAILURE";

    public record CompileError(String file, int line, int column, String message) implements Jsonable {
        @Override
        public Map<String, Object> toMap() {
            return Json.map("file", file, "line", line, "column", column, "message", message);
        }

        public static CompileError fromMap(Map<String, Object> m) {
            return new CompileError(Json.str(m, "file"), Json.integer(m, "line", 0), Json.integer(m, "column", 0),
                    Json.str(m, "message"));
        }
    }

    public record TestFailure(String testClass, String testName, String message, String trace) implements Jsonable {
        @Override
        public Map<String, Object> toMap() {
            return Json.map("testClass", testClass, "testName", testName, "message", message, "trace", trace);
        }

        public static TestFailure fromMap(Map<String, Object> m) {
            return new TestFailure(Json.str(m, "testClass"), Json.str(m, "testName"), Json.str(m, "message"),
                    Json.str(m, "trace"));
        }
    }

    public boolean passed() {
        return PASSED.equals(status) && acceptanceSatisfied;
    }

    @Override
    public Map<String, Object> toMap() {
        List<Object> ce = new ArrayList<>();
        for (CompileError e : compileErrors) ce.add(e.toMap());
        List<Object> tf = new ArrayList<>();
        for (TestFailure t : testFailures) tf.add(t.toMap());
        return Json.map("validationId", validationId, "executionId", executionId, "attemptId", attemptId,
                "revision", revision, "kind", kind, "status", status, "exitCode", exitCode, "executed", executed,
                "failed", failed, "errored", errored, "skipped", skipped, "acceptanceSatisfied", acceptanceSatisfied,
                "compileErrors", ce, "testFailures", tf, "logExcerpt", logExcerpt, "diagnosticsPath", diagnosticsPath,
                "note", note);
    }

    public static ValidationResult fromMap(Map<String, Object> m) {
        List<CompileError> ce = new ArrayList<>();
        for (Map<String, Object> e : Json.objList(m, "compileErrors")) ce.add(CompileError.fromMap(e));
        List<TestFailure> tf = new ArrayList<>();
        for (Map<String, Object> t : Json.objList(m, "testFailures")) tf.add(TestFailure.fromMap(t));
        return new ValidationResult(Json.str(m, "validationId"), Json.str(m, "executionId"), Json.str(m, "attemptId"),
                Json.str(m, "revision"), Json.str(m, "kind"), Json.str(m, "status"), Json.integerOrNull(m, "exitCode"),
                Json.integerOrNull(m, "executed"), Json.integerOrNull(m, "failed"), Json.integerOrNull(m, "errored"),
                Json.integerOrNull(m, "skipped"), Json.bool(m, "acceptanceSatisfied", false), ce, tf,
                Json.str(m, "logExcerpt"), Json.str(m, "diagnosticsPath"), Json.str(m, "note"));
    }

    /** Compact human/LLM-readable summary used in prompts and reports. */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("status=").append(status).append(", revision=").append(revision);
        if (executed != null) {
            sb.append(", tests executed=").append(executed).append(" failed=").append(failed)
                    .append(" errors=").append(errored).append(" skipped=").append(skipped);
        }
        return sb.toString();
    }
}

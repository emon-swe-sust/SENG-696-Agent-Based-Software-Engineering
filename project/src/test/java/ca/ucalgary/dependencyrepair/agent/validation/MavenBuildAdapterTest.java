package ca.ucalgary.dependencyrepair.agent.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.ApiChange;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class MavenBuildAdapterTest {

    private static final String COMPILE_LOG = """
            [INFO] Compiling 3 source files
            [ERROR] COMPILATION ERROR :
            [ERROR] /work/ws/src/main/java/demo/App.java:[7,24] cannot find symbol
            [ERROR]   symbol:   method oldApi()
            [ERROR]   location: class com.example.lib.Lib
            [ERROR] /work/ws/src/main/java/demo/Util.java:[3,1] package a.b does not exist
            [INFO] BUILD FAILURE
            [ERROR] Failed to execute goal compiler:compile: Compilation failure:
            [ERROR] /work/ws/src/main/java/demo/App.java:[7,24] cannot find symbol
            [ERROR]   symbol:   method oldApi()
            [ERROR]   location: class com.example.lib.Lib
            """;

    @Test
    void compileErrorsAreParsedRelativeAndDeduplicated() {
        List<ValidationResult.CompileError> errs = MavenBuildAdapter.parseCompileErrors(COMPILE_LOG, Path.of("/work/ws"));
        assertEquals(2, errs.size(), "the repeated summary entry is deduplicated");
        assertEquals("src/main/java/demo/App.java", errs.get(0).file());
        assertEquals(7, errs.get(0).line());
        assertEquals(24, errs.get(0).column());
        assertTrue(errs.get(0).message().startsWith("cannot find symbol"));
        assertTrue(errs.get(0).message().contains("method oldApi()"), "detail lines are kept");
        assertEquals("src/main/java/demo/Util.java", errs.get(1).file());
    }

    private static BuildTool.Report report(boolean started, boolean timedOut, int exit, String out, Integer exec, Integer failed,
                                           Integer errored, Integer skipped, List<ValidationResult.CompileError> ce) {
        return new BuildTool.Report(started, timedOut, exit, out, exec, failed, errored, skipped, ce, List.of(), "mvn");
    }

    @Test
    void buildOnlyModePassesWithoutTests() {
        assertEquals(ValidationResult.PASSED, MavenBuildAdapter.classify(report(true, false, 0, "Tests are skipped.", 0, 0, 0, 0, List.of()), false));
        assertEquals(ValidationResult.BUILD_FAILED, MavenBuildAdapter.classify(report(true, false, 1, "some plugin failed", 0, 0, 0, 0, List.of()), false));
    }

    @Test
    void zeroExitCodeAloneIsNotSufficient() {
        assertEquals(ValidationResult.PASSED, MavenBuildAdapter.classify(report(true, false, 0, "BUILD SUCCESS", 5, 0, 0, 1, List.of())));
        assertEquals(ValidationResult.INSUFFICIENT, MavenBuildAdapter.classify(report(true, false, 0, "BUILD SUCCESS", 0, 0, 0, 0, List.of())));
        assertEquals(ValidationResult.INSUFFICIENT, MavenBuildAdapter.classify(report(true, false, 0, "Tests are skipped.", 4, 0, 0, 0, List.of())));
        assertEquals(ValidationResult.INSUFFICIENT, MavenBuildAdapter.classify(report(true, false, 0, "ok", 2, 0, 0, 2, List.of())), "all tests skipped");
    }

    @Test
    void failuresAreClassifiedByCause() {
        ValidationResult.CompileError ce = new ValidationResult.CompileError("A.java", 1, 1, "x");
        assertEquals(ValidationResult.COMPILE_FAILED, MavenBuildAdapter.classify(report(true, false, 1, "", 0, 0, 0, 0, List.of(ce))));
        assertEquals(ValidationResult.TEST_FAILED, MavenBuildAdapter.classify(report(true, false, 1, "Tests run", 5, 2, 0, 0, List.of())));
        assertEquals(ValidationResult.INFRA_FAILURE, MavenBuildAdapter.classify(report(true, false, 1, "Could not resolve dependencies for project", 0, 0, 0, 0, List.of())));
        assertEquals(ValidationResult.INFRA_FAILURE, MavenBuildAdapter.classify(report(true, true, -1, "", null, null, null, null, List.of())));
        assertEquals(ValidationResult.INFRA_FAILURE, MavenBuildAdapter.classify(report(false, false, -1, "cannot start mvn", null, null, null, null, List.of())));
        assertEquals(ValidationResult.BUILD_FAILED, MavenBuildAdapter.classify(report(true, false, 1, "some plugin failed", 0, 0, 0, 0, List.of())));
    }

    @Test
    void surefireReportsAreSummedAndFailuresExtracted() throws IOException {
        Path root = Files.createTempDirectory("sf");
        Path dir = Files.createDirectories(root.resolve("target/surefire-reports"));
        Files.writeString(dir.resolve("TEST-demo.AppTest.xml"), """
                <testsuite name="demo.AppTest" tests="3" errors="0" skipped="1" failures="1">
                  <testcase classname="demo.AppTest" name="ok"/>
                  <testcase classname="demo.AppTest" name="bad"><failure message="expected 1 but was 2">stack trace here</failure></testcase>
                  <testcase classname="demo.AppTest" name="skipped"><skipped/></testcase>
                </testsuite>
                """);
        int[] counts = new int[4];
        List<ValidationResult.TestFailure> failures = new java.util.ArrayList<>();
        assertTrue(MavenBuildAdapter.parseSurefire(root, counts, failures));
        assertEquals(3, counts[0]);
        assertEquals(1, counts[1]);
        assertEquals(1, counts[3]);
        assertEquals(1, failures.size());
        assertEquals("bad", failures.get(0).testName());
        assertEquals("expected 1 but was 2", failures.get(0).message());
        assertFalse(MavenBuildAdapter.parseSurefire(Files.createTempDirectory("none"), new int[4], new java.util.ArrayList<>()));
    }
}

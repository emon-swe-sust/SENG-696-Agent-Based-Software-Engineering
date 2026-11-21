package ca.ucalgary.dependencyrepair.e2e;

import ca.ucalgary.dependencyrepair.common.AppContext;
import ca.ucalgary.dependencyrepair.common.LlmClient;
import ca.ucalgary.dependencyrepair.agent.orchestrator.WorkspaceManager;
import ca.ucalgary.dependencyrepair.agent.validation.BuildTool;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.ucalgary.dependencyrepair.bootstrap.AppConfig;
import ca.ucalgary.dependencyrepair.bootstrap.MasLauncher;
import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.ApiChange;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.ExecutionOutcome;
import ca.ucalgary.dependencyrepair.messages.ExecutionRequest;
import ca.ucalgary.dependencyrepair.messages.Mode;
import ca.ucalgary.dependencyrepair.messages.SourceFile;
import ca.ucalgary.dependencyrepair.messages.UsageRecord;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.testsupport.TestSupport;
import ca.ucalgary.dependencyrepair.util.Fs;

import ca.ucalgary.dependencyrepair.agent.apianalysis.ApiDiffTool;
import ca.ucalgary.dependencyrepair.common.LlmClient;
import ca.ucalgary.dependencyrepair.agent.orchestrator.WorkspaceManager;
import ca.ucalgary.dependencyrepair.agent.usageanalysis.UsageTool;
import ca.ucalgary.dependencyrepair.agent.validation.BuildTool;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs the real six agents (on JADE) with scripted external tools. */
class WorkflowE2ETest {

    /** Repair replies; index = repair call number. */
    private static LlmClient llm(AtomicInteger repairCalls, List<String> repairReplies, String verdict) {
        return new LlmClient() {
            @Override
            public Response complete(String system, String user) {
                if (system.contains("repairing client code")) {
                    int i = Math.min(repairCalls.getAndIncrement(), repairReplies.size() - 1);
                    return new Response(repairReplies.get(i), "fake", 1, 1);
                }
                return new Response("{\"verdict\":\"" + verdict + "\",\"confidence\":0.9,\"reasoning\":\"oldApi was removed\","
                        + "\"evidence\":[\"java.method.removed\"]}", "fake", 1, 1);
            }

            @Override
            public String modelId() {
                return "fake";
            }
        };
    }

    private static final ApiDiffTool API = update -> new ApiAnalysisResult(ApiAnalysisResult.COMPLETE, update, 1, 0,
            List.of(new ApiChange("java.method.removed", "BREAKING", "BREAKING", "POTENTIALLY_BREAKING",
                    "com.example.lib.Lib.oldApi()", null, "method", "removed")), "old.jar", "new.jar", "fake");

    private static final UsageTool USAGE = req -> {
        String src = "";
        try {
            src = Fs.readString(req.projectDir().resolve("src/main/java/demo/App.java"));
        } catch (RuntimeException e) {
            // keep empty
        }
        return new UsageResult(UsageResult.COMPLETE, req.revision(), List.of("com.example.lib"),
                List.of(new UsageRecord("src/main/java/demo/App.java", 7, "method", "Lib.oldApi", "return Lib.oldApi();", true)),
                List.of(new SourceFile("src/main/java/demo/App.java", src, false)), List.of(), List.of(), null, List.of(), "fake");
    };

    /** Passes when the pom points at the version the app code is written for. */
    private static BuildTool build(AtomicInteger builds) {
        return dir -> {
            builds.incrementAndGet();
            try {
                String pom = Fs.readString(dir.resolve("pom.xml"));
                String app = Fs.readString(dir.resolve("src/main/java/demo/App.java"));
                boolean v2 = pom.contains("<version>2.0</version>");
                boolean ok = v2 ? app.contains("newApi") : app.contains("oldApi");
                if (ok) return new BuildTool.Report(true, false, 0, "BUILD SUCCESS", 3, 0, 0, 0, List.of(), List.of(), "mvn test");
                return new BuildTool.Report(true, false, 1, "COMPILATION ERROR", 0, 0, 0, 0,
                        List.of(new ValidationResult.CompileError("src/main/java/demo/App.java", 7, 24, "cannot find symbol oldApi()")),
                        List.of(), "mvn test");
            } catch (RuntimeException e) {
                return new BuildTool.Report(false, false, -1, e.toString(), null, null, null, null, List.of(), List.of(), "mvn test");
            }
        };
    }

    private static final String GOOD_PATCH = "{\"action\":\"patch\",\"analysis\":\"rename\",\"changes\":[{\"path\":\"src/main/java/demo/App.java\","
            + "\"edits\":[{\"find\":\"Lib.oldApi()\",\"replace\":\"Lib.newApi()\"}]}]}";
    private static final String USELESS_PATCH = "{\"action\":\"patch\",\"analysis\":\"hmm\",\"changes\":[{\"path\":\"src/main/java/demo/App.java\","
            + "\"edits\":[{\"find\":\"return\",\"replace\":\"return \"}]}]}";

    private static ExecutionOutcome run(Mode mode, Integer limit, List<String> repairReplies, AtomicInteger builds,
                                        Path[] projectOut, Path[] execRoot) throws Exception {
        return run(mode, limit, repairReplies, builds, projectOut, execRoot, "breaking", build(builds));
    }

    private static ExecutionOutcome run(Mode mode, Integer limit, List<String> repairReplies, AtomicInteger builds,
                                        Path[] projectOut, Path[] execRoot, String verdict, BuildTool buildTool) throws Exception {
        Path project = TestSupport.sampleProject();
        Path root = Files.createTempDirectory("e2e-exec");
        projectOut[0] = project;
        execRoot[0] = root;
        AppConfig cfg = new AppConfig().set("jade.port", String.valueOf(20000 + (int) (Math.random() * 20000)))
                .set("agent.discoveryTimeoutSeconds", "20").set("report.dir", root.resolve("report").toString());
        AppContext ctx = new AppContext(cfg, new WorkspaceManager(root),
                API, USAGE, buildTool, llm(new AtomicInteger(), repairReplies, verdict));
        try (MasLauncher mas = new MasLauncher(ctx)) {
            mas.start();
            return mas.submit(new ExecutionRequest(project.toString(), "com.example", "lib", "1.0", "2.0", mode, limit))
                    .get(90, TimeUnit.SECONDS);
        }
    }

    @Test
    void repairsABreakingUpdateAndAcceptsOnlyAfterValidation() throws Exception {
        Path[] p = new Path[1];
        Path[] r = new Path[1];
        ExecutionOutcome o = run(Mode.UPDATE_AND_REPAIR, 3, List.of(GOOD_PATCH), new AtomicInteger(), p, r);
        assertEquals(ExecutionOutcome.ACCEPTED_REPAIRED, o.outcome(), o.message());
        assertNotNull(o.acceptedPath());
        assertTrue(Fs.readString(Path.of(o.acceptedPath()).resolve("src/main/java/demo/App.java")).contains("Lib.newApi()"));
        assertTrue(Fs.readString(Path.of(o.acceptedPath()).resolve("pom.xml")).contains("<version>2.0</version>"));
        assertEquals(TestSupport.APP, Fs.readString(p[0].resolve("src/main/java/demo/App.java")), "original project is never modified");
        assertEquals(TestSupport.POM, Fs.readString(p[0].resolve("pom.xml")));
        assertNotNull(o.prediction());
        assertEquals("breaking", o.prediction().classification());

        // one report per run, naming the project by its relative path
        try (var files = Files.list(r[0].resolve("report"))) {
            List<Path> reports = files.toList();
            assertEquals(1, reports.size());
            String md = Fs.readString(reports.get(0));
            assertTrue(md.contains("Project folder (relative)"));
            assertTrue(md.contains("ACCEPTED_REPAIRED"));
            assertFalse(md.contains("| `" + p[0].toAbsolutePath() + "`"), "the project path must be relative");
            assertTrue(md.contains("Lib.oldApi") || md.contains("java.method.removed"));
        }
    }

    @Test
    void predictionOnlyNeverBuildsOrTouchesTheWorkspace() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        Path[] p = new Path[1];
        Path[] r = new Path[1];
        ExecutionOutcome o = run(Mode.PREDICTION_ONLY, null, List.of(GOOD_PATCH), builds, p, r);
        assertEquals(ExecutionOutcome.PREDICTION_COMPLETE, o.outcome(), o.message());
        assertEquals(0, builds.get());
        assertEquals(TestSupport.POM, Fs.readString(p[0].resolve("pom.xml")));
        assertEquals("breaking", o.prediction().classification());
    }

    @Test
    void rejectsWhenTheRepairBudgetIsExhausted() throws Exception {
        Path[] p = new Path[1];
        Path[] r = new Path[1];
        ExecutionOutcome o = run(Mode.UPDATE_AND_REPAIR, 2, List.of(USELESS_PATCH, "{\"action\":\"patch\",\"changes\":[{\"path\":\"src/main/java/demo/App.java\","
                + "\"edits\":[{\"find\":\"public class\",\"replace\":\"public final class\"}]}]}"), new AtomicInteger(), p, r);
        assertEquals(ExecutionOutcome.REJECTED_REPAIR_EXHAUSTED, o.outcome(), o.message());
        assertFalse(o.acceptedPath() != null && !o.acceptedPath().isEmpty());
        assertEquals(TestSupport.APP, Fs.readString(p[0].resolve("src/main/java/demo/App.java")));
    }

    @Test
    void predictedSafeIsBuiltOnceAndAcceptedWithoutRepair() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        BuildTool alwaysPasses = dir -> {
            builds.incrementAndGet();
            return new BuildTool.Report(true, false, 0, "BUILD SUCCESS", 3, 0, 0, 0, List.of(), List.of(), "mvn test");
        };
        AtomicInteger repairCalls = new AtomicInteger();
        Path[] p = new Path[1];
        Path[] r = new Path[1];
        ExecutionOutcome o = run(Mode.UPDATE_AND_REPAIR, 3, List.of(GOOD_PATCH), builds, p, r, "safe", alwaysPasses);
        assertEquals(ExecutionOutcome.ACCEPTED_NO_REPAIR_NEEDED, o.outcome(), o.message());
        assertEquals(2, builds.get(), "baseline plus one build of the updated copy, no repair loop");
        assertEquals(TestSupport.APP, Fs.readString(Path.of(o.acceptedPath()).resolve("src/main/java/demo/App.java")));
    }

    @Test
    void wrongSafePredictionStillGetsRepairedAndFinalBuilt() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        Path[] p = new Path[1];
        Path[] r = new Path[1];
        ExecutionOutcome o = run(Mode.UPDATE_AND_REPAIR, 3, List.of(GOOD_PATCH), builds, p, r, "safe", build(builds));
        assertEquals(ExecutionOutcome.ACCEPTED_REPAIRED, o.outcome(), o.message());
        assertTrue(o.message().contains("prediction was 'safe'"));
        // baseline, updated build (fails), repair loop: updated build, patched build, then the independent final build
        assertTrue(builds.get() >= 4, "builds=" + builds.get());
        try (var files = Files.list(r[0].resolve("report"))) {
            String md = Fs.readString(files.toList().get(0));
            assertTrue(md.contains("Final build of the updated/repaired copy: status=PASSED"));
            assertTrue(md.contains("prediction was `safe`"));
        }
    }

    @Test
    void invalidRequestsAreRefusedBeforeAnyWork() throws Exception {
        Path root = Files.createTempDirectory("e2e-exec");
        AppConfig cfg = new AppConfig().set("jade.port", String.valueOf(20000 + (int) (Math.random() * 20000)))
                .set("report.dir", root.resolve("report").toString());
        AppContext ctx = new AppContext(cfg, new WorkspaceManager(root),
                API, USAGE, build(new AtomicInteger()), llm(new AtomicInteger(), List.of(GOOD_PATCH), "breaking"));
        try (MasLauncher mas = new MasLauncher(ctx)) {
            mas.start();
            ExecutionOutcome o = mas.submit(new ExecutionRequest("/does/not/exist", "com.example", "lib", "1.0", "2.0",
                    Mode.UPDATE_AND_REPAIR, null)).get(60, TimeUnit.SECONDS);
            assertEquals(ExecutionOutcome.INVALID_REQUEST, o.outcome());
        }
    }
}

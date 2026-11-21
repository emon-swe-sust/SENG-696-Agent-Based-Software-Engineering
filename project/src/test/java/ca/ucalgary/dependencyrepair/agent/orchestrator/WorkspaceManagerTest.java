package ca.ucalgary.dependencyrepair.agent.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Patch;
import ca.ucalgary.dependencyrepair.testsupport.TestSupport;
import ca.ucalgary.dependencyrepair.util.Fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class WorkspaceManagerTest {
    private final DependencyUpdate update = new DependencyUpdate("com.example", "lib", "1.0", "2.0", "major", "compile");

    private static Patch edit(String base, String path, String find, String replace) {
        return new Patch(base, "test", List.of(new Patch.FileChange(path, null, List.of(new Patch.Edit(find, replace)))));
    }

    @Test
    void workingCopyIsIsolatedAndOriginalStaysUntouched() throws IOException {
        Path project = TestSupport.sampleProject();
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        String r0 = ws.createWorkingCopy("e1", project);
        String r1 = ws.applyDependencyUpdate("e1", update);
        assertFalse(r0.equals(r1), "dependency update must produce a new revision");
        assertTrue(Fs.readString(ws.directory("e1").resolve("pom.xml")).contains("<version>2.0</version>"));
        assertTrue(Fs.readString(project.resolve("pom.xml")).contains("<version>1.0</version>"));
        assertTrue(ws.originalUnchanged("e1"));
    }

    @Test
    void patchAppliesOnlyAgainstTheCurrentRevision() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        String r0 = ws.createWorkingCopy("e1", TestSupport.sampleProject());
        String r1 = ws.applyDependencyUpdate("e1", update);

        WorkspaceManager.PatchResult stale = ws.applyPatch("e1", "req1", edit(r0, "src/main/java/demo/App.java", "Lib.oldApi()", "Lib.newApi()"), update);
        assertFalse(stale.applied());
        assertEquals("STALE_REVISION", stale.code());
        assertEquals(r1, stale.currentRevision());

        WorkspaceManager.PatchResult ok = ws.applyPatch("e1", "req2", edit(r1, "src/main/java/demo/App.java", "Lib.oldApi()", "Lib.newApi()"), update);
        assertTrue(ok.applied(), ok.message());
        assertEquals(ws.currentRevision("e1"), ok.revision());
        assertFalse(ok.revision().equals(r1));
        assertTrue(Fs.readString(ws.directory("e1").resolve("src/main/java/demo/App.java")).contains("Lib.newApi()"));
        assertTrue(Files.isRegularFile(Path.of(ok.patchPath())), "applied patch is stored as evidence");
    }

    @Test
    void patchesTouchingTestsOrEscapingTheProjectAreRejected() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        String r0 = ws.createWorkingCopy("e1", TestSupport.sampleProject());
        for (String path : new String[]{"src/test/java/demo/AppTest.java", "../outside.txt", "/etc/passwd", ".git/config", "target/classes/x"}) {
            Patch p = new Patch(r0, "x", List.of(new Patch.FileChange(path, "content", List.of())));
            WorkspaceManager.PatchResult r = ws.applyPatch("e1", "req-" + path.hashCode(), p, update);
            assertFalse(r.applied(), path);
            assertEquals("POLICY_VIOLATION", r.code(), path);
        }
        assertEquals(r0, ws.currentRevision("e1"), "rejected patches never change the revision");
    }

    @Test
    void ambiguousMissingAndNoOpEditsAreRejected() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        String r0 = ws.createWorkingCopy("e1", TestSupport.sampleProject());
        assertEquals("EDIT_NOT_FOUND", ws.applyPatch("e1", "a", edit(r0, "src/main/java/demo/App.java", "does not exist", "x"), update).code());
        assertEquals("EDIT_AMBIGUOUS", ws.applyPatch("e1", "b", edit(r0, "src/main/java/demo/App.java", "public", "x"), update).code());
        assertEquals("PATH_NOT_FOUND", ws.applyPatch("e1", "c", edit(r0, "src/main/java/demo/Nope.java", "a", "b"), update).code());
        assertEquals("NO_EFFECT", ws.applyPatch("e1", "d", edit(r0, "src/main/java/demo/App.java", "Lib.oldApi()", "Lib.oldApi()"), update).code());
    }

    @Test
    void pomPatchesCannotRevertTheDependencyOrWeakenTests() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        ws.createWorkingCopy("e1", TestSupport.sampleProject());
        String r1 = ws.applyDependencyUpdate("e1", update);

        WorkspaceManager.PatchResult revert = ws.applyPatch("e1", "a", edit(r1, "pom.xml", "<version>2.0</version>", "<version>1.0</version>"), update);
        assertEquals("POLICY_VIOLATION", revert.code());
        assertTrue(revert.message().contains("target version"));

        WorkspaceManager.PatchResult skip = ws.applyPatch("e1", "b",
                edit(r1, "pom.xml", "<dependencies>", "<properties><maven.test.skip>true</maven.test.skip></properties><dependencies>"), update);
        assertEquals("POLICY_VIOLATION", skip.code());
        assertTrue(skip.message().contains("weaken"));
        assertEquals(r1, ws.currentRevision("e1"));
    }

    @Test
    void reservedRevisionBlocksModification() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        String r0 = ws.createWorkingCopy("e1", TestSupport.sampleProject());
        ws.reserveRevision("e1", r0);
        assertEquals("WORKSPACE_RESERVED", ws.applyPatch("e1", "a", edit(r0, "src/main/java/demo/App.java", "Lib.oldApi()", "Lib.newApi()"), update).code());
        ws.releaseRevision("e1");
        assertTrue(ws.applyPatch("e1", "b", edit(r0, "src/main/java/demo/App.java", "Lib.oldApi()", "Lib.newApi()"), update).applied());
        try {
            ws.reserveRevision("e1", r0);
            throw new AssertionError("expected stale revision");
        } catch (WorkspaceManager.WorkspaceException e) {
            assertEquals("STALE_REVISION", e.code);
        }
    }

    @Test
    void retainCopiesAcceptedAndRejectKeepsOnlyEvidence() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        ws.createWorkingCopy("e1", TestSupport.sampleProject());
        ws.createWorkingCopy("e2", TestSupport.sampleProject());
        Path accepted = ws.retainOrReject("e1", true);
        assertNotNull(accepted);
        assertTrue(Files.isRegularFile(accepted.resolve("pom.xml")));
        assertNull(ws.retainOrReject("e2", false));
        assertFalse(Files.exists(ws.executionDir("e2").resolve("accepted")));
    }

    @Test
    void projectValidationExplainsWhatIsWrong() throws IOException {
        Path project = TestSupport.sampleProject();
        assertNull(WorkspaceManager.validateProject(project, update));
        assertTrue(WorkspaceManager.validateProject(project, new DependencyUpdate("com.example", "lib", "0.5", "2.0", "major", null)).contains("different version"));
        assertTrue(WorkspaceManager.validateProject(project, new DependencyUpdate("com.example", "nope", "1.0", "2.0", "major", null)).contains("not declared"));
        assertTrue(WorkspaceManager.validateProject(Files.createTempDirectory("empty"), update).contains("pom.xml"));
    }

    @Test
    void readFilesNeverEscapesTheWorkspace() throws IOException {
        WorkspaceManager ws = new WorkspaceManager(Files.createTempDirectory("exec"));
        ws.createWorkingCopy("e1", TestSupport.sampleProject());
        List<WorkspaceManager.FileContent> f = ws.readFiles("e1", List.of("pom.xml", "../../etc/passwd", "missing.txt"), 100000);
        assertTrue(f.get(0).exists());
        assertFalse(f.get(1).exists());
        assertFalse(f.get(2).exists());
    }
}

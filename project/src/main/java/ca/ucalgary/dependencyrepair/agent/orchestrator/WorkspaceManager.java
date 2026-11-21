package ca.ucalgary.dependencyrepair.agent.orchestrator;

import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Patch;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Owns every execution workspace. It is the ONLY component that modifies a working copy (other agents read
 * through it or ask the Orchestrator, which delegates here). Responsibilities:
 * <ul>
 *   <li>create an isolated working copy and a revision token (content hash) for it;</li>
 *   <li>apply the target dependency version and cumulative repair patches, each against an expected revision;</li>
 *   <li>enforce the patch policy (no test changes, no dependency revert, no weakened build settings);</li>
 *   <li>reserve a revision against modification while it is being validated;</li>
 *   <li>retain a validated copy or reject the candidate, always leaving the original project untouched.</li>
 * </ul>
 */
public final class WorkspaceManager {

    /** Result of {@link #applyPatch}. {@code code} is APPLIED or a rejection reason. */
    public record PatchResult(boolean applied, String code, String message, String revision, String currentRevision,
                              List<String> changedPaths, String patchPath) {
        public Map<String, Object> toMap() {
            return Json.map("applied", applied, "code", code, "message", message, "revision", revision,
                    "currentRevision", currentRevision, "changedPaths", changedPaths, "patchPath", patchPath);
        }
    }

    public record FileContent(String path, boolean exists, String content, boolean truncated) {}

    public static final class WorkspaceException extends RuntimeException {
        public final String code;

        public WorkspaceException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static final Pattern PROTECTED_PATH = Pattern.compile(
            "(^|/)(\\.git|target|\\.mvn|\\.github)(/|$)|(^|/)src/(test|it|integration-test)(/|$)|(^|/)settings\\.xml$");
    private static final Pattern WEAKENING = Pattern.compile(
            "(?i)skipTests|maven\\.test\\.skip|testFailureIgnore|maven\\.test\\.failure\\.ignore|skipITs"
                    + "|<skip>\\s*true|<skipExec>|<failIfNoTests>\\s*false|<skipMain>\\s*true");

    private final Path executionsRoot;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    private static final class State {
        Path execDir;
        Path original;
        Path dir;
        int seq;
        String revision;
        String originalHash;
        int reservations;
    }

    public WorkspaceManager(Path executionsRoot) {
        this.executionsRoot = executionsRoot.toAbsolutePath().normalize();
        Fs.mkdirs(this.executionsRoot);
    }

    public Path executionsRoot() {
        return executionsRoot;
    }

    // ------------------------------------------------------------------ request validation

    /** Returns a reason if the project/dependency/current version cannot be handled, otherwise null. */
    public static String validateProject(Path project, DependencyUpdate update) {
        if (!Files.isDirectory(project)) return "project path is not a directory: " + project;
        if (!Files.isRegularFile(project.resolve("pom.xml"))) return "project has no pom.xml (Maven is required): " + project;
        List<PomInspector.Declaration> decls = PomInspector.find(project, update.groupId(), update.artifactId());
        if (decls.isEmpty()) {
            return "dependency " + update.coordinates() + " is not declared in the project's pom.xml files";
        }
        boolean match = false;
        boolean unresolved = false;
        for (PomInspector.Declaration d : decls) {
            if (update.currentVersion().equals(d.resolvedVersion())) match = true;
            if (d.resolvedVersion() == null) unresolved = true;
        }
        if (!match) {
            return unresolved
                    ? "the version of " + update.coordinates() + " is not declared inside the project (BOM/parent managed): unsupported dependency declaration"
                    : "dependency " + update.coordinates() + " is declared with a different version than the requested current version "
                    + update.currentVersion();
        }
        return null;
    }

    // ------------------------------------------------------------------ working copy

    public synchronized String createWorkingCopy(String executionId, Path project) {
        Path execDir = executionsRoot.resolve(executionId);
        Path dir = execDir.resolve("workspace");
        Fs.mkdirs(execDir);
        if (Files.exists(dir)) throw new WorkspaceException("EXISTS", "workspace already exists for " + executionId);
        State s = new State();
        s.execDir = execDir;
        s.original = project.toAbsolutePath().normalize();
        s.dir = dir;
        s.originalHash = Fs.treeHash(s.original);
        Fs.copyTree(s.original, dir);
        s.revision = nextRevision(s);
        states.put(executionId, s);
        return s.revision;
    }

    private String nextRevision(State s) {
        return "r" + (s.seq++) + "-" + Fs.treeHash(s.dir).substring(0, 12);
    }

    private State state(String executionId) {
        State s = states.get(executionId);
        if (s == null) throw new WorkspaceException("UNKNOWN_EXECUTION", "no workspace for execution " + executionId);
        return s;
    }

    public String currentRevision(String executionId) {
        synchronized (this) {
            return state(executionId).revision;
        }
    }

    public Path directory(String executionId) {
        return state(executionId).dir;
    }

    public Path executionDir(String executionId) {
        return state(executionId).execDir;
    }

    public boolean originalUnchanged(String executionId) {
        State s = state(executionId);
        return s.originalHash.equals(Fs.treeHash(s.original));
    }

    // ------------------------------------------------------------------ reading

    public List<FileContent> readFiles(String executionId, List<String> paths, int maxCharsPerFile) {
        State s = state(executionId);
        List<FileContent> out = new ArrayList<>();
        for (String p : paths) {
            Path f;
            try {
                f = resolveSafe(s.dir, p);
            } catch (WorkspaceException e) {
                out.add(new FileContent(p, false, null, false));
                continue;
            }
            if (!Files.isRegularFile(f)) {
                out.add(new FileContent(p, false, null, false));
                continue;
            }
            String text = Fs.readString(f);
            boolean trunc = text.length() > maxCharsPerFile;
            out.add(new FileContent(normalize(p), true, trunc ? text.substring(0, maxCharsPerFile) : text, trunc));
        }
        return out;
    }

    // ------------------------------------------------------------------ reservation

    /** Reserves the revision against modification for the duration of a validation. */
    public synchronized void reserveRevision(String executionId, String expectedRevision) {
        State s = state(executionId);
        if (!s.revision.equals(expectedRevision)) {
            throw new WorkspaceException("STALE_REVISION", "requested revision " + expectedRevision
                    + " is not the current revision " + s.revision);
        }
        s.reservations++;
    }

    public synchronized void releaseRevision(String executionId) {
        State s = state(executionId);
        if (s.reservations > 0) s.reservations--;
    }

    // ------------------------------------------------------------------ dependency update

    /** Applies the target version in the working copy and returns the new revision. */
    public synchronized String applyDependencyUpdate(String executionId, DependencyUpdate update) {
        State s = state(executionId);
        if (s.reservations > 0) throw new WorkspaceException("WORKSPACE_RESERVED", "workspace is being validated");
        Map<String, String> poms = PomInspector.loadPoms(s.dir);
        Map<String, String> changed;
        try {
            changed = PomInspector.rewriteVersion(poms, update.groupId(), update.artifactId(),
                    update.currentVersion(), update.targetVersion());
        } catch (IllegalStateException e) {
            throw new WorkspaceException("UNSUPPORTED_DECLARATION", e.getMessage());
        }
        for (Map.Entry<String, String> e : changed.entrySet()) Fs.writeString(s.dir.resolve(e.getKey()), e.getValue());
        s.revision = nextRevision(s);
        return s.revision;
    }

    // ------------------------------------------------------------------ patch application

    public synchronized PatchResult applyPatch(String executionId, String requestId, Patch patch, DependencyUpdate update) {
        State s = state(executionId);
        if (patch.baseRevision() == null || !patch.baseRevision().equals(s.revision)) {
            return rejected("STALE_REVISION", "patch base revision " + patch.baseRevision()
                    + " differs from current revision " + s.revision, s);
        }
        if (s.reservations > 0) {
            return rejected("WORKSPACE_RESERVED", "workspace revision is reserved for validation", s);
        }

        Map<String, String> newContents = new LinkedHashMap<>();
        for (Patch.FileChange ch : patch.changes()) {
            String rel;
            Path file;
            try {
                rel = normalize(ch.path());
                file = resolveSafe(s.dir, rel);
            } catch (WorkspaceException e) {
                return rejected("POLICY_VIOLATION", e.getMessage(), s);
            }
            if (PROTECTED_PATH.matcher(rel).find()) {
                return rejected("POLICY_VIOLATION", "patches may not modify tests, build tooling or VCS data: " + rel, s);
            }
            if (newContents.containsKey(rel)) {
                return rejected("POLICY_VIOLATION", "file listed twice in one patch: " + rel, s);
            }
            String content;
            if (ch.newContent() != null) {
                content = ch.newContent();
            } else {
                if (!Files.isRegularFile(file)) return rejected("PATH_NOT_FOUND", "file does not exist: " + rel, s);
                content = Fs.readString(file);
                for (Patch.Edit e : ch.edits()) {
                    int count = countOccurrences(content, e.find());
                    if (count == 0) return rejected("EDIT_NOT_FOUND", "text to replace was not found in " + rel + ": "
                            + Fs.truncate(e.find(), 200), s);
                    if (count > 1) return rejected("EDIT_AMBIGUOUS", "text to replace occurs " + count + " times in "
                            + rel + ": " + Fs.truncate(e.find(), 200), s);
                    content = content.replace(e.find(), e.replace());
                }
            }
            if (content.length() > 2_000_000) return rejected("POLICY_VIOLATION", "file too large: " + rel, s);
            newContents.put(rel, content);
        }

        // build-configuration policy for patched pom.xml files
        String policy = checkPomPolicy(s, newContents, update);
        if (policy != null) return rejected("POLICY_VIOLATION", policy, s);

        // detect no-ops
        boolean anyChange = false;
        for (Map.Entry<String, String> e : newContents.entrySet()) {
            Path f = s.dir.resolve(e.getKey());
            if (!Files.isRegularFile(f) || !Fs.readString(f).equals(e.getValue())) anyChange = true;
        }
        if (!anyChange) return rejected("NO_EFFECT", "patch does not change any file", s);

        // write with rollback
        Map<String, String> backup = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, String> e : newContents.entrySet()) {
                Path f = s.dir.resolve(e.getKey());
                backup.put(e.getKey(), Files.isRegularFile(f) ? Fs.readString(f) : null);
                Fs.writeString(f, e.getValue());
            }
        } catch (UncheckedIOException ex) {
            rollback(s, backup);
            return rejected("WRITE_FAILED", "could not write patch: " + ex.getMessage(), s);
        }

        Path patchFile = s.execDir.resolve("patches").resolve(requestId + ".patch.json");
        Fs.writeString(patchFile, Json.pretty(patch.toMap()));
        s.revision = nextRevision(s);
        return new PatchResult(true, "APPLIED", "patch applied", s.revision, s.revision,
                new ArrayList<>(newContents.keySet()), patchFile.toString());
    }

    private PatchResult rejected(String code, String message, State s) {
        return new PatchResult(false, code, message, null, s.revision, List.of(), null);
    }

    private void rollback(State s, Map<String, String> backup) {
        for (Map.Entry<String, String> e : backup.entrySet()) {
            Path f = s.dir.resolve(e.getKey());
            try {
                if (e.getValue() == null) Files.deleteIfExists(f);
                else Fs.writeString(f, e.getValue());
            } catch (IOException | UncheckedIOException ignored) {
                // best effort; the revision token will no longer match the tree and later requests will be refused
            }
        }
    }

    /** Rejects pom changes that revert the target dependency version or weaken the build/test configuration. */
    private String checkPomPolicy(State s, Map<String, String> newContents, DependencyUpdate update) {
        boolean touchesPom = false;
        for (String rel : newContents.keySet()) {
            if (rel.equals("pom.xml") || rel.endsWith("/pom.xml")) touchesPom = true;
        }
        if (!touchesPom) return null;

        Map<String, String> before = PomInspector.loadPoms(s.dir);
        Map<String, String> after = new LinkedHashMap<>(before);
        for (Map.Entry<String, String> e : newContents.entrySet()) {
            if (e.getKey().equals("pom.xml") || e.getKey().endsWith("/pom.xml")) after.put(e.getKey(), e.getValue());
        }

        int weakBefore = 0, weakAfter = 0;
        for (String t : before.values()) weakBefore += count(WEAKENING, t);
        for (String t : after.values()) weakAfter += count(WEAKENING, t);
        if (weakAfter > weakBefore) {
            return "patch would weaken build validation (skip/ignore flags for tests or checks are not allowed)";
        }

        List<String> vb = versions(PomInspector.find(before, update.groupId(), update.artifactId()));
        List<String> va = versions(PomInspector.find(after, update.groupId(), update.artifactId()));
        if (!vb.equals(va)) {
            return "patch would change or remove the " + update.coordinates() + " dependency declaration (target version "
                    + update.targetVersion() + " must stay in place)";
        }
        return null;
    }

    private static List<String> versions(List<PomInspector.Declaration> decls) {
        List<String> v = new ArrayList<>();
        for (PomInspector.Declaration d : decls) v.add(d.pom() + "|" + d.kind() + "|" + d.rawVersion() + "|" + d.resolvedVersion());
        v.sort(String::compareTo);
        return v;
    }

    private static int count(Pattern p, String text) {
        Matcher m = p.matcher(text);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    private static int countOccurrences(String text, String find) {
        int n = 0;
        int from = 0;
        while ((from = text.indexOf(find, from)) >= 0) {
            n++;
            from += find.length();
        }
        return n;
    }

    // ------------------------------------------------------------------ acceptance

    /**
     * Retains the validated working copy as {@code accepted/} (when accepted) or marks the candidate rejected.
     * The original project is never modified. Returns the accepted path or null.
     */
    public synchronized Path retainOrReject(String executionId, boolean accept) {
        State s = state(executionId);
        if (!accept) {
            Fs.writeString(s.execDir.resolve("REJECTED"), "Candidate rejected; original project preserved at " + s.original + "\n");
            return null;
        }
        Path accepted = s.execDir.resolve("accepted");
        Fs.deleteTree(accepted);
        Fs.copyTree(s.dir, accepted);
        return accepted;
    }

    // ------------------------------------------------------------------ paths

    static String normalize(String path) {
        if (path == null) throw new WorkspaceException("POLICY_VIOLATION", "missing path");
        String p = path.replace('\\', '/').trim();
        while (p.startsWith("./")) p = p.substring(2);
        return p;
    }

    static Path resolveSafe(Path root, String rel) {
        String p = normalize(rel);
        if (p.isEmpty() || p.startsWith("/") || p.matches("^[A-Za-z]:.*")) {
            throw new WorkspaceException("POLICY_VIOLATION", "path must be relative to the project root: " + rel);
        }
        for (String seg : p.split("/")) {
            if (seg.equals("..")) throw new WorkspaceException("POLICY_VIOLATION", "path escapes the project: " + rel);
        }
        Path resolved = root.resolve(p).normalize();
        if (!resolved.startsWith(root)) throw new WorkspaceException("POLICY_VIOLATION", "path escapes the project: " + rel);
        return resolved;
    }
}

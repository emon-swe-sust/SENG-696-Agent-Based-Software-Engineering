package ca.ucalgary.dependencyrepair.agent.validation;

import ca.ucalgary.dependencyrepair.common.ProcessRunner;
import ca.ucalgary.dependencyrepair.bootstrap.AppConfig;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;
import ca.ucalgary.dependencyrepair.util.Fs;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Maven adapter: runs the configured validation command (initially {@code mvn -B clean verify}), parses
 * compilation errors from the log and test results from the surefire/failsafe XML reports.
 * The same command, profiles and acceptance rules are used for baseline and candidate validation.
 */
public final class MavenBuildAdapter implements BuildTool {
    private static final Pattern COMPILE_ERROR =
            Pattern.compile("^\\[ERROR\\]\\s+(.+?\\.java):\\[(\\d+),(\\d+)\\]\\s*(.*)$");
    private static final Pattern DETAIL = Pattern.compile("^\\[ERROR\\]\\s{2,}(\\S.*)$");

    private final String mvn;
    private final List<String> args;
    private final long timeoutSeconds;

    public MavenBuildAdapter(AppConfig cfg) {
        this.mvn = cfg.getString("maven.cmd", "mvn");
        List<String> a = new ArrayList<>(Arrays.asList(cfg.getString("maven.validate.args", "-B -DskipTests clean package").split("\\s+")));
        String localRepo = cfg.getString("maven.localRepo", "");
        if (!localRepo.isEmpty()) a.add("-Dmaven.repo.local=" + localRepo);
        String profiles = cfg.getString("maven.validate.profiles", "");
        if (!profiles.isEmpty()) {
            a.add("-P");
            a.add(profiles);
        }
        this.args = a;
        this.timeoutSeconds = cfg.getInt("maven.validate.timeoutSeconds", 1500);
    }

    public String commandLine() {
        return mvn + " " + String.join(" ", args);
    }

    @Override
    public Report build(Path dir) {
        List<String> cmd = new ArrayList<>();
        cmd.add(mvn);
        cmd.addAll(args);
        ProcessRunner.Result r = ProcessRunner.run(cmd, dir, timeoutSeconds);
        if (!r.started() || r.timedOut()) {
            return new Report(r.started(), r.timedOut(), r.exitCode(), r.output(), null, null, null, null,
                    List.of(), List.of(), commandLine());
        }
        int[] counts = new int[4];
        List<ValidationResult.TestFailure> failures = new ArrayList<>();
        boolean haveReports = parseSurefire(dir, counts, failures);
        List<ValidationResult.CompileError> errors = parseCompileErrors(r.output(), dir);
        return new Report(true, false, r.exitCode(), r.output(),
                haveReports ? counts[0] : Integer.valueOf(0), haveReports ? counts[1] : Integer.valueOf(0),
                haveReports ? counts[2] : Integer.valueOf(0), haveReports ? counts[3] : Integer.valueOf(0),
                errors, failures, commandLine());
    }

    // ------------------------------------------------------------------ classification

    private static final Pattern INFRA = Pattern.compile(
            "Could not resolve dependencies|Could not transfer artifact|Non-resolvable parent POM|"
                    + "Could not resolve (?:artifact|plugin)|or one of its dependencies could not be resolved|"
                    + "Connection (?:refused|reset)|UnknownHostException|Network is unreachable|"
                    + "Unable to locate the Javac Compiler|release version \\d+ not supported|"
                    + "No compiler is provided in this environment|Could not find artifact");

    /**
     * Maps a build report to a validation status:
     * PASSED / COMPILE_FAILED / TEST_FAILED / BUILD_FAILED / INSUFFICIENT / INFRA_FAILURE.
     * A zero exit code alone is not sufficient: tests must have executed and must not have been bypassed.
     */
    public static String classify(Report r) {
        return classify(r, true);
    }

    public static String classify(Report r, boolean requireTests) {
        if (!r.started() || r.timedOut()) return ValidationResult.INFRA_FAILURE;
        String out = r.output() == null ? "" : r.output();
        int executed = r.executed() == null ? 0 : r.executed();
        int skipped = r.skipped() == null ? 0 : r.skipped();
        int failed = r.failed() == null ? 0 : r.failed();
        int errored = r.errored() == null ? 0 : r.errored();
        if (r.exitCode() == 0) {
            if (requireTests && out.contains("Tests are skipped.")) return ValidationResult.INSUFFICIENT;
            if (requireTests && executed - skipped <= 0) return ValidationResult.INSUFFICIENT;
            if (failed + errored > 0) return ValidationResult.TEST_FAILED; // e.g. testFailureIgnore in the project
            return ValidationResult.PASSED;
        }
        if (!r.compileErrors().isEmpty() || out.contains("COMPILATION ERROR")) return ValidationResult.COMPILE_FAILED;
        if (failed + errored > 0) return ValidationResult.TEST_FAILED;
        if (INFRA.matcher(out).find()) return ValidationResult.INFRA_FAILURE;
        return ValidationResult.BUILD_FAILED;
    }

    // ------------------------------------------------------------------ parsing

    public static List<ValidationResult.CompileError> parseCompileErrors(String output, Path root) {
        List<ValidationResult.CompileError> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (output == null) return out;
        String[] lines = output.split("\n");
        String rootStr = root == null ? null : root.toAbsolutePath().normalize().toString();
        for (int i = 0; i < lines.length; i++) {
            Matcher m = COMPILE_ERROR.matcher(lines[i]);
            if (!m.find()) continue;
            String file = m.group(1);
            if (rootStr != null && file.startsWith(rootStr)) file = file.substring(rootStr.length()).replaceFirst("^[/\\\\]", "");
            file = file.replace('\\', '/');
            StringBuilder msg = new StringBuilder(m.group(4).trim());
            for (int j = i + 1; j < lines.length && j <= i + 3; j++) {
                Matcher d = DETAIL.matcher(lines[j]);
                if (!d.find() || COMPILE_ERROR.matcher(lines[j]).find()) break;
                msg.append(" | ").append(d.group(1).trim());
            }
            String key = file + ":" + m.group(2) + ":" + m.group(3) + ":" + msg;
            if (seen.add(key) && out.size() < 100) {
                out.add(new ValidationResult.CompileError(file, Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)), msg.toString()));
            }
        }
        return out;
    }

    /** Sums tests/failures/errors/skipped over all surefire and failsafe XML reports. Returns false if there are none. */
    static boolean parseSurefire(Path root, int[] counts, List<ValidationResult.TestFailure> failures) {
        List<Path> reports = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root)) {
            s.filter(p -> {
                String n = p.getFileName().toString();
                String path = p.toString().replace('\\', '/');
                return n.startsWith("TEST-") && n.endsWith(".xml")
                        && (path.contains("/target/surefire-reports/") || path.contains("/target/failsafe-reports/"));
            }).forEach(reports::add);
        } catch (IOException e) {
            return false;
        }
        if (reports.isEmpty()) return false;
        reports.sort(Path::compareTo);
        DocumentBuilder db;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            db = f.newDocumentBuilder();
        } catch (Exception e) {
            return false;
        }
        for (Path p : reports) {
            try {
                Document doc = db.parse(p.toFile());
                Element suite = doc.getDocumentElement();
                if (!"testsuite".equals(suite.getTagName())) continue;
                counts[0] += intAttr(suite, "tests");
                counts[1] += intAttr(suite, "failures");
                counts[2] += intAttr(suite, "errors");
                counts[3] += intAttr(suite, "skipped");
                NodeList cases = suite.getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength() && failures.size() < 50; i++) {
                    Element tc = (Element) cases.item(i);
                    Element bad = firstChild(tc, "failure");
                    if (bad == null) bad = firstChild(tc, "error");
                    if (bad == null) continue;
                    failures.add(new ValidationResult.TestFailure(tc.getAttribute("classname"), tc.getAttribute("name"),
                            Fs.truncate(bad.getAttribute("message"), 800),
                            Fs.truncate(bad.getTextContent() == null ? "" : bad.getTextContent().trim(), 1500)));
                }
            } catch (Exception e) {
                // unreadable report: ignore, counts stay conservative
            }
        }
        return true;
    }

    private static int intAttr(Element e, String name) {
        try {
            return Integer.parseInt(e.getAttribute(name).trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static Element firstChild(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element el && el.getTagName().equals(tag)) return el;
        }
        return null;
    }
}

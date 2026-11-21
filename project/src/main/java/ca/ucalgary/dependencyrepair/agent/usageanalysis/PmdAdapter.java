package ca.ucalgary.dependencyrepair.agent.usageanalysis;

import ca.ucalgary.dependencyrepair.common.MavenCentral;
import ca.ucalgary.dependencyrepair.common.ProcessRunner;
import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.bootstrap.AppConfig;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.SourceFile;
import ca.ucalgary.dependencyrepair.messages.UsageRecord;
import ca.ucalgary.dependencyrepair.messages.UsageResult;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PMD adapter (port of SAFE's {@code find_usages_file_path/pmd/run_pmd.py}). PMD runs an XPath rule that flags
 * {@code ImportDeclaration}s of the dependency's packages across the project's Java files. The flagged files are then
 * read to extract type / constructor / member / static-member references through the imported names
 * ({@link ImportScanner}), and the file contents plus build files are returned as usage context.
 * <p>
 * {@code pmd.mode}: {@code pmd} (PMD required), {@code builtin} (never run PMD), {@code auto} (PMD when installed,
 * otherwise the built-in import scan; the tool actually used is reported in {@link UsageResult#tool()}).
 */
public final class PmdAdapter implements UsageTool {
    private static final String RULESET = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ruleset name="FindPackageUsage"
                xmlns="http://pmd.sourceforge.net/ruleset/2.0.0"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://pmd.sourceforge.net/ruleset/2.0.0 https://pmd.sourceforge.io/ruleset_2_0_0.xsd">
              <description>Flags import declarations that reference the updated dependency's packages.</description>
              <rule name="ImportsTargetPackage" language="java" message="Import references target package"
                    class="net.sourceforge.pmd.lang.rule.xpath.XPathRule">
                <description>Flags import declarations whose ImportedName starts with a target package prefix.</description>
                <priority>3</priority>
                <properties>
                  <property name="xpath">
                    <value>
            <![CDATA[
            //ImportDeclaration[%s]
            ]]>
                    </value>
                  </property>
                </properties>
              </rule>
            </ruleset>
            """;

    private final AppConfig cfg;
    private final MavenCentral central;
    private final String pmdBin;
    private final String mode;
    private final long timeoutSeconds;
    private final int maxFileChars;
    private final int maxTotalChars;
    private final int ctx;
    private final boolean failOnParseErrors;
    private final Map<String, List<String>> prefixCache = new LinkedHashMap<>();

    public PmdAdapter(AppConfig cfg, MavenCentral central) {
        this.cfg = cfg;
        this.central = central;
        this.pmdBin = cfg.getString("pmd.bin", "pmd");
        this.mode = cfg.getString("pmd.mode", "auto");
        this.timeoutSeconds = cfg.getInt("pmd.timeoutSeconds", 300);
        this.maxFileChars = cfg.getInt("usage.maxFileChars", 60000);
        this.maxTotalChars = cfg.getInt("usage.maxTotalChars", 400000);
        this.ctx = cfg.getInt("usage.snippetContextLines", 3);
        this.failOnParseErrors = cfg.getBool("usage.failOnParseErrors", true);
    }

    @Override
    public UsageResult analyze(Request req) throws ToolException {
        Path dir = req.projectDir();
        if (!Files.isDirectory(dir)) throw new ToolException("NO_WORKSPACE", "workspace not found: " + dir);

        List<String> prefixes = packagePrefixes(req.update());
        List<String> scope = req.files() == null ? List.of() : req.files();
        List<String> javaFiles = new ArrayList<>();
        if (scope.isEmpty()) {
            for (String f : Fs.listFiles(dir)) if (f.endsWith(".java")) javaFiles.add(f);
        } else {
            for (String f : scope) {
                String n = f.replace('\\', '/');
                if (n.endsWith(".java") && Files.isRegularFile(dir.resolve(n))) javaFiles.add(n);
            }
        }

        List<String> uncertain = new ArrayList<>();
        String tool;
        Map<String, Set<Integer>> flagged; // file -> import lines flagged by PMD
        String failure = null;

        boolean usePmd = !mode.equals("builtin");
        if (usePmd && mode.equals("auto") && !pmdAvailable()) {
            usePmd = false;
            uncertain.add("PMD executable '" + pmdBin + "' not available: built-in import scan was used instead");
        }
        if (usePmd) {
            tool = "pmd";
            try {
                flagged = runPmd(dir, javaFiles, prefixes, uncertain);
            } catch (ToolException e) {
                if (e.code.equals("PARSE_ERRORS")) {
                    failure = e.getMessage();
                    flagged = new LinkedHashMap<>();
                } else {
                    throw e;
                }
            }
        } else {
            tool = "builtin-import-scan";
            flagged = new LinkedHashMap<>();
            for (String f : javaFiles) {
                String text = Fs.readString(dir.resolve(f));
                if (!text.contains("import")) continue;
                Set<Integer> lines = new LinkedHashSet<>();
                for (ImportScanner.ImportInfo i : ImportScanner.imports(text, prefixes)) lines.add(i.line());
                if (!lines.isEmpty()) flagged.put(f, lines);
            }
        }

        List<UsageRecord> usages = new ArrayList<>();
        List<SourceFile> files = new ArrayList<>();
        int total = 0;
        for (String f : new ArrayList<>(flagged.keySet()).stream().sorted().toList()) {
            String text = Fs.readString(dir.resolve(f));
            List<ImportScanner.ImportInfo> imps = ImportScanner.imports(text, prefixes);
            usages.addAll(ImportScanner.importRecords(f, text, imps, ctx));
            usages.addAll(ImportScanner.references(f, text, imps, req.symbols() == null ? List.of() : req.symbols(), ctx, uncertain));
            if (total + Math.min(text.length(), maxFileChars) > maxTotalChars) {
                uncertain.add(f + ": file content omitted (evidence size limit); only snippets are available");
                continue;
            }
            boolean trunc = text.length() > maxFileChars;
            files.add(new SourceFile(f, trunc ? text.substring(0, maxFileChars) : text, trunc));
            total += Math.min(text.length(), maxFileChars);
        }

        // Explicit symbols in files that do not import the dependency are uncertain by construction.
        if (req.symbols() != null && !req.symbols().isEmpty() && !scope.isEmpty()) {
            for (String f : javaFiles) {
                if (flagged.containsKey(f)) continue;
                String text = Fs.readString(dir.resolve(f));
                usages.addAll(ImportScanner.references(f, text, List.of(), req.symbols(), ctx, uncertain));
                if (usages.stream().anyMatch(u -> u.file().equals(f)) && files.stream().noneMatch(sf -> sf.path().equals(f))
                        && total + Math.min(text.length(), maxFileChars) <= maxTotalChars) {
                    boolean trunc = text.length() > maxFileChars;
                    files.add(new SourceFile(f, trunc ? text.substring(0, maxFileChars) : text, trunc));
                    total += Math.min(text.length(), maxFileChars);
                }
            }
        }

        List<SourceFile> config = new ArrayList<>();
        for (String f : Fs.listFiles(dir)) {
            if (f.equals("pom.xml") || f.endsWith("/pom.xml")) {
                String text = Fs.readString(dir.resolve(f));
                config.add(new SourceFile(f, Fs.truncate(text, maxFileChars), text.length() > maxFileChars));
            }
        }

        String status = failure == null ? UsageResult.COMPLETE : UsageResult.INCOMPLETE;
        return new UsageResult(status, req.revision(), prefixes, usages, files, config, uncertain, failure, scope, tool);
    }

    // ------------------------------------------------------------------ packages

    private synchronized List<String> packagePrefixes(DependencyUpdate u) {
        String key = u.coordinates() + ":" + u.currentVersion();
        List<String> cached = prefixCache.get(key);
        if (cached != null) return cached;
        List<String> result = List.of(u.groupId());
        for (String version : new String[]{u.currentVersion(), u.targetVersion()}) {
            try {
                Path jar = central.ensureJar(u.groupId(), u.artifactId(), version);
                result = PackagePrefixResolver.resolve(PackagePrefixResolver.packagesInJar(jar), u.groupId());
                break;
            } catch (ToolException | IOException e) {
                // try the next version, finally fall back to the groupId
            }
        }
        prefixCache.put(key, result);
        return result;
    }

    // ------------------------------------------------------------------ PMD

    private boolean pmdAvailable() {
        return ProcessRunner.run(List.of(pmdBin, "--version"), null, 60).ok();
    }

    static String xpathCondition(List<String> prefixes) {
        List<String> clauses = new ArrayList<>();
        for (String p : prefixes) {
            String q = p.replace("'", "");
            clauses.add("@ImportedName = '" + q + "' or starts-with(@ImportedName, '" + q + ".')");
        }
        return String.join(" or ", clauses);
    }

    private Map<String, Set<Integer>> runPmd(Path dir, List<String> javaFiles, List<String> prefixes, List<String> uncertain)
            throws ToolException {
        Map<String, Set<Integer>> flagged = new LinkedHashMap<>();
        if (javaFiles.isEmpty()) return flagged;
        Path tmp;
        try {
            tmp = Files.createTempDirectory("pmd_run_");
        } catch (IOException e) {
            throw new ToolException("WORKDIR_ERROR", "cannot create PMD work directory", e);
        }
        try {
            Path ruleset = tmp.resolve("ruleset.xml");
            Fs.writeString(ruleset, RULESET.formatted(xpathCondition(prefixes)));
            Path list = tmp.resolve("files.txt");
            List<String> abs = new ArrayList<>();
            for (String f : javaFiles) abs.add(dir.resolve(f).toString());
            Fs.writeString(list, String.join("\n", abs) + "\n");
            Path report = tmp.resolve("report.json");

            ProcessRunner.Result r = ProcessRunner.run(List.of(pmdBin, "check", "--file-list", list.toString(), "-R",
                    ruleset.toString(), "-f", "json", "-r", report.toString(), "--no-fail-on-violation", "--no-cache"),
                    dir, timeoutSeconds);
            if (!r.started()) throw new ToolException("TOOL_MISSING", r.output());
            if (r.timedOut()) throw new ToolException("TIMEOUT", "PMD timed out after " + timeoutSeconds + "s");
            if (!Files.isRegularFile(report)) {
                throw new ToolException("TOOL_FAILED", "PMD produced no report (exit " + r.exitCode() + "): "
                        + Fs.tail(r.output(), 15));
            }
            Map<String, Object> json;
            try {
                json = Json.parseObject(Fs.readString(report));
            } catch (Json.JsonException e) {
                throw new ToolException("TOOL_FAILED", "unreadable PMD report: " + e.getMessage());
            }
            for (Map<String, Object> f : Json.objList(json, "files")) {
                String file = relativize(dir, Json.str(f, "filename", ""));
                for (Map<String, Object> v : Json.objList(f, "violations")) {
                    flagged.computeIfAbsent(file, k -> new LinkedHashSet<>()).add(Json.integer(v, "beginline", 0));
                }
            }
            List<String> parseErrors = new ArrayList<>();
            for (Map<String, Object> e : Json.objList(json, "processingErrors")) {
                parseErrors.add(relativize(dir, Json.str(e, "filename", "?")) + ": " + Json.str(e, "message", "processing error"));
            }
            if (!parseErrors.isEmpty()) {
                uncertain.addAll(parseErrors);
                if (failOnParseErrors) {
                    throw new ToolException("PARSE_ERRORS", "PMD could not parse " + parseErrors.size()
                            + " file(s); usage evidence is incomplete: " + String.join("; ", parseErrors.subList(0, Math.min(3, parseErrors.size()))));
                }
            }
            return flagged;
        } finally {
            Fs.deleteTree(tmp);
        }
    }

    private static String relativize(Path dir, String filename) {
        try {
            Path p = Path.of(filename);
            if (p.isAbsolute()) return dir.toAbsolutePath().normalize().relativize(p.normalize()).toString().replace('\\', '/');
        } catch (RuntimeException ignored) {
            // fall through
        }
        return filename.replace('\\', '/');
    }
}

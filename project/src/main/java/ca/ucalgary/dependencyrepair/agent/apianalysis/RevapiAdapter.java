package ca.ucalgary.dependencyrepair.agent.apianalysis;

import ca.ucalgary.dependencyrepair.common.MavenCentral;
import ca.ucalgary.dependencyrepair.common.ProcessRunner;
import ca.ucalgary.dependencyrepair.common.ToolException;
import ca.ucalgary.dependencyrepair.bootstrap.AppConfig;
import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.ApiChange;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Revapi adapter (port of SAFE's {@code java/revapi/run_revapi.py} + {@code reduce_api_diff.py}).
 * Steps: fetch both JARs (and POMs, so the library's own classpath resolves) from Maven Central into a cache,
 * install them into an isolated local Maven repository, run {@code revapi:check} through a generated POM with the
 * JSON reporter, normalise the report and keep the source-breaking differences, most severe first.
 */
public final class RevapiAdapter implements ApiDiffTool {
    private final MavenCentral central;
    private final String mvn;
    private final Path revapiRepo;
    private final long timeoutSeconds;
    private final String pluginVersion;
    private final String javaVersion;
    private final String reporterVersion;

    public RevapiAdapter(AppConfig cfg, MavenCentral central) {
        this.central = central;
        this.mvn = cfg.getString("maven.cmd", "mvn");
        this.revapiRepo = cfg.getPath("revapi.localRepo", "executions/revapi-m2");
        this.timeoutSeconds = cfg.getInt("revapi.timeoutSeconds", 600);
        this.pluginVersion = cfg.getString("revapi.plugin.version", "0.15.1");
        this.javaVersion = cfg.getString("revapi.java.version", "0.28.4");
        this.reporterVersion = cfg.getString("revapi.reporterJson.version", "0.5.1");
    }

    private String toolVersions() {
        return "revapi-maven-plugin " + pluginVersion + ", revapi-java " + javaVersion + ", revapi-reporter-json "
                + reporterVersion;
    }

    @Override
    public ApiAnalysisResult analyze(DependencyUpdate u) throws ToolException {
        Path oldJar = central.ensureJar(u.groupId(), u.artifactId(), u.currentVersion());
        Path newJar = central.ensureJar(u.groupId(), u.artifactId(), u.targetVersion());

        Path work;
        try {
            Files.createDirectories(revapiRepo);
            work = Files.createTempDirectory("revapi_run_");
        } catch (IOException e) {
            throw new ToolException("WORKDIR_ERROR", "cannot create Revapi work directory: " + e.getMessage(), e);
        }
        try {
            install(u, oldJar, u.currentVersion(), work);
            install(u, newJar, u.targetVersion(), work);

            Path report = work.resolve("revapi_report.json");
            Path pom = work.resolve("pom.xml");
            Fs.writeString(pom, pomXml(u, report));
            List<String> cmd = List.of(mvn, "--batch-mode", "-f", pom.toString(), "-Dmaven.repo.local=" + revapiRepo,
                    "revapi:check", "-Drevapi.failBuildOnProblemsFound=false");
            ProcessRunner.Result r = ProcessRunner.run(cmd, work, timeoutSeconds);
            if (!r.started()) throw new ToolException("TOOL_MISSING", r.output());
            if (r.timedOut()) throw new ToolException("TIMEOUT", "Revapi timed out after " + timeoutSeconds + "s");

            List<ApiChange> all;
            if (!Files.isRegularFile(report)) {
                if (r.output().contains("BUILD SUCCESS")) {
                    all = new ArrayList<>(); // Revapi found nothing to report
                } else {
                    throw new ToolException("TOOL_FAILED", "Revapi failed (exit " + r.exitCode() + "): "
                            + Fs.tail(r.output(), 25));
                }
            } else {
                all = parseReport(Fs.readString(report));
            }
            return reduce(u, all, oldJar, newJar);
        } finally {
            Fs.deleteTree(work);
        }
    }

    private void install(DependencyUpdate u, Path jar, String version, Path work) throws ToolException {
        List<String> base = new ArrayList<>(List.of(mvn, "--batch-mode", "-Dmaven.repo.local=" + revapiRepo,
                "org.apache.maven.plugins:maven-install-plugin:3.1.2:install-file", "-Dfile=" + jar,
                "-DgroupId=" + u.groupId(), "-DartifactId=" + u.artifactId(), "-Dversion=" + version,
                "-Dpackaging=jar"));
        List<String> withPom = new ArrayList<>(base);
        try {
            withPom.add("-DpomFile=" + central.ensurePom(u.groupId(), u.artifactId(), version));
        } catch (ToolException e) {
            withPom = null; // no POM available: install with a generated minimal POM (no transitive classpath)
        }
        ProcessRunner.Result r = null;
        if (withPom != null) r = ProcessRunner.run(withPom, work, timeoutSeconds);
        if (r == null || !r.ok()) {
            r = ProcessRunner.run(base, work, timeoutSeconds);
        }
        if (!r.started()) throw new ToolException("TOOL_MISSING", r.output());
        if (!r.ok()) {
            throw new ToolException("INSTALL_FAILED", "could not install " + u.coordinates() + ":" + version
                    + " into the isolated repository: " + Fs.tail(r.output(), 15));
        }
    }

    private String pomXml(DependencyUpdate u, Path report) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>mas.analysis</groupId>
                  <artifactId>revapi-runner</artifactId>
                  <version>1.0.0</version>
                  <packaging>jar</packaging>
                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.revapi</groupId>
                        <artifactId>revapi-maven-plugin</artifactId>
                        <version>%s</version>
                        <dependencies>
                          <dependency><groupId>org.revapi</groupId><artifactId>revapi-java</artifactId><version>%s</version></dependency>
                          <dependency><groupId>org.revapi</groupId><artifactId>revapi-reporter-json</artifactId><version>%s</version></dependency>
                        </dependencies>
                        <configuration>
                          <oldArtifacts><artifact>%s:%s:%s</artifact></oldArtifacts>
                          <newArtifacts><artifact>%s:%s:%s</artifact></newArtifacts>
                          <analysisConfiguration>
                            <revapi.reporter.json>
                              <output>%s</output>
                              <minSeverity>EQUIVALENT</minSeverity>
                            </revapi.reporter.json>
                          </analysisConfiguration>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(pluginVersion, javaVersion, reporterVersion,
                u.groupId(), u.artifactId(), u.currentVersion(), u.groupId(), u.artifactId(), u.targetVersion(),
                report.toString());
    }

    /** Parses Revapi's JSON reporter output (a JSON array, or one JSON object per line). */
    public static List<ApiChange> parseReport(String text) {
        List<ApiChange> out = new ArrayList<>();
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return out;
        List<Map<String, Object>> items = new ArrayList<>();
        try {
            Object parsed = Json.parse(t);
            if (parsed instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map) {
                        @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
                        items.add(m);
                    }
                }
            } else if (parsed instanceof Map) {
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) parsed;
                items.add(m);
            }
        } catch (Json.JsonException e) {
            for (String line : t.split("\n")) {
                String l = line.trim();
                if (l.isEmpty()) continue;
                try {
                    items.add(Json.parseObject(l));
                } catch (Json.JsonException ignored) {
                    // skip garbage lines
                }
            }
        }
        for (Map<String, Object> item : items) {
            String binary = "", source = "", semantic = "";
            Object cls = item.get("classification");
            if (cls instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> cm) {
                        String compat = String.valueOf(cm.get("compatibility"));
                        String sev = String.valueOf(cm.get("severity"));
                        switch (compat) {
                            case "BINARY" -> binary = sev;
                            case "SOURCE" -> source = sev;
                            case "SEMANTIC" -> semantic = sev;
                            default -> { /* other kinds (OTHER) ignored */ }
                        }
                    }
                }
            } else if (cls instanceof Map<?, ?> cm) {
                binary = cm.get("BINARY") == null ? "" : String.valueOf(cm.get("BINARY"));
                source = cm.get("SOURCE") == null ? "" : String.valueOf(cm.get("SOURCE"));
                semantic = cm.get("SEMANTIC") == null ? "" : String.valueOf(cm.get("SEMANTIC"));
            }
            Object oldV = item.get("old");
            Object newV = item.get("new");
            out.add(new ApiChange(Json.str(item, "code", ""), binary, source, semantic, elementName(oldV),
                    elementName(newV), elementType(oldV, newV), Json.str(item, "description", "")));
        }
        return out;
    }

    private static String elementName(Object v) {
        if (v == null) return "";
        if (v instanceof Map<?, ?> m) {
            Object n = m.get("name");
            return n == null ? String.valueOf(m) : String.valueOf(n);
        }
        return String.valueOf(v);
    }

    private static String elementType(Object oldV, Object newV) {
        for (Object v : new Object[]{oldV, newV}) {
            if (v instanceof Map<?, ?> m && m.get("type") != null) return String.valueOf(m.get("type"));
            if (v instanceof String s && !s.isEmpty()) return s.split(" ")[0];
        }
        return "";
    }

    private static int rank(String severity) {
        return switch (severity == null ? "" : severity) {
            case "BREAKING" -> 0;
            case "POTENTIALLY_BREAKING" -> 1;
            case "NON_BREAKING" -> 2;
            case "EQUIVALENT" -> 3;
            default -> 4;
        };
    }

    /** Keeps source-breaking entries only (like SAFE's reduce step), sorted most severe first. */
    ApiAnalysisResult reduce(DependencyUpdate u, List<ApiChange> all, Path oldJar, Path newJar) {
        List<ApiChange> kept = new ArrayList<>();
        for (ApiChange c : all) if (c.isSourceBreaking()) kept.add(c);
        kept.sort(Comparator.<ApiChange>comparingInt(c -> rank(c.binarySeverity()))
                .thenComparingInt(c -> rank(c.sourceSeverity())));
        return new ApiAnalysisResult(ApiAnalysisResult.COMPLETE, u, all.size(), all.size() - kept.size(), kept,
                oldJar.toString(), newJar.toString(), toolVersions());
    }

    /** Test hook: runs only the reduction step. */
    public static ApiAnalysisResult reduceForTest(DependencyUpdate u, List<ApiChange> all) {
        RevapiAdapter a = new RevapiAdapter(new AppConfig(), new MavenCentral("https://repo1.maven.org/maven2", Path.of("x")));
        return a.reduce(u, all, Path.of("old.jar"), Path.of("new.jar"));
    }
}

package ca.ucalgary.dependencyrepair.common;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

/** Access to the Maven repository (Central by default): downloads library JARs into a local cache. */
public final class MavenCentral {
    private final String baseUrl;
    private final Path cacheDir;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    public MavenCentral(String baseUrl, Path cacheDir) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.cacheDir = cacheDir;
    }

    public String jarUrl(String groupId, String artifactId, String version) {
        return url(groupId, artifactId, version, "jar");
    }

    private String url(String groupId, String artifactId, String version, String ext) {
        return baseUrl + "/" + groupId.replace('.', '/') + "/" + artifactId + "/" + version + "/" + artifactId + "-"
                + version + "." + ext;
    }

    public Path cachedJar(String groupId, String artifactId, String version) {
        return cacheDir.resolve(groupId + "_" + artifactId + "_" + version + ".jar");
    }

    /** Returns the cached JAR, downloading it first when missing. */
    public Path ensureJar(String groupId, String artifactId, String version) throws ToolException {
        return ensure(groupId, artifactId, version, "jar");
    }

    /** Returns the cached POM (needed to resolve the library's own transitive classpath), downloading it when missing. */
    public Path ensurePom(String groupId, String artifactId, String version) throws ToolException {
        return ensure(groupId, artifactId, version, "pom");
    }

    /** One lock per cache file: API and usage analysis run concurrently and may need the same artifact. */
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

    private Path ensure(String groupId, String artifactId, String version, String ext) throws ToolException {
        Path dest = cacheDir.resolve(groupId + "_" + artifactId + "_" + version + "." + ext);
        synchronized (LOCKS.computeIfAbsent(dest.toAbsolutePath().toString(), k -> new Object())) {
            return download(groupId, artifactId, version, ext, dest);
        }
    }

    private Path download(String groupId, String artifactId, String version, String ext, Path dest) throws ToolException {
        try {
            if (Files.isRegularFile(dest) && Files.size(dest) > 0) return dest;
            Files.createDirectories(cacheDir);
        } catch (IOException e) {
            throw new ToolException("CACHE_ERROR", "cannot prepare jar cache " + cacheDir + ": " + e.getMessage(), e);
        }
        String url = url(groupId, artifactId, version, ext);
        Path tmp = dest.resolveSibling(dest.getFileName() + "." + Long.toHexString(System.nanoTime()) + ".part");
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(120))
                    .header("User-Agent", "dependency-update-mas/1.0").GET().build();
            HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() == 404) {
                throw new ToolException("ARTIFACT_NOT_FOUND", "artifact JAR not found in the Maven repository: " + url);
            }
            if (resp.statusCode() / 100 != 2) {
                throw new ToolException("ARTIFACT_UNAVAILABLE", "HTTP " + resp.statusCode() + " for " + url);
            }
            try (InputStream in = resp.body()) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (ext.equals("jar")) {
                byte[] magic = new byte[2];
                try (InputStream in = Files.newInputStream(tmp)) {
                    if (in.read(magic) != 2 || magic[0] != 'P' || magic[1] != 'K') {
                        Files.deleteIfExists(tmp);
                        throw new ToolException("ARTIFACT_INVALID", "downloaded file is not a valid JAR: " + url);
                    }
                }
            }
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
            return dest;
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // ignore
            }
            throw new ToolException("ARTIFACT_UNAVAILABLE", "could not download " + url + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("INTERRUPTED", "download interrupted for " + url, e);
        }
    }
}

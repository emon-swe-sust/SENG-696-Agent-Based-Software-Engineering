package ca.ucalgary.dependencyrepair.agent.usageanalysis;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Determines the Java package prefix(es) a library publishes, from the classes inside its JAR (the groupId is often
 * not a package, e.g. com.google.code.gson -> com.google.gson). Idea ported from SAFE's resolve_package_prefix.py.
 */
public final class PackagePrefixResolver {
    private PackagePrefixResolver() {}

    private static final double DOMINANT_SHARE = 0.6;

    /** Packages that contain classes of the JAR, e.g. [com.google.gson, com.google.gson.stream]. */
    public static List<String> packagesInJar(Path jar) throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (!n.endsWith(".class") || n.startsWith("META-INF/") || n.equals("module-info.class")) continue;
                int slash = n.lastIndexOf('/');
                if (slash < 0) continue;
                counts.merge(n.substring(0, slash).replace('/', '.'), 1, Integer::sum);
            }
        }
        return new ArrayList<>(counts.keySet());
    }

    /**
     * Picks the prefix(es) used to find client imports: the longest common package prefix when the JAR has a
     * single root; otherwise the dominant buckets (grouped by the first groupId-depth segments). Falls back to the
     * groupId when nothing can be derived.
     */
    public static List<String> resolve(List<String> packages, String groupId) {
        if (packages.isEmpty()) return List.of(groupId);
        List<String[]> parts = new ArrayList<>();
        for (String p : packages) parts.add(p.split("\\."));

        String[] common = parts.get(0);
        for (String[] p : parts) {
            int i = 0;
            while (i < common.length && i < p.length && common[i].equals(p[i])) i++;
            common = Arrays.copyOf(common, i);
            if (common.length == 0) break;
        }
        if (common.length >= 2) return List.of(String.join(".", common));

        int depth = Math.max(2, groupId.split("\\.").length);
        Map<String, Integer> buckets = new LinkedHashMap<>();
        for (String[] p : parts) {
            int d = Math.min(depth, p.length);
            buckets.merge(String.join(".", Arrays.copyOf(p, d)), 1, Integer::sum);
        }
        int total = parts.size();
        List<String> chosen = new ArrayList<>();
        String best = null;
        int bestCount = -1;
        for (Map.Entry<String, Integer> e : buckets.entrySet()) {
            if (e.getValue() > bestCount) {
                best = e.getKey();
                bestCount = e.getValue();
            }
            if (e.getValue() >= total * 0.1) chosen.add(e.getKey());
        }
        if (best != null && bestCount >= total * DOMINANT_SHARE) return List.of(best);
        return chosen.isEmpty() ? List.of(groupId) : chosen;
    }
}

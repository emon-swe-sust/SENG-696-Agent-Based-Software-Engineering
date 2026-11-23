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

    /** One entry per class file: the package it is in (duplicates kept, they are the weights), e.g. [com.google.gson, com.google.gson, ...]. */
    public static List<String> packagesInJar(Path jar) throws IOException {
        List<String> out = new ArrayList<>();
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (!n.endsWith(".class") || n.startsWith("META-INF/") || n.equals("module-info.class")) continue;
                int slash = n.lastIndexOf('/');
                if (slash < 0) continue;
                out.add(n.substring(0, slash).replace('/', '.'));
            }
        }
        return out;
    }

    /**
     * Same algorithm as SAFE's resolve_package_prefix.py. Classes are bucketed by the first N package segments
     * (N = number of groupId segments). If the biggest bucket holds at least 60% of the classes, its longest common
     * package prefix is the answer; otherwise every bucket contributes its common prefix (biggest first).
     * Falls back to the groupId when the JAR has no classes. Entries that are sub-packages of another entry are dropped
     * because a prefix match already covers them.
     */
    public static List<String> resolve(List<String> packages, String groupId) {
        if (packages.isEmpty()) return List.of(groupId);
        List<String[]> tuples = new ArrayList<>();
        for (String p : packages) tuples.add(p.split("\\."));
        int n = Math.max(groupId.split("\\.").length, 1);

        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, List<String[]>> members = new LinkedHashMap<>();
        for (String[] p : tuples) {
            String bucket = String.join(".", Arrays.copyOf(p, Math.min(n, p.length)));
            counts.merge(bucket, 1, Integer::sum);
            members.computeIfAbsent(bucket, k -> new ArrayList<>()).add(p);
        }
        List<Map.Entry<String, Integer>> ranked = new ArrayList<>(counts.entrySet());
        ranked.sort((x, y) -> Integer.compare(y.getValue(), x.getValue())); // stable: ties keep first-seen order
        double total = tuples.size();
        if (ranked.get(0).getValue() / total >= DOMINANT_SHARE) {
            return List.of(commonPrefix(members.get(ranked.get(0).getKey()), ranked.get(0).getKey()));
        }
        List<String> all = new ArrayList<>();
        for (Map.Entry<String, Integer> e : ranked) {
            String pkg = commonPrefix(members.get(e.getKey()), e.getKey());
            if (!all.contains(pkg)) all.add(pkg);
        }
        List<String> result = new ArrayList<>();
        for (String p : all) {
            boolean covered = false;
            for (String q : all) if (!q.equals(p) && p.startsWith(q + ".")) covered = true;
            if (!covered) result.add(p);
        }
        return result.isEmpty() ? List.of(groupId) : result;
    }

    private static String commonPrefix(List<String[]> tuples, String bucket) {
        String[] common = tuples.get(0);
        for (String[] p : tuples) {
            int i = 0;
            while (i < common.length && i < p.length && common[i].equals(p[i])) i++;
            common = Arrays.copyOf(common, i);
            if (common.length == 0) break;
        }
        return common.length == 0 ? bucket : String.join(".", common);
    }
}

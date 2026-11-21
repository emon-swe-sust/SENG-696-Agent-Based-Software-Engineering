package ca.ucalgary.dependencyrepair.agent.orchestrator;

import ca.ucalgary.dependencyrepair.util.Fs;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text-based reader/editor for Maven {@code pom.xml} files (formatting and comments are preserved).
 * Finds declarations of one dependency (literal version, {@code ${property}} version or managed elsewhere) and
 * rewrites the version. Works on in-memory contents so a patch can be evaluated before it is written.
 */
public final class PomInspector {
    private PomInspector() {}

    private static final Pattern DEP_BLOCK = Pattern.compile("(?s)<dependency>(.*?)</dependency>");
    private static final Pattern EXCLUSIONS = Pattern.compile("(?s)<exclusions>.*?</exclusions>");
    private static final Pattern GROUP = Pattern.compile("<groupId>\\s*([^<]*?)\\s*</groupId>");
    private static final Pattern ARTIFACT = Pattern.compile("<artifactId>\\s*([^<]*?)\\s*</artifactId>");
    private static final Pattern VERSION = Pattern.compile("<version>\\s*([^<]*?)\\s*</version>");
    private static final Pattern PROPERTIES = Pattern.compile("(?s)<properties>(.*?)</properties>");
    private static final Pattern PROP = Pattern.compile("<([A-Za-z0-9_.\\-]+)>([^<]*)</\\1>");
    private static final Pattern PROP_REF = Pattern.compile("^\\$\\{([^}]+)}$");

    /** One declaration of the dependency. kind = LITERAL | PROPERTY | MANAGED (no version tag). */
    public record Declaration(String pom, String kind, String rawVersion, String resolvedVersion, String propertyName) {}

    /** Loads all pom.xml files below root (relative path -> content). */
    public static Map<String, String> loadPoms(Path root) {
        Map<String, String> poms = new LinkedHashMap<>();
        for (String rel : Fs.listFiles(root)) {
            if (rel.equals("pom.xml") || rel.endsWith("/pom.xml")) poms.put(rel, Fs.readString(root.resolve(rel)));
        }
        return poms;
    }

    public static Map<String, String> collectProperties(Map<String, String> poms) {
        Map<String, String> props = new LinkedHashMap<>();
        for (String text : poms.values()) {
            Matcher pm = PROPERTIES.matcher(text);
            while (pm.find()) {
                Matcher p = PROP.matcher(pm.group(1));
                while (p.find()) props.putIfAbsent(p.group(1), p.group(2).trim());
            }
        }
        return props;
    }

    public static List<Declaration> find(Map<String, String> poms, String groupId, String artifactId) {
        Map<String, String> props = collectProperties(poms);
        List<Declaration> out = new ArrayList<>();
        for (Map.Entry<String, String> e : poms.entrySet()) {
            Matcher b = DEP_BLOCK.matcher(e.getValue());
            while (b.find()) {
                String body = EXCLUSIONS.matcher(b.group(1)).replaceAll("");
                if (!matches(body, groupId, artifactId)) continue;
                Matcher v = VERSION.matcher(body);
                if (!v.find()) {
                    out.add(new Declaration(e.getKey(), "MANAGED", null, null, null));
                    continue;
                }
                String raw = v.group(1);
                Matcher ref = PROP_REF.matcher(raw);
                if (ref.matches()) {
                    String resolved = props.get(ref.group(1));
                    out.add(new Declaration(e.getKey(), "PROPERTY", raw, resolved, ref.group(1)));
                } else {
                    out.add(new Declaration(e.getKey(), "LITERAL", raw, raw, null));
                }
            }
        }
        return out;
    }

    public static List<Declaration> find(Path root, String groupId, String artifactId) {
        return find(loadPoms(root), groupId, artifactId);
    }

    private static boolean matches(String body, String groupId, String artifactId) {
        Matcher g = GROUP.matcher(body);
        Matcher a = ARTIFACT.matcher(body);
        return g.find() && a.find() && g.group(1).equals(groupId) && a.group(1).equals(artifactId);
    }

    /**
     * Rewrites every declaration whose resolved version equals {@code from} to {@code to}, in memory.
     * Returns the changed pom contents (relative path -> new text). Throws if nothing could be changed.
     */
    public static Map<String, String> rewriteVersion(Map<String, String> poms, String groupId, String artifactId,
                                                     String from, String to) {
        Map<String, String> props = collectProperties(poms);
        Map<String, String> changed = new LinkedHashMap<>();
        List<String> propsToUpdate = new ArrayList<>();

        for (Map.Entry<String, String> e : poms.entrySet()) {
            String text = e.getValue();
            Matcher b = DEP_BLOCK.matcher(text);
            StringBuilder sb = new StringBuilder();
            boolean any = false;
            while (b.find()) {
                String block = b.group(0);
                String body = EXCLUSIONS.matcher(b.group(1)).replaceAll("");
                String replacement = block;
                if (matches(body, groupId, artifactId)) {
                    // blank out the exclusions section (same length) so offsets stay valid and an
                    // exclusion's <version> can never be mistaken for the dependency's own version
                    String noExcl = EXCLUSIONS.matcher(block).replaceAll(m -> " ".repeat(m.group().length()));
                    Matcher vv = VERSION.matcher(noExcl);
                    if (vv.find()) {
                        String raw = vv.group(1);
                        Matcher ref = PROP_REF.matcher(raw);
                        if (ref.matches()) {
                            if (from.equals(props.get(ref.group(1)))) propsToUpdate.add(ref.group(1));
                        } else if (raw.equals(from)) {
                            replacement = block.substring(0, vv.start(1)) + to + block.substring(vv.end(1));
                            any = true;
                        }
                    }
                }
                b.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            b.appendTail(sb);
            if (any) changed.put(e.getKey(), sb.toString());
        }

        for (String prop : propsToUpdate) {
            for (Map.Entry<String, String> e : poms.entrySet()) {
                String text = changed.getOrDefault(e.getKey(), e.getValue());
                Pattern p = Pattern.compile("(<" + Pattern.quote(prop) + ">\\s*)" + Pattern.quote(from) + "(\\s*</"
                        + Pattern.quote(prop) + ">)");
                Matcher m = p.matcher(text);
                if (m.find()) {
                    changed.put(e.getKey(), m.replaceAll("$1" + Matcher.quoteReplacement(to) + "$2"));
                }
            }
        }

        if (changed.isEmpty()) {
            throw new IllegalStateException("No declaration of " + groupId + ":" + artifactId + " with version "
                    + from + " could be rewritten (version may be managed by a BOM or parent outside the project)");
        }
        return changed;
    }
}

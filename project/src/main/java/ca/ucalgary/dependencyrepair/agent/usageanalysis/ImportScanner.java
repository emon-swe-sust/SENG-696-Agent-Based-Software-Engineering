package ca.ucalgary.dependencyrepair.agent.usageanalysis;

import ca.ucalgary.dependencyrepair.messages.UsageRecord;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Source-level helper used with PMD: parses import declarations that belong to the dependency packages and
 * extracts the references (type, constructor, member access, static member) made through the imported names,
 * plus optional explicit symbols that are reported as uncertain because they cannot be attributed by text alone.
 */
final class ImportScanner {
    private ImportScanner() {}

    private static final Pattern IMPORT =
            Pattern.compile("^\\s*import\\s+(static\\s+)?([\\w.]+?)(\\.\\*)?\\s*;");
    private static final int MAX_USAGES_PER_FILE = 200;

    record ImportInfo(int line, String name, boolean isStatic, boolean wildcard) {
        String simpleName() {
            int i = name.lastIndexOf('.');
            return i < 0 ? name : name.substring(i + 1);
        }
    }

    static boolean inPackages(String name, List<String> prefixes) {
        for (String p : prefixes) {
            if (name.equals(p) || name.startsWith(p + ".")) return true;
        }
        return false;
    }

    static List<ImportInfo> imports(String text, List<String> prefixes) {
        List<ImportInfo> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = IMPORT.matcher(lines[i]);
            if (!m.find()) continue;
            boolean wildcard = m.group(3) != null;
            String name = m.group(2);
            if (inPackages(name, prefixes) || (wildcard && inPackages(name + ".x", prefixes))) {
                out.add(new ImportInfo(i + 1, name, m.group(1) != null, wildcard));
            }
        }
        return out;
    }

    /** Blanks comments and string/char literals (keeping line structure) so identifiers inside them are ignored. */
    static String sanitize(String src) {
        StringBuilder sb = new StringBuilder(src.length());
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            char d = i + 1 < n ? src.charAt(i + 1) : '\0';
            if (c == '/' && d == '/') {
                while (i < n && src.charAt(i) != '\n') { sb.append(' '); i++; }
            } else if (c == '/' && d == '*') {
                sb.append("  ");
                i += 2;
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    sb.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) { sb.append("  "); i += 2; }
            } else if (c == '"' && src.startsWith("\"\"\"", i)) {
                sb.append("   ");
                i += 3;
                while (i < n && !src.startsWith("\"\"\"", i)) {
                    sb.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) { sb.append("   "); i += 3; }
            } else if (c == '"' || c == '\'') {
                char q = c;
                sb.append(' ');
                i++;
                while (i < n && src.charAt(i) != q && src.charAt(i) != '\n') {
                    if (src.charAt(i) == '\\' && i + 1 < n) { sb.append("  "); i += 2; continue; }
                    sb.append(' ');
                    i++;
                }
                if (i < n && src.charAt(i) == q) { sb.append(' '); i++; }
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** Import records only (used for the built-in fallback and to record the PMD-flagged lines). */
    static List<UsageRecord> importRecords(String relPath, String text, List<ImportInfo> imports, int ctx) {
        List<UsageRecord> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (ImportInfo imp : imports) {
            out.add(new UsageRecord(relPath, imp.line(), "import", imp.name() + (imp.wildcard() ? ".*" : ""),
                    snippet(lines, imp.line(), ctx), true));
        }
        return out;
    }

    /** References made through the imported simple names plus the explicit symbols. */
    static List<UsageRecord> references(String relPath, String text, List<ImportInfo> imports, List<String> symbols,
                                        int ctx, List<String> uncertainOut) {
        List<UsageRecord> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        String[] clean = sanitize(text).split("\n", -1);

        Set<String> typeNames = new LinkedHashSet<>();
        Set<String> staticNames = new LinkedHashSet<>();
        for (ImportInfo imp : imports) {
            if (imp.wildcard()) {
                uncertainOut.add(relPath + ": wildcard import of " + imp.name()
                        + (imp.isStatic() ? ".*" : ".*") + " - references through it cannot be attributed reliably");
            } else if (imp.isStatic()) {
                staticNames.add(imp.simpleName());
            } else {
                typeNames.add(imp.simpleName());
            }
        }

        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < clean.length && out.size() < MAX_USAGES_PER_FILE; i++) {
            String line = clean[i];
            if (IMPORT.matcher(line).find()) continue;
            for (String name : typeNames) {
                Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(line);
                if (!m.find()) continue;
                String kind;
                if (Pattern.compile("\\bnew\\s+" + Pattern.quote(name) + "\\s*[(<]").matcher(line).find()) kind = "constructor";
                else if (Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\.\\s*\\w").matcher(line).find()) kind = "member-access";
                else kind = "type";
                if (seen.add((i + 1) + "|" + name)) {
                    out.add(new UsageRecord(relPath, i + 1, kind, name, snippet(lines, i + 1, ctx), true));
                }
            }
            for (String name : staticNames) {
                Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\b\\s*(\\()?").matcher(line);
                if (!m.find()) continue;
                if (seen.add((i + 1) + "|" + name)) {
                    out.add(new UsageRecord(relPath, i + 1, m.group(1) != null ? "method" : "field", name,
                            snippet(lines, i + 1, ctx), true));
                }
            }
            for (String sym : symbols) {
                if (sym == null || sym.isBlank()) continue;
                if (typeNames.contains(sym) || staticNames.contains(sym)) continue;
                if (!Pattern.compile("\\b" + Pattern.quote(sym) + "\\b").matcher(line).find()) continue;
                if (seen.add((i + 1) + "|" + sym)) {
                    out.add(new UsageRecord(relPath, i + 1, "symbol", sym, snippet(lines, i + 1, ctx), false));
                }
            }
        }
        return out;
    }

    static String snippet(String[] lines, int line, int ctx) {
        int from = Math.max(1, line - ctx);
        int to = Math.min(lines.length, line + ctx);
        StringBuilder sb = new StringBuilder();
        for (int l = from; l <= to; l++) {
            sb.append(l == line ? "> " : "  ").append(l).append(": ").append(lines[l - 1]).append('\n');
        }
        return sb.toString().stripTrailing();
    }
}

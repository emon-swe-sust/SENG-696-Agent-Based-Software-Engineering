package ca.ucalgary.dependencyrepair.bootstrap;

import ca.ucalgary.dependencyrepair.util.Fs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Layered configuration: defaults from {@code application.properties} on the classpath, then an optional
 * properties file, then a project-local {@code .env} (KEY=VALUE), then system properties, then environment
 * variables. A key such as {@code repair.maxAttempts} is looked up as-is and as {@code REPAIR_MAXATTEMPTS}.
 */
public final class AppConfig {
    private final Properties props = new Properties();
    private final Map<String, String> dotenv = new HashMap<>();

    public AppConfig() {}

    public static AppConfig load(Path externalFile, Path dotenvFile) {
        AppConfig c = new AppConfig();
        try (InputStream in = AppConfig.class.getResourceAsStream("/application.properties")) {
            if (in != null) c.props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read application.properties", e);
        }
        if (externalFile != null && Files.isRegularFile(externalFile)) {
            try (InputStream in = Files.newInputStream(externalFile)) {
                c.props.load(in);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read " + externalFile, e);
            }
        }
        if (dotenvFile != null && Files.isRegularFile(dotenvFile)) {
            for (String line : Fs.readString(dotenvFile).split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#") || !t.contains("=")) continue;
                int i = t.indexOf('=');
                String k = t.substring(0, i).trim();
                if (k.startsWith("export ")) k = k.substring(7).trim();   // shell style: export KEY=value
                String v = t.substring(i + 1).trim();
                if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) {
                    v = v.substring(1, v.length() - 1);
                }
                c.dotenv.put(k, v);
            }
        }
        return c;
    }

    /** Programmatic override (used by tests and by command-line flags). */
    public AppConfig set(String key, String value) {
        props.setProperty(key, value);
        return this;
    }

    public String get(String key) {
        String env = System.getenv(key.toUpperCase().replace('.', '_'));
        if (env != null && !env.isBlank()) return env;
        String sys = System.getProperty(key);
        if (sys != null) return sys;
        String de = dotenv.get(key.toUpperCase().replace('.', '_'));
        if (de != null && !de.isBlank()) return de;
        return props.getProperty(key);
    }

    /** Looks up a secret such as OPENAI_API_KEY (environment first, then .env). */
    public String secret(String name) {
        String env = System.getenv(name);
        if (env != null && !env.isBlank()) return env;
        String de = dotenv.get(name);
        return de == null || de.isBlank() ? null : de;
    }

    public String getString(String key, String dflt) {
        String v = get(key);
        return v == null || v.isBlank() ? dflt : v.trim();
    }

    public int getInt(String key, int dflt) {
        String v = get(key);
        if (v == null || v.isBlank()) return dflt;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Config key " + key + " must be an integer, was '" + v + "'");
        }
    }

    public double getDouble(String key, double dflt) {
        String v = get(key);
        if (v == null || v.isBlank()) return dflt;
        return Double.parseDouble(v.trim());
    }

    public boolean getBool(String key, boolean dflt) {
        String v = get(key);
        return v == null || v.isBlank() ? dflt : Boolean.parseBoolean(v.trim());
    }

    public Path getPath(String key, String dflt) {
        return Path.of(getString(key, dflt)).toAbsolutePath().normalize();
    }
}

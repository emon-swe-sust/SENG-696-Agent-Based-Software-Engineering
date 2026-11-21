package ca.ucalgary.dependencyrepair.agent.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class PomInspectorTest {

    private static Map<String, String> poms(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("pom.xml", text);
        return m;
    }

    private static final String LITERAL = """
            <project>
              <dependencies>
                <dependency>
                  <groupId>com.example</groupId>
                  <artifactId>lib</artifactId>
                  <version>1.0</version>
                  <exclusions><exclusion><groupId>x</groupId><artifactId>y</artifactId></exclusion></exclusions>
                </dependency>
                <dependency>
                  <groupId>com.example</groupId>
                  <artifactId>other</artifactId>
                  <version>1.0</version>
                </dependency>
              </dependencies>
            </project>
            """;

    @Test
    void findsLiteralDeclaration() {
        List<PomInspector.Declaration> d = PomInspector.find(poms(LITERAL), "com.example", "lib");
        assertEquals(1, d.size());
        assertEquals("LITERAL", d.get(0).kind());
        assertEquals("1.0", d.get(0).resolvedVersion());
    }

    @Test
    void rewritesOnlyTheRequestedDependency() {
        Map<String, String> changed = PomInspector.rewriteVersion(poms(LITERAL), "com.example", "lib", "1.0", "2.0");
        String out = changed.get("pom.xml");
        assertTrue(out.contains("<artifactId>lib</artifactId>\n      <version>2.0</version>"));
        assertTrue(out.contains("<artifactId>other</artifactId>\n      <version>1.0</version>"), "other dependency untouched");
    }

    @Test
    void rewritesPropertyBackedVersion() {
        String pom = """
                <project>
                  <properties><lib.version>1.0</lib.version></properties>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>lib</artifactId>
                    <version>${lib.version}</version></dependency></dependencies>
                </project>
                """;
        List<PomInspector.Declaration> d = PomInspector.find(poms(pom), "com.example", "lib");
        assertEquals("PROPERTY", d.get(0).kind());
        assertEquals("1.0", d.get(0).resolvedVersion());
        String out = PomInspector.rewriteVersion(poms(pom), "com.example", "lib", "1.0", "2.0").get("pom.xml");
        assertTrue(out.contains("<lib.version>2.0</lib.version>"));
        assertTrue(out.contains("${lib.version}"));
    }

    @Test
    void managedVersionCannotBeRewritten() {
        String pom = "<project><dependencies><dependency><groupId>com.example</groupId><artifactId>lib</artifactId></dependency></dependencies></project>";
        assertEquals("MANAGED", PomInspector.find(poms(pom), "com.example", "lib").get(0).kind());
        try {
            PomInspector.rewriteVersion(poms(pom), "com.example", "lib", "1.0", "2.0");
            throw new AssertionError("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            assertFalse(expected.getMessage().isBlank());
        }
    }

    @Test
    void versionMismatchIsNotRewritten() {
        try {
            PomInspector.rewriteVersion(poms(LITERAL), "com.example", "lib", "0.9", "2.0");
            throw new AssertionError("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("0.9"));
        }
    }
}

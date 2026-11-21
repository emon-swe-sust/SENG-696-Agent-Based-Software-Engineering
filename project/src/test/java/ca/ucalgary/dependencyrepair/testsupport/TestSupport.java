package ca.ucalgary.dependencyrepair.testsupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Builds tiny throw-away Maven projects for tests. */
public final class TestSupport {
    private TestSupport() {}

    public static final String POM = """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>demo</groupId>
              <artifactId>app</artifactId>
              <version>1.0.0</version>
              <dependencies>
                <dependency>
                  <groupId>com.example</groupId>
                  <artifactId>lib</artifactId>
                  <version>1.0</version>
                </dependency>
              </dependencies>
            </project>
            """;

    public static final String APP = """
            package demo;

            import com.example.lib.Lib;

            public class App {
                public static String run() {
                    return Lib.oldApi();
                }
            }
            """;

    public static Path sampleProject() throws IOException {
        Path root = Files.createTempDirectory("sample-project");
        write(root.resolve("pom.xml"), POM);
        write(root.resolve("src/main/java/demo/App.java"), APP);
        write(root.resolve("src/test/java/demo/AppTest.java"), "package demo;\nclass AppTest {}\n");
        return root;
    }

    private static void write(Path p, String s) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, s);
    }
}

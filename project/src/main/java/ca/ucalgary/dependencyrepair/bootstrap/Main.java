package ca.ucalgary.dependencyrepair.bootstrap;

import ca.ucalgary.dependencyrepair.common.AppContext;
import ca.ucalgary.dependencyrepair.messages.ExecutionOutcome;
import ca.ucalgary.dependencyrepair.messages.ExecutionRequest;
import ca.ucalgary.dependencyrepair.messages.Mode;
import ca.ucalgary.dependencyrepair.util.Json;

import java.nio.file.Path;
import java.util.concurrent.ExecutionException;

/**
 * Command-line entry point.
 * <pre>
 * java -jar dependency-update-mas-1.0.0-all.jar \
 *      --project /path/to/maven/project --dependency com.google.code.gson:gson \
 *      --from 2.8.9 --to 2.10.1 [--mode prediction-only|update-and-repair] [--max-attempts 5] [--config file.properties]
 * </pre>
 * Exit code: 0 = prediction complete or update accepted, 1 = rejected/failed, 2 = bad usage.
 */
public final class Main {
    private Main() {}

    public static void main(String[] argv) throws Exception {
        String project = null, dependency = null, from = null, to = null, config = null;
        Mode mode = Mode.UPDATE_AND_REPAIR;
        Integer attempts = null;
        try {
            for (int i = 0; i < argv.length; i++) {
                switch (argv[i]) {
                    case "--project" -> project = argv[++i];
                    case "--dependency" -> dependency = argv[++i];
                    case "--from" -> from = argv[++i];
                    case "--to" -> to = argv[++i];
                    case "--mode" -> mode = Mode.parse(argv[++i]);
                    case "--max-attempts" -> attempts = Integer.parseInt(argv[++i]);
                    case "--config" -> config = argv[++i];
                    case "-h", "--help" -> {
                        usage();
                        return;
                    }
                    default -> throw new IllegalArgumentException("unknown option " + argv[i]);
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            System.err.println("missing value for the last option");
            usage();
            System.exit(2);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            usage();
            System.exit(2);
        }
        if (project == null || dependency == null || from == null || to == null || !dependency.contains(":")) {
            usage();
            System.exit(2);
        }
        String[] ga = dependency.split(":");
        ExecutionRequest request = new ExecutionRequest(Path.of(project).toAbsolutePath().toString(), ga[0], ga[1], from, to, mode, attempts);

        AppConfig cfg = AppConfig.load(config == null ? null : Path.of(config), Path.of(".env"));
        AppContext ctx = MasLauncher.productionContext(cfg);
        int exit = 1;
        try (MasLauncher mas = new MasLauncher(ctx)) {
            mas.start();
            ExecutionOutcome outcome = mas.submit(request).get();
            System.out.println(Json.pretty(outcome.toMap()));
            exit = outcome.accepted() || ExecutionOutcome.PREDICTION_COMPLETE.equals(outcome.outcome()) ? 0 : 1;
        } catch (ExecutionException e) {
            System.err.println("execution failed: " + e.getCause());
        }
        System.exit(exit);
    }

    private static void usage() {
        System.err.println("""
                Usage: java -jar dependency-update-mas-1.0.0-all.jar --project <dir> --dependency <groupId:artifactId>
                           --from <currentVersion> --to <targetVersion> [--mode prediction-only|update-and-repair]
                           [--max-attempts N] [--config file.properties]
                Secrets (OPENAI_API_KEY / OPENROUTER_API_KEY / ANTHROPIC_API_KEY) are read from the environment or ./.env""");
    }
}

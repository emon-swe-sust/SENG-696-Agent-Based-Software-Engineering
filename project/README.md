# Dependency Update Breakage Prediction and Repair (JADE multi-agent system, SENG 696)

Given a Maven project and a dependency update (for example `commons-io` 2.20.0 -> 2.21.0), the system predicts whether
the update breaks the project and, in `update-and-repair` mode, proposes code patches with an LLM until the project
compiles and its tests pass, or the attempt budget runs out. The original project is never modified.

The prediction, Revapi API diff and PMD usage logic are ported from the SAFE research code; bug repair is new.

## Quick start

```
cd project
export OPENROUTER_API_KEY=sk-or-...        # or put it in .env in this folder
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # macOS; JDK 21 is needed for the elf4j demo
mvn clean package -DskipTests              # build the jar (run the tests by leaving out -DskipTests)

# 1. only predict (fast, changes nothing)
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project demo/breaking-natty-ical4j \
  --dependency org.mnode.ical4j:ical4j --from 3.2.14 --to 4.1.1 --mode prediction-only

# 2. predict, build, and repair if needed
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project demo/breaking-natty-ical4j \
  --dependency org.mnode.ical4j:ical4j --from 3.2.14 --to 4.1.1 --mode update-and-repair
```

Then read the JSON on the console, the report in `report/`, and (if accepted) the repaired copy in `executions/<id>/accepted/`.

## What a run does

`--mode prediction-only` (a few seconds to a minute, nothing is built or changed)

1. Copies your project into `executions/<id>/workspace/`.
2. Runs the **API analysis** (Revapi compares the old and new library jars from Maven Central) and the **usage analysis**
  (PMD finds the files in your project that use the library) at the same time.
3. Asks the LLM whether the update **breaks** or is **safe**, giving it the API changes and your code that uses them.
4. Prints the prediction and writes the report. Your project and its dependency version are untouched.

`--mode update-and-repair` (minutes, because it runs Maven builds)

1. Steps 1 to 3 above, so the prediction always comes first.
2. **Baseline build:** builds and tests your project with the **original** dependency. If that already fails, the run stops
  with `BASELINE_FAILED`, because the update cannot be blamed for it.
3. Applies the new version to the pom in the **copy**.
4. **If the prediction was** `safe`**:** builds and tests the updated copy once. Passing means it is accepted with no repair.
  Failing means the prediction was wrong, and the repair loop below starts.
5. **If the prediction was** `breaking`**:** the repair loop runs up to `--max-attempts` times:
  build, read the compile errors or test failures, ask the LLM for a patch, apply it to the copy, build again.
   Patches may not edit tests, revert the new version or skip tests.
6. **Final build:** a successful repair gets one more full build and test run of the finished copy. It must pass with at
  least one test executed.
7. Accepted: the repaired copy is kept in `executions/<id>/accepted/`. Otherwise it is discarded and only logs remain.
  Either way a report is written to `report/` and **your original project is never changed**.

---



## 1. What you need


| Requirement          | Notes                                                                                                                                                                                    |
| -------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| JDK 17 or newer      | `java -version`. The `safe-elf4j-guava` demo compiles with Java 21, so use JDK 21 for the demos.                                                                                         |
| Maven 3.8+           | `mvn -v`. Also used by the system itself to build and test the client project.                                                                                                           |
| Internet access      | Maven Central for dependencies, jars and Revapi plugins, and your LLM provider. `jade.tilab.com` is **not** needed: JADE comes from Maven Central (`de.enflexit.jade:de.enflexit.jade`). |
| PMD 7 on your `PATH` | `pmd --version`. Without PMD, set `pmd.mode=builtin` in `src/main/resources/application.properties` to use the built-in import scanner instead.                                          |
| An LLM API key       | OpenRouter by default (see section 2).                                                                                                                                                   |




## 2. Set the API key

The default is OpenRouter with `openai/gpt-4.1-nano` (`llm.provider` and `llm.model` in `application.properties`).
Put the key in the environment, or in a `.env` file in the folder you run from (`.env` is git-ignored):

```
export OPENROUTER_API_KEY=sk-or-...
```

Other providers: set `llm.provider` to `openai` (`OPENAI_API_KEY`), `anthropic` (`ANTHROPIC_API_KEY`) or
`openai-compatible` (`LLM_API_KEY` and `llm.baseUrl`). Keys are never stored in code or config files.

## 3. Build

Run everything from the `project` folder.

```
mvn clean package            # builds and runs the tests
mvn clean package -DskipTests   # faster rebuild
```

This produces `target/dependency-update-mas-1.0.0-all.jar`. Rebuild after every code change.

## 4. Run

```
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project <path to a Maven project> \
  --dependency <groupId:artifactId> --from <current version> --to <target version> \
  [--mode update-and-repair | prediction-only] [--max-attempts 5] [--config my.properties]
```


| Option                           | Meaning                                                                                                                                           |
| -------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------- |
| `--project`                      | Maven project folder (needs a `pom.xml` that declares the dependency at `--from`, directly or through a property, and tests that actually run)    |
| `--dependency`, `--from`, `--to` | The update to evaluate                                                                                                                            |
| `--mode prediction-only`         | Only predict. No build, nothing is changed. Fast.                                                                                                 |
| `--mode update-and-repair`       | Default. Predict, build the original, apply the update in a copy, then build it (safe) or repair it (breaking), with a final build of any repair. |
| `--max-attempts`                 | Repair attempts (default 5)                                                                                                                       |
| `--config`                       | A properties file that overrides `application.properties`                                                                                         |




### Demo projects

```
# safe update: expect prediction "safe" and ACCEPTED_NO_REPAIR_NEEDED
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project demo/safe-elf4j-guava \
  --dependency com.google.guava:guava --from 33.4.8-jre --to 33.5.0-jre --mode update-and-repair

# breaking update: expect prediction "breaking"; the repair agent then tries to fix IcsSearcher.java
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project demo/breaking-natty-ical4j \
  --dependency org.mnode.ical4j:ical4j --from 3.2.14 --to 4.1.1 --mode update-and-repair
```

Add `--mode prediction-only` for a quick first try. See `demo/README.md` for details.

## 5. What you get

- **Console:** JADE start-up logs, then the outcome as JSON, with the prediction when one was made.
- **Report:** one Markdown file per run in `report/`, named `<date>-<time>_<project folder>_<execution id>.md`. It gives the
project folder as a path relative to where you started the program, the dependency update, outcome, prediction, Revapi
changes, usage analysis, baseline build, repair attempts, the final build and the accepted copy.
- **Accepted result:** `executions/<id>/accepted/` holds the updated and repaired copy when the run is accepted.
- **Logs and patches:** `executions/<id>/logs/` (build logs) and the applied patches under the execution folder.


| Outcome                                                                            | Meaning                                                                                                       |
| ---------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `PREDICTION_COMPLETE`                                                              | Prediction-only run finished                                                                                  |
| `ACCEPTED_NO_REPAIR_NEEDED`                                                        | The updated project builds and passes its tests unchanged                                                     |
| `ACCEPTED_REPAIRED`                                                                | Patches were applied and the project builds and passes its tests                                              |
| `REJECTED_REPAIR_EXHAUSTED` / `REJECTED_REPAIR_FAILED`                             | No validated repair within the attempts                                                                       |
| `BASELINE_FAILED`                                                                  | The project already fails its build or tests with the **original** dependency, so the update cannot be judged |
| `INSUFFICIENT_VALIDATION`                                                          | No tests were executed, so an update cannot be accepted automatically                                         |
| `ANALYSIS_FAILED`, `PREDICTION_FAILED`, `INFRASTRUCTURE_FAILED`, `INVALID_REQUEST` | The named step failed or the request was invalid; see the message                                             |




## 6. Troubleshooting


| Symptom                                  | Fix                                                                                                                                   |
| ---------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| `no API key for provider 'openrouter'`   | Set `OPENROUTER_API_KEY` in the environment or in `.env`, and run from the folder that contains `.env`.                               |
| `BASELINE_FAILED`                        | The project's own tests fail before any update (often a JDK mismatch). Check `executions/<id>/logs/`, or pick another project or JDK. |
| `ARTIFACT_UNAVAILABLE` / download errors | Needs access to `repo1.maven.org`. Check your network or proxy.                                                                       |
| PMD not found                            | Install PMD 7, or set `pmd.mode=builtin`.                                                                                             |
| `mvn clean package` cannot resolve JADE  | It must come from Maven Central; check network or proxy access to `repo1.maven.org`.                                                  |




## 7. Architecture

Six JADE agents run in one container, register with the Directory Facilitator and exchange FIPA-style ACL messages
(REQUEST / AGREE / INFORM / REFUSE / FAILURE) with JSON content. Each agent has its own folder under
`src/main/java/ca/ucalgary/dependencyrepair/agent/` together with its tool adapters:


| Folder           | Agent                                                    | Its tools                                                           |
| ---------------- | -------------------------------------------------------- | ------------------------------------------------------------------- |
| `orchestrator/`  | `OrchestratorAgent`, `ExecutionCoordinator`, `RunReport` | `WorkspaceManager`, `PomInspector`                                  |
| `apianalysis/`   | `ApiAnalysisAgent`                                       | `ApiDiffTool`, `RevapiAdapter`                                      |
| `usageanalysis/` | `ClientUsageAnalysisAgent`                               | `UsageTool`, `PmdAdapter`, `ImportScanner`, `PackagePrefixResolver` |
| `prediction/`    | `BreakingChangePredictionAgent`                          | `PredictionPrompts` (+ shared `LlmClient`)                          |
| `repair/`        | `DependencyRepairAgent`, `RepairEngine`                  | `RepairPrompts` (+ shared `LlmClient`)                              |
| `validation/`    | `BuildValidationAgent`                                   | `BuildTool`, `MavenBuildAdapter`                                    |


Shared code: `common/` (`BaseAgent`, `AppContext`, `Reply`, `LlmClient`/`HttpLlmClient`, `MavenCentral`, `ProcessRunner`,
`ToolException`), `messages/` (ACL payloads), `util/`, and `bootstrap/` (`Main`, `AppConfig`, `MasLauncher`, which starts JADE).

Workflow: the Orchestrator copies the project; the API analysis (Revapi) and usage analysis (PMD) agents run in
parallel; the prediction agent classifies the update (`safe` or `breaking`) **before any build**. In `update-and-repair`
mode the original is then built once (baseline) and the update is applied in the copy:

- **Predicted safe:** the updated copy is built and tested once. If it passes it is accepted
(`ACCEPTED_NO_REPAIR_NEEDED`) and no repair is started. If the build fails anyway, the prediction was wrong, the report
says so, and the repair loop starts.
- **Predicted breaking:** the repair loop runs: ask the LLM for a patch, send it to the Orchestrator, let the validation agent
build and test. When a repair succeeds, a final independent full build of the repaired copy must also pass before it is accepted.

Revapi, PMD, Maven and the LLM are tool adapters, not agents.

Safety rules: workspace revisions are content hashes; a patch applies only against the current revision; the patch
policy refuses edits to tests, `.git` or `target`, reverting the target version, or test-skipping flags; a repair claim is
checked against the validation result before acceptance; zero executed tests is never success; attempts are bounded.
Nothing is persisted apart from the per-run reports and the files under `executions/`.

## 8. Tests

`mvn test` runs unit tests (JSON, POM rewriting, workspace and patch policy, Revapi/Maven/LLM parsing) and end-to-end
tests that start all six agents on JADE with scripted fake tools: repair accepted, prediction-only, budget exhausted,
invalid request, and the report file.

## 9. Known limits

- Confirmed on a real machine so far: the build with the Maven Central JADE, agent start-up, jar download, Revapi, PMD
and OpenRouter prediction. The full repair path (patching and re-validation) on the demo projects has not been
confirmed yet.
- The prediction confidence is model-reported and uncalibrated.
- Only Maven projects are supported.


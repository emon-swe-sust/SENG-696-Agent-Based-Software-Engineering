# Dependency Update Breakage Prediction and Repair (JADE multi-agent system, SENG 696)

Given a Maven project and a dependency update (for example `commons-io` 2.20.0 -> 2.21.0), the system predicts whether
the update breaks the project and, in `update-and-repair` mode, proposes code patches with an LLM until the project
builds, or the attempt budget runs out. The original project is never modified.

The prediction, Revapi API diff and PMD usage logic are ported from the SAFE research code; bug repair is new.



## Presentation Link of this project: 
https://uofc-my.sharepoint.com/:v:/g/personal/mahfuzurrahman_emon_ucalgary_ca/IQCLcHeS6C1jS6V5pX1Fl26UATi8vNhDni4CPgNDLrPBsKc?nav=eyJyZWZlcnJhbEluZm8iOnsicmVmZXJyYWxBcHAiOiJPbmVEcml2ZUZvckJ1c2luZXNzIiwicmVmZXJyYWxBcHBQbGF0Zm9ybSI6IldlYiIsInJlZmVycmFsTW9kZSI6InZpZXciLCJyZWZlcnJhbFZpZXciOiJNeUZpbGVzTGlua0NvcHkifX0&e=ITx57f 

## Quick start

```
cd project
export OPENROUTER_API_KEY=sk-or-...        # or put it in .env in this folder
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # macOS; JDK 21 is needed for the elf4j demo
mvn clean package -DskipTests              # build the jar (run the tests by leaving out -DskipTests)

# 1. only predict (fast, changes nothing)
java -jar target/dependency-update-mas-1.0.0-all.jar --project sample-project/breaking-reactor-gke --dependency io.projectreactor:reactor-core --from 3.4.3 --to 3.7.9 --mode prediction-only

# 2. predict, build, and repair if neede
java -jar target/dependency-update-mas-1.0.0-all.jar --project sample-project/breaking-reactor-gke --dependency io.projectreactor:reactor-core --from 3.4.3 --to 3.7.9 --mode update-and-repair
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
2. **Baseline build:** builds your project with the **original** dependency (tests are skipped). If that already fails, the run stops
  with `BASELINE_FAILED`, because the update cannot be blamed for it.
3. Applies the new version to the pom in the **copy**.
4. **If the prediction was** `safe`**:** builds the updated copy once. A successful build means it is accepted with no repair.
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
| PMD 7 on your `PATH` | `pmd --version`. Needs installing yourself (see below). Without it, set `pmd.mode=builtin` in `src/main/resources/application.properties` to use the built-in import scanner instead.    |
| An LLM API key       | OpenRouter by default (see section 2).                                                                                                                                                   |

### Installing PMD

Only PMD needs a manual install; **Revapi does not** (see below). `pmd.mode=auto` (the default) uses PMD when it finds
it on `PATH`, falling back to the built-in import scanner otherwise, so installing PMD is optional but gives the more
accurate, SAFE-equivalent usage analysis described in section 8.2.

Install **PMD 7** (not 6 — the CLI syntax this project calls, `pmd check --file-list ...`, is PMD 7's):

```
# macOS (Homebrew)
brew install pmd

# Linux / Windows: download the "pmd-dist-<version>-bin.zip" from the latest release,
# unzip it, and add its bin/ folder to your PATH
# https://github.com/pmd/pmd/releases/latest
```

Verify with:

```
pmd --version
```

If `pmd.bin` isn't `pmd` on your `PATH` (for example a versioned binary name, or a path you'd rather not add to `PATH`),
point `pmd.bin` at it directly in `application.properties` or a `--config` file.

### Installing Revapi

Nothing to install. Revapi runs as a Maven plugin (`org.revapi:revapi-maven-plugin`) that `mvn` downloads from Maven
Central the first time it's needed, the same way as any other Maven plugin — covered by the "Internet access" row
above. The versions used (`revapi.plugin.version`, `revapi.java.version`, `revapi.reporterJson.version` in
`application.properties`) can be overridden with `--config` if you need a different one.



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
java -jar target/dependency-update-mas-1.0.0-all.jar --project <path to a Maven project> --dependency <groupId:artifactId> --from <current version> --to <target version> [--mode update-and-repair | prediction-only] [--max-attempts 5] [--config my.properties]
```


| Option                           | Meaning                                                                                                                                                                        |
| -------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `--project`                      | Maven project folder (needs a `pom.xml` that declares the dependency at `--from`, directly or through a property, and a build that works with `mvn -DskipTests clean package`) |
| `--dependency`, `--from`, `--to` | The update to evaluate                                                                                                                                                         |
| `--mode prediction-only`         | Only predict. No build, nothing is changed. Fast.                                                                                                                              |
| `--mode update-and-repair`       | Default. Predict, build the original, apply the update in a copy, then build it (safe) or repair it (breaking), with a final build of any repair.                              |
| `--max-attempts`                 | Repair attempts (default 5)                                                                                                                                                    |
| `--config`                       | A properties file that overrides `application.properties`                                                                                                                      |




### Demo projects

```
# safe update: expect prediction "safe" and ACCEPTED_NO_REPAIR_NEEDED
java -jar target/dependency-update-mas-1.0.0-all.jar --project sample-project/safe-elf4j-guava --dependency com.google.guava:guava --from 33.4.8-jre --to 33.5.0-jre --mode update-and-repair

# breaking update: expect prediction "breaking"; the repair agent then fixes `Schedulers.elastic()` (removed in newer reactor-core)
java -jar target/dependency-update-mas-1.0.0-all.jar --project sample-project/breaking-reactor-gke --dependency io.projectreactor:reactor-core --from 3.4.3 --to 3.7.9 --mode update-and-repair
```

Add `--mode prediction-only` for a quick first try. See `sample-project/README.md` for details.

## 5. What you get

- **Console:** JADE start-up logs, then the outcome as JSON, with the prediction when one was made.
- **Report:** one Markdown file per run in `report/`, named `<date>-<time>_<project folder>_<execution id>.md`. It gives the
project folder as a path relative to where you started the program, the dependency update, outcome, prediction, Revapi
changes, usage analysis, baseline build, repair attempts, the final build and the accepted copy.
- **Accepted result:** `executions/<id>/accepted/` holds the updated and repaired copy when the run is accepted.
- **Logs and patches:** `executions/<id>/logs/` (build logs) and the applied patches under the execution folder.


| Outcome                                                                            | Meaning                                                                                              |
| ---------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- |
| `PREDICTION_COMPLETE`                                                              | Prediction-only run finished                                                                         |
| `ACCEPTED_NO_REPAIR_NEEDED`                                                        | The updated project builds unchanged                                                                 |
| `ACCEPTED_REPAIRED`                                                                | Patches were applied and the project builds (checked again by an independent final build)            |
| `REJECTED_REPAIR_EXHAUSTED` / `REJECTED_REPAIR_FAILED`                             | No validated repair within the attempts                                                              |
| `BASELINE_FAILED`                                                                  | The project already fails its build with the **original** dependency, so the update cannot be judged |
| `INSUFFICIENT_VALIDATION`                                                          | Only in strict mode (`validation.requireTests=true`): no tests were executed                         |
| `ANALYSIS_FAILED`, `PREDICTION_FAILED`, `INFRASTRUCTURE_FAILED`, `INVALID_REQUEST` | The named step failed or the request was invalid; see the message                                    |




## 6. Troubleshooting


| Symptom                                  | Fix                                                                                                                                    |
| ---------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------- |
| `no API key for provider 'openrouter'`   | Set `OPENROUTER_API_KEY` in the environment or in `.env`, and run from the folder that contains `.env`.                                |
| `BASELINE_FAILED`                        | The project's own build fails before any update (often a JDK mismatch). Check `executions/<id>/logs/`, or pick another project or JDK. |
| `ARTIFACT_UNAVAILABLE` / download errors | Needs access to `repo1.maven.org`. Check your network or proxy.                                                                        |
| PMD not found                            | Install PMD 7, or set `pmd.mode=builtin`.                                                                                              |
| `mvn clean package` cannot resolve JADE  | It must come from Maven Central; check network or proxy access to `repo1.maven.org`.                                                   |




## 7. Architecture

Six JADE agents run in one container on one machine. Each registers a service type with the Directory Facilitator (DF)
and finds its peers through the DF when it needs them. Each agent has its own folder under
`src/main/java/ca/ucalgary/dependencyrepair/agent/` together with its tool adapters:


| Folder           | Agent (DF service type)                                                    | What it does                                                                                           | Its tools                                                           |
| ---------------- | -------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------- |
| `orchestrator/`  | `OrchestratorAgent` (`orchestration`), `ExecutionCoordinator`, `RunReport` | Owns the workflow, the working copy and the report. The only agent that reads or writes project files. | `WorkspaceManager`, `PomInspector`                                  |
| `apianalysis/`   | `ApiAnalysisAgent` (`api-analysis`)                                        | Compares the old and new library jars (Revapi).                                                        | `ApiDiffTool`, `RevapiAdapter`                                      |
| `usageanalysis/` | `ClientUsageAnalysisAgent` (`client-usage-analysis`)                       | Finds where the project uses the library (PMD).                                                        | `UsageTool`, `PmdAdapter`, `ImportScanner`, `PackagePrefixResolver` |
| `prediction/`    | `BreakingChangePredictionAgent` (`breaking-change-prediction`)             | Asks the LLM: breaking or safe?                                                                        | `PredictionPrompts` (+ shared `LlmClient`)                          |
| `repair/`        | `DependencyRepairAgent` (`dependency-repair`), `RepairEngine`              | Asks the LLM for code patches until the build passes.                                                  | `RepairPrompts` (+ shared `LlmClient`)                              |
| `validation/`    | `BuildValidationAgent` (`build-validation`)                                | Runs Maven on the working copy and classifies the result.                                              | `BuildTool`, `MavenBuildAdapter`                                    |


Shared code: `common/` (`BaseAgent`, `AppContext`, `Reply`, `LlmClient`/`HttpLlmClient`, `MavenCentral`, `ProcessRunner`,
`ToolException`), `messages/` (ACL payloads), `util/`, and `bootstrap/` (`Main`, `AppConfig`, `MasLauncher`, which starts JADE).
Revapi, PMD, Maven and the LLM are tool adapters, not agents.

![JADE multi-agent collaboration: six agents register with the Directory Facilitator and exchange FIPA ACL REQUEST/AGREE/INFORM messages through the Orchestrator to predict, validate and repair a dependency update](docs/diagrams/jade-agent-collaboration.svg)

### 7.1 How the agents talk to each other

All agent-to-agent traffic uses the FIPA request protocol over JADE ACL messages:

1. The caller looks up the service type in the DF and sends an ACL **REQUEST**. Its content is a JSON envelope:
  `executionId`, `requestId`, `operation`, `revision` (which workspace version the request refers to) and a `payload`.
   The ACL `conversationId` and `replyWith` carry the request id, so replies are matched to requests.
2. The receiving agent answers **AGREE** (accepted, working on it), then one final message: **INFORM** with the result,
  **REFUSE** (it will not do this, for example the revision is stale) or **FAILURE** (it tried and failed).
3. The caller waits with a timeout; transient failures are retried a bounded number of times.

The messages of one `update-and-repair` run (a number is a step, an arrow is a REQUEST answered by AGREE and INFORM):

```
 you ──CLI──> Main ──submit──> Orchestrator
 1  Orchestrator             copies the project            (working copy, revision r0 = content hash)
 2  Orchestrator ──ANALYZE_API──────> API Analysis       { update }                  ┐ in parallel,
    Orchestrator ──ANALYZE_USAGE────> Usage Analysis     { update, files:[], symbols:[] } ┘ both must succeed
 3  Orchestrator ──PREDICT──────────> Prediction         { evidence = update + API diff + usage }
    (prediction-only stops here: report is written)
 4  Orchestrator ──VALIDATE (BASELINE)──> Build Validation   original dependency, revision r0
 5  Orchestrator             sets the new version in the copy's pom.xml        (revision r1)
 6a predicted safe:
    Orchestrator ──VALIDATE (UPDATED)──> Build Validation   build passes -> accepted, done
                                                            build fails  -> the prediction was wrong, go on to 6b
 6b predicted breaking:
    Orchestrator ──REPAIR───────────> Repair             { evidence, prediction, baseline, repair limit }
        Repair ──VALIDATE (UPDATED)──> Build Validation  compile errors / failures of r1
        loop, at most --max-attempts times:
          Repair ──GET_FILES─────────> Orchestrator      current contents of the files it needs
          Repair ──ANALYZE_USAGE─────> Orchestrator ──> Usage Analysis    (only if the LLM asks for more context)
          Repair             calls the LLM, receives a patch
          Repair ──APPLY_PATCH───────> Orchestrator      checks the patch policy and the base revision, applies it (new revision)
          Repair ──VALIDATE──────────> Build Validation  build again (usage evidence of the changed files is refreshed first)
        Repair ──INFORM──────────────> Orchestrator      { success, attempts, validationId, final revision }
 7  Orchestrator             checks the repair claim against the stored build result,
    Orchestrator ──VALIDATE (FINAL)────> Build Validation   independent build of the finished copy
 8  Orchestrator             accepts (keeps executions/<id>/accepted/) or rejects, and writes report/<...>.md
```

Two rules keep the agents honest. First, only the Orchestrator touches the files: the Repair agent has to ask it for file
contents and submit patches to it, and a patch is only applied against the revision it was written for. Second, the
Orchestrator never trusts a "repaired" claim: it checks that the build result the Repair agent points to exists, passed,
and belongs to the current revision, and then runs its own final build.

### 7.2 Workflow summary

The prediction agent classifies the update (`safe` or `breaking`) **before any build**. In `update-and-repair` mode the
original is then built once (baseline) and the update is applied in the copy:

- **Predicted safe:** the updated copy is built once. If it passes it is accepted (`ACCEPTED_NO_REPAIR_NEEDED`) and no
repair is started. If the build fails anyway, the prediction was wrong, the report says so, and the repair loop starts.
- **Predicted breaking:** the repair loop runs: ask the LLM for a patch, send it to the Orchestrator, let the validation
agent build. When a repair succeeds, a final independent full build of the repaired copy must also pass before it is accepted.

Safety rules: workspace revisions are content hashes; a patch applies only against the current revision; the patch
policy refuses edits to tests, `.git` or `target`, reverting the target version, or test-skipping flags; a repair claim is
checked against the validation result before acceptance; attempts are bounded.
Nothing is persisted apart from the per-run reports and the files under `executions/`.

**Build-only validation.** Tests are skipped by default (`maven.validate.args=-B -DskipTests clean package`,
`validation.requireTests=false`): a build that succeeds is a pass. For strict validation set
`maven.validate.args=-B clean verify` and `validation.requireTests=true` in a file passed with `--config`.

## 8. Where the evidence comes from



### 8.1 API analysis (Revapi), `agent/apianalysis/`

1. Downloads the jar and pom of the **old** and the **new** version from Maven Central into `executions/library_jars/`
  (`<groupId>_<artifactId>_<version>.jar`). Downloads are cached and reused by later runs.
2. Installs both into an isolated Maven repository (`executions/revapi-m2/`) and runs `revapi:check` with the Java and JSON
  reporter extensions on a generated POM, so the library's own dependencies resolve.
3. Normalises the report and keeps the **source-breaking** differences (for example `java.class.removed`,
  `java.method.removed`), most severe first. Non-breaking ones are counted and dropped.

This follows SAFE's `run_revapi.py` and `reduce_api_diff.py`. Revapi compares the library's own classes only: it cannot see
behaviour changes, reflection use or transitive dependency changes.

### 8.2 Usage analysis (PMD), `agent/usageanalysis/`

Yes, usage is found with PMD, the same way as in SAFE's `find_usages_file_path/pmd/run_pmd.py`:

1. **Which packages to search.** The groupId is often not a Java package (`io.projectreactor` publishes `reactor.core.`*), so
  the packages are read from the classes inside the library jar. The algorithm is SAFE's `resolve_package_prefix.py`:
   classes are bucketed by the first N package segments (N = number of groupId segments); if one bucket holds at least 60%
   of the classes its common package prefix is used, otherwise every bucket contributes one. If the jar has no classes
   (for example OkHttp 5's `okhttp` artifact, which is an empty multiplatform stub) it falls back to the groupId and
   will probably find nothing.
2. **PMD rule.** A generated one-rule ruleset with the XPath `//ImportDeclaration[@ImportedName = 'pkg' or
  starts-with(@ImportedName, 'pkg.')]`is run with`pmd check ... -f json`over every`.java` file of the working copy.
   Every file with a violation imports the library.
3. **What is added on top of SAFE.** SAFE stops at the list of files. Here each flagged file is also read by a small
  import scanner (`ImportScanner`) that records the import lines and the places where the imported types, constructors,
   members and static members are used (file, line, kind, symbol, resolved or "uncertain").
4. **Context files.** The flagged files' contents (each up to `usage.maxFileChars`=60000 characters, 400000 in total) and
  every `pom.xml` of the project are attached.

If PMD cannot parse a file, the usage analysis is reported as incomplete and the run stops with `ANALYSIS_FAILED` instead
of predicting from partial evidence (`usage.failOnParseErrors`). `pmd.mode=builtin` skips PMD and uses only the import
scanner; `auto` uses PMD when installed. The report always says which tool was used.

### 8.3 Builds, `agent/validation/`

`MavenBuildAdapter` runs `mvn -B -DskipTests clean package` (configurable) in the working copy, parses the output into
compile errors (file, line, column, message) and test failures, and classifies the run: `PASSED`, `COMPILE_FAILED`,
`TEST_FAILED`, `BUILD_FAILED`, `INFRA_FAILURE` (dependency resolution, network, timeout) or `INSUFFICIENT` (strict mode
only). The full log of every build is kept in `executions/<id>/logs/`.

## 9. What the LLM receives

The LLM is called through one adapter (`LlmClient`, OpenRouter by default). It is called in two places, with two different
prompts. Both are plain text: a **system prompt** (a file under `src/main/resources/prompts/`) and a **user prompt** that
is assembled from the evidence below. The model sees only that text; it has no tools and no access to your machine.
Prompts longer than `prompt.maxChars` (600000 characters) are truncated.

### 9.1 Prediction: "will this update break the project?"

Asked once per run by the Breaking Change Prediction agent, before any build.


| Part of the prompt | Content                                                                                                                                                          | Where it comes from                                                                                            |
| ------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------- |
| System prompt      | The role, how to weigh the evidence, and the required JSON answer. Ported from SAFE's prediction prompt.                                                         | `prompts/prediction_system.txt`                                                                                |
| Dependency update  | Language (java), `groupId:artifactId`, previous version, new version, update type (major, minor, patch) and scope                                                | Your command-line options (the scope is always `compile`; the update type is worked out from the two versions) |
| API diff           | The source-breaking Revapi differences between the two versions, as JSON (code, binary/source/semantic severity, old and new element, element type, description) | API analysis, section 8.1                                                                                      |
| Usage evidence     | One line per use of the library (file, line, kind, symbol, "uncertain" flag), then the unresolved items                                                          | Usage analysis, section 8.2                                                                                    |
| Project files      | Full contents of every file that imports the library, plus every `pom.xml` (so transitive or build-level breaks can be spotted)                                  | Your working copy                                                                                              |


It must answer with only a JSON object: `verdict` (`breaking` or `safe`), `confidence` (0 to 1), `reasoning` and the
`evidence` items it relied on. Anything else is rejected and asked again a bounded number of times. Nothing has been
compiled at this point, so the model reasons only from the API diff and your code.

### 9.2 Repair: "fix the code so it builds"

Asked by the Dependency Repair agent in a loop, only when the updated copy does not build. The prompt is rebuilt for
every attempt from the **current** state of the working copy.


| Part of the prompt    | Content                                                                                                                                                                                                   | Where it comes from                                      |
| --------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------- |
| System prompt         | The task and the rules: edit only client source, never change the dependency version, never touch or skip tests, make minimal edits, use exact-match edits or whole-file content; or ask for more context | `prompts/repair_system.txt`                              |
| Dependency update     | Coordinates, old and new version, update type, and the earlier prediction with its confidence                                                                                                             | Your options; the prediction agent                       |
| API differences       | The same source-breaking Revapi differences (at most 300)                                                                                                                                                 | API analysis                                             |
| Usage evidence        | Up to 400 usage lines, labelled with the revision they were collected at and whether that revision is still current                                                                                       | Usage analysis                                           |
| Additional context    | Results of any focused usage analysis the model asked for earlier in this attempt                                                                                                                         | Usage Analysis agent, through the Orchestrator           |
| Build diagnostics     | The latest build result of the current revision: compile errors (file, line, column, message), test failures, or a log excerpt when neither could be parsed                                               | Build Validation agent (parsed Maven output)             |
| Earlier attempts      | One line per previous attempt and why it failed (patch rejected, build still failing, no usable answer)                                                                                                   | The Repair agent's own history                           |
| Current file contents | Up to 25 files: files named in compile errors (at most 10), the files that use the library (at most 10), and any file the model asked for                                                                 | The Orchestrator's working copy, at the current revision |


The model answers with one JSON object, either:

- a **patch**: per file a list of exact `find` / `replace` edits (the `find` text must occur exactly once) or the complete
new file content; or
- a **request for more context**: files to read and/or a focused usage analysis for given files or symbols. This does not
use up an attempt; at most `context.maxRounds` (3) such rounds are allowed per attempt.

A patch is not applied blindly. The Orchestrator rejects it if it targets a stale revision, edits tests, `.git` or `target`,
changes the dependency version or adds test-skipping flags; a rejected patch counts as a failed attempt and its reason goes
into the "Earlier attempts" section of the next prompt. An applied patch is built by the validation agent, and its
compile errors drive the next attempt.

What the model never sees: your original project folder, files that are not listed above, test results (tests are skipped
by default), and your API key.

## 10. Tests

`mvn test` runs unit tests (JSON, POM rewriting, workspace and patch policy, Revapi/Maven/LLM parsing, package-prefix
resolution, build classification) and end-to-end tests that start all six agents on JADE with scripted fake tools: repair
accepted, prediction-only, budget exhausted, invalid request, predicted-safe accepted after one build, a wrong "safe"
prediction that is repaired, and the report file.

## 11. Known limits

- Confirmed on a real machine: the build with the Maven Central JADE, agent start-up, jar download, Revapi, PMD, OpenRouter
prediction, and a full repair on the `sample-project/breaking-reactor-gke` demo (`ACCEPTED_REPAIRED` after one attempt).
- The prediction confidence is model-reported and uncalibrated. A small model such as `gpt-4.1-nano` over-predicts
"breaking"; set `llm.model` to a stronger model for better predictions and repairs.
- Libraries whose main jar has no classes (Kotlin multiplatform artifacts such as OkHttp 5's `okhttp`) cannot be analysed,
and fixing such an update needs a dependency change, which the repair agent is not allowed to make.
- Builds skip tests by default, so a repair is accepted when the project builds, not when its tests pass.
- Only Maven projects are supported.


# Demo projects (copied from the SAFE dataset; SAFE itself is untouched)

The breaking demo is a Jenkins plugin (parent POM 5.8, Java 17 or newer; the first build downloads many Jenkins artifacts and takes a few minutes); the safe demo needs **JDK 21**. Both are real Dependabot updates from `SAFE/dataset/java`. The copies have the dependency set back to the
**previous** version (the dataset stores the post-update state), so the system applies the update itself.
`.git` and `target` were left out.


| Folder                  | Dependency update                                         | SAFE label                                          | What to expect                                                                                                                                               |
| ----------------------- | --------------------------------------------------------- | --------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `breaking-reactor-gke/` | `io.projectreactor:reactor-core` 3.4.3 -> 3.7.9 (minor)   | breaking (`google-kubernetes-engine-plugin` PR 432) | prediction `breaking`; `Schedulers.elastic()` in `VerificationTask.java` no longer exists; the repair agent should replace it (e.g. with `boundedElastic()`) |
| `safe-elf4j-guava/`     | `com.google.guava:guava` 33.4.8-jre -> 33.5.0-jre (minor) | safe (`elf4j-engine` PR 229)                        | prediction `safe`; build and tests pass without code changes                                                                                                 |


Run from the `project/` folder after `mvn clean package` and `export OPENROUTER_API_KEY=...`:

```
# breaking update: predict, then repair
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project sample-project/breaking-reactor-gke \
  --dependency io.projectreactor:reactor-core --from 3.4.3 --to 3.7.9 --mode update-and-repair

# safe update
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project sample-project/safe-elf4j-guava \
  --dependency com.google.guava:guava --from 33.4.8-jre --to 33.5.0-jre --mode update-and-repair
```

Add `--mode prediction-only` for a quick run that only predicts. The demo projects are never modified;
accepted results land in `executions/<id>/accepted/`.
# Demo projects (copied from the SAFE dataset; SAFE itself is untouched)

Both need JDK 21 or newer (the elf4j project compiles with `release 21`). Both are real Dependabot updates from `SAFE/dataset/java`. The copies have the dependency set back to the
**previous** version (the dataset stores the post-update state), so the system applies the update itself.
`.git` and `target` were left out.

| Folder | Dependency update | SAFE label | What to expect |
|---|---|---|---|
| `breaking-natty-ical4j/` | `org.mnode.ical4j:ical4j` 3.2.14 -> 4.1.1 (major) | breaking (`natty` PR 90) | prediction `breaking`; the build breaks in `IcsSearcher.java`, which the repair agent then tries to fix |
| `safe-elf4j-guava/` | `com.google.guava:guava` 33.4.8-jre -> 33.5.0-jre (minor) | safe (`elf4j-engine` PR 229) | prediction `safe`; build and tests pass without code changes |

Run from the `project/` folder after `mvn clean package` and `export OPENROUTER_API_KEY=...`:

```
# breaking update: predict, then repair
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project demo/breaking-natty-ical4j \
  --dependency org.mnode.ical4j:ical4j --from 3.2.14 --to 4.1.1 --mode update-and-repair

# safe update
java -jar target/dependency-update-mas-1.0.0-all.jar \
  --project demo/safe-elf4j-guava \
  --dependency com.google.guava:guava --from 33.4.8-jre --to 33.5.0-jre --mode update-and-repair
```
Add `--mode prediction-only` for a quick run that only predicts. The demo projects are never modified;
accepted results land in `executions/<id>/accepted/`.

# Run report: breaking-reactor-gke

| | |
|---|---|
| Project folder (relative) | `sample-project/breaking-reactor-gke` |
| Dependency | `io.projectreactor:reactor-core` |
| Update | `3.4.3` -> `3.7.9` |
| Mode | UPDATE_AND_REPAIR |
| Execution id | exe-9a7f1f3cab0c |
| Started | 2026-12-04 09:24:39 MST |
| Duration | 133 s |
| **Outcome** | **ACCEPTED_REPAIRED** |

the update was repaired in 1 attempt(s) and validated; repaired copy retained

## Prediction

- Classification: **breaking** (model-reported confidence 0.9, uncalibrated)
- Model: openrouter:openai/gpt-4.1-nano
- Explanation: The project directly uses the 'reactor-core' library and references multiple methods and classes that have been removed in the new version, including Flux and Mono methods related to subscriberContext and deferWithContext, which are marked as breaking changes. The usage in VerificationTask.java explicitly calls Flux and Schedulers members, which are affected by the removal of key methods and classes. Although some removed classes are not directly used, the removal of core methods indicates a high risk of breakage. The confidence is high due to direct usage and API changes.
- Evidence:
  - java.method.removed
  - java.class.removed
  - src/main/java/com/google/jenkins/plugins/k8sengine/VerificationTask.java
  - src/main/java/com/google/jenkins/plugins/k8sengine/VerificationTask.java:25
  - src/main/java/com/google/jenkins/plugins/k8sengine/VerificationTask.java:26
  - src/main/java/com/google/jenkins/plugins/k8sengine/VerificationTask.java:113
  - src/main/java/com/google/jenkins/plugins/k8sengine/VerificationTask.java:116

## API analysis (Revapi)

Status COMPLETE; 197 difference(s) reported, 135 non-breaking dropped, 62 kept.

- `java.method.removed` (source: BREAKING) method <T> reactor.core.publisher.Flux<T> reactor.core.publisher.Flux<T>::deferWithContext(java.util.function.Function<reactor.util.context.Context, ? extends org.reactivestreams.Publisher<T>>)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Flux<T> reactor.core.publisher.Flux<T>::subscriberContext(java.util.function.Function<reactor.util.context.Context, reactor.util.context.Context>)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Flux<T> reactor.core.publisher.Flux<T>::subscriberContext(reactor.util.context.Context)
- `java.class.removed` (source: BREAKING) class reactor.core.publisher.FluxExtensionsKt
- `java.method.removed` (source: BREAKING) method <T> reactor.core.publisher.Mono<T> reactor.core.publisher.Mono<T>::deferWithContext(java.util.function.Function<reactor.util.context.Context, ? extends reactor.core.publisher.Mono<? extends T>>)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Mono<T> reactor.core.publisher.Mono<T>::doAfterSuccessOrError(java.util.function.BiConsumer<? super T, java.lang.Throwable>)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Mono<T> reactor.core.publisher.Mono<T>::doOnSuccessOrError(java.util.function.BiConsumer<? super T, java.lang.Throwable>)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Mono<reactor.util.context.Context> reactor.core.publisher.Mono<T>::subscriberContext()
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Mono<T> reactor.core.publisher.Mono<T>::subscriberContext(java.util.function.Function<reactor.util.context.Context, reactor.util.context.Context>)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.Mono<T> reactor.core.publisher.Mono<T>::subscriberContext(reactor.util.context.Context)
- `java.method.removed` (source: BREAKING) method reactor.core.publisher.MonoProcessor<T> reactor.core.publisher.Mono<T>::toProcessor()
- `java.class.removed` (source: BREAKING) class reactor.core.publisher.MonoExtensionsKt
- `java.class.removed` (source: BREAKING) class reactor.core.publisher.MonoWhenFunctionsKt
- `java.method.removed` (source: BREAKING) method reactor.util.context.Context reactor.core.publisher.Signal<T>::getContext()
- `java.method.removed` (source: BREAKING) method reactor.core.scheduler.Scheduler reactor.core.scheduler.Schedulers.Factory::newElastic(int, java.util.concurrent.ThreadFactory)
- `java.method.removed` (source: BREAKING) method reactor.core.scheduler.Scheduler reactor.core.scheduler.Schedulers::elastic()
- `java.method.removed` (source: BREAKING) method reactor.core.scheduler.Scheduler reactor.core.scheduler.Schedulers::newElastic(int, java.util.concurrent.ThreadFactory)
- `java.method.removed` (source: BREAKING) method reactor.core.scheduler.Scheduler reactor.core.scheduler.Schedulers::newElastic(java.lang.String)
- `java.method.removed` (source: BREAKING) method reactor.core.scheduler.Scheduler reactor.core.scheduler.Schedulers::newElastic(java.lang.String, int)
- `java.method.removed` (source: BREAKING) method reactor.core.scheduler.Scheduler reactor.core.scheduler.Schedulers::newElastic(java.lang.String, int, boolean)
- `java.class.removed` (source: BREAKING) class reactor.util.function.TupleExtensionsKt
- `java.missing.oldClass` (source: POTENTIALLY_BREAKING) missing-class io.micrometer.core.instrument.MeterRegistry
- `java.missing.newClass` (source: POTENTIALLY_BREAKING) missing-class io.micrometer.core.instrument.MeterRegistry
- `java.missing.oldClass` (source: POTENTIALLY_BREAKING) missing-class kotlin.Unit
- `java.missing.oldClass` (source: POTENTIALLY_BREAKING) missing-class kotlin.jvm.functions.Function0
- ... 37 more

## Client usage analysis

Status COMPLETE (tool: pmd); 4 reference(s) in 1 file(s).

- `src/main/java/com/google/jenkins/plugins/k8sengine/VerificationTask.java`

## Validation and repair

- Baseline (original version): status=PASSED, revision=r0-5a91556f1194, tests executed=105 failed=0 errors=0 skipped=0
- Repair: SUCCESS_REPAIRED, 1 attempt(s) - build and tests pass after 1 repair attempt(s)
- Final build of the updated/repaired copy: status=PASSED, revision=r2-c5cce55183b3, tests executed=105 failed=0 errors=0 skipped=0
- Accepted copy (relative): `executions/exe-9a7f1f3cab0c/accepted`
- Accepted revision: r2-c5cce55183b3
- Logs and patches: `executions/exe-9a7f1f3cab0c/`

The original project folder is never modified by the run.

# Run report: breaking-okhttp-commons

| | |
|---|---|
| Project folder (relative) | `demo/breaking-okhttp-commons` |
| Dependency | `com.squareup.okhttp3:okhttp` |
| Update | `4.12.0` -> `5.2.0` |
| Mode | UPDATE_AND_REPAIR |
| Execution id | exe-e7f902cc75b1 |
| Started | 2026-11-21 12:01:10 MST |
| Duration | 82 s |
| **Outcome** | **REJECTED_REPAIR_EXHAUSTED** |

the repair limit of 5 attempt(s) was reached without a passing build

## Prediction

- Classification: **breaking** (model-reported confidence 0.9, uncalibrated)
- Model: openrouter:openai/gpt-4.1-nano
- Explanation: The API diff indicates that the upgrade from 4.12.0 to 5.2.0 involves the removal of numerous core classes and interfaces from okhttp3, which are not referenced in the project's source code but are likely used transitively or internally. The project does not directly reference okhttp3 classes, but the significant breaking API changes suggest that the upgrade could break runtime behavior or transitive dependencies. The build files do not show any explicit version constraints that would prevent issues, and the absence of direct usage in source code increases uncertainty, but the extensive removal of classes indicates a high risk of breakage.
- Evidence:
  - java.class.removed
  - pom.xml

## API analysis (Revapi)

Status COMPLETE; 151 difference(s) reported, 23 non-breaking dropped, 128 kept.

- `java.class.removed` (source: BREAKING) class okhttp3.Address
- `java.class.removed` (source: BREAKING) interface okhttp3.Authenticator
- `java.class.removed` (source: BREAKING) class okhttp3.Cache
- `java.class.removed` (source: BREAKING) class okhttp3.CacheControl
- `java.class.removed` (source: BREAKING) interface okhttp3.Call
- `java.class.removed` (source: BREAKING) interface okhttp3.Callback
- `java.class.removed` (source: BREAKING) class okhttp3.CertificatePinner
- `java.class.removed` (source: BREAKING) class okhttp3.Challenge
- `java.class.removed` (source: BREAKING) class okhttp3.CipherSuite
- `java.class.removed` (source: BREAKING) interface okhttp3.Connection
- `java.class.removed` (source: BREAKING) class okhttp3.ConnectionPool
- `java.class.removed` (source: BREAKING) class okhttp3.ConnectionSpec
- `java.class.removed` (source: BREAKING) class okhttp3.Cookie
- `java.class.removed` (source: BREAKING) interface okhttp3.CookieJar
- `java.class.removed` (source: BREAKING) class okhttp3.Credentials
- `java.class.removed` (source: BREAKING) class okhttp3.Dispatcher
- `java.class.removed` (source: BREAKING) interface okhttp3.Dns
- `java.class.removed` (source: BREAKING) class okhttp3.EventListener
- `java.class.removed` (source: BREAKING) class okhttp3.FormBody
- `java.class.removed` (source: BREAKING) class okhttp3.Handshake
- `java.class.removed` (source: BREAKING) class okhttp3.Headers
- `java.class.removed` (source: BREAKING) class okhttp3.HttpUrl
- `java.class.removed` (source: BREAKING) interface okhttp3.Interceptor
- `java.class.removed` (source: BREAKING) class okhttp3.MediaType
- `java.class.removed` (source: BREAKING) class okhttp3.MultipartBody
- ... 103 more

## Client usage analysis

Status COMPLETE (tool: pmd); 0 reference(s) in 0 file(s).


## Validation and repair

- Baseline (original version): status=PASSED, revision=r0-311b4bf97f6d, tests executed=28 failed=0 errors=0 skipped=0
- Repair: EXHAUSTED, 5 attempt(s) - the repair limit of 5 attempt(s) was reached without a passing build
- Final build of the updated/repaired copy: not run
- Accepted copy (relative): none
- Logs and patches: `executions/exe-e7f902cc75b1/`

The original project folder is never modified by the run.

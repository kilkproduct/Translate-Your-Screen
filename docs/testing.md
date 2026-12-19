# Verification and device test plan

## Commands

```sh
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
./gradlew connectedDebugAndroidTest
cargo test --manifest-path native/Cargo.toml
```

The **Create App** GitHub Actions workflow installs JDK 17, Android SDK 35, Android NDK `27.2.12479018`, Rust and both Android targets; it runs Rust/JVM tests, Android lint, assembles the debug APK and runs emulator instrumentation when APK assembly succeeds. It uploads the debug APK and a diagnostics artifact (task logs, test/lint reports, toolchain versions, and failure excerpts) even when checks fail. The final workflow step reports each task's outcome and fails the run if a required check failed. The downloadable APK is a debug build, not a production-signed release. Locally, device tests require an attached API 26+ emulator/phone. The source tree contains tests for pack-catalog input validation, Rust change/mask operations, the no-pack activation gate, and three MarianMT JVM suites: SentencePiece/golden-fixture tokenization tests, Marian archive layout and pack.json invariant tests (synthetic archives, always run), and real-weight beam-search inference tests that reproduce the reference translations for all 20 golden cases. The inference and tokenizer suites skip unless `-Dmarian.model.dir` points at an extracted model directory; the workflow downloads the published release archive, verifies its SHA-256, and passes the directory so those tests run on every CI build against the desktop ONNX Runtime artifact. The same step also runs `scripts/mirror-check.py` transliterates the Kotlin tokenizer logic to Python and checks all 60 golden fixture assertions (pieces, ids, decode) against the real model before CI compiles it. `MarianBenchmarkTest`, which measures tokenizer load, cold/warm tokenization, ONNX session load, cold/warm translate (encode/beam/decode), heap use and process peak RSS, prints the table into the unit-test log, and writes `ci-logs/marian-benchmark.json` into the diagnostics artifact. Selection rationale for the tokenizer and inference runtime lives in [runtime-selection](runtime-selection.md).

## Device acceptance matrix (not yet run)

| Area | Required evidence |
| --- | --- |
| Build/install | Clean checkout Gradle task output and APK install/launch |
| Permission/lifecycle | Deny and grant overlay; deny and grant MediaProjection; notification Stop; revoke permissions; rotate; screen lock; process/service death |
| Capture | Compare a captured frame with known visible test images; test secure content produces no unsafe assumptions |
| OCR | Latin/Chinese fixture set: small, multiline, outline/shadow, rotated, text on textured art, game UI, mixed-language, scrolling and animation |
| Translation | Install an actual signed/release pack; evaluate real sentences and named entities for all initial pairs, not merely session load |
| Inference | Run airplane mode after pack install; compare CPU and any future provider output, initialization, warm/cold latency, and RAM |
| Reconstruction/render | Uniform panels, gradients, detailed artwork; compare original bounds, scaled text, clipping, system bars, rotations and display density |
| Incrementality | Static frame produces no repeated recognition; small change invalidates intersecting areas; scrolling invalidates moved content without stale layers |
| Packs | Hash mismatch, truncation, cancellation, low storage, malformed JSON/ZIP, duplicate/path entries, missing model, invalid graph, replacement rollback and removal |
| Resource cleanup | Stop service, confirm capture indicator ends, overlay disappears, native inference ceases and memory returns toward baseline |
| Privacy | Inspect manifest/network; verify no request until pack UI action; export has no screenshot or recognized text |

## Environment evidence

The authoring environment had no system `java`, `gradle`, `cargo`, `rustc`, Android SDK or NDK. A JDK 17 runtime and Kotlin compiler were obtained temporarily from the allowed package registry, but Gradle distribution download failed with an SSL handshake to `services.gradle.org`. A Kotlin compiler front-end pass emitted no syntax-class diagnostics but could not resolve Android/Compose/runtime dependencies; this is not a compilation result. The authored pack-entry test methods were run through a temporary harness with local JSON/JUnit-compatible stubs (7 checks passed); this is not the real Gradle/JUnit suite and does not validate Android org.json integration. Gradle dependency resolution/build, Rust tests, Android lint, APK install, model loading, inference, screen permissions, offline mode, device diagnostics and performance benchmarks have therefore not run.

No latency, model size, storage footprint, memory peak, CPU/GPU utilization or translation-quality score is reported because none was measured on target hardware. Developer Mode reports runtime observations only; a zero or missing value is not evidence of success.

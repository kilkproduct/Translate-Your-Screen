# Translate Your Screen

An Android screen-translation utility built with Kotlin, Jetpack Compose Material 3, ML Kit on-device text recognition, ONNX Runtime, and a small Rust/JNI image-processing library.

> **Current implementation status:** this repository is a greenfield implementation with no production translation weights or published pack catalog. Source code provides an Android capture/overlay pipeline and an offline ONNX model-pack runtime, but a usable translation pack has not been supplied or real translation output verified. Screen/device builds have not run in the authoring environment. Read [Known limitations](#known-limitations) before use.

## Product behavior

1. The user chooses Chinese → English, English → Chinese, or Spanish → Chinese and explicitly installs a matching pack.
2. The user grants Android's MediaProjection capture consent and the special overlay permission.
3. A foreground service captures display frames, compares changed 96-pixel tiles in Rust, recognizes text only in changed/expanded regions with on-device ML Kit, and groups output by ML Kit text block.
4. A local ONNX causal model translates the block. A Rust diffusion pass attempts to cover the original text in a crop. A touch-through Android overlay draws the cleaned crop and replacement text.
5. Stopping capture removes the overlay and releases the projection, virtual display, reader and recognizers.

Android does not allow an ordinary app to alter another app's framebuffer. The app therefore composes a compliant overlay; DRM/protected surfaces may be absent, and textured backgrounds are not reliably reconstructable with the included local diffusion method. To permit touch pass-through under Android 12+ obscuring-window limits, the overlay uses the platform-reported maximum opacity capped at 0.8 (it is opaque on older Android versions), so source pixels can remain faintly visible on modern versions. Text is left visible rather than covered when translation or reconstruction fails. Whether a device includes the app's overlay in its full-display MediaProjection frames has not been verified; if it does, self-capture can affect later frame processing.

## Build

Requirements: JDK 17, Android SDK platform 35, Android NDK `27.2.12479018`, Rust toolchain with the `aarch64-linux-android` and `x86_64-linux-android` targets, and internet access during the first Gradle dependency resolution. The configured native ABIs are arm64-v8a and x86_64 (the latter is primarily for emulators).

```sh
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
./gradlew connectedDebugAndroidTest  # with an API 26+ device/emulator
```

Install a generated debug APK with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. No APK is committed or included in this source tree.

`gradlew` and its wrapper JAR are from the official Gradle 8.10.2 source tree; the wrapper distribution is pinned to Gradle 8.7 for AGP 8.6.1. AGP/Kotlin/Compose/runtime versions are in the Gradle files. The GitHub Actions workflow named **Create App** runs on pushes, pull requests and manual dispatch. It runs Rust/JVM tests and Android lint, builds a debug APK, then runs emulator instrumentation when assembly succeeds. Download `translate-your-screen-debug-apk` from the workflow run's **Artifacts** section. If a check fails, `create-app-diagnostics` contains logs, test/lint reports, toolchain details and failure excerpts. The workflow still uploads diagnostics and reports every check result before failing the run. The APK is debug-signed for testing, not a production release.

## Language packs

Production translation weights are **not bundled**. Pack discovery and download are initiated only by tapping **Check available packs** or a specific pack's download button. The app checks GitHub Releases for `packs-index.json` and then installs a named ZIP with declared length and SHA-256 verification. Downloads are staged in app-private storage, extracted with an allowlist and size limits, checked for model/vocabulary integrity, and the ONNX model is opened before activation. Activation uses a same-filesystem directory swap with rollback to the prior pack on failure. Cancellation removes the partial download; automatic resume is not implemented.

See [Language pack format](docs/language-pack-format.md) for the exact archive contract and ONNX graph requirements. The project has no release assets or production pack weights at present, so the pack screen may correctly show an empty catalog. A model must be trained/exported for the specified causal WordPiece contract; the runtime is not compatible with arbitrary ONNX translation models.

## Privacy and permissions

- All OCR, translation, frame comparison and reconstruction run locally after model installation.
- Internet permission is present solely for explicit release-catalog and model-pack requests. There are no analytics, telemetry uploads, ads, accounts, cloud inference or automatic downloads.
- MediaProjection consent is requested on every new capture session after the user taps Start. Android's special display-over-other-apps access is explained before opening system settings. On Android 13+, notification permission is explained and requested only when the user starts capture; declining does not block capture, but Android may hide the ongoing notification from the drawer (the in-app Stop action remains available). No camera, contacts, location, microphone, broad storage, or accessibility-service permissions are requested. Internet is a normal permission used only for explicit pack actions.
- Diagnostic export omits screenshots, recognized text and the runtime error string. PSS is sampled from `Debug.getPss`; stage timings are measured in-process. CPU/GPU utilization is not measured.

## Tests

- `native/src/lib.rs` has Rust unit tests for changed-tile coalescing, invalid buffers, conservative mask rejection and reconstruction.
- `app/src/test` tests language-pack catalog validation.
- `app/src/androidTest` covers the no-pack activation gate on a device/emulator.
- A temporary Kotlin harness ran the pack-entry validation logic against local JSON/JUnit-compatible stubs; the real Gradle/JUnit suite, Rust tests, APK build, model load, actual translation, offline-device, permission and hardware benchmark have not run in this environment. See [Verification](docs/testing.md).

## Known limitations

- No pack catalog or production translation weights exist in this checkout; the core language pairs cannot translate until compatible packs are published and tested.
- The decoder adapter implements greedy inference for one explicit causal decoder layout. It uses WordPiece, a direction token and a model with `input_ids`, `attention_mask` and `logits`; it is not a universal ONNX model loader. Translation quality and latency are unverified.
- ONNX inference runs on the CPU execution provider through the Rust engine (`tys_core`), which loads the AAR's `libonnxruntime.so` dynamically. NNAPI is not attempted: the Marian KV-cache shapes recompile per step and int8 `MatMulInteger` coverage is driver-dependent, and no device harness here could verify per-operator placement. Rust image processing remains CPU-only. Android Canvas may use hardware composition, which is distinct from inference acceleration.
- Text recognition is bundled ML Kit Latin/Chinese recognition; it is not scene segmentation. Rotated text, game glyphs, text with elaborate effects, paragraph/context recovery, and language mixing have no special models or device evaluations.
- Rust diffusion is a conservative local fill for small masks. It does not perform semantic or texture-aware inpainting and can reject difficult masks, leaving source text visible.
- The app has not been compiled or exercised on an Android device in this environment. Build/install, MediaProjection, rendering alignment, rotation, lifecycle, and all runtime performance remain unverified.
- Developer Mode is intentionally limited to real states/measurements available in the implementation; CPU/GPU utilization, visual debug masks, per-operator provider placement and broad pipeline inspection are not implemented. Translation reports the Rust engine's backend string (CPU) and the measured encode/beam timings; no accelerator execution is claimed.

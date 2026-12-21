# Translate Your Screen

An experimental native Android screen-translation application. It uses a user-authorized MediaProjection foreground service, local ML Kit recognition, a Rust/JNI translation engine backed by ONNX Runtime CPU, and a touch-through overlay. The intended experience is continuous translation while browsing; **stable scrolling, accurate game overlays and the performance targets are not yet verified**. It does not reproduce Google's proprietary implementation.

## Use

1. Install a compatible model via **Language packs → Check packs**, or explicitly import an archive. The published reference catalog contains Chinese → English. Other pairs require a compatible installed pack; Japanese OCR is not currently configured.
2. Grant display-over-other-apps access, start translation and approve Android's screen-capture consent. A foreground-service notification and a draggable bubble are shown. Tap the bubble for pause/resume, app access and stop.
3. Open an app with capturable Chinese text. New/changed regions are recognized locally; cached exact-text translations can be reused. Secure content may not be captured. The app's own foreground UI is excluded. Translation is an approximation drawn in a separate Android overlay, not modification of another app's framebuffer.
4. Stop via the floating control, notification, app, or Android's projection controls. Reauthorization is required for another session.

Enable Developer mode in Settings to inspect event rates, counters, timing, PSS and current pipeline step. **Export privacy-safe diagnostics** saves a JSON report only when requested; it includes device model, Android version, source build revision, capture dimensions, language pair, counters and bounded timing/failure summaries, but excludes screenshots, OCR/translated text and exception messages. It is not automatically uploaded.

## Privacy and limitations

OCR, inference, region comparison and reconstruction are local. The app has no accounts, ads, analytics, tracking or cloud OCR/translation; network is used only for explicit catalog and pack actions. A compatible pack must already be installed for offline translation. This offline path and continuous scrolling have not been verified end to end on the current version.

Region tracking is approximate, not optical flow. Scrolling and OCR jitter can cause flicker or incorrect associations. One native inference cannot currently be interrupted; previous device evidence includes a 37.3-second inference and a 132-second frame pass. A newer version bounds new inferences per pass, but its device performance is unmeasured. Canvas overlay positioning, background reconstruction and text fitting can be inaccurate or obscure content. Targets of P50 <300 ms, P95 <500 ms and memory <1 GB are **not demonstrated**. See [performance](docs/performance/PERFORMANCE_AND_PROFILING.md) and [test plan](docs/testing/CONTINUOUS_TRANSLATION_TEST_PLAN.md).

## Architecture and model

See [continuous architecture](docs/architecture/CONTINUOUS_TRANSLATION_ARCHITECTURE.md), [frame processing](docs/architecture/FRAME_PROCESSING_AND_CHANGE_DETECTION.md), [OCR and tracking](docs/architecture/TEXT_RECOGNITION_AND_REGION_TRACKING.md), [translation](docs/architecture/LOCAL_TRANSLATION_PIPELINE.md), [overlay](docs/architecture/OVERLAY_AND_RENDERING.md), [lifecycle](docs/architecture/ANDROID_SESSION_LIFECYCLE.md), and [language-pack format](docs/language-pack-format.md). The published reference pack originates from the CN-Miaos release named in the translation document; upstream model-weight provenance and licensing have not been independently verified. Review rights before redistribution. Source/dependency notices are in [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES.md) and [licenses](licenses/NOTICE.md).

## Build and test

The project requires JDK 17, the Android SDK matching `app/build.gradle.kts`, NDK 27.2.12479018, Rust Android targets `aarch64-linux-android` and `x86_64-linux-android`, and dependencies resolved by Gradle. Minimum Android API is 26; target is 36. See build files for actual tool versions.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
./gradlew connectedDebugAndroidTest  # connected Android device or emulator
```

The **Create App** GitHub Actions workflow builds the debug APK and runs checks. Build success does not prove live screen translation, scrolling, device memory or visual quality. Actual device scenarios and their current status are in the [test plan](docs/testing/CONTINUOUS_TRANSLATION_TEST_PLAN.md).

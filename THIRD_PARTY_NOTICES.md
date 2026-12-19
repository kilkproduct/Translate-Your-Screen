# Third-party software and licensing notes

Dependency versions below are pinned in Gradle/Cargo build files. This inventory identifies direct dependencies only; Gradle's resolved transitive dependency graph should be generated and reviewed for each release. No model weights are shipped in this repository.

| Component | Version | License / distribution note |
| --- | --- | --- |
| AndroidX Activity, Core, Lifecycle, Compose UI and Material 3 | Versions in `app/build.gradle.kts` and Compose BOM `2024.10.01` | Apache License 2.0 |
| Kotlin / kotlinx.coroutines | Kotlin 2.0.21; coroutines 1.9.0 | Apache License 2.0 |
| ONNX Runtime Android | 1.20.0 | MIT License; native runtime is packaged from the declared Maven artifact |
| ML Kit Text Recognition Latin and Chinese | 16.0.1 | Google ML Kit SDK terms apply; this is not represented as Apache/MIT software. Review Google SDK terms and GPLv3 distribution compatibility before publishing binaries |
| Rust `jni` crate | 0.21 | MIT OR Apache License 2.0 |
| Mozilla Rust Android Gradle plugin | 0.10.0 | Apache License 2.0 |
| Gradle wrapper scripts/JAR | Wrapper JAR from Gradle source tag `v8.10.2`; distribution 8.7 | Apache License 2.0 |
| JUnit | 4.13.2 | Eclipse Public License 1.0 |
| `org.json` test library | 20240303 | JSON license; test-only dependency |

The root project's existing `LICENSE` is GNU GPL version 3. ML Kit is distributed under Google SDK terms; confirm those terms are compatible with the repository's GPLv3 distribution model before publishing or redistributing the app. Runtime model licenses are independent of runtime code and must be reviewed and declared in each release pack's provenance before publishing. The absence of model files means no translation-model license is currently asserted.

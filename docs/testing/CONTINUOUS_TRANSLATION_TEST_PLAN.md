# Continuous translation test plan

Status: **not validated end-to-end** for the current implementation. JVM tests cover `SessionState`, `FrameChangeGuard`, `TextRegionTracker` and FPS arithmetic; CI builds/tests are not evidence of user-visible correctness. Hardware/ADB is not available in the development sandbox.

Prerequisites: Android 8+ ARM64, overlay permission, compatible explicitly installed zh→en model, known Chinese source content, and Developer mode. For each case save screenshots and privacy-safe diagnostics, record APK commit, device, OS and actual outcome; never upload screen captures automatically.

| Case | Procedure | Expected; current result |
| --- | --- | --- |
| Static | Approve capture, open Chinese content, wait for English overlays | Correct positions and meaningful translation; **not verified** |
| Scroll | Scroll a long Chinese page and revisit prior text | New text appears, old tracks move without needless inference; **not verified; current tracker is approximate and can flicker** |
| App switch | Switch between two capturable apps with session active | No old-app overlays; session and bubble persist; **not verified** |
| Change/disappear | Replace or remove a line | Old result disappears, changed block updates; **not verified** |
| Stop/revoke | Stop from bubble and Android projection control | Capture stops and resources are released; **not verified on device** |
| Offline | Install model, disable all networks, repeat static and scrolling | Actual OCR and translation work offline; **not verified** |
| Rotation | Rotate during slow inference | Obsolete generation is never drawn; **not verified on device** |
| Error | Remove pack / reject consent / revoke overlay | Actual failure and recovery shown; **not fully verified** |
| Stress | Repeat start/stop and scroll, record PSS and latencies | No leaks; target P50/P95/memory met; **not verified** |

Run `./gradlew testDebugUnitTest lintDebug assembleDebug` with the toolchain in README; `./gradlew connectedDebugAndroidTest` requires a connected device. Verify that returned visual evidence matches the same build and content. Do not consider successful model loading, benchmark output or a green build a substitute for these cases.

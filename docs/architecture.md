# Architecture and decisions

> Current design and limitations: see [continuous translation architecture](architecture/CONTINUOUS_TRANSLATION_ARCHITECTURE.md), [frame scheduling](architecture/FRAME_PROCESSING_AND_CHANGE_DETECTION.md), and [performance evidence](performance/PERFORMANCE_AND_PROFILING.md). The earlier design discussion below predates the newer session, retry and diagnostics changes.

## Selected end-to-end design

| Pipeline concern | Implementation | Important boundary |
| --- | --- | --- |
| Capture/lifecycle | Kotlin foreground `mediaProjection` service, `ImageReader`, `VirtualDisplay`, user consent, persistent stop notification | Android 8.0+; content protected from capture remains inaccessible |
| Frame comparison | Rust/JNI RGBA tile mean-absolute-difference, 96-pixel tiles; adjacent changed tiles coalesce to rectangles | CPU implementation, frame-sized byte-array crossing once per frame; no pixel-by-pixel JNI calls |
| Text location and OCR | Bundled ML Kit Latin and Chinese text-recognition models on changed crops | Combined detect/recognize API; not a dedicated scene detector. OCR model precision/recall has not been measured here |
| Layout | Keep ML Kit text blocks, lines and their bounding rectangles; translate each block as a contextual unit | Reading order follows ML Kit block ordering; no paragraph graph, polygon, rotation, foreground-color or semantic UI model |
| Translation | Rust (`tys_core`) engine over ONNX Runtime loaded dynamically from the AAR's `libonnxruntime.so`: MarianMT int8 encoder/decoder beam search (HF-compatible: 6 beams, length penalty 1.0, no-repeat 3-grams) for `mt-zh-en`, plus the legacy causal-decoder + line-indexed WordPiece contract with greedy decoding for older packs | CPU execution only; NNAPI is not attempted (dynamic KV-cache shapes recompile per step and MatMulInteger coverage is driver-dependent). Kotlin owns pack discovery, fingerprint caching and telemetry; tokenizer, inference and decoding live in Rust |
| Reconstruction | Per-block crop, line-box mask, Rust iterative local color diffusion; reject malformed or excessive masks | A lightweight low-texture fallback, not a general inpainting solution. Dense-mask failures use an approximate border-color fallback when possible; otherwise original content remains visible |
| Composition | Kotlin `TYPE_APPLICATION_OVERLAY`, non-focusable and non-touchable; Android 12+ uses platform maximum obscuring opacity capped at 0.8 for touch pass-through; draws reconstructed image crop plus fitted text | It cannot rewrite the target application's framebuffer. Modern Android may leave original pixels faintly visible; successful source replacement is not absolute |
| Packs | Explicit GitHub Releases discovery/download, SHA-256, strict root-entry allowlist, private staging, model-open check and same-volume activation swap | A reference zh→en pack catalog is published; its weight provenance/license remains to be independently confirmed. Interrupted downloads keep a resumable `.part` cache (byte-range resume, stale after 14 days); only fatal validation failures delete it |
| Diagnostics | Kotlin state flow, actual process PSS, per-operation elapsed times, frame/region counts, NNAPI feature/SoC report and real draw acceleration flag | CPU/GPU utilization, GPU identity, NPU identity and actual per-operator NNAPI execution are not measured |

## Technology reassessment

The image-translation problem needs localization and preserved geometry, not just strings. ML Kit Text Recognition v2 was selected as the lowest-friction Android offline Latin/Chinese detector-recognizer pair: models are brought in as declared app dependencies rather than fetched in a background network request, and its block/line rectangles give the renderer spatial anchors. The pipeline retains the original screen crop and each line box rather than flattening to a string. This is a practical mobile baseline, not an accuracy claim.

Alternatives were considered at the architecture level:

- **PaddleOCR** can provide a more configurable detector/recognizer stack and broader model choices, but adds model/runtime/ABI integration and larger resource requirements. No on-device benchmark or model was available to establish an advantage in this repository.
- **Tesseract** has mature multilingual OCR but requires trained data and offers less integrated detection/layout. It would introduce another model-pack and mask/layout problem without measured benefit here.
- **ML Kit** simplifies offline Android integration and supplies line/block structure. It is not sufficient for rotated stylized game text, semantic segmentation or complex background understanding. A specialized detector would need representative data and device benchmarks before adding model cost.

For replacement, the renderer uses only locally calculated line masks and a bounded local diffusion algorithm. Uniform panels tolerate this better than illustrated/textured scenes. A semantic image-inpainting model could improve some scenes but would add model storage, memory, latency and licensing questions; none is included or claimed.

Translation uses ONNX Runtime because the app needs an offline runtime and independently installable models, and the backend is implemented in Rust (`native/` crate `tys_core`) rather than Kotlin: the SentencePiece tokenizer (unigram lattice, `nmt_nfkc` normalizer, darts tries), the MarianMT beam search and the legacy wordpiece greedy path are direct ports of the previously verified Kotlin implementation, driven over JNI with dynamic loading of the AAR's `libonnxruntime.so`. The pack contract stays narrow — Marian MT int8 graphs plus the legacy causal-decoder format — rather than pretending arbitrary model formats are compatible. Execution is CPU-only for both formats: NNAPI is not attempted because the Marian KV-cache shapes recompile per step and MatMulInteger coverage is driver-dependent, and provider attachment would not be verifiable here anyway. Rust image operations are CPU-only as well. Accelerated Android Canvas composition is displayed separately from inference/image compute.

Accessibility/UI hierarchy was considered as a supplementary source but is not consumed by this implementation. A globally useful accessibility service requires a separate user-enabled service with broad visibility into other apps; it is unavailable for many games/custom-rendered surfaces and can expose sensitive UI text. Screen capture + visual OCR remains the sole content source here, so no accessibility coverage is claimed.

This selection is not a substitute for the missing evaluation: comparative real-device OCR accuracy, decoder translation evaluation, mask quality, model footprint, end-to-end latency and RAM were not measured. No false measurements are included.

Runtime stage timings include capture delivery age from `Image.timestamp` when nonzero, RGBA conversion, tile comparison, combined ML Kit detect/recognize, Rust-engine translation (`mtEncode`/`mtBeam`), native reconstruction, ONNX model initialization, and the eventual overlay `onDraw`. The displayed frame-pipeline duration is measured inside `FrameProcessor`, excludes capture and asynchronous Android drawing, and is not the user's full capture-to-visible end-to-end latency.

## Incremental update flow

Each acquired frame is converted once to an RGBA byte buffer. Rust samples every second pixel within each 96×96 tile, averages absolute RGB difference, compares against the configured threshold, and coalesces adjacent dirty tiles. A first frame or dimension change triggers a full processing pass. Dirty regions receive a recognition margin, overlapping areas merge, and more than twelve separated regions collapse into one bounded full-screen pass. Existing translated layers intersecting reprocessed areas are discarded; untouched layers remain cached. Translations are keyed by source, target and exact normalized block text (bounded 256-entry LRU). An unchanged frame incurs comparison and capture but no OCR, inference, reconstruction or overlay replacement.

This policy has tradeoffs: subtle pixel changes can fall below threshold; full-screen animation forces full recognition; per-crop ML Kit can split long text across boundaries. Device tests and benchmark-derived tuning remain necessary.

## JNI ownership

Kotlin owns `Bitmap`s and frame lifecycle. A frame is copied to one `ByteArray`, passed to `changedRegions`, and compared in native code. A mask/crop byte array crosses once per translated region for reconstruction. Rust validates dimensions, stride, buffer lengths and mask coverage, writes pixels in the supplied array, and returns a status/rectangle array. No native pointer survives a JNI call. JNI entry points fail closed on invalid input.

## Platform boundary and privacy

MediaProjection requires user approval and a correctly typed foreground service. A separate special overlay permission is required. The screen frame is never uploaded, diagnostics omit screenshots and text, and only the explicit pack screen performs network access. Overlay capture/rendering never claims to alter the target app's pixels; secure windows may be blank and overlays cannot guarantee background reconstruction.

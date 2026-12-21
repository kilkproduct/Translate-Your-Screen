# Continuous translation architecture

Status: experimental, not Google implementation parity. The service maintains a projection while authorized and uses a bounded latest-frame gate. Smooth scrolling, OCR quality and overlay alignment require device validation. See [test plan](../testing/CONTINUOUS_TRANSLATION_TEST_PLAN.md).

```mermaid
flowchart LR
  A[Android consent] --> B[Foreground service / MediaProjection]
  B --> C[ImageReader latest frame]
  C --> D[scene guard / busy gate]
  D --> E[Rust tile comparison]
  E --> F[ML Kit OCR on changed crops]
  F --> G[region identity + translation LRU]
  G --> H[Rust tokenizer / ONNX CPU]
  H --> I[mask / local diffusion]
  I --> J[non-touchable translation overlay]
  B --> K[draggable control overlay]
```

`ScreenTranslationService` owns projection, one virtual display, frame reader, lifecycle, overlays and backpressure. `FrameProcessor` handles regional detection, OCR, an exact-text 256-entry LRU, `TextRegionTracker`, reconstruction and publishing. `OfflineTranslator` and JNI call the Rust engine. The tracker assigns nearby equal OCR text an identity but is not optical flow and cannot guarantee stable tracking through fast scroll, occlusion, or uncertain OCR. The service rejects older generation results on major scene changes, rotation, and own-app foreground transitions. The captured content is local-only; protected content is not circumvented.

`SessionState` describes user-facing STOPPED, REQUESTING_PERMISSION, STARTING, ACTIVE, PAUSED, STOPPING and ERROR states. A session needs fresh Android consent; process death never silently resumes capture. State transitions are centralized in telemetry, although service-owned gating flags still exist to protect concurrent resource access. Start/stop failures are not proof of successful presentation; developer diagnostics distinguish events and errors. Further details: [lifecycle](ANDROID_SESSION_LIFECYCLE.md), [frame scheduling](FRAME_PROCESSING_AND_CHANGE_DETECTION.md), [OCR](TEXT_RECOGNITION_AND_REGION_TRACKING.md), [model](LOCAL_TRANSLATION_PIPELINE.md), [composition](OVERLAY_AND_RENDERING.md).

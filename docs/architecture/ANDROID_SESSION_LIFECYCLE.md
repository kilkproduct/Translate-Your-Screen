# Android capture and session lifecycle

```mermaid
stateDiagram-v2
  STOPPED --> REQUESTING_PERMISSION
  REQUESTING_PERMISSION --> STARTING: approved
  REQUESTING_PERMISSION --> STOPPED: declined
  STARTING --> ACTIVE: projection created
  STARTING --> ERROR: startup failed
  ACTIVE --> PAUSED: pause
  PAUSED --> ACTIVE: resume
  ACTIVE --> STOPPING: stop / system revoke
  PAUSED --> STOPPING: stop / system revoke
  STOPPING --> STOPPED: cleanup
```

The activity requests each new MediaProjection token via the system consent UI; permission to draw overlays is separately requested in system settings. `ScreenTranslationService` starts foreground with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`, then obtains the projection, registers a callback and creates one virtual display. Android 14+ requires one-time consent and proper foreground service type; no token is persisted or reused. Resize changes the existing display size and swaps the ImageReader surface, rather than creating another virtual display. The system stop callback ends the service. User stop, revocation and destruction release the virtual display, reader, projection, overlay windows, recognizers and translator after outstanding work finishes. Native inference is synchronous; stopping may defer closing its resources until the call returns.

A screen-geometry or large-scene change invalidates older results. The foreground service is intended to persist while other permitted apps are shown; secure surfaces may be blank, and the system can terminate a process. No unauthorized auto-restart is attempted. Existing flags also guard concurrent callbacks, so the enum alone is not the whole lifecycle synchronization mechanism. Real OEM lifecycle tests are still needed.

References: [Media projection](https://developer.android.com/media/grow/media-projection), [foreground service types](https://developer.android.com/about/versions/14/changes/fgs-types-required).

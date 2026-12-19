# Project security review checklist

## Scope and model

- [ ] Changed trust boundaries and protected assets are named.
- [ ] Input-to-use flow is traced through Kotlin, JNI, C++, staging/swap, and upstream runtime as applicable.
- [ ] Reachability is established; hypothetical controls are not added without a threat.
- [ ] Failure mode preserves prior valid data and gives bounded, non-sensitive diagnostics.

## User-selected files and parsing

- [ ] File/tree names reject unsafe components, traversal, duplicate and case-collision ambiguity.
- [ ] Directory depth, file count, copied bytes, archive entries, compressed and expanded sizes are bounded.
- [ ] Addition/multiplication/conversion is checked before bounds tests, allocation, seek, copy, or decompression.
- [ ] Offsets/ranges are ordered, in-bounds, and non-overlapping where the format requires it.
- [ ] Truncated, malformed, unsupported, and trailing data behavior is intentional.
- [ ] Compression loops guarantee input/output progress and terminate at explicit bounds.
- [ ] Font/audio/archive signatures are necessary checks but are not overstated as full validation.
- [ ] Synthetic adversarial fixtures cover boundary and malformed cases without copyrighted game data.

## Import, storage, and lifecycle

- [ ] Data stays in app-private storage; no broad storage permission is introduced.
- [ ] Staging validation completes before activation.
- [ ] Copy/flush/close errors, cancellation, low storage, process death, and swap failures preserve or restore the prior install.
- [ ] Stale staging/backup cleanup cannot delete the active install or escape its expected parent.
- [ ] Logs, tests, screenshots, and artifacts contain no user files or sensitive paths/content.

## Android and JNI/native

- [ ] Components are exported only when necessary and intent inputs are validated.
- [ ] Permissions are minimal and match actual features/API ranges.
- [ ] PendingIntent mutability/targeting and receiver registration are appropriate for supported APIs.
- [ ] JNI buffer lengths, ownership, exception translation, references, and thread affinity are explicit.
- [ ] Native cleanup is safe across pause/resume/surface destruction/focus loss/teardown.
- [ ] Compiler/linker hardening is not weakened; warnings are investigated rather than suppressed globally.

## Dependencies, CI, and release

- [ ] New dependency is necessary, licensed, maintained, and reviewed with its transitive/build-script impact.
- [ ] Gitlinks and nested submodules remain pinned; unexpected upstream changes are not silently accepted.
- [ ] GitHub Actions are least-privilege and third-party actions remain pinned to immutable commits.
- [ ] Scripts are inspected before execution; no untrusted install command is introduced.
- [ ] Secrets/keystores/tokens are never committed or printed; presence/fingerprint checks avoid disclosure.
- [ ] APK checks still reject original data and verify ABI/ELF/ZIP alignment against a real artifact.
- [ ] Dependency and notice inventories are updated when integration scope changes.

## Future network/backend features (apply only if introduced)

- [ ] Server identity/TLS, authentication, authorization, replay, timeout/retry, rate limits, and privacy are threat-modeled.
- [ ] Input/output schemas and error contracts are bounded and versioned.
- [ ] Downloads have provenance, integrity verification, legal authorization, safe storage, and rollback.

## Evidence

- [ ] Tests/scans/builds actually run are listed with exit status/scope.
- [ ] Unavailable sanitizer, device, CI, secret, or artifact checks are explicit limitations.
- [ ] No broad “secure” or “safe” claim exceeds the evidence.

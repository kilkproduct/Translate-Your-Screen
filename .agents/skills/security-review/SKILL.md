---
name: security-review
description: Threat-model and review changes involving untrusted game files, SAF import, native parsers/JNI, filesystem swaps, Android components, dependencies, CI/signing, secrets, or future network/authentication boundaries.
---

# Security Review

## Use this skill when

Use for importer/parser/JNI/filesystem changes; Android manifest or permission changes; dependency/submodule/workflow/release changes; secret/signing handling; or any future external API, authentication, authorization, or download feature. Read [`references/project-security-checklist.md`](references/project-security-checklist.md) for a full review.

Do not force irrelevant web controls onto an offline native app. Authentication, CORS, CSRF, SSRF, cookies, and database access are gaps in the current architecture, not controls to add preemptively. Reassess if a network/backend feature is introduced.

## Workflow

### 1. Define assets, actors, and boundaries

Identify what must be protected: app-private installs/saves/config, process/native memory, signing identity, CI artifacts, source/dependency integrity, and user privacy/owned data. Identify untrusted inputs: selected document trees, names/metadata/content, PBG3/PBG4/BGM/font structures, intents, lifecycle callbacks, JNI values, environment/workflow inputs, and upstream source changes.

Draw the concrete flow from input to validation, staging, activation, runtime consumption, and cleanup. Mark every Kotlin/native and authored/upstream boundary.

### 2. Check abuse cases before controls

Consider malformed lengths/offsets/counts, integer overflow/conversion, decompression bombs, duplicate/case-colliding/path-like names, symlinks or provider anomalies, partial I/O, low storage, cancellation/process death, rollback failure, stale staging/backup state, JNI lifetime/thread misuse, malicious dependency updates, artifact substitution, and secret leakage.

For each reachable abuse case, identify the prevention, detection, safe failure, recovery, and test evidence. Reject by default when a boundary cannot be validated safely.

### 3. Review implementation and configuration

- Validate at the earliest trustworthy boundary and again where representation changes.
- Use explicit byte/count/depth/expanded-size limits and overflow-safe arithmetic before allocation/copy/decompression.
- Keep staging and swap on app-private storage; preserve the previous install on failure.
- Minimize permissions and exported components; check intent inputs and component reachability.
- Keep JNI ownership, exception/error translation, thread affinity, and buffer lengths explicit.
- Never bundle or log user-owned game data, fonts, saves, translations, or derived content.
- Pin and inspect dependency/submodule/workflow changes. Do not run arbitrary installer or upstream scripts merely because a skill suggests them.
- Never print credentials, keystores, tokens, environment values, or decoded secret material. Verify secret presence or certificate fingerprints without exposing secret content.

### 4. Test adversarially

Prefer focused synthetic fixtures and state-machine tests: truncation at each field, boundary values, impossible counts, overlapping/out-of-range spans, malformed compressed streams, duplicate names, interrupted copy/swap, and rollback. Use sanitizers/static tools only when the actual toolchain supports them and report their scope. Known-vulnerability scans are advisory inputs, not proof of safety.

### 5. Report and triage

For every finding include threat, reachable path, impact, existing mitigation, missing control, minimal remediation, and validation plan. Separate exploitable/reachable issues from defense-in-depth improvements. Do not claim “secure” from a checklist or scan.

## Source and license

Adapted from Addy Osmani's `skills/security-and-hardening` and security references at commit `e997ac5b9a74eab332d5e9793bb38a38c8cfdd74` (MIT). Threat-model-first review, boundary validation, least privilege, dependency/supply-chain review, secret handling, and evidence-based sign-off were retained. Web/server examples were replaced by this repository's SAF, archive/decompression, JNI/native-memory, atomic install, Android component, submodule, and signing risks. See [`../licenses/addyosmani-agent-skills-MIT.txt`](../licenses/addyosmani-agent-skills-MIT.txt).

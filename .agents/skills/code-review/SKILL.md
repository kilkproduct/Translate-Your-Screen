---
name: code-review
description: Review a proposed change or diff for correctness, architecture fit, security, tests, maintainability, performance, documentation, and evidence, with findings prioritized by concrete impact.
---

# Code Review

## Use and boundaries

Use for reviewing a diff, branch, pull request, patch, or completed implementation. Review the requested change, not the whole repository. Pair with `security-review` for trust-boundary changes and `verification-before-completion` before a completion/merge recommendation.

A review reports problems; it does not silently expand into a rewrite. Do not treat personal style preferences as defects. Project architecture and documented evidence boundaries outrank generic advice.

## Workflow

### 1. Establish intent and scope

Read the request/specification, `AGENTS.md`, selected architecture/status documents, and the complete changed files. Inspect `git diff` plus enough callers/callees, tests, configuration, and history to understand behavior. Identify generated/copied/upstream code so findings target the correct ownership layer.

### 2. Review in risk order

1. **Correctness and regressions** — wrong state transitions, lifecycle errors, parser bounds/overflow, path handling, cancellation/rollback, JNI ownership, null/error paths, ABI/API assumptions.
2. **Security and privacy** — untrusted SAF trees/archives, traversal/collisions, size/depth limits, native memory safety, exported Android components, permissions, secrets/signing, dependency and submodule provenance.
3. **Architecture** — Compose launcher versus native engine separation; title isolation; Kotlin/JNI/C++ contracts; no bundled/downloaded original data; current pre-Phase-3 gates.
4. **Tests and evidence** — behavior protected by an appropriate test; failing test observed for fixes when feasible; claims no broader than host/JVM/build/emulator/device evidence.
5. **Maintainability** — local conventions, clear names and ownership, bounded complexity, useful error context, no speculative abstraction or unrelated refactor.
6. **Performance and reliability** — only evidence-backed concerns: UI-thread blocking, Compose hot paths, unbounded copies/decompression/allocation, native-loop timing, repeated I/O, cleanup and interrupted swaps.
7. **Documentation and release integrity** — user-visible behavior, architecture/status docs, dependency inventory/notices, workflows, package checks, and release claims remain accurate.

### 3. Validate each finding

A finding must be reproducible or traceable to a concrete path. Read the exact code and check whether another guard/test already handles it. Avoid vague “could be cleaner” comments. When uncertainty remains, label it as a question or investigation item rather than a defect.

### 4. Report findings first

Order by severity:

- **Blocker:** data loss, exploitable vulnerability, broken build/core behavior, legal/provenance breach, or materially false release/playability claim.
- **High:** likely user-facing failure, significant regression, unsafe boundary, or missing protection on critical behavior.
- **Medium:** real maintainability/reliability problem with a plausible failure mode.
- **Low:** bounded improvement that is worth the diff cost.

Each finding should include location, triggering scenario, impact, and smallest credible remediation. Include open questions and validation gaps separately. If no defects are found, say so and still list residual untested risks.

## Review traps

- Inferring runtime proof from source wiring or compilation.
- Demanding web/backend patterns in a native Android/C++ project.
- Reviewing the pinned upstream engine as if every line were authored locally; identify whether the fix belongs in an overlay, adapter, or upstream.
- Suggesting a broad refactor without demonstrating why a scoped change cannot work.
- Asking for tests that merely mirror implementation or framework behavior.
- Reporting hypothetical performance or security issues without tracing reachability.

## Source and license

Adapted from Addy Osmani's `skills/code-review-and-quality` at commit `e997ac5b9a74eab332d5e9793bb38a38c8cfdd74` (MIT). Its intent-first, multi-axis, severity-ordered, concrete-findings workflow was retained. npm/web-centric checks and broad review templates were replaced with this repository's Android, Kotlin/JNI/C++ parser, submodule, licensing, and evidence concerns. See [`../licenses/addyosmani-agent-skills-MIT.txt`](../licenses/addyosmani-agent-skills-MIT.txt).

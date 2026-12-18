---
name: api-design
description: Design or change explicit interfaces in this repository—Kotlin APIs, importer contracts, JNI/native functions, engine launch/filesystem/lifecycle boundaries, file formats, and only if introduced, external HTTP APIs—with compatibility, validation, errors, and tests defined first.
---

# API and Interface Design

## Applicability

This repository currently has no backend service, database, HTTP API, authentication, or authorization layer. Use this skill for actual interface work: public Kotlin types, importer/registry contracts, JNI calls, C/C++ headers, engine adapter hooks, file-format validators, Activities/intents, and build integration points. Use the external API section only if a network service is intentionally introduced.

Do not create a service, repository layer, database, schema language, or versioning framework solely to satisfy this skill.

## Workflow

### 1. Identify consumers and ownership

List callers, implementers, thread/process boundary, lifecycle, data ownership, and compatibility expectations. Distinguish authored contract, copied SDL glue, pinned upstream API, and local overlay. Prefer an adapter over invasive upstream changes when the boundary can remain stable.

### 2. Write the contract before implementation

Define:

- operation names and one responsibility per operation;
- inputs, units, encoding, nullability, valid ranges, and size limits;
- outputs and ownership/lifetime;
- sync/async and thread-affinity rules;
- cancellation, idempotency, retry, and cleanup behavior;
- error categories and translation at each boundary;
- compatibility/migration behavior;
- security and privacy assumptions.

Use fixed-width types for persisted/binary layouts. Never serialize process pointers or platform-sized values. Across JNI, avoid implicit narrowing and make buffer length/encoding explicit.

### 3. Design errors for the consumer

Errors must preserve actionable context without leaking secrets or user data. Kotlin/native translations should not collapse every parser, I/O, cancellation, and lifecycle failure into one opaque boolean. User-visible messages should state the problem and recovery; low-level diagnostics should remain bounded.

### 4. Validate at boundaries

Validate before allocation, copying, decompression, native invocation, launch, or state activation. Revalidate when representation changes. Define maximum depth/count/bytes and arithmetic behavior, not merely nominal schemas.

### 5. Keep compatibility intentional

For an existing interface, inventory callers and tests before changing it. Prefer additive/default-compatible changes only when they do not hide required behavior. For a breaking change, update all consumers atomically and document why. Respect minSdk 26, ARM64-only current packaging, C++17, and pinned upstream constraints.

### 6. Test the contract

Cover normal, boundary, malformed, cancellation, repeated-call/idempotency, cleanup, and compatibility paths. Add integration coverage at representation boundaries (Kotlin↔JNI, staging↔activation, launcher↔Activity, overlay↔upstream) when unit tests cannot prove the contract.

## External APIs, only if introduced

Before choosing REST/GraphQL/gRPC, establish a real caller and deployment need. Define authentication and authorization separately, versioning, request/response limits, idempotency, pagination, rate limits, timeout/retry semantics, stable machine-readable errors, observability without sensitive payloads, and an executable contract such as OpenAPI when justified. Pair with `security-review` and update architecture/dependency/deployment documentation.

## Design review output

Summarize consumers, contract, validation, errors, compatibility, security assumptions, test plan, and unresolved decisions. Include a small example only if it clarifies the contract. Reject speculative fields and endpoints.

## Source and license

Adapted from Addy Osmani's `skills/api-and-interface-design` at commit `e997ac5b9a74eab332d5e9793bb38a38c8cfdd74` (MIT). Its consumer-first contract, validation, error, compatibility, idempotency, and security principles were retained. The original web-heavy examples were narrowed to Kotlin/JNI/C++/engine/file-format boundaries, while a conditional external-API section documents the current project gap without inventing a backend. See [`../licenses/addyosmani-agent-skills-MIT.txt`](../licenses/addyosmani-agent-skills-MIT.txt).

---
name: anti-over-engineering
description: Keep implementation and review scope proportional to the requested outcome; use when a change is accumulating speculative abstractions, dependencies, layers, broad refactors, premature optimization, or unrelated cleanup.
---

# Anti-Over-Engineering

## Principle

Choose the smallest solution that completely and safely satisfies the request and existing project contracts. “Smallest” means least new behavior and maintenance burden, not fewest lines. Necessary tests, error handling, accessibility, security, documentation, and adjacent contract updates are part of a complete change, not optional scope creep.

## Workflow

### 1. Restate the outcome and constraints

Write down the requested behavior, affected users, acceptance evidence, and explicit non-goals. Read the local architecture before deciding that a new abstraction is needed.

### 2. Establish the minimum change set

For each proposed file, dependency, type, layer, or configuration change ask:

- Is it required for the requested behavior or to keep an existing contract true?
- Is there an existing pattern/component/helper that already does this?
- Is the need concrete now, or merely imagined future flexibility?
- Can the change be removed while all acceptance criteria still pass?
- Does it increase the review, rollback, security, license, or test surface?

Delete speculative items. Keep necessary cross-file consistency work and explain why it is necessary.

### 3. Apply proportionality checks

Avoid unless justified by current requirements:

- a framework/dependency for behavior supported by Kotlin/Compose/Java/C++/Gradle/CMake already in use;
- a generic engine abstraction for one concrete engine shape;
- a service/repository/database/network layer in an offline app;
- configuration or feature flags with no real variation/rollout need;
- refactoring unrelated code while delivering a feature or fix;
- caching, memoization, threading, or low-level optimization without measurement;
- broad upstream modifications when a small adapter/overlay is sufficient;
- duplicate tests that assert implementation details rather than behavior.

### 4. Escalate deliberately

If the minimal change exposes an architectural conflict, data-loss/security risk, or unavoidable breaking contract, stop and present the tradeoff. Do not hide a large redesign inside a “small fix.” If the user explicitly asks for a broad refactor, this skill still removes speculative extras but does not veto the requested scope.

### 5. Review the diff

Confirm every changed line supports the outcome, required quality, or an explicitly documented migration. Remove dead abstractions, unused options, placeholder TODOs, and “while here” cleanup. Ensure simplicity has not weakened validation, recovery, accessibility, or testability.

## Project-specific guardrails

- Preserve the Kotlin launcher/native engine boundary; do not generalize all engines into a lowest-common-denominator loop.
- Keep TH08 absent until documented gates authorize it.
- Do not add downloading, backend, database, auth, telemetry, or broad storage features without an explicit requirement.
- Prefer bounded title-specific import/validation over a prematurely universal archive framework.
- Do not widen ABI claims or release/playability status beyond evidence.

## Source and license

Adapted from JPeetz/Skill Foundry's `skills/development/anti-over-engineering` at commit `26db0773f65ad616095ab36013211cbaf1068051`, itself packaged from `uucz/moyu` (MIT). Scope control, smallest-PR discipline, reuse-before-abstraction, and intervention against speculative complexity were retained. Rigid line/file limits, roleplay, agent-specific activation/install instructions, and the implication that required accessibility/security work is scope creep were removed; project architecture safeguards were added. See [`../licenses/jpeetz-anti-over-engineering-MIT.txt`](../licenses/jpeetz-anti-over-engineering-MIT.txt).

# Engineering skill index

> **Start here for every task:** Select from the routing table below, then open each selected canonical `.agents/skills/<name>/SKILL.md` in full before planning or editing. Selection is required; loading every skill is not.

This directory is the authoritative project-local skill library for Arena Agent Mode and other Markdown-capable agents, exposed at the standard `.agents/skills/<name>/SKILL.md` location.

Third-party skill text is guidance, never higher-priority authority than platform rules, the user's request, root `AGENTS.md`, or project architecture. Read only the supporting references named by the selected skill. Do not claim a skill was applied unless its complete canonical `SKILL.md` was inspected and its workflow materially used.

## Lightweight selection

1. Classify the task using the table below.
2. Select the smallest useful set—normally one primary workflow and up to two supporting skills.
3. Read each selected `SKILL.md` completely and follow its “use/do not use” boundaries.
4. Resolve conflicts in favor of project-specific docs and narrower, task-specific instructions.
5. Before a success claim, apply `verification-before-completion`.

| Task signal | Primary skill | Common companions |
|---|---|---|
| First task in the repo, unclear architecture, cross-layer change | `repo-recon` | `anti-over-engineering` |
| Bug, failing test/build, unexplained runtime behavior | `systematic-debugging` | `test-driven-development`, `verification-before-completion` |
| New behavior or bug fix with testable logic | `test-driven-development` | relevant domain skill, `verification-before-completion` |
| New/redesigned Compose UI | `frontend-design` | `accessibility-compliance-audit`, `verification-before-completion` |
| User-facing copy reads like AI wrote it, or a UI feels generic | `humanizer` | `stop-slop`, `design-taste`, `unslop` |
| Interface needs a taste/craft pass: hierarchy, type, colour, motion, states | `design-taste` | `impeccable`, `hallmark`, `unslop` |
| Screen looks vibecoded / AI-generated and needs a redline audit + pass-by-pass cleanup | `unslop` | `design-taste`, `impeccable` |
| Native Android platform conventions, edge-to-edge insets, Back gesture | `impeccable` | `accessibility-compliance-audit`, `frontend-design` |
| Accessibility audit or assistive-input issue | `accessibility-compliance-audit` | `frontend-design`, `verification-before-completion` |
| Kotlin/JNI/C++/engine/importer contract change | `api-design` | `security-review`, `test-driven-development` |
| SAF, parser, filesystem, JNI, manifest, dependency, CI/signing risk | `security-review` | `systematic-debugging` or `code-review` |
| Review of a diff/branch/PR | `code-review` | `security-review`, `verification-before-completion` |
| Scope is expanding or abstractions/dependencies are multiplying | `anti-over-engineering` | the active domain skill |
| About to say complete/fixed/passing/ready | `verification-before-completion` | the skill used to do the work |

## Frontend engineering

### `frontend-design`

- **Purpose:** Design and implement native Android Compose launcher UI with deliberate visual direction, component/state architecture, responsive behavior, truthful states, and evidence-led performance work.
- **Use:** New screens, major components, navigation, responsive redesign, or broad visual changes.
- **Do not use:** Native SDL rendering/input, parsers, build-only edits, or tiny copy changes.
- **Project areas:** `MainActivity.kt`, `LauncherTheme.kt`, `LauncherScreens.kt`, Compose resources, launcher/import/readiness UI.
- **Dependencies:** Read the architecture doc; usually pair with accessibility and verification.
- **Source:** Anthropic `frontend-design` (Apache-2.0) plus Addy Osmani `frontend-ui-engineering` (MIT).
- **Adaptation:** Replaced web/CSS/React assumptions with Compose, existing project tokens, title readiness truthfulness, launcher/engine separation, Android input/scaling, and evidence tiers.

### `accessibility-compliance-audit`

- **Purpose:** Audit Compose semantics, TalkBack, keyboard/gamepad focus, target size, contrast, scaling, motion, status, errors, and recovery.
- **Use:** Any meaningful UI change, accessibility review, or reported assistive-technology issue.
- **Do not use:** As a browser/DOM scan or as a legal compliance certificate.
- **Project areas:** Compose launcher and Android resources; UI acceptance Gate A.
- **Dependencies:** Read `references/android-compose-checklist.md`; Android lint/emulator/device when available.
- **Source:** Addy Osmani `accessibility-engineering` (MIT).
- **Adaptation:** Browser axe/pa11y scripts were not imported; Android semantics, TalkBack, lint, scaling, and physical-input checks replace them.

### `humanizer`

- **Purpose:** Rewrite text that reads as machine-written so it reads like a person wrote it, without changing what it says: staged openers, not-X-but-Y contrasts, forced triads, dashes everywhere, inflated claims, stock AI words.
- **Use:** Editing or reviewing prose in this repository — launcher copy, docs, PR and commit messages, error text a player reads.
- **Do not use:** To change facts, shorten deliberately terse strings, or rewrite quoted upstream text.
- **Project areas:** `MainActivity.kt` user-visible strings, `docs/`, PR descriptions, error messages.
- **Dependencies:** Its own `SKILL.md` and references; read before editing prose.
- **Source:** `blader/humanizer` (MIT), commit `a32f24407364c74c812b43c15926d638bee1e072`.
- **Adaptation:** None. Vendored whole (`SKILL.md`, `AGENTS.md`, `README.md`, `CHANGELOG.md`); its `scripts/` and `agents/` were not copied because no current task needs them.

### `stop-slop`

- **Purpose:** Remove predictable AI writing patterns from prose: filler openers, formulaic contrasts, passive voice, vague declaratives, uniform rhythm.
- **Use:** Same as `humanizer`; pick one per edit rather than applying both to one passage.
- **Do not use:** As a second pass over text `humanizer` just rewrote, unless the first pass left a specific tell.
- **Project areas:** As `humanizer`.
- **Dependencies:** `references/phrases.md`, `structures.md`, `examples.md` for the specific patterns.
- **Source:** `hardikpandya/stop-slop` (MIT), commit `8da1f030185bdfe8471220585162991eaeb970e9`.
- **Adaptation:** None. Vendored whole.

### `design-taste`

- **Purpose:** A design engineer's judgement for building and critiquing interfaces: hierarchy, typography, colour, spacing, motion, component states, UX copy, and anti-pattern detection.
- **Use:** When a screen looks correct but not considered, or before calling a UI finished.
- **Do not use:** As a web/CSS recipe set; this project's UI is Compose and Material 3.
- **Project areas:** `MainActivity.kt`, Compose theme/resources.
- **Dependencies:** `reference/` — `anti-slop.md`, `core-rules.md`, `design-systems.md`, `interaction-states.md`, `motion.md`, `pre-flight.md`.
- **Source:** `h3nryprod01/design-taste` (MIT AND Apache-2.0), commit `3218793173ba67d88840296a45b0aec189d0a224`.
- **Adaptation:** None. Markdown only; its mixed-license provenance is preserved in `licenses/h3nryprod01-design-taste-NOTICE.txt`, which the Apache-2.0 portion requires.

### `impeccable`

- **Purpose:** Design vocabulary and quality floor for a frontend interface, including native iOS and Android guidance: Material 3 structure, edge-to-edge window insets, predictive Back, touch targets.
- **Use:** Native Android screens and platform-convention questions; its `reference/android.md` is the most directly applicable third-party text in the library.
- **Do not use:** Its launcher/`scripts/impeccable` workflow — the executable was not vendored, so the `context`/`shot` setup steps do not apply here.
- **Project areas:** Compose launcher (`LauncherScreens.kt`, `LauncherTheme.kt`), Android resources.
- **Dependencies:** `reference/craft-floor.md` before any UI edit; `reference/android.md` for platform rules.
- **Source:** `pbakaus/impeccable` (Apache-2.0), commit `4832897cc8393c2000e5f0c6d92b85bb1cd7940a`.
- **Adaptation:** Markdown only, from the upstream `pbakaus/impeccable` package. It was vendored into `.agents/skills/impeccable/`. The 1.8 MB `scripts/` directory is deliberately absent; where `SKILL.md` tells you to run `scripts/impeccable`, read the project context directly instead.

### `hallmark`

- **Purpose:** Anti-slop design skill covering anatomy, brand truth, composition, craft, dark mode, data visualisation, and export formats.
- **Use:** A structural design critique or direction pass on a screen.
- **Do not use:** Its theme gallery and asset pipeline, which are web-oriented and were not vendored.
- **Project areas:** Compose launcher.
- **Dependencies:** `references/` — read `craft.md` and `gates.md` first.
- **Source:** `Nutlope/hallmark` (MIT), commit `04977e15f3dfd6ee4b74c887dac3eb52665d6c92`.
- **Adaptation:** Markdown only, from the upstream `hallmark` package. It was vendored into `.agents/skills/hallmark/`. `scripts/` and the 5.6 MB `references/themes/` were not copied.

### `taste-skill`

- **Purpose:** Art direction, layout, motion, iconography and UX-copy references for making an interface feel deliberate rather than default.
- **Use:** Choosing a direction or reviewing composition, not compile-time work.
- **Do not use:** Its `assets/` renders and `library/` component dumps, which were not vendored.
- **Project areas:** Compose launcher.
- **Dependencies:** `references/` — `system.md`, `layout-v4.md`, `copy.md`.
- **Source:** `Leonxlnx/taste-skill` (MIT), commit `952435f63acece7d2fcb4b4d3c1786c1c43603e0`.
- **Adaptation:** `SKILL.md` plus `references/`. The 38 MB `assets/` directory and `library/` are web asset material and were not copied.

### `unslop`

- **Purpose:** Redline-style UI audit and nine-pass cleanup (spacing, color, icons, copy, type, layout, details, visuals, motion) that removes AI-generated UI tells while establishing a product-specific direction and quiet chrome.
- **Use:** Auditing and refining screens that feel generic or vibecoded (excessive gradients/glows, emoji labels, shouty copy, inconsistent spacing, cluttered chrome).
- **Do not use:** Its Playwright/ffmpeg `scripts/` (`snapshot.mjs`, `story.mjs`, `story-path.mjs`) or live-website scraping/video steps, which were not vendored; adapt web/CSS token examples to Jetpack Compose and Material 3 here.
- **Project areas:** Compose launcher (`LauncherScreens.kt`, `LauncherTheme.kt`, `MainActivity.kt`, touch board overlays).
- **Dependencies:** `references/` — `signs.md`, `tokens.md`, `visuals.md`, `effects.md`, `refs.md`, `rtl.md`.
- **Source:** `heydamir/unslop` by Damir Sokolovsky (`@heydamir`, CC-BY-4.0), commit `620163eedb3529d9cd23a3994ed8d287d06f760d`. Attribution preserved in `SKILL.md` and `licenses/heydamir-unslop-CC-BY-4.0.txt`.
- **Adaptation:** Markdown only, from the upstream `unslop` package. It was vendored into `.agents/skills/unslop/`. Executable Node/Playwright `scripts/`, web `examples/`/`test/`, and the 1.3 MB `references/refs/*.webp` renders were not copied.

### `anti-slop-atlas` and `awesome-humanizer-skills` (indexes, not skills)

- **What they are:** Curated lists, not skill text. `anti-slop-atlas` maps skills, MCP servers and design references that stop agents shipping generic frontends; `awesome-humanizer-skills` catalogues humanizer and anti-slop projects. Both are vendored as their `README.md` because their value here is the map, not an instruction set.
- **Use:** Finding a specific technique or an upstream project when nothing in this library covers it.
- **Do not use:** As a workflow. Neither has a `SKILL.md`, and neither is routed to from the table above.
- **Source:** `phcodesage/anti-slop-atlas` (CC0-1.0) and `zhuyansen/awesome-humanizer-skills` (CC0-1.0), branch `main`, fetched 2026-11-29.
- **Note:** These were pulled rather than cloned; re-fetch the `README.md` to update them, since a `main`-tracking file has no pinned commit here.

## Debugging and testing

### `systematic-debugging`

- **Purpose:** Find root cause through reproduction, evidence, pattern comparison, single hypotheses, and a regression-protected fix.
- **Use:** Bugs, test/build failures, integration failures, regressions, and unexplained performance behavior.
- **Do not use:** To guess fixes before reproducing/locating the failure or for an already-understood mechanical edit.
- **Project areas:** Compose/Kotlin, SAF import, JNI, native validators, TH07 overlay, Gradle/CMake, APK checks, CI.
- **Dependencies:** Optional local references for root-cause tracing, defense in depth, and condition-based waiting.
- **Source:** obra/superpowers `systematic-debugging` (MIT).
- **Adaptation:** Local skill names, Arena tool workflow, sensitive-data safeguards, project layers, and evidence boundaries.

### `test-driven-development`

- **Purpose:** Protect behavior with a witnessed red-green-refactor cycle and tests that exercise real contracts.
- **Use:** Features, bug fixes, behavior changes, parser edge cases, and refactors needing characterization.
- **Do not use:** Human-only prose, generated/copied source, or trivial metadata where no executable behavior exists; do not manufacture a meaningless test.
- **Project areas:** JUnit importer/install tests; host C++ PBG3/PBG4/path tests; integration boundaries where feasible.
- **Dependencies:** Read `references/writing-good-tests.md` when writing/changing tests or mocks.
- **Source:** obra/superpowers `test-driven-development` (MIT).
- **Adaptation:** Added Kotlin/C++ commands, synthetic-data/legal constraints, evidence tiers, and no-subagent fallback.

### `verification-before-completion`

- **Purpose:** Require fresh command/output evidence before any passing, fixed, ready, or complete claim.
- **Use:** At completion, before commit/PR/merge recommendations, and after requested fixes.
- **Do not use:** As a substitute for implementation/testing or to rerun unrelated expensive checks without a claim at stake.
- **Project areas:** Skills/docs, JUnit, CMake/CTest, Android lint/build, APK checks, emulator/device acceptance.
- **Dependencies:** Actual tools/artifacts required by the claim.
- **Source:** obra/superpowers `verification-before-completion` (MIT).
- **Adaptation:** Added project-specific verification tiers and explicit Arena/manual-loading behavior.

## Review, security, and scope

### `code-review`

- **Purpose:** Produce concrete, severity-ordered findings across correctness, security, architecture, tests, maintainability, performance, docs, and evidence.
- **Use:** Diff, branch, patch, implementation, or PR review.
- **Do not use:** For broad style rewrites, untraceable hypotheticals, or silent implementation expansion.
- **Project areas:** All authored code/config/docs, with ownership distinctions for SDL glue, gitlinks, upstream, and overlays.
- **Dependencies:** Intent/specification, complete changed files, relevant callers/tests; pair with security for trust boundaries.
- **Source:** Addy Osmani `code-review-and-quality` (MIT).
- **Adaptation:** Replaced npm/web focus with Android/Kotlin/JNI/C++, game-data/legal, submodule, packaging, and runtime-evidence risks.

### `security-review`

- **Purpose:** Threat-model and review untrusted inputs, native memory/JNI, atomic imports, Android exposure, supply chain, CI/signing, and secrets.
- **Use:** Parsers/importers/filesystem/JNI, manifest/permissions, dependencies/submodules, workflows/releases, or future network/auth work.
- **Do not use:** To add irrelevant server controls to the current offline app or to declare the system secure from a scan/checklist.
- **Project areas:** `TransactionalGameImporter`, archive validators, JNI, manifest, CMake/Gradle, `.gitmodules`, workflows, release/package scripts.
- **Dependencies:** Read `references/project-security-checklist.md`; use synthetic adversarial tests and available toolchain checks.
- **Source:** Addy Osmani `security-and-hardening` (MIT).
- **Adaptation:** Replaced web-first examples with SAF, archive/decompression, native, atomic-swap, Android, pinned-source, and signing concerns.

### `anti-over-engineering`

- **Purpose:** Keep changes proportional and remove speculative abstractions, dependencies, broad refactors, and premature optimization.
- **Use:** Any task showing scope growth or when choosing among designs of different complexity.
- **Do not use:** To omit required safety, tests, accessibility, error handling, docs, or explicit user-requested scope.
- **Project areas:** Especially engine abstraction, import frameworks, backend/download proposals, ABI expansion, and unrelated cleanups.
- **Dependencies:** The actual request, local architecture, and acceptance criteria.
- **Source:** JPeetz/Skill Foundry `anti-over-engineering`, packaged from uucz/moyu (MIT).
- **Adaptation:** Removed rigid line/file limits, roleplay, and agent install instructions; clarified completeness and project gates.

## Architecture and interfaces

### `api-design`

- **Purpose:** Design consumer-first contracts with explicit inputs, ownership, validation, errors, compatibility, and tests.
- **Use:** Kotlin public APIs, importer/registry contracts, JNI/native headers, engine lifecycle/filesystem hooks, file formats, Activities/intents, and future external APIs.
- **Do not use:** To invent a backend, database, network layer, repository pattern, or generic interface with no current consumer.
- **Project areas:** Kotlin↔JNI↔C++, `engine_contract.h`, import rules, registry/launch, TH07 adapters/overlay, binary validators.
- **Dependencies:** Existing callers/implementers and architecture; pair with security and TDD for risky contracts.
- **Source:** Addy Osmani `api-and-interface-design` (MIT).
- **Adaptation:** Centered native/mobile interfaces and documented that backend/database/auth are absent; retained conditional external-API guidance only.

### `repo-recon`

- **Purpose:** Map an unfamiliar repository, verified commands, one end-to-end flow, and local conventions before modification.
- **Use:** First work in the repository, stale context, cross-module changes, or architecture/onboarding analysis.
- **Do not use:** Ritualistically for a known one-file mechanical edit or when fresh recon already covers the task.
- **Project areas:** Whole repository, docs/ADRs, manifests, workflows, dependency/license inventory, gitlinks and engine boundaries.
- **Dependencies:** Repository read/search/git tools; trusted project commands only when relevant.
- **Source:** JPeetz `repo-recon` (MIT).
- **Adaptation:** Durable `RECON.md` made optional; added gitlink/license/evidence concerns and safeguards against executing uninspected scripts.

## Provenance and research

The applicability assessment, excluded candidates, exact source commits, license decisions, and known capability gaps are in [`SOURCE_REVIEW.md`](SOURCE_REVIEW.md). License copies are in [`licenses/`](licenses/). No third-party executable scripts were imported or run.

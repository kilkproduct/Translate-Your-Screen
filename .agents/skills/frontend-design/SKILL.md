---
name: frontend-design
description: Design or substantially reshape the native Android Compose launcher with deliberate visual direction, responsive component architecture, accessible states, and measured performance while preserving the repository's established design system and engine boundaries.
---

# Frontend Design

## Use this skill when

Use for a new launcher screen, major Compose component, navigation change, visual redesign, or responsive layout change. Pair it with `accessibility-compliance-audit` and `verification-before-completion` for user-facing work.

Do not use it for a copy-only correction, native game rendering, SDL surface/input code, archive parsers, or build-only changes. Do not apply web/React patterns: this frontend is Kotlin, Jetpack Compose, Material 3, and Android resources.

## Authority and constraints

Read `LauncherTheme.kt`, `LauncherScreens.kt` and the affected Kotlin/resources before designing; that code is the design system. Project-specific requirements override generic design advice.

- Compose owns launcher/library/settings, import status, readiness, and Android coordination. It must not own a game loop.
- Native title engines keep simulation, rendering, frame timing, engine input, and game audio.
- Preserve truthful readiness: imported data, build evidence, and device-verified playability are distinct states.
- Preserve the existing visual language unless the user explicitly asks to revise it: neutral surfaces, charcoal typography, restrained indigo accent, Roboto/system sans, 8dp spacing rhythm, 4dp corners, flat outlined cards, simple outline icons, and no decorative animation.
- Support API 26+, narrow/wide layouts, light/dark themes, system font scaling, touch, keyboard, and gamepad expectations.

## Workflow

### 1. Ground the design

State the screen's audience, primary task, content hierarchy, and required states. Use real project concepts and truthful copy; do not invent playability, downloads, or bundled assets.

Inventory all states before layout work:

- initial/loading;
- empty or data-not-imported;
- import in progress, cancellation, failure, retry, and success;
- unavailable/disabled with an explanation;
- ready-to-launch only when registry conditions are met;
- configuration changes and persisted theme state.

### 2. Reuse the local system

Inspect nearby composables and theme resources. Prefer existing tokens and component patterns. Add a new abstraction only when at least two concrete call sites need the same behavior or a component boundary materially improves testing/readability.

Define state ownership and event flow before coding. Hoist state only as far as necessary; keep platform and importer operations out of presentational composables. Use stable keys for dynamic content and avoid work or allocation in hot recomposition paths unless measured.

### 3. Plan responsive composition

Describe the compact and expanded layouts before implementation. Avoid fixed dimensions for text containers and avoid assuming English text length or default font scale. Preserve a logical reading/focus order when panes or navigation rearrange.

Use structural devices to communicate hierarchy, not as decoration. Spend visual emphasis on the primary task and keep secondary metadata quiet. Copy must name user outcomes: “Import game folder,” not an implementation detail such as “Open SAF URI.”

### 4. Build incrementally

Implement one state or vertical slice at a time. Keep semantics and interaction behavior in the component from the start rather than bolting accessibility on later. Do not add a dependency for styling, navigation, or animation when Compose/Material already provides the needed primitive.

### 5. Critique with evidence

Inspect rendered output when an emulator/device or preview is available. Check representative width, light/dark, large font, long/error text, progress, disabled, and focus states. A source review or successful compilation is not visual acceptance.

Measure performance before optimizing. For a suspected Compose regression, establish a reproducible interaction and use appropriate profiling/recomposition evidence; do not scatter `remember`, `derivedStateOf`, or memoization speculatively.

## Completion gate

- Architecture and launcher/engine boundaries remain intact.
- Every important user and failure state has accurate copy and an action or explanation.
- Compact/expanded, theme, font scaling, and focus order were considered.
- Accessibility requirements were applied through `accessibility-compliance-audit`.
- Relevant compile/lint/test/render checks were actually run and reported by evidence tier.
- No unrelated redesign, framework, dependency, or speculative abstraction was introduced.

## Source and license

Adapted from Anthropic's `skills/frontend-design` at commit `e4bb5d960d87126ff3b3a8af1a104b7db67560ba` (Apache-2.0) and Addy Osmani's `skills/frontend-ui-engineering` at commit `e997ac5b9a74eab332d5e9793bb38a38c8cfdd74` (MIT). The aesthetic planning/self-critique workflow and production UI principles were retained; web/CSS/React guidance was replaced by this repository's Compose architecture, established tokens, state truthfulness, and Android verification boundaries. See [`../licenses/anthropic-frontend-design-Apache-2.0.txt`](../licenses/anthropic-frontend-design-Apache-2.0.txt) and [`../licenses/addyosmani-agent-skills-MIT.txt`](../licenses/addyosmani-agent-skills-MIT.txt).

---
name: accessibility-compliance-audit
description: Audit or implement accessibility for the native Android Compose launcher, including semantics, TalkBack, focus order, keyboard/gamepad operation, touch targets, contrast, font scaling, motion, and truthful status/error communication.
---

# Accessibility Compliance Audit

## Scope

Use for Compose UI changes, accessibility reviews, release-readiness checks, or a reported assistive-technology problem. Read the complete [`references/android-compose-checklist.md`](references/android-compose-checklist.md) before an audit.

This is not a web WCAG scanner workflow. The project has no HTML DOM or browser frontend. WCAG 2.2 AA is useful guidance, but Android semantics, interaction modes, platform lint, and device/emulator testing are the relevant implementation surface. Do not claim legal compliance from automation alone.

## Audit workflow

### 1. Define the surface and evidence

List the screens, components, states, supported Android versions, input methods, and available test environment. Record whether conclusions come from source review, Android lint, Compose tests, emulator, or a physical device.

### 2. Inspect semantics and names

For every actionable or informative element, verify:

- an accessible name describes its purpose;
- role/state/value are exposed without duplicating spoken text;
- icons that convey meaning have descriptions, while decorative icons are hidden;
- custom combined rows/cards merge or clear semantics intentionally;
- headings, progress, errors, selection, and enabled/disabled state are conveyed;
- dynamic status changes are announced appropriately without noisy repetition.

Prefer visible text as the accessible name. Never encode information only by color, position, icon shape, or animation.

### 3. Inspect interaction

Trace each task without relying on precise touch. Check TalkBack swipe order, touch exploration, keyboard/gamepad focus, activation, back navigation, cancellation, and recovery after dialogs/configuration changes. A disabled launch/import action must expose why it is unavailable.

### 4. Inspect visual accessibility

Check text and meaningful icon contrast in both themes, focus indication, touch target size/spacing, clipping at increased font/display scale, orientation/width changes, and reduced-motion expectations. Use measured contrast values when tools are available; do not judge from appearance alone.

### 5. Run available checks

Run the smallest relevant checks, then broader checks when the toolchain permits:

- existing/focused Compose or JVM tests;
- `lintDebug` for Android accessibility/static findings;
- rendered inspection at representative sizes and scales;
- TalkBack and keyboard/gamepad task walkthroughs on emulator/device.

Automation finds only a subset. A lint-clean build is not a TalkBack pass, and an emulator check is not a physical-device acceptance result.

### 6. Report findings

For each finding include severity, affected location/state, user impact, reproduction, evidence, and the smallest appropriate remediation. Distinguish blockers from improvements. Do not rewrite unrelated UI during an audit.

## Completion gate

- Checklist fully reviewed for the changed surface.
- Critical tasks are named, ordered, operable, and recoverable.
- Light/dark and large-text behavior are covered.
- Evidence tier and untested areas are explicit.
- No compliance claim exceeds the checks actually performed.

## Source and license

Adapted from Addy Osmani's `skills/accessibility-engineering` and its accessibility checklist at commit `e997ac5b9a74eab332d5e9793bb38a38c8cfdd74` (MIT). The audit-first, automation-plus-manual-testing, WCAG-baseline, and evidence-reporting principles were retained. Browser-only axe/pa11y scripts and DOM guidance were intentionally not imported; they do not apply to this native Compose app. Android semantics, TalkBack, font scaling, keyboard/gamepad, lint, and truthful evidence tiers replace them. See [`../licenses/addyosmani-agent-skills-MIT.txt`](../licenses/addyosmani-agent-skills-MIT.txt).

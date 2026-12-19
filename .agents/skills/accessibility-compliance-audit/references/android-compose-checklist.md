# Android Compose accessibility checklist

Load this checklist when applying `accessibility-compliance-audit`.

## Names, roles, state, and announcements

- [ ] Interactive controls have concise, unique accessible names that describe outcomes.
- [ ] Visible labels are reused when possible; content descriptions do not duplicate text.
- [ ] Decorative images/icons are excluded from semantics; meaningful ones are named.
- [ ] Role, selected/checked/expanded/disabled state, progress, and values are exposed.
- [ ] Headings and logical groups aid navigation without over-merging unrelated controls.
- [ ] Import progress, completion, cancellation, and failure updates are announced at useful moments, not on every noisy update.
- [ ] Errors identify the problem and a recovery action; status is not communicated by color alone.
- [ ] Unavailable game launch/import actions explain why they are unavailable.

## Focus and operation

- [ ] TalkBack order follows the visual/task order in compact and expanded layouts.
- [ ] Keyboard and gamepad focus is visible and follows a logical path.
- [ ] Every task can be completed without gestures requiring fine motor precision.
- [ ] Back, cancel, retry, dialogs, and picker returns restore focus predictably.
- [ ] Custom gestures have an accessible alternative.
- [ ] Recomposition and state changes do not unexpectedly reset focus.

## Visuals and scaling

- [ ] Normal text meets a 4.5:1 contrast target; large text meets 3:1.
- [ ] Meaningful non-text UI and focus indicators meet a 3:1 adjacent-color target.
- [ ] Light and dark palettes are checked independently, including disabled/error states.
- [ ] Touch targets are at least 48dp where practical and do not overlap.
- [ ] Text uses scalable units and remains readable at increased font/display scale.
- [ ] Text is not clipped, overlapped, or made unreachable at narrow widths/long strings.
- [ ] Motion is purposeful; nonessential motion can be avoided and no flashing hazard is introduced.

## Evidence

- [ ] Relevant Compose/JVM tests were run, where present.
- [ ] Android lint was run, where the toolchain is available.
- [ ] Representative light/dark, narrow/wide, and large-font rendering was inspected.
- [ ] TalkBack task flow was exercised on an emulator or physical device.
- [ ] Keyboard/gamepad navigation was exercised where relevant.
- [ ] Results label source-only, automated, emulator, and physical-device evidence separately.

This checklist supports an audit; it does not by itself certify WCAG, EN 301 549, ADA, or any other legal standard.

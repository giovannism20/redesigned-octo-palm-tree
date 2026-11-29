# 0025. Ask for notifications once, the first time the app opens

- **Status:** Accepted
- **Date:** 2026-11-28

## Context

Since Android 13 an app needs the listener's permission to show
notifications. Media notifications (the playback controls) show without it,
which is why R Reader never asked: [ADR 0015](0015-on-device-ocr-with-bundled-ml-kit.md)
showed the text recognition's progress in the library and let its
foreground-service notification stay hidden.

[ADR 0024](0024-render-ahead-on-battery.md) made a slow voice prepare a paused
book on battery too, in a foreground service whose notification says so. On
the test phone it ran (four cores busy) with nothing on screen, because the
permission had never been asked; the owner expected to see it.

## Decision

- The first time the app opens on Android 13 or later, it asks once to show
  notifications, unless they are already allowed. The answer is stored
  (`notifications_asked` in the settings) and the app never asks again,
  whatever the answer.
- Everything works the same without the permission: playback controls still
  show, and the preparation jobs still run, only without their notification.

## Alternatives considered

- **Never ask** — the work ahead of listening, which uses the battery, stays
  invisible.
- **Ask when a slow voice first pauses** — closer to the need, but a dialog in
  the middle of listening is more confusing for the primary user than one at
  the first start.
- **Show the preparation inside the app instead** — still possible later; it
  does not replace the system's place for ongoing work.

## Consequences

- Positive: the listener sees when the app prepares a book or recognizes a
  scanned one.
- Negative: one more question at the first start; a listener who refuses is
  not asked again (the system settings can still allow it).

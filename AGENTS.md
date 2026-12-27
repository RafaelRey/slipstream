# Working on slipstream

The one place for how to work in this repo, for people and agents alike. `CLAUDE.md` only imports
it; put new guidance here, not in agent-specific files or private notes.

slipstream bridges a phone or desktop to a CarPlay device. The main target is a motorbike (a
CFMoto 1000MT-X), so think gloves and glances; don't frame things in car terms.

## Code design
Prefer pure functions, union types (sealed types, enums, tagged unions), minimal state and minimal
side effects, in any language:
- Keep one source of truth for each fact; derive everything else from it rather than storing and
  syncing copies.
- Model a thing that is one of several cases as one union type, not several flags or nullable
  fields that can contradict each other.
- Put decisions in pure functions over plain data; keep I/O, platform calls and mutation in a thin
  shell around them. This also makes the logic testable without the platform.
- Don't merge facts that are genuinely independent just to have fewer variables.
- A value that's still being found is its own state, never a stand-in like `false`, `null`, an
  empty list or a default. Wrap it in a loading type: loading, loaded with the value, or failed
  with the error. In Kotlin that's `Loadable`; map over it rather than unwrapping early, and decide
  what loading and failure look like where the value is shown.

Settings or formats that only exist since the last release tag need no migration; check with
`git show slipstream-v<last>:<path>` before adding one.

## Comments
Terse, and only intent a reader can't get from the code: a hardware quirk, an ordering constraint,
where a value comes from. Assume the reader knows the stack (BlueZ, iAP2, AirPlay, Android). No
restating the code, no history ("used to", past bugs, captures, dates), no "do X, not Y". History
goes in `docs/`. Comments aren't evidence: verify claims against code, captures or specs.

## Wording
Compact UI copy reads as fragments, not full sentences, with no sublabel where the label speaks for
itself. Keep the shape of copy you're given. Don't use "own" as an intensifier; name the thing.

The CarPlay screen we connect to is a device, not a head unit; the phone is the phone. Exceptions:
iAP2 code, where it's the accessory and the device is us, and Android Auto's head unit server.

## Layout and design
The phone app follows Material 3 Expressive, not baseline Material 3. Match the neighbouring screens
before inventing anything:
- Where Material has an expressive component, use it over the baseline one or a hand-made one:
  connected button groups (`ConnectedChoice`) over segmented buttons, the expressive loading
  indicator (`LoadableViews.kt`) over a spinner. Check the current guidelines and the `material3`
  version in `libs.versions.toml` rather than going from memory.
- Rows go in a `SegmentedList`, with `segmentShapes` and `segmentColors`; anything else in one is a
  `segment`. `SectionCard` is for a single block of content. Gaps inside a component are the
  library's (`ListItemDefaults.SegmentedGap`, `ButtonGroupDefaults.ConnectedSpaceBetween`).
- Motion is springs from `MaterialTheme.motionScheme`: spatial specs for position, size and shape,
  effects specs for alpha and colour, which mustn't overshoot. Tweens are only for motion that's
  seeked by a gesture, sequenced, or ambient.
- Emphasis comes from shape, size and colour, kept for what matters most on the screen.
- `pageMargin` (16dp, 24dp from 600dp wide) around every page's and tab's content. `HEADING_GAP`
  between a heading or note and what it's for. 24dp between sections. Other gaps are multiples of
  4dp, and 8dp between sibling items.
- Things that belong together sit closer than things that don't: a note is nearer its title than
  the content below. Watch for 48dp touch targets stretching a row and breaking this.
- One left edge: headings, notes, cards and canvases all start at the margin. Only a heading over a
  list card is inset, to line up with the text in its rows. An icon button at the end of a row lines
  up by its icon, not its touch target.
- Use the shared pieces in `SlipstreamUi.kt` (`Page`, `Heading`, `HeadingNote`, `SegmentedList`,
  `SectionCard`). Fix spacing there, not with padding at one call site.
- Colours come from `MaterialTheme.colorScheme` and new text styles from `MaterialTheme.typography`,
  except in what's drawn for the device's screen. Cards have 28dp corners; a shape nested in one is
  concentric, its radius less by the gap.
- Touch targets are at least 48dp, even where the visible control is smaller.
- Look at a layout change on a screen, next to the sibling tabs or screens, before calling it done.

## Errors
A failure is shown as an error: `UserError` for what failed and why, `ErrorCard` on screen, an alerting
notification where the app may not be open. Something the user has yet to set up is a `SetupIssue`.
Never show a default status in place of a state that hasn't been checked.

## Commits
Terse subject, one line where it suffices. A short body only for what the diff can't show. No
AI attribution trailers.

## Build and check
- `just slipstream`: the Android app, into `target/Slipstream.apk`.
- `just slipstream-release <stream>`: `stable`, `beta [build]`, or `<name> <notes file>` for a test build of
  the pushed HEAD for someone to try. Never publish an APK by hand: CI numbers the builds.
  A strict improvement goes to main, and so the dev build, rather than a test build.
- `just lint`: clippy and detekt. Keep it clean on every change.
- Missing build dependencies on the host: `TOOLBOX_BUILD=true` runs the cargo rules in a toolbox or
  the `slipstream-dev` distrobox. Install what's missing there, and never skip a check for it.
- `just slipstream-unit-test`: JVM tests. `just slipstream-emulator-test`: emulator suites, run
  without adb root, as the app refuses a server that isn't the shell user's. The runner turns it
  off; do the same after using `adb root` by hand.
- `docs/android-behaviour.md` is the app's intended behaviour. Update it with any behaviour change.
- `just test` and `just test-run` for the Linux side; see `docs/tooling.md`.

## On a device
- After Android app changes, default to installing the updated build on the user's connected
  phone for inspection. Preserve app data and verify the installed APK, and that it's listening:
  `dumpsys activity services` has `SlipstreamService` with `isForeground=true`.
- The app's log file reads stale over adb. Live lines are in `/data/local/tmp/slipstream-system.log*`,
  written by the shell server.
- The session display outlives a session. Only `state ON` on the "slipstream" display in
  `dumpsys display` means one is live.

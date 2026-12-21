# Working on slipstream

The one place for how to work in this repo, for people and agents alike. `CLAUDE.md` only imports
it; put new guidance here, not in agent-specific files or private notes.

slipstream bridges a phone or desktop to a CarPlay head unit. The main target is a motorbike (a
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

## Commits
Terse subject, one line where it suffices. A short body only for what the diff can't show. No
AI attribution trailers.

## Build and check
- `just slipstream`: the Android app, into `target/Slipstream.apk`.
- `just lint`: clippy and detekt. Keep it clean on every change.
- `just slipstream-unit-test`: JVM tests. `just slipstream-emulator-test`: emulator suites. Both
  come with the `cfraz89/emulator-tests` branch.
- `just test` and `just test-run` for the Linux side; see `docs/tooling.md`.

## On a device
- The app's log file reads stale over adb. Live lines are in `/data/local/tmp/slipstream-system.log*`,
  written by the shell server.
- The session display outlives a session. Only `state ON` on the "slipstream" display in
  `dumpsys display` means one is live.

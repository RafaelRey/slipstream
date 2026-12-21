# Contributing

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

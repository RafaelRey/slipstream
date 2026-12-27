# Caption bars on docked apps (removed)

Docked dashboard apps used to show a caption bar, an icon and title strip along the app's top,
for a few seconds after a touch on the app. Tapping it made the app fullscreen. It was removed on
2026-12-20. The last commit with it is `10bd666`; `git show 10bd666` has the code. Read this before
building anything like it again.

## How it worked

- **The bar was home's window, not the app's.** The launcher showed a floating overlay window over
  the dock's top strip. Home sits under the docked apps, so anything drawn in home itself is covered
  by the app. That's why the bar had to be a separate always-on-top window.
- **The app made room through a task inset, not a resize.** `DisplayService.fitTasks` attached a
  `WindowInsets.Type.captionBar()` source to the docked task with
  `WindowContainerTransaction.addInsetsSource`, on the shell side (it holds `MANAGE_ACTIVITY_TASKS`).
  Inset-respecting apps then laid out below the bar without the task moving.
- **Immersive apps got a resize instead.** Apps that hide the system bars, such as DMD2, ignore
  insets entirely. For those the task was resized to start below the strip. Immersive apps were
  found by parsing `dumpsys window windows` for "Requested non-default-visibility types".
- **Reveal timing ran on the shell side.** `DisplayService` watched touch-downs inside a dock and
  kept a per-package deadline (5 s). The launcher polled `revealedApps()` every 100 ms so the bar
  appeared as the app moved under it.

## What was hard

1. **Insets frames are in display coordinates.** Passing a tile-relative frame (`[0,0][521,44]`
   instead of `[546,13][1067,57]`) half works. Android takes the inset's *height* from the frame
   alone, so apps still laid out below the bar and the bug was invisible. But bounding rects were
   computed against the wrong area, so apps that draw in the caption bar (Chrome) refused to.
   Chrome's insets logging showed result 4 before the fix and 1 after.
2. **`addInsetsSource` changes signature across releases.** Android 16 takes
   `(owner, index, type, frame, Rect[] boundingRects, flags)`; later builds take
   `InsetsBoundingRect[]`, and WM then reads only those. `hidden/Apis.kt` picks the overload at
   runtime. Android 13 has an older call whose frame coordinates aren't documented, so there the app
   was placed below the bar instead of inset.
3. **Apps drawing in the caption bar need bounding rects and tablet layout.** An app that sets
   `APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND` draws its own content in the bar and keeps clear
   of `getBoundingRects(captionBar())`. We passed home's title area as the bounding rect, and shrank
   our overlay to just the title for such apps (`captionedApps()`, found from the same `dumpsys`).
   Chrome only does this in **tablet layout**, and it decides that once at startup from the
   **display's** smallest width (600dp), ignoring the task's configuration. Benchy at ~436dp never
   qualified. It only worked at a lower density, or with `sw600dp` forced on Chrome's task.
4. **The bar's visibility drives the app's own header.** Chrome's caption UI exists only while the
   inset does, so it switched its header in and out with every reveal.
5. **Removing the inset matters as much as adding it.** A stale caption inset keeps the app pushed
   down. Each task's applied frame was cached (`insetFrames`) and removed with
   `removeInsetsSource` when the bar hid.
6. **SystemUI won't draw its own header here.** Desktop windowing notices tasks on our display but
   logs "null caption controller, skipping". So the system's app header (title, maximise, close)
   never appears, which is why we drew our own.
7. **It only works for caption bars.** Android gives freeform windows no navigation bar insets: on 16
   and 17, a `navigationBars()` source sits on the task but the app sees 0. The navbar used one until
   2026-12-23, so apps drew under it; they now end where it starts.

## Why it went

It drew attention for little use. Its one action, fullscreen, can come back some other way.

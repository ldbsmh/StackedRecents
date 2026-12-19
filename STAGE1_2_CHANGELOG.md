# Stage 1.2 — deterministic Recents card layering and cold-start diagnostics

Baseline: `StackedRecents-stage1.zip`.

## User-visible defect addressed

The reported failure is a Z-order inversion: an earlier task card can be painted above a later
card after a cold boot, while restarting Pixel Launcher through LSPosed makes the expected order
return. This is not a request to change the stack's X/Y offset direction. The required invariant is:

> In RecentsView page order, a later TaskView is drawn after (therefore above) an earlier TaskView.

## Source changes

1. `Entry.java`
   - Removed the duplicate `if (installed) return`.
   - Replaced the premature success boolean with explicit NOT_STARTED / INSTALLING / SUCCESS / FAILED
     states.
   - Mark SUCCESS only after `StackGeometry.install()` completes.
   - On failure, log the exception and mark FAILED. It deliberately does not retry in the same
     process because an earlier hook group may already have registered hooks; blind retry could
     duplicate them. A new Launcher process starts with a clean state.

2. `StackGeometry.java`
   - Added named hook-group start/success/failure logs. Independent groups are attempted so logs
     identify more than the first missing method; any core-group failure still makes installation
     report incomplete.
   - Replaced whole-ViewGroup reverse drawing (`childCount - drawingPosition - 1`) with a
     deterministic TaskView-only drawing map. Non-task child slots are preserved; TaskViews follow
     ascending RecentsView child/page index. This makes later page children draw later and appear
     above earlier page children, assuming the target Launcher uses child index as page order (the
     same assumption already used by this project in `isTaskViewVisible()` and `applyPose()`).
   - Added deduplicated diagnostics for RecentsView attach/layout, child snapshots, task IDs,
     drawing-order mapping, TaskView Z values, active-state transitions, and exceptions.

3. `BUILD.md`
   - Updated log collection instructions for cold-start diagnosis.

## Important technical boundary

This patch makes the module's requested drawing order deterministic relative to the RecentsView
child/page order. It does not prove that every Pixel Launcher build uses that order as the semantic
chronology of “previous” and “next” tasks. The target APK must confirm this. Also, Android child
Z/elevation sorting and Launcher-specific overlays can affect final compositing; the added `z=` log
helps identify that case. If the log shows correct child order but the image is still inverted,
inspect TaskView elevation/translationZ, parent clipping, and any Launcher custom drawing path.

## Verification performed in this environment

- `sh -n build.sh`: passed.
- Pure-Java tests: GeometryTest 249, OrientationTest 32, SettleTest 12 (293 total).
- ZIP integrity: passed.
- Full Android/Xposed compilation and APK signing: not run; this runtime does not contain the
  Android 37 SDK jar, Android build-tools, or Xposed API jar described in BUILD.md.
- Device behavior: not verified. Collect cold-boot and Launcher-restart logs before declaring the
  intermittent defect fixed.

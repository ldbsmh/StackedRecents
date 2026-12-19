# Stage 2 change log

Baseline: `StackedRecents-main (1).zip` (user-provided current project).

## Changes

### P0 — prevent duplicate CardSettle compensation
- The integration passed the same primary-axis value as both `natural` and `distance`.
- `CardSettle` previously absorbed both deltas independently, then `StackGeometry` applied both residuals.
- The current integration now uses one final-position residual only. The legacy `distanceResidual()` accessor remains and returns zero for compatibility.
- `StackGeometry.applyPose()` no longer adds a distance residual before geometry.
- Updated the settle regression expectation.

### P1 — cache drawing-order mapping
- Added pure-Java `TaskDrawingOrder` mapping and tests.
- `StackGeometry` caches the mapping per RecentsView and refreshes it only when the child identity/order signature changes.
- `getChildDrawingOrder()` reads the cached mapping instead of allocating two arrays and rebuilding the map for every drawing slot.
- Non-TaskView child slots remain in their original positions.

### P2 — validate persisted geometry settings
- Clamp spacing to 0.05–0.80 and scale step to 0.001–0.10.
- Prevent malformed or out-of-range Settings.System values from generating extreme geometry.

## Tests executed
- `GeometryTest`: 249 checks passed.
- `OrientationTest`: 32 checks passed.
- `SettleTest`: 12 checks passed.
- `DrawingOrderTest`: 5 checks passed.
- Total: 298 checks, 0 failures.
- `javac` compilation of pure-Java geometry/test classes passed.

## Not claimed / remaining validation
- Full Android APK build was not run because this execution environment does not contain the project's Android 37 SDK platform and Xposed API JAR.
- No Android 17 / Pixel Launcher device test was run.
- Hook installation is still not transactional: Xposed hook registration is not rolled back if a later hook group fails. The code logs each group, but safe rollback/retry requires retaining and managing each returned `XC_MethodHook.Unhook` handle and checking the target Launcher version's signatures.
- Direction is still derived from live TaskView coordinates; a stable per-RecentsView direction cache remains a separate follow-up.

# Stage 1 defect-fix notes

This patch is based on the supplied `StackedRecents-main.zip`. Existing stack geometry and layout
policy are retained; changes are limited to correctness and defensive behavior.

## Changes

1. `build.sh`: removed error-masking pipelines (`grep ... || true`) from aapt2 and javac. Resource
   compilation, manifest linking, and Java compilation now fail the script immediately when they
   fail. Java source paths are passed through an argument file.
2. `StackGeometry` / `CardSettle`: the final position residual is now added to the computed primary
   translation. A `postOnAnimation` loop keeps calling the geometry update while residuals decay,
   with at most one pending callback per RecentsView and cancellation when settling completes.
3. `StackGeometry`: launch-task mappings are refreshed even when the TaskView's visual pose has
   not changed, covering TaskView reuse with a different task ID.
4. `StackGeometry`: launch-alignment installation is isolated as optional. If its reflection hook
   fails, the core stacked-recents hooks are still installed.
5. `StackPose`: scale is clamped to `MIN_SCALE = 0.10f`, preventing zero or negative scales at
   extreme task depths.
6. Tests and build documentation: added coverage for final-position residual application and
   deep-stack scale clamping; documented the OrientationTest and current check counts.

## Verification

- `GeometryTest`: 249 checks passed.
- `OrientationTest`: 32 checks passed.
- `SettleTest`: 12 checks passed.
- `sh -n build.sh`: passed.
- Total: 293 checks, 0 failures.

## Not verified in this environment

The Android SDK `android.jar`, Android build-tools, and Xposed API jar referenced by `BUILD.md` are
not present in this runtime. Therefore a full APK build, DEX generation, APK signature verification,
reflection compatibility against the target Pixel Launcher APK, and device tests were not run.

The Xposed entry-point installation flag remains fail-closed to avoid registering duplicate hooks
if a multi-hook installation fails partway through. Automatic retry of a partially completed core
installation is intentionally not introduced here; doing that safely requires per-hook installation
tracking/rollback rather than simply resetting the flag.

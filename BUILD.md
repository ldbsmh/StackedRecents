# Build and install

## Requirements

| | |
|---|---|
| JDK | 17 (`java-21` crashes under PRoot) |
| Android SDK | build-tools 36.0.0 + platform android-37 |
| aapt2 | **aarch64 native** — see below |
| Xposed API | `api-82.jar` |

## Why not Gradle

AGP downloads an **x86_64** `aapt2` from Maven, which cannot run on an aarch64 device. The SDK
that ships with the sandbox already has an aarch64-native `aapt2`/`d8`/`apksigner`, so `build.sh`
drives those directly. If you build on a normal x86_64 machine, Gradle works fine.

## One-time setup

```sh
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
unset HTTP_PROXY HTTPS_PROXY            # an empty proxy var makes sdkmanager throw MalformedURLException

# Xposed API stubs (repo1.maven.org returns 404 for this artifact)
curl -sSL -o /tmp/api82.jar \
  https://maven.aliyun.com/repository/public/de/robv/android/xposed/api/82/api-82.jar
```

`build.sh` reads these from the environment, with defaults:

| Variable | Default |
|---|---|
| `BT` | `/opt/android-sdk/build-tools/36.0.0` |
| `AJ` | `/opt/android-sdk/platforms/android-37/android.jar` |
| `XPOSED_JAR` | `/tmp/api82.jar` |

## Build

```sh
./build.sh          # -> StackedRecents.apk
```

The first run generates `keystore.jks` next to the script. **It is gitignored on purpose** — a
committed private key lets anyone sign updates to your users. Keep your own copy if you plan to
publish releases; a new keystore means a different signing identity, so Android will refuse to
update over an APK signed with the old one.

## Test

The geometry and the jump absorber are pure Java with no Android or Xposed dependency, so they
run on a plain JVM:

```sh
mkdir -p /tmp/t
javac -d /tmp/t src/com/arkui/stackedrecents/StackPose.java \
      src/com/arkui/stackedrecents/CardSettle.java \
      test/com/arkui/stackedrecents/*.java
java -cp /tmp/t com.arkui.stackedrecents.GeometryTest   # 249 checks
java -cp /tmp/t com.arkui.stackedrecents.OrientationTest # 32 checks
java -cp /tmp/t com.arkui.stackedrecents.SettleTest     # 12 checks
```

## Install

```sh
adb install -r StackedRecents.apk
```

Then enable it: **LSPosed → Modules → Stacked Recents → tick "Pixel Launcher"**, and **restart the
launcher process**. The scope is registered at install time, so it does not take effect until the
target process restarts.

The module writes nothing to the log. To tell whether it is active, open Recents: a correctly
enabled module stacks the cards, an inactive one shows the stock carousel.


## Stage 2 notes

See `STAGE2_CHANGELOG.md` for the residual, drawing-order cache, and settings-boundary changes. Run the pure-Java `DrawingOrderTest` alongside the existing geometry, orientation, and settle tests.


## Stage 3 notes

See `STAGE3_CHANGELOG.md`. Hook registration is now tracked through `HookTransactions`; a required core-group failure rolls back all registered core hooks. The coordinate-derived page direction is deliberately unchanged in this stage.

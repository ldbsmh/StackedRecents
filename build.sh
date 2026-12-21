#!/bin/sh
# Build StackedRecents.apk inside the Minis PRoot sandbox.
#
# Two traps this script exists to avoid:
#   * java-21 dies under PRoot ("Failed to mark memory page as executable"), so pin JDK 17.
#   * AGP pulls an x86_64 aapt2 from Maven; the SDK here ships an aarch64-native one instead.
set -eu

cd "$(dirname "$0")"

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
export PATH="$JAVA_HOME/bin:$PATH"
unset HTTP_PROXY HTTPS_PROXY 2>/dev/null || true

BT=${BT:-/opt/android-sdk/build-tools/36.0.0}
AJ=${AJ:-/opt/android-sdk/platforms/android-37/android.jar}
XPOSED_JAR=${XPOSED_JAR:-/tmp/api82.jar}
KS=keystore.jks
OUT=StackedRecents.apk

[ -f "$XPOSED_JAR" ] || { echo "missing Xposed API jar: $XPOSED_JAR"; exit 1; }
[ -f "$AJ" ] || { echo "missing android.jar: $AJ"; exit 1; }

# Kept outside build/ so a clean rebuild does not destroy the signing identity.
if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
        -alias sr -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=StackedRecents" >/dev/null 2>&1
fi

rm -rf build
mkdir -p build/classes build/dex build/stage/assets

echo "== resources"
# Do not pipe build commands through grep: without pipefail that hides the real
# exit status and can produce an APK from incomplete inputs.
"$BT/aapt2" compile --dir res -o build/res.zip

echo "== compile"
# R is generated from the linked resources (aapt2 link --java) so the settings activity can use
# R.id / R.string without an Android Gradle plugin.
mkdir -p build/gen build/classes
"$BT/aapt2" link --java build/gen -o build/base.apk -I "$AJ" --manifest AndroidManifest.xml \
    build/res.zip --min-sdk-version 26 --target-sdk-version 37
find src build/gen -name '*.java' -print > build/sources.list
javac -source 8 -target 8 -bootclasspath "$AJ" -classpath "$XPOSED_JAR" \
    -d build/classes @build/sources.list

echo "== dex"
"$BT/d8" --min-api 26 --lib "$AJ" --output build/dex $(find build/classes -name '*.class')

cp build/dex/classes.dex build/stage/classes.dex
# Xposed reads the entry point from assets/xposed_init, NOT the APK root.
printf 'com.arkui.stackedrecents.Entry\n' > build/stage/assets/xposed_init

echo "== package"
python3 - <<'PY'
import zipfile
b = 'build/'
with zipfile.ZipFile(b + 'base.apk') as zin, \
     zipfile.ZipFile(b + 'unsigned.apk', 'w', zipfile.ZIP_DEFLATED) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    zout.write(b + 'stage/classes.dex', 'classes.dex')
    zout.write(b + 'stage/assets/xposed_init', 'assets/xposed_init')
PY

"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT" build/aligned.apk
"$BT/apksigner" verify "$OUT"

echo "== ok: $(pwd)/$OUT"

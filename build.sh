#!/bin/sh
# Build StackedRecents.apk inside the Minis PRoot sandbox.
#
# Signing identity (review #9): passwords come from the environment, never
# from this script.
#   STACKEDRECENTS_KEYSTORE_PASSWORD  password of ./keystore.jks
#                                     (required when that file exists)
#   STACKEDRECENTS_KEY_PASSWORD       key password
#                                     (default: same as the keystore password;
#                                     PKCS12 keystores require them to match,
#                                     so leave unset unless yours is JKS type)
#   STACKEDRECENTS_KEY_ALIAS          key alias (default: sr)
# In CI these are injected from GitHub secrets of the same names, plus
# STACKEDRECENTS_KEYSTORE_BASE64 holding the keystore file itself.
#
# If ./keystore.jks does not exist, an ephemeral key is generated in a temp
# directory (random password unless one is provided above) and deleted after
# signing. The APK installs, but its signature differs on every build, so it
# cannot upgrade an install signed with a different key.
# If ./keystore.jks exists but no password is provided, the build fails
# instead of silently falling back to an ephemeral key.
#
# Two traps this script exists to avoid:
#   * java-21 dies under PRoot ("Failed to mark memory page as executable"), so pin JDK 17.
#   * AGP pulls an x86_64 aapt2 from Maven; the SDK here ships an aarch64-native one instead.
set -eu

cd "$(dirname "$0")"

export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}
export PATH="$JAVA_HOME/bin:$PATH"
unset HTTP_PROXY HTTPS_PROXY 2>/dev/null || true

BT=${BT:-/opt/android-sdk/build-tools/36.0.0}
AJ=${AJ:-/opt/android-sdk/platforms/android-37/android.jar}
XPOSED_JAR=${XPOSED_JAR:-/tmp/api82.jar}
KS=keystore.jks
OUT=StackedRecents.apk

[ -f "$XPOSED_JAR" ] || { echo "missing Xposed API jar: $XPOSED_JAR"; exit 1; }
[ -f "$AJ" ] || { echo "missing android.jar: $AJ"; exit 1; }

# --- signing identity -------------------------------------------------------
KS_PASS=${STACKEDRECENTS_KEYSTORE_PASSWORD:-}
KEY_PASS=${STACKEDRECENTS_KEY_PASSWORD:-}
KEY_ALIAS=${STACKEDRECENTS_KEY_ALIAS:-sr}
EPHEMERAL=0
EPHEMERAL_DIR=""
cleanup_ephemeral() {
    if [ -n "$EPHEMERAL_DIR" ]; then rm -rf "$EPHEMERAL_DIR"; fi
}
trap cleanup_ephemeral EXIT

# Kept outside build/ so a clean rebuild does not destroy the signing identity.
if [ -f "$KS" ]; then
    if [ -z "$KS_PASS" ]; then
        echo "error: ./$KS exists but STACKEDRECENTS_KEYSTORE_PASSWORD is not set." >&2
        echo "Refusing to fall back to an ephemeral key: that would silently change" >&2
        echo "the signing identity and the APK could not upgrade existing installs." >&2
        echo "Provide the keystore password via the environment, e.g.:" >&2
        echo "  STACKEDRECENTS_KEYSTORE_PASSWORD=<password> ./build.sh" >&2
        echo "Optional: STACKEDRECENTS_KEY_PASSWORD (default: same as keystore" >&2
        echo "password), STACKEDRECENTS_KEY_ALIAS (default: sr)." >&2
        echo "In CI, configure the STACKEDRECENTS_KEYSTORE_PASSWORD repository secret" >&2
        echo "(Settings > Secrets and variables > Actions)." >&2
        exit 1
    fi
else
    EPHEMERAL=1
    EPHEMERAL_DIR=$(mktemp -d "${TMPDIR:-/tmp}/stackedrecents-ephemeral.XXXXXX")
    KS="$EPHEMERAL_DIR/ephemeral.jks"
    if [ -z "$KS_PASS" ]; then
        KS_PASS=$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')
    fi
    echo "======================================================================" >&2
    echo "WARNING: no stable keystore (./keystore.jks) found." >&2
    echo "Signing with an EPHEMERAL key generated for this build only; it is" >&2
    echo "deleted afterwards. This APK's signature differs from every other" >&2
    echo "build, so it cannot upgrade an existing install (uninstall first if" >&2
    echo "the install is rejected with a signature mismatch)." >&2
    echo "For a stable identity, provide ./keystore.jks and set" >&2
    echo "STACKEDRECENTS_KEYSTORE_PASSWORD (in CI: secrets" >&2
    echo "STACKEDRECENTS_KEYSTORE_BASE64 + STACKEDRECENTS_KEYSTORE_PASSWORD)." >&2
    echo "======================================================================" >&2
fi
if [ -z "$KEY_PASS" ]; then KEY_PASS=$KS_PASS; fi

# Hand passwords to keytool/apksigner through the environment, not argv.
export STACKEDRECENTS_KEYSTORE_PASSWORD=$KS_PASS
export STACKEDRECENTS_KEY_PASSWORD=$KEY_PASS

if [ "$EPHEMERAL" -eq 1 ]; then
    keytool -genkeypair -keystore "$KS" \
        -storepass:env STACKEDRECENTS_KEYSTORE_PASSWORD \
        -keypass:env STACKEDRECENTS_KEY_PASSWORD \
        -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=StackedRecents" >/dev/null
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
"$BT/apksigner" sign --ks "$KS" \
    --ks-pass env:STACKEDRECENTS_KEYSTORE_PASSWORD \
    --key-pass env:STACKEDRECENTS_KEY_PASSWORD \
    --ks-key-alias "$KEY_ALIAS" \
    --out "$OUT" build/aligned.apk
"$BT/apksigner" verify "$OUT"

if [ "$EPHEMERAL" -eq 1 ]; then
    echo "== ok (EPHEMERAL signature, not upgrade-compatible): $(pwd)/$OUT"
else
    echo "== ok: $(pwd)/$OUT"
fi

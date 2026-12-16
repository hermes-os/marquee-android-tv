#!/bin/sh
# The repository's gate: everything a change must pass before it lands.
#
#   sh tools/gate.sh
#
# Installs JDK 21 and the Android SDK outside the repository when they are
# missing (tools/toolchain.sh), then:
#   - core: the rules, the story engine and the network code on the JVM,
#     against real local DLNA/SOAP, SSDP and /api/v1 servers;
#   - app: the app state, the player rules and the D-pad Compose screens
#     under Robolectric;
#   - Android lint (warnings fail) and the Kotlin compiler (warnings fail);
#   - the debug APK, and a look inside it: package, SDK levels, the TV
#     launcher entry and banner, the interactive film's story map, the
#     signature.
set -eu
cd "$(dirname "$0")/.."
. tools/toolchain.sh
set -eu

./gradlew --no-daemon --console=plain \
    :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

apk=app/build/outputs/apk/debug/app-debug.apk
tools_dir="$ANDROID_HOME/build-tools/36.0.0"
fail() {
    echo "gate: APK check failed: $1" >&2
    exit 1
}
[ -f "$apk" ] || fail "no $apk"
badging=$("$tools_dir/aapt2" dump badging "$apk")
echo "$badging" | grep -q "^package: name='app.marquee.tv'" || fail "package name"
echo "$badging" | grep -q "^minSdkVersion:'26'" || fail "minSdk 26"
echo "$badging" | grep -q "^targetSdkVersion:'35'" || fail "targetSdk 35"
echo "$badging" | grep -q "^leanback-launchable-activity: name='app.marquee.tv.MainActivity'" || fail "Leanback launcher entry"
echo "$badging" | grep -q "^application: .*banner='res/drawable/banner.xml'" || fail "TV banner"
echo "$badging" | grep -q "uses-permission: name='android.permission.CHANGE_WIFI_MULTICAST_STATE'" || fail "multicast permission (SSDP)"
unzip -l "$apk" | grep -q "marquee/bandersnatch.json" || fail "the interactive film's story map is not packaged"
"$tools_dir/apksigner" verify "$apk" || fail "signature"
echo "gate: ok ($(du -h "$apk" | cut -f1) APK)"

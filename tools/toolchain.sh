#!/bin/sh
# Installs the build toolchain once, outside the repository, and exports it.
#
#   . tools/toolchain.sh
#
# JDK 21 (Temurin) goes to $MARQUEE_TOOLS/jdk-21 and the Android command-line
# SDK (platform 37.2, build-tools 36.0.0, platform-tools) to
# $MARQUEE_TOOLS/android-sdk. $MARQUEE_TOOLS is /cache when that folder exists
# (the workbench's persistent cache), else ~/.cache/marquee-android-tv.
# JAVA_HOME / ANDROID_HOME already set (CI) are used as they are.
set -eu

if [ -z "${MARQUEE_TOOLS:-}" ]; then
    if [ -d /cache ] && [ -w /cache ]; then
        MARQUEE_TOOLS=/cache
    else
        MARQUEE_TOOLS="$HOME/.cache/marquee-android-tv"
    fi
fi
mkdir -p "$MARQUEE_TOOLS"

JDK_URL='https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse'
CMDLINE_TOOLS_URL='https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip'
SDK_PACKAGES='platforms;android-37.2 build-tools;36.0.0 platform-tools'

fetch() { # url dest
    curl -fsSL --retry 4 --retry-delay 3 -o "$2.part" "$1"
    mv "$2.part" "$2"
}

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME:-/nonexistent}/bin/java" ]; then
    JAVA_HOME="$MARQUEE_TOOLS/jdk-21"
    if [ ! -x "$JAVA_HOME/bin/java" ]; then
        echo "toolchain: installing JDK 21 into $JAVA_HOME"
        tmp=$(mktemp -d "$MARQUEE_TOOLS/jdk.XXXXXX")
        fetch "$JDK_URL" "$tmp/jdk.tar.gz"
        tar -xzf "$tmp/jdk.tar.gz" -C "$tmp"
        rm -rf "$JAVA_HOME"
        mv "$tmp"/jdk-21* "$JAVA_HOME"
        rm -rf "$tmp"
    fi
fi
export JAVA_HOME
PATH="$JAVA_HOME/bin:$PATH"

if [ -z "${ANDROID_HOME:-}" ] || [ ! -d "${ANDROID_HOME:-/nonexistent}/platforms/android-37.2" ] || [ ! -d "${ANDROID_HOME:-/nonexistent}/build-tools/36.0.0" ]; then
    ANDROID_HOME="${ANDROID_HOME:-$MARQUEE_TOOLS/android-sdk}"
    sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
    if [ ! -x "$sdkmanager" ]; then
        echo "toolchain: installing Android command-line tools into $ANDROID_HOME"
        mkdir -p "$ANDROID_HOME/cmdline-tools"
        tmp=$(mktemp -d "$MARQUEE_TOOLS/sdk.XXXXXX")
        fetch "$CMDLINE_TOOLS_URL" "$tmp/tools.zip"
        (cd "$tmp" && unzip -q tools.zip)
        rm -rf "$ANDROID_HOME/cmdline-tools/latest"
        mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
        rm -rf "$tmp"
    fi
    if [ ! -d "$ANDROID_HOME/platforms/android-37.2" ] || [ ! -d "$ANDROID_HOME/build-tools/36.0.0" ]; then
        echo "toolchain: installing $SDK_PACKAGES"
        yes | "$sdkmanager" --sdk_root="$ANDROID_HOME" --licenses >/dev/null 2>&1 || true
        # shellcheck disable=SC2086
        "$sdkmanager" --sdk_root="$ANDROID_HOME" $SDK_PACKAGES >/dev/null 2>&1
    fi
fi
export ANDROID_HOME
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$MARQUEE_TOOLS/gradle}"
# AGP keeps its own state (debug keystore, analytics opt-out) here; $HOME
# may be read-only in a sandbox.
export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$MARQUEE_TOOLS/android-user}"
mkdir -p "$ANDROID_USER_HOME"
# Robolectric downloads its Android jars to <user.home>/.m2 at test time;
# Java's user.home is the passwd home, which a sandbox may keep read-only.
export ROBOLECTRIC_USER_HOME="${ROBOLECTRIC_USER_HOME:-$MARQUEE_TOOLS/robolectric-home}"
mkdir -p "$ROBOLECTRIC_USER_HOME"
export PATH

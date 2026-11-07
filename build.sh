#!/bin/bash
# ============================================================================
# PiashAgent (Piashlo main line) — on-device build script (Kali NetHunter chroot)
#
# What it does:
#   1. Makes sure a toolchain exists under ~/.piashagent-build-tools
#      (Temurin JDK 17, Gradle 9.3.1, Android SDK platform 36.1 + build-tools 36).
#      Anything missing is downloaded once and reused on later runs.
#   2. Generates the debug.keystore the project's debug signing config expects
#      (it is gitignored in the repo, so a fresh checkout has none).
#   3. Installs an ARM64 aapt2 and points AGP at it (AGP's own aapt2 download is
#      x86_64 and cannot execute on this ARM64 phone).
#   4. Builds the app with Gradle (assembleDebug).
#   5. Copies the APK to /sdcard/Download/PiashAgent.apk
#   6. Prints a clear SUCCESS / FAILURE verdict (with the build log tail).
#
# Usage:  bash build.sh
# ============================================================================
set -u

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJECT_DIR" || exit 1

TOOLS="$HOME/.piashagent-build-tools"
LOG="$PROJECT_DIR/build.log"
mkdir -p "$TOOLS"

JDK_URL="https://api.adoptium.net/v3/binary/latest/17/ga/linux/aarch64/jdk/hotspot/normal/eclipse"
GRADLE_URL="https://services.gradle.org/distributions/gradle-9.3.1-bin.zip"
CMDLINE_TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

dl() { # url dest
    echo ">> Downloading $2 ..."
    if command -v curl >/dev/null 2>&1; then
        curl -fL --retry 3 -o "$2" "$1"
    else
        wget -O "$2" "$1"
    fi
}

echo "============================================================"
echo " PiashAgent build — $(date)"
echo " Project: $PROJECT_DIR"
echo "============================================================"

# --- 1. JDK 17 --------------------------------------------------------------
if [ ! -x "$TOOLS/jdk17/bin/java" ]; then
    echo ">> JDK 17 not found, installing..."
    rm -rf "$TOOLS/jdk-tmp" && mkdir -p "$TOOLS/jdk-tmp"
    dl "$JDK_URL" "$TOOLS/jdk.tar.gz" || { echo "!! JDK download failed"; exit 1; }
    tar -xzf "$TOOLS/jdk.tar.gz" -C "$TOOLS/jdk-tmp" || { echo "!! JDK extract failed"; exit 1; }
    JDK_EXTRACTED="$(find "$TOOLS/jdk-tmp" -maxdepth 1 -mindepth 1 -type d | head -1)"
    rm -rf "$TOOLS/jdk17"
    mv "$JDK_EXTRACTED" "$TOOLS/jdk17"
    rm -rf "$TOOLS/jdk-tmp" "$TOOLS/jdk.tar.gz"
fi
export JAVA_HOME="$TOOLS/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
echo ">> Java: $(java -version 2>&1 | head -1)"

# --- 2. Gradle 9.3.1 -----------------------------------------------------------
if [ ! -x "$TOOLS/gradle-9.3.1/bin/gradle" ]; then
    echo ">> Gradle 9.3.1 not found, installing..."
    dl "$GRADLE_URL" "$TOOLS/gradle931.zip" || { echo "!! Gradle download failed"; exit 1; }
    (cd "$TOOLS" && unzip -q -o gradle931.zip) || { echo "!! Gradle extract failed"; exit 1; }
    rm -f "$TOOLS/gradle931.zip"
fi
GRADLE="$TOOLS/gradle-9.3.1/bin/gradle"
echo ">> Gradle: $("$GRADLE" --version 2>/dev/null | grep -m1 Gradle || echo 9.3.1)"

# --- 3. Android SDK (platform 36.1 + build-tools 36.0.0, via sdkmanager) -------
SDK="$TOOLS/android-sdk"
export ANDROID_HOME="$SDK"
export ANDROID_SDK_ROOT="$SDK"

# Pre-accept SDK licenses (standard Android SDK license hashes)
mkdir -p "$SDK/licenses"
printf '\n8933bad161af4178b1185d1a37fbf41ea5269c55\nd56f5187479451eabf01fb78af6dfcb131a6481e\n' > "$SDK/licenses/android-sdk-license"
printf '\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "$SDK/licenses/android-sdk-preview-license"
printf '\n42f532ee619a1cf6ec9473d101a8f5a07e93a08c\n' > "$SDK/licenses/android-googletv-license"
printf '\n859f317696f67ef3d7f30a50a5700a41f042736e\n' > "$SDK/licenses/android-googlexr-license"

SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$SDKMANAGER" ]; then
    echo ">> SDK cmdline-tools not found, installing..."
    dl "$CMDLINE_TOOLS_URL" "$TOOLS/cmdline-tools.zip" || { echo "!! cmdline-tools download failed"; exit 1; }
    rm -rf "$TOOLS/ct-tmp" && mkdir -p "$TOOLS/ct-tmp"
    unzip -q -o "$TOOLS/cmdline-tools.zip" -d "$TOOLS/ct-tmp" || { echo "!! cmdline-tools extract failed"; exit 1; }
    rm -rf "$SDK/cmdline-tools/latest"
    mkdir -p "$SDK/cmdline-tools"
    mv "$TOOLS/ct-tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
    rm -rf "$TOOLS/ct-tmp" "$TOOLS/cmdline-tools.zip"
fi

if [ ! -f "$SDK/platforms/android-36.1/android.jar" ] || [ ! -x "$SDK/build-tools/36.0.0/aapt2" ]; then
    echo ">> Android SDK 36.1 components missing, installing (this can take a while)..."
    yes | "$SDKMANAGER" --sdk_root="$SDK" "platforms;android-36.1" "build-tools;36.0.0" "platform-tools" > "$TOOLS/sdkmanager.log" 2>&1
    if [ ! -f "$SDK/platforms/android-36.1/android.jar" ]; then
        echo ">> android-36.1 platform not available, trying android-36..."
        yes | "$SDKMANAGER" --sdk_root="$SDK" "platforms;android-36" >> "$TOOLS/sdkmanager.log" 2>&1 || true
    fi
    tail -5 "$TOOLS/sdkmanager.log" || true
fi
printf 'sdk.dir=%s\n' "$SDK" > "$PROJECT_DIR/local.properties"
echo ">> SDK: $SDK (platforms: $(ls "$SDK/platforms" 2>/dev/null | tr '\n' ' '))"

# --- 3b. ARM64 aapt2 -----------------------------------------------------------
# AGP downloads an x86_64 aapt2, which cannot run on this ARM64 phone
# (processDebugResources dies with a shell "Syntax error"). Use the same
# community ARM64 build-tools package that the PIASH MUGEN build uses, and
# point AGP at it with android.aapt2FromMavenOverride.
AAPT2_BIN="$TOOLS/arm64bt/aapt2"
if [ ! -x "$AAPT2_BIN" ]; then
    echo ">> ARM64 aapt2 not found, installing..."
    A64_URL="https://github.com/Commit451/android-arm-build-tools/releases/download/platform-tools-36.1.0/android-build-tools-36.1.0-linux-arm64-20260522.tar.xz"
    rm -rf "$TOOLS/a64-tmp" && mkdir -p "$TOOLS/a64-tmp" "$TOOLS/arm64bt"
    dl "$A64_URL" "$TOOLS/a64.tar.xz" || { echo "!! ARM64 build-tools download failed"; exit 1; }
    tar -xJf "$TOOLS/a64.tar.xz" -C "$TOOLS/a64-tmp" || { echo "!! ARM64 build-tools extract failed"; exit 1; }
    for b in aapt2 aidl zipalign split-select; do
        f="$(find "$TOOLS/a64-tmp" -name "$b" -type f | head -1)"
        [ -n "$f" ] && cp -f "$f" "$TOOLS/arm64bt/$b" && chmod +x "$TOOLS/arm64bt/$b"
    done
    rm -rf "$TOOLS/a64-tmp" "$TOOLS/a64.tar.xz"
fi
[ -x "$AAPT2_BIN" ] || { echo "!! ARM64 aapt2 missing at $AAPT2_BIN"; exit 1; }
if command -v file >/dev/null 2>&1; then
    file "$AAPT2_BIN" | grep -qiE "aarch64|ARM" || { echo "!! aapt2 at $AAPT2_BIN is not an ARM64 binary"; exit 1; }
fi
echo ">> ARM64 aapt2: $("$AAPT2_BIN" version 2>&1 | head -1)"

# --- 3c. debug.keystore (expected by the project's debug signing config) -------
if [ ! -f "$PROJECT_DIR/debug.keystore" ]; then
    echo ">> Generating debug.keystore (standard Android debug key)..."
    "$JAVA_HOME/bin/keytool" -genkeypair -v \
        -keystore "$PROJECT_DIR/debug.keystore" \
        -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" > /dev/null 2>&1 \
        || { echo "!! debug.keystore generation failed"; exit 1; }
fi
echo ">> debug.keystore: present"

# --- 4. Build -----------------------------------------------------------------
echo ">> Building (assembleDebug)... full log: $LOG"
"$GRADLE" --no-daemon --console=plain "-Pandroid.aapt2FromMavenOverride=$AAPT2_BIN" assembleDebug > "$LOG" 2>&1
BUILD_RC=$?

APK_SRC="$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
echo "============================================================"
if [ $BUILD_RC -eq 0 ] && [ -f "$APK_SRC" ]; then
    DEST=""
    if [ -d /sdcard/Download ]; then
        cp "$APK_SRC" /sdcard/Download/PiashAgent.apk && DEST="/sdcard/Download/PiashAgent.apk"
    fi
    cp "$APK_SRC" "$PROJECT_DIR/PiashAgent.apk"
    echo " BUILD SUCCESS"
    [ -n "$DEST" ] && echo " APK copied to: $DEST"
    echo " APK also at:   $PROJECT_DIR/PiashAgent.apk"
    echo " NOTE: uninstall the old PiashAgent once before installing this one"
    echo "       (the self-build debug signature differs from the previous build)."
else
    echo " BUILD FAILED (gradle exit code $BUILD_RC)"
    echo " Last 60 lines of the build log:"
    echo "------------------------------------------------------------"
    tail -60 "$LOG"
    echo "------------------------------------------------------------"
    echo " Full log: $LOG — send this file if you need help."
fi
echo "============================================================"
exit $BUILD_RC

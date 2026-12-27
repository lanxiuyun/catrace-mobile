#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-D:/tools/jdk-17}"
export ANDROID_HOME="${ANDROID_HOME:-D:/tools/android-sdk}"
cd "$ROOT"
./gradlew.bat testDebugUnitTest lintDebug assembleDebug --console=plain
echo "APK: $ROOT/app/build/outputs/apk/debug/app-debug.apk"

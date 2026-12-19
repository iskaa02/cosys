#!/bin/zsh
# Builds a minified, signed release APK:   scripts/release-apk.sh [--install]
#   → build/Cosys-<version>.apk
# Signed with the COSYS_* key from ~/.gradle/gradle.properties, or the debug key if none is set.
set -euo pipefail
cd "${0:A:h}/.."
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home

(cd android && ./gradlew :app:assembleRelease -q)
version=$(grep -m1 'versionName' android/app/build.gradle.kts | sed -E 's/.*"(.*)".*/\1/')
mkdir -p build
apk=build/Cosys-$version.apk
cp android/app/build/outputs/apk/release/app-release.apk "$apk"
echo "Built $apk ($(du -h "$apk" | cut -f1))"

if [[ ${1:-} == --install ]]; then
  ~/Library/Android/sdk/platform-tools/adb install -r "$apk"
fi

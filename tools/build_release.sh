#!/bin/bash
# 編譯簽章好的正式版：GitHub 用的 APK、授權文件，和 Google Play 用的 AAB，放在 app/build/release/。
set -euo pipefail
cd "$(dirname "$0")/.."
export BUDSPOV_KEYSTORE="${BUDSPOV_KEYSTORE:-$HOME/.budspov/release.p12}"
if [ ! -f "$BUDSPOV_KEYSTORE" ]; then echo "找不到金鑰，請先執行 tools/release_key.sh"; exit 1; fi
if [ -z "${BUDSPOV_STORE_PASSWORD:-}" ]; then
  BUDSPOV_STORE_PASSWORD="$(security find-generic-password -a budspov -s budspov-release-key -w)"
fi
export BUDSPOV_STORE_PASSWORD

# 不用常駐的 Gradle 和設定快取，密碼才不會留在背景程式或檔案裡
./gradlew --no-daemon --no-configuration-cache -q :app:testDebugUnitTest :app:assembleRelease :app:bundleRelease

version="$(sed -n 's/.*versionName = "\(.*\)"/\1/p' app/build.gradle.kts)"
out=app/build/release
mkdir -p "$out"
rm -f "$out"/*
cp app/build/outputs/apk/release/app-release.apk "$out/buds-pov-$version.apk"
cp app/build/outputs/bundle/release/app-release.aab "$out/buds-pov-$version.aab"
# 授權文件要和 APK 一起提供
zip -qr "$out/buds-pov-$version-licenses.zip" LICENSE NOTICE THIRD_PARTY_NOTICES.md licenses
cd "$out"
shasum -a 256 "buds-pov-$version.apk" | tee "buds-pov-$version.apk.sha256"

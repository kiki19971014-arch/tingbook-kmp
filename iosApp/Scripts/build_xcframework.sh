#!/usr/bin/env bash
# P5 T01/T05: 编译 shared iOS 双架构 Framework 并合成 TingBookShared.xcframework。
# 仅在 macOS + Xcode 16.4 + JDK 21 的 GitHub Actions runner 上运行。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode_16.4.app/Contents/Developer}"
echo "[build_xcframework] Xcode: $(xcodebuild -version | tr '\n' ' ')"

./gradlew --no-daemon \
    -Ptingbook.iosEnabled=true \
    :shared:linkReleaseFrameworkIosArm64 \
    :shared:linkReleaseFrameworkIosSimulatorArm64

ARM_FRAMEWORK="$ROOT_DIR/shared/build/bin/iosArm64/releaseFramework/TingBookShared.framework"
SIM_FRAMEWORK="$ROOT_DIR/shared/build/bin/iosSimulatorArm64/releaseFramework/TingBookShared.framework"
OUT_DIR="$ROOT_DIR/shared/build/xcframeworks"
OUT_XCFRAMEWORK="$OUT_DIR/TingBookShared.xcframework"

test -d "$ARM_FRAMEWORK" || { echo "[build_xcframework] missing $ARM_FRAMEWORK" >&2; exit 1; }
test -d "$SIM_FRAMEWORK" || { echo "[build_xcframework] missing $SIM_FRAMEWORK" >&2; exit 1; }

rm -rf "$OUT_XCFRAMEWORK"
mkdir -p "$OUT_DIR"
xcodebuild -create-xcframework \
    -framework "$ARM_FRAMEWORK" \
    -framework "$SIM_FRAMEWORK" \
    -output "$OUT_XCFRAMEWORK"

echo "[build_xcframework] created $OUT_XCFRAMEWORK"

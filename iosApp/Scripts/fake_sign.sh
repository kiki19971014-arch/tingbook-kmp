#!/usr/bin/env bash
# P5 T05: TrollStore 伪签。
# 遍历 Payload 内全部 Mach-O（含主程序与 .app/Frameworks 内嵌 framework/dylib），
# 先 codesign --remove-signature 再 ldid -S（空 entitlements，保持默认沙盒），最后自检。
set -euo pipefail

PAYLOAD_DIR="${1:-}"
if [[ -z "$PAYLOAD_DIR" || ! -d "$PAYLOAD_DIR" ]]; then
    echo "usage: $0 <Payload-dir>" >&2
    exit 1
fi

command -v ldid >/dev/null 2>&1 || { echo "[fake_sign] ldid not found; install with: brew install ldid" >&2; exit 1; }

MAIN_APP="$PAYLOAD_DIR/iosApp.app/iosApp"
COUNT=0

while IFS= read -r -d '' file; do
    # 跳过符号链接本身，follow 实际文件（find -L 已展开 Mach-O 实体）
    if [[ -L "$file" ]]; then
        continue
    fi
    if file "$file" | grep -q 'Mach-O'; then
        echo "[fake_sign] signing $file"
        codesign --remove-signature "$file" 2>/dev/null || true
        ldid -S "$file"
        COUNT=$((COUNT + 1))
    fi
done < <(find -L "$PAYLOAD_DIR" -type f -print0)

if [[ "$COUNT" -eq 0 ]]; then
    echo "[fake_sign] no Mach-O found under $PAYLOAD_DIR" >&2
    exit 1
fi

if [[ ! -f "$MAIN_APP" ]]; then
    echo "[fake_sign] main executable not found: $MAIN_APP" >&2
    exit 1
fi

ENTITLEMENTS="$(ldid -e "$MAIN_APP")"
echo "[fake_sign] entitlements of main executable:"
echo "$ENTITLEMENTS"

if echo "$ENTITLEMENTS" | grep -qE 'platform-application|task_for_pid-allow'; then
    echo "[fake_sign] ERROR: forbidden entitlement detected" >&2
    exit 1
fi

echo "[fake_sign] done, signed $COUNT Mach-O files"

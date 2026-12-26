#!/bin/bash
# 建立正式版的簽章金鑰，只需要做一次。密碼由你輸入，存在 macOS 鑰匙圈，不會寫進檔案。
set -euo pipefail
DIR="${BUDSPOV_KEY_DIR:-$HOME/.budspov}"
KEY="$DIR/release.p12"
ITEM=budspov-release-key

if [ -e "$KEY" ]; then echo "已經有金鑰了，沒有做任何變更：$KEY"; exit 1; fi
if security find-generic-password -a budspov -s "$ITEM" >/dev/null 2>&1; then
  echo "鑰匙圈裡已經有「$ITEM」，沒有做任何變更。請先確認是不是之前留下的。"; exit 1
fi
undo() { security delete-generic-password -a budspov -s "$ITEM" >/dev/null 2>&1 || true; }

echo "請設定金鑰密碼：至少 12 個字，只能用英文字母、數字和半形符號。要輸入兩次，畫面不會顯示。"
security add-generic-password -a budspov -s "$ITEM" -w
BUDSPOV_STORE_PASSWORD="$(security find-generic-password -a budspov -s "$ITEM" -w)"
export BUDSPOV_STORE_PASSWORD
if [ "${#BUDSPOV_STORE_PASSWORD}" -lt 12 ]; then undo; echo "密碼太短，沒有建立金鑰。請重新執行。"; exit 1; fi

umask 077
mkdir -p "$DIR"
# 名稱會公開在每個 APK 裡，所以只寫 App 名稱
if ! keytool -genkeypair -storetype PKCS12 -keystore "$KEY" -alias budspov -keyalg RSA -keysize 4096 \
  -validity 10950 -dname "CN=Buds POV" -storepass:env BUDSPOV_STORE_PASSWORD; then
  undo; echo "建立失敗。"; exit 1
fi
echo
echo "完成：$KEY"
keytool -list -v -keystore "$KEY" -alias budspov -storepass:env BUDSPOV_STORE_PASSWORD | grep "SHA256:"
echo "請現在就備份：把上面的檔案和密碼存到密碼管理器，或另一個安全的地方。弄丟就不能再更新 App。"

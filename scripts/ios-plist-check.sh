#!/bin/bash
# ios-plist-check.sh — 提出に要る plist と project.yml の決まりを検査する（#456 / #214 子 I1）
# 引数なし。repo の根から読む。1つでも外れたら exit 1 で、外れたファイルと鍵を出す。
set -u
cd "$(dirname "$0")/.."

fail=0
ng() { echo "NG: $1"; fail=1; }

# 3つの Info.plist で、版の2つの鍵が xcodebuild の変数を指している事
for plist in iosApp/iosApp/Info.plist iosApp/Widget/Info.plist iosApp/MailShareExt/Info.plist; do
  if [ ! -f "$plist" ]; then
    ng "$plist が無い"
    continue
  fi
  if ! grep -A1 '<key>CFBundleVersion</key>' "$plist" | grep -q '<string>\$(CURRENT_PROJECT_VERSION)</string>'; then
    ng "$plist: CFBundleVersion が \$(CURRENT_PROJECT_VERSION) ではない"
  fi
  if ! grep -A1 '<key>CFBundleShortVersionString</key>' "$plist" | grep -q '<string>\$(MARKETING_VERSION)</string>'; then
    ng "$plist: CFBundleShortVersionString が \$(MARKETING_VERSION) ではない"
  fi
done

# 本体の Info.plist に対象外の暗号の申告がある事
if [ -f iosApp/iosApp/Info.plist ]; then
  if ! grep -A1 '<key>ITSAppUsesNonExemptEncryption</key>' iosApp/iosApp/Info.plist | grep -q '<false/>'; then
    ng "iosApp/iosApp/Info.plist: ITSAppUsesNonExemptEncryption が <false/> ではない"
  fi
fi

# プライバシーの宣言がある事
[ -f iosApp/iosApp/PrivacyInfo.xcprivacy ] || ng "iosApp/iosApp/PrivacyInfo.xcprivacy が無い"

# iPhone 専用の指定がある事
grep -q 'TARGETED_DEVICE_FAMILY: "1"' iosApp/project.yml || ng 'iosApp/project.yml: TARGETED_DEVICE_FAMILY: "1" が無い'

# 最低の iOS が 26.0 に揃っている事（17.0 が1つでも残れば外れ）
if grep -q 'deploymentTarget: "17.0"' iosApp/project.yml; then
  ng 'iosApp/project.yml: deploymentTarget "17.0" が残っている'
fi
count=$(grep -c 'deploymentTarget: "26.0"' iosApp/project.yml || true)
[ "$count" -ge 4 ] || ng "iosApp/project.yml: deploymentTarget \"26.0\" が4箇所に無い（$count 箇所）"

if [ "$fail" -eq 1 ]; then
  exit 1
fi
echo "ios-plist-check: OK"

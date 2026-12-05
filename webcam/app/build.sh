#!/bin/bash
# 离线构建 USB Webcam APK：aapt2 -> javac -> d8 -> zipalign -> apksigner -> adb install
# 不依赖 Gradle / 网络 / Android Studio，只用本机 Android SDK 与 JDK。
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/37.0.0"
ADB=/opt/homebrew/bin/adb
KS="$HOME/.android/debug.keystore"

PLATFORM=""
for p in "$SDK/platforms/android-37.2" "$SDK/platforms/android-37.0" "$SDK/platforms/android-36"; do
  if [ -f "$p/android.jar" ]; then PLATFORM="$p"; break; fi
done
if [ -z "$PLATFORM" ]; then echo "x 找不到 android.jar"; exit 1; fi
ANDROID_JAR="$PLATFORM/android.jar"
echo "platform: $PLATFORM"

for t in aapt2 d8 zipalign apksigner; do
  if [ ! -x "$BT/$t" ]; then echo "x 缺少 $BT/$t"; exit 1; fi
done

OUT="$HERE/build"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/6] aapt2 link"
"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$HERE/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 23 \
  --target-sdk-version 37 \
  --version-code 1 \
  --version-name 1.0

echo "[2/6] javac"
find "$HERE/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -source 11 -target 11 -nowarn \
  -cp "$ANDROID_JAR" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "[3/6] d8"
CLASSES=$(find "$OUT/classes" -name '*.class' | tr '\n' ' ')
"$BT/d8" --lib "$ANDROID_JAR" --min-api 23 --output "$OUT/dex" $CLASSES

echo "[4/6] 加入 classes.dex"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)

echo "[5/6] zipalign"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/6] apksigner"
"$BT/apksigner" sign \
  --ks "$KS" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$HERE/usbwebcam.apk" \
  "$OUT/aligned.apk"
"$BT/apksigner" verify "$HERE/usbwebcam.apk" >/dev/null && echo "  ok 签名校验通过"

echo "APK: $HERE/usbwebcam.apk"
echo "[install]"
if "$ADB" get-state >/dev/null 2>&1; then
  "$ADB" install -r "$HERE/usbwebcam.apk"
else
  echo "  ! 未检测到 adb 设备，跳过安装（APK 已生成）"
  echo "    连上手机后执行: $ADB install -r $HERE/usbwebcam.apk"
fi

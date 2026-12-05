#!/bin/bash
# 小米 15 Ultra → Mac 虚拟摄像头（仅画面，无声音）
# 手机端：com.champ.usbwebcam（自研两级界面 App：Camera2 预览 + MediaCodec 裸 H.264 over HTTP）
#   App 把当前设置（USB/Wi-Fi、分辨率、方向、URL）写到状态文件，本脚本读取后自动对齐 Mac 端。
# 依赖：/opt/homebrew/bin/adb、OBS Studio 32+、已批准的 OBS 相机扩展、python3
set -uo pipefail

ADB=/opt/homebrew/bin/adb
OBS_APP=/Applications/OBS.app
PHONE_PKG=com.champ.usbwebcam
PHONE_PORT=8080
LOCAL_PORT=18080
STATE_EXT="/sdcard/Android/data/$PHONE_PKG/files/stream_state.json"
USER_INI="/Users/champ/Library/Application Support/obs-studio/user.ini"
SCENE_JSON="/Users/champ/Library/Application Support/obs-studio/basic/scenes/USBWebcam.json"
OBS_SENTINEL="$HOME/Library/Application Support/obs-studio/.sentinel"
SCENE_TEMPLATE="$(cd "$(dirname "$0")" && pwd)/app/USBWebcam.template.json"

MODE_OVERRIDE=""
IP_OVERRIDE=""
URL_OVERRIDE=""

usage() {
  cat <<'EOF'
用法: start-usb-webcam.sh [选项]
  无参数          读取手机 App 的当前设置，自动对齐（推荐）
  --mode usb     强制 USB 通道（adb forward + 127.0.0.1:18080）
  --mode wifi    强制 Wi-Fi 通道（直连手机 IP:8080，不建 forward）
  --ip <IP>      Wi-Fi 模式下覆盖手机 IP
  --url <URL>    完全覆盖 OBS 媒体源地址
说明：Wi-Fi 只是视频流通道；USB 线仍用于启动 App 与读取状态文件。
      想完全无线，可在手机 App 里手动点「开始推流」，Mac 端 OBS 填 App 显示的地址即可。
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --mode) MODE_OVERRIDE="${2:-}"; shift 2 ;;
    --ip) IP_OVERRIDE="${2:-}"; shift 2 ;;
    --url) URL_OVERRIDE="${2:-}"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数: $1"; usage; exit 1 ;;
  esac
done
if [ -n "$MODE_OVERRIDE" ] && [ "$MODE_OVERRIDE" != "usb" ] && [ "$MODE_OVERRIDE" != "wifi" ]; then
  echo "x --mode 只能是 usb 或 wifi"; exit 1
fi

echo "[1/6] 检查 USB 连接"
if [ "$("$ADB" get-state 2>/dev/null)" != "device" ]; then
  echo "  x 手机未连接或未授权 USB 调试（脚本需要 adb 读取 App 状态与拉起 App）"
  exit 1
fi
echo "  ok $("$ADB" devices | grep -w device | head -1 | cut -f1)"

echo "[2/6] 启动手机端 App"
"$ADB" shell am force-stop com.dsh.webcam >/dev/null 2>&1 || true
"$ADB" shell am force-stop "$PHONE_PKG" >/dev/null 2>&1 || true
"$ADB" shell pm grant "$PHONE_PKG" android.permission.CAMERA >/dev/null 2>&1 || true
"$ADB" shell input keyevent 224 >/dev/null 2>&1 || true
"$ADB" shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
EXTRAS="--ez auto_start true"
if [ -n "$MODE_OVERRIDE" ]; then EXTRAS="$EXTRAS --es stream_mode $MODE_OVERRIDE"; fi
"$ADB" shell am start -n "$PHONE_PKG/.MainActivity" $EXTRAS >/dev/null 2>&1
echo "  ok 已通过 auto_start 拉起${MODE_OVERRIDE:+（强制 $MODE_OVERRIDE）}"

echo "[3/6] 读取 App 当前设置"
STATE=""
for _ in $(seq 1 15); do
  STATE=$("$ADB" shell "cat $STATE_EXT 2>/dev/null" 2>/dev/null | tr -d '\r')
  if [ -z "$STATE" ]; then
    STATE=$("$ADB" shell "run-as $PHONE_PKG cat files/stream_state.json 2>/dev/null" 2>/dev/null | tr -d '\r')
  fi
  if [ -n "$STATE" ]; then
    if [ -z "$MODE_OVERRIDE" ] || printf '%s' "$STATE" | grep -q "\"mode\":\"$MODE_OVERRIDE\""; then
      break
    fi
  fi
  sleep 1
done

PARSED=$(printf '%s' "$STATE" | python3 -c '
import sys, json
try:
    d = json.loads(sys.stdin.read())
    print("%s|%s|%s|%s|%s" % (d.get("mode","usb"), d.get("url",""),
          d.get("width",1920), d.get("height",1080), d.get("ip","")))
except Exception:
    print("")
' 2>/dev/null)
ST_MODE=usb; ST_URL=""; ST_W=1920; ST_H=1080; ST_IP=""
if [ -n "$PARSED" ]; then
  IFS='|' read -r ST_MODE ST_URL ST_W ST_H ST_IP <<< "$PARSED"
  echo "  ok 状态文件: mode=$ST_MODE ${ST_W}x${ST_H} url=$ST_URL"
else
  echo "  ! 未读到状态文件，回退默认值 usb / 1920x1080"
fi

MODE="${MODE_OVERRIDE:-$ST_MODE}"
if [ -n "$URL_OVERRIDE" ]; then
  STREAM_URL="$URL_OVERRIDE"
elif [ "$MODE" = "usb" ]; then
  STREAM_URL="http://127.0.0.1:$LOCAL_PORT/live.h264"
elif [ -n "$IP_OVERRIDE" ]; then
  STREAM_URL="http://$IP_OVERRIDE:$PHONE_PORT/live.h264"
else
  STREAM_URL="$ST_URL"
  [ -z "$STREAM_URL" ] && STREAM_URL="http://127.0.0.1:$LOCAL_PORT/live.h264"
fi
echo "  ok 通道 $MODE → $STREAM_URL"

echo "[4/6] 建立通道并自检视频流"
if [ "$MODE" = "usb" ]; then
  "$ADB" forward --remove "tcp:$LOCAL_PORT" >/dev/null 2>&1 || true
  "$ADB" forward "tcp:$LOCAL_PORT" "tcp:$PHONE_PORT" >/dev/null
  echo "  ok tcp:$LOCAL_PORT -> tcp:$PHONE_PORT"
else
  echo "  ok Wi-Fi 直连，无需 adb forward"
fi
READY=0
for _ in $(seq 1 15); do
  CODE=$(curl -sS -m 2 -o /dev/null -w "%{http_code}" "$STREAM_URL" 2>/dev/null || true)
  if [ "$CODE" = "200" ]; then READY=1; break; fi
  sleep 1
done
if [ "$READY" -ne 1 ]; then
  echo "  x 流不可读: $STREAM_URL"
  echo "    确认手机 App 处于二级「推流中」页面；若手机锁屏，请先手动解锁一次"
  exit 1
fi
echo "  ok HTTP 200 $STREAM_URL"

if [ -x /opt/homebrew/bin/ffprobe ]; then
  RES=$(curl -sS -m 5 "$STREAM_URL" 2>/dev/null \
        | /opt/homebrew/bin/ffprobe -v error -f h264 -i pipe:0 -probesize 262144 \
          -select_streams v:0 -show_entries stream=width,height \
          -of csv=p=0 2>/dev/null | head -1)
  [ -n "$RES" ] && echo "  ok 视频流分辨率 $RES" || echo "  · 分辨率探测未返回（不影响链路）"
fi

echo "[5/6] 生成 OBS 场景（按分辨率 contain 居中，不拉伸）"
if [ ! -f "$SCENE_TEMPLATE" ]; then
  echo "  x 未找到场景模板 $SCENE_TEMPLATE"; exit 1
fi

# OBS 退出时会把内存中的场景回写 USBWebcam.json，覆盖刚生成的模板结果。
# 必须先把 OBS 完全退出，再写场景文件，否则会加载回旧场景。
if pgrep -f "OBS.app/Contents/MacOS/OBS" >/dev/null 2>&1; then
  echo "  · 先退出 OBS，避免它退出时用旧场景覆盖模板"
  PIDS=$(pgrep -f "OBS.app/Contents/MacOS/OBS" || true)
  [ -n "$PIDS" ] && kill -TERM $PIDS 2>/dev/null || true
  for _ in $(seq 1 10); do
    pgrep -f "OBS.app/Contents/MacOS/OBS" >/dev/null 2>&1 || break
    sleep 1
  done
fi
if pgrep -f "OBS.app/Contents/MacOS/OBS" >/dev/null 2>&1; then
  PIDS=$(pgrep -f "OBS.app/Contents/MacOS/OBS" || true)
  [ -n "$PIDS" ] && kill -KILL $PIDS 2>/dev/null || true
  sleep 1
fi
if pgrep -f "OBS.app/Contents/MacOS/OBS" >/dev/null 2>&1; then
  echo "  x OBS 未退出，请手动退出后重跑本脚本"; exit 1
fi
# 上一次被 kill 的 OBS 可能留下 sentinel，导致下次启动弹「崩溃恢复」卡住
rm -f "$OBS_SENTINEL"/run_* 2>/dev/null || true

python3 - "$SCENE_TEMPLATE" "$SCENE_JSON" "$STREAM_URL" "$ST_W" "$ST_H" <<'PY'
import json, sys
tpl, out, url, w, h = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5])
d = json.load(open(tpl, encoding='utf-8'))
scale = min(1920.0 / w, 1080.0 / h)
px = (1920.0 - w * scale) / 2.0
py = (1080.0 - h * scale) / 2.0
for s in d['sources']:
    if s.get('id') == 'ffmpeg_source':
        s['settings']['input'] = url
        s['settings']['input_format'] = 'h264'
        s['settings']['is_local_file'] = False
        s['settings']['buffering_mb'] = 0
        s['settings']['ffmpeg_options'] = 'fflags=nobuffer flags=low_delay'
    if s.get('id') == 'scene':
        for it in s['settings']['items']:
            it['align'] = 0
            it['bounds_type'] = 0
            it['bounds'] = {'x': 0.0, 'y': 0.0}
            it['pos'] = {'x': 960.0, 'y': 540.0}
            it['pos_rel'] = {'x': 0.0, 'y': 0.0}
            it['scale'] = {'x': scale, 'y': scale}
            it['scale_ref'] = {'x': float(w), 'y': float(h)}
            it['scale_rel'] = {'x': scale * h / 1080.0, 'y': scale * h / 1080.0}
json.dump(d, open(out, 'w', encoding='utf-8'), indent=4, ensure_ascii=False)
print("  ok 源 %dx%d  scale=%.4f  居中" % (w, h, scale))
PY

echo "[6/6] 启动 OBS 虚拟摄像头"
perl -pi -e 's/^SceneCollection=.*/SceneCollection=USBWebcam/; s/^SceneCollectionFile=.*/SceneCollectionFile=USBWebcam.json/' "$USER_INI"
open -a "$OBS_APP" --args --collection USBWebcam --scene USBWebcam --startvirtualcam
echo "  ok OBS 已启动（场景已按本次设置覆盖）"

if ! systemextensionsctl list 2>/dev/null | grep -i "obs-studio.mac-camera-extension" | grep -q "activated enabled"; then
  echo ""
  echo "!! OBS Virtual Camera 扩展尚未批准，虚拟摄像头不会出现"
  echo "   系统设置 -> 通用 -> 登录项与扩展 -> 相机扩展 -> 打开 OBS Virtual Camera"
  open "x-apple.systempreferences:com.apple.LoginItems-Settings.extension"
fi

echo ""
echo "完成。打开 FaceTime / 腾讯会议 / Zoom，摄像头选 OBS Virtual Camera"
echo "     已开着的应用要退出重开；声音用 Mac 上的麦克风。"
echo "     本次: $MODE · $STREAM_URL · ${ST_W}x${ST_H}"
echo "     想改设置，直接在手机 App 一级页调整后重跑本脚本即可。"

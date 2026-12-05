# AGENTS.md — USB Webcam 项目约定

> 面向 AI 编码助手与自动化脚本。面向使用者的说明在 `README.md`，完整排查与决策记录在 `.workbuddy/memory/2026-12-05.md`。
> 改代码前先读第 7 节「不变量」和第 8 节「改动联动表」。

## 1. 项目边界

把小米 15 Ultra 的摄像头（前置 + 4 个后置镜头）变成 Mac 上的系统级摄像头，供 FaceTime / 腾讯会议 / Zoom / 浏览器选用。手机端为自研 App，Mac 端为 OBS 虚拟摄像头。

- 只传画面，不传声音；麦克风走 Mac 自带或外接设备。
- 两种视频通道：USB（`adb forward`）与 Wi-Fi（同一局域网直连手机 IP）。Wi-Fi 只是视频流通道，USB 线仍用于启动 App、读状态文件与供电。
- 非目标：音频、美颜、云推流、多机位、公网服务。

## 2. 链路与端口

```
Camera2 预览(AspectSurfaceView) + MediaCodec 输入 Surface
        ↓ Annex-B 裸 H.264（无 MPEG-TS 分包）
H264Server  ServerSocket 0.0.0.0:8080 → HTTP 响应体 /live.h264
        ↓
  USB: adb forward tcp:18080 tcp:8080 → Mac 127.0.0.1:18080
  Wi-Fi: 直连 http://<手机IP>:8080/live.h264
        ↓
OBS 媒体源 ffmpeg_source（input_format=h264, is_local_file=false）
        ↓ 画布固定 1920×1080，contain 居中缩放
OBS Virtual Camera（CoreMediaIO 相机扩展，1920×1080@60 uyvy422）
        ↓
FaceTime / 腾讯会议 / Zoom / 浏览器（选 OBS Virtual Camera）
```

端口常量：手机 `8080`、Mac USB 转发 `18080`。二者在 App 与脚本中分别定义，改一处必须改全部（见第 8 节）。

## 3. 文件职责

| 路径（相对仓库根 `/Volumes/Sam-1T/document/code/apps/webcam`） | 职责 |
|---|---|
| `start-usb-webcam.sh` | 一键启动：读状态文件 → 拉起 App → 建通道 → 自检流 → 生成 OBS 场景 → 启动虚拟摄像头。参数 `--mode usb\|wifi` / `--ip` / `--url` / `--help` |
| `app/java/com/champ/usbwebcam/MainActivity.java` | 两级界面、设置状态机、摄像头枚举与选择、固定清晰度档位、Camera2 + MediaCodec、方向锁定与竖屏裁切、`stream_state.json` 写入 |
| `app/java/com/champ/usbwebcam/H264Server.java` | 裸 H.264 HTTP 服务：多客户端广播、连接先送 SPS/PPS、4 帧有界队列、无客户端不缓存、新连接清队列并请求关键帧、可反复启停 |
| `app/java/com/champ/usbwebcam/GlStreamer.java` | 竖屏 OpenGL 管道：相机横屏 SurfaceTexture → 旋转或居中裁切 → 竖屏编码器 Surface + 预览；竖持旋转、横持裁切，均保持正立 |
| `app/java/com/champ/usbwebcam/GuideDialog.java` | 一级页「电脑端怎么操作」弹窗，按 USB / Wi-Fi 给四步命令 |
| `app/AndroidManifest.xml` | 权限、`debuggable`、锁屏可见、**无方向锁定**、`configChanges` |
| `app/build.sh` | 离线构建：`aapt2 → javac → d8 → zipalign → apksigner → adb install -r` |
| `app/USBWebcam.template.json` | 干净的 OBS 场景模板；脚本每次启动前据此生成实际场景 |
| `app/usbwebcam.apk` | 已编译签名的安装包（包名 `com.champ.usbwebcam`） |
| `designs/USBWebcam/usb-webcam-prototype.html` | 界面原型 v3（单文件 HTML，可点击两级流程），与实现结构保持一致 |
| `README.md` | 使用者文档 |
| `Agents.md` | 本文 |

OBS 侧配置（不在仓库内）：`/Users/champ/Library/Application Support/obs-studio/`
- `user.ini`：`SceneCollection=USBWebcam` / `SceneCollectionFile=USBWebcam.json`
- `basic/scenes/USBWebcam.json`：**由脚本从模板生成**，不要手工编辑

## 4. 环境

| 项 | 值 |
|---|---|
| 仓库根 | `/Volumes/Sam-1T/document/code/apps/webcam` |
| Mac | macOS 26.2 / Apple Silicon，OBS Studio 32+，相机扩展已批准（`[activated enabled]`） |
| 手机 | 小米 15 Ultra / Android 17，USB 调试已授权；包名 `com.champ.usbwebcam` |
| adb | `/opt/homebrew/bin/adb` |
| ffprobe（可选） | `/opt/homebrew/bin/ffprobe` |
| JDK / SDK | JDK 17；`~/Library/Android/sdk`，`platforms/android-37.2`、`build-tools/37.0.0`、`~/.android/debug.keystore`（pass `android` / alias `androiddebugkey`） |
| 构建工具 | `aapt2 / javac(-source 11) / d8 / zip / zipalign / apksigner / python3` |

零 Gradle、零 Android Studio、零第三方库、零联网依赖。

## 5. 常用命令

```bash
# 日常启动（读 App 当前设置自动对齐）
/Volumes/Sam-1T/document/code/apps/webcam/start-usb-webcam.sh
/Volumes/Sam-1T/document/code/apps/webcam/start-usb-webcam.sh --mode wifi
/Volumes/Sam-1T/document/code/apps/webcam/start-usb-webcam.sh --mode wifi --ip 192.168.1.23
/Volumes/Sam-1T/document/code/apps/webcam/start-usb-webcam.sh --help

# 改源码后重新构建装机（无设备也产出 APK，仅跳过安装）
/Volumes/Sam-1T/document/code/apps/webcam/app/build.sh
/opt/homebrew/bin/adb install -r /Volumes/Sam-1T/document/code/apps/webcam/app/usbwebcam.apk

# 状态与调试
/opt/homebrew/bin/adb devices
/opt/homebrew/bin/adb shell cat /sdcard/Android/data/com.champ.usbwebcam/files/stream_state.json
/opt/homebrew/bin/adb shell run-as com.champ.usbwebcam cat files/stream_state.json
/opt/homebrew/bin/adb shell am start -n com.champ.usbwebcam/.MainActivity --ez auto_start true
/opt/homebrew/bin/adb forward tcp:18080 tcp:8080
curl -sS -m 2 -o /dev/null -w '%{http_code}' http://127.0.0.1:18080/live.h264
curl -sS -m 5 http://127.0.0.1:18080/live.h264 \
  | /opt/homebrew/bin/ffprobe -v error -f h264 -i pipe:0 -probesize 262144 \
    -select_streams v:0 -show_entries stream=width,height -of csv=p=0
systemextensionsctl list | grep -i obs-studio.mac-camera-extension

# 静态校验（不需要设备）
bash -n /Volumes/Sam-1T/document/code/apps/webcam/start-usb-webcam.sh
python3 -m json.tool /Volumes/Sam-1T/document/code/apps/webcam/app/USBWebcam.template.json > /dev/null
"$HOME/Library/Android/sdk/build-tools/37.0.0/apksigner" verify \
  /Volumes/Sam-1T/document/code/apps/webcam/app/usbwebcam.apk

# 恢复原 OBS 场景集合
perl -pi -e 's/^SceneCollection=.*/SceneCollection=未命名/; s/^SceneCollectionFile=.*/SceneCollectionFile=未命名.json/' \
  "/Users/champ/Library/Application Support/obs-studio/user.ini"
```

App 内手动操作（完全无线时）：一级页设好 → 点「开始推流」→ Mac 端 OBS 媒体源填地址卡片上的地址，不必跑脚本。

## 6. 跨端契约：`stream_state.json`

App 与 Mac 脚本唯一的自动对齐接口。写入路径（两份，内容相同，先写 `.tmp` 再 `renameTo`）：

```
/data/data/com.champ.usbwebcam/files/stream_state.json                 （run-as 可读，依赖 debuggable=true）
/sdcard/Android/data/com.champ.usbwebcam/files/stream_state.json        （adb shell cat 可读）
```

| 字段 | 类型 | 含义 / 消费方 |
|---|---|---|
| `pkg` | string | 包名，仅作标识 |
| `mode` | `usb` \| `wifi` | 脚本决定建不建 `adb forward`、用哪个 URL |
| `url` | string | Wi-Fi 模式下的完整地址；USB 由脚本用 `127.0.0.1:18080` 覆盖 |
| `width` / `height` | int | **实际编码尺寸**（竖屏时互换），脚本据此算 OBS 场景缩放 |
| `portrait` | bool | 输出画幅是否竖屏（手动锁定，不跟随设备方向） |
| `fallback` | bool | 历史字段，竖屏改走 GL 旋转后恒为 false（保留兼容脚本） |
| `ip` | string | `NetworkInterface` 遍历 wlan/wifi/eth 取得的 IPv4，免权限 |
| `port` | int | 手机监听端口 8080 |
| `running` | bool | 相机/编码器/服务是否在运行 |
| `bitrate` | int | `bitrateFor()` 结果，1080P ≈ 8 Mbps、2K ≈ 14 Mbps |
| `camera_id` | string | 当前 Camera2 相机 ID（后置物理 ID 2–5，前置 1） |
| `camera` | string | 当前镜头名（`超广角` / `主摄` / `长焦 3x` / `长焦 4x` / `前置`） |

写入时机：设置变化、开始/停止推流、启动完成。脚本最多轮询 15 秒（外部 `cat` → `run-as` 回退），读不到则回退 `usb / 1920×1080`；`--mode` / `--ip` / `--url` 可覆盖。

App 的 intent extra：`--ez auto_start true`（进二级页直接开推）、`--es stream_mode usb|wifi`（脚本 `--mode` 覆盖 App 设置）。脚本用 `am start`，不要用 `monkey`。

## 7. 不变量（历史坑，改动前必读）

| 约束 | 原因 |
|---|---|
| 输出必须是 **Annex-B 裸 H.264**，直接写 HTTP body | DSH Webcam 的 MPEG-TS 分包有 `6+183>188` 越界崩溃，运行中必崩，重启只能碰运气 |
| OBS 媒体源用 `is_local_file: false`（布尔）+ `input_format: h264` | `local_file` 是本地文件路径字段，写错会让 URL 被忽略、日志里 input 为空 |
| OBS 场景集合由 `user.ini` 的 `SceneCollection*` 决定 | 启动参数 `--collection` 会被 `user.ini` 覆盖，脚本用 `perl -pi -e` 就地改两行 |
| 每次启动前**先退出 OBS，再**从 `USBWebcam.template.json` 重新生成场景文件；启动前清掉 `obs-studio/.sentinel/run_*` | OBS 退出会把内存场景写回 `USBWebcam.json`，先生成会被覆盖；被 kill 留下的 sentinel 会让下次启动弹「崩溃恢复」并卡住，不加载场景 |
| OBS 30+ 场景项用相对坐标：`pos_rel=(0,0)` 是**画布中心**。场景 item 固定 `bounds_type=0` / `align=0`（居中锚点） / `pos_rel=(0,0)` / `pos=(960,540)` / `scale=min(1920/w,1080/h)` / `scale_rel=scale·h/1080` / `scale_ref=(w,h)` | 模板若写 `align=5`（左上锚点）而 `pos_rel=0,0`，源会被放到 (960,540)，推流只剩右下角；脚本只改 `pos` 不改 `pos_rel` 也会被 OBS 忽略。旧文件里 `bounds_type=2`、`bounds=1036800×583200`、`pos=(-1892,-535)` 同样会把源移出画布 |
| 预览用 `AspectSurfaceView`（重写 `onMeasure`）+ `setFixedSize(w,h)` | 屏幕 2400×1080 上 `MATCH_PARENT` 会把 16:9 buffer 拉宽变形；修复后实测 `[240,0][2160,1080]` 居中 |
| Manifest 不锁 `screenOrientation`；`configChanges` 含 `screenLayout\|smallestScreenSize`；`debuggable=true` | UI 横竖屏自适应靠 `onConfigurationChanged` 切 `setupRow` 方向；`run-as` 读状态文件需要 debuggable |
| `showWhenLocked` / `turnScreenOn` 不能绕过 PIN / 密码锁屏 | 安全锁屏下 `SurfaceView` 不创建，相机与推流起不来。需用户**手动解锁一次**，adb 不绕过 |
| `H264Server` 支持多客户端、连接先送 SPS/PPS、关键帧前重送、4 帧队列满丢最旧帧、无客户端不缓存、新连接清队列并请求同步帧、`close()` interrupt 双线程 | 保证 OBS 断线重连可立即解码、反复启停不残留线程与 8080 端口 |
| 直播低延迟：编码器 `KEY_MAX_B_FRAMES=0`、`KEY_PRIORITY=0`、`KEY_LATENCY=1`；OBS 媒体源 `buffering_mb=0` + `ffmpeg_options=fflags=nobuffer flags=low_delay`；发送队列 4 帧 | 旧配置 120 帧队列 + 2MB OBS 缓冲会在启动/重连时积压数秒，画面延迟明显 |
| ffprobe 管道必须带 `-i pipe:0` | 漏写时无输出 |
| 用 `perl -pi -e` 而非 `sed -i ''`；用 `kill -TERM` + 轮询 + `kill -KILL` 而非 `osascript quit app "OBS"` | PATH 里有 GNU sed 会报空文件名；AppleScript 在沙箱报 -10004 |
| 终端 ffmpeg 从 `avfoundation` 抓 OBS Virtual Camera 会卡住 | 终端无 TCC 相机权限。判断有无画面用 ffprobe 裸流 + 解码首帧，或 `lsof` 看 OBS 到 18080 的 ESTABLISHED |
| 视频应用需退出重开才能看到 `OBS Virtual Camera` | 设备列表在应用启动时缓存 |

清晰度固定三档：`高清 720P`（1280×720）、`全高清 1080P`（1920×1080，默认）、`2K 1440P`（2560×1440），不再运行时探测；码率 `w*h*30*0.13` 钳制 2–35 Mbps。设置存 SharedPreferences `usbwebcam`。界面上的「分辨率」只是「清晰度 × 画面方向」的只读结果展示。

**摄像头**：小米不在 `getCameraIdList()` 里公开后置物理镜头，只返回逻辑后摄 0 与前置 1。后置四镜从逻辑后摄的 `getPhysicalCameraIds()` 取得（实测 `{3,2,4,5}`），再用 `getCameraCharacteristics(id)` + `openCamera(id)` 直接打开，实测四颗都能出流。前置取 ID 1。按等效焦距（`focal * 43.2666 / 传感器对角线`）排序命名：`超广角`（14mm）/ `主摄`（23mm）/ `长焦 3x`（69mm）/ `长焦 4x`（95mm）/ `前置`（21mm），无焦距信息的隐藏前置（8/9）跳过。

**竖屏**：不依赖 Camera2 HAL 的 9:16 尺寸。相机按横屏尺寸采集到 `SurfaceTexture`，`GlStreamer` 再绘制到竖屏编码器 Surface 与预览 Surface。开始推流前记录物理方向：手机竖放（`displayRotation=0/180`）走旋转 `sensorOrientation`；手机横放（`90/270`）却选竖屏时走居中裁切 9:16，保持画面正立，避免“选了竖屏、内容还是横的”。横屏输出仍走双 Surface 直连。`auto_start` 与手动开始共用 `applyStartOrientation()`，否则脚本启动会绕过方向锁定/裁切。开始前自检：USB 模式查系统 `USB_STATE` 的 `connected`，Wi-Fi 模式查本机 IPv4 非空。

## 8. 改动联动表

| 想改 | 必须同步改 |
|---|---|
| 端口 | `MainActivity.PORT`、USB URL 常量（`computeDerived()` 里的 `127.0.0.1:18080`）、脚本 `PHONE_PORT`/`LOCAL_PORT`、`GuideDialog` 命令文本、README 与本文件 |
| OBS 画布尺寸 | `MainActivity.CANVAS_W/H`、模板 `resolution`、脚本 python3 段里的 `1920`/`1080` 常量 |
| 清晰度档 / 码率 | `loadResolutions()` 固定三项、`bitrateFor()` 系数与 2–35 Mbps 钳制、分段按钮标签、模板 scale |
| 摄像头枚举 / 命名 | `loadCameras()`、`labelBackCameras()`、`CameraOption`、按钮行 `rebuildCameraButtons()`、`loadSettings()/saveSettings()` 的 `camera_id`、状态文件 `camera_id`/`camera`、README 与本文件 |
| 帧率 | `MainActivity.FPS`（H264Server 无帧率逻辑） |
| 状态文件字段 | `writeState()`、脚本 python3 解析段、本文第 6 节契约表 |
| 弹窗步骤 | `GuideDialog.steps()`、README 弹窗表 |
| 包名 | `AndroidManifest.xml`、脚本 `PHONE_PKG` 与 `STATE_EXT`、各命令示例 |
| 引入 AAR / .so / 第三方 SDK | `build.sh` 是纯手工链，需合并 `classes.jar`、`res/R.txt`、`lib/arm64-v8a/*.so`、`assets` 与 Manifest；会丢掉离线零依赖属性。GPU 美颜还需先把 Camera2 双 Surface 改成 `SurfaceTexture(OES) → GL pass → 两路 EGLSurface` |

## 9. 验证清单

**静态（无需设备）**：`bash -n`；模板 / 生成场景 JSON 可解析；`apksigner verify` 通过；`app/build.sh` 一次编译通过；场景缩放模拟 —— 3840×2160→`scale 0.5`、1920×1080→`1.0`、1080×1920→`0.5625`、1280×720→`1.5`；场景项居中 `align=0`、`pos_rel=(0,0)`、`pos=(960,540)`。低延迟自检：`ffprobe` 显示 `has_b_frames=0`。

**真机（需插线且手动解锁一次）**：
1. `adb devices` 显示 `device` → `adb install -r app/usbwebcam.apk` → 解锁 → 跑 `start-usb-webcam.sh`
2. 检查 6 步输出：HTTP 200、ffprobe 实际分辨率、OBS 日志 `virtualcam activated successfully` 且无 `MP:` 错误
3. 手机端按钮点击、摄像头五选一（超广角/主摄/长焦 3x/长焦 4x/前置）、清晰度三档切换、分辨率结果展示、竖屏 9:16 是否正立、横竖屏推流时屏幕方向锁定、Wi-Fi 分支
4. 视频应用选 `OBS Virtual Camera`，确认出画面

## 10. 当前状态

- 已完成：v4 实现（两级界面 / 摄像头五选一 / 清晰度三档 / 横竖屏与竖屏裁切 / USB·Wi-Fi / 地址卡片 / 操作弹窗）与全部静态校验。
- 真机验证：720P/1080P/2K 三档、竖屏 1080×1920（GL 旋转）、横屏 1920×1080、推流前 USB 自检、二级页底部/右侧信息栏均已实测；后置四镜（物理 ID 3/2/4/5）与前置（1）均能打开出流，主摄 2K 竖屏 1440×2560 通过；竖屏裁切分支用模拟横屏方向验证（1080×1920、居中 9:16）；安全锁屏下 `showWhenLocked` 能否让 SurfaceView 创建仍需用户手动解锁一次。
- 已知风险：2K 码率约 14 Mbps，长时间会议发热耗电明显，建议 1080P；竖屏裁切依赖开始推流前的 displayRotation，系统关闭自动旋转且实际横持时可能仍按竖持旋转，需把屏幕方向调回自动或先切一次横屏。

## 11. 不要做

- 引入 Gradle / Android Studio / 联网依赖 / 第三方 SDK（美颜需先单独评估 GL 管线与构建链改造）。
- 恢复 MPEG-TS 分包，或把 `is_local_file` 写成 `true` / 改成 `local_file`。
- 手工编辑 `basic/scenes/USBWebcam.json`（会被 OBS 与脚本覆盖）；改模板。
- 用 `sed -i ''`、`osascript quit app "OBS"`，或用 adb 绕过 PIN / 密码锁屏。
- 在 OBS 已用于直播 / 录制时跑启动脚本（脚本会重启 App 与 OBS）。
- 删除或清空 `.workbuddy/` 目录。

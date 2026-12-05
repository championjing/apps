# USB Webcam — 小米 15 Ultra → Mac 虚拟摄像头

把安卓手机的摄像头（前置 + 4 个后置镜头）变成 Mac 上的系统级摄像头，供 FaceTime / 腾讯会议 / Zoom / 浏览器等任意视频应用选用。

手机端是自研 App，免费、无订阅、零第三方库、纯离线构建。支持 **USB** 与 **Wi-Fi** 两种视频流通道；只传画面，不传声音。

## 链路

```
手机 App：Camera2 实时预览 + MediaCodec 硬编 H.264（Annex-B 裸流）
    ↓  HTTP :8080/live.h264

  USB 通道                          Wi-Fi 通道
  adb forward tcp:18080 tcp:8080    手机与 Mac 同一 Wi-Fi
    ↓  Mac 127.0.0.1:18080             ↓  http://<手机IP>:8080/live.h264
    └──────────────┬───────────────────┘
                   ↓
        OBS 媒体源（input_format = h264）
                   ↓
        OBS Virtual Camera（CoreMediaIO 相机扩展）
                   ↓
        FaceTime / 腾讯会议 / Zoom / 浏览器
```

裸流直接写 HTTP 响应体，没有 MPEG-TS 分包，因此不存在第三方推流 App 那个 188 字节越界崩溃。

OBS 场景由脚本按当前分辨率自动计算 `scale` 与 `pos`，用 contain 方式居中——**任何档位、横屏竖屏都不会拉伸**。

## 环境要求

| 项 | 要求 |
|---|---|
| Mac | macOS 13+（实测 26.2 / Apple Silicon）、OBS Studio 32+、已批准 OBS 相机扩展 |
| 手机 | Android 7+（实测小米 15 Ultra / Android 17）、USB 调试已开启并授权 |
| 工具 | `/opt/homebrew/bin/adb`、`curl`、`python3`；`ffprobe` 可选 |
| 线材 | 能传数据的 USB 线，直连 Mac 端口，不要经过无源 Hub |
| 构建（仅改源码时） | JDK 17、Android SDK `platforms/android-37.2`、`build-tools/37.0.0`、`~/.android/debug.keystore` |

**首次使用**需批准相机扩展：

```
系统设置 → 通用 → 登录项与扩展 → 相机扩展 → 打开 OBS Virtual Camera
```

验证：

```
systemextensionsctl list | grep obs-studio.mac-camera-extension
# 应显示 [activated enabled]
```

## 快速开始

```
/Volumes/Sam-1T/document/code/apps/webcam/start-usb-webcam.sh
```

脚本 6 步：

1. 检查 USB 连接与授权
2. 唤醒屏幕、拉起手机 App（`auto_start` 自动开始推流）
3. **读取 App 的状态文件**，拿到当前方式、分辨率、方向与推流地址
4. 按方式建立通道并自检：USB 建 `adb forward`、Wi-Fi 直连手机 IP；`curl` 拿 HTTP 200，`ffprobe` 打印实际分辨率
5. 按分辨率生成 OBS 场景（URL / scale / pos）
6. 启动 OBS 虚拟摄像头

### 脚本参数

| 参数 | 作用 |
|---|---|
| 无参数 | 读取手机 App 当前设置，自动对齐（推荐） |
| `--mode usb` | 强制 USB 通道（`adb forward` + `127.0.0.1:18080`） |
| `--mode wifi` | 强制 Wi-Fi 通道（直连手机 `IP:8080`，不建 forward） |
| `--ip <IP>` | Wi-Fi 模式下覆盖手机 IP |
| `--url <URL>` | 完全覆盖 OBS 媒体源地址 |
| `--help` | 查看帮助 |

示例：

```
start-usb-webcam.sh --mode wifi
start-usb-webcam.sh --mode wifi --ip 192.168.1.23
```

> **Wi-Fi 只是视频流通道**。USB 线仍用于启动 App、读取状态文件与供电。想完全无线：在手机 App 里手动点「开始推流」，Mac 端把 OBS 媒体源地址改成 App 地址卡片上显示的地址即可，不必跑脚本。

然后在视频应用里把摄像头切成 `OBS Virtual Camera`。**已经开着的应用必须退出重开**——设备列表在应用启动时缓存。

## 手机 App 两级界面

### 一级 · 推流设置

| 设置项 | 说明 |
|---|---|
| **摄像头** | `超广角` / `主摄`（默认）/ `长焦 3x` / `长焦 4x` / `前置`。后置四个镜头直接以 Camera2 物理相机 ID 打开；前置画面不镜像。选择会记住。 |
| **清晰度** | 固定三档：`高清 720P` / `全高清 1080P`（默认）/ `2K 1440P`。码率按 `w×h×30×0.13` 自动算并钳制 2–35 Mbps。选择会记住。 |
| **推流方式** | `USB`（低延迟，需数据线）/ `Wi-Fi`（免线缆，同一网络）。 |
| **画面方向** | `横屏 16:9` / `竖屏 9:16`，**手动锁定**，不跟随设备旋转。相机仍按设备支持的横屏尺寸采集，竖屏时由内置 OpenGL 管道输出 1080×1920：手机竖放时旋转 90°；手机横放时自动居中裁切 9:16，画面保持正立且满屏，不再依赖 HAL 是否提供 9:16 尺寸。 |
| **推流地址** | 显示在「开始推流」正上方，随设置联动，可一键复制。USB = `http://127.0.0.1:18080/live.h264`；Wi-Fi = `http://<手机IP>:8080/live.h264`。 |
| **电脑端怎么操作 →** | 打开四步弹窗，按当前方式给出地址、命令与选择项，每块代码可复制。 |

点「**开始推流**」前会先自检：USB 模式要求手机确实插着数据线（系统 USB 状态为 CONNECTED），Wi-Fi 模式要求已连上局域网并拿到 IP；不满足时直接提示，不进入推流页，避免 OBS 端空等黑屏。

点「**开始推流**」进入二级页。

**界面横竖屏自适应**：去掉了 Manifest 的方向锁定，横屏时一级页左右分栏（预览示意 + 设置），竖屏时上下堆叠。这只是 UI 布局跟随设备方向，**输出画幅仍由「画面方向」设置项决定**。

### 二级 · 推流中

画面占满，信息栏与一级页统一风格：**分辨率**、**推流方式**、**结束推流**（摄像头可在开始前于一级页切换）。竖屏时信息栏在底部从左往右排；横屏时在右侧从上往下排。进入推流会按所选画面方向锁定屏幕方向与编码分辨率，不再跟随设备自动旋转。相机与编码器只在二级页运行，返回一级页时完全释放（8080 端口、相机、编码器全部关闭）。

### 电脑端操作弹窗（四步）

| | USB | Wi-Fi |
|---|---|---|
| 01 | `adb forward tcp:18080 tcp:8080` 或 `./start-usb-webcam.sh` | 手机与 Mac 同一网络，手机 IP 见地址卡片，不需要 adb |
| 02 | OBS 媒体源填 `http://127.0.0.1:18080/live.h264` + `input_format: h264` | OBS 媒体源填 `http://<手机IP>:8080/live.h264` + `input_format: h264` |
| 03 | 系统设置批准相机扩展 → OBS 工具栏「启动虚拟摄像头」 | 同左 |
| 04 | 视频应用选 `OBS Virtual Camera`，已开应用退出重开 | 同左 |

弹窗底部固定提示：只传画面、OBS 需常驻、应用需重启。

### 状态文件（Mac 端自动对齐的关键）

App 把当前设置写成 JSON，脚本读取后决定建不建 `adb forward`、用哪个 URL、OBS 场景怎么缩放：

```
/data/data/com.champ.usbwebcam/files/stream_state.json          （run-as 可读）
/sdcard/Android/data/com.champ.usbwebcam/files/stream_state.json （adb shell cat 可读）
```

字段：`mode`、`url`、`width`、`height`、`portrait`、`fallback`、`ip`、`port`、`running`、`bitrate`、`camera_id`、`camera`。读不到时脚本回退到 `usb / 1920×1080`，也可用 `--mode` / `--ip` / `--url` 覆盖。

## 在视频应用里使用

| 场景 | 操作 |
|---|---|
| FaceTime / 腾讯会议 / Zoom / 浏览器 | 摄像头列表选 `OBS Virtual Camera` |
| OBS 本身 | 脚本自动加载 `USBWebcam` 场景集合，无需手工配置 |

声音：链路只传画面。麦克风用 Mac 自带的或外接摄像头的麦。

## 文件清单

| 路径 | 作用 |
|---|---|
| `start-usb-webcam.sh` | 一键启动脚本（读状态文件、USB/Wi-Fi 分支、动态生成 OBS 场景） |
| `app/usbwebcam.apk` | 编译好的手机端安装包（`com.champ.usbwebcam`） |
| `app/AndroidManifest.xml` | 清单：相机权限、锁屏可见、常亮、debuggable、**无方向锁定** |
| `app/java/com/champ/usbwebcam/MainActivity.java` | 两级界面、设置状态机、摄像头枚举与选择、固定清晰度档位、Camera2 + MediaCodec、方向锁定与竖屏裁切、状态文件 |
| `app/java/com/champ/usbwebcam/GuideDialog.java` | 电脑端操作弹窗 |
| `app/java/com/champ/usbwebcam/H264Server.java` | 裸 H.264 HTTP 服务（多客户端广播、背压、可反复启停） |
| `app/build.sh` | 离线构建：`aapt2 → javac → d8 → zipalign → apksigner → adb install` |
| `app/USBWebcam.template.json` | 干净的 OBS 场景模板，脚本运行时按分辨率覆盖生成 |
| `designs/USBWebcam/usb-webcam-prototype.html` | 界面原型（单文件 HTML，可点击两级流程） |
| `README.md` | 本文 |

OBS 侧配置在 `~/Library/Application Support/obs-studio/`：

- `user.ini`：`SceneCollection=USBWebcam` / `SceneCollectionFile=USBWebcam.json`
- `basic/scenes/USBWebcam.json`：由脚本每次启动前从模板生成（OBS 退出会把内存场景写回文件，所以必须覆盖）

## 改源码后重新装机

```
/Volumes/Sam-1T/document/code/apps/webcam/app/build.sh
```

不需要 Gradle、Android Studio 或联网；有设备时自动 `adb install -r`，**没设备也能编译出 APK**（跳过安装并提示手动安装命令）。

| 想改什么 | 改哪里 |
|---|---|
| 帧率 | `MainActivity.java` 的 `FPS` |
| 码率 | `bitrateFor()` 的系数与 2–35 Mbps 钳制范围 |
| 清晰度档位 | `loadResolutions()` 里的固定三项（1280×720 / 1920×1080 / 2560×1440）与按钮标签 |
| 端口 | `PORT`，同时改脚本 `PHONE_PORT` / `LOCAL_PORT` 与 App 的 USB URL |
| 弹窗步骤 | `GuideDialog.java` 的 `steps()` |
| OBS 画布适配 | `start-usb-webcam.sh` 里生成场景的 python3 段 |

## 常见问题

**Q：脚本报「手机未连接或未授权 USB 调试」**
重新插线，手机上点「一律允许 USB 调试」。`/opt/homebrew/bin/adb devices` 应显示 `device`。

**Q：重新插线后没画面**
`adb forward` 会随 USB 重连或 adb server 重启而丢失，重跑一次脚本即可。

**Q：脚本自检一直拿不到 HTTP 200**
看手机 App 是否停在二级「推流中」页面。若手机处于**锁屏**（尤其 PIN / 密码 / 图案），`SurfaceView` 不会创建，相机与推流起不来：**先手动解锁一次**，之后 App 靠常亮标志保持在前台。息屏但没有安全锁屏时，脚本会自动唤醒屏幕。

**Q：视频应用里看不到 OBS Virtual Camera**
先确认相机扩展已批准，然后退出并重开视频应用。

**Q：Wi-Fi 模式连不上**
确认手机与 Mac 在同一网段、路由器没开 AP 隔离；地址卡片上的 IP 与 Mac 能 ping 通；手机 App 防火墙/省电策略没限制后台。延迟或画质不稳时切回 `--mode usb`。

**Q：2K 1440P 起不来**
2K 码率约 14 Mbps、发热与耗电比 1080P 明显；若设备编码器不支持 2560×1440，请切回全高清。

**Q：清晰度和分辨率有什么区别？**
清晰度是可选项（720P / 1080P / 1440P），分辨率是「清晰度 × 画面方向」算出的结果展示：横屏时等于清晰度尺寸，竖屏时宽高互换。

**Q：选竖屏后画面方向不对**
竖屏由 OpenGL 输出 `1080 × 1920`：手机竖放时把横屏相机画面旋转 90°；手机横放时自动从画面中心裁切 9:16，保持正立并满屏。若横放时仍看到侧躺画面，检查系统是否关闭了自动旋转（App 以开始推流前的屏幕方向判断）。

**Q：恢复原来的 OBS 场景集合**

```
perl -pi -e 's/^SceneCollection=.*/SceneCollection=未命名/; s/^SceneCollectionFile=.*/SceneCollectionFile=未命名.json/' "/Users/champ/Library/Application Support/obs-studio/user.ini"
```

## 使用约束

- USB 模式下数据线保持连接；**OBS 必须常驻**，关掉虚拟摄像头就没了
- 手机保持亮屏、App 在前台；锁屏或相机被抢会导致画面中断
- 只传画面，不传声音
- 脚本会重启手机端 App 与 OBS，别同时用 OBS 做直播或录制
- 每次跑脚本 App 会重启，画面短暂中断是正常的
- 竖屏 9:16 走 GL 旋转，建议连上真机用 `ffprobe` 与解码帧各验一次

## 为什么没用现成方案

- Android 原生 UVC（DeviceAsWebcam）：这台手机未启用，USB 功能列表里没有 webcam
- 小米「跨设备相机」：走 Wi-Fi，实测卡顿；官方无 USB 选项
- DroidCam：官网没有 macOS 客户端
- Iriun：需付费订阅
- Camo：免费档 720p，4K 需订阅
- DSH Webcam：MPEG-TS 打包存在 `ArrayIndexOutOfBoundsException`，运行中必崩

完整排查与实现记录见 `.workbuddy/memory/2026-12-05.md`。

# 小米 15 Ultra 视频录制 APP 实现计划（v1）

> **For agentic workers:** REQUIRED: Use superpowers:subagent-driven-development (if subagents available) or superpowers:executing-plans to implement this plan. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在小米 15 Ultra 上录制 1080p30 HEVC 视频 + 外接 USB 麦 48k/24bit 无损 PCM，封装为单个 MOV 母带文件，可直接导入剪映。

**Architecture:** 双层解耦——视频走 Camera2→MediaCodec HEVC，音频走已验证的 AAudio `UNPROCESSED`（环形缓冲输出，不再写 WAV），单一 native 写线程消费两路数据并流式写 MOV（`hvc1` 视频 copy + `in24` 24bit PCM 直存），停止时回填 `moov`。不引入 FFmpeg/CameraX，纯原生。

**Tech Stack:** Kotlin（AGP 9.5.3，Gradle 9.9.2，内置 Kotlin）+ NDK C++17（CMake 3.31.6，NDK 28.2，arm64-v8a）+ Camera2 + MediaCodec + AAudio。真机走**无线 ADB**：端口每次开启都会变，本轮（2026-11-28）为 `192.168.31.217:44719`；下文命令示例里的 `34855` 是旧端口，执行时按当次开发者选项显示的端口替换。

**Spec:** `docs/superpowers/specs/2026-11-28-xiaomi15u-v-mov-design.md`

### 进度快照（2026-11-28 21:1x–21:3x 启动图标 v2，端口 40385）

> 本轮只换图标设计（星章 → 相机 + 压扁「冠军」小字），**应用名不变、录制尺寸 / 成片方向链路零改动**，仍是 §14.8。

| 项 | 状态 |
|---|---|
| 图标主体 | ✅ 香槟金相机（机身 / 取景器凸起 / 红色快门 / 闪光灯窗 / 同心镜头），深蓝渐变底保留 |
| 压扁小字 | ✅ 「冠军」横向拉伸 1.15× / 垂直压扁 0.62×，金色实心 + 0.45 同色描边；安全区 r≤33 |
| 中文矢量 | ✅ 脚本内置纯标准库 sfnt/cmap4/glyf 读取器提取字形轮廓，pathData 自包含，无第三方字体依赖 |
| 主题图标 / PNG | ✅ monochrome 与 5 档密度 PNG 同步重生成 |
| 矢量版验证 | ✅ VectorDrawable → SVG → headless Chrome 渲染；修掉圆路径笔误与字重过细 / 过粗两次迭代 |
| 编译 / 装机 | ✅ BUILD SUCCESSFUL；aapt label/icon 确认；MIUI 安装弹窗超时后解锁重试成功 |
| 录制回归 | ✅ `hevc 1600×1200 / 45 帧 + pcm_s24be / 1.6s`，ffmpeg 解码 exit 0，测试文件已清理 |

详见 spec **§14.12**。⚠️ 自动化快门坐标已变为 **(540, 2182)**。

### 进度快照（2026-11-28 20:3x 品牌资产 + 取景框上移，端口 40385）

> 本轮只动 UI 布局与品牌资源，**录制尺寸 / 成片方向链路零改动**，现行成片行为仍为下方 19:2x 快照（§14.8）。

| 项 | 状态 |
|---|---|
| 应用名 | ✅ `冠军录像机`（`strings.xml` + Manifest label），`aapt dump badging` 已确认 `application-label:'冠军录像机'` |
| 启动图标 | ✅ 自适应图标（深蓝渐变 / 金色八芒星章 / 红色 REC 镜头）+ monochrome 主题图标 + 5 档密度 PNG；`tools/gen_launcher_icon.py` 可复现 |
| 通知品牌 | ✅ 渠道名 / 标题 / 小图标统一为「冠军录像机」，小图标改自绘 `ic_stat_record.xml` |
| 文件默认不展开 | ✅ `filesOpen=false`（修正与原型 v0.5 不一致），真机显示「展开文件」/「录像文件（0）」 |
| 预览框靠上 | ✅ 顶部栏固定 48dp，取景框 + 叠加层 `TOP\|CENTER_HORIZONTAL` + `topMargin=48dp`，上沿贴「网格 / 比例」栏下沿；原型 `.viewfinder` 同步 `top:64px` |
| 编译 / 装包 | ✅ BUILD SUCCESSFUL in 10s，装包后真机截图确认布局 |
| 录制回归 | ✅ 短录 `hevc 1600×1200 / 223 帧 / 7.53s / 16.7MB`，ffmpeg 解码 exit 0；测试文件已清理 |

详见 spec **§14.11**。

### 进度快照（2026-11-28 19:2x 真机证伪 §14.9 + 故障修复，端口 40385）

> **本节为现行定稿**：用户目标「竖握 3:4 / 横握 4:3 零裁切」在 Camera2 直出链路上**不成立**；当前可播放行为为 §14.8（正立 4:3 / 16:9）。

| 项 | 状态 |
|---|---|
| 静态探测 | ✅ `availableStreamConfigurations` 只列横版尺寸（无任何 3:4 竖版 `0x22`）；`availableRotateAndCropModes=[0]`；编码器 `can-swap-width-height=true` |
| 真机实测 1200×1600 | ❌ MediaCodec configure 成功，但 Camera HAL 拒绝：`CamX CheckValidStreamConfig() Invalid ... format: 34 (1200 x 1600)` → `configure FAILED ret:-22` → `capture session configure failed`，产物 0 字节 |
| §14.9 方案 | ❌ **证伪**。「编码器能编竖帧 ≠ Camera 能给竖帧」，§14.9「唯一未知」答案为否 |
| 现行定稿 | ✅ 回到 §14.8：`rot=0` 单位阵、编码帧 = 成片 4:3 (1600×1200) / 16:9 (1920×1080)；详见 spec **§14.10** |
| 故障 | 诊断尺寸残留静态变量 → 用户手动录制的 3 段均为 0 字节、不能播放 |
| 修复 | ✅ `force-stop` + 干净启动；**源码移除全部 `rotdeg/encw/ench` 注入入口**，`ROTATION_DEG=0` 常量化；编译装包（19:2x）；清理 0 字节坏文件与 MediaStore 记录 |
| 终验 | ✅ `V_20261128_192331.mov` = `hevc 1600×1200 / 44 帧 + pcm_s24be / 1.58s / 2.5MB`，`ffmpeg -f null -` exit 0，链路 `capture session configured → mov start ok → movClose=true` |
| 待决策 | ⬜ 是否投入 **v2 GL 中转烘焙**（Camera→SurfaceTexture/GL 旋转 90°→编 1200×1600），这是唯一能达成用户目标的架构路径，工作量较大 |

**下一步**：等用户决定 v2 是否开工；在此之前不再改动录制尺寸链路。剩余真机待验项（剪映导入 / USB 麦热插拔 / M5 长录）见 #12。

---

### 进度快照（2026-11-28 18:2x 新目标离线论证，待真机探测）

> 用户新目标：**竖握成片正立 3:4 / 横握正立 4:3，两者尽量不裁切**。本轮未连真机、未装 APK、未重录。

| 项 | 状态 |
|---|---|
| 几何可行性 | ✅ 4:3 与 3:4 互为转置，旋转不丢像素，零裁切可同时成立 |
| `tkhd` 矩阵方案 | ❌ **离线四格候选择一证伪**：0° 正立但横向、90/270 竖向但侧躺、180 倒立，无「正立 + 竖向 3:4」 |
| §14.8 误判撤回 | ✅ ffmpeg 标准竖拍 90° 文件的 `tkhd` 宽高写的是**编码尺寸 320×240**，我们的写法合规 |
| 根因 | 编码帧内容相对世界正立且与握持方向无关（竖/横帧 NCC 0° = +0.5911，其余为负） |
| 样本局限 | 横屏片是 `user_rotation=1` 改系统方向录的，手机物理没转，**不能定真实旋转行为** |
| 唯一正确解 | 编码帧尺寸随方向变：竖 1200×1600 / 横 1600×1200，都不写矩阵；编码器 `can-swap-width-height=true` + L4.0 面积不变 |
| 唯一未知 | Camera2 `SCALER_STREAM_CONFIGURATION_MAP` 是否列出 3:4 竖版 `IMPLEMENTATION_DEFINED` 输出（§13.5.1 从未探测竖版） |
| 代码 | 诊断版：`EXTRA_ROTATION` 链路恢复 + `rotdeg` 开关；默认 `PORTRAIT_ROTATION_DEG=0`（维持正立 4:3，避免又倒立）；`gradle assembleDebug` BUILD SUCCESSFUL in 5s |
| 文档 | spec 新增 **§14.9**、撤回 §14.8 根因第 3 点、§0 加注记；本快照；工作日志 |

**下一步阻塞**：需用户提供当前无线调试端口。真机一次完成：探测竖版尺寸 → 物理旋转手机竖/横各录一段 → 定稿方向化编码尺寸 → 编译装包 → ffprobe + 手机播放双确认。详见 spec §14.9「待真机」。

---

### 进度快照（2026-11-28 17:55 成片 180° 倒立修复，未连真机）

> 用户手动实测「预览正常、成片倒立 180°」，明确要求**不做真机验证**。本轮为**纯离线修复 + 编译**，未装 APK、未重录。
> - **根因**：预览与编码是同一个 `CameraCaptureSession` 的两个 target，拿到同一份已正立的 buffer（§14.7 已实测）；成片却仍按 §14.5 旧定案写 `tkhd` 旋转矩阵，`rotationHint()` 在 `ROTATION_270` 返回 **180** → 播放器把矩阵套到已正立像素上，写多少度倒多少度。详见 spec §14.8。
> - **修复**：成片恒写单位矩阵（`rotationDeg = 0`）；删 `rotationHint()` / `EXTRA_ROTATION` / `sensorOrientation` 整条链路；`displayRatio` 固定 `4:3` / `16:9`；**预览 transform、取景框、档位、音频、muxer 结构零改动**。
> - **离线实证**：patch 后的 MOV `ffprobe` 无 rotation side data、`hevc/hvc1 1600×1200` + `pcm_s24be/in24 48k/2ch/24bit`、解码 exit 0、抽帧与原始编码帧逐像素一致（正立 1600×1200）。
> - **编译**：`gradle assembleDebug` BUILD SUCCESSFUL in 8s，仅 1 个 deprecated 警告；APK 17:51 产出 3,168,415 bytes。
> - **定案变更**：§14.5「竖握 3:4 / 横握 4:3」**废弃**，成片比例恒为 4:3 / 16:9；正立竖版 3:4 需 v2 像素级烘焙旋转（GL 中转 + 1200×1600 编码帧）。
> - **仍待用户确认**：手机播放器成片正立、剪映导入、USB 麦热插拔、M5 稳定性。

### 进度快照（2026-11-28 13:40 真机端到端验收通过 + 预览角度修复）

> **本轮真机验收（端口 33629）已跑完**：2×2 方向/档位表四格全部实录并 ffprobe 合格，详见 spec §14.7 与工作日志。
> - 竖满幅 3:4：`1600×1200 / 18.5M / rot=90` → `rotation=90` + 标准竖拍矩阵，ffmpeg 显示 1200×1600。
> - 横满幅 4:3：`1600×1200 / rot=0`；横 16:9：`1920×1080 / 20M / rot=0`；竖 9:16：`1920×1080 / rot=90`。
> - 双轨 `hevc + pcm_s24be/in24`、PTS 零重复、电平、文件列表刷新、状态机不误开多段、录制中按 Home 后台保活，全部通过。
> - 用户反馈「预览框画面角度不对」→ 8 种变换真机截图对比后**取消预览 `postRotate(90f)`**，竖/横屏均正立填满；成片 tkhd 链路零改动（spec §14.7）。
> - 仍待用户配合：USB 麦热插拔自动停止、剪映导入正立确认；M5 稳定性未开始。

### 进度快照（2026-11-28 11:58 代码改造完成，待真机验收）

> 勾选依据：源码文件存在 **且** spec / 本轮真机有验证结论。未勾项均为**未验证或实测有缺陷**，不代表未写代码。
> 本轮「开始代码改造」已正式改 Kotlin + native 源码并 `gradle assembleDebug` 编译通过，详见 spec §14.6。

| Chunk | 状态 | 依据 |
|---|---|---|
| 0 脚手架 M0 | ✅ 完成 | Gradle/AGP/NDK 就位，`app-debug.apk` 3.0M，真机预览正常 |
| 1 音频 M2 | ✅ 完成 | spec §13.3：48k/24bit 精确零丢帧；dev=23 / 2069 两组复验 |
| 2 Muxer M3 | ✅ 完成 | spec §13.1：`hvcC` 逐字节一致、ffprobe 正确、剪映导入通过；**本轮新增 tkhd 旋转矩阵并本地校准** |
| 3 编码 M1 | ✅ 完成 | spec §13.2：`c2.qti.hevc.encoder` 1080p30 5s 138 帧零错误 |
| 4 集成 M4 | 🔨 **改造完成、编译通过，待真机验收** | 本轮落地：方向 A（fullUser + configChanges）、UI 按原型 v0.4 重写、1600×1200/18.5M 档位、tkhd 旋转矩阵（本地四档验证）、USB 麦拔出自动停止、状态机/文件列表修复（spec §13.5.3 的 5 项已在代码层闭合）。**剩真机复核**：竖握 ffprobe rotation=90、剪映正立 3:4、1600×1200 出流、热插拔、后台保活 |
| 5 稳定性 M5 | ⬜ 未开始 | 30min 长录 / 强杀恢复 / 10 次启停待跑 |

**A 方案基线结论**：设备 `25019PNF3C` / Android 17 / API 37 / SM8750，`1600×1200` 经 `media_codecs.xml` + `availableStreamConfigurations`（含 `IMPLEMENTATION_DEFINED`）双重确认支持，**无需回退 1440×1080**；1080p30 基线 MOV 合格，外接麦电平比内置麦高约 22 dB。

**代码改造收尾状态**：`gradle assembleDebug` BUILD SUCCESSFUL（3 个 deprecated 警告），APK 11:58 产出（3.0M），合并 Manifest 为 `fullUser` + `configChanges`，`movOpen` JNI 符号带新签名。收尾时无线调试端口 `44719` 已失效、设备离线，**真机验收待重新连接**（见 spec §14.4）。

**已验证参考工程:** 同级目录 `../audio-record`（AAudio 48k/24bit 真机零丢帧验证通过，构建配置可照搬）。

---

## 文件结构

```
xiaomi15U-V/
├── build.gradle.kts                    # 根，照搬 audio-record（AGP 9.5.3）
├── settings.gradle.kts                 # rootProject.name = "xiaomi15U-V"
├── gradle.properties                   # 照搬
├── gradlew / gradlew.bat / gradle/wrapper/*   # 照搬（Gradle 9.9.2）
├── local.properties                    # sdk.dir=/Users/champ/Library/Android/sdk
└── app/
    ├── build.gradle.kts                # namespace com.xuanyuan.xiaomi15u，minSdk 35/target 37，externalNativeBuild
    └── src/main/
        ├── AndroidManifest.xml         # CAMERA/RECORD_AUDIO/前台服务 camera|microphone
        ├── java/com/xuanyuan/xiaomi15u/
        │   ├── MainActivity.kt         # 预览 + UI + 录制控制 + 文件列表
        │   ├── RecordingService.kt     # 前台服务保活
        │   ├── NativeBridge.kt         # JNI 入口（单例）
        │   ├── audio/AudioCapture.kt   # AAudio 封装：拉帧、取电平
        │   ├── camera/CameraRecorder.kt# Camera2 + MediaCodec HEVC
        │   └── muxer/MovWriter.kt      # native muxer 封装，写线程驱动
        └── cpp/
            ├── CMakeLists.txt          # 链接 aaudio + log
            ├── common.h                # 共享：环形缓冲、log 宏
            ├── aaudio_capture.h / .cpp # 采集 + 环形缓冲 + 电平（移植自 audio-record）
            ├── nal_parse.h / .cpp      # H.265 Annex-B 解析 → 长度前缀 + 构建 hvcC
            ├── mov_muxer.h / .cpp      # MOV 封装：ftyp/moov/mdat
            ├── ringbuf.h               # 无锁环形缓冲（SPSC）
            └── jni_bridge.cpp          # JNI 导出
```

**职责边界：**
- `aaudio_capture`：只负责从 AAudio 读 PCM 进环形缓冲 + 计量电平，不做文件 I/O。
- `nal_parse`：纯函数，输入 Annex-B 字节，输出长度前缀 NAL + 提取 VPS/SPS/PPS 构建 hvcC。无状态、可单测。
- `mov_muxer`：只写文件 + 维护 sample table，不关心数据来源。
- `MovWriter`（Kotlin）：唯一写线程，从音频环形缓冲 + 视频队列取数据喂给 `mov_muxer`，保证单线程 I/O。
- `CameraRecorder`：只管 Camera2 会话 + 编码，编码输出回调里把帧丢进 `MovWriter` 的视频队列（小容量、背压丢帧策略由队列实现）。

---

## Chunk 0: 工程脚手架（M0）

**目标：** 工程能编译、安装、启动，显示 Camera2 预览（先不录）。

### Task 0.1: 复制 Gradle 构建骨架

- [x] 从 `../audio-record` 复制以下到 `/Volumes/Sam-1T/document/code/apps/xiaomi15U-V/`：
  `build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`、`gradlew`、`gradlew.bat`、`gradle/`（整个目录）
- [x] 编辑 `settings.gradle.kts`：`rootProject.name = "xiaomi15U-V"`
- [x] 新建 `local.properties`：
  ```
  sdk.dir=/Users/champ/Library/Android/sdk
  ```
- [x] 新建 `app/build.gradle.kts`（照搬 audio-record，改包名 + CMake 不变）：
  ```kotlin
  plugins {
      id("com.android.application")
  }
  android {
      namespace = "com.xuanyuan.xiaomi15u"
      compileSdk = 37
      defaultConfig {
          applicationId = "com.xuanyuan.xiaomi15u"
          minSdk = 35
          targetSdk = 37
          versionCode = 1
          versionName = "0.1.0"
          ndk { abiFilters += "arm64-v8a" }
      }
      externalNativeBuild {
          cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" }
      }
      buildTypes { release { isMinifyEnabled = false } }
      compileOptions {
          sourceCompatibility = JavaVersion.VERSION_17
          targetCompatibility = JavaVersion.VERSION_17
      }
  }
  ```
- [x] 新建 `app/src/main/cpp/CMakeLists.txt`：
  ```cmake
  cmake_minimum_required(VERSION 3.22)
  project(xiaomi15u_native CXX)
  set(CMAKE_CXX_STANDARD 17)
  add_library(xiaomi15u_native SHARED
      jni_bridge.cpp
      aaudio_capture.cpp
      nal_parse.cpp
      mov_muxer.cpp
  )
  target_link_libraries(xiaomi15u_native aaudio log)
  ```
- [x] 先建一个最小 `jni_bridge.cpp` 占位（空 `extern "C"`）确保能链过，后面 Chunk 1/2/3 再填。

### Task 0.2: AndroidManifest

- [x] 新建 `app/src/main/AndroidManifest.xml`：
  ```xml
  <manifest xmlns:android="http://schemas.android.com/apk/res/android">
      <uses-permission android:name="android.permission.CAMERA" />
      <uses-permission android:name="android.permission.RECORD_AUDIO" />
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
      <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
      <uses-feature android:name="android.hardware.camera.any" android:required="true" />
      <application
          android:label="小米录像"
          android:theme="@android:style/Theme.Material.NoActionBar"
          android:supportsRtl="true">
          <activity android:name=".MainActivity" android:exported="true">
              <intent-filter>
                  <action android:name="android.intent.action.MAIN" />
                  <category android:name="android.intent.category.LAUNCHER" />
              </intent-filter>
          </activity>
          <service android:name=".RecordingService"
              android:exported="false"
              android:foregroundServiceType="camera|microphone" />
      </application>
  </manifest>
  ```

### Task 0.3: 最小 MainActivity + 预览

- [x] 新建 `MainActivity.kt`（先只做：申请权限 + Camera2 后置主摄预览到一个 TextureView/SurfaceView，不录制）。
- [x] 验证编译安装：
  ```bash
  cd /Volumes/Sam-1T/document/code/apps/xiaomi15U-V
  ./gradlew assembleDebug
  adb -s 192.168.31.217:34855 install -r app/build/outputs/apk/debug/app-debug.apk
  adb -s 192.168.31.217:34855 shell am start -n com.xuanyuan.xiaomi15u/.MainActivity
  ```
- [x] 预期：真机上看到后置摄像头预览，无崩溃。`adb logcat -s xiaomi15u` 无 fatal。

**Chunk 0 完成标准：** `assembleDebug` 成功、APK 安装后预览正常。

---

## Chunk 1: 音频采集层（M2）—— 先做，因为已验证

**目标：** AAudio 48k/24bit 采集进环形缓冲，UI 电平表随声音动（暂不写文件，先把采集通路跑通）。

### Task 1.1: 移植 AAudio 采集，改为环形缓冲输出

参考 `../audio-record/app/src/main/cpp/aaudio_rec.cpp`，新建 `ringbuf.h`（SPSC 无锁环形缓冲，存字节）、`aaudio_capture.h/.cpp`：

- [x] `ringbuf.h`：模板 `RingBuffer<T>` 或字节缓冲，`write(data,len)`/`read(data,len)`，单生产者单消费者，容量固定（如 1 秒 = 48000*2*3 = 288000 字节，取 2 的幂次上取整 524288）。
- [x] `aaudio_capture.cpp`：
  - `start(fd)` 改为：打开 AAudio 流（参数与 audio-record 完全一致：48k/2ch/`UNPROCESSED`/降级链 I24→FLOAT→I16），`requestStart`，启动**读线程**循环 `AAudioStream_read` → 转成统一 24bit packed → 写入环形缓冲 → 计量电平（复用 audio-record 的 `measure` 逻辑）。
  - **不写 WAV**；`fd` 参数暂时不用（或保留用于后续 muxer）。
  - `stop()`：停流、join 读线程、返回统计（`"STOPPED %.2fs"`）。
  - `getLevels()`：返回 `[peakL, peakR, rmsL, rmsR, clipL, clipR]`（复用 audio-record）。
  - `readPcm(buf, maxBytes)`：供写线程从环形缓冲拉数据（非阻塞，返回实际字节数）。
- [x] 保留协商信息字符串返回（`"OK 48000Hz 2ch PCM_I24_PACKED ..."`），供 UI 角标。

### Task 1.2: JNI 桥 + Kotlin AudioCapture

- [x] `jni_bridge.cpp` 导出：`startAudio`、`stopAudio`、`getAudioLevels`、`readAudioPcm`。
- [x] `NativeBridge.kt`：`object NativeBridge { init { System.loadLibrary("xiaomi15u_native") } external fun ... }`。
- [x] `AudioCapture.kt`：封装，提供 `start()/stop()` 与 `getLevels()`，内部不做线程（读 PCM 由 MovWriter 写线程调用 `readAudioPcm`）。

### Task 1.3: UI 电平表

- [x] 在 `MainActivity` 加立体声电平表（复用 audio-record `updateMeter` 逻辑：L/R 两条 ProgressBar + dB 文本 + clip 红灯），80ms 轮询 `NativeBridge.getAudioLevels()`。
- [x] 加格式角标：显示 `48k/24bit · USB麦`（解析 `startAudio` 返回串），无 USB 麦时显示「内置麦」。
- [ ] 加一个测试按钮「测试录音」：`startAudio` 5 秒后 `stopAudio`，logcat 打印电平，确认电平随声音变化、返回串显示 `PCM_I24_PACKED`。 `〔保留未勾〕现 UI 为「编码器自检」按钮，无独立「测试录音」入口；M2 采集链路早期真机验证见 spec §13.3。`

- [x] 验证：
  ```bash
  ./gradlew assembleDebug && adb -s 192.168.31.217:34855 install -r app/build/outputs/apk/debug/app-debug.apk
  adb -s 192.168.31.217:34855 shell am start -n com.xuanyuan.xiaomi15u/.MainActivity
  # 插 DJI 接收器，点测试录音，看 UI 电平 + logcat
  adb -s 192.168.31.217:34855 logcat -s xiaomi15u
  ```
- [x] 预期：logcat 出现 `OK 48000Hz 2ch PCM_I24_PACKED SHARED`，电平表随说话动。

**Chunk 1 完成标准：** 48k/24bit 采集进环形缓冲，电平表正常，协商信息命中 I24_PACKED。

---

## Chunk 2: MOV Muxer + NAL 解析（M3 核心，最高风险）

**目标：** 先在**主机端（macOS g++）**用合成数据测通 muxer，产出能用 ffprobe 解析、剪映能导入的 MOV；再集成进 Android。**先不接真实相机/音频，用合成 H.265 + 合成 PCM 喂。**

### Task 2.1: NAL 解析器 `nal_parse`

- [x] `nal_parse.h/.cpp`，纯函数：
  - `std::vector<uint8_t> buildHvcC(const uint8_t* vps,int vpsLen, const uint8_t* sps,int spsLen, const uint8_t* pps,int ppsLen)`：按 ISO 14496-15 构建 HEVCDecoderConfigurationRecord。**先剥离每个参数集前可能带的 Annex-B 起始码**（MediaCodec 的 csd 有时带 `00 00 00 01`、有时不带，必须兼容）。HEVC NAL 头占 **2 字节**，SPS 头再占 1 字节（vps_id 4bit + max_sub_layers 3bit + nesting 1bit），故以含 NAL 头的 sps 为基准：`profile_idc = sps[3]&0x1f`、`profile_compat = sps[4..7]`（4 字节大端）、`constraint = sps[8..13]`（6 字节）、`level_idc = sps[14]`（需至少 15 字节）；`numTemporalLayers = ((sps[2]>>1)&0x7)+1`、`temporalIdNested = sps[2]&1`（从 SPS 头取，单分层时为 1/1）。hvcC 固定头部须**完整**写出：configurationVersion=1、上述 profile/constraint/level、min_spatial_segmentation_idc=0（掩码 0xF000）、parallelismType=0（掩码 0xFC）、chroma_format_idc=1、bit_depth_luma/chroma=0、avgFrameRate=0、constantFrameRate=0、numTemporalLayers、temporalIdNested、`lengthSizeMinusOne=3`、numOfArrays=3；随后 VPS/SPS/PPS 三个 array（`array_completeness=1`，每个 NAL 前 2 字节长度）。
  - `bool annexBToMp4(const uint8_t* in, int inLen, std::vector<uint8_t>& out, bool stripParams)`：扫描起始码（00 00 01 / 00 00 00 01），每个 NAL 前写 4 字节大端长度；`stripParams=true` 时跳过 type 为 VPS(32)/SPS(33)/PPS(34)/AUD(35)/EOS(36)/EOB(37) 的 NAL，保留 SEI(39) 与 VCL。
- [x] **主机单元测试**：建 `test/nal_test.cpp`（不进 Android 构建，g++ 编译）。测试 1（关键）：用 ffmpeg 生成真实 HEVC 裸流 `ffmpeg -f lavfi -i testsrc=320x240:rate=30 -t 0.2 -c:v libx265 -x265-params keyint=30 -f hevc /tmp/t.h265`，解析出 VPS/SPS/PPS 喂 `buildHvcC`；再 `ffmpeg -i /tmp/t.h265 -c copy -f mp4 /tmp/t.mp4` 生成参考，用 `mp4box -ddp hvcC /tmp/t.mp4` 或自写解析取出参考 hvcC，**逐字节比对**与我们的 `buildHvcC` 输出一致（profile/level/chroma/bit_depth 字段必须全等）。测试 2：断言 `annexBToMp4` 剥离参数集后输出长度 = 仅 VCL+SEI 字节 + 每 NAL 4 字节长度前缀。
  ```bash
  cd app/src/main/cpp && g++ -std=c++17 -I. test/nal_test.cpp nal_parse.cpp -o /tmp/nal_test && /tmp/nal_test
  ```

### Task 2.2: MOV Muxer `mov_muxer`

`mov_muxer.h/.cpp`，class `MovMuxer`：
- [x] 状态：`FILE* f`；`int64_t mdatContentStart`；视频/音频各自 `vector<uint32_t> sampleSizes`、`vector<uint64_t> sampleOffsets`（相对 mdat 内容起点）、`vector<uint32_t> sampleDurations`（轨内 timescale）、`vector<uint32_t> keyframeIdx`（视频，1-based）；视频 `vector<int32_t> cttsOffsets`；`vector<uint8_t> hvcC`；timescale 视频 90000 / 音频 48000。
- [x] `bool open(const char* path)`：写 `ftyp`（major `qt  `，minor=0，compatible `isom`/`mp42` 共 2 个 → 8+4+4+8 = **24 字节**）→ 写 `mdat` 占位头（16 字节：size=1 + `mdat` + 8 字节 largesize=0 占位），记录 `mdatContentStart = ftell`。
- [x] `void setVideoConfig(vps/sps/pps)`：调 `buildHvcC` 存起来（首帧前调用）。
- [x] `void writeVideoSample(const uint8_t* annexB, int len, int64_t ptsUs, bool keyframe)`：`annexBToMp4` 转长度前缀 → 记录 size/offset → `fwrite` → 记录该帧 composition PTS `cts = round((ptsUs - firstVideoPtsUs) * 90000 / 1e6)`（首帧 cts=0）。`stts` 的 delta 用**真实相邻帧 cts 之差**（不硬编码 3000，避免丢/补帧时 DTS 漂移）；`ctts` offset = cts − 累计 stts delta，**当全部 offset 为 0 时不写 ctts box**（手机 HEVC 通常无 B 帧，全 0；硬写伪 offset 会致播放器错误重排）。keyframe 入 `keyframeIdx`（1-based）。
- [x] `void writeAudioSample(const uint8_t* s24le, int frames)`：把 24bit LE 逐样本翻成 BE → 记录 size（`frames*2*3`）/offset → `fwrite` → duration=`frames`。**固定 1024 帧一块**由调用方保证。
- [x] `void close()`：`fflush`；记下 mdat 内容字节数 → seek 回 mdat 头，回填 8 字节 largesize（内容字节数 + 16? 不，largesize = 整个 box 大小 = 16 + contentSize）；seek 到文件末尾写 `moov`。
- [x] `moov` 写入：`mvhd`（movie timescale 1000，duration = max(视频/音频时长换算到 1000)）→ 两条 `trak`：
  - 视频 `trak`：`tkhd`（width=1920<<16, height=1080<<16）→ `mdia`/`mdhd`（timescale 90000, duration=sumDurations）→ `hdlr(vide)` → `minf`（`vmhd` + `dinf`/`dref` + `stbl`）。`stbl`：`stsd`（1 个 `hvc1` sample entry：86 字节 VisualSampleEntry + 内嵌 `hvcC` box）、`stts`（从 sampleDurations 压缩）、`ctts`（仅当存在非零 offset）、`stsc`（单条目 {1,1,1}）、`stsz`（每帧大小 + count）、`co64`（每帧绝对偏移 = `mdatContentStart + sampleOffset`）、`stss`（关键帧列表）。
  - 音频 `trak`：`tkhd`（volume=1<<8? 0x0100）→ `mdia`/`mdhd`（timescale 48000）→ `hdlr(soun)` → `minf`（`smhd` + `dinf` + `stbl`）。`stbl`：`stsd`（1 个 `in24` SoundSampleEntry：box 头 8 + 6 reserved + 2 dref + 20 字节 sound 字段 = 36 字节；channelcount=2, samplesize=24, samplerate=48000<<16）、`stts`、`stsc`{1,1,1}、`stsz`、`co64`。无 `stss`/`ctts`。
- [x] box 写入用 helper：`writeBoxHeader(type, size)`、`writeU8/U16/U32/U64`（大端）、`write32b`/`write64b`。

### Task 2.3: 主机端集成测试（合成数据）

- [x] 建 `test/muxer_host.cpp`（g++ 编译，不进 Android）：合成一段**真实可解码的 H.265**（用 macOS 的 `ffmpeg` 生成：`ffmpeg -f lavfi -i testsrc=size=320x240:rate=30 -t 1 -c:v libx265 -f hevc /tmp/test.h265`，然后读此文件喂 muxer）+ 合成 1 秒 48k/24bit 正弦 PCM（写满 1024 帧一块），调 `MovMuxer` 产出 `/tmp/test.mov`。
- [x] 用 ffprobe 校验：
  ```bash
  ffprobe -show_streams /tmp/test.mov
  # 预期：stream 0 codec_name=hevc, width=320 height=240, r_frame_rate=30;
  #       stream 1 codec_name=pcm_s24be, sample_rate=48000, channels=2, bits_per_sample=24
  ffprobe -show_packets /tmp/test.mov | grep -c pts   # 音视频包都有 pts
  ```
- [x] 导入剪映（桌面端）确认有声有画、时长 1 秒。**不通过则回到 Task 2.2 比对 ffmpeg 生成的参考 MOV box 结构**：
  ```bash
  ffmpeg -i /tmp/test.h265 -f s24le -ar 48000 -ac 2 -i /tmp/test.pcm -c:v copy -c:a pcm_s24be /tmp/ref.mov
  mp4box -info /tmp/test.mov   # 或 ffmpeg -dump
  ```
- [x] 主机测试通过后，再把 muxer 接入 Android 构建（已在 CMakeLists 里）。

**Chunk 2 完成标准：** 主机端合成的 MOV 经 ffprobe 验证结构正确，剪映能正常导入播放。

---

## Chunk 3: 视频编码流水线（M1）

**目标：** Camera2 1080p30 → MediaCodec HEVC → 输出帧进队列（暂不写文件，先验证编码稳定不丢帧）。

### Task 3.1: CameraRecorder

- [x] `CameraRecorder.kt`：
  - `open(activity, previewSurface, onEncodedFrame)`：`cameraId=0`，查 `SCALER_STREAM_CONFIGURATION_MAP` 取 1920×1080；创建 `MediaCodec`（`video/hevc`，1920×1080，30fps，20Mbps CBR，I 帧间隔 30，`COLOR_FormatSurface`，硬编优先）→ `createInputSurface()`。
  - `createCaptureSession` 两个 target：previewSurface + codecInputSurface；`TEMPLATE_RECORD`，`AE_TARGET_FPS_RANGE=(30,30)`，`SCENE_MODE=OFF`、`EDGE_MODE=OFF`、`NOISE_REDUCTION_MODE=OFF`。
  - 编码输出线程：`dequeueOutputBuffer` → 取 `csd-0/1/2`（VPS/SPS/PPS，首帧一次性存起来给 muxer）→ 普通帧回调 `onEncodedFrame(data, ptsUs, isKeyframe)` → `releaseOutputBuffer`。
  - `close()`：按经验先停编码循环线程（原子标志 + join），再 stop/release MediaCodec、关闭相机会话。
- [x] 背压：`onEncodedFrame` 里把帧丢进 `MovWriter` 的视频队列（容量 3，`offer` 失败则丢弃旧帧——但丢视频帧会破坏 GOP，所以实际队列设 8 且正常不应堆积；若连续溢出则 logcat 告警，不丢关键帧）。本 Task 先用 `ArrayBlockingQueue` + 计数日志验证不堆积。

### Task 3.2: 验证编码（先落地为裸 .h265 临时文件）

- [x] 临时在 `MainActivity` 加「测试编码」按钮：启动 CameraRecorder，`onEncodedFrame` 把数据追加写进一个临时文件 `/sdcard/Download/test.h265`（用 MediaStore 或 app cache），录 5 秒停止。
- [x] pull 出来校验：
  ```bash
  adb -s 192.168.31.217:34855 pull /sdcard/Download/test.h265 /tmp/
  ffprobe -show_streams /tmp/test.h265
  # 预期：codec_name=hevc, width=1920 height=1080, r_frame_rate=30/1
  ffprobe -count_frames -show_entries stream=nb_read_frames /tmp/test.h265
  # 5 秒预期 ~150 帧
  ```
- [x] 预期：1080p30 HEVC，帧数 ≈ 150，无丢帧。若编码器对 20Mbps CBR 报错，降为 15Mbps 重试并在 spec 记录。

**Chunk 3 完成标准：** 1080p30 HEVC 编码稳定 5 秒无丢帧，ffprobe 确认参数。

---

## Chunk 4: 集成 + 同步 + UI + 落盘（M4）

**目标：** 把视频队列 + 音频环形缓冲接入 MovWriter 写线程，产出最终 MOV；加前台服务、录制 UI、文件列表、孤儿修复。

### Task 4.1: MovWriter 写线程

- [x] `MovWriter.kt`：
  - 持有一个 `LinkedBlockingQueue<EncodedFrame>`（视频，容量 8）和调用 `NativeBridge.readAudioPcm` 拉音频。
  - `start(fd, vps, sps, pps)`：native `movOpen(fd)` + `movSetVideoConfig(...)` → 启动写线程。
  - 写线程循环：
    1. 非阻塞拉视频帧（poll），有则 `movWriteVideoSample`。
    2. 拉音频：只要环形缓冲里 ≥ 1024 帧（6144 字节）就读一块 `movWriteAudioSample`。
    3. 音视频都无数据时短暂 sleep(2ms) 避免忙等。
  - `stop()`：置停止标志 → join 写线程 → `movClose()` → 返回文件路径。
  - PTS 对齐：视频首帧到达时记录 `firstVideoPtsUs`，每帧 `cts` 相对它归零；**音频起始帧号也在「首帧视频到达」这一刻记录**（而非写线程启动时），消除音视频启动顺序造成的 <50ms 起始差。音频 PTS 由 native `mov_muxer` 按累计帧数（减去起始帧号）自动算，sample duration = 帧数，天然从 0 累计。两者都从 0 开始。
- [x] JNI：`movOpen(fd)`、`movSetVideoConfig`、`movWriteVideoSample`、`movWriteAudioSample`、`movClose`。

### Task 4.2: 落盘 + 前台服务

- [x] `RecordingService.kt`：`camera|microphone` 前台服务，`ACTION_START` 时创建 MediaStore 条目（`Download/MOV/`，`video/quicktime`，`V_YYYYMMDD_HHmmss.mov`）→ 拿 fd → 启动 `MovWriter` + `AudioCapture.start` + `CameraRecorder.start`；`ACTION_STOP` 时逆序收尾（先停相机/音频，再停 MovWriter）。
- [x] 通知栏常驻（IMPORTANCE_LOW），点通知回 MainActivity。
- [ ] 引导：首次录制提示用户把电池策略设为「无限制」（HyperOS 后台冻结，audio-record 已踩坑）。 `〔用户 2026-11-28 定案取消〕App 常驻前台服务，不做电池策略引导；见 spec §14.1。改造 UI 时删除该按钮。`

### Task 4.3: 完整 UI + 文件列表

- [ ] `MainActivity`：全屏预览 + 录制大按钮 + 时长 + 电平表 + 格式角标（`1080p30·HEVC·20M` / `48k/24bit·USB麦`）+ 文件列表（复用 audio-record 列表逻辑：MediaStore 查询 `Download/MOV/V_*.mov`，点击播放、长按多选删除）。 `〔部分完成，保留未勾〕UI 控件齐全，但 2026-11-28 实测 refreshList() 显示「录像文件（暂无）」，MediaStore 查询返回空，见 spec §13.5.3。`
- [x] 录制中 keepScreenOn。
- [x] 启动时扫描孤儿 MOV（`moov` 未写的）：v1 先做基础修复——若文件以 mdat 结尾无 moov，尝试按已知轨参数重建 moov（复杂重建列 v2；至少保证不丢原始数据，标记 `.broken` 供用户用 ffmpeg 抢救）。

### Task 4.4: 端到端验证

- [x] 插 DJI 接收器，录 10 秒： `〔已完成，2026-11-28〕内置麦 + 外接 USB 麦两组实录；实际单次 23–31s（工具间隔拖长），外接麦 dev=2069；「10 秒」为标称，长录样本反而覆盖 M5 帧率检查。`
  ```bash
  ./gradlew assembleDebug && adb -s ... install -r ... && adb -s ... shell am start -n com.xuanyuan.xiaomi15u/.MainActivity
  # 手动点录制 10s，停止
  adb -s ... shell ls -l /sdcard/Download/MOV/
  adb -s ... pull /sdcard/Download/MOV/V_xxxx.mov /tmp/
  ffprobe -show_streams /tmp/V_xxxx.mov
  ffprobe -show_packets /tmp/V_xxxx.mov | head -40
  ```
- [ ] 预期 ffprobe：视频 hevc 1920×1080 30fps + 音频 pcm_s24be 48000/2ch；音视频都有连续 PTS；导入剪映有声有画、声画同步。 `〔ffprobe 部分已通过；剪映导入未测，保留未勾〕双轨/PTS/解码/电平均合格，见 spec §13.5.2。`
- [ ] 测热插拔：录制中拔 DJI 接收器 → 应安全收尾文件不崩溃。 `〔未测〕USB 麦热插拔 → 自动停止并保存（定案见 spec §5.3）。`
- [ ] 测后台：录制中按 Home → 应继续录制（前台服务保活）。 `〔未测〕录制中按 Home 前台服务保活。`

**Chunk 4 完成标准：** 端到端产出合格 MOV，剪映可剪，热插拔/后台不崩。

---

## Chunk 5: 稳定性验证（M5）

- [ ] 连续录制 30 分钟：检查帧率稳定、码率稳定、文件大小增长线性、无丢帧（ffprobe 帧数 = 时长×30 ±1）、内存不涨。
- [ ] 强杀进程后重启：确认孤儿文件被标记/修复，原始数据不丢。
- [ ] 多次启停（10 次）：无句柄泄漏、无 AAudio/MediaCodec 残留。
- [ ] 无 USB 麦时降级：内置麦也能用 `UNPROCESSED` 录（验证降级链），UI 角标显示「内置麦」。 `〔M4 基线已顺带验证〕内置麦 dev=23 走 UNPROCESSED 录出合格 MOV，见 spec §13.5.2；M5 完整降级链仍待跑。`
- [x] 记录所有实测数据到 spec 的「真机探测结论」附录。

---

## 风险与回退（执行中遇到则按此处理）

1. **剪映不识别 in24** → 启用兜底：录制同时另存一份 24bit WAV（复用 audio-record 落盘逻辑），或提供 ffmpeg 转封装。**先确认不是自己 muxer 写错**（用 ffmpeg 参考 MOV 比对）。
2. **MediaCodec HEVC 无硬编或参数不支持** → 回退 H.264（`video/avc`，`avc1` sample entry，`avcC` 配置），muxer 加一条 AVC 分支。
3. **HyperOS 后台冻结** → 引导电池无限制 + 前台服务（已设计）。
4. **长录音画漂移可见** → v1 接受 <10min；v2 加漂移补偿（不在本计划）。
5. **4K60/100Mbps / 锁 3A / 关厂商 AI** → 全部 v2，不在本计划。

---

## 执行顺序（必须按序）

Chunk 0 → Chunk 1 → Chunk 2（主机验证通过后）→ Chunk 3 → Chunk 4 → Chunk 5。

Chunk 2 是最高风险项，**必须在主机端用合成数据 + ffprobe + 剪映验证通过后，才接入 Android**，避免在设备上调试 muxer 浪费时间。

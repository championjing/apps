# 小米 15 Ultra 视频录制 APP · 技术设计文档（v1）

## 0. 决策摘要

- 采用**方案 2**：视频走 Camera2 + MediaCodec，音频复用已验证的 AAudio `UNPROCESSED` 通路，输出单一 **MOV 母带文件**（H.265 视频 copy + 24bit/48kHz 无损 PCM 音频）。
- **不**走 UAC2 USB 主机独占（未验证、风险高），**不**用 FFmpeg-Kit 实时双管道（重、PTS/背压坑多）。
- 第一版（v1）规格：**1920×1080 @ 30fps**，HEVC，先跑通「视频+音频+封装+同步」整条链路，画质净化与 4K60 列为 v2。
- UI 原型评审另定「**4:3 满幅直录**」为默认画幅（Open Gate，零裁切），首选输出 1600×1200 / ≈18.5 Mbps（真机探测编码器支持后确认，否则回退 1440×1080），见 §14；v1 已验证编码档仍为 1080p30。
- **编码帧恒为横向**（1600×1200 / 1920×1080），与握持方向无关；且编码帧本身即正立画面。**成片 = 编码帧原样封装，不写任何 `tkhd` 旋转矩阵**，成片比例恒为 **4:3 / 16:9**，见 §14.8。取景框比例仍随方向联动，仅作构图参考。**18:2x 用户提出新目标「竖握正立 3:4 / 横握正立 4:3、零裁切」，离线论证见 §14.9、真机证伪与定稿收敛见 §14.10：Camera HAL 拒绝竖版输出流，`tkhd` 矩阵与方向化编码帧尺寸两条路均不成立，故本条为最终定案；如需 3:4 须改 GL 中转架构（v2，待决策）。**
- 唯一目标机型：小米 15 Ultra / 澎湃 OS / Android 17（API 37）。

---

## 1. 目标与非目标

### 1.1 v1 目标
1. 后置主摄录制 1080p30 HEVC 视频。
2. 外接 USB 麦克风（如 DJI 接收器）以 **48kHz / 24bit / 立体声 PCM** 录制，**不经** AGC/降噪/系统混音。
3. 视频与音频封装进**单个 MOV 文件**：视频 `hvc1`（不二次编码）+ 音频 24bit PCM，可直接导入 PR / 达芬奇 / FCP。
4. 音画起始对齐，长录不崩、不丢帧（漂移补偿列为 v2）。
5. 全程前台服务保活，息屏/退后台不中断。

### 1.2 非目标（v2 及以后）
- 4K60 / 100Mbps（v1 先 1080p30 验证链路）。
- 相机 3A 硬锁、关闭厂商私有 AI 影像处理（v1 用自动 3A + 关闭标准 key 能关的项；厂商私有 key 待真机探测，v2）。
- HDR / P3 广色域元数据注入（v1 先 SDR）。
- 音画长期漂移补偿（v1 起始对齐，v2 加漂移监测）。
- 多机位、外接 USB 摄像头、直播推流。

---

## 2. 为什么选方案 2（关键论据）

| 维度 | 方案1：UAC2 主机独占 + FFmpeg | **方案2（选）：AAudio + 自写 MOV muxer** | 方案3：MP4(AAC) + 独立 WAV |
|---|---|---|---|
| 音频纯净度 | 理论最纯（绕过 AudioFlinger） | AAudio `UNPROCESSED` 已在**本真机**验证拿到干净 24bit/48k、零丢帧 | 同方案2 |
| 地基是否已验证 | ❌ UAC `claimInterface` 能否挤掉系统 HAL **未验证**，HyperOS 上高风险 | ✅ 已验证（`audio-record` 真机实测） | ✅ 已验证 |
| 最终交付 | 单 MOV（24bit PCM） | **单 MOV（24bit PCM）** — 目标全达成 | 两文件，后期合成 |
| 实现复杂度 | 极高（用户态 UAC 协议栈 + 实时双管道） | 中（移植 AAudio + 写 MOV muxer） | 低 |
| APK 体积 | +几十 MB（FFmpeg-Kit） | 无额外依赖 | 无额外依赖 |

> 依据：`audio-record` 真机实测 `NEGOTIATED: rate=48000 ch=2 fmt=PCM_I24_PACKED`，信号 mean -26.7dB / peak -1.5dB，字节数精确吻合零丢帧。系统对输入流不授予 EXCLUSIVE（实测降级为 SHARED），说明系统会主动管理音频独占——这正是 UAC 主机抢占风险高的旁证。

---

## 3. 整体架构

```
┌──────────────────────────────────────────────────────────────┐
│  Camera2 (cameraId=0, 1080p30, PRIVATE)                       │
│     └─ Surface ──> MediaCodec HEVC ── Annex-B H.265 NALUs ─┐  │
│                                                              │  │
│  AAudio (UNPROCESSED, 48k/24bit/stereo)                      │  │
│     └─ ring buffer ── PCM S24_LE frames ───────────────────┐ │  │
│                                                            │ │  │
│  ┌──────────────────────── 写入线程 ─────────────────────┐ │ │  │
│  │  MovMuxer (native):                                  │ │ │  │
│  │   - Annex-B → length-prefixed + 收 VPS/SPS/PPS(hvcC) │ │ │  │
│  │   - PCM S24_LE → in24 24bit 直存 (不加工不上转)        │ │ │  │
│  │   - 记录 sample table（size/offset/pts/keyframe）      │ │ │  │
│  │   - 流式写 mdat；停止时回填 moov                       │ │ │  │
│  └──────────────────────────────────────────────────────┘ │ │  │
│         │ fwrite                                            │ │  │
│         ▼                                                   │ │  │
│     MediaStore: Download/MOV/V_*.mov  ◀─────────────────────┘ │  │
└──────────────────────────────────────────────────────────────┘
```

双层解耦：视频/音频各自采集入队，单一写线程消费并封装，避免回调内做 I/O。

---

## 4. 视频层（v1：1080p30 HEVC）

### 4.1 Camera2 配置
- `cameraId = 0`（后置主摄），从 `CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP` 取 1920×1080 支持。
- 预览与编码各一个 `ImageFormat.PRIVATE` target（预览 `Surface` + 编码器 `createInputSurface()`），同属一条 Camera2 会话，零 CPU 拷贝。
- 帧率：`CONTROL_AE_TARGET_FPS_RANGE = (30, 30)`，请求 `TEMPLATE_RECORD`，锁定 30fps。
- 编码 Surface 来自 `MediaCodec.createInputSurface()`。

### 4.2 3A 与画质（v1）
- `CONTROL_MODE = AUTO`，`AF_MODE = CONTINUOUS_VIDEO`，`AE_MODE = ON`，`AWB_MODE = AUTO`（v1 不硬锁，先保稳定）。
- 关闭标准 key 能关的处理：`SCENE_MODE = OFF`、`EDGE_MODE = OFF`、`NOISE_REDUCTION_MODE = OFF`、`COLOR_CORRECTION_ABERRATION_MODE = OFF`。
- 厂商私有「AI 影像增强」等 key：v1 不碰（真机探测后 v2 再关）。
- v2 计划：AE 收敛后 `AE_LOCK`、`AWB` 固定、`COLOR_CORRECTION_MODE = TRANSFORM_MATRIX`（单位阵绕开 ISP 色彩）、`TONEMAP_MODE = CONTRAST_CURVE`（线性曲线）。

### 4.3 MediaCodec HEVC 编码参数
- MIME：`video/hevc`，分辨率 1920×1080，帧率 30，I 帧间隔 30（1s）。
- 码率：默认 20 Mbps，`BITRATE_MODE_CBR`（可在 UI 调，范围 8–40 Mbps）。
- 颜色格式：`COLOR_FormatSurface`（PRIVATE Surface 直入编码器，不回读）。
- 编码器选择：优先硬件编码器（通过 `MediaCodecList` 过滤 `isHardwareAccelerated`），避免软编。
- 从 `csd-0`(VPS) / `csd-1`(SPS) / `csd-2`(PPS) 构建 `hvcC`：需解析 SPS 取 profile/level/chroma_format_idc/bit_depth_luma/bit_depth_chroma，并设 `lengthSizeMinusOne = 3`（4 字节长度前缀）。输出帧为 Annex-B，写文件前做 Annex-B → 4 字节长度前缀转换；**剥离**参数集(VPS/SPS/PPS)、AUD、EOB、EOS，**保留** SEI 与 VCL。

### 4.4 背压与队列
- 编码输出 → muxer 的队列**小容量（深度 2–3）**；muxer 写线程实时消费，正常不堆积。
- 遵循经验：队列只削峰不缓存；写线程为唯一消费者。

---

## 5. 音频层（移植并改造自 audio-record）

### 5.1 AAudio 配置（已验证参数，不改动）
- `AAUDIO_DIRECTION_INPUT`、`setSampleRate(48000)`、`setChannelCount(2)`、`setSharingMode(EXCLUSIVE)`（实测会降级 SHARED，可接受）、`setPerformanceMode(LOW_LATENCY)`、`setInputPreset(UNPROCESSED)`。
- 格式降级链：`PCM_I24_PACKED` → `PCM_FLOAT` → `PCM_I16`（v1 目标设备命中 I24_PACKED）。
- **输出改为**：PCM 帧写入无锁环形缓冲（不再写 WAV），供 muxer 写线程拉取；同时保留电平计量（peak/RMS/clip）供 UI。

### 5.2 时间戳
- 音频无硬件 PTS：`audioPtsUs = (累计采样帧数) × 1_000_000 / 48000`。
- 起始对齐：录制开始时记录音频起始帧号与视频首帧 PTS，二者相对各自起点计算时间，保证 t=0 对齐（见 §7）。

### 5.3 热插拔与异常
- 监听 `AudioDeviceCallback`（USB 设备移除）→ **自动停止录制并收尾保存当前文件**（UI 评审定案：不弹确认、不交用户决定，见 §14.1）。
- AAudio `onError` 回调 → 自动停止录制、收尾文件、上报状态。

---

## 6. MOV Muxer（自写，native C++）

### 6.1 输出规格
- 容器：QuickTime MOV（`ftyp` brand `qt  `，兼容 `isom`/`mp42`）。
- 视频轨：`hvc1` sample entry + `hvcC`（HEVCDecoderConfigurationRecord），帧为 4 字节长度前缀 NAL。
- 音频轨：**24-bit 整数 PCM `'in24'`**（大端序，Apple QuickTime 规范），48kHz / 双声道；写入前将 AAudio 的 S24_LE 逐样本字节翻转。**不做任何上转/加工**——DJI Mic Mini 接收器的 USB 输出物理上就是 48k/24bit（UAC1，已真机验证），其 32-bit float 仅为板载内录规格，手机 USB 通路拿不到；故源是什么就存什么。目标剪辑软件为剪映（底层 ffmpeg，原生支持 in24/pcm_s24be），不针对达芬奇做格式妥协。
- `moov` 写在文件末尾（非 faststart）；v1 不做 faststart，NLE/播放器均支持。

### 6.2 写入流程
1. 打开文件 → 写 `ftyp` box。
2. 写 `mdat` 头部：size 先占位（使用 64-bit largesize 以支持 >4GB 文件），记录 `mdat` 内容起始偏移。
3. 录制中：写线程交替写入视频帧 / 音频块到 `mdat`，同时在内存记录 sample table：
   - 每轨：`stsz`（每帧大小）、`co64`（64-bit 偏移，**不用** 32-bit `stco`，配合 mdat largesize 支持 >4GB）、`stts`（PTS/dts 增量）、`ctts`（视频 composition offset，B 帧时需要；HEVC 通常无 B 帧则空）、`stss`（关键帧索引）。
   - 音频以**固定帧数**（1024 帧 ≈ 21.3ms）为一个 sample 写入，使 `stts` 可用重复计数压缩，避免条目爆炸。
4. 停止：计算并回填 `mdat` 64-bit size；在文件末尾写 `moov`（含 `mvhd` + 两条 `trak`：`tkhd`/`mdia`/`hdlr`/`minf`/`stbl`，`stbl` 由内存 sample table 生成）。
5. 崩溃保护：进程被杀时 `moov` 未写 → 启动时扫描孤儿文件，尝试根据 `mdat` 数据重建 `moov`（v1：能重建音视频时长即标记为可修复；复杂重建列为 v2，至少保留原始数据不丢）。

### 6.3 兼容性验证（必做）
生成首份输出后，用以下方式验证：
- `ffprobe -show_streams` 确认：视频 codec_name=hevc、pix_fmt=yuv420p、r_frame_rate=30；音频 codec_name=pcm_s24be（in24）、sample_rate=48000、channels=2、bits_per_sample=24。
- 用本机 ffmpeg 生成同规格参考 MOV（视频 `-c copy`，音频 `-c:a pcm_s24be`），比对 box 结构（`ffprobe -show_packets` / `mp4box -info`），修正 `hvcC` 与 `in24` sample entry 细节。
- **优先在剪映导入试播**（目标剪辑软件，底层 ffmpeg 应原生支持 in24），确认音视频都能解码、时长正确、声画同步；再顺手测 PR/FCP。
- 若剪映不识别 in24 → 回退：v1 提供「同时另存一份 24bit WAV」开关（复用 audio-record 落盘逻辑），或用 ffmpeg 后处理转封装。

---

## 7. 音画同步（v1：起始对齐）

- 公共锚点：调用「开始录制」的墙上时间 `startRealtimeNs`（`SystemClock.elapsedRealtimeNanos()`）。
- 视频：取首个 MediaCodec 输出 buffer 的 `presentationTimeUs` 作为 `videoBaseUs`，帧 PTS = `presentationTimeUs - videoBaseUs`。
- 音频：开始读 AAudio 时记录 `audioStartFrames`，帧 PTS = `(frames - audioStartFrames) * 1_000_000 / 48000`。
- 两条轨道各自从 0 开始，封装进同一 MOV 的同一 time scale（视频 90000、音频 48000，各自轨内换算），播放器按轨内 PTS 渲染即同步。
- **已知限制**：相机时钟与 USB 音频晶振独立，典型相对漂移 10–30ppm → 10 分钟约 6–18ms、30 分钟约 18–54ms（>20 分钟口型差开始可见）。v1 接受 10 分钟内偏移；**v2 必须加漂移监测与补偿**（周期性比对音频已写帧数与墙上时长，做重采样或补/丢帧），否则长录不可用。
- 启动偏移：音频先启动、视频后启动（或反之）导致的 <50ms 起始差，v1 接受；可通过「先起音频、收到首帧视频时记录音频帧号作为对齐」消除。

---

## 8. 落盘、权限与组件

### 8.1 落盘
- 复用 `audio-record` 验证过的 MediaStore 模式（无需存储权限）：`MediaStore.Downloads`，`RELATIVE_PATH = Download/MOV/`，MIME `video/quicktime`，文件名 `V_YYYYMMDD_HHmmss.mov`。
- 通过 `contentResolver.openFileDescriptor(uri, "rw")` 拿 fd → 传给 native 层（`fdopen`）。

### 8.2 权限
```xml
<uses-permission android:name="android.permission.CAMERA" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```
- 运行时申请 `CAMERA` + `RECORD_AUDIO` + `POST_NOTIFICATIONS`。
- USB 麦克风走系统音频 HAL，**不需要** USB Host 权限（与 audio-record 一致）。
- 前台服务类型：`camera|microphone`（API 34+ 要求 manifest **显式**声明对应类型），service 必须写：
```xml
<service android:name=".RecordingService"
    android:exported="false"
    android:foregroundServiceType="camera|microphone" />
```
- 启动 camera 类型前台服务须在 Activity 可见时发起，spec 流程满足。
- `targetSdk = 37` / `minSdk = 36`（Android 17 为 API 37；min 36 限制在 Android 16+，仅作兜底，目标机必为 37）。

### 8.3 核心组件
| 组件 | 语言 | 职责 |
|---|---|---|
| `MainActivity` | Kotlin | Camera2 预览、UI、录制控制、文件列表 |
| `RecordingService` | Kotlin | 前台服务保活（camera+microphone），生命周期 |
| `CameraRecorder` | Kotlin | Camera2 会话 + MediaCodec HEVC，输出帧入队 |
| `AudioCapture` | Kotlin | 封装 native AAudio，拉帧入队、取电平 |
| `MovWriter` | Kotlin | 封装 native muxer，写线程驱动 |
| `NativeBridge` | Kotlin | JNI 入口 |
| `aaudio_capture.cpp` | C++ | AAudio 采集 + 环形缓冲 + 电平（移植自 audio-record） |
| `mov_muxer.cpp` | C++ | MOV 封装（ftyp/moov/mdat、hvc1、in24） |
| `nal_parse.cpp` | C++ | Annex-B H.265 解析 → 长度前缀 + hvcc |

---

## 9. UI（v1 极简）
- 全屏 Camera2 预览。
- 录制大按钮（开始/停止）+ 录制时长显示。
- 立体声电平表（L/R，RMS + 峰值保持 + clip 红灯）—— 复用 audio-record 的电平逻辑。
- 格式角标：视频 `1080p30 · HEVC · 20M`，音频 `48k/24bit · USB麦`（或「内置麦」降级提示）。
- 文件列表（名称、时长、大小，点击播放，长按多选删除）。
- 注：UI 原型评审已定「4:3 满幅直录」为默认画幅（1600×1200），画幅走顶部图标 + 格式角标、**不设二级设置页**，USB 麦拔出自动停止并保存；**取景框比例随方向：竖屏 3:4 / 横屏 4:3**，成片比例由 `tkhd` 旋转矩阵决定（§14.5）；详见 §14。本节的 1080p30 仍是 v1 已验证编码档。
- v2：分辨率/码率/码率模式切换、3A 锁定开关、HDR 开关。

---

## 10. 风险与对策

| 风险 | 影响 | 对策 | 状态 |
|---|---|---|---|
| `in24` 24bit PCM 在剪映不识别 | 导入失败 | §6.3 优先测剪映；兜底「另存 24bit WAV」（剪映对 WAV 支持极佳） | ✅ 已验证（合成 MOV 剪映导入有声有画） |
| MediaCodec H.265 输出 NAL 格式/ csd 解析与预期不符 | 视频轨损坏 | 用 ffprobe 校验首帧；必要时切 H.264（avc1）作回退 | ✅ 已验证（见 §13） |
| HyperOS 后台冻结中断录制 | 录制中断 | 前台服务常驻保活；v1 **不做**电池策略设置引导（UI 评审定案：App 常驻前台服务）。若 M5 长录实测出现冻结，再评估白名单引导 | 已知 |
| 长录音画漂移 | 后期口型不同步 | v1 接受 <10min；v2 加漂移补偿 | 已知限制 |
| 1080p30 下编码器/写入跟不上导致丢帧 | 画面卡顿 | 小队列 + 写线程独立；真机测连续 30min 帧率 | 待验证 |
| 进程被杀导致 moov 未写 | 文件损坏 | 启动时孤儿文件修复（v1 基础重建） | 设计覆盖 |

---

## 11. 里程碑与验证

| 里程碑 | 内容 | 验收 |
|---|---|---|
| **M0 工程搭建** | Gradle + NDK 工程，能编译安装，显示预览 | 真机可启动、预览 1080p30 |
| **M1 视频闭环** | Camera2→MediaCodec HEVC→写文件（先 .h265 裸流或临时 MP4 验证编码） | ffprobe 确认 1080p30 HEVC，无掉帧 |
| **M2 音频闭环** | AAudio 24bit PCM 入队 + 电平表 | 电平表随声音动，数据为 24bit |
| **M3 muxer** | 自写 MOV 封装：视频+音频单文件 | ffprobe 结构正确；NLE 可导入 |
| **M4 集成 + 同步** | 音画对齐、前台服务、UI、落盘、异常恢复 | 录制→文件→播放，音画同步 |
| **M5 稳定性** | 连续 30min 录制、热插拔、强杀恢复 | 无崩、无丢帧、孤儿可修复 |

> M1/M2 可独立先验证，降低集成风险。M3 完成后立即执行 §6.3 兼容性验证。

---

## 12. 构建环境
- 沿用 `audio-record` 的构建配置：`com.android.application`、`compileSdk=37`、`minSdk=36`、`targetSdk=37`、Kotlin、NDK（CMake 3.31+）、`arm64-v8a`、Java 17。
- 无第三方依赖（不引入 FFmpeg-Kit / CameraX），纯原生 Camera2 + MediaCodec + AAudio + 自写 muxer。

---

## 13. 真机探测结论（小米 15 Ultra / HyperOS 4 / API 37）

**设备：** 小米 15 Ultra（model `25019PNF3C` / device `xuanyuan`），Android 17 / API 37，SoC `SM8750`（`ro.board.platform=sun`，骁龙 8 Elite），网络 ADB `192.168.31.217:44719`（无线调试端口每次开启会变，2026-11-28 10:37 会话为 **44719**；早前记录的 34855 已失效）。
后置主摄 = Camera ID 0，`android.sensor.orientation = 90`，`activeArraySize = [0,0,4096,3072]`（原生 4:3），`pixelArraySize = 4096×3072`，`lens.facing = BACK`。

### 13.1 M3 — 自写 MOV muxer（合成数据，主机端 + 剪映）
- 自写 `mov_muxer`（`ftyp` + 64-bit `mdat` 流式 + 末尾 `moov`，`hvc1` 视频 + `in24` 24bit 音频）产出的文件：
  - `hvcC` 与 ffmpeg 参考**逐字节一致**（yuv420p 源下 0 差异）。
  - ffprobe 解析正确：`hevc/hvc1` + `pcm_s24be/in24`，48k/2ch/24bit。
  - ffmpeg 双轨解码无错误；PTS 单调；音画时长对齐。
- **剪映导入验证通过**：合成 2s 测试文件（移动画面 + 440/880Hz 立体声）能导入、有画面、有声音、时长正确。→ 容器格式（`hvc1`+`in24`）剪映认可。

### 13.2 M1 — Camera2 → MediaCodec HEVC（真机 5s 编码）
- 编码器：**`c2.qti.hevc.encoder`**（高通硬件 HEVC 编码器）。`MediaCodecList` 过滤 `isHardwareAccelerated` 命中，无需回退软编。
- 实测输出：**1920×1080，Main profile，Level 4.0，`pix_fmt=yuv420p`** → **8-bit 4:2:0**。
  - → `mov_muxer` 里硬编码的 `chroma_format_idc=1` / `bit_depth_luma=chroma=8` **正确**，M5 位深疑虑提前消除。
- 码率 **20Mbps `BITRATE_MODE_CBR` 被接受**，无需回退 15Mbps。I 帧间隔 1s（实测 5s 出 5 个关键帧，首帧 IDR）。
- csd：`csd-0`(VPS,23B) / `csd-1`(SPS,39B) / `csd-2`(PPS,10B) 齐全，首帧一次性到达。
- 输出 NAL 流：VPS→SPS→PPS→IDR→P…，**无 AUD、无 SEI**（编码器不发），`nal_parse` 的过滤逻辑（保留 VCL 0–31 + SEI 39，丢弃参数集/AUD/EOS/EOB）与之一致。
- 5s 录制解码得 138 帧，ffmpeg 全解码零错误。含约 0.4s 相机启动爬坡，实际编码段 ≈29.5fps；M5 将做 30min 精确帧率/码率测量。

### 13.3 M2 — AAudio 48k/24bit 采集（真机 5s 录音）
- 协商结果：`OK 48000Hz 2ch PCM_I24_PACKED SHARED dev=23`。**直接拿到 24-bit packed PCM**，未被系统上转 float——符合「不要强行加工」的要求。
- 采集精度：4.95s 采 237600 帧 = **48000.0 Hz 精确**，零丢帧（与 audio-record 在同设备验证一致）。
- 模式：`sharing=SHARED`（非 EXCLUSIVE），`perf=LL`（Low Latency），`burst=96`，`InputPreset=UNPROCESSED`。SHARED 模式下仍拿到原始 24bit，未触发重采样。
- 环形缓冲：生产者（AAudio 读线程）持续写入 24bit packed LE 立体声；`readAudioPcm` 消费者接口在停止后成功拉到 6144 字节。
- ⚠️ **M2 测试现象（非 bug）**：无消费者时 512KB 缓冲约 1.8s 填满后满溢 313 次（`writer stalled`）。M4 接 MovWriter 写线程持续消费后即消除；同时会加大缓冲容量以防写盘瞬时卡顿丢音频。
- 设备：dev=23，接入 USB 麦时应为 USB 设备（`currentMicName()` 通过 `AudioDeviceInfo.TYPE_USB_DEVICE` 判定，角标显示「USB麦」）；未接则内置麦走同一 UNPROCESSED 链路。
- **2026-11-28 M4 实测补充**：接入 `USB-Audio - Wireless Mic Rx`（`usb_device`, `card=1;device=0`）后，AAudio 协商变为 `OK 48000Hz 2ch PCM_I24_PACKED SHARED dev=2069`——**仍是 24bit packed，设备号 23→2069**，未触发重采样或格式降级；`send_sound_recorder_data_to_xlog ... input device type is NULL` 只是厂商 xlog 取不到类型名，不影响采集。

### 13.4 API 37 编译期发现（重要，影响 Camera2 key 名）
- `compileSdk=37` 的 `android.jar` 是**精简 stub**：`CaptureRequest` 只声明 `Key` 字段，**值常量（`*_OFF` 等）在父类 `CameraMetadata`** 里，靠继承访问。
- **没有 `CaptureRequest.SCENE_MODE` 这个 key**（旧文档/常见示例里的名字）。正确写法是：
  - key：`CaptureRequest.CONTROL_SCENE_MODE`
  - 关闭值：`CaptureRequest.CONTROL_SCENE_MODE_DISABLED`（**不是 `SCENE_MODE_OFF`**）
- 其余 key 在 API 37 仍存在：`EDGE_MODE`/`EDGE_MODE_OFF`、`NOISE_REDUCTION_MODE`/`NOISE_REDUCTION_MODE_OFF`、`COLOR_CORRECTION_ABERRATION_MODE`/`COLOR_CORRECTION_ABERRATION_MODE_OFF`、`CONTROL_AF_MODE`/`CONTROL_AF_MODE_CONTINUOUS_VIDEO`、`CONTROL_AE_TARGET_FPS_RANGE`。

### 13.5 M4 — HEVC 4:3 尺寸探测 + 端到端实录（2026-11-28 10:37–10:50，A 方案基线）

**结论：编码器探测全部通过，`1600×1200` 无需回退；端到端产出合格 MOV，双轨 ffprobe 校验通过。**

#### 13.5.1 编码器 / Camera2 尺寸探测（三来源交叉验证）

| 来源 | 关键数据 | 结论 |
|---|---|---|
| `/vendor/etc/media_codecs.xml`（sun/SM8750 主配置） | `c2.qti.hevc.encoder`：`size min 96x96 / max 4096x2176`、`alignment 2x2`、`block-size 16x16`、`block-count 36–34816`、`blocks-per-second 64–3,916,800`、`frame-rate 1–480`、`bitrate 1–100 Mbps`、`bitrate-modes VBR,CBR`、`can-swap-width-height=true` | 1600×1200 落在能力域内 |
| 静态计算 | 1600×1200@30 = `block 100×75 = 7500`、`blocks/s = 225,000`、`luma = 1,920,000 < MaxLumaPs 2,228,224`（L4.0）、18.5 Mbps < 100 Mbps | **全部 OK**；1440×1080（1,555,200）同样 OK |
| `dumpsys media.camera` → `android.scaler.availableStreamConfigurations` | `1600x1200` 与 `1440x1080` 均有 `OUTPUT` 项，格式含 **`IMPLEMENTATION_DEFINED (0x22)`**（MediaCodec 输入 Surface 用）与 `YUV_420_888 (0x23)`；`video-size-values` / `preview-size-values` 也明确列出两者 | **HAL 原生支持，无需自己算 crop** |

→ **§14.3 的「必须真机探测」已闭合：v1 首选 `1600×1200 / ≈18.5 Mbps` 成立，回退档 1440×1080 亦可用。** 1920×1440 虽在编码器 size 上限内，但 luma 2,764,800 超 L4.0，仍按定案不用。

#### 13.5.2 端到端实录（Task 4.4 基线，1080p30 已验证档）

装 `app-debug.apk`（v0.1.0 / targetSdk 37）→ 预授权 CAMERA/RECORD_AUDIO/POST_NOTIFICATIONS → 启动 Activity → 点「● 录制」。日志链路完整：`recording started` → `capture session configured, repeating` → `output format changed: video/hevc 1920x1080 30fps 20Mbps profile=1 level=2048` → `got csd: vps=23 sps=39 pps=10` → `mov start ok=true` → `anchor audio` → 停止时 `STOPPED ...` + `writer loop exit, movClose=true`。

两次样本（均 pull 到本地 ffprobe）：

| | 内置麦 `V_20261128_104308.mov` | 外接麦 `V_20261128_104540.mov` |
|---|---|---|
| 音频设备 | dev=23（mobile mic） | **dev=2069（USB-Audio - Wireless Mic Rx）** |
| 视频 | `hevc` Main **L4.0** / 1920×1080 / yuv420p / `hvc1` | 同左 |
| 视频时长 / 帧数 | 30.255s / **907 帧**（≈29.98fps） | 23.258s / **699 帧**（≈30.05fps） |
| 音频 | `pcm_s24be` / `in24` / 48000Hz / 2ch / 24bit | 同左 |
| 音频时长 | 30.330s | 23.370s |
| 容器 | `mov` / 20.14 Mbps / 73 MB | `mov` / 20.24 Mbps / 56 MB |
| 电平（volumedetect） | mean **-40.1 dB** / max -2.0 dB | mean **-18.4 dB** / max -1.5 dB |

- **PTS 连续**：视频帧 PTS 单调递增、逆序/重复 0，dPTS 落在 0.010–0.076s（内置）/ 0.027–0.040s（外接）；packet 级 dts 重复/逆序 0，PTS 全唯一；音频包首 0.000000 / 末 30.314667s（内置）、23.360000s（外接）。
- **解码**：`ffmpeg -i -f null -` 仅出现 `Application provided invalid, non monotonically increasing dts to muxer` —— 这是 null muxer 重封装 B 帧重排的告警，**源文件 packet dts 实测无重复**，非文件缺陷。
- **外接麦确认录进去了**：mean 电平比内置麦高约 **22 dB** 且 histogram 持续有分布，排除静音 / 空轨。
- **无 `_broken` 孤儿文件**，`IS_PENDING` 全部回落 0，MediaStore 4 个 `V_*.mov` 均可见（`owner_package_name=com.xuanyuan.xiaomi15u`）。

#### 13.5.3 本轮实测暴露的问题（进入 Kotlin 改造前必须处理）

1. **`tkhd` 仍是单位矩阵**：按规范 box 结构解析（v1，matrix 在 box 起点 +60）确认视频轨为 `[65536,0,0, 0,65536,0, 0,0,1073741824]`、`width/height=1920×1080`，`ffprobe stream_side_data_list` 为空。→ **§14.5 从「待办」升级为「已实证的必做项」**：当前竖握录制成片是躺倒的横向 1080p，且比例不会变成 3:4。
2. **文件列表 UI 查不到文件**：`MainActivity.refreshList()` 显示「录像文件（暂无）」，但 `content query --uri content://media/external/downloads` 能列出全部 4 个 MOV（`is_pending=0`、owner 正确）。属 app 侧 MediaStore 查询/时机问题，Task 4.3 未真正完成。
3. **UI 状态机不同步**：录制中 UI 仍显示「● 录制」，点击会出现「停止当前 + 立刻开启下一段」的错觉，导致一次会话意外产出 4 个文件、最长 86.93s（应为 10s）。改造 UI 时须以 `RecordingService.recording` / 服务回调为唯一状态源。
4. **`exported=false` 使 shell 无法直发 `ACTION_STOP`**（`Requires permission not exported`），adb 驱动录制只能走 UI 点击；建议改造时提供可测试的显式入口。
5. **剪映导入、热插拔、后台保活本轮未测**（M4 完成标准的剩余项），见 §14.4。

---

## 14. UI 交互定案（HTML 原型评审，2026-11-28）

> ⚠️ **2026-11-28 17:5x 修订**：§14.1–§14.7 中所有关于「成片靠 `tkhd` 旋转矩阵随方向变 3:4 / 9:16」的定案**已废弃**。真机实测编码帧本身已正立，再写矩阵只会让手机播放器把成片转歪（用户手动实测为倒立 180°）。**现行定案见 §14.8**，以下章节保留作历史证据链。

原型：`prototype/camera-ui.html`（单文件、零外部依赖，不改 Android 代码）。

### 14.1 已定案

| 项 | 结论 |
|---|---|
| 默认方向 | 竖屏，之后跟随系统方向自动旋转；**成片比例随方向变**（§14.5） |
| 方向方案 | **A**：`configChanges` 不重建 Activity + 录制中锁定方向、停止后恢复跟随 |
| 默认画幅 | **4:3 满幅直录**（Open Gate，零裁切）；输出 **1600×1200 / ≈18.5 Mbps**；16:9 可切（1080p30 / 20 Mbps），仅待机切。**编码帧恒为横向，不另编竖版尺寸** |
| 电池策略 | **不做**引导弹层。App 以 camera + microphone 前台服务常驻，不再要求用户设「无限制」 |
| 实拍按钮 | **移除**（原型演示用，非产品功能） |
| 顶部文件按钮 | **移除**；文件入口下沉到格式角标行，竖横屏统一 |
| 顶部图标 | 仅保留「网格」与画幅切换；按钮文字显示**当前成片比例**（3:4 / 4:3 / 9:16 / 16:9），随方向与档位联动 |
| 成片比例 | 满幅档 **竖握 3:4 / 横握 4:3**；裁切档 **竖握 9:16 / 横握 16:9**。编码帧恒定，靠 `tkhd` 旋转显示（§14.5） |
| USB 麦拔出 | **自动停止并保存**当前文件，不弹确认、不交用户决定 |
| 设置入口 | **不设二级设置页**；画幅走顶部图标 + 格式角标，文件走角标行「文件（N）」 |

### 14.2 方向方案 A 的实现要点

- manifest：`android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize"`，旋转走 `onConfigurationChanged()`，Activity 与预览 Surface 不销毁。
- 相机会话由前台服务持有，UI 只重排控件；**取景框按方向设比例：竖屏 (3,4)、横屏 (4,3)**，底层 buffer 仍是横向 4:3，预览靠 `TextureView.setTransform()` **等比缩放**填满取景框（**不旋转**，见 §14.7 真机校准）。
- 录制中锁定方向：忽略系统旋转；停止录制后恢复跟随，并按当时系统方向重排。
- **待补（M4 端到端验证前）**：按设备方向把旋转角度写进 MOV 视频轨 `tkhd` display matrix（竖握 90° / 横握 0°）。自写 muxer 没有 `MediaMuxer.setOrientationHint()`；不写则竖握成片是躺倒的横向 4:3，且**成片比例会错成 4:3 而非 3:4**。角度由 `SENSOR_ORIENTATION` + 设备当前方向推算，整段录像锁定单一角度（与方向锁定策略一致）。详见 §14.5。

### 14.3 4:3 满幅直录（Open Gate）可行性与待验证项

- **可行**：LYT-900 原生 4:3（8192×6144）。`SCALER_STREAM_CONFIGURATION_MAP.getOutputSizes()` 原生列出多个 4:3 尺寸（同类机型含 4000×3000、2048×1536、1600×1200、1440×1080 等），HAL 只做等比缩放、不做裁切，水平与垂直视角都用满。16:9 才由 HAL 垂直居中裁掉 25%（上下各 12.5%）。编码帧始终为横向（宽 > 高），与握持方向无关；详见 §14.5。
- **H.265 Level 约束与尺寸定案**：Level 4 / 4.1 的 `MaxLumaPs = 2,228,224`。**v1 首选 1600×1200 / ≈18.5 Mbps**；若真机探测该尺寸不在编码器支持列表，回退 1440×1080 / ≈15 Mbps。1920×1440 超标需 Level 5，v1 不用。

  | 候选尺寸 | 亮度采样/帧 | Level | 等效码率（对齐 1080p30 的 20Mbps） |
  |---|---|---|---|
  | 1440×1080（回退档） | 1,555,200 | 4.0（M1 已验证档） | ≈15 Mbps |
  | **1600×1200（已定案）** | 1,920,000 | 4.0 | ≈18.5 Mbps |
  | 1920×1440（v1 不用） | 2,764,800 | **5.0** | ≈26.7 Mbps |

- **硬编尺寸上限（✅ 已真机探测闭合，见 §13.5.1）**：本机 `c2.qti.hevc.encoder` 的 `size max = 4096x2176`、`alignment 2x2`；`1600x1200` / `1440x1080` 均在 `availableStreamConfigurations` 里带 `IMPLEMENTATION_DEFINED` 输出，且满足 block-count / blocks-per-second / L4.0 约束。**首选 1600×1200 成立，不需要回退**。（同类 Pixel 10 Pro XL 的 3840×2176 上限是通识参考，本机实测更高。）
- **预览**：`AutoFitTextureView` 按方向设 **竖 (3,4) / 横 (4,3)**；底层 buffer 仍是横向 4:3，`setTransform` 只做等比缩放、**不做旋转**（Camera2 送进预览 SurfaceTexture 的画面本身已正立，详见 §14.7）；旋转手机只重排 UI、不改编码尺寸。
- **后期代价**：4:3 母带导入剪映 16:9 / 9:16 时间线会有黑边或需手动重构图；收益是一次拍摄、后期可任意重构图为 16:9 / 1:1 / 9:16。
- **切换画幅需重建会话**：尺寸变化要求重建 `CameraCaptureSession` + `MediaCodec`，故 v1 只允许在待机态切换，录制中锁定画幅。

### 14.4 真机探测与 M4 收尾状态（2026-11-28 11:58 代码改造后更新）

- ✅ **已完成**：编码器/Camera2 尺寸探测，`1600×1200` 确认支持、无需回退（§13.5.1）。
- ✅ **已完成**：Chunk 4 Task 4.4 的装包 → 录制 → `pull` → `ffprobe` 双轨校验 → PTS/解码/电平验证（内置麦 + 外接麦两组，§13.5.2）。
- ✅ **已完成（本地闭环，见 §14.6）**：`tkhd` display matrix 旋转矩阵已在 `mov_muxer.cpp` 实现并**用 ffmpeg 标准竖拍标记校准**——传 90 生成的矩阵与 `ffmpeg -display_rotation 90` 逐值一致，`ffprobe rotation=90`；0/90/180/270 四档 + 双轨解码全部本地验证通过。
- ✅ **已完成（代码，待真机复核）**：修复 `refreshList()`（改为 `DISPLAY_NAME LIKE + IS_PENDING=0`，且 onCreate/onResume/停止后都刷新）、录制状态机（`RecordingService.onStateChanged` 回调为唯一状态源）、USB 麦拔出自动停止保存（`AudioDeviceCallback`）。
- ⬜ **待真机验证**：改造版 APK 装包后录 10s → `ffprobe stream_side_data=rotation`（竖握应报 90）→ 剪映导入确认正立 3:4 → 1600×1200 编码档实际出流 → 热插拔自动停止 → 按 Home 后台保活。
- ℹ️ 无线调试端口每次重开都会变；本轮收尾时 `192.168.31.217:44719` 已失效，设备离线，**真机验收待重新连接**。

### 14.6 代码改造落地（2026-11-28 11:58）

对应「开始代码改造」这一轮，**Android / Kotlin / native 代码已正式改动并编译通过**（`gradle assembleDebug` BUILD SUCCESSFUL，仅 3 个 deprecated 警告）。

| 文件 | 改动 |
|---|---|
| `CaptureProfile.kt`（新增） | 档位枚举 `FULL(1600×1200/18.5M)` / `CROP(1920×1080/20M)`、成片比例与取景比例联动、`rotationHint(sensor, display)` |
| `AndroidManifest.xml` | `screenOrientation="portrait"` → `fullUser`；新增 `configChanges="orientation\|screenSize\|screenLayout\|keyboardHidden\|smallestScreenSize"` |
| `mov_muxer.h/.cpp` | `HvcCConfig.rotationDeg`、视频轨 `tkhd` 写 display matrix、音频轨保持单位矩阵；`makeRotationMatrix()` 按 ffprobe 逆时针为正生成 0/90/180/270 |
| `jni_bridge.cpp` | `movOpen` 新增 `rotationDeg` 参数透传 |
| `NativeBridge.kt` / `MovWriter.kt` | `movOpen` / `start` 新增 width/height/rotationDeg |
| `hosttest/muxer_host.cpp` | 新增可选 `rotation_deg` 命令行参数，供本地验证 |
| `CameraRecorder.kt` | `open()` 参数化 width/height/bitrate（不再写死 1080p） |
| `RecordingService.kt` | 锁定档位/角度/成片比例；通知文案随之变化；`AudioDeviceCallback` 实现 USB 麦拔出自动停止保存；`onStateChanged` 状态回调；`EXTRA_ROTATION` |
| `MainActivity.kt` | 按原型 v0.4 重写：圆形快门、顶部网格/画幅按钮、可折叠文件列表 + 文件弹层、三分网格与 16:9 裁切遮罩、对焦框；删电池策略引导；`onConfigurationChanged` 方向 A；录制中锁方向/画幅；状态机以服务回调为准；350ms 快门防抖；`refreshList()` 修复 |

**矩阵符号校准（重要）**：§14.5 原先给的 90° 参考值 `[0,65536,0, -65536,0,0, ...]` 在 ffprobe 里会报 `rotation=-90`。本轮用 `ffmpeg -display_rotation 90` 生成标准竖拍 MOV 做基准，确认标准竖拍矩阵应为 `{0,-65536,0, 65536,0,0, 0,0,1073741824}`（`a=0,b=-1,c=1,d=0`），ffprobe 报 `rotation=90`。现实现按此对齐，Kotlin `rotationHint` 竖握返回 90 → 标准竖拍标记，避免剪映里画面朝反方向躺倒。

**编译环境备注**：`./gradlew` 因 wrapper 下载 `gradle-9.9.2-bin.zip` 超时失败，改用系统已装的 `/opt/homebrew/bin/gradle`（同为 9.9.2）编译成功。后续无网环境直接用 `gradle assembleDebug`。

### 14.5 成片比例随方向：编码帧恒定 + `tkhd` 旋转矩阵 【已废弃，见 §14.8】

> ⚠️ **本节方案已于 2026-11-28 废弃**，保留供追溯。废弃原因、实测证据与现行实现见 §14.8。

**用户定案（2026-11-28）**：竖屏录制时成片比例是 **3:4**，横屏是 **4:3**。

这不是两套编码参数，而是同一份横向编码母带的两种显示方向：

- **编码帧（像素）恒定**：MediaCodec 始终输出横向帧（满幅 `1600×1200`、裁切 `1920×1080`），与手机握持方向无关。硬编不会去编 `1200×1600` 的竖帧；竖握时传感器仍按物理安装方向横向输出，只是画面内容相对屏幕是「躺倒」的。
- **方向只由容器元数据表达**：MP4/MOV 在视频轨 `tkhd` 里存 3×3 display matrix。竖握写 90°（或 270°），播放器把横向帧转正后显示 `1200×1600` = **3:4**；横握写 0°，显示 `1600×1200` = **4:3**。像素数据完全相同，仅矩阵不同。`MediaMuxer.setOrientationHint()` 干的就是这件事，自写 muxer 必须自己写。
- **裁切方向随旋转翻转**：16:9 档在母带里是垂直居中裁掉 25%（上下各 12.5%）；竖握成片已旋转 90°，这一步在最终画面里表现为**左右各裁 12.5%**，横握仍是上下各裁 12.5%。原型遮罩方向随方向联动。

| 档位 / 方向 | 竖握（tkhd 90°） | 横握（tkhd 0°） |
|---|---|---|
| 满幅 Open Gate | **3:4** · 1200×1600 | **4:3** · 1600×1200 |
| 16:9 裁切 | **9:16** · 1080×1920 | **16:9** · 1920×1080 |

实现与验收要点：

1. 角度 = `SENSOR_ORIENTATION` 与设备当前 `Surface.ROTATION_*` 的组合；录制开始时就固定，**整段录像只写一个角度**（与 A 方案「录制中锁定方向」一致，避免中途旋转导致画面与矩阵错配）。
2. `AutoFitTextureView` 按方向设 (3,4)/(4,3)，预览靠 `setTransform` **等比缩放、不旋转**（§14.7）；切换**档位**才需要重建 `CameraCaptureSession` + `MediaCodec`，切换**方向**不需要。成片方向只由 `tkhd` 表达，与预览 transform 是两条独立通路，互不影响。
3. **剪辑兼容性风险**：部分播放器 / NLE 不读 display matrix，竖握成片会横躺且被当成 4:3。M4 端到端必须 `ffprobe -show_entries stream_side_data=rotation` + 剪映导入双重验证；必要时提供「烘焙旋转」的导出副本（重编码，v2 再评估）。
4. 90° 矩阵在 16.16 定点下的写法（**已按 ffmpeg 标准竖拍标记校准，见 §14.6**）：单位矩阵 `[a,b,u, c,d,v, x,y,w]` = `[65536,0,0, 0,65536,0, 0,0,1073741824]`；**标准竖拍 90°** = `[0,-65536,0, 65536,0,0, 0,0,1073741824]`（ffprobe 报 `rotation=90`）。早前记的 `[0,65536,0, -65536,...]` 会得到 `rotation=-90`，方向相反，已弃用。

### 14.7 预览角度真机校准（2026-11-28 13:2x，用户反馈后修订）

**问题**：真机竖屏预览画面横躺，且被压成取景框中间一条横带，上下黑边。用户提出两种直觉：改成逆时针 90°，或取消原来的旋转。

**诊断方法**：在 `MainActivity.configureViewfinderTransform()` 临时加 `am start -e vfrot <mode>` 诊断开关，同一版 APK 切换 8 种变换并逐张 `screencap` 对比（诊断代码已在定稿时移除）：

| 模式 | 变换 | 真机结果 |
|---|---|---|
| `off` | 恒等，完全不旋转 | ✅ 正立、填满 |
| `scale` | 按 (bufferH, bufferW) 等比缩放，不旋转 | ✅ **正立、填满、无拉伸**（定稿） |
| `scale_land` | 按 (bufferW, bufferH) 等比缩放，不旋转 | ✅ 正立，但取景范围偏大 |
| `cw90` | 等比缩放 + `postRotate(90f)`（**旧实现**） | ❌ 横躺 + 中间横带 |
| `ccw90` | 等比缩放 + `postRotate(-90f)` | ❌ 往另一侧横躺 |
| `rot180` | 等比缩放 + 180° | ❌ 倒立 |
| `fill_ccw90` / `fill_cw90` | 缩放补偿后再旋转 | ❌ 横躺 |

同时打印 `SurfaceTexture.getTransformMatrix()` 前两列为 `[1.0, 0.0, 0.0, 1.0]`（**单位阵**），确认 HAL 未给预览 stream 附加旋转；Camera2 送进预览 `SurfaceTexture` 的画面本身已正立，App 不需要、也不应该再旋转。

**根因**：旧实现在竖屏先 `setRectToRect(FILL)` 把内容缩放成竖向比例，再绕 view 中心 `postRotate(90f)` —— 这一转会把整个竖框内容转成横向，于是画面既横躺又只占中间一条横带。用户提的「逆时针 90」与「取消旋转」实际等价：现状是 `+90`，去掉它画面相对现状就是逆时针扳回 90°；而单独改成 `-90` 会往另一边躺，仍不对。

**定稿改动（只动预览，成片链路零改动）**：`configureViewfinderTransform()` 竖屏只做 `setRectToRect(viewRect, bufferRect, FILL)` 等比缩放、`textureView.setTransform(m)`，**删除 `postRotate(90f, cx, cy)`**；横屏分支维持恒等变换。诊断开关 `vfMode` / VFDIAG 日志 / 8 分支 when 全部移除。`CaptureProfile` / `tkhd` / `MovWriter` / `RecordingService` / `CameraRecorder` 均未改动。

**真机复核**（定稿 APK，`gradle assembleDebug` BUILD SUCCESSFUL）：
- 竖屏 3:4：画面里显示器上的中文标题与列表文字水平正立可读，取景框填满、无横带黑边。
- 横屏 4:3（`user_rotation=1`）：显示器文字同样水平正立，取景框填满。
- 系统 `accelerometer_rotation` / `user_rotation` 测试后已恢复为 `1` / `0`。

**与成片方向的关系（§14.8 修订）**：预览 `SurfaceTexture` 与 `MediaCodec` input Surface 是**同一个 `CameraCaptureSession` 的两个 target**（`CameraRecorder.kt` 的 `createCaptureSession(listOf(previewSurface, encodeSurface), ...)`），拿到的是**同一份 buffer**。既然取消 `postRotate` 后预览正立，就说明这份 buffer 本身已正立 —— 当时据此本应立即推出「成片也不该写旋转矩阵」，但本轮按用户要求「先不考虑成片 9:16 / 16:9」未动成片链路，随后用户手动实测发现成片倒立 180°。根因与修复见 §14.8。

---

---

### 14.8 成片旋转矩阵废弃（2026-11-28 17:5x，用户手动实测后修订）

**触发**：用户手动实测反馈 —— 「录完视频之后视频文件打开的画面是旋转了 180 度的，在录的过程中，预览框的画面是正常的」。用户明确要求不再做真机验证，直接修复。**本轮未安装 APK、未重录**，结论来自离线实证 + 编译。

#### 根因

1. **编码帧本身已正立**：`CameraRecorder.kt` 用
   `camera.createCaptureSession(listOf(previewSurface, encodeSurface), ...)`
   把同一路 Camera2 输出同时送给预览与编码，两者拿到**同一份 buffer**。§14.7 已实测 HAL `SurfaceTexture` transform 是单位阵、取消 `postRotate(90f)` 后预览正立，因此编码帧同样是正立的。
2. **成片却仍按 §14.5 旧定案写 `tkhd` 旋转矩阵**：`rotationHint()` 竖握返回 90、`ROTATION_270` 返回 **180**、`ROTATION_180` 返回 270。播放器把这个矩阵应用到已经正立的像素上，写多少度就倒多少度 —— 用户看到的 180° 倒立即由此而来。
3. ~~**叠加一个规范不一致**：`buildTkhd()` 写 `width/height = 1600×1200`（编码帧尺寸），但 QuickTime 规范要求带 90°/270° 矩阵时写**应用矩阵后的显示尺寸**（1200×1600）。矩阵说「转了」而宽高说「没转」，部分播放器会再补一次旋转，放大转向错误。~~
   > ⚠️ **本条已于 §14.9 证伪并撤回**：ffmpeg `-display_rotation 90` 生成的标准竖拍文件 `tkhd` 宽高写的就是**编码尺寸**（320×240），未交换。我们的写法合规，不是缺陷。

#### 离线实证（不依赖真机）

| 证据 | 结果 |
|---|---|
| 4 段成片抽帧：`raw`（原始像素）vs `rot`（应用 tkhd 后） | `raw` 列全部方向一致且正立（书脊竖直、搁板在上）；`rot` 列全部被转成侧立 |
| 原生 MOV 的 `tkhd` 二进制解析 | **version=1**，matrix 在 box+60；视频轨 `1600×1200` + 标准 90° 矩阵 `[0,-65536,0, 65536,0,0, 0,0,1073741824]`，音频轨单位阵 |
| 把视频轨 matrix patch 为单位阵后 | `ffprobe` **无任何 rotation side data**；`hevc/hvc1 1600×1200` + `pcm_s24be/in24 48k/2ch/24bit` 双轨；`ffmpeg -f null -` exit 0；抽帧与 `raw` 帧**逐像素一致** |

> 排查中曾踩到一个脚本坑：原生 muxer 产出的是 `tkhd` **version 1**（64 位 duration，matrix 在 +60、宽高在 +96/+100），而 ffmpeg 重封装的短样本是 version 0（matrix 在 +48、宽高在 +84/+88）。按 version 0 偏移去 patch 原生文件会写坏矩阵区，已按 version 重做并复验。

#### 代码改动（编译通过）

| 文件 | 改动 |
|---|---|
| `CaptureProfile.kt` | 删 `rotationHint()` 与 `import android.view.Surface`；`displayRatio` 固定 `4:3`/`16:9`，`displayDims` = 编码帧尺寸；`viewfinderRatio` **保持不变**（预览正常） |
| `MainActivity.kt` | 删 `sensorOrientation` 字段与 `SENSOR_ORIENTATION` 取值；`toggleRecord()` 不再算角度、不再传 `EXTRA_ROTATION`，只锁方向 |
| `RecordingService.kt` | `lockedRotationDeg` 改为 `private val = 0`；`lockedDisplayRatio = CaptureProfile.displayRatio`；删 `EXTRA_ROTATION` 常量；`movOpen` 恒收 `rot=0` |
| `mov_muxer.cpp/.h` | **保留** `makeRotationMatrix()` 能力（供 v2 复用），仅加注释说明当前恒 0；`buildTkhd` 注释更新 |
| 预览 transform / 取景框 / 档位 / 音频 / muxer 结构 | **零改动** |

`gradle assembleDebug` **BUILD SUCCESSFUL in 8s**，仅 1 个无害 deprecated 警告（`createCaptureSession`）；`windowManager.defaultDisplay` 那个警告随改动消失。APK 17:51 产出，3,168,415 bytes。

#### 现行定案

- **成片 = 编码帧原样封装，`tkhd` 恒写单位矩阵**（`rotationDeg = 0`）。
- 成片比例恒为 **4:3（1600×1200）** / **16:9（1920×1080）**，与握持方向无关。
- 取景框比例仍随方向联动（竖 3:4 / 横 4:3），**只是构图参考，不代表成片比例**；预览 transform 保持 §14.7 定稿（等比缩放、不旋转）。
- UI 角标 / 通知 / 顶部比例按钮统一显示实际成片比例 `4:3` / `16:9`。

#### 代价与 v2

「竖握成片 3:4」这一条**暂时不再成立**：成片是正立的横向 4:3。要同时拿到「正立 + 竖版 3:4」，必须做**像素级烘焙旋转**（Camera2 → SurfaceTexture/GL 旋转 90° → MediaCodec 输入 Surface，编码帧改为 `1200×1600`），不能靠容器元数据。该方案列为 v2，本轮不实现。

#### 未验证项

用户明确要求不做真机验证。以下需用户自行确认：手机播放器里成片正立、4:3 / 16:9 比例、USB 麦热插拔、剪映导入、M5 稳定性。

---

### 14.9 目标「竖握正立 3:4 / 横握正立 4:3、零裁切」离线论证（2026-11-28 18:2x）

**用户目标**：竖握成片 3:4、横握 4:3，两者都正立、尽量不裁切。本轮**未连真机、未装 APK、未重录**，全部为离线实证 + 编译。

#### 好消息：几何上零裁切可行

4:3 与 3:4 互为转置。同一批 1600×1200 像素旋转 90° 即 1200×1600，**一个像素都不裁**；横握保持 1600×1200 也是满幅。所以「零裁切 + 两个方向都对」在物理上成立。§14.8 说的「要正立竖版 3:4 只能靠 v2 像素级烘焙」把问题说重了——真正要改的不是烘焙，而是**编码帧尺寸随方向变化**。

#### 纠正 §14.8 的一处误判：`tkhd` 宽高写法本来就是对的

用 ffmpeg `-display_rotation 90` 生成标准竖拍文件 `/tmp/std_dr90.mp4`，解析 `tkhd` 二进制：

| 项 | 实测 |
|---|---|
| 矩阵 | `[0,-65536,0, 65536,0,0, 0,0,1073741824]`（rotation=90） |
| `tkhd` width/height | **320×240 = 编码帧尺寸，未交换** |
| ffprobe | `width=320 height=240` + `rotation=90` |

标准做法就是写**编码尺寸**，播放器按矩阵换算显示尺寸。我们 `buildTkhd()` 写 `1600×1200` 完全合规，§14.8 根因第 3 点不成立，本轮撤回。

> 工具坑：`ffmpeg -metadata:s:v:0 rotate=90` 对 MOV 不生效，必须用 `-display_rotation`；ffmpeg 重封装的短样本是 `tkhd` **version 0**（matrix +48），自写 muxer 产出的是 **version 1**（matrix +60），patch 时偏移不能混用。

#### 决定性实验：4 个角度候选，没有一个能满足目标

把竖握片 `m5_portrait_1600x1200.mov` 截 3 秒，按 `tkhd` version 0 偏移把视频轨矩阵分别写成 0/90/180/270（宽高恒 1600×1200），生成 `/tmp/ROT0.mov` … `/tmp/ROT270.mov`，ffmpeg 按矩阵解码抽帧拼成 `/tmp/cand4_compare.png`：

| tkhd | ffprobe rotation | 显示尺寸 | 画面 |
|---|---|---|---|
| 0° | 无 | 1600×1200 横向 | **正立**，横向 4:3 |
| 90° | 90 | 1200×1600 竖向 | 侧躺 |
| 180° | -180 | 1600×1200 横向 | 倒立 |
| 270° | -90 | 1200×1600 竖向 | 另一侧躺 |

**结论：不存在「正立 + 竖向 3:4」的一格。** 在这批编码帧上，靠 `tkhd` display matrix 无法达成目标——矩阵只能整体旋转，不能把「正立横向帧」变成「正立竖向帧」。

#### 根因：编码帧内容相对世界正立，且与握持方向无关

- 竖握帧与横握帧中心正方形灰度 NCC：**rotate 0° = +0.5911**，90° = -0.1500、180° = +0.0648、270° = -0.1103 → 两帧同朝向。
- 并排大图：洞洞板圆孔阵列、水平横杆、竖立书本（书脊文字朝上）、右下蓝色球，两图几乎逐像素相同。
- **样本局限（重要）**：上一轮「横屏片」是用 `adb shell settings put system user_rotation 1` 改**系统 UI 方向**录的，手机物理没有旋转。这批样本只能证明「该机 HAL 不跟随 display rotation 改变输出朝向」，**不能用于推断真实物理竖握 / 横握时 HAL 的行为**；也正因如此，v1 用 `displayRotation` 算角度本身就不可靠。

#### 唯一正确解（待真机探测）

方向必须体现在**编码帧尺寸**上，而不是容器元数据：

| 握持 | 编码帧 = 成片 | 比例 | `tkhd` | 裁切 |
|---|---|---|---|---|
| 竖握 | **1200×1600**（3:4 竖版） | 3:4 | 单位阵 | 零 |
| 横握 | **1600×1200**（4:3 横版） | 4:3 | 单位阵 | 零 |

- 竖握时传感器物理视野本来就是 3:4 竖向；现在强行输出 1600×1200 横向，反而要裁掉约 44% 高度 —— **改竖版尺寸才是真正零裁切**。
- 编码器侧已具备条件：`c2.qti.hevc.encoder` 的 `can-swap-width-height=true`；`1200×1600` 的 luma samples = 1,920,000，与 1600×1200 相同，仍在 H.265 L4.0 `MaxLumaPs = 2,228,224` 内；18.5 Mbps 码率不变。
- **唯一未知**：`SCALER_STREAM_CONFIGURATION_MAP` 是否列出 `1200×1600`（或 `1080×1440` 等 3:4 竖版）的 `IMPLEMENTATION_DEFINED (0x22)` OUTPUT。§13.5.1 当时只探测了 `1600×1200` / `1440×1080` / `1920×1080`，**从未查过竖版尺寸**。
- 若 HAL 不支持竖版尺寸：退路是 `1080×1440`（luma 1,555,200，L4.0 内），或维持横向尺寸并接受裁切。
- 采用此方案后，取景框比例（竖 3:4 / 横 4:3）与编码帧比例一致，预览 `setTransform` 可进一步简化为近似恒等（§14.7 的等比缩放仍然成立）。

#### 本轮代码状态

- 保留 §14.8 的「不写矩阵」为**默认行为**（`PORTRAIT_ROTATION_DEG = 0`），避免装包后又出现倒立。
- 恢复 `EXTRA_ROTATION` 透传链路 + `rotdeg` 诊断开关（`am start -e rotdeg 90`），供真机一次对比 0/90/180/270；`CaptureProfile.rotationDegFor()` / `RecordingService.lockedRotationDeg` / `movOpen(rot)` 均已就绪，native `makeRotationMatrix()` 保留。
- `displayRatio` / `displayDims` 当前仍恒定 4:3 / 16:9（与默认无矩阵一致）。
- `gradle assembleDebug` BUILD SUCCESSFUL in 5s，诊断版 APK 18:2x 产出。

#### 待真机（一次完成）

1. `dumpsys media.camera` 查 `availableStreamConfigurations` 中所有 `IMPLEMENTATION_DEFINED` 尺寸，确认有无 3:4 竖版（1200×1600 / 1080×1440 / 1440×1920 …）。
2. **物理旋转手机**（不能只改 `user_rotation`）：竖握录一段、横握录一段，pull 后抽 raw 帧比对朝向，确认 HAL 在真实旋转下的输出。
3. 按第 1 步结果把 FULL 档尺寸改为方向化，编译装包，竖 / 横各录一段，ffprobe 校验尺寸 + 无 rotation side data，手机播放器确认正立 3:4 / 4:3。
4. 通过后回填本节的定稿结论、原型、plan、工作日志。

> ⚠️ **本节「唯一正确解」已被 §14.10 真机证伪**：`1200×1600` 竖版编码流被 Camera HAL 拒绝。以下「待真机」项不再执行。

### 14.10 真机证伪 §14.9「方向化编码帧尺寸」（2026-11-28 19:0x–19:2x，端口 40385）

**结论先行：§14.9 的「唯一正确解」不成立，已被真机实证推翻。当前定稿回到 §14.8：编码帧恒 1600×1200 / 1920×1080，`tkhd` 单位阵，成片正立 4:3 / 16:9。**

#### 静态探测（`dumpsys media.camera` / `media_codecs.xml`）

| 探测项 | 结果 | 判定 |
|---|---|---|
| `android.scaler.availableStreamConfigurations`（主摄 0，`int32[532]`） | 全部横版（W≥H）：`4096×3072`、`4080×3072`、`1920×1440`、`1600×1200`、`1440×1080` … `176×144`；`format=34 (0x22 IMPLEMENTATION_DEFINED)` OUTPUT 均在列 | **无任何 3:4 竖版尺寸** |
| `android.scaler.availableRotateAndCropModes` | `byte[1] = [0]`（仅 `ROTATE_AND_CROP_NONE`） | HAL **不提供**旋转帧输出，Android 13+ 的 `SCALER_ROTATE_AND_CROP` 捷径不可用 |
| `c2.qti.hevc.encoder` | `size 96x96–4096x2176` / `alignment 2x2` / `block-size 16x16` / `can-swap-width-height=true` | 编码器侧**允许** 1200×1600（面积 1,920,000 < L4.0 2,228,224） |

#### 真机实测（注入诊断尺寸 1200×1600）

给 `CaptureProfile` 加临时 `encw/ench` 覆盖（本轮结束后**已全部移除**），`am start -e encw 1200 -e ench 1600 -e rotdeg 0` 启动并录制：

```
I xiaomi15u: locked: tier=1600×1200·HEVC·18.5M enc=1200x1600 rotation=0 ratio=3:4
I xiaomi15u: using encoder: c2.qti.hevc.encoder, size=1200x1600, bitrate=18500000   ← MediaCodec configure 成功
E CamX      : CheckValidStreamConfig() Invalid streamStype: 0, format: 34 (1200 x 1600)
E MiCamAdapter: configureStreams() camera configure FAILED, ret:-22
E CameraDeviceClient: endConfigureLocked: Camera 0: Unsupported set of inputs/outputs provided
E xiaomi15u: capture session configure failed                                        ← 无 csd、无视频帧
```

`configureStreams` 的完整 stream 列表印证原因：预览流 `1600×1200 IMPLEMENTATION_DEFINED (GPU_TEXTURE)` **合法**，编码流 `1200×1600 IMPLEMENTATION_DEFINED` **非法**。产物 `V_20261128_191558.mov` = **0 字节**，`ffprobe` 报 `moov atom not found`。

> **编码器能编竖帧 ≠ Camera 能给竖帧。** `StreamConfigurationMap` 是 HAL 的硬白名单，`IMPLEMENTATION_DEFINED` 也不能任意指定尺寸；`can-swap-width-height` 只描述 MediaCodec，不解除 Camera HAL 的限制。§14.9「唯一未知」的答案是**否**。

#### 由此收敛的定案

1. **Camera2 直出链路无法产出正立竖向 3:4 成片**。两条路都被堵死：`tkhd` 矩阵（§14.9 四格证伪）+ 方向化编码帧尺寸（本节真机证伪）。§14.9 里「改竖版尺寸才是真正零裁切」在工程上不可实施。
2. 维持 §14.8：`rot=0` 单位阵、编码帧 = 成片 = **4:3 (1600×1200) / 16:9 (1920×1080)**。这是当前唯一稳定可播放的行为。
3. 取景框仍随方向联动（竖 3:4 / 横 4:3），但只是构图参考；它比成片窄，成片实际视野更宽。
4. 要真正实现用户目标，只能改架构（**v2**）：Camera → `SurfaceTexture` / GL 中转做**像素级 90° 烘焙** → MediaCodec 编 1200×1600。此时 Camera 侧仍用列表内横版尺寸（合法），转置发生在 GL 层。需额外实现 EGL / shader / 双 Surface 管线，并重新确认旋转方向（±90）与是否引入裁切。**本版未实现，待用户拍板是否投入**。

#### 本次故障与修复（用户反馈「录制后文件不能正常播放」）

诊断尺寸存在进程静态变量里，`force-stop` 之前的后续手动录制仍沿用 `1200×1600` → 全部产出 0 字节文件（19:17:54 `enc=1200x1600` → `capture session configure failed`）。修复步骤：

- `am force-stop` + 干净 `am start`（不带任何 extra）→ 角标恢复 `成片4:3 · 1600×1200·HEVC·18.5M`。
- **从源码彻底移除所有注入入口**：删 `debugRotationOverride` / `PORTRAIT_ROTATION_DEG` / `rotationDegFor()` / `debugEncodeWidth/Height`，以及 `onCreate` 里 `rotdeg|encw|ench` 三段读取；`ROTATION_DEG=0` 常量化；`encodeWidth/Height` 恒等于档位尺寸；`ratioLabel()` 保留（自动算 4:3 / 16:9）。`CameraRecorder` / `RecordingService` 注释同步。编译装包后设备 APK 与源码一致，**不再存在任何可改变录制尺寸的外部入口**。
- 清理 0 字节坏文件 `V_20261128_191754_broken.mov` 及其 MediaStore 记录（另两个已被 app 自行回收）。
- 终验：`V_20261128_192331.mov` = `hevc 1600×1200 yuv420p / 44 帧 + pcm_s24be / 1.58s / 2.5MB`，`ffmpeg -f null -` exit 0；链路 `capture session configured → mov start ok=true (w=1600 h=1200 rot=0) → writer loop exit, movClose=true`。

### 14.11 品牌资产与取景框位置上移（2026-11-28 20:1x–20:3x，端口 40385）

用户两条要求：**① 应用命名「冠军录像机」并添加图标；② 文件默认不展开、预览框靠上，贴在「网格 / 录制比例」那一行的下沿。** 均已完成并真机验证，**录制尺寸 / 成片方向链路零改动**，维持 §14.8 定稿。

#### 品牌资产

| 项 | 实现 |
|---|---|
| 应用名 | `res/values/strings.xml` 的 `app_name = 冠军录像机`；Manifest `android:label="@string/app_name"`（原为硬编码「小米录像」） |
| 启动图标 | 自适应图标（`mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_round.xml`），Manifest 加 `android:icon` / `android:roundIcon` |
| 设计 | 「冠军星章 · 录制镜头」：深蓝对角渐变 + 中心柔光，金色八芒星（4 长 4 短）= 冠军，金色镜头环 + 红点 = REC 录制；安全区 r≤33（viewport 108） |
| 主题图标 | `drawable/ic_launcher_monochrome.xml`，API 33+ 单色遮罩（外环 + 星芒 + 内环 + 中心圆） |
| 兼容 | `mipmap-mdpi`…`xxxhdpi` 各一组 `ic_launcher.png` / `ic_launcher_round.png`（48…192px），由同一几何参数栅格化 |
| 生成脚本 | `tools/gen_launcher_icon.py`（Pillow + numpy，几何单一来源；产 `build/icon-preview/preview.png` 审阅图） |
| 通知统一 | 渠道名 / 标题改 `notification_channel_name` / `recording_title`（「冠军录像机 · 正在录像」），小图标由系统 `presence_video_online` 改为自绘 `drawable/ic_stat_record.xml`（纯白 alpha，外环 + 实心 REC 圆） |

#### UI 调整

| 项 | 改前 | 改后 |
|---|---|---|
| 文件列表默认态 | `filesOpen = true`（与原型 v0.5 的 `filesOpen:false` **不一致**，且「展开文件」按钮初始文字逻辑反了） | `filesOpen = false`；`applyOrientationLayout()` 天然把 `fileListScroll` 置 GONE，按钮初始「展开文件」自洽 |
| 顶部栏 | `WRAP_CONTENT` + 上下 padding 12dp | 固定 **48dp** 高、垂直居中，作为取景框的定位基准 |
| 取景框 / 叠加层 | `Gravity.CENTER`，画面浮在屏幕中间 | `Gravity.TOP or Gravity.CENTER_HORIZONTAL` + `topMargin = 48dp`，**上沿贴顶部栏下沿**；两者共用 `viewfinderParams()` 保证网格 / 裁切遮罩精确对齐 |
| 原型 `camera-ui.html` | `.viewfinder{top:41%;transform:translate(-50%,-50%)}` | `top:64px;transform:translateX(-50%)`；文件默认收起原型本来就对，未动 |

> 取景框仍按 3:4 / 4:3 比例测量、不拉伸；上移后底部留出的黑边是保持宽高比的必然结果，不是布局错误。横屏同样从顶部栏下沿起，水平居中。

#### 验证

- `aapt dump badging`：`application-label:'冠军录像机'`、`application-icon-*` 全部指向 `res/mipmap-anydpi-v26/ic_launcher.xml`、`launchable-activity=MainActivity`。
- `gradle assembleDebug` **BUILD SUCCESSFUL in 10s**（仅 1 个已知 `createCaptureSession` deprecated 警告）。
- 真机截图：文件列表收起（「展开文件」/「录像文件（0）」/「文件（0）」）、预览画面上沿紧贴「网格 / 4:3」栏下沿、叠加角标与画面对齐、无控件重叠。
- 短录回归：`V_20261128_203403.mov` = `hevc 1600×1200 / 223 帧 + pcm_s24be / 7.53s / 16.7MB`，`ffmpeg -f null -` exit 0；文件大小稳定（录制确已停止），测试文件与 MediaStore 记录已清理，文件列表回到 0。
- 桌面图标未在首屏找到（应用装在后续页面 / 抽屉），未继续翻动桌面以免误触；label / icon 资源已由 aapt 确认，系统桌面按标准渲染。

### 14.12 启动图标 v2：相机造型 + 压扁「冠军」小字（2026-11-28 21:1x–21:3x，端口 40385）

用户否决 §14.11 的「冠军星章」抽象图案，要求：**图标主体改成相机样式，下方写两个压扁的小字「冠军」**。应用名仍为「冠军录像机」（未变），只换图标设计。**录制尺寸 / 成片方向链路零改动**，维持 §14.8。

#### 设计定稿

| 层 | 内容 |
|---|---|
| 背景 | 沿用 §14.11 的深蓝对角渐变 + 中心柔光（品牌延续）；去掉两圈淡同心圆，避免与方形机身冲突 |
| 相机主体 | 香槟金渐变圆角矩形机身 (30,35)–(78,67)、顶部取景器凸起、右上红色快门按钮（REC 语义）、左上深蓝闪光灯窗、机心同心镜头（金环 / 深蓝镜筒 / 径向玻璃 / 亮蓝内芯 / 白色高光） |
| 压扁小字 | 「冠军」两字置于机身下方，横向拉伸 1.15×、垂直压扁 0.62×，金色实心 + 同色 0.45 描边；基线 y=78.5，整体落在自适应安全区 r≤33 内 |
| 主题图标 | `ic_launcher_monochrome.xml` 同步换成白色线描相机 + 白色压扁小字 |

全部几何参数集中在 `tools/gen_launcher_icon.py`（单一来源），一次运行重生成 3 个 VectorDrawable + 2 个 adaptive-icon + 5 档密度 PNG + 预览图。

#### 中文小字怎么进 VectorDrawable

Android VectorDrawable 没有文字元素；本机没有 fontTools，临时 pip 安装被环境中断。改为**脚本内置极简 sfnt 读取器**（纯标准库 `struct`）：

- 从 `/Library/Fonts/Arial Unicode.ttf` 读 `head`（unitsPerEm / indexToLocFormat）、`cmap` format 4 (3,1)、`loca`、`glyf`；
- 实测「冠军」都是**简单字形**（5 / 2 条轮廓，非复合），无需处理 component 变换；
- TrueType 二次贝塞尔轮廓（on/off-curve 点 + 隐含中点）转 `M/L/Q/Z`，运行时按 `sx = EM/upem × 1.15`、`sy = EM/upem × 0.62`、`y' = baseline − y·sy` 变换到 108 viewport；
- 生成的 `pathData`（约 1.6 KB）直接写进 `ic_launcher_foreground.xml` / `ic_launcher_monochrome.xml`，**产出的矢量资源完全自包含**，不依赖字体文件；
- 位图版用 Pillow 同字体渲染后 resize + `MaxFilter` 膨胀，与矢量版同色描边视觉对齐。

#### 矢量版单独验证（关键）

`minSdk = 35`，桌面**实际渲染的是自适应图标的矢量图层**，位图 PNG 只是兼容备用，所以只审 `preview.png` 不够。临时脚本把 background / foreground 的 `pathData` + `aapt:attr` 渐变转成等价 SVG，再用 headless Chrome 截图核对。这一验证抓到并修掉两个问题：

1. `circle_path()` 最后一段贝塞尔控制点笔误（`cx + kr` 应为 `cx − kr`），镜头金色外环变成带尖角的水滴形；
2. 压扁后笔画仅约 0.7 viewport 单位宽，矢量版接近空心线框；加同色描边后又一度过粗粘连，最终回调到 `EM=16 / flatten=0.62 / stroke=0.45` 定稿。

#### 验证结果

- `gradle assembleDebug` BUILD SUCCESSFUL（矢量 pathData / 渐变资源合法）。
- `aapt dump badging`：`application-label:'冠军录像机'`，全部 `application-icon-*` 仍指向 `res/mipmap-anydpi-v26/ic_launcher.xml`。
- 装机：首次 `INSTALL_FAILED_USER_RESTRICTED`（MIUI 安装弹窗在锁屏下超时被拒），唤醒解锁后重试 **Success**；重装后权限被重置，`pm grant` 三项权限 + `CLEAR_TOP` 拉回前台。
- 短录回归：`hevc 1600×1200 / 45 帧 + pcm_s24be / 1.6s / 2.9MB`，`ffmpeg -f null -` exit 0，链路 `capture session configured → mov start ok=true (rot=0) → movClose=true`；测试文件与 MediaStore 记录已清理，列表回到 0。
- **快门坐标随 §14.11 布局上移后变为 (540, 2182)**（控件树 `bounds=[442,2084][638,2280]`），旧的 540,1732 已点空——后续自动化脚本需用新坐标。
- 交付预览：`build/icon-preview/final-vector.png`（矢量渲染方 / 圆对照 + 说明）、`adaptive-vector.png`（540×540 矢量成品）、`preview.png`（位图审阅板）。

*生成于 2026-11-28，基于与用户确认的方案 2（1080p30 首版）。*

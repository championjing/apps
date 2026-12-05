# 音频管线迁移方案：xiaomi15U-V → OpenCineCam

日期：2026-11-30
状态：**v2 已修订；容器方案补充见 §9（已落地，v4 调整）**
修订记录：
- **v4（2026-12-03）**：原视频也要带音轨，WAV 继续保留，相册提供“原声合成”。
  录后把 WAV 编码成 AAC 追加进原 MP4（24bit WAV 先降到 16bit 再编码）；
  只有在追加失败时才自动生成无损 MOV；成功时由相册手动合成。
- **v3（2026-12-03）**：新增 §9，记录当前落地的“WAV 旁车 + 录后无损 MOV
  合并”方案，并说明为何不在录制期直接写 MOV。
- **v2（2026-11-30）**：增加**外接麦克风直通模式**（ADR-0038），推翻 v1 §1/§3.2
  的"保留全部处理链"设计；§3.1 回退从"PCM16+Widening 拓宽冒充 24bit"改为
  **分级直通 + 显式降级**；§3.3 `appendPcm24` 泛化为 `appendPcm(sampleSize)`；
  验收增加字节级断言。
- v1（2026-11-30）：初稿，已评审。
来源工程：`apps/xiaomi15U-V`（小米 15 Ultra 录像工程，AAudio 24bit 母带直存管线）
目标工程：`apps/opencinecam-main`（本文档所在工程）

## 0. 产品目标与双模式总纲（v2 新增）

**产品目标**：外接麦克风时 **app 侧零处理**，保留外接麦克风原声的所有细节
（ADR-0038；术语见根目录 `GLOSSARY.md`）。

迁移后的音频管线为**双模式**，同一采集内核、同一封装器，处理分流：

| 模式 | 触发 | 处理链 | 音轨 |
|---|---|---|---|
| **外接直通（Passthrough）** | USB / 有线外接输入 | **整体旁路**（EQ/SoftAgc/recordingGain 代码路径不执行） | 分级直通（见下） |
| **内置处理** | 内置麦（AAudio 低延迟路径） | 现状语义不变（含 SoftAgc 顶上、bundled EQ），float32 域 | ipcm 24bit |

**直通分级**（协商结果决定，绝不静默降级，ADR-0029 D9）：

1. **24bit 字节级直通**：I24_PACKED 协商成功。采集字节原样进 `ipcm` S24_LE
   （`pcmC sampleSize=24`），零转换、零数学运算。可字节级断言验证。
2. **float 转换直通**：麦仅输出 FLOAT。唯一的数学操作是**固定的、经测试的**
   float→S24 舍入；无 EQ/AGC/gain。如实记录"float 源 · 转换存储 · 无处理"。
3. **16bit 字节级直通**：麦仅输出 I16。写 `ipcm` S16_LE（`pcmC sampleSize=16`），
   字节级直通。**绝不 `sample<<8` 拓宽冒充 24bit**。

**直通模式的强制项**：

- `audioSource` 强制请求 **UNPROCESSED**；拿不到就如实上报失败，不静默接受
  VOICE_RECOGNITION / MIC / CAMCORDER；
- 硬件 **NS / AEC / AGC 强制 disabled**，状态如实上报（它们在 `read()` 之前
  的 HAL 内部处理，绕过任何软件旁路）；
- **时间操作保留**（mute、selectAudio 共享暂停）：只动时间轴，不改保留样本
  的值；
- **监听与电平表保留**，作为直通路径上的只读 tee：监听到的即写入文件的原声，
  电平表驱动 UI 的 CLIP/过载指示；
- **UI 明示旁路**：直通激活时音频设置区显示"外接直通：处理已旁路"，EQ/AGC/
  gain 控件禁用并标注"仅内置麦生效"；实际精度（分级 + `captureBits`）如实
  展示；
- **蓝牙输入不参与直通**：蓝牙链路本身有损（SBC/AAC/opus），无原声语义；走
  回退路径并在 UI/Knowledge 显式声明"蓝牙链路有损，无原声"。

## 1. 背景与目标

xiaomi15U-V 实现了一条已在真机验证的"母带级"音频直存管线：AAudio
UNPROCESSED 采集 48kHz/24bit 立体声 PCM，零加工直存为 QuickTime `in24`
音轨，绕过 AGC/降噪/系统混音。本方案将该音频处理方式迁移到
OpenCineCam，**替换现有音频采集与音轨格式**，但：

- **只换音频轨**：视频编码与 MP4 容器主链路（MediaMuxer）零改动；
- **维持时钟契约**：保留 `CaptureEpochClock`（BOOTTIME 帧位置时间戳、
  >40ms/5s 漂移停机、共享暂停 `selectAudio`）；
- **双模式处理链**（§0）：外接直通旁路，内置处理链保留
  （均衡器 / SoftAgc / recordingGain / 监听 / 共享暂停），工作位深升级到
  24bit/float32。

### 迁移后的关键差异（相对两个工程各自的现状）

| 维度 | xiaomi15U-V 现状 | OpenCineCam 现状 | 迁移后（本方案） |
|---|---|---|---|
| 采集 | AAudio UNPROCESSED，I24_PACKED→FLOAT→I16 降级链 | 内置麦 AAudio(PCM16) / 外接 AudioRecord | 统一 `Aaudio24PcmInput`，AudioRecord 仅回退 |
| 中间格式 | 24bit packed LE（ring buffer） | PCM16（`WideningPcmInput` 可拓宽） | 24bit packed LE，内置处理链内部 float32 |
| **处理链** | 无 | EQ/SoftAgc/gain 对外接麦同样生效（SoftAgc 默认顶上） | **外接旁路 / 内置保留**（ADR-0038） |
| A/V 同步 | 累计帧数推算，丢 pre-roll 锚定 | `CaptureEpochClock` BOOTTIME | **维持 CaptureEpochClock**，native 加 `AAudioStream_getTimestamp` |
| 音轨格式 | MOV `in24`（S24_BE） | MP4 AAC-LC（96/192kbps） | MP4 `ipcm`（ISO 23003-5，S24_LE / S16_LE 分级） |
| 封装 | 自写 MOV muxer | MediaMuxer + 手写 `Mp4Boxes` | 视频照旧 MediaMuxer；音频录后 `Mp4AudioAppender` 追加 |

## 2. 源工程音频管线摘要（迁移物清单）

| 源文件 | 行数 | 迁移内容 |
|---|---|---|
| `app/src/main/cpp/aaudio_capture.cpp/.h` | 289 | 采集循环、格式降级链、convertFrame、电平计量 |
| `app/src/main/cpp/ringbuf.h` | 76 | SPSC 无锁字节环形缓冲（4MB ≈ 14.5s 抗写盘卡顿） |
| `app/src/main/cpp/jni_bridge.cpp` | 131 | JNI 面（startAudio/readAudioPcm/getAudioLevels/framesProduced 等） |
| `app/src/main/java/.../muxer/MovWriter.kt` | 159 | 写线程拉取/分块策略（1024 帧一块）、pre-roll 锚定思想 |
| `app/src/main/cpp/mov_muxer.cpp`（音频部分） | — | 分块写、stts/stsc/stsz/co64 表构建（box 语义移植，格式改 MP4） |
| `app/src/main/cpp/hosttest/` | — | 桌面端合成 PCM 测试思路 |

不迁移的部分：MOV muxer 本体（hvc1、co64 全局表等由 OpenCineCam
`Mp4Boxes` 承担）、Kotlin UI 电平表（OpenCineCam 已有
`AudioLevelMeter`/`AudioMeterBallistics`，仅对接数据源）。

## 3. 分层设计

### 3.1 采集层：`Aaudio24PcmInput`（media 模块）

**与现有 `AAudioPcmInput` 的关系**：现有实现（`AAudioPcmInput.kt` +
`media/src/main/cpp/occ_aaudio_jni.cpp`）native 面只接受 PCM16
（`REASON_FORMAT_MISMATCH`），但其 `nativeGetTimestamp` /
`nativeXRunCount` / `setDeviceId`   （`occ_aaudio_jni.cpp:82` 的 setDeviceId、`:155` 的
   nativeGetTimestamp、`:170` 的 nativeXRunCount）
已实现，**直接复用而非重新移植**。本方案扩展 `occ_aaudio_jni.cpp`
增加 24bit 格式协商链，新增 Kotlin `Aaudio24PcmInput` 包装之；旧
`AAudioPcmInput`（PCM16 路径）在切换完成后退役，由新实现按协商结果
统一承载。

**源工程结构重构要求**：`aaudio_capture.cpp` 使用匿名 namespace 全局
单例（`gStream`/`gThread`，不支持多实例），移植时必须重构为按句柄
实例化的对象（对齐 `occ_aaudio_jni.cpp` 现有的 per-stream 模式）。

native 层移植 `aaudio_capture.cpp` 核心逻辑：

- `AAudioStreamBuilder`：INPUT / 48000 / 2ch / EXCLUSIVE /
  LOW_LATENCY / `INPUT_PRESET_UNPROCESSED`，**新增
  `AAudioStreamBuilder_setDeviceId` 显式绑定外接设备**（源工程未
  设置，其 USB 采集依赖 USB 麦恰好为系统默认路由——这点在源工程
  属偶然而非内建能力）；
- 协商链 `I24_PACKED → FLOAT → I16`，openStream 逐格式尝试；
  **协商结果即直通分级**（§0），不静默降级；
- 读线程 10ms（480 帧）一读，`convertFrame` 统一转 24bit packed LE
  写入 SPSC 环形缓冲（容量 4MB，实例化重构同上）；**I16 源保留
  原始 PCM16 字节通道**，不经 `sample<<8` 拓宽（字节级直通前提）；
- 电平计量 peak/RMS/clip（CAS 单调 max + 读后重置），供 `getAudioLevels`。

相对源工程的**三处契约适配**：

1. **时间戳**：每次读循环后调用
   `AAudioStream_getTimestamp(stream, CLOCK_MONOTONIC, &framePos, &timeNs)`
   实现 `PcmInput.timestamp()`，喂 `CaptureEpochClock.audioInput()`。
   注意源工程没有此步（纯帧数推算），这是维持 OpenCineCam 时钟契约
   的关键新增。
2. **Overrun 上报**：ring 写不满不再仅 LOGE，累计 overrun 计数对接
   现有 `nativeXRunCount` 语义。
3. **失败语义**：AAudio 打开失败 / 流断开（ERROR_DEAD /
   AAUDIO_ERROR_DISCONNECTED）抛 `PcmInputUnavailableException`，
   由 `PcmInputs.open()` 现有回退路径落到 AudioRecord。

路由调整（`PcmInputs.open()` + `AudioInputRouting`）：

- **本方案显式推翻 PLAN-074 decision 2**（"低延迟 AAudio 仅限内置
  麦，外接一律 EXTERNAL_FALLBACK"）：内置麦与外接 USB 麦均优先
  `Aaudio24PcmInput`。推翻记录见 ADR-0038；理由：源工程验证的目标
  场景即外接 USB 麦 UNPROCESSED 直采。
- 外接输入的拔出保护采用**双通道**：read 路径 ERROR_DEAD 异常 +
  `AudioInputRouteGuard` 自身的设备回调（现有非 AudioRecord 输入的
  `audioRouting()` 无回调，`PcmInputs.kt:242-253`，两个信号任一
  触发即停录保存）；
- **协商失败的回退（v2 改写）**：不再以 `request.encoding` 直接开
  AudioRecord，也**不再用 PCM16+Widening 拓宽冒充 24bit 容器**。回退
  路径按 §0 分级直通：AAudio 侧 I24_PACKED / FLOAT / I16 逐级协商，
  AudioRecord 回退仅限 AAudio 完全不可用的设备（此时按 AudioRecord
  实际支持的格式直通，精度如实上报）；任一协商失败都是**显式降级**，
  UI/Knowledge 如实展示实际精度，`PcmInputs.fallback()` 修改时对
  EXACT 检查（`PcmInputs.kt:139-141`）放宽为"容器格式匹配、源精度
  如实上报"；
- BT / 有线耳机麦等 AAudio UNPROCESSED 不可用路径直接走上述回退，
  蓝牙显式声明"蓝牙链路有损，无原声"。
- USB 麦 24bit 直采**待真机验证**（源工程的"已验证"不成立，见上文
  setDeviceId 说明），验证前能力声明走 `Knowledge` 模型如实区分，
  不静默降级。

### 3.2 处理链：双模式分流（camera 模块，v2 改写）

feeder（`OpenCineLogGpuPipeline`，现 `EmbeddedAac` 位置）改造为
`EmbeddedPcm`，按输入模式分流：

**内置处理模式**（现状语义不变，float32 域）：

1. `input.read()` 得到 24bit packed LE → 解包为 float32（/2^23）；
2. 处理链顺序不变：`silenceIfMuted → levelMeter → equalizer →
   softAgc → recordingGain → listeningSink`，全部在 float32 域计算
   （RBJ biquad 本就是 float 系数；`SoftAgc.processPcm16` 适配为
   `processFloat`）；
3. 共享暂停窗口 `captureEpoch.selectAudio(...)` 逻辑不变，作用在
   float32 帧流上；
4. 出口 float32 → 24bit packed LE，交给 PCM 暂存（见 3.3）。

**外接直通模式**（处理链整体旁路）：

1. `input.read()` 得到的字节（I24 packed LE，或 I16 原始 PCM16）
   **不进 float 域、不做任何解包/运算**；FLOAT 源例外：仅做固定
   舍入的 float→S24 转换（该舍入规则是直通路径上唯一允许的数学
   操作，且必须经确定性测试）；
2. 顺序：`silenceIfMuted`（时间操作，静音段清零）→ `levelMeter`
   （只读 tee，输入侧与记录侧同源）→ **直写 PCM 暂存**；
3. `listeningSink` tee 旁挂：监听到的即写入文件的原声；
4. `captureEpoch.selectAudio` 同样作用于直通流（时间操作不改样本值）；
5. equalizer / softAgc / recordingGain **代码路径不执行**（非
   identity 运行，而是分支旁路）——这是字节级断言成立的前提。

平台效果（NS/AGC/AEC 仅能挂 AudioRecord session）行为不变：AAudio 路径
下本就无 session。**直通模式下**（含 AudioRecord 回退）三者强制
disabled 并如实上报；内置模式下维持现状（SoftAgc 软件替代，用户 AGC
默认 true）。

### 3.3 封装层：`ipcm` 音轨录后追加（media + app 模块，v2 泛化）

`MediaMuxer` 不支持未压缩 PCM，因此：

- **录制中**：视频照旧单轨走 `MediaMuxer`；音频 PCM（内置处理链出口
  S24_LE / 外接直通原始字节）按 1024 帧一块写入会话级临时文件
  （`.pcm24.tmp` / `.pcm16.tmp`，与 take basename 配对），同时累计每块
  帧数；
- **take 结束**：`Mp4AudioAppender` 扩展 `appendPcm(sampleSize)`
  （v2：由 v1 `appendPcm24` 泛化，支持 24 与 16）—— 基于 `Mp4Boxes`
  在 moov 中新增音频 trak，sample entry 用 ISO/IEC 23003-5 `ipcm`：
  - AudioSampleEntry 必须为 **version 1 结构**，且 `pcmC`
    （PCMConfigBox）为强制子 box；声道/采样率字段语义与 `mp4a`
    不同，box 布局需按规范逐字段构建；
  - `pcmC`：sampleSize 按实际源精度（24 或 16）、
    `littleEndianFlag=1` —— **S24_LE / S16_LE 直存，省去源工程
    in24 的 S24_LE→S24_BE 端序翻转**，且 16bit 源绝不拓宽；
  - `stts`（1024 帧块，末块可为余数）/ `stsc` / `stsz` / `stco|co64`
    构建逻辑移植自源工程 `mov_muxer.cpp` 的音频表构建，box 语法换成
    `Mp4Boxes` 的 MP4 写法；
  - 音频 PTS 用 `CaptureEpochClock` 记录的帧零点（而非源工程的
    pre-roll 丢弃：锚定语义由 `CaptureEpochClock.audioInput()` 承担）；
- **完成后**：删除 PCM 临时文件；音轨 edts/elst 按时钟契约计算的
  初始偏移写入，保证 A/V 对齐。

兼容性检查点（实施时验证）：

- `Mp4MoovRebuilder`（崩溃恢复重建 moov）对"已追加音轨"文件的重建
  正确性；
- `Mp4CammAppender` 与音频追加的先后顺序及 moov 重排互不破坏；
- 播放器/NLE 兼容：`ipcm`（ISO 23003-5）在剪映 / PR / 达芬奇 /
  ExoPlayer 的解码验证，**sampleSize=24 与 sampleSize=16 各验一遍**
  （ffmpeg 走外部证据脚本验证，不进构建产物）。

### 3.4 数据流总览（v2）

```
【外接直通】
AAudio(UNPROCESSED, 48k/2ch, I24_PACKED | FLOAT | I16 逐级协商)
  → native 读线程 10ms → 4MB SPSC ring（I24/I16 原始字节；FLOAT 待转换）
  → AAudioStream_getTimestamp(BOOTTIME) ─→ CaptureEpochClock.audioInput()
  → feeder 直通分支：mute → meter(tee) → [FLOAT 仅固定舍入] → 直写 .pcm24.tmp / .pcm16.tmp
  → take 结束 → appendPcm(24|16) → moov 加 ipcm trak（pcmC sampleSize 如实）→ 删临时文件

【内置处理】
AAudio(LOW_LATENCY, 48k/2ch, 24bit) → ring
  → feeder float32 域：mute → meter → EQ → softAgc → gain → listening(tee)
  → selectAudio → float32→S24_LE → .pcm24.tmp → appendPcm(24)

[视频并行：Camera2 → GPU → MediaCodec → MediaMuxer（单视频轨 MP4）]
```

### 3.5 AAC 专属集成点的显式处置

现有代码中多处断言/字段/流程与 AAC 编码器强耦合，`EmbeddedPcm` 主路径
下必须逐一改写，不能仅"保留资产不删除"：

| 现有耦合点 | 处置 |
|---|---|
| `CaptureEpochClock.requireRetainedAudioFrames` 断言 "did not reach the AAC encoder"（`CaptureEpochClock.kt:148-150`） | 断言目标从 AAC 编码器改为 PCM 暂存写入点（帧进入 `.pcm24.tmp`/`.pcm16.tmp` 即视为 retained） |
| `hasRequiredEncodedSamples` 的 audioPackets>0 门（`CaptureEpochClock.kt:196-197`） | audioPackets 语义改为 PCM 块计数（1024 帧块等价一个 packet） |
| `audioStorage="EMBEDDED_AAC"` 报告字段（`CaptureEpochClock.kt:89`） | 新增 `EMBEDDED_PCM_IPCM` 枚举值（含 sampleSize 与直通分级），诊断/报告全链路同步 |
| feeder 的 drainPadding/codec 收尾（`OpenCineLogGpuPipeline.kt:2290-2305`） | EmbeddedPcm 无 encoder drain，收尾改为 flush 暂存文件 + 关 fd；`AacCodecCalibration` 仅在 AAC 可选路径保留 |
| 高速录像的事后 `appendWavAsAac` 路径（`docs/flows/recording-lifecycle.md:147`、`CaptureServicePreviewListener.kt:736`） | 高速录像音轨同样切 `appendPcm()`；`appendWavAsAac`/FLAC/WAV 旁车保留为用户可选格式（`AudioTrackPlan` 扩展格式枚举） |
| `audioSource` 用户可选（`AudioNegotiation` 优先序，v2 新增） | 直通模式强制 UNPROCESSED，失败如实上报，不静默接受 VOICE_RECOGNITION/MIC/CAMCORDER |
| 硬件 NS/AEC/AGC 挂 session（`OpenCineLogGpuPipeline.kt:2400-2429`，v2 新增） | 直通模式（含 AudioRecord 回退）三者强制 disabled 并如实上报状态 |

## 4. 错误处理

| 场景 | 行为 |
|---|---|
| AAudio 打开/协商失败 | `PcmInputUnavailableException` → `PcmInputs` 分级直通回退（§3.1），实际精度记入 Knowledge，不冒充 |
| 直通模式 UNPROCESSED 请求失败 | 如实上报失败；不静默接受 VOICE_RECOGNITION/MIC |
| 流中断（拔出/ERROR_DEAD） | 同上回退；录制中拔出按 `AudioInputRouteGuard` 现有丢失策略（停录保存） |
| ring overflow | overrun 计数上报；连续 overrun 触发现有诊断事件（不静默） |
| 时钟漂移 >40ms/5s | 维持 Strict 停机机制不变 |
| 时间戳回归/抖动 | `PcmCaptureEpoch.observe` 对时间戳回归直接抛异常（`CaptureEpochClock.kt:20-22`），而 feeder 异常会停录——为避免单次 timestamp 抖动炸 take，P1 在 native 层加容错：**连续 5 次** `AAudioStream_getTimestamp` 失败或回归才切换为帧数推算模式并记录诊断事件；单次异常在 native 层吞掉不向上传播。容错策略在 P1 实测时间戳质量后可调 |
| `appendPcm()` 失败 | 保留 MP4 + PCM 临时文件不删，提供重试入口；视频文件始终有效 |
| 无 RECORD_AUDIO 权限 | 现状不变：`AudioTrackPlan.enabled=false`，纯视频照录 |

## 5. 测试策略

1. **桌面端单测**（hosttest 思路移植）：合成 48k 正弦 PCM（24bit packed
   与 16bit 两套）→ `Mp4AudioAppender.appendPcm(sampleSize)` → 用 mp4
   box 解析器断言 stts/stsc/stsz/co64 字节级正确，**含 ipcm
   AudioSampleEntry version 1 结构与 pcmC box 布局的逐字段断言
   （sampleSize=24 与 16 各一套）** → ffmpeg/ffprobe 外部验证；
2. **字节级直通断言**（v2）：直通模式下，ring 读出字节 == PCM 临时文件
   字节 == ipcm 轨解码还原字节（非静音段）；FLOAT 源固定舍入的确定性
   测试（同输入必同输出）；
3. **JNI 单测**：ring 读写并发、convertFrame 各源格式、时间戳单调性、
   overrun 计数；
4. **真机验证**（小米 15 Ultra + DJI Mic Mini USB）：
   - 24bit/48k 零丢帧（源工程真机基线为内置默认路由，**USB 显式
     setDeviceId 的 24bit 直采为本方案新增验证项**）；
   - DJI Mic Mini USB 的实际输出格式（I24_PACKED / FLOAT / I16）确认
     直通分级归属；
   - BOOTTIME 时间戳连续性与漂移曲线（对比源工程 10–30ppm 数据，确认
     时间戳路径下漂移可观测、停机机制有效）；
   - selectAudio 共享暂停、监听、均衡器/AGC（内置模式）在 float32 域
     的行为回归；
   - 拔麦自动停止、崩溃恢复（录制中 kill → `Mp4MoovRebuilder`）→
     音轨重试追加；
   - 剪映/PR/达芬奇导入 `ipcm` 轨验证（sampleSize 24 与 16）。

## 6. 实施阶段

1. **P1 native 采集内核**：移植 `ringbuf.h` + `occ_aaudio24_jni.cpp` +
   `Aaudio24PcmInput`，接入 `PcmInputs.open()` 路由（v2 裁决：直接走无损
   终态，**不经 PCM16 narrowing 过渡桥**——P1 期间现有 AAC 链路的对接
   仅作为行为回归验证手段，`NarrowingPcmInput` 保留为测试/调试基建，
   生产路由直达 P2 的 PCM 暂存）；
2. **P2 处理链位深切换 + 模式分流**（v2）：feeder 改 float32 域，
   SoftAgc/EQ 适配；**实现直通分支**（外接旁路直写、内置走处理链），
   `EmbeddedAac` → `EmbeddedPcm`（PCM 暂存文件）；字节级直通断言
   测试在本阶段落地；
3. **P3 ipcm 追加器**：`Mp4Boxes` 增加 ipcm/PCMConfigBox，
   `Mp4AudioAppender.appendPcm(sampleSize)`（24/16），edts 对齐；
4. **P4 收尾**：overrun/能力 Knowledge 声明、直通分级 UI 明示、
   崩溃恢复兼容、真机验证矩阵、删除临时文件生命周期管理。

P2 与 P3 的实施顺序不强制先后：P3 的 `appendPcm` 桌面端可独立先行
（合成 PCM → 容器断言），P2 落地后两者在 take 收尾处汇合。

每阶段独立可验证：P1 后现有 AAC 链路应无回归；P2 后可产出 WAV 等价
数据（内置）与字节级直通数据（外接）；P3 后产出最终 MP4+ipcm。

## 7. 风险与开放问题

- `ipcm` 消费端兼容性：iOS 生态/部分播放器对 ISO 23003-5 支持弱于
  QuickTime `lpcm`。**开放问题**：是否在 `appendPcm()` 中同时支持
  `lpcm`（QuickTime in24 语义，含 BE 翻转）作为兼容备选？建议 P3 期间
  用目标 NLE 实测后决定，接口按 sample-entry 可参数化设计。
- `ipcm` sampleSize=16 的 NLE 兼容性为 v2 新增验证项（§5）。
- `AAudioStream_getTimestamp` 在部分 USB 麦上的帧位置精度未验证，P1
  需实测；容错切换判据见 §4（连续 5 次失败/回归切帧数推算 + 诊断
  事件），单次抖动不终止录制。
- 24bit 域下 `SoftAgc`/`recordingGain` 的增益范围与底噪表现需重新
  标定（P2，仅内置模式）。
- AAC 专属耦合点的处置见 §3.5；`AacCodecCalibration`、
  `appendWavAsAac`、WAV/FLAC 旁车保留为用户可选路径
  （`AudioTrackPlan` 扩展格式枚举），本方案不删除。

## 8. 验收标准

- 所有输入路径产出的 take 音轨均为 48kHz 容器 PCM（`ipcm`，
  sampleSize 按实际源精度），视频轨与容器行为与现状零差异；
- **直通分级逐级验收**（v2）：
  - 24bit 字节级直通：ring == 临时文件 == ipcm 轨解码，字节级断言
    通过，零处理代码路径执行；
  - float 转换直通：固定舍入确定性测试通过，Knowledge 记录
    "float 源 · 转换存储 · 无处理"；
  - 16bit 字节级直通：字节级断言通过，`pcmC sampleSize=16`，
    无拓宽；
- **真源精度与容器位深显式区分**：用 `OpenedPcmInput.captureBits`
  （`PcmInputs.kt:51`）如实落 Knowledge/报告——I24_PACKED 直采记
  24bit 真源；FLOAT 源记 24bit（float 精度）；I16 源记 16bit 源
  精度。不以容器位深混淆源精度，不以拓宽冒充；
- **内置模式行为回归**：均衡器/SoftAgc/监听/电平表功能与现状等价
  （24bit/float32 域）；
- 时钟契约全绿：漂移停机、共享暂停、BOOTTIME 时间戳语义测试通过
  （含时间戳容错切换路径）；
- 直通模式 UI 明示：旁路披露、分级精度展示、EQ/AGC/gain 禁用标注
  均可见且如实；
- 真机 30 分钟长录：零丢帧、overrun=0、A/V 偏移在时钟契约阈值内；
- 崩溃恢复与音轨重试追加路径可用。

## 9. 容器方案补充：录制期不直接写 MOV（2026-12-03）

本节记录一个与 §3.3 并行、且当前已落地的决策：**录制期继续写 MP4，音频独立
存 WAV，录完后自动或手动合并为无损 MOV**。§3.3 的 `ipcm` 内嵌音轨仍是未来
候选，本节不删除它，只说明当前实现为何不选“录制中直接写 MOV”。

### 9.1 最终采用的方案

| 环节 | 行为 |
|---|---|
| 音频落盘 | 默认 `AudioOutputFormat.WAV_PCM`，48 kHz / 24bit / 立体声，独立 WAV 旁车 |
| 视频落盘 | 继续由现有 MP4 录制路线写出（GPU 路线的 `MediaMuxer`、高速路线的 `MediaRecorder`） |
| 原视频音轨 | 录后把 WAV 编码为 AAC（默认 320 kbps）追加进**原 MP4**：24bit WAV 先降到 16bit 再交给 AAC 编码器；WAV 原样保留 |
| 自动合并 | 仅当 AAC 追加失败时才后台生成同目录 `<原名>_with_audio.mov`，避免默认多一份文件 |
| 手动重做 | 相册视频 take 的菜单与详情页提供“原声合成”（`Merge audio`），只对手机存储、带 WAV 的 `VIDEO` 显示 |
| 合成内容 | 视频轨 HEVC **原样复制**；音频轨 24bit PCM `in24`；不重编码 |
| 默认输入 | `AudioSourceSelection.LOW_LATENCY`，AGC 默认关闭，走已验证的 AAudio UNPROCESSED 路径 |

已落地位置：

- 原生：`media/src/main/cpp/occ_mov_jni.cpp`、`mov_muxer.{h,cpp}`、
  `nal_parse.{h,cpp}`、`CMakeLists.txt` 的 `occ_mov`。
- Kotlin：`media/.../video/MovAudioMuxerNative.kt`、`LosslessMovMuxer.kt`。
- App：`storage/TakeAudioMerge.kt`（MediaStore 新行、失败删除半成品）、
  `service/CaptureServicePreviewListener.kt`（WAV → AAC 追加进原 MP4；
  追加失败时的自动合并兜底）、`storage/TakeAudioAppend.kt`（16/24bit WAV
  解析，24→16bit 舍入转换）、`gallery/MediaGrid.kt` 与
  `gallery/MediaInspector.kt`（原声合成入口）、`gallery/MediaCatalogScreen.kt`
  （合成对话框）。

### 9.2 为什么不在录制过程中直接生成 MOV

不是技术上做不到，而是在当前架构下成本与风险显著更高：

1. **Android 平台 muxer 不支持 MOV + PCM**。现有实时路线固定写 MP4：
   `MuxerActor` 使用 `AndroidMediaMuxerSink` 的 `MUXER_OUTPUT_MPEG_4`；
   高速/内嵌音频路线使用 `MediaRecorder` 的 `MPEG_4`。要实时写 MOV，只能
   新开一条原生录制通道（类似 xiaomi15U-V），不能复用平台 muxer。
2. **音视频目前是刻意解耦的**。视频走 MediaCodec/MediaRecorder，音频走独立
   AAudio → WAV。音频失败、丢帧或漂移不会拖垮视频；视频失败时 WAV 仍在，
   仍可抢救。实时 MOV 会把两路绑死在一个 muxer 里，失去这种容错。
3. **现有 MP4 后处理与恢复能力是围绕 MP4 建的**：崩溃后 moov 重建
   （`Mp4MoovRebuilder`）、Main10/HLG 信令补丁（`Mp4MdcvPatch`）、项目帧率
   时间轴（`ProjectMp4Timing`）、运动 camm 与 AAC sidecar 追加
   （`Mp4CammAppender`、`Mp4AudioAppender`），以及代理、传输、相册、
   MediaStore 校验。改成 MOV 需要为这些能力再维护一套等价实现。
4. **移植的 MOV muxer 目前是离线重封装器**。它在 `close()` 时写 `moov` 并
   回填 `mdat` 大小；实时录制还缺 B 帧 `ctts`（当前 `stts` 假设 cts 单调）、
   Annex-B 路径的 10-bit hvcC、录制中断后的 MOV 恢复，以及与暂停续录、
   USB 直录、高速路线的统一。
5. **产品取舍**。WAV 旁车 + 录后合并把复杂度和风险留在非关键路径：原视频与
   WAV 始终保留，合并失败可重来，代价只是多一份视频体积。实时 MOV 省掉这次
   拷贝，却把复杂度压进最关键的录制路径。

### 9.3 若将来做实时 MOV

需要作为独立录制通道立项，至少补齐：

- `ctts` 与非单调 PTS 支持；
- 从 `csd-*` 读取真实 profile/bit depth（10-bit、LOG/HLG）；
- 录制中断恢复（扫描 `ftyp`/`mdat`、重建 `moov`）；
- 与 `MediaRecorder` 高速路线、暂停续录、USB 直录的等价能力；
- 与 MP4 同等的后处理、代理、传输和相册兼容；
- Android 端 MOV `in24` 的播放兼容性验证（Media3/系统播放器并非都支持）。

### 9.4 当前限制与验证状态

- 只能合并 HEVC 视频；H.264 take 会拒绝并记录日志。
- 已支持 WAV PCM 16/24bit；FLAC 旁车不参与合并。
- 原 MP4 的 AAC 来自 24bit WAV 的 16bit 降位（四舍五入）；无损原声仍以
  WAV 为准，相册“原声合成”才生成 `in24` MOV。
- 若 WAV 采集或 AAC 追加失败，原视频保持无声、WAV 保留；自动生成 MOV 兜底，
  手动“原声合成”仍可重试。
- 主机侧已验证编译与单元测试；尚无真机验证 `MediaExtractor` 的 `csd-0`
  形态、10-bit 源、B 帧时间轴，以及 Android 端播放与音画对齐。

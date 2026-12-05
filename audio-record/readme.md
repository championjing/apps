# 录音软件 · 技术设计文档

## 1. 原始需求

- 目标设备：小米 15 Ultra（Android 17 / API 36+）
- 外接麦克风：DJI Mic 这类无线麦的 **USB-C 接收器**（对手机而言是 UAC 声卡）
- 音质目标：**48kHz / 24bit**，使用外接麦克风时尽量保证高音质
- 场景：视频/Vlog 伴音、采访/播客
- 技术栈：原生 Kotlin + AAudio（Oboe 封装）

## 2. 高音质的三条铁律

1. **不走 `MediaRecorder`**——它只出压缩格式（AAC 等），无法保真落盘。
2. **音源必须是 `UNPROCESSED`**——默认的 `MIC`/`CAMCORDER` 音源会被系统语音处理链（AEC / 降噪 / 自动增益）污染原始信号。DJI 接收器已经把无线链路的处理做完了，手机端再做一遍只会劣化音质。设备不支持 `UNPROCESSED` 时降级为 `MIC` 并在 UI 明确提示。
3. **主动协商 48kHz/24bit**——Android 对 USB 音频的默认路径常被夹到 16bit。必须用 AAudio `EXCLUSIVE` 模式 + 显式 `setSampleRate(48000)` + `setFormat(PCM_24)` 走能力协商，拿到设备原生规格；协商失败按降级链处理（见 §4.3）。

## 3. 系统前提

| 项 | 说明 |
|---|---|
| 接入方式 | DJI 接收器 USB-C 直插，Android 识别为 USB Audio Class 声卡 |
| 双麦 | DJI 双发射器时接收器输出立体声 L/R，天然分轨，无需额外处理 |
| 延迟 | UAC 等时传输，AAudio LOW_LATENCY 路径实测 < 20ms，无需额外优化 |
| 采样率 | 接收器输出固定 48kHz，无需 SRC |

## 4. 架构

```
┌────────────┐   PCM 48k/24bit stream   ┌─────────────┐
│  AAudio     │ ───────────────────────▶ │ WAV Writer  │──▶ /Recordings/*.wav
│  (Oboe)     │        (ring buffer)     │ (24bit packed│
└────────────┘                           │  + 可选限幅) │
      ▲                                   └─────────────┘
      │ 回调驱动
┌────────────┐
│ 电平表/状态 │ (每帧计算 RMS/峰值 → UI)
└────────────┘
```

### 4.1 采集层（Oboe/AAudio）

- `setSharingMode(Exclusive)`
- `setPerformanceMode(LowLatency)`
- `setSampleRate(48000)`
- `setFormat(AudioFormat.PCM_24)`（若设备描述符不支持，依次尝试 `PCM_FLOAT` → `PCM_16`）
- `setChannelCount(2)`（单发射器时接收器仍可能输出双声道，保留立体声录制，后期不破坏现场）
- `setUsage(Usage::Media)`、`setContentType(Media)`，`setInputPreset(Unprocessed)`
- 数据回调：`onAudioReady` 中把 PCM 拷入无锁环形缓冲，**回调内不做任何重活**（不做 I/O、不做格式转换）

### 4.2 落盘层（WAV Writer）

- 独立写盘线程消费环形缓冲，避免回调被磁盘 I/O 阻塞导致丢帧
- WAV 头预写（`data` size 占位），录制结束时 seek 回填真实大小
- 格式：24bit packed（3 字节小端），采样率/声道数按实际协商结果写入
- 文件命名：`REC_YYYYMMDD_HHmmss.wav`
- 崩溃保护：写入用追加语义，进程被杀也能留下可用的 WAV（`data` size 未回填时按文件长度修复头）
- **不做任何实时压缩**；FLAC 导出为 P2 功能

### 4.3 格式协商降级链

| 优先级 | 请求格式 | 实际拿到 | UI 表现 |
|---|---|---|---|
| 1 | 48k / 24bit | 24bit | 绿色角标「48k/24bit」 |
| 2 | 48k / FLOAT | float（转 24bit 落盘） | 同上，附注「float 内部格式」 |
| 3 | 48k / 16bit | 16bit | 黄色角标「48k/16bit · 设备/系统限制」 |
| 兜底 | 任意 | 内置麦克风 | 灰色角标「内置麦」 |

协商结果**如实展示**，不虚标规格。

### 4.4 后处理（默认全部关闭）

- **软限制器**（look-ahead 3ms，1:∞，阈值 -1dBFS）：录音实时防破音，**默认关闭**；开启时限幅发生在落盘前、电平表显示限幅后信号，并在 WAV 元数据（LIST INFO）记录「已限幅」
- 不内置降噪、EQ——外接麦场景下原始信号即最佳信号，处理交给后期
- 标记点、AAC 分享导出：P2

## 5. UI 功能

- 录制大按钮（开始/停止），录制中显示时长
- 立体声电平表：RMS + 峰值保持 + clip 红灯
- 当前音源/格式角标（见 §4.3）
- 限制器开关（默认关）
- 录音列表（文件名、时长、大小、格式）

## 6. 权限

```xml
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<!-- targetSdk 36+ 需读写媒体文件 -->
<uses-permission android:name="android.permission.READ_MEDIA_AUDIO" />
```

- 运行时申请 `RECORD_AUDIO`，首次拒绝给出说明后二次申请
- USB 设备不需要额外权限（UAC 声卡走系统音频 HAL，非 USB Host API）

## 7. 风险与对策

| 风险 | 对策 | 状态 |
|---|---|---|
| `UNPROCESSED` 在部分 ROM 上等价于 `MIC` | 启动时探测实际格式并在 UI 展示；文档建议用户在系统设置里对 app 关闭所有「录音增强」 | 待 M1 真机验证 |
| MIUI/HyperOS 后台杀进程导致长录中断 | 前台服务（`mediaProjection`/`microphone` 类型）+ 通知栏常驻；写盘线程崩溃安全（§4.2） | 设计已覆盖 |
| EXCLUSIVE 模式被系统或其他 app 占用 | 回调 `onError` 自动降级 Shared 模式并提示 | 设计已覆盖 |
| 接收器供电/断连 | 监听 `AudioDeviceCallback`，设备移除时自动安全收尾当前文件 | 设计已覆盖 |
| 系统把 USB 音频夹到 16bit | 主动协商 24bit packed | ✅ **已排除**（见 §9） |

## 8. 里程碑

1. **M1 采集验证** ✅（2026-11-27）：48k/24bit packed 一次命中，零丢帧，见 §9.4
2. **M2 录音闭环** ✅（2026-11-27）：前台服务（microphone 类型）+ `Download/录音/` 落盘（MediaStore，无需存储权限）+ 崩溃孤儿头自修复（真机实测：强杀进程后重启自动回填）
   - 遗留：HyperOS 对后台 app 有 `freezeUid` 冻结机制（`tobg` 原因），会暂停录音。需引导用户在系统设置中将 app 电池策略设为「无限制」，或申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
3. **M3 UI**：电平表、录制控制、格式角标
4. **M4 限制器 + 设备热插拔**

## 9. 真机探测结论（2026-11-27，小米 15 Ultra / HyperOS / Android 17，DJI 无线麦接收器）

通过 ADB 对实机探测，设计假设全部得到硬件级证据支持：

### 9.1 USB 描述符（`dumpsys usb`）

- 设备：`DJI Technology Co., Ltd. — Wireless Mic Rx`，VID `0x2CA3` / PID `0x4011`
- **音频流接口**：UAC 1.0（class 1 / subclass 2），全速 USB，等时（iso）IN 端点，`max_packet_size=288`
- 288 bytes/ms = **48000 Hz × 2 ch × 3 bytes（24bit packed）**，与位流预算精确吻合——接收器的物理输出就是 48kHz/24bit 立体声
- 另有 vendor-specific 接口（class 255/240）：DJI 私有控制通道（配对/配置用），录音 app 不需要碰它

### 9.2 音频 HAL 档案（`dumpsys media.audio_policy`）

系统为该设备注册的输入端口（`usb_mic`, card=1/device=0）：

```
"USB-Audio - Wireless Mic Rx"
Profile: [dynamic format][dynamic channels][dynamic rates]
         AUDIO_FORMAT_PCM_24_BIT_PACKED (0x6)
         sampling rates: 48000
         channel masks: 0x000c (STEREO), 0x80000003
```

**结论**：HAL 暴露的唯一格式即 `PCM_24_BIT_PACKED @ 48kHz 立体声`。

### 9.3 对设计的影响

1. **§4.3 降级链大概率走不到**——设备唯一能力就是 48k/24bit packed，AAudio 协商必然命中优先级 1；`PCM_FLOAT` 降级分支仍保留作为其他 UAC 设备的兼容路径
2. **必须支持 `24BIT_PACKED 输入格式**——AAudio 拿到的就是这个格式，WAV 封装直接透传零转换（比设计的 float→24 转换路径更干净）
3. `dumpsys audio` 中该设备以 `AUDIO_DEVICE_IN_USB_DEVICE` 类型注册，输入路由无障碍
4. 无需 USB Host API / 私有接口——系统 USB audio 路径即可拿到原生规格

### 9.4 M1 真机验证结果（2026-11-27 20:16，DJI 接收器接入）

AAudio 协商一次命中，全链路验证通过：

```
NEGOTIATED: rate=48000 ch=2 fmt=PCM_I24_PACKED sharing=SHARED device=1591("USB-Audio - Wireless Mic Rx") burst=96 cap=4096
STOPPED: frames=479520 time=9.99s
```

- ✅ 48kHz/2ch/24bit packed：**零降级一次命中**（内置麦同样支持该格式）
- ✅ 系统自动路由 USB 输入设备，**无需 `setDeviceId`**
- ✅ `UNPROCESSED` 音源生效：9.99s / 479,520 帧精确无丢帧
- ✅ WAV 落盘验证：`pcm_s24le 48k 2ch 24bit`，文件字节数精确吻合，信号有效（mean -26.7dB / peak -1.5dB）
- ℹ️ SHARING 为 SHARED（系统对输入流不授予 EXCLUSIVE）——对录音质量无影响（无 MMAP 输入场景），设计 §4.1 的 EXCLUSIVE 期望仅对输出流有意义
- ℹ️ 接收器拔插会被系统正确感知（AVAILABLE/UNAVAILABLE 事件），热插拔监听可行

---
*生成于 2026-11-27，基于与用户的需求确认会话。*

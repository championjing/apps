package com.xuanyuan.xiaomi15u

/**
 * 录制档位、成片方向与显示信息的唯一配置源（Activity 与 RecordingService 同进程共享）。
 *
 * 现行定案（spec §14.8 / §14.10，2026-11-28 19:2x 真机证伪后收敛）：
 * - 编码帧恒为横向满幅、内容已正立；视频轨 `tkhd` 写单位阵（rot=0），不旋转。
 * - 成片比例 = 编码帧比例：FULL 4:3 (1600×1200) / CROP 16:9 (1920×1080)。
 * - 不再用 `rotationHint(SENSOR_ORIENTATION - displayRotation)`：`displayRotation`
 *   是系统 UI 方向，与机身物理朝向无关，v1 据此算出 180/270 导致成片倒立。
 * - 不再提供角度 / 尺寸注入开关：真机已验证 Camera HAL 拒绝竖版输出流。
 *
 * 「竖握成片正立 3:4 / 横握 4:3、零裁切」在本机 Camera2 直出链路上不成立：
 * - 离线四格候选（§14.9）：现有横向 4:3 编码帧写任何 tkhd 矩阵都得不到
 *   「正立 + 竖向 3:4」（0° 正立但横向，90/270 竖向但侧躺，180 倒立）。
 * - 真机实证（§14.10，端口 40385）：`availableStreamConfigurations` 只列横版尺寸
 *   （W≥H）；`availableRotateAndCropModes=[0]`（仅 NONE）；`c2.qti.hevc.encoder`
 *   虽有 `can-swap-width-height=true` 且能 configure 1200×1600，但 Camera 会话被 HAL 拒绝：
 *   `CamX CheckValidStreamConfig() Invalid ... format: 34 (1200 x 1600)` →
 *   `configure FAILED ret:-22` → `capture session configure failed`，产物 0 字节。
 * - 结论：Camera 侧尺寸必须取自列表内横版尺寸。要竖版 3:4 只能改架构
 *   （GL / SurfaceTexture 中转做像素级旋转烘焙），本版未实现。
 *
 * `tkhd` 宽高写编码帧尺寸：已验证 ffmpeg `-display_rotation 90` 生成的标准竖拍
 * 文件同样写编码尺寸（320×240）而非交换后的显示尺寸；§14.8 里「宽高未按规范
 * 交换」是误判，已撤回。
 *
 * | 档位 | 编码帧 = 成片 | 取景框（竖 / 横） |
 * |---|---|---|
 * | FULL 满幅 | 1600×1200 (4:3) | 3:4 / 4:3 |
 * | CROP 16:9 | 1920×1080 (16:9) | 9:16 / 16:9 |
 *
 * 取景框比例随握持方向联动，预览 transform 保持 §14.7 定稿（等比缩放、不旋转）；
 * 取景框只是构图参考，不代表编码帧 / 成片比例。
 */
object CaptureProfile {

    enum class Tier(
        val width: Int,
        val height: Int,
        val bitrate: Int,
        val spec: String,
    ) {
        /** 4:3 满幅（Open Gate，零裁切），1600×1200 / ≈18.5Mbps，L4.0。真机探测已确认支持。 */
        FULL(1600, 1200, 18_500_000, "1600×1200·HEVC·18.5M"),
        /** 16:9 裁切，1080p30 / 20Mbps（M1 已验证档）。 */
        CROP(1920, 1080, 20_000_000, "1080p30·HEVC·20M"),
    }

    /** 当前档位。仅待机可切；录制开始即锁定，整段不变。 */
    @Volatile
    var tier: Tier = Tier.FULL

    /** 当前是否竖屏（由 Activity.onConfigurationChanged 更新）。 */
    @Volatile
    var portrait: Boolean = true

    /**
     * 录制角度恒为 0：编码帧内容已正立，视频轨 `tkhd` 写单位阵（spec §14.8 定案）。
     * 真机已证伪「方向化编码帧尺寸」：Camera HAL 只接受列表内横版尺寸，
     * 1200×1600 竖版 IMPLEMENTATION_DEFINED 流会被 CheckValidStreamConfig() 拒绝（见 §14.10）。
     * 不再提供任何外部角度 / 尺寸注入入口，避免产出错帧或 0 字节文件。
     */
    const val ROTATION_DEG = 0

    /** 本次编码帧宽 / 高，恒等于档位尺寸（HAL 只接受列表内横版尺寸）。 */
    val encodeWidth: Int get() = tier.width
    val encodeHeight: Int get() = tier.height

    /** 最简整数比：1600×1200 → 4:3、1200×1600 → 3:4、1920×1080 → 16:9。 */
    fun ratioLabel(w: Int, h: Int): String {
        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        val g = gcd(w, h)
        return "${w / g}:${h / g}"
    }

    /** 成片显示比例：当前无矩阵，等于编码帧比例。用于角标 / 通知 / 顶部按钮。 */
    val displayRatio: String
        get() = ratioLabel(encodeWidth, encodeHeight)

    /** 成片显示尺寸（当前 = 编码帧尺寸）。 */
    val displayDims: String
        get() = "${encodeWidth}×${encodeHeight}"

    /** 取景框宽高比：随方向联动，仅用于构图预览，不等于编码帧比例。 */
    val viewfinderRatio: Pair<Int, Int>
        get() = when (tier) {
            Tier.FULL -> if (portrait) 3 to 4 else 4 to 3
            Tier.CROP -> if (portrait) 9 to 16 else 16 to 9
        }

    /** 角标文案：成片比例 + 母带规格 + 音频协商结果。 */
    fun badge(audioInfo: String, mic: String): String {
        val m = Regex("OK (\\d+)Hz (\\d+)ch (\\S+)").find(audioInfo)
        if (!audioInfo.startsWith("OK") || m == null) return "成片$displayRatio · ${tier.spec}"
        val fmt = m.groupValues[3].removePrefix("PCM_")
        val k = (m.groupValues[1].toIntOrNull() ?: 48000) / 1000
        val bits = when {
            fmt.contains("I24") -> "24bit"
            fmt.contains("FLOAT") -> "float"
            else -> "16bit"
        }
        return "成片$displayRatio · ${tier.spec} / ${k}k/$bits·${m.groupValues[2]}ch·$mic"
    }

    /** 待机切档位（录制中由 UI 拦截）。 */
    fun toggleTier(): Tier {
        tier = if (tier == Tier.FULL) Tier.CROP else Tier.FULL
        return tier
    }
}

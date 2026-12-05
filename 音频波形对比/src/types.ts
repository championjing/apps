/** 一层峰值数据：把样本按 binSize 分桶，每桶记录最小值与最大值 */
export interface PeakLevel {
  binSize: number
  min: Float32Array
  max: Float32Array
}

export interface WaveTrack {
  id: string
  name: string
  size: number
  color: string
  duration: number
  sampleRate: number
  channels: number
  levels: PeakLevel[]
  /** 整条音轨的绝对峰值，用于「独立归一化」 */
  peak: number
  visible: boolean
  /** 时间偏移（秒）。正值表示波形右移 */
  offset: number
  /** 声音开始时间（该轨自己的时间轴，秒）：自动检测或手动打点 */
  anchor: number
  /** 起点是否由用户手动指定，决定「重测起点」要不要覆盖 */
  anchorManual: boolean
  /** 用于同步播放的 blob URL */
  url: string
  status: 'parsing' | 'ready' | 'error'
  error?: string
}

export interface ViewRange {
  start: number
  end: number
}

export type DisplayMode = 'overlay' | 'stacked'

/** 打分的单项维度：分数 + 在总分里的权重 */
export interface ScoreDimension {
  key: string
  label: string
  score: number
  weight: number
}

/** 从 PCM 里算出的原始指标 */
export interface AudioMetrics {
  /** 绝对峰值（dBFS） */
  peakDb: number
  /** 整轨平均响度，混音到单声道后的 RMS（dBFS） */
  rmsDb: number
  /** 动态范围：峰值 - 平均响度（dB） */
  crestDb: number
  /** 底噪估计：有声窗口里 RMS 的 5% 分位（dBFS） */
  noiseFloorDb: number
  /** 静音窗口占比（0~1），相对峰值下降 45 dB 视为静音 */
  silenceRatio: number
  /** 削波样本总时长（秒） */
  clippedSeconds: number
  /** 削波样本占比（0~1） */
  clipRatio: number
  /** 直流偏移（各声道绝对值最大者） */
  dcOffset: number
  /** 左右声道 RMS 差（dB）；单声道为 null */
  balanceDb: number | null
}

/** 从平均频谱里算出的质感指标 */
export interface TextureMetrics {
  /** 频谱质心（Hz），映射成明亮度 */
  centroidHz: number
  /** <120Hz 能量占比：隆隆声/手持晃动 */
  lowRatio: number
  /** 200~500Hz 能量占比：过多则浑浊、鼻音重 */
  mudRatio: number
  /** 2~5kHz 能量占比：临场感/清晰度 */
  presenceRatio: number
  /** 5~9kHz 能量占比：过多则齿音刺耳 */
  sibilanceRatio: number
  /** >10kHz 能量占比：空气感 */
  airRatio: number
  /** 谱平坦度（0~1）：低=谐波丰富，高=噪声感重 */
  flatness: number
  /** 左右声道相关系数（-1~1）；单声道为 null。过低说明反相或过宽混响 */
  stereoCorr: number | null
}

/** 一条音轨的完整打分结果（技术健康度 + 听感质感） */
export interface AudioScore {
  /** 技术分：加权总分（0~100） */
  total: number
  /** 技术分评价：优秀 / 良好 / 一般 / 待改进 */
  grade: string
  dimensions: ScoreDimension[]
  metrics: AudioMetrics
  /** 技术维度改进建议 */
  tips: string[]
  /** 质感分：加权总分（0~100） */
  textureTotal: number
  textureGrade: string
  textureDimensions: ScoreDimension[]
  textureMetrics: TextureMetrics
  /** 质感维度改进建议 */
  textureTips: string[]
}

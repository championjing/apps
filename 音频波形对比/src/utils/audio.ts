import type { PeakLevel } from '../types'

/** 短音频保留逐样本精度（可放大到毫秒级），长音频从 64 样本/桶起步以控制内存 */
const RAW_LIMIT = 20_000_000
const COARSE_BIN = 64
const AGG = 4

let sharedCtx: AudioContext | null = null

function getContext(): AudioContext {
  if (!sharedCtx) {
    const Ctor = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext
    sharedCtx = new Ctor()
  }
  return sharedCtx
}

/**
 * 直接用 Web Audio 解封装视频容器并解码其中的音轨。
 * Chrome / Edge / Safari 支持 MP4(H.264+AAC)、MOV、WebM(Opus/Vorbis)、M4A、MP3、WAV 等。
 */
export async function decodeAudioFile(file: File): Promise<AudioBuffer> {
  const data = await file.arrayBuffer()
  const ctx = getContext()
  try {
    return await ctx.decodeAudioData(data)
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err)
    throw new Error(
      `浏览器无法解码该文件的音轨（${detail}）。常见原因：容器或音频编码不受支持（如 MKV / AVI / FLAC / 部分 HEVC 封装）。建议换成 H.264 + AAC 的 MP4、MOV、WebM，或直接拖入 MP3 / WAV / M4A。`
    )
  }
}

export interface WaveData {
  levels: PeakLevel[]
  peak: number
}

/**
 * 多声道混合成单声道后，构建多分辨率 min/max 峰值金字塔。
 * 只保留峰值数据，不持有 AudioBuffer —— 解码出的 PCM 会在函数返回后被 GC 回收，
 * 因此长时间视频也不会持续占用几百 MB 内存。
 */
export function buildWaveData(buffer: AudioBuffer): WaveData {
  const length = buffer.length
  const channelCount = buffer.numberOfChannels
  const channels: Float32Array[] = []
  for (let c = 0; c < channelCount; c++) channels.push(buffer.getChannelData(c))

  const levels: PeakLevel[] = []

  if (length <= RAW_LIMIT) {
    const mono = new Float32Array(length)
    for (let i = 0; i < length; i++) {
      let sum = 0
      for (let c = 0; c < channelCount; c++) sum += channels[c][i]
      mono[i] = sum / channelCount
    }
    // 同一份数组被 min / max 复用，不额外占用内存
    levels.push({ binSize: 1, min: mono, max: mono })
  } else {
    const count = Math.ceil(length / COARSE_BIN)
    const min = new Float32Array(count)
    const max = new Float32Array(count)
    for (let b = 0; b < count; b++) {
      const start = b * COARSE_BIN
      const end = Math.min(length, start + COARSE_BIN)
      let lo = 1
      let hi = -1
      for (let i = start; i < end; i++) {
        let sum = 0
        for (let c = 0; c < channelCount; c++) sum += channels[c][i]
        const v = sum / channelCount
        if (v < lo) lo = v
        if (v > hi) hi = v
      }
      min[b] = lo
      max[b] = hi
    }
    levels.push({ binSize: COARSE_BIN, min, max })
  }

  while (levels[levels.length - 1].min.length > 1) {
    const prev = levels[levels.length - 1]
    const n = Math.ceil(prev.min.length / AGG)
    const min = new Float32Array(n)
    const max = new Float32Array(n)
    for (let b = 0; b < n; b++) {
      const start = b * AGG
      const end = Math.min(prev.min.length, start + AGG)
      let lo = 1
      let hi = -1
      for (let i = start; i < end; i++) {
        if (prev.min[i] < lo) lo = prev.min[i]
        if (prev.max[i] > hi) hi = prev.max[i]
      }
      min[b] = lo
      max[b] = hi
    }
    levels.push({ binSize: prev.binSize * AGG, min, max })
  }

  let peak = 0
  const base = levels[0]
  for (let i = 0; i < base.min.length; i++) {
    const a = Math.abs(base.min[i])
    const b = Math.abs(base.max[i])
    if (a > peak) peak = a
    if (b > peak) peak = b
  }

  return { levels, peak: peak > 0 ? peak : 1 }
}

/** 根据当前屏幕每像素覆盖的样本数，选一个不过度丢精度、又不至于逐桶扫描的层 */
export function pickLevel(levels: PeakLevel[], samplesPerPixel: number): PeakLevel {
  let chosen = levels[0]
  for (let i = 1; i < levels.length; i++) {
    if (levels[i].binSize <= samplesPerPixel) chosen = levels[i]
    else break
  }
  return chosen
}

/** 取 [sampleStart, sampleEnd) 区间内的振幅极值；越界部分按静音处理 */
export function rangeMinMax(
  levels: PeakLevel[],
  samplesPerPixel: number,
  sampleStart: number,
  sampleEnd: number
): [number, number] {
  const level = pickLevel(levels, samplesPerPixel)
  const bin = level.binSize
  const total = level.min.length * bin
  if (sampleEnd <= 0 || sampleStart >= total) return [0, 0]

  const i0 = Math.max(0, Math.min(Math.floor(sampleStart / bin), level.min.length - 1))
  const i1 = Math.max(i0 + 1, Math.min(Math.ceil(sampleEnd / bin), level.min.length))
  let lo = 1
  let hi = -1
  for (let i = i0; i < i1; i++) {
    if (level.min[i] < lo) lo = level.min[i]
    if (level.max[i] > hi) hi = level.max[i]
  }
  return lo > hi ? [0, 0] : [lo, hi]
}

/**
 * 找第一段「持续有声音」的位置，作为该轨的声音起点。
 * 20ms 窗口 + 25% 命中率的滞回判断，避免单个爆点或底噪把起点误判到 0。
 * ratio 是相对整轨峰值的阈值比例。
 */
export function detectSoundStart(
  levels: PeakLevel[],
  sampleRate: number,
  duration: number,
  peak: number,
  ratio = 0.06
): number {
  if (!levels.length) return 0

  // 选桶宽约 3ms 的一层，兼顾定位精度和扫描量
  const desired = sampleRate * 0.003
  let level = levels[0]
  for (const candidate of levels) {
    if (candidate.binSize <= desired) level = candidate
    else break
  }

  const bin = level.binSize
  const count = level.min.length
  const windowBins = Math.max(2, Math.round((sampleRate * 0.02) / bin))
  const hop = Math.max(1, Math.floor(windowBins / 4))
  const needed = Math.max(1, Math.ceil(windowBins * 0.25))
  const threshold = Math.max(1e-4, peak * ratio)

  for (let i = 0; i < count; i += hop) {
    const end = Math.min(count, i + windowBins)
    let hits = 0
    for (let j = i; j < end; j++) {
      if (level.max[j] > threshold || level.min[j] < -threshold) hits++
    }
    if (hits >= needed) return Math.min(duration, (i * bin) / sampleRate)
  }
  return 0
}

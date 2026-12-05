import type { TextureMetrics } from '../types'

/**
 * 声音质感分析：分帧 FFT → 平均频谱 → 频带能量占比 / 质心 / 平坦度。
 *
 * 口播场景的参考区间（可再按实际素材校准）：
 * - 质心 1000~2200 Hz 算自然；偏低发闷，偏高发刺
 * - 200-500Hz 堆积 → 浑浊、鼻音重（手机内敛麦的典型问题）
 * - 2-5kHz 是清晰度/临场感频段
 * - 5-9kHz 过多 → 齿音刺耳
 * - >10kHz 是空气感，太少发闷、太多有嘶声
 */

const FFT_SIZE = 2048
const FFT_HOP = FFT_SIZE / 2
/** 全轨均匀抽样的帧数上限：长视频也不会把 FFT 跑成分钟级 */
const MAX_FRAMES = 600
/** 低于整轨峰值这么多 dB 的帧视为静音，不参与频谱统计 */
const SILENCE_DROP_DB = 45
/** 统计频谱时忽略 40Hz 以下，避开直流泄漏 */
const BAND_LO_HZ = 40

/** 预生成 Hann 窗 */
const HANN = (() => {
  const w = new Float32Array(FFT_SIZE)
  for (let i = 0; i < FFT_SIZE; i++) {
    w[i] = 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / (FFT_SIZE - 1))
  }
  return w
})()

/** 原地 radix-2 FFT（Cooley-Tukey，位反转 + 蝶形） */
function fft(re: Float32Array, im: Float32Array): void {
  const n = re.length
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1
    for (; j & bit; bit >>= 1) j ^= bit
    j ^= bit
    if (i < j) {
      const tr = re[i]; re[i] = re[j]; re[j] = tr
      const ti = im[i]; im[i] = im[j]; im[j] = ti
    }
  }
  for (let len = 2; len <= n; len <<= 1) {
    const ang = (-2 * Math.PI) / len
    const stepRe = Math.cos(ang)
    const stepIm = Math.sin(ang)
    const half = len >> 1
    for (let i = 0; i < n; i += len) {
      let curRe = 1
      let curIm = 0
      for (let j = 0; j < half; j++) {
        const aRe = re[i + j]
        const aIm = im[i + j]
        const bRe = re[i + j + half] * curRe - im[i + j + half] * curIm
        const bIm = re[i + j + half] * curIm + im[i + j + half] * curRe
        re[i + j] = aRe + bRe
        im[i + j] = aIm + bIm
        re[i + j + half] = aRe - bRe
        im[i + j + half] = aIm - bIm
        const nextRe = curRe * stepRe - curIm * stepIm
        curIm = curRe * stepIm + curIm * stepRe
        curRe = nextRe
      }
    }
  }
}

const clamp01 = (v: number) => Math.max(0, Math.min(1, v))

export interface TextureAnalysis {
  metrics: TextureMetrics
}

/**
 * 做质感分析。PCM 已由上游解码好（与指标分析共用一次解码）；
 * peakDb 用来跳过静音帧；数据只用稀疏抽帧，全程不构建完整的单声道数组，长视频内存也很省。
 */
export function analyzeTexture(buffer: AudioBuffer, peakDb: number): TextureAnalysis {
  const channels = buffer.numberOfChannels
  const data: Float32Array[] = []
  for (let c = 0; c < channels; c++) data.push(buffer.getChannelData(c))

  const length = buffer.length
  const sampleRate = buffer.sampleRate
  const silenceLine = peakDb - SILENCE_DROP_DB

  const totalFrames = Math.max(0, Math.floor((length - FFT_SIZE) / FFT_HOP) + 1)
  if (totalFrames < 2) {
    return { metrics: emptyMetrics(channels) }
  }
  const stride = Math.max(1, Math.floor(totalFrames / MAX_FRAMES))

  const re = new Float32Array(FFT_SIZE)
  const im = new Float32Array(FFT_SIZE)
  const binCount = FFT_SIZE / 2 + 1
  const power = new Float64Array(binCount)

  // 立体声相关：按帧能量加权累计
  let corrSum = 0
  let corrWeight = 0
  let usedFrames = 0

  for (let f = 0; f < totalFrames; f += stride) {
    const start = f * FFT_HOP
    let frameSq = 0
    for (let i = 0; i < FFT_SIZE; i++) {
      let mix = 0
      for (let c = 0; c < channels; c++) mix += data[c][start + i]
      mix /= channels
      frameSq += mix * mix
      re[i] = mix * HANN[i]
      im[i] = 0
    }
    const frameRmsDb = 20 * Math.log10(Math.sqrt(frameSq / FFT_SIZE) + 1e-10)
    if (frameRmsDb < silenceLine) continue

    // 帧能量加权的左右声道相关系数
    if (channels >= 2) {
      let lr = 0
      let l2 = 0
      let r2 = 0
      for (let i = 0; i < FFT_SIZE; i++) {
        const l = data[0][start + i]
        const r = data[1][start + i]
        lr += l * r
        l2 += l * l
        r2 += r * r
      }
      const w = l2 + r2
      if (w > 0 && l2 > 0 && r2 > 0) {
        corrSum += (lr / Math.sqrt(l2 * r2)) * w
        corrWeight += w
      }
    }

    fft(re, im)
    for (let k = 0; k < binCount; k++) {
      power[k] += re[k] * re[k] + im[k] * im[k]
    }
    usedFrames++
  }

  if (!usedFrames) {
    return { metrics: emptyMetrics(channels) }
  }
  for (let k = 0; k < binCount; k++) power[k] /= usedFrames

  const binHz = sampleRate / FFT_SIZE
  const nyquist = sampleRate / 2
  const kStart = Math.max(1, Math.floor(BAND_LO_HZ / binHz))
  const kEnd = Math.min(binCount - 1, Math.floor(nyquist / binHz))

  let total = 0
  let centroidNum = 0
  let logSum = 0
  let arithSum = 0
  let flatCount = 0
  for (let k = kStart; k <= kEnd; k++) {
    const p = power[k]
    total += p
    centroidNum += k * binHz * p
    const v = p + 1e-12
    logSum += Math.log(v)
    arithSum += v
    flatCount++
  }
  if (total <= 0) {
    return { metrics: emptyMetrics(channels) }
  }

  const centroidHz = centroidNum / total
  const flatness = flatCount
    ? Math.exp(logSum / flatCount) / (arithSum / flatCount)
    : 0

  const bandRatio = (loHz: number, hiHz: number): number => {
    const k0 = Math.max(kStart, Math.floor(loHz / binHz))
    const k1 = Math.min(kEnd, Math.ceil(hiHz / binHz))
    let sum = 0
    for (let k = k0; k <= k1; k++) sum += power[k]
    return sum / total
  }

  const metrics: TextureMetrics = {
    centroidHz,
    lowRatio: bandRatio(0, 120),
    mudRatio: bandRatio(200, 500),
    presenceRatio: bandRatio(2000, 5000),
    sibilanceRatio: bandRatio(5000, 9000),
    airRatio: bandRatio(10000, nyquist),
    flatness: clamp01(flatness),
    stereoCorr:
      channels >= 2 && corrWeight > 0 ? corrSum / corrWeight : null,
  }

  return { metrics }
}

function emptyMetrics(channels: number): TextureMetrics {
  return {
    centroidHz: 0,
    lowRatio: 0,
    mudRatio: 0,
    presenceRatio: 0,
    sibilanceRatio: 0,
    airRatio: 0,
    flatness: 0,
    stereoCorr: channels >= 2 ? 1 : null,
  }
}

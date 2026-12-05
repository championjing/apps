import type { AudioMetrics, AudioScore, ScoreDimension, TextureMetrics } from '../types'
import { decodeAudioFile } from './audio'
import { analyzeTexture } from './spectrum'

/** 分析窗口 100ms：足够平滑，也能反映口播的停顿节奏 */
const WIN_SEC = 0.1
/** 单样本判定削波的阈值 */
const CLIP_THRESHOLD = 0.99
/** dBFS 显示下限，纯静音统一记成 -100 */
const DB_FLOOR = -100
/** 相对整轨峰值下降这么多 dB 的窗口视为静音 */
const SILENCE_DROP_DB = 45
/** 底噪高过这个值认为有可闻的持续噪声 */
const HISS_DB = -45

function toDb(value: number): number {
  return value > 0 ? Math.max(DB_FLOOR, 20 * Math.log10(value)) : DB_FLOOR
}

const clamp100 = (v: number) => Math.max(0, Math.min(100, v))

function percentile(sortedAsc: number[], p: number): number {
  if (!sortedAsc.length) return DB_FLOOR
  const idx = Math.min(sortedAsc.length - 1, Math.max(0, Math.floor(p * sortedAsc.length)))
  return sortedAsc[idx]
}

export function fmtDb(v: number): string {
  return v <= DB_FLOOR + 0.5 ? '-∞' : v.toFixed(1)
}

export function fmtPct(ratio: number): string {
  return `${(ratio * 100).toFixed(1)}%`
}

export function fmtSeconds(seconds: number): string {
  if (seconds < 0.005) return '0'
  if (seconds < 1) return `${Math.round(seconds * 1000)}ms`
  return `${seconds.toFixed(1)}s`
}

/**
 * 逐样本统计指标。PCM 由上游解码好传入（与频谱分析共用一次解码），
 * AudioBuffer 只在函数内存活，返回后被 GC 回收，不会长期占内存。
 */
function analyzePcm(buffer: AudioBuffer): AudioMetrics {
  const channels = buffer.numberOfChannels
  const data: Float32Array[] = []
  for (let c = 0; c < channels; c++) data.push(buffer.getChannelData(c))

  const length = buffer.length
  const sampleRate = buffer.sampleRate

  const winSize = Math.max(1, Math.round(sampleRate * WIN_SEC))
  const winCount = Math.max(1, Math.ceil(length / winSize))
  const winSq = new Float64Array(winCount)
  const winLen = new Int32Array(winCount)

  let sumSq = 0
  let peak = 0
  let clippedSamples = 0
  let dcPeak = 0
  const dc = new Float64Array(channels)
  const chSq = new Float64Array(channels)

  for (let i = 0; i < length; i++) {
    let mix = 0
    let anyClip = false
    for (let c = 0; c < channels; c++) {
      const v = data[c][i]
      mix += v
      dc[c] += v
      chSq[c] += v * v
      const a = v < 0 ? -v : v
      if (a > peak) peak = a
      if (a >= CLIP_THRESHOLD) anyClip = true
    }
    const m = mix / channels
    sumSq += m * m
    const w = (i / winSize) | 0
    winSq[w] += m * m
    winLen[w]++
    if (anyClip) clippedSamples++
  }

  for (let c = 0; c < channels; c++) {
    dcPeak = Math.max(dcPeak, Math.abs(dc[c] / Math.max(1, length)))
  }

  const peakDb = toDb(peak)
  const rmsDb = toDb(Math.sqrt(sumSq / Math.max(1, length)))

  const wdb: number[] = new Array(winCount)
  let silentWindows = 0
  const silenceLine = peakDb - SILENCE_DROP_DB
  for (let w = 0; w < winCount; w++) {
    const db = toDb(Math.sqrt(winSq[w] / Math.max(1, winLen[w])))
    wdb[w] = db
    if (db < silenceLine) silentWindows++
  }

  // 底噪只在「有声窗口」里取分位，否则开头结尾的大段静音会把它拉到 -100
  const sorted = wdb.slice().sort((a, b) => a - b)
  const loudWindows = sorted.filter((v) => v > silenceLine)
  const noiseFloorDb = percentile(loudWindows, 0.05)

  let balanceDb: number | null = null
  if (channels >= 2) {
    const left = toDb(Math.sqrt(chSq[0] / Math.max(1, length)))
    const right = toDb(Math.sqrt(chSq[1] / Math.max(1, length)))
    balanceDb = Math.abs(left - right)
  }

  return {
    peakDb,
    rmsDb,
    crestDb: peakDb - rmsDb,
    noiseFloorDb,
    silenceRatio: silentWindows / winCount,
    clippedSeconds: clippedSamples / sampleRate,
    clipRatio: clippedSamples / Math.max(1, length),
    dcOffset: dcPeak,
    balanceDb,
  }
}

/** 响度：口播类视频常见目标在 -16 dBFS 上下，-20 ~ -10 之间都算健康 */
function loudnessScore(rmsDb: number): number {
  if (rmsDb >= -20 && rmsDb <= -10) return 100
  if (rmsDb < -20) return clamp100(100 - (-20 - rmsDb) * 5)
  return clamp100(100 - (rmsDb + 10) * 9)
}

/** 过载：削波越久扣得越多；峰值贴满量程也算一次风险提示 */
function clippingScore(metrics: AudioMetrics): number {
  let score = 100
  score -= metrics.clippedSeconds * 12
  score -= metrics.clipRatio * 800
  if (metrics.peakDb > -0.2 && metrics.clippedSeconds < 0.005) score -= 5
  return clamp100(score)
}

/** 动态与底噪：动态范围、底噪水平、静音占比三者加权 */
function dynamicScore(metrics: AudioMetrics): number {
  const crest = metrics.crestDb
  const crestScore =
    crest >= 8 && crest <= 20
      ? 100
      : crest < 8
        ? clamp100(100 - (8 - crest) * 7)
        : clamp100(100 - (crest - 20) * 4)

  const nf = metrics.noiseFloorDb
  const noiseScore = nf <= HISS_DB ? 100 : clamp100(100 - (nf - HISS_DB) * 4)

  const r = metrics.silenceRatio
  const silenceScore =
    r <= 0.5
      ? r >= 0.03
        ? 100
        : clamp100(100 - (0.03 - r) * 200)
      : clamp100(100 - (r - 0.5) * 120)

  return clamp100(crestScore * 0.4 + noiseScore * 0.35 + silenceScore * 0.25)
}

function dcScore(dcOffset: number): number {
  return clamp100(100 - dcOffset * 4000)
}

function balanceScore(diffDb: number | null): number | null {
  if (diffDb === null) return null
  return diffDb <= 1 ? 100 : clamp100(100 - (diffDb - 1) * 8)
}

function buildTips(metrics: AudioMetrics): string[] {
  const tips: string[] = []
  if (metrics.rmsDb < -20) {
    tips.push(`平均响度 ${fmtDb(metrics.rmsDb)} dBFS 偏低，观众要调大音量才听得清，口播类视频建议做到 -16 dBFS 上下`)
  } else if (metrics.rmsDb > -10) {
    tips.push(`平均响度 ${fmtDb(metrics.rmsDb)} dBFS 偏高，长时间听容易累，建议整体降 3~6 dB`)
  }
  if (metrics.clippedSeconds >= 0.005) {
    tips.push(`检测到约 ${fmtSeconds(metrics.clippedSeconds)} 削波（占 ${fmtPct(metrics.clipRatio)}），波形顶部被削平会带来破音，建议降低增益或加限制器`)
  } else if (metrics.peakDb > -0.2) {
    tips.push(`峰值 ${fmtDb(metrics.peakDb)} dBFS 贴满量程，虽然还没明显削波，但已没有余量，建议压到 -1 dBFS 左右`)
  }
  if (metrics.crestDb < 8) {
    tips.push(`动态范围只有 ${fmtDb(metrics.crestDb)} dB，声音被压得比较扁，人声容易发闷，可以放宽限制器`)
  } else if (metrics.crestDb > 20) {
    tips.push(`动态范围 ${fmtDb(metrics.crestDb)} dB 偏大，忽大忽小，加一点压缩会更好听`)
  }
  if (metrics.noiseFloorDb > HISS_DB) {
    tips.push(`底噪约 ${fmtDb(metrics.noiseFloorDb)} dBFS，有可闻的持续噪声（嘶声/电流声），可用降噪或高通处理`)
  }
  if (metrics.silenceRatio > 0.5) {
    tips.push(`静音占 ${fmtPct(metrics.silenceRatio)}，开头结尾或中间空段较多，建议先裁剪再发布`)
  }
  if (metrics.dcOffset > 0.002) {
    tips.push(`存在直流偏移 ${metrics.dcOffset.toFixed(4)}，波形整体偏一边，加一个 20Hz 高通即可去掉`)
  }
  if (metrics.balanceDb !== null && metrics.balanceDb > 2) {
    tips.push(`左右声道响度相差 ${fmtDb(metrics.balanceDb)} dB，一边明显偏轻，检查是否单边增益不一致`)
  }
  return tips
}

function gradeOf(total: number): string {
  if (total >= 88) return '优秀'
  if (total >= 72) return '良好'
  if (total >= 55) return '一般'
  return '待改进'
}

/* ---------- 质感分：频谱形状 ---------- */

/** 明亮度：频谱质心。口播 1000~2200Hz 自然，偏低发闷，偏高发刺 */
function brightnessScore(centroidHz: number): number {
  if (centroidHz >= 1000 && centroidHz <= 2200) return 100
  if (centroidHz < 1000) return clamp100(100 - (1000 - centroidHz) * 0.1)
  return clamp100(100 - (centroidHz - 2200) * 0.08)
}

/** 清晰度：2-5kHz 临场感频段的能量占比 */
function clarityScore(presenceRatio: number): number {
  if (presenceRatio >= 0.05 && presenceRatio <= 0.25) return 100
  if (presenceRatio < 0.05) return clamp100(100 - (0.05 - presenceRatio) * 600)
  return clamp100(100 - (presenceRatio - 0.25) * 400)
}

/** 频谱均衡：低中频堆积（浑浊）+ 120Hz 以下隆隆声 */
function balanceSpectrumScore(metrics: TextureMetrics): number {
  const mud = metrics.mudRatio
  const mudScore =
    mud <= 0.3
      ? mud >= 0.08
        ? 100
        : clamp100(100 - (0.08 - mud) * 200)
      : clamp100(100 - (mud - 0.3) * 300)
  const low = metrics.lowRatio
  const rumbleScore = low <= 0.03 ? 100 : clamp100(100 - (low - 0.03) * 600)
  return clamp100(mudScore * 0.65 + rumbleScore * 0.35)
}

/** 噪声质感：谱平坦度（噪声感）+ 齿音 + 高频嘶声 */
function textureNoiseScore(metrics: TextureMetrics): number {
  const flat = metrics.flatness
  const flatScore = flat <= 0.35 ? 100 : clamp100(100 - (flat - 0.35) * 150)

  const sib = metrics.sibilanceRatio
  const sibScore =
    sib <= 0.1
      ? sib >= 0.01
        ? 100
        : clamp100(100 - (0.01 - sib) * 250)
      : clamp100(100 - (sib - 0.1) * 500)

  const air = metrics.airRatio
  const airScore =
    air <= 0.12
      ? air >= 0.005
        ? 100
        : clamp100(100 - (0.005 - air) * 150)
      : clamp100(100 - (air - 0.12) * 250)

  return clamp100(flatScore * 0.5 + sibScore * 0.3 + airScore * 0.2)
}

function fmtHz(hz: number): string {
  return hz >= 1000 ? `${(hz / 1000).toFixed(2)}k` : `${Math.round(hz)}`
}

function buildTextureTips(metrics: TextureMetrics): string[] {
  const tips: string[] = []
  if (metrics.centroidHz > 0 && metrics.centroidHz < 900) {
    tips.push(`频谱质心只有 ${fmtHz(metrics.centroidHz)} Hz，整体偏闷偏暗，常见原因是没做低切或高频衰减：建议高通 80~100Hz，再适当提一点 3~5kHz`)
  } else if (metrics.centroidHz > 2800) {
    tips.push(`频谱质心 ${fmtHz(metrics.centroidHz)} Hz，偏亮偏刺，检查 3~6kHz 是否提升过多，或换离嘴更远/带防喷罩的收音方式`)
  }
  if (metrics.mudRatio > 0.32) {
    tips.push(`200~500Hz 能量占 ${fmtPct(metrics.mudRatio)}，低中频堆积，声音发浑、鼻音重，建议 250~400Hz 衰减 2~4dB`)
  }
  if (metrics.lowRatio > 0.06) {
    tips.push(`120Hz 以下隆隆声占 ${fmtPct(metrics.lowRatio)}，多半是环境低频或手持晃动，加一个 80Hz 高通就能去掉`)
  }
  if (metrics.sibilanceRatio > 0.12) {
    tips.push(`5~9kHz 能量占 ${fmtPct(metrics.sibilanceRatio)}，齿音偏重，念「s/x/c」多的段落会扎耳，可用 de-esser 处理`)
  }
  if (metrics.airRatio < 0.004) {
    tips.push(`10kHz 以上几乎没有空气感，声音发闷发干，确认收音设备没有被低采样或过度低切`)
  } else if (metrics.airRatio > 0.15) {
    tips.push(`10kHz 以上能量占 ${fmtPct(metrics.airRatio)}，嘶声感明显，可用高频搁架衰减 1~2dB`)
  }
  if (metrics.flatness > 0.4) {
    tips.push(`频谱平坦度 ${(metrics.flatness).toFixed(2)} 偏高，谐波结构弱、噪声感重，通常说明底噪大或经过过度压缩`)
  }
  if (metrics.stereoCorr !== null && metrics.stereoCorr < 0.3) {
    tips.push(`左右声道相关系数只有 ${metrics.stereoCorr.toFixed(2)}，可能存在反相或过宽的混响，单声道播放会互相抵消，建议检查声道处理`)
  }
  return tips
}

/** 对一条音轨完整打分（技术 + 质感）。url 是该轨的 blob URL，name 用来辅助浏览器解码 */
export async function scoreTrack(url: string, name: string): Promise<AudioScore> {
  // 解码一次，技术指标和频谱分析共用这份 PCM
  const blob = await (await fetch(url)).blob()
  const buffer = await decodeAudioFile(new File([blob], name))

  const metrics = analyzePcm(buffer)
  const texture = analyzeTexture(buffer, metrics.peakDb)
  const tm = texture.metrics

  const loud = loudnessScore(metrics.rmsDb)
  const clip = clippingScore(metrics)
  const dyn = dynamicScore(metrics)
  const dc = dcScore(metrics.dcOffset)
  const bal = balanceScore(metrics.balanceDb)
  const stereo = metrics.balanceDb !== null

  const dimensions: ScoreDimension[] = stereo
    ? [
        { key: 'loudness', label: '响度', score: loud, weight: 0.3 },
        { key: 'clipping', label: '过载', score: clip, weight: 0.25 },
        { key: 'dynamic', label: '动态与底噪', score: dyn, weight: 0.25 },
        { key: 'dc', label: '直流偏移', score: dc, weight: 0.1 },
        { key: 'balance', label: '声道平衡', score: bal ?? 0, weight: 0.1 },
      ]
    : [
        { key: 'loudness', label: '响度', score: loud, weight: 0.35 },
        { key: 'clipping', label: '过载', score: clip, weight: 0.3 },
        { key: 'dynamic', label: '动态与底噪', score: dyn, weight: 0.3 },
        { key: 'dc', label: '直流偏移', score: dc, weight: 0.05 },
      ]

  const total = Math.round(
    dimensions.reduce((sum, d) => sum + d.score * d.weight, 0)
  )

  const textureDimensions: ScoreDimension[] = [
    { key: 'brightness', label: '明亮度', score: Math.round(brightnessScore(tm.centroidHz)), weight: 0.3 },
    { key: 'clarity', label: '清晰度', score: Math.round(clarityScore(tm.presenceRatio)), weight: 0.3 },
    { key: 'spectrum', label: '频谱均衡', score: Math.round(balanceSpectrumScore(tm)), weight: 0.25 },
    { key: 'textureNoise', label: '噪声质感', score: Math.round(textureNoiseScore(tm)), weight: 0.15 },
  ]
  const textureTotal = Math.round(
    textureDimensions.reduce((sum, d) => sum + d.score * d.weight, 0)
  )

  return {
    total,
    grade: gradeOf(total),
    dimensions,
    metrics,
    tips: buildTips(metrics),
    textureTotal,
    textureGrade: gradeOf(textureTotal),
    textureDimensions,
    textureMetrics: tm,
    textureTips: buildTextureTips(tm),
  }
}

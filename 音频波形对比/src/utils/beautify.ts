import type { AudioScore } from '../types'
import { decodeAudioFile } from './audio'
import { fmtDb, fmtPct } from './scoring'

/** 口播响度目标，与技术分的健康区间一致 */
const TARGET_RMS_DB = -16
/** 输出峰值上限：-1 dBFS */
const CEILING = 0.891
/** 响度增益的上下限，避免极端素材被拉爆或压没 */
const GAIN_MIN_DB = -6
const GAIN_MAX_DB = 12

export interface BeautifyResult {
  blob: Blob
  /** 实际做了哪些处理，按顺序 */
  steps: string[]
}

export function beautifiedName(name: string): string {
  const i = name.lastIndexOf('.')
  const base = i > 0 ? name.slice(0, i) : name
  return `${base}-美化.wav`
}

/* ---------- 文件保存 ---------- */

type DirPickerWindow = Window & {
  showDirectoryPicker?: (opts?: { mode?: string; id?: string }) => Promise<FileSystemDirectoryHandle>
  showSaveFilePicker?: (opts?: {
    suggestedName?: string
    types?: { description: string; accept: Record<string, string[]> }[]
  }) => Promise<FileSystemFileHandle>
}

export function supportsDirectoryPicker(): boolean {
  return typeof (window as DirPickerWindow).showDirectoryPicker === 'function'
}

/** 让用户选一次输出文件夹（选源文件所在的那个），之后所有导出都直接写入 */
export async function pickOutputDirectory(): Promise<FileSystemDirectoryHandle> {
  const picker = (window as DirPickerWindow).showDirectoryPicker
  if (!picker) throw new Error('当前浏览器不支持选择文件夹')
  return picker.call(window, { mode: 'readwrite', id: 'waveform-beautify' })
}

async function ensureDirPermission(handle: FileSystemDirectoryHandle): Promise<boolean> {
  const h = handle as FileSystemDirectoryHandle & {
    queryPermission?: (d: { mode: string }) => Promise<PermissionState>
    requestPermission?: (d: { mode: string }) => Promise<PermissionState>
  }
  if (h.queryPermission) {
    if ((await h.queryPermission({ mode: 'readwrite' })) === 'granted') return true
  }
  if (h.requestPermission) {
    return (await h.requestPermission({ mode: 'readwrite' })) === 'granted'
  }
  return false
}

export async function saveToDirectory(
  handle: FileSystemDirectoryHandle,
  filename: string,
  blob: Blob
): Promise<void> {
  if (!(await ensureDirPermission(handle))) {
    throw new Error('文件夹写入权限被拒绝，请重新选择输出位置')
  }
  const fileHandle = await handle.getFileHandle(filename, { create: true })
  const writable = await fileHandle.createWritable()
  await writable.write(blob)
  await writable.close()
}

/** 没有目录句柄时的兜底：单文件另存为，再不行就触发下载 */
export async function saveWithPicker(filename: string, blob: Blob): Promise<void> {
  const picker = (window as DirPickerWindow).showSaveFilePicker
  if (picker) {
    const handle = await picker.call(window, {
      suggestedName: filename,
      types: [{ description: 'WAV 音频', accept: { 'audio/wav': ['.wav'] } }],
    })
    const writable = await handle.createWritable()
    await writable.write(blob)
    await writable.close()
    return
  }
  downloadBlob(blob, filename)
}

export function downloadBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  a.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

/* ---------- 处理链 ---------- */

/**
 * 按打分结果自适应美化，以质感为核心：
 * EQ 修正量按频谱指标连续计算，超标越多修得越多；
 * 加轻微谐波激励让人声更厚润；响度/峰值只在最后做收尾规范。
 */
export async function beautifyTrack(
  url: string,
  name: string,
  score: AudioScore
): Promise<BeautifyResult> {
  const sourceBlob = await (await fetch(url)).blob()
  const source = await decodeAudioFile(new File([sourceBlob], name))

  const channels = source.numberOfChannels
  const length = source.length
  const rate = source.sampleRate
  const m = score.metrics
  const t = score.textureMetrics
  const steps: string[] = []

  const offline = new OfflineAudioContext(channels, length, rate)
  const sourceNode = offline.createBufferSource()
  sourceNode.buffer = source

  let node: AudioNode = sourceNode
  const add = (filter: AudioNode) => {
    node.connect(filter)
    node = filter
  }

  // 1) 低切：质感处理的地基，隆隆声不清掉，后面的 EQ 全白做
  const highpass = offline.createBiquadFilter()
  highpass.type = 'highpass'
  highpass.frequency.value = 80
  highpass.Q.value = 0.7
  add(highpass)
  steps.push('80Hz 高通：清掉隆隆声和直流偏移')

  // 2) 去浑浊：200-500Hz 堆积越多衰减越多（阈值附近平滑过渡，不做硬开关）
  const mudAmount = Math.max(0, Math.min(5, (t.mudRatio - 0.26) * 22))
  if (mudAmount >= 0.5) {
    const mud = offline.createBiquadFilter()
    mud.type = 'peaking'
    mud.frequency.value = 300
    mud.Q.value = 0.9
    mud.gain.value = -mudAmount
    add(mud)
    steps.push(`300Hz 衰减 ${mudAmount.toFixed(1)}dB：声音更干净、鼻音更轻`)
  }

  // 3) 提清晰度：2-5kHz 临场感越缺提得越多
  const presenceAmount = Math.max(0, Math.min(4.5, (0.06 - t.presenceRatio) * 60))
  if (presenceAmount >= 0.5) {
    const presence = offline.createBiquadFilter()
    presence.type = 'peaking'
    presence.frequency.value = 3500
    presence.Q.value = 0.8
    presence.gain.value = presenceAmount
    add(presence)
    steps.push(`3.5kHz 提升 ${presenceAmount.toFixed(1)}dB：人声更清楚、更靠前`)
  }

  // 4) 明亮度：按频谱质心做整体明暗修正（发闷提亮，发刺收暗）
  if (t.centroidHz > 0) {
    if (t.centroidHz < 1300) {
      const amount = Math.min(3.5, ((1300 - t.centroidHz) / 1000) * 3)
      if (amount >= 0.5) {
        const bright = offline.createBiquadFilter()
        bright.type = 'highshelf'
        bright.frequency.value = 7500
        bright.gain.value = amount
        add(bright)
        steps.push(`7.5kHz 搁架 +${amount.toFixed(1)}dB：整体提亮，去掉闷感`)
      }
    } else if (t.centroidHz > 2600) {
      const amount = Math.min(4, ((t.centroidHz - 2600) / 800) * 3)
      const tame = offline.createBiquadFilter()
      tame.type = 'highshelf'
      tame.frequency.value = 6000
      tame.gain.value = -amount
      add(tame)
      steps.push(`6kHz 搁架 -${amount.toFixed(1)}dB：收掉刺耳的亮`)
    }
  }

  // 5) 压齿音：5-9kHz 过多时在 7kHz 收一刀（和明暗搁架频段错开）
  const sibAmount = Math.max(0, Math.min(4, (t.sibilanceRatio - 0.1) * 30))
  if (sibAmount >= 0.5) {
    const deEss = offline.createBiquadFilter()
    deEss.type = 'peaking'
    deEss.frequency.value = 7000
    deEss.Q.value = 1.4
    deEss.gain.value = -sibAmount
    add(deEss)
    steps.push(`7kHz 衰减 ${sibAmount.toFixed(1)}dB：齿音不再扎耳`)
  }

  // 6) 空气感：太少补一点通透，太多收掉嘶声
  if (t.airRatio < 0.006) {
    const air = offline.createBiquadFilter()
    air.type = 'highshelf'
    air.frequency.value = 11000
    air.gain.value = 2.5
    add(air)
    steps.push('11kHz 搁架 +2.5dB：补空气感，声音更通透')
  } else if (t.airRatio > 0.14) {
    const air = offline.createBiquadFilter()
    air.type = 'highshelf'
    air.frequency.value = 11000
    air.gain.value = -2.5
    add(air)
    steps.push('11kHz 搁架 -2.5dB：收掉嘶声')
  }

  // 7) 谐波激励：轻微饱和给声音加谐波，人声更厚润（频谱噪声感重时跳过，免得放大底噪）
  if (t.flatness <= 0.4) {
    const shaper = offline.createWaveShaper()
    const k = 1.3
    const curve = new Float32Array(1024)
    for (let i = 0; i < curve.length; i++) {
      const x = (i / (curve.length - 1)) * 2 - 1
      curve[i] = Math.tanh(k * x) / Math.tanh(k)
    }
    shaper.curve = curve
    shaper.oversample = '2x'
    add(shaper)
    steps.push('谐波激励：轻微饱和，人声更厚润')
  }

  // 8) 动态只在真的忽大忽小时收一点，不是重点
  if (m.crestDb > 22) {
    const comp = offline.createDynamicsCompressor()
    comp.threshold.value = -22
    comp.knee.value = 12
    comp.ratio.value = 2.5
    comp.attack.value = 0.01
    comp.release.value = 0.2
    add(comp)
    steps.push('温和压缩 2.5:1：大小声更均匀')
  }

  node.connect(offline.destination)
  sourceNode.start(0)
  const rendered = await offline.startRendering()

  /* 响度归一 + 峰值限制 */
  let sumSq = 0
  let peak = 0
  for (let c = 0; c < channels; c++) {
    const data = rendered.getChannelData(c)
    for (let i = 0; i < length; i++) {
      const v = data[i]
      sumSq += v * v
      const a = v < 0 ? -v : v
      if (a > peak) peak = a
    }
  }
  const rmsDb = 20 * Math.log10(Math.sqrt(sumSq / Math.max(1, length * channels)) + 1e-10)

  /* 响度收尾：只在不达标时轻推，不强行归一（质感优先，不改变原有的人声力度关系） */
  let gainDb = 0
  if (rmsDb < -20) {
    gainDb = Math.max(GAIN_MIN_DB, Math.min(GAIN_MAX_DB, TARGET_RMS_DB - rmsDb))
  } else if (rmsDb > -10) {
    gainDb = Math.max(GAIN_MIN_DB, TARGET_RMS_DB - rmsDb)
  }

  // 无论如何峰值都不允许越过 -1 dBFS
  const peakGainDb = 20 * Math.log10(CEILING / Math.max(peak, 1e-6))
  if (gainDb > peakGainDb) {
    gainDb = peakGainDb
  }
  const gain = Math.pow(10, gainDb / 20)

  let clipped = 0
  for (let c = 0; c < channels; c++) {
    const data = rendered.getChannelData(c)
    for (let i = 0; i < length; i++) {
      let v = data[i] * gain
      if (v > CEILING) {
        v = CEILING
        clipped++
      } else if (v < -CEILING) {
        v = -CEILING
        clipped++
      }
      data[i] = v
    }
  }

  if (gainDb !== 0) {
    steps.push(
      `响度 ${gainDb >= 0 ? '+' : ''}${gainDb.toFixed(1)}dB：原响度 ${fmtDb(rmsDb)} dBFS 不达标，轻推到 -16 附近`
    )
  }
  if (clipped / Math.max(1, length * channels) > 0.0005) {
    steps.push(`峰值限制到 -1 dBFS（触顶样本 ${fmtPct(clipped / Math.max(1, length * channels))}）`)
  }

  return { blob: encodeWav(rendered), steps }
}

/* ---------- WAV 编码 ---------- */

/** 编码成 16-bit PCM WAV，保持原始采样率和声道数 */
export function encodeWav(buffer: AudioBuffer): Blob {
  const channels = buffer.numberOfChannels
  const length = buffer.length
  const bytesPerSample = 2
  const blockAlign = channels * bytesPerSample
  const dataSize = length * blockAlign

  const arrayBuffer = new ArrayBuffer(44 + dataSize)
  const view = new DataView(arrayBuffer)

  const writeStr = (offset: number, text: string) => {
    for (let i = 0; i < text.length; i++) view.setUint8(offset + i, text.charCodeAt(i))
  }

  writeStr(0, 'RIFF')
  view.setUint32(4, 36 + dataSize, true)
  writeStr(8, 'WAVE')
  writeStr(12, 'fmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true) // PCM
  view.setUint16(22, channels, true)
  view.setUint32(24, buffer.sampleRate, true)
  view.setUint32(28, buffer.sampleRate * blockAlign, true)
  view.setUint16(32, blockAlign, true)
  view.setUint16(34, 16, true)
  writeStr(36, 'data')
  view.setUint32(40, dataSize, true)

  const channelData: Float32Array[] = []
  for (let c = 0; c < channels; c++) channelData.push(buffer.getChannelData(c))

  let offset = 44
  for (let i = 0; i < length; i++) {
    for (let c = 0; c < channels; c++) {
      const v = Math.max(-1, Math.min(1, channelData[c][i]))
      view.setInt16(offset, v < 0 ? v * 0x8000 : v * 0x7fff, true)
      offset += 2
    }
  }

  return new Blob([arrayBuffer], { type: 'audio/wav' })
}

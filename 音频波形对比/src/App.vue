<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import ScorePanel from './components/ScorePanel.vue'
import TrackPanel from './components/TrackPanel.vue'
import WaveformCanvas from './components/WaveformCanvas.vue'
import { useWaveformPlayer } from './composables/useWaveformPlayer'
import type { AudioScore, DisplayMode, ViewRange, WaveTrack } from './types'
import { buildWaveData, decodeAudioFile, detectSoundStart } from './utils/audio'
import { pickColor } from './utils/colors'
import { fileBaseName, formatTime } from './utils/format'
import {
  beautifiedName,
  beautifyTrack,
  pickOutputDirectory,
  saveToDirectory,
  saveWithPicker,
  supportsDirectoryPicker,
} from './utils/beautify'
import { scoreTrack } from './utils/scoring'

const tracks = ref<WaveTrack[]>([])
const view = ref<ViewRange>({ start: 0, end: 1 })
const mode = ref<DisplayMode>('overlay')
const normalize = ref(false)
const alignMode = ref(false)
const selectedId = ref<string | null>(null)
const hoverTime = ref<number | null>(null)
const parsingCount = ref(0)
const autoFit = ref(true)
const notice = ref('')
const noticeKind = ref<'warn' | 'success'>('warn')
const sidebarHidden = ref(false)
const canvasRef = ref<InstanceType<typeof WaveformCanvas> | null>(null)
const panelRef = ref<InstanceType<typeof TrackPanel> | null>(null)

const showScore = ref(false)
const scores = ref<Record<string, AudioScore>>({})
const scoringIds = ref<string[]>([])
const beautifyingIds = ref<string[]>([])
const beautifySteps = ref<Record<string, string[]>>({})
/** 美化导出的目标文件夹：第一次导出时选一次，之后直接写入 */
const outputDir = ref<FileSystemDirectoryHandle | null>(null)

const SIDEBAR_KEY = 'waveform-compare:sidebar-hidden'

const { playing, playhead, rate, play, pause, stop, release } = useWaveformPlayer(tracks)

const readyTracks = computed(() => tracks.value.filter((t) => t.status === 'ready'))
const visibleReadyCount = computed(() => readyTracks.value.filter((t) => t.visible).length)
const hiddenCount = computed(() => tracks.value.filter((t) => !t.visible).length)
const totalStart = computed(() => {
  const minOffset = readyTracks.value.reduce((min, t) => Math.min(min, t.offset), 0)
  return Math.min(0, minOffset)
})
const totalEnd = computed(() => {
  const end = readyTracks.value.reduce((max, t) => Math.max(max, t.duration + t.offset), 0)
  return Math.max(totalStart.value + 1, end + 0.02)
})
const displayTime = computed(() => playhead.value ?? hoverTime.value ?? Math.max(0, view.value.start))
const selectedTrack = computed(
  () => readyTracks.value.find((t) => t.id === selectedId.value) ?? readyTracks.value[0] ?? null
)

let noticeTimer = 0
function showNotice(message: string, kind: 'warn' | 'success' = 'warn') {
  notice.value = message
  noticeKind.value = kind
  window.clearTimeout(noticeTimer)
  noticeTimer = window.setTimeout(() => (notice.value = ''), 6000)
}

function fit() {
  view.value = { start: totalStart.value, end: totalEnd.value }
}

function resetView() {
  autoFit.value = true
  fit()
}

/** 串行解码，避免多个大文件同时展开 PCM 造成内存峰值 */
let queue: Promise<void> = Promise.resolve()

function addFiles(files: File[], hideNew = false) {
  const jobs: { file: File; track: WaveTrack }[] = []
  const usedColors = tracks.value.map((t) => t.color)

  for (const file of files) {
    const track: WaveTrack = {
      id: `track-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
      name: file.name,
      size: file.size,
      color: pickColor(usedColors),
      duration: 0,
      sampleRate: 0,
      channels: 0,
      levels: [],
      peak: 1,
      visible: !hideNew,
      offset: 0,
      anchor: 0,
      anchorManual: false,
      url: URL.createObjectURL(file),
      status: 'parsing',
    }
    usedColors.push(track.color)
    tracks.value.push(track)
    jobs.push({ file, track: tracks.value[tracks.value.length - 1] as WaveTrack })
  }

  parsingCount.value += jobs.length
  queue = queue.then(async () => {
    for (const { file, track } of jobs) {
      try {
        const buffer = await decodeAudioFile(file)
        const wave = buildWaveData(buffer)
        track.duration = buffer.duration
        track.sampleRate = buffer.sampleRate
        track.channels = buffer.numberOfChannels
        track.levels = wave.levels
        track.peak = wave.peak
        track.anchor = detectSoundStart(wave.levels, buffer.sampleRate, buffer.duration, wave.peak)
        track.anchorManual = false
        track.status = 'ready'
      } catch (err) {
        track.status = 'error'
        track.error = err instanceof Error ? err.message : String(err)
        showNotice(`「${file.name}」解析失败，详见左侧列表。`)
      } finally {
        parsingCount.value = Math.max(0, parsingCount.value - 1)
        if (autoFit.value) fit()
      }
    }
  })
}

function removeTrack(id: string) {
  const track = tracks.value.find((t) => t.id === id)
  if (!track) return
  release(id)
  URL.revokeObjectURL(track.url)
  delete scores.value[id]
  delete beautifySteps.value[id]
  scoringIds.value = scoringIds.value.filter((item) => item !== id)
  beautifyingIds.value = beautifyingIds.value.filter((item) => item !== id)
  tracks.value = tracks.value.filter((t) => t.id !== id)
  if (!tracks.value.length) {
    stop()
    autoFit.value = true
    view.value = { start: 0, end: 1 }
  } else if (autoFit.value) {
    fit()
  }
}

function clearAll() {
  stop()
  for (const track of tracks.value) {
    release(track.id)
    URL.revokeObjectURL(track.url)
  }
  tracks.value = []
  scores.value = {}
  scoringIds.value = []
  beautifySteps.value = {}
  beautifyingIds.value = []
  autoFit.value = true
  view.value = { start: 0, end: 1 }
}

function toggleTrack(id: string) {
  const track = tracks.value.find((t) => t.id === id)
  if (track) track.visible = !track.visible
}

/** 批量显隐：勾选多个文件后一次操作；隐藏的轨不绘制，播放时也不出声 */
function setManyVisible(ids: string[], visible: boolean) {
  const set = new Set(ids)
  for (const track of tracks.value) {
    if (set.has(track.id)) track.visible = visible
  }
}

function setAllVisible(visible: boolean) {
  for (const track of tracks.value) track.visible = visible
}

function invertVisible() {
  for (const track of tracks.value) track.visible = !track.visible
}

function moveTrack(id: string, direction: -1 | 1) {
  const index = tracks.value.findIndex((t) => t.id === id)
  const next = index + direction
  if (index < 0 || next < 0 || next >= tracks.value.length) return
  const list = tracks.value.slice()
  ;[list[index], list[next]] = [list[next], list[index]]
  tracks.value = list
}

const clampOffset = (value: number) => Math.max(-3600, Math.min(3600, value))

function setOffset(id: string, value: number) {
  const track = tracks.value.find((t) => t.id === id)
  if (track) track.offset = clampOffset(value)
}

/** 拖波形和键盘微调共用；过程中不重算视图，避免画布跟着跳 */
function nudgeOffset(id: string, delta: number) {
  const track = tracks.value.find((t) => t.id === id)
  if (track) track.offset = clampOffset(track.offset + delta)
}

function setAnchor(id: string, value: number) {
  const track = tracks.value.find((t) => t.id === id)
  if (!track) return
  track.anchor = Math.max(0, Math.min(track.duration, value))
  track.anchorManual = true
}

function anchorFromPlayhead(id: string) {
  const track = tracks.value.find((t) => t.id === id)
  if (!track) return
  const at = playhead.value ?? Math.max(0, view.value.start)
  const local = at - track.offset
  if (local < 0 || local > track.duration) {
    showNotice('播放头此刻不在这条音轨的时间范围内，起点没有改动。')
    return
  }
  setAnchor(id, local)
}

/** 让所有轨的「起点 + 偏移」都等于基准轨当前的起点位置 */
function alignToStarts() {
  const list = readyTracks.value
  if (!list.length) return
  const reference = selectedTrack.value ?? list[0]
  const target = reference.anchor + reference.offset
  for (const track of list) track.offset = clampOffset(target - track.anchor)
  if (autoFit.value) fit()
  showNotice(`已按「${fileBaseName(reference.name)}」的声音起点对齐 ${list.length} 条音轨`, 'success')
}

function clearOffsets() {
  for (const track of readyTracks.value) track.offset = 0
  if (autoFit.value) fit()
}

function redetectStarts() {
  for (const track of readyTracks.value) {
    track.anchor = detectSoundStart(track.levels, track.sampleRate, track.duration, track.peak)
    track.anchorManual = false
  }
  showNotice('已重新检测每条音轨的声音起点（手动打的点会被覆盖）', 'success')
}

/** 单轨打分：按需重新解码 PCM，一条跑完再跑下一条，控制内存峰值 */
async function scoreTrackById(id: string) {
  const track = tracks.value.find((t) => t.id === id && t.status === 'ready')
  if (!track || scoringIds.value.includes(id)) return
  scoringIds.value = [...scoringIds.value, id]
  try {
    scores.value[id] = await scoreTrack(track.url, track.name)
  } catch (err) {
    showNotice(`「${track.name}」打分失败：${err instanceof Error ? err.message : String(err)}`)
  } finally {
    scoringIds.value = scoringIds.value.filter((item) => item !== id)
  }
}

async function scoreAll() {
  for (const track of readyTracks.value) {
    await scoreTrackById(track.id)
  }
}

/** 打开面板时如果还没打过分，自动把现有的都算一遍 */
function openScorePanel() {
  showScore.value = true
  if (readyTracks.value.length && !readyTracks.value.some((t) => scores.value[t.id])) {
    void scoreAll()
  }
}

/** 按打分结果美化并导出 WAV */
async function beautifyTrackById(id: string) {
  const track = tracks.value.find((t) => t.id === id && t.status === 'ready')
  const score = scores.value[id]
  if (!track || !score || beautifyingIds.value.includes(id)) return

  // 目标文件夹只在第一次导出时选一次，之后记住直接写入
  if (!outputDir.value && supportsDirectoryPicker()) {
    try {
      outputDir.value = await pickOutputDirectory()
    } catch {
      // 用户取消选择：继续走单文件另存 / 下载
    }
  }

  beautifyingIds.value = [...beautifyingIds.value, id]
  try {
    const result = await beautifyTrack(track.url, track.name, score)
    const filename = beautifiedName(track.name)
    if (outputDir.value) {
      await saveToDirectory(outputDir.value, filename, result.blob)
      showNotice(`已导出「${filename}」到文件夹「${outputDir.value.name}」`, 'success')
    } else {
      await saveWithPicker(filename, result.blob)
      showNotice(`已导出「${filename}」`, 'success')
    }
    beautifySteps.value[id] = result.steps
  } catch (err) {
    showNotice(`「${track.name}」美化导出失败：${err instanceof Error ? err.message : String(err)}`)
  } finally {
    beautifyingIds.value = beautifyingIds.value.filter((item) => item !== id)
  }
}

function onViewChange(next: ViewRange) {
  view.value = next
  autoFit.value = false
}

function zoom(factor: number) {
  const span = view.value.end - view.value.start
  const center = (view.value.start + view.value.end) / 2
  const maxSpan = totalEnd.value - totalStart.value
  const nextSpan = Math.max(0.01, Math.min(maxSpan, span * factor))
  const start = Math.max(totalStart.value, Math.min(center - nextSpan / 2, totalEnd.value - nextSpan))
  view.value = { start, end: start + nextSpan }
  autoFit.value = false
}

function togglePlay() {
  if (playing.value) {
    pause()
  } else {
    void play(playhead.value ?? Math.max(0, view.value.start))
  }
}

function seek(time: number) {
  if (playing.value) void play(time)
  else playhead.value = time
}

watch(playhead, (time) => {
  if (time === null || !playing.value) return
  if (time > view.value.end || time < view.value.start) {
    const span = view.value.end - view.value.start
    const start = Math.max(totalStart.value, time - span * 0.1)
    view.value = { start, end: start + span }
  }
})

// 增删文件后保证「基准轨」始终指向一条有效的音轨
watch(
  () => tracks.value.map((t) => `${t.id}:${t.status}`).join('|'),
  () => {
    const list = readyTracks.value
    if (!list.length) {
      selectedId.value = null
      return
    }
    if (!selectedId.value || !list.some((t) => t.id === selectedId.value)) {
      selectedId.value = list[0].id
    }
  },
  { immediate: true }
)

/** 基准轨被隐藏时，自动换到第一条可见轨；全部显示后也能自动恢复 */
watch(
  () => tracks.value.map((t) => `${t.id}:${t.visible}`).join('|'),
  () => {
    const current = readyTracks.value.find((t) => t.id === selectedId.value)
    if (current?.visible) return
    selectedId.value = readyTracks.value.find((t) => t.visible)?.id ?? null
  }
)

watch(sidebarHidden, (value) => {
  try {
    localStorage.setItem(SIDEBAR_KEY, value ? '1' : '0')
  } catch {
    // 隐私模式下 localStorage 不可用，忽略即可
  }
})

function onKeyDown(event: KeyboardEvent) {
  if (!alignMode.value || !selectedId.value) return
  const tag = (event.target as HTMLElement | null)?.tagName
  if (tag === 'INPUT' || tag === 'SELECT' || tag === 'TEXTAREA') return
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  event.preventDefault()
  const step = event.shiftKey ? 0.1 : 0.01
  nudgeOffset(selectedId.value, event.key === 'ArrowLeft' ? -step : step)
}

onMounted(() => {
  try {
    sidebarHidden.value = localStorage.getItem(SIDEBAR_KEY) === '1'
  } catch {
    // 忽略存储不可用的情况
  }
  window.addEventListener('keydown', onKeyDown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeyDown)
  window.clearTimeout(noticeTimer)
  for (const track of tracks.value) URL.revokeObjectURL(track.url)
})
</script>

<template>
  <div class="app">
    <header class="app-header">
      <div class="brand">
        <div class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 32 24" width="26" height="20" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round">
            <path d="M1 12h3l2-6 3 13 3-16 3 18 3-13 2 6 2-4 2 2 2-1h2" />
          </svg>
        </div>
        <div>
          <h1 class="brand-title">音频波形对比</h1>
          <p class="brand-sub">把多个视频的音轨放在同一条时间轴上</p>
        </div>
      </div>
      <div class="header-actions">
        <span class="header-badge">纯本地处理</span>
        <button
          class="btn"
          type="button"
          :title="sidebarHidden ? '展开视频文件栏' : '收起视频文件栏，让波形占满窗口'"
          @click="sidebarHidden = !sidebarHidden"
        >
          <span aria-hidden="true">{{ sidebarHidden ? '▸' : '◂' }}</span>
          {{ sidebarHidden ? '显示文件栏' : '隐藏文件栏' }}
        </button>
        <button class="btn" type="button" @click="panelRef?.openPicker()">添加文件</button>
      </div>
    </header>

    <div class="layout">
      <TrackPanel
        ref="panelRef"
        v-show="!sidebarHidden"
        :tracks="tracks"
        :parsing-count="parsingCount"
        :align-mode="alignMode"
        :selected-id="selectedId"
        @add="addFiles"
        @remove="removeTrack"
        @toggle="toggleTrack"
        @move="moveTrack"
        @offset="setOffset"
        @select="selectedId = $event"
        @anchor="setAnchor"
        @anchor-from-playhead="anchorFromPlayhead"
        @set-visible-many="setManyVisible"
        @set-all-visible="setAllVisible"
        @invert-visible="invertVisible"
        @clear="clearAll"
      />

      <div v-if="sidebarHidden" class="sidebar-rail">
        <button class="rail-btn" type="button" title="展开视频文件栏" @click="sidebarHidden = false">⟩</button>
        <span class="rail-label">视频文件</span>
        <span class="rail-badge" :title="`共 ${tracks.length} 个文件`">{{ tracks.length }}</span>
        <span v-if="hiddenCount" class="rail-badge subtle" :title="`${hiddenCount} 个文件已隐藏`">隐 {{ hiddenCount }}</span>
        <button class="rail-btn" type="button" title="添加视频文件" @click="panelRef?.openPicker()">＋</button>
      </div>

      <main class="main">
        <div v-if="notice" class="notice" :class="noticeKind">
          <span>{{ notice }}</span>
          <button type="button" class="icon-btn tiny" @click="notice = ''">×</button>
        </div>

        <div class="toolbar">
          <div class="tool-group">
            <button class="btn btn-primary" type="button" :disabled="!readyTracks.length" @click="togglePlay">
              <span v-if="playing">❚❚ 暂停</span>
              <span v-else>▶ 播放</span>
            </button>
            <button class="btn" type="button" :disabled="!readyTracks.length" @click="stop">■ 停止</button>
            <span class="time-readout">{{ formatTime(displayTime, true) }} <i>/</i> {{ formatTime(totalEnd - 0.02) }}</span>
          </div>

          <div class="tool-group">
            <span class="tool-label">视图</span>
            <div class="seg">
              <button type="button" :class="{ active: mode === 'overlay' }" @click="mode = 'overlay'">叠加</button>
              <button type="button" :class="{ active: mode === 'stacked' }" @click="mode = 'stacked'">分轨</button>
            </div>
            <label class="switch" title="每条音轨按自身峰值放大到满幅，方便比较形状而非音量">
              <input v-model="normalize" type="checkbox" />
              <span>独立归一化</span>
            </label>
          </div>

          <div class="tool-group">
            <button class="btn btn-square" type="button" title="放大" @click="zoom(1 / 1.5)">＋</button>
            <button class="btn btn-square" type="button" title="缩小" @click="zoom(1.5)">－</button>
            <button class="btn" type="button" @click="resetView">适应窗口</button>
            <select v-model.number="rate" class="select" title="播放速率">
              <option :value="0.5">0.5×</option>
              <option :value="0.75">0.75×</option>
              <option :value="1">1×</option>
              <option :value="1.5">1.5×</option>
              <option :value="2">2×</option>
            </select>
            <button class="btn" type="button" :disabled="!readyTracks.length" @click="canvasRef?.exportPng()">导出 PNG</button>
          </div>

          <div class="tool-group align-tools">
            <button
              class="btn"
              :class="{ 'btn-active': alignMode }"
              type="button"
              :disabled="!readyTracks.length"
              title="开启后：拖动波形改偏移，单击设声音起点，方向键微调"
              @click="alignMode = !alignMode"
            >
              ✥ 对齐模式
            </button>
            <button
              class="btn"
              type="button"
              :disabled="!readyTracks.length"
              :title="`以「${selectedTrack ? fileBaseName(selectedTrack.name) : '第一条'}」为基准，把所有轨的声音起点对齐到同一时刻`"
              @click="alignToStarts"
            >
              按起点对齐
            </button>
            <button class="btn" type="button" :disabled="!readyTracks.length" title="所有时间偏移归零" @click="clearOffsets">清除偏移</button>
            <button class="btn" type="button" :disabled="!readyTracks.length" title="重新自动检测每轨声音起点，会覆盖手动打的点" @click="redetectStarts">重测起点</button>
          </div>

          <div class="tool-group">
            <button
              class="btn"
              type="button"
              :disabled="!readyTracks.length"
              title="按响度、削波、动态、底噪等指标给每条音轨自动打分，并给出改进建议"
              @click="openScorePanel"
            >
              ✦ 音频打分
              <span v-if="scoringIds.length" class="btn-spin"><span class="spinner" /></span>
            </button>
          </div>
        </div>

        <div class="canvas-area">
          <WaveformCanvas
            ref="canvasRef"
            :tracks="tracks"
            :view="view"
            :total-start="totalStart"
            :total-end="totalEnd"
            :playhead="playhead"
            :mode="mode"
            :normalize="normalize"
            :align-mode="alignMode"
            :selected-id="selectedId"
            @update:view="onViewChange"
            @seek="seek"
            @hover="hoverTime = $event"
            @nudge-offset="nudgeOffset"
            @set-anchor="setAnchor"
          />

          <div v-if="!tracks.length" class="empty-state">
            <div class="empty-icon" aria-hidden="true">
              <svg viewBox="0 0 64 48" width="62" height="48" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
                <path d="M2 24h5l3-9 5 19 5-25 5 30 5-22 4 12 3-7 4 4 3-2h6" opacity="0.55" />
                <path d="M2 24h5l3 6 5-13 5 17 5-22 5 25 5-17 4 8 3-5 4 3 3-2h6" opacity="0.9" />
              </svg>
            </div>
            <h2>先放两个以上视频进来</h2>
            <p>浏览器会提取每个文件的音轨，用不同颜色画到同一坐标轴上。<br />音量高低、爆音、静音段、口播对齐，一眼就能比出来。</p>
            <button class="btn btn-primary empty-btn" type="button" @click="panelRef?.openPicker()">选择视频文件</button>
          </div>

          <div v-if="readyTracks.length && !visibleReadyCount" class="hidden-overlay">
            <div class="hidden-card">
              <div class="hidden-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M3 3l18 18" /><path d="M10.6 6.2A10.8 10.8 0 0 1 12 6c6.4 0 10 6 10 6a17 17 0 0 1-3.2 3.6M6.2 7.9A17 17 0 0 0 2 12s3.6 6 10 6a10.6 10.6 0 0 0 4-.8" />
                </svg>
              </div>
              <strong>{{ readyTracks.length }} 条音轨已隐藏</strong>
              <p>在左侧勾选文件后点「显示」，或者一次全部打开。<br />隐藏的波形不显示，播放时也不出声。</p>
              <div class="hidden-actions">
                <button class="btn btn-primary" type="button" @click="setAllVisible(true)">显示全部</button>
                <button v-if="sidebarHidden" class="btn" type="button" @click="sidebarHidden = false">展开文件栏</button>
              </div>
            </div>
          </div>
        </div>

        <div class="statusbar">
          <span class="status-left">
            <template v-if="alignMode && selectedTrack">
              <span class="mode-tag">对齐</span>基准 {{ fileBaseName(selectedTrack.name) }} · 起点
              <b>{{ formatTime(selectedTrack.anchor + selectedTrack.offset, true) }}</b><i>·</i>
            </template>
            <template v-if="hoverTime !== null">指针位置 <b>{{ formatTime(hoverTime, true) }}</b><i>·</i></template>
            <template v-if="tracks.length">
              {{ readyTracks.length }} 条音轨<i>·</i>显示 <b>{{ visibleReadyCount }}</b> 条<template v-if="hiddenCount"><i>·</i>隐藏 {{ hiddenCount }} 条</template><i>·</i>视图 <b>{{ formatTime(view.start, true) }} → {{ formatTime(view.end, true) }}</b>
            </template>
            <template v-else>等待文件</template>
          </span>
          <span class="status-hint">
            <template v-if="alignMode">拖动移动选中轨 · 单击设为选中轨起点 · ←/→ 10ms（Shift 100ms）· 双击复位</template>
            <template v-else>滚轮缩放 · 拖拽平移 · Shift 框选放大 · 双击复位 · 单击定位播放头</template>
          </span>
        </div>
      </main>
    </div>

    <ScorePanel
      v-if="showScore"
      :tracks="tracks"
      :scores="scores"
      :busy="scoringIds"
      :beautifying="beautifyingIds"
      :beautify-steps="beautifySteps"
      @close="showScore = false"
      @score="scoreTrackById"
      @score-all="scoreAll"
      @beautify="beautifyTrackById"
    />
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { DisplayMode, ViewRange, WaveTrack } from '../types'
import { rangeMinMax } from '../utils/audio'
import { hexToRgba } from '../utils/colors'
import { formatTime } from '../utils/format'

const props = defineProps<{
  tracks: WaveTrack[]
  view: ViewRange
  totalStart: number
  totalEnd: number
  playhead: number | null
  mode: DisplayMode
  normalize: boolean
  alignMode: boolean
  selectedId: string | null
}>()

const emit = defineEmits<{
  (e: 'update:view', value: ViewRange): void
  (e: 'seek', time: number): void
  (e: 'hover', time: number | null): void
  (e: 'nudge-offset', id: string, deltaSeconds: number): void
  (e: 'set-anchor', id: string, localTime: number): void
}>()

const wrapRef = ref<HTMLDivElement | null>(null)
const canvasRef = ref<HTMLCanvasElement | null>(null)
const hoverX = ref<number | null>(null)
const selection = ref<{ x0: number; x1: number } | null>(null)

const AXIS_HEIGHT = 30
const TICK_STEPS = [0.005, 0.01, 0.02, 0.05, 0.1, 0.2, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800, 3600]

let width = 0
let height = 0
let dpr = 1
let ro: ResizeObserver | null = null

let drag: {
  kind: 'pan' | 'select' | 'track'
  startX: number
  lastX: number
  startView: number
  moved: boolean
} | null = null
let pendingSeek = 0

function currentSpan(): number {
  return Math.max(1e-6, props.view.end - props.view.start)
}

function timeToX(time: number): number {
  return ((time - props.view.start) / currentSpan()) * width
}

function xToTime(x: number): number {
  return props.view.start + (x / width) * currentSpan()
}

function clampView(start: number, span: number): ViewRange {
  const maxSpan = Math.max(0.05, props.totalEnd - props.totalStart)
  const safeSpan = Math.min(maxSpan, Math.max(0.01, span))
  const lower = props.totalStart
  const upper = Math.max(lower + safeSpan, props.totalEnd)
  const safeStart = Math.min(upper - safeSpan, Math.max(lower, start))
  return { start: safeStart, end: safeStart + safeSpan }
}

function emitView(start: number, span: number) {
  emit('update:view', clampView(start, span))
}

function resize() {
  const wrap = wrapRef.value
  const canvas = canvasRef.value
  if (!wrap || !canvas) return
  const rect = wrap.getBoundingClientRect()
  width = Math.max(1, Math.floor(rect.width))
  height = Math.max(1, Math.floor(rect.height))
  dpr = window.devicePixelRatio || 1
  canvas.width = Math.round(width * dpr)
  canvas.height = Math.round(height * dpr)
  canvas.style.width = `${width}px`
  canvas.style.height = `${height}px`
  draw()
}

function tickLabel(time: number, step: number): string {
  const t = Math.abs(time) < step / 1000 ? 0 : time
  if (step < 0.01) return `${t.toFixed(3)}s`
  if (step < 0.1) return `${t.toFixed(2)}s`
  if (step < 1) return `${t.toFixed(1)}s`
  return formatTime(t)
}

function ellipsis(ctx: CanvasRenderingContext2D, text: string, maxWidth: number): string {
  if (ctx.measureText(text).width <= maxWidth) return text
  let result = text
  while (result.length > 1 && ctx.measureText(`${result}…`).width > maxWidth) {
    result = result.slice(0, -1)
  }
  return `${result}…`
}

function draw() {
  const canvas = canvasRef.value
  if (!canvas || !width || !height) return
  const ctx = canvas.getContext('2d')
  if (!ctx) return

  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  ctx.clearRect(0, 0, width, height)
  ctx.fillStyle = '#FFFFFF'
  ctx.fillRect(0, 0, width, height)

  const plotH = Math.max(40, height - AXIS_HEIGHT)
  const span = currentSpan()
  const step = TICK_STEPS.find((s) => s >= span / Math.max(1, width / 96)) ?? TICK_STEPS[TICK_STEPS.length - 1]
  const k0 = Math.ceil(props.view.start / step)
  const k1 = Math.floor(props.view.end / step)

  // 时间网格
  ctx.lineWidth = 1
  ctx.strokeStyle = '#F0F2F5'
  ctx.fillStyle = '#98A2B3'
  ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, monospace'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.beginPath()
  for (let k = k0; k <= k1 && k - k0 < 400; k++) {
    const x = Math.round(timeToX(k * step)) + 0.5
    if (x < -50 || x > width + 50) continue
    ctx.moveTo(x, 0)
    ctx.lineTo(x, plotH)
  }
  ctx.stroke()

  const visible = props.tracks.filter(
    (t) => t.status === 'ready' && t.visible && t.levels.length > 0
  )

  // 零线 / 分轨背景
  if (props.mode === 'overlay') {
    ctx.strokeStyle = '#DDE1E8'
    ctx.setLineDash([4, 4])
    ctx.beginPath()
    ctx.moveTo(0, Math.round(plotH / 2) + 0.5)
    ctx.lineTo(width, Math.round(plotH / 2) + 0.5)
    ctx.stroke()
    ctx.setLineDash([])
  } else {
    const bandH = plotH / Math.max(1, visible.length)
    ctx.strokeStyle = '#EEF0F4'
    ctx.beginPath()
    for (let i = 0; i <= visible.length; i++) {
      const y = Math.round(i * bandH) + 0.5
      ctx.moveTo(0, y)
      ctx.lineTo(width, y)
    }
    ctx.stroke()
    ctx.setLineDash([4, 4])
    ctx.strokeStyle = '#E1E5EB'
    ctx.beginPath()
    for (let i = 0; i < visible.length; i++) {
      const y = Math.round(i * bandH + bandH / 2) + 0.5
      ctx.moveTo(0, y)
      ctx.lineTo(width, y)
    }
    ctx.stroke()
    ctx.setLineDash([])
  }

  // 每条音轨的波形包络
  const samplesPerSecond = span / width
  const upper = new Float32Array(width)
  const lower = new Float32Array(width)

  for (let index = 0; index < visible.length; index++) {
    const track = visible[index]
    const bandH = plotH / Math.max(1, visible.length)
    const center = props.mode === 'overlay' ? plotH / 2 : index * bandH + bandH / 2
    ctx.save()
    // 对齐模式下淡化非选中轨，让正在拖的那条更醒目
    if (props.alignMode && props.selectedId && track.id !== props.selectedId) {
      ctx.globalAlpha = 0.62
    }
    const amp = (props.mode === 'overlay' ? plotH / 2 : bandH / 2) * 0.9
    const gain = props.normalize ? 1 / track.peak : 1
    const spp = samplesPerSecond * track.sampleRate

    for (let x = 0; x < width; x++) {
      const t0 = xToTime(x) - track.offset
      const t1 = xToTime(x + 1) - track.offset
      const [lo, hi] = rangeMinMax(
        track.levels,
        spp,
        Math.floor(t0 * track.sampleRate),
        Math.ceil(t1 * track.sampleRate)
      )
      upper[x] = center - hi * amp * gain
      lower[x] = center - lo * amp * gain
    }

    ctx.beginPath()
    ctx.moveTo(0, upper[0])
    for (let x = 1; x < width; x++) ctx.lineTo(x, upper[x])
    for (let x = width - 1; x >= 0; x--) ctx.lineTo(x, lower[x])
    ctx.closePath()
    // 叠加轨数越多，填充越淡，避免中心区域糊成一团
    const fillAlpha = props.mode === 'overlay'
      ? Math.max(0.1, 0.34 / Math.sqrt(Math.max(1, visible.length)))
      : 0.42
    ctx.fillStyle = hexToRgba(track.color, fillAlpha)
    ctx.fill()

    ctx.lineWidth = 1
    ctx.strokeStyle = hexToRgba(track.color, 0.92)
    ctx.beginPath()
    ctx.moveTo(0, upper[0])
    for (let x = 1; x < width; x++) ctx.lineTo(x, upper[x])
    ctx.stroke()
    ctx.beginPath()
    ctx.moveTo(0, lower[0])
    for (let x = 1; x < width; x++) ctx.lineTo(x, lower[x])
    ctx.stroke()

    if (props.mode === 'stacked') {
      const label = track.name.replace(/\.[^.]+$/, '')
      ctx.font = '600 11px -apple-system, "PingFang SC", sans-serif'
      ctx.textAlign = 'left'
      ctx.textBaseline = 'middle'
      const y = index * bandH + 13
      const text = ellipsis(ctx, label, 240)
      const textWidth = ctx.measureText(text).width
      ctx.fillStyle = 'rgba(255, 255, 255, 0.88)'
      ctx.fillRect(6, y - 9, textWidth + 10, 18)
      ctx.fillStyle = track.color
      ctx.fillText(text, 11, y)
    }
    ctx.restore()
  }

  // 每条轨的「声音起点」标记：对齐之后这些虚线会重合在一起
  for (let index = 0; index < visible.length; index++) {
    const track = visible[index]
    const x = timeToX(track.anchor + track.offset)
    if (x < -8 || x > width + 8) continue
    const bandH = plotH / Math.max(1, visible.length)
    const top = props.mode === 'overlay' ? 0 : index * bandH
    const bottom = props.mode === 'overlay' ? plotH : (index + 1) * bandH
    const isDim = props.alignMode && props.selectedId !== null && track.id !== props.selectedId
    ctx.save()
    ctx.globalAlpha = isDim ? 0.75 : 1
    ctx.setLineDash([5, 4])
    ctx.strokeStyle = track.color
    ctx.lineWidth = props.alignMode ? 1.6 : 1.1
    ctx.beginPath()
    ctx.moveTo(Math.round(x) + 0.5, top + 1)
    ctx.lineTo(Math.round(x) + 0.5, bottom - 1)
    ctx.stroke()
    ctx.setLineDash([])
    ctx.fillStyle = track.color
    ctx.beginPath()
    ctx.moveTo(x, top + 1)
    ctx.lineTo(x + 8, top + 5)
    ctx.lineTo(x, top + 9)
    ctx.closePath()
    ctx.fill()
    ctx.restore()
  }

  // 各轨起点重合时给一个明确的可视反馈
  if (props.alignMode && visible.length > 1) {
    const positions = visible.map((t) => timeToX(t.anchor + t.offset))
    const left = Math.min(...positions)
    const right = Math.max(...positions)
    if (right - left <= 3 && left >= 0 && left <= width) {
      const label = '起点已重合'
      ctx.font = '600 11px -apple-system, "PingFang SC", sans-serif'
      ctx.textAlign = 'left'
      ctx.textBaseline = 'middle'
      const textWidth = ctx.measureText(label).width
      const bx = Math.min(width - textWidth - 16, Math.max(2, (left + right) / 2 + 10))
      ctx.fillStyle = 'rgba(31, 35, 41, 0.86)'
      ctx.fillRect(bx, plotH - 28, textWidth + 10, 20)
      ctx.fillStyle = '#FFFFFF'
      ctx.fillText(label, bx + 5, plotH - 18)
    }
  }

  // 叠加模式的图例画进画布，导出 PNG 时也能带上
  if (props.mode === 'overlay' && visible.length) {
    const items = visible.slice(0, 8)
    const legendW = 232
    const legendH = 10 + items.length * 18
    const lx = width - legendW - 10
    const ly = 10
    ctx.fillStyle = 'rgba(255,255,255,0.92)'
    ctx.fillRect(lx, ly, legendW, legendH)
    ctx.strokeStyle = '#E4E7EC'
    ctx.lineWidth = 1
    ctx.strokeRect(lx + 0.5, ly + 0.5, legendW - 1, legendH - 1)
    ctx.font = '11px -apple-system, "PingFang SC", sans-serif'
    ctx.textAlign = 'left'
    ctx.textBaseline = 'middle'
    items.forEach((track, i) => {
      const y = ly + 14 + i * 18
      ctx.fillStyle = track.color
      ctx.fillRect(lx + 10, y - 5, 10, 10)
      ctx.fillStyle = '#475467'
      ctx.fillText(ellipsis(ctx, track.name.replace(/\.[^.]+$/, ''), legendW - 32), lx + 26, y)
    })
  }

  // 底部时间轴
  ctx.fillStyle = '#FAFBFC'
  ctx.fillRect(0, plotH, width, AXIS_HEIGHT)
  ctx.strokeStyle = '#E4E7EC'
  ctx.beginPath()
  ctx.moveTo(0, plotH + 0.5)
  ctx.lineTo(width, plotH + 0.5)
  ctx.stroke()
  ctx.fillStyle = '#667085'
  ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, monospace'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.beginPath()
  for (let k = k0; k <= k1 && k - k0 < 400; k++) {
    const x = timeToX(k * step)
    if (x < 0 || x > width) continue
    ctx.moveTo(Math.round(x) + 0.5, plotH)
    ctx.lineTo(Math.round(x) + 0.5, plotH + 5)
    const labelX = Math.min(width - 26, Math.max(26, x))
    ctx.fillText(tickLabel(k * step, step), labelX, plotH + AXIS_HEIGHT / 2 + 2)
  }
  ctx.strokeStyle = '#CDD2DB'
  ctx.stroke()

  // 框选放大区域
  if (selection.value) {
    const x0 = Math.min(selection.value.x0, selection.value.x1)
    const x1 = Math.max(selection.value.x0, selection.value.x1)
    ctx.fillStyle = 'rgba(37, 99, 235, 0.10)'
    ctx.fillRect(x0, 0, x1 - x0, plotH)
    ctx.strokeStyle = 'rgba(37, 99, 235, 0.55)'
    ctx.lineWidth = 1
    ctx.strokeRect(x0 + 0.5, 0.5, x1 - x0 - 1, plotH - 1)
  }

  // 鼠标位置提示
  if (hoverX.value !== null && !drag) {
    const x = hoverX.value
    ctx.strokeStyle = 'rgba(71, 84, 103, 0.55)'
    ctx.setLineDash([3, 3])
    ctx.beginPath()
    ctx.moveTo(Math.round(x) + 0.5, 0)
    ctx.lineTo(Math.round(x) + 0.5, plotH)
    ctx.stroke()
    ctx.setLineDash([])
    const label = formatTime(xToTime(x), true)
    ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, monospace'
    const tw = ctx.measureText(label).width
    const bx = Math.min(width - tw - 12, Math.max(2, x + 8))
    ctx.fillStyle = 'rgba(31, 35, 41, 0.88)'
    ctx.fillRect(bx, 6, tw + 10, 20)
    ctx.fillStyle = '#FFFFFF'
    ctx.textAlign = 'left'
    ctx.fillText(label, bx + 5, 16)
  }

  // 播放头
  if (props.playhead !== null && props.playhead >= props.view.start && props.playhead <= props.view.end) {
    const x = Math.round(timeToX(props.playhead)) + 0.5
    ctx.strokeStyle = '#E11D48'
    ctx.lineWidth = 1.5
    ctx.beginPath()
    ctx.moveTo(x, 0)
    ctx.lineTo(x, plotH)
    ctx.stroke()
    ctx.fillStyle = '#E11D48'
    ctx.beginPath()
    ctx.moveTo(x - 5, 0)
    ctx.lineTo(x + 5, 0)
    ctx.lineTo(x, 7)
    ctx.closePath()
    ctx.fill()
  }
}

function eventX(event: MouseEvent | PointerEvent | WheelEvent): number {
  const rect = canvasRef.value?.getBoundingClientRect()
  if (!rect) return 0
  return Math.min(width, Math.max(0, event.clientX - rect.left))
}

function onWheel(event: WheelEvent) {
  const x = eventX(event)
  const anchorTime = xToTime(x)
  const factor = event.deltaY > 0 ? 1.18 : 1 / 1.18
  const newSpan = currentSpan() * factor
  emitView(anchorTime - (x / width) * newSpan, newSpan)
}

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return
  const x = eventX(event)
  ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
  const kind: 'pan' | 'select' | 'track' = event.shiftKey
    ? 'select'
    : props.alignMode && props.selectedId
      ? 'track'
      : 'pan'
  drag = { kind, startX: x, lastX: x, startView: props.view.start, moved: false }
  if (kind === 'select') selection.value = { x0: x, x1: x }
  draw()
}

function onPointerMove(event: PointerEvent) {
  const x = eventX(event)
  hoverX.value = x
  emit('hover', xToTime(x))
  if (!drag) {
    draw()
    return
  }
  if (Math.abs(x - drag.startX) > 3) drag.moved = true
  if (drag.kind === 'pan') {
    const delta = ((drag.startX - x) / width) * currentSpan()
    emitView(drag.startView + delta, currentSpan())
    draw()
  } else if (drag.kind === 'track') {
    const delta = ((x - drag.lastX) / width) * currentSpan()
    drag.lastX = x
    if (delta !== 0 && props.selectedId) emit('nudge-offset', props.selectedId, delta)
    draw()
  } else {
    selection.value = { x0: drag.startX, x1: x }
    draw()
  }
}

function onPointerUp(event: PointerEvent) {
  if (!drag) return
  const x = eventX(event)
  const current = drag
  drag = null
  if (current.kind === 'select' && selection.value) {
    const x0 = Math.min(selection.value.x0, selection.value.x1)
    const x1 = Math.max(selection.value.x0, selection.value.x1)
    if (x1 - x0 > 6) emit('update:view', clampView(xToTime(x0), xToTime(x1) - xToTime(x0)))
  } else if (!current.moved) {
    // 稍等一下再执行单击动作，避免双击复位时被误当成单击
    if (pendingSeek) window.clearTimeout(pendingSeek)
    const target = xToTime(x)
    const alignClick = current.kind === 'track' && props.selectedId !== null
    const anchorId = props.selectedId
    pendingSeek = window.setTimeout(() => {
      if (alignClick && anchorId) {
        const track = props.tracks.find((t) => t.id === anchorId)
        emit('set-anchor', anchorId, Math.max(0, target - (track?.offset ?? 0)))
      } else {
        emit('seek', target)
      }
      pendingSeek = 0
    }, 220)
  }
  selection.value = null
  draw()
}

function onPointerLeave() {
  hoverX.value = null
  emit('hover', null)
  draw()
}

function onDoubleClick() {
  if (pendingSeek) {
    window.clearTimeout(pendingSeek)
    pendingSeek = 0
  }
  emit('update:view', { start: props.totalStart, end: props.totalEnd })
}

function exportPng() {
  const canvas = canvasRef.value
  if (!canvas) return
  canvas.toBlob((blob) => {
    if (!blob) return
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `波形对比_${new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')}.png`
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }, 'image/png')
}

defineExpose({ exportPng })

watch(
  [
    () => props.tracks.map((t) => `${t.id}|${t.visible}|${t.offset}|${t.anchor}|${t.color}|${t.status}|${t.levels.length}`).join(';'),
    () => props.view.start,
    () => props.view.end,
    () => props.playhead,
    () => props.mode,
    () => props.normalize,
    () => props.alignMode,
    () => props.selectedId,
    () => props.totalStart,
    () => props.totalEnd,
  ],
  () => draw(),
  { flush: 'post' }
)

onMounted(() => {
  ro = new ResizeObserver(resize)
  if (wrapRef.value) ro.observe(wrapRef.value)
  resize()
})

onBeforeUnmount(() => {
  ro?.disconnect()
  ro = null
  if (pendingSeek) window.clearTimeout(pendingSeek)
})
</script>

<template>
  <div ref="wrapRef" class="canvas-wrap">
    <canvas
      ref="canvasRef"
      :class="['wave-canvas', { 'is-align': alignMode }]"
      @wheel.prevent="onWheel"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerUp"
      @pointerleave="onPointerLeave"
      @dblclick="onDoubleClick"
    />
  </div>
</template>

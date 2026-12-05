import { onBeforeUnmount, ref, watch, type Ref } from 'vue'
import type { WaveTrack } from '../types'

/**
 * 用一组隐藏的 HTMLAudioElement 同步播放原始文件。
 * 播放头走 performance.now() 主时钟，不依赖各元素的 currentTime，避免多轨漂移。
 */
export function useWaveformPlayer(tracks: Ref<WaveTrack[]>) {
  const playing = ref(false)
  const playhead = ref<number | null>(null)
  const rate = ref(1)

  const elements = new Map<string, HTMLAudioElement>()
  let raf = 0
  let baseTime = 0
  let wallStart = 0
  let timers: number[] = []

  function elementFor(track: WaveTrack): HTMLAudioElement {
    let el = elements.get(track.id)
    if (!el) {
      el = new Audio(track.url)
      el.preload = 'auto'
      elements.set(track.id, el)
    }
    return el
  }

  function totalEnd(): number {
    return tracks.value.reduce(
      (max, t) => Math.max(max, t.status === 'ready' ? t.duration + t.offset : 0),
      0
    )
  }

  function clearTimers() {
    timers.forEach((id) => window.clearTimeout(id))
    timers = []
  }

  function cancelRaf() {
    if (raf) cancelAnimationFrame(raf)
    raf = 0
  }

  function pause() {
    playing.value = false
    cancelRaf()
    clearTimers()
    for (const el of elements.values()) el.pause()
  }

  function stop() {
    pause()
    playhead.value = null
  }

  function tick() {
    if (!playing.value) return
    const t = baseTime + ((performance.now() - wallStart) / 1000) * rate.value
    const end = totalEnd()
    if (t >= end) {
      playhead.value = end
      pause()
      return
    }
    playhead.value = t
    raf = requestAnimationFrame(tick)
  }

  async function play(from: number) {
    pause()
    const list = tracks.value.filter((t) => t.status === 'ready')
    if (!list.length) return

    for (const track of list) {
      const el = elementFor(track)
      el.playbackRate = rate.value
      el.volume = track.visible ? 1 : 0
      const local = from - track.offset

      if (local < 0) {
        // 该轨因为正向偏移还没到入场时间，延时启动
        el.pause()
        el.currentTime = 0
        const id = window.setTimeout(() => {
          if (playing.value) void el.play().catch(() => undefined)
        }, (-local / rate.value) * 1000)
        timers.push(id)
      } else if (local >= track.duration) {
        el.pause()
      } else {
        el.currentTime = local
        void el.play().catch(() => undefined)
      }
    }

    baseTime = from
    wallStart = performance.now()
    playing.value = true
    playhead.value = from
    raf = requestAnimationFrame(tick)
  }

  function syncVolumes() {
    for (const track of tracks.value) {
      const el = elements.get(track.id)
      if (el) el.volume = track.visible ? 1 : 0
    }
  }

  function release(id: string) {
    const el = elements.get(id)
    if (!el) return
    el.pause()
    el.removeAttribute('src')
    elements.delete(id)
  }

  function dispose() {
    stop()
    for (const id of Array.from(elements.keys())) release(id)
  }

  watch(
    () => tracks.value.map((t) => `${t.id}:${t.visible}`).join('|'),
    syncVolumes
  )

  watch(rate, () => {
    for (const el of elements.values()) el.playbackRate = rate.value
    if (playing.value && playhead.value !== null) void play(playhead.value)
  })

  onBeforeUnmount(dispose)

  return { playing, playhead, rate, play, pause, stop, release, dispose, totalEnd }
}

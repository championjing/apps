<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from 'vue'
import type { AudioScore, WaveTrack } from '../types'
import { fmtDb, fmtPct, fmtSeconds } from '../utils/scoring'

const props = defineProps<{
  tracks: WaveTrack[]
  scores: Record<string, AudioScore>
  busy: string[]
  beautifying: string[]
  beautifySteps: Record<string, string[]>
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'score', id: string): void
  (e: 'score-all'): void
  (e: 'beautify', id: string): void
}>()

const readyTracks = computed(() => props.tracks.filter((t) => t.status === 'ready'))
const scoredCount = computed(() => readyTracks.value.filter((t) => props.scores[t.id]).length)
const allScored = computed(() => readyTracks.value.length > 0 && scoredCount.value === readyTracks.value.length)
const isBusy = computed(() => (id: string) => props.busy.includes(id))
const isBeautifying = computed(() => (id: string) => props.beautifying.includes(id))

function gradeClass(score: number): string {
  if (score >= 88) return 'good'
  if (score >= 72) return 'fine'
  if (score >= 55) return 'mid'
  return 'bad'
}

function barClass(score: number): string {
  return gradeClass(score)
}

function balanceText(score: AudioScore): string {
  return score.metrics.balanceDb === null ? '单声道' : `±${fmtDb(score.metrics.balanceDb)} dB`
}

function centroidText(score: AudioScore): string {
  const hz = score.textureMetrics.centroidHz
  if (!hz) return '--'
  return hz >= 1000 ? `${(hz / 1000).toFixed(2)} kHz` : `${Math.round(hz)} Hz`
}

function corrText(score: AudioScore): string {
  const c = score.textureMetrics.stereoCorr
  return c === null ? '单声道' : c.toFixed(2)
}

function allTips(score: AudioScore): string[] {
  return [...score.tips, ...score.textureTips]
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close')
}

onMounted(() => window.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))
</script>

<template>
  <div class="score-overlay" @click.self="emit('close')">
    <div class="score-modal" role="dialog" aria-label="音频打分">
      <header class="score-head">
        <div>
          <h2 class="score-title">音频打分</h2>
          <p class="score-sub">
            {{ allScored
              ? `已全部打完（${scoredCount} 条）`
              : `已打分 ${scoredCount} / ${readyTracks.length} 条` }}
            · 纯本地计算
          </p>
        </div>
        <div class="score-head-actions">
          <button class="btn" type="button" :disabled="!readyTracks.length" @click="emit('score-all')">
            {{ allScored ? '全部重打' : '全部打分' }}
          </button>
          <button class="icon-btn" type="button" title="关闭" @click="emit('close')">×</button>
        </div>
      </header>

      <div class="score-list">
        <div
          v-for="track in readyTracks"
          :key="track.id"
          class="score-card"
        >
          <div class="score-card-head">
            <span class="color-dot" :style="{ background: track.color }" />
            <span class="score-name" :title="track.name">{{ track.name }}</span>

            <span v-if="isBusy(track.id)" class="score-state"><span class="spinner" /> 正在打分…</span>
            <template v-else-if="props.scores[track.id]">
              <span class="score-tag">技术</span>
              <span class="score-badge" :class="gradeClass(props.scores[track.id].total)">
                {{ props.scores[track.id].total }}
              </span>
              <span class="score-tag">质感</span>
              <span class="score-badge" :class="gradeClass(props.scores[track.id].textureTotal)">
                {{ props.scores[track.id].textureTotal }}
              </span>
            </template>
            <span v-else class="score-state dim">未打分</span>

            <button
              class="text-btn score-btn"
              type="button"
              :disabled="isBusy(track.id)"
              @click="emit('score', track.id)"
            >
              {{ props.scores[track.id] ? '重打' : '打分' }}
            </button>
            <button
              class="text-btn score-btn beauty-btn"
              type="button"
              :disabled="!props.scores[track.id] || isBeautifying(track.id)"
              :title="props.scores[track.id] ? '按打分结果自适应处理，导出 16-bit WAV（默认存到第一次选择的文件夹）' : '先打分才能美化'"
              @click="emit('beautify', track.id)"
            >
              {{ isBeautifying(track.id) ? '导出中…' : '✨ 美化导出' }}
            </button>
          </div>

          <template v-if="props.scores[track.id]">
            <div class="dim-group">
              <span class="dim-caption">技术 · {{ props.scores[track.id].grade }}</span>
              <div class="dim-row">
                <div
                  v-for="dim in props.scores[track.id].dimensions"
                  :key="dim.key"
                  class="dim-cell"
                >
                  <span class="dim-label">{{ dim.label }}</span>
                  <span class="dim-track">
                    <span class="dim-fill" :class="barClass(dim.score)" :style="{ width: `${dim.score}%` }" />
                  </span>
                  <span class="dim-score">{{ dim.score }}</span>
                </div>
              </div>
            </div>

            <div class="dim-group">
              <span class="dim-caption">质感 · {{ props.scores[track.id].textureGrade }}</span>
              <div class="dim-row">
                <div
                  v-for="dim in props.scores[track.id].textureDimensions"
                  :key="dim.key"
                  class="dim-cell"
                >
                  <span class="dim-label">{{ dim.label }}</span>
                  <span class="dim-track">
                    <span class="dim-fill" :class="barClass(dim.score)" :style="{ width: `${dim.score}%` }" />
                  </span>
                  <span class="dim-score">{{ dim.score }}</span>
                </div>
              </div>
            </div>

            <div class="metric-grid">
              <span class="metric" title="混音到单声道后的 RMS 响度">响度 <b>{{ fmtDb(props.scores[track.id].metrics.rmsDb) }}</b> dBFS</span>
              <span class="metric" title="绝对峰值">峰值 <b>{{ fmtDb(props.scores[track.id].metrics.peakDb) }}</b> dBFS</span>
              <span class="metric" title="峰值与平均响度之差">动态 <b>{{ fmtDb(props.scores[track.id].metrics.crestDb) }}</b> dB</span>
              <span class="metric" title="有声段里最安静的部分">底噪 <b>{{ fmtDb(props.scores[track.id].metrics.noiseFloorDb) }}</b> dBFS</span>
              <span class="metric">静音 <b>{{ fmtPct(props.scores[track.id].metrics.silenceRatio) }}</b></span>
              <span class="metric" title="被削平的样本总时长">削波 <b>{{ fmtSeconds(props.scores[track.id].metrics.clippedSeconds) }}</b></span>
              <span class="metric">直流 <b>{{ props.scores[track.id].metrics.dcOffset.toFixed(4) }}</b></span>
              <span class="metric">
                平衡 <b>{{ balanceText(props.scores[track.id]) }}</b>
              </span>
              <span class="metric" title="频谱能量重心，低则发闷、高则发刺">质心 <b>{{ centroidText(props.scores[track.id]) }}</b></span>
              <span class="metric" title="左右声道相关系数，过低可能是反相">相位 <b>{{ corrText(props.scores[track.id]) }}</b></span>
            </div>

            <ul v-if="allTips(props.scores[track.id]).length" class="tip-list">
              <li v-for="(tip, i) in allTips(props.scores[track.id])" :key="i">{{ tip }}</li>
            </ul>
            <p v-else class="tip-ok">各项指标都在健康区间，没发现明显问题。</p>

            <p v-if="props.beautifySteps[track.id]" class="beauty-done">
              已美化导出：{{ props.beautifySteps[track.id].join('；') }}
            </p>
          </template>
        </div>
      </div>

      <footer class="score-foot">
        技术分看响度、削波、底噪等硬指标；质感分来自频谱分析（质心、频带分布、平坦度），按口播场景的标准评。全部在本机计算，文件不会离开浏览器。
      </footer>
    </div>
  </div>
</template>

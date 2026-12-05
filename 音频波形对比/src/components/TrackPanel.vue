<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { WaveTrack } from '../types'
import { formatBytes, formatTime, fileBaseName } from '../utils/format'

const props = defineProps<{
  tracks: WaveTrack[]
  parsingCount: number
  alignMode: boolean
  selectedId: string | null
}>()

const emit = defineEmits<{
  (e: 'add', files: File[], hideNew: boolean): void
  (e: 'remove', id: string): void
  (e: 'toggle', id: string): void
  (e: 'move', id: string, direction: -1 | 1): void
  (e: 'offset', id: string, value: number): void
  (e: 'select', id: string): void
  (e: 'anchor', id: string, value: number): void
  (e: 'anchor-from-playhead', id: string): void
  (e: 'set-visible-many', ids: string[], visible: boolean): void
  (e: 'set-all-visible', visible: boolean): void
  (e: 'invert-visible'): void
  (e: 'clear'): void
}>()

const fileInput = ref<HTMLInputElement | null>(null)
const dragOver = ref(false)
/** 勾选后再选文件：文件照常解码，但波形先不显示 */
const hideNew = ref(false)
const checkedIds = ref<string[]>([])

const checkedCount = computed(() => checkedIds.value.length)
const allChecked = computed(
  () => props.tracks.length > 0 && checkedCount.value === props.tracks.length
)
const visibleCount = computed(() => props.tracks.filter((t) => t.visible).length)

function toggleCheck(id: string, value: boolean) {
  checkedIds.value = value
    ? Array.from(new Set([...checkedIds.value, id]))
    : checkedIds.value.filter((item) => item !== id)
}

function onCheckChange(event: Event, id: string) {
  toggleCheck(id, (event.target as HTMLInputElement).checked)
}

function toggleCheckAll(event: Event) {
  checkedIds.value = (event.target as HTMLInputElement).checked
    ? props.tracks.map((t) => t.id)
    : []
}

function setCheckedVisible(visible: boolean) {
  if (!checkedIds.value.length) return
  emit('set-visible-many', checkedIds.value.slice(), visible)
}

// 文件被删除后，勾选项里不留失效 id
watch(
  () => props.tracks.map((t) => t.id).join('|'),
  () => {
    const existing = new Set(props.tracks.map((t) => t.id))
    checkedIds.value = checkedIds.value.filter((id) => existing.has(id))
  }
)

const MEDIA_EXT = /\.(mp4|mov|m4v|webm|mkv|avi|mts|m2ts|mp3|wav|m4a|aac|flac|ogg|oga|opus|3gp|wmv|flv)$/i

function isMedia(file: File): boolean {
  return file.type.startsWith('video/') || file.type.startsWith('audio/') || MEDIA_EXT.test(file.name)
}

function handleFiles(list: FileList | File[] | null) {
  if (!list) return
  const files = Array.from(list).filter(isMedia)
  if (files.length) emit('add', files, hideNew.value)
}

function onDrop(event: DragEvent) {
  dragOver.value = false
  handleFiles(event.dataTransfer?.files ?? null)
}

function onInputChange(event: Event) {
  const input = event.target as HTMLInputElement
  handleFiles(input.files)
  input.value = ''
}

function onOffsetInput(event: Event, id: string) {
  const value = Number((event.target as HTMLInputElement).value)
  emit('offset', id, Number.isFinite(value) ? value : 0)
}

function onAnchorInput(event: Event, id: string) {
  const value = Number((event.target as HTMLInputElement).value)
  emit('anchor', id, Number.isFinite(value) ? Math.max(0, value) : 0)
}

function openPicker() {
  fileInput.value?.click()
}

defineExpose({ openPicker })
</script>

<template>
  <aside class="sidebar">
    <div
      class="dropzone"
      :class="{ 'is-over': dragOver }"
      @dragover.prevent="dragOver = true"
      @dragenter.prevent="dragOver = true"
      @dragleave.prevent="dragOver = false"
      @drop.prevent="onDrop"
      @click="fileInput?.click()"
    >
      <div class="drop-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 16V4m0 0L8 8m4-4 4 4" />
          <path d="M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3" />
        </svg>
      </div>
      <div class="drop-title">拖入视频文件</div>
      <div class="drop-hint">或点击选择，支持一次选多个</div>
      <div class="drop-hint dim">MP4 / MOV / WebM，也可直接放音频文件</div>
      <input
        ref="fileInput"
        class="visually-hidden"
        type="file"
        multiple
        accept="video/*,audio/*,.mp4,.mov,.m4v,.webm,.mkv,.mp3,.wav,.m4a,.aac,.flac,.ogg"
        @click.stop
        @change="onInputChange"
      />
    </div>

    <label class="hide-new-switch" title="勾选后再选择文件：文件照常解析，但波形先隐藏，需要时再逐条打开">
      <input v-model="hideNew" type="checkbox" />
      <span>新加入的文件先隐藏</span>
    </label>

    <div class="section-head">
      <span class="section-title">音轨列表</span>
      <span class="section-count">{{ props.tracks.length }}</span>
      <button
        v-if="props.tracks.length"
        class="text-btn danger"
        type="button"
        title="移除全部"
        @click="emit('clear')"
      >
        清空
      </button>
    </div>

    <div v-if="props.tracks.length" class="batch-bar">
      <div class="batch-row">
        <label class="check-all" title="全选 / 取消全选">
          <input type="checkbox" :checked="allChecked" @change="toggleCheckAll" />
        </label>
        <span class="batch-count">已选 {{ checkedCount }}</span>
        <button
          class="text-btn"
          type="button"
          :disabled="!checkedCount"
          title="隐藏勾选的文件：波形不显示，播放时也不出声"
          @click="setCheckedVisible(false)"
        >
          隐藏选中
        </button>
        <button
          class="text-btn"
          type="button"
          :disabled="!checkedCount"
          title="显示勾选的文件"
          @click="setCheckedVisible(true)"
        >
          显示选中
        </button>
      </div>
      <div class="batch-row">
        <span class="batch-stat">{{ visibleCount }} 显示 / {{ props.tracks.length - visibleCount }} 隐藏</span>
        <button class="text-btn" type="button" title="显示所有文件" @click="emit('set-all-visible', true)">全显</button>
        <button class="text-btn" type="button" title="隐藏所有文件" @click="emit('set-all-visible', false)">全隐</button>
        <button class="text-btn" type="button" title="把当前显示与隐藏互换" @click="emit('invert-visible')">反选</button>
      </div>
    </div>

    <div v-if="!props.tracks.length" class="side-placeholder">
      还没有文件。加入两个以上视频，波形会叠在同一条时间轴上。
    </div>

    <div v-else class="track-list">
      <div
        v-for="(track, index) in props.tracks"
        :key="track.id"
        class="track-item"
        :class="{
          'is-hidden': !track.visible,
          'is-error': track.status === 'error',
          'is-selectable': props.alignMode,
          'is-selected': props.alignMode && props.selectedId === track.id,
          'is-checked': checkedIds.includes(track.id),
        }"
        @click="emit('select', track.id)"
      >
        <div class="track-head">
          <label class="track-check" title="勾选后可批量隐藏或显示" @click.stop>
            <input
              type="checkbox"
              :checked="checkedIds.includes(track.id)"
              @change="onCheckChange($event, track.id)"
            />
          </label>
          <span class="color-dot" :style="{ background: track.color }" />
          <span class="track-name" :title="track.name">{{ fileBaseName(track.name) }}</span>
          <span v-if="props.alignMode && props.selectedId === track.id" class="ref-tag">基准</span>
          <button
            class="icon-btn"
            type="button"
            :title="track.visible ? '隐藏波形' : '显示波形'"
            @click.stop="emit('toggle', track.id)"
          >
            <svg v-if="track.visible" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6-10-6-10-6Z" /><circle cx="12" cy="12" r="2.6" />
            </svg>
            <svg v-else viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3 3l18 18" /><path d="M10.6 6.2A10.8 10.8 0 0 1 12 6c6.4 0 10 6 10 6a17 17 0 0 1-3.2 3.6M6.2 7.9A17 17 0 0 0 2 12s3.6 6 10 6a10.6 10.6 0 0 0 4-.8" />
            </svg>
          </button>
          <button
            class="icon-btn"
            type="button"
            title="删除"
            @click.stop="emit('remove', track.id)"
          >
            <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M4 7h16M9 7V4h6v3m-8 0 1 13h8l1-13" />
            </svg>
          </button>
        </div>

        <div v-if="track.status === 'parsing'" class="track-meta parsing">
          <span class="spinner" /> 正在解析音轨…
        </div>
        <div v-else-if="track.status === 'error'" class="track-error">{{ track.error }}</div>
        <template v-else>
          <div class="track-meta">
            <span>{{ formatTime(track.duration, true) }}</span>
            <span class="meta-dot">·</span>
            <span>{{ track.channels === 1 ? '单声道' : track.channels === 2 ? '立体声' : `${track.channels} 声道` }}</span>
            <span class="meta-dot">·</span>
            <span>{{ (track.sampleRate / 1000).toFixed(1) }} kHz</span>
          </div>
          <div class="track-bottom">
            <label class="offset-label" title="正值让波形右移，负值左移，用来手动对齐">
              偏移
              <input
                class="offset-input"
                type="number"
                step="0.01"
                :value="track.offset"
                @change="onOffsetInput($event, track.id)"
              />
              s
            </label>
            <span class="track-size">{{ formatBytes(track.size) }}</span>
            <div class="order-btns">
              <button class="icon-btn tiny" type="button" :disabled="index === props.tracks.length - 1" title="提高绘制层级（画在上层）" @click="emit('move', track.id, 1)">↑</button>
              <button class="icon-btn tiny" type="button" :disabled="index === 0" title="降低绘制层级" @click="emit('move', track.id, -1)">↓</button>
            </div>
          </div>
          <div v-if="props.alignMode" class="anchor-row">
            <span class="anchor-caption">声音起点</span>
            <input
              class="offset-input"
              type="number"
              min="0"
              step="0.001"
              :value="track.anchor.toFixed(3)"
              title="该轨自己的时间轴上，声音开始的位置（秒）"
              @change="onAnchorInput($event, track.id)"
            />
            <span class="anchor-source" :class="{ manual: track.anchorManual }">
              {{ track.anchorManual ? '手动' : '自动' }}
            </span>
            <button
              class="text-btn"
              type="button"
              title="把当前播放头所在位置设为这条轨的声音起点"
              @click="emit('anchor-from-playhead', track.id)"
            >
              用播放头
            </button>
          </div>
        </template>
      </div>
    </div>

    <div class="side-note">
      <p v-if="props.parsingCount > 0"><span class="spinner" /> 队列中还有 {{ props.parsingCount }} 个文件待解析</p>
      <p>文件只在本地浏览器里解码，不会上传到任何服务器。</p>
      <p>大文件解码时会短暂占用较多内存，长视频建议先裁出要对比的片段。</p>
    </div>
  </aside>
</template>

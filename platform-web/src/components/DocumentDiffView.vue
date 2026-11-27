<script setup lang="ts">
import { computed, ref } from 'vue'
import { diffParagraphs } from '@/editor/textDiff'

const props = defineProps<{ before: string[]; after: string[]; beforeLabel: string; afterLabel: string }>()
const onlyChanges = ref(true)
const rows = computed(() => diffParagraphs(props.before.map(text => text.trim()).filter(Boolean), props.after.map(text => text.trim()).filter(Boolean)))
const counts = computed(() => ({
  changed: rows.value.filter(row => row.kind === 'changed').length,
  added: rows.value.filter(row => row.kind === 'added').length,
  removed: rows.value.filter(row => row.kind === 'removed').length,
}))
const visible = computed(() => onlyChanges.value ? rows.value.filter(row => row.kind !== 'same') : rows.value)
</script>

<template>
  <div class="doc-diff">
    <header>
      <b>{{ beforeLabel }} → {{ afterLabel }}</b>
      <small>修改 {{ counts.changed }} 段 · 新增 {{ counts.added }} 段 · 删除 {{ counts.removed }} 段</small>
      <label><input v-model="onlyChanges" type="checkbox"> 只看变化</label>
    </header>
    <p v-if="!visible.length" class="doc-diff-empty">两份文稿内容一致。</p>
    <div class="doc-diff-body">
      <p v-for="(row, index) in visible" :key="index" :class="`row-${row.kind}`">
        <i>{{ row.kind === 'changed' ? '改' : row.kind === 'added' ? '增' : row.kind === 'removed' ? '删' : '' }}</i>
        <span><template v-for="(part, k) in row.parts" :key="k"><ins v-if="part.kind === 'added'">{{ part.text }}</ins><del v-else-if="part.kind === 'removed'">{{ part.text }}</del><template v-else>{{ part.text }}</template></template></span>
      </p>
    </div>
  </div>
</template>

<style scoped>
.doc-diff header{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin-bottom:10px;font-size:13px}
.doc-diff header small{color:#6b7280}
.doc-diff header label{margin-left:auto;font-size:13px;color:#4b5563}
.doc-diff-body{max-height:56vh;overflow:auto;border:1px solid #e5e7eb;border-radius:8px}
.doc-diff-body p{display:grid;grid-template-columns:24px 1fr;gap:6px;margin:0;padding:8px 12px;border-bottom:1px solid #f0f0f0;font-size:14px;line-height:1.8;white-space:pre-wrap}
.doc-diff-body i{font-style:normal;font-size:12px;color:#9ca3af}
.row-changed{background:#fffbeb}.row-added{background:#f0fdf4}.row-removed{background:#fef2f2}
ins{background:#c9f0d5;color:#166534;text-decoration:none}
del{background:#fde0dd;color:#b42318}
.doc-diff-empty{color:#6b7280;font-size:14px}
</style>

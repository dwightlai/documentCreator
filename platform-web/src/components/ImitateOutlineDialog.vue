<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { listKnowledgeDocuments, listKnowledgeSources, readKnowledgeDocument, type KnowledgeDocument, type KnowledgeSource } from '@/api/knowledge'
import { imitateOutline } from '@/api/writing'

const open = defineModel<boolean>({ required: true })
const props = defineProps<{ taskId: string }>()
const emit = defineEmits<{ created: [outline: unknown] }>()
const mode = ref<'knowledge' | 'paste'>('knowledge')
const sources = ref<KnowledgeSource[]>([])
const sourceId = ref('')
const documents = ref<KnowledgeDocument[]>([])
const documentId = ref('')
const sampleTitle = ref('')
const sampleText = ref('')
const busy = ref(false)
const headingCount = computed(() => sampleText.value.split(/\n|(?<=[。；！？])/).filter(line => /^\s*[一二三四五六七八九十]{1,3}、/.test(line)).length)

function fail(error: unknown) {
  const err = error as { response?: { data?: { message?: string } }; message?: string }
  ElMessage.error(err.response?.data?.message || err.message || '请求失败')
}
watch(open, async value => {
  if (!value || sources.value.length) return
  try {
    sources.value = await listKnowledgeSources()
    sourceId.value = sources.value[0]?.id ?? ''
  } catch (error) { fail(error) }
})
watch(sourceId, async id => {
  documents.value = []
  documentId.value = ''
  if (!id) return
  try { documents.value = await listKnowledgeDocuments(id) } catch (error) { fail(error) }
})
watch(documentId, async id => {
  if (!id) return
  busy.value = true
  try {
    const { document, chunks } = await readKnowledgeDocument(sourceId.value, id)
    let end = 0
    let text = ''
    for (const chunk of [...chunks].sort((a, b) => a.chunkOrder - b.chunkOrder)) {
      const skip = Math.max(0, end - chunk.startPosition)
      text += chunk.chunkText.slice(skip)
      end = Math.max(end, chunk.endPosition)
    }
    sampleTitle.value = document.documentTitle
    sampleText.value = text
  } catch (error) { fail(error) }
  finally { busy.value = false }
})
async function submit() {
  if (!sampleText.value.trim()) { ElMessage.warning('请先选择或粘贴范文'); return }
  busy.value = true
  try {
    emit('created', await imitateOutline(props.taskId, { sampleTitle: sampleTitle.value || undefined, sampleText: sampleText.value }))
    open.value = false
  } catch (error) { fail(error) }
  finally { busy.value = false }
}
</script>

<template>
  <el-dialog :model-value="open" title="仿写范文" width="760px" @close="open = false">
    <div v-loading="busy" class="imitate">
      <p class="hint">按范文的层次结构生成新提纲，每节附范文写法摘录。生成正文时只模仿结构和写法，事实仍以本任务材料为准。</p>
      <div class="tabs">
        <label><input v-model="mode" type="radio" value="knowledge"> 从知识库选择</label>
        <label><input v-model="mode" type="radio" value="paste"> 粘贴范文</label>
      </div>
      <div v-if="mode === 'knowledge'" class="pick">
        <select v-model="sourceId"><option v-for="item in sources" :key="item.id" :value="item.id">{{ item.sourceName }}</option></select>
        <select v-model="documentId"><option value="" disabled>选择范文</option><option v-for="item in documents" :key="item.id" :value="item.id">{{ item.documentTitle }}（{{ item.usageType }}）</option></select>
      </div>
      <input v-model="sampleTitle" class="title" placeholder="范文标题（可选）">
      <textarea v-model="sampleText" rows="12" placeholder="范文正文，需包含“一、”“（一）”等层次标题"></textarea>
      <small>识别到一级标题 {{ headingCount }} 个</small>
    </div>
    <template #footer>
      <button type="button" @click="open = false">取消</button>
      <button type="button" :disabled="busy || headingCount < 2" @click="submit">生成提纲新版本</button>
    </template>
  </el-dialog>
</template>

<style scoped>
.imitate { display:grid; gap:10px; }
.hint { margin:0; color:#6b7280; font-size:13px; }
.tabs label { margin-right:16px; font-size:13px; }
.pick { display:grid; grid-template-columns:1fr 2fr; gap:8px; }
select, .title, textarea { width:100%; padding:6px 8px; border:1px solid #d1d5db; border-radius:6px; font:inherit; box-sizing:border-box; }
textarea { resize:vertical; line-height:1.7; }
small { color:#6b7280; }
</style>

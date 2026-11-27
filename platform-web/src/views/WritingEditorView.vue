<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppShell from '@/components/AppShell.vue'
import RichParagraphEditor from '@/components/RichParagraphEditor.vue'
import SelectionRewriteDialog from '@/components/SelectionRewriteDialog.vue'
import ParagraphComments from '@/components/ParagraphComments.vue'
import ParagraphSuggestions from '@/components/ParagraphSuggestions.vue'
import TypesetDialog from '@/components/TypesetDialog.vue'
import DocumentAssistDialog from '@/components/DocumentAssistDialog.vue'
import OutlineEditorDialog from '@/components/OutlineEditorDialog.vue'
import DocumentDiffView from '@/components/DocumentDiffView.vue'
import ImitateOutlineDialog from '@/components/ImitateOutlineDialog.vue'
import { useDict } from '@/composables/useDict'
import { toEditorDoc, type SelectionRewrite } from '@/editor/richText'
const { options: authorityOptions } = useDict('material_authority', ['正式公文', '权威资料', '内部资料', '参考资料'])
const { options: usageModeOptions } = useDict('material_usage_mode', ['全文参考', '指定片段', '仅作背景'])
const { options: citationPurposeOptions } = useDict('material_citation_purpose', ['事实依据', '政策依据', '案例参考', '表达参考'])
import type { JSONContent } from '@tiptap/vue-3'
import { initiateReview } from '@/api/review'
import { searchKnowledge, readKnowledgeDocument, listKnowledgeSources, listKnowledgeDocuments, type KnowledgeSource, type KnowledgeHit, type KnowledgeChunk, type KnowledgeDocument } from '@/api/knowledge'
import { isConflict } from '@/api/http'
import {
  acquireEditLease,
  attachKnowledgeMaterial,
  confirmOutline,
  createWritingMaterial,
  deleteWritingMaterial,
  downloadWritingDocument,
  generateOutline,
  getCurrentOutline,
  checkSubmission,
  submitToOa,
  type SubmissionCheck,
  getAiDisclosure,
  listDocumentVersions,
  getDocumentVersion,
  protectDocumentVersion,
  restoreDocumentVersion,
  type DocumentVersion,
  getWritingDocument,
  rebuildWritingDocument,
  getWritingTask,
  listWritingMaterials,
  releaseEditLease,
  setParagraphLock,
  snapshotWritingMaterials,
  generateDocumentSection,
  updateDocumentParagraph,
  deleteDocumentParagraph,
  updateWritingMaterial,
  uploadWritingMaterial,
  type DocumentParagraph,
  type OutlineNode,
  type WritingDocument,
  type WritingMaterial,
  type WritingOutline,
  type WritingTask,
  requestSelectionCandidates,
  listDocumentComments,
  createDocumentComment,
  updateDocumentComment,
  deleteDocumentComment,
  resolveDocumentComment,
  type CommentType,
  type DocumentComment,
  listSuggestions,
  createSuggestion,
  acceptSuggestion,
  rejectSuggestion,
  type DocumentSuggestion,
  type SelectionCandidate,
  type SelectionOperation,
  listKnowledgeSelections, selectKnowledge, removeKnowledgeSelection, draftFromKnowledge, insertFromKnowledge, listDocumentCitations, confirmKnowledgeCitation, type KnowledgeSelection, type DocumentCitation,
} from '@/api/writing'

const route = useRoute()
const router = useRouter()
const taskId = computed(() => String(route.params.taskId))
const task = ref<WritingTask>()
const materials = ref<WritingMaterial[]>([])
const outline = ref<WritingOutline>()
const document = ref<WritingDocument>()
const citations = ref<DocumentCitation[]>([])
const pendingKnowledgeCitations = computed(() => citations.value.filter(item=>item.knowledgeDocumentId && item.reviewStatus==='待复核'))
async function locatePendingCitation() {
  const citation=pendingKnowledgeCitations.value[0]
  const paragraph=document.value?.paragraphs.find(item=>item.id===citation?.paragraphId)
  if(!paragraph) return
  selectedParagraphId.value=paragraph.id; selectedNodeId.value=paragraph.outlineNodeId
  await nextTick()
  const column=documentColumnRef.value
  const target=[...(column?.querySelectorAll<HTMLElement>('[data-paragraph-id]') || [])].find(item=>item.dataset.paragraphId===paragraph.id)
  if(column&&target) column.scrollTo({top:column.scrollTop+target.getBoundingClientRect().top-column.getBoundingClientRect().top-20,behavior:'smooth'})
}
const citationDialog = ref(false)
const citationCurrent = ref<DocumentCitation>()
const citationFragment = ref('')
const citationSourceExcerpt = ref('')
async function confirmCitation() {
  if(!citationCurrent.value || !selectedParagraph.value) return
  const start=selectedParagraph.value.plainText.indexOf(citationFragment.value)
  if(start<0 || !citationSourceExcerpt.value.trim()) { ElMessage.warning('请填写当前段落中的具体表述和对应的原文摘录'); return }
  try {
    await confirmKnowledgeCitation(taskId.value,citationCurrent.value.id,{citedFragment:citationFragment.value,sourceExcerpt:citationSourceExcerpt.value.trim(),positionStart:start,positionEnd:start+citationFragment.value.length,confirmed:true})
    citations.value=await listDocumentCitations(taskId.value); citationDialog.value=false; ElMessage.success('引用已核对')
  } catch(error) { ElMessage.error(message(error)) }
}
function openCitation(citation:DocumentCitation) {
  citationCurrent.value=citation; citationFragment.value=citation.citedFragment; citationSourceExcerpt.value=citation.sourceExcerpt || ''; citationDialog.value=true
}
watch(() => document.value?.currentVersion, async (version) => {
  if (!version) { citations.value=[]; return }
  try { citations.value=await listDocumentCitations(taskId.value) } catch { citations.value=[] }
})
const selectedNodeId = ref('')
const selectedParagraphId = ref('')
const evidenceQuery = ref('')
const evidenceHits = ref<KnowledgeHit[]>([])
const evidenceSources = ref<KnowledgeSource[]>([])
const evidenceSourceId = ref('')
const evidenceDocuments = ref<KnowledgeDocument[]>([])
const evidenceDocument = ref<KnowledgeDocument>()
const evidenceChunks = ref<KnowledgeChunk[]>([])
const evidenceLoading = ref(false)
function evidenceUnavailable(doc:Pick<KnowledgeDocument,'verificationStatus'|'completeness'|'usageType'|'validityStatus'>) { return doc.verificationStatus!=='已核验'||doc.completeness==='来源索引'||doc.usageType==='待分类'||(doc.usageType==='规范依据'&&doc.validityStatus!=='现行') }
const evidenceFilteredDocuments = computed(() => evidenceDocuments.value.filter(doc => !evidenceQuery.value.trim() || `${doc.documentTitle} ${doc.publisher || ''} ${doc.documentNumber || ''}`.toLowerCase().includes(evidenceQuery.value.trim().toLowerCase())))
const evidenceSelectableHits = computed(() => evidenceHits.value)
const canSelectEvidence = computed(() => Boolean(selectedNodeId.value))
const evidencePendingHits = ref<KnowledgeHit[]>([])
const evidencePendingPreview = computed(() => {
  if (!evidencePendingHits.value.length) return ''
  const text = evidencePendingHits.value.map(hit => hit.snippet).join('\n')
  return text.slice(0, 300)
})
const evidenceReason = ref('')
const evidenceSelectHint = ref('')
const evidenceConfirmRef = ref<HTMLElement>()
const evidenceSelections = ref<KnowledgeSelection[]>([])
const evidenceCurrent = ref<KnowledgeSelection>()
const evidenceText = ref('')
const evidenceInstruction = ref('')
const evidenceMode = ref<'原文摘录'|'起草表述'>('原文摘录')
const evidenceBusy = ref(false)
watch(selectedNodeId, async nodeId => {
  evidenceCurrent.value=undefined
  evidenceSelections.value=[]
  if (!nodeId) return
  try { evidenceSelections.value=await listKnowledgeSelections(taskId.value,nodeId) } catch { evidenceSelections.value=[] }
})
async function openEvidence(scope:'通篇'|'本节' = '本节') {
  materialScope.value = scope
  editingMaterial.value = undefined
  materialFile.value = undefined
  materialForm.sourceType = '知识库'
  materialDialog.value = true
  try {
    evidenceSelections.value = selectedNodeId.value ? await listKnowledgeSelections(taskId.value, selectedNodeId.value) : []
    evidenceSources.value = await listKnowledgeSources()
    if (!evidenceSourceId.value && evidenceSources.value.length) evidenceSourceId.value = evidenceSources.value[0]!.id
    if (evidenceSourceId.value) await browseEvidenceSource()
  }
  catch (error) { ElMessage.error(message(error)) }
}
async function browseEvidenceSource() {
  evidenceDocument.value = undefined; evidenceChunks.value = []
  if (!evidenceSourceId.value) { evidenceDocuments.value = []; return }
  evidenceLoading.value = true
  try { evidenceDocuments.value = await listKnowledgeDocuments(evidenceSourceId.value) }
  catch (error) { ElMessage.error(message(error)) }
  finally { evidenceLoading.value = false }
}
async function browseEvidenceDocument(doc:KnowledgeDocument) {
  evidenceLoading.value = true
  try {
    const result = await readKnowledgeDocument(doc.sourceId,doc.id)
    evidenceDocument.value = result.document; evidenceChunks.value = result.chunks
  } catch (error) { ElMessage.error(message(error)) }
  finally { evidenceLoading.value = false }
}
function evidenceChunkHit(doc:KnowledgeDocument,chunk:KnowledgeChunk):KnowledgeHit {
  const source = evidenceSources.value.find(item=>item.id===doc.sourceId)
  return {sourceId:doc.sourceId,sourceName:source?.sourceName || '',documentId:doc.id,documentTitle:doc.documentTitle,chunkId:chunk.id,chunkOrder:chunk.chunkOrder,snippet:chunk.chunkText,authorityLevel:doc.authorityLevel,permissionLevel:doc.permissionLevel,score:1,fileHash:doc.originalFileHash,usageType:doc.usageType,completeness:doc.completeness,verificationStatus:doc.verificationStatus,validityStatus:doc.validityStatus,documentVersion:doc.documentVersion}
}
async function findEvidence() {
  if (evidenceQuery.value.trim().length < 2) { ElMessage.info('搜正文请至少输入 2 个字；按库浏览文档无需输入关键词'); return }
  try { evidenceHits.value = await searchKnowledge(evidenceQuery.value.trim()) }
  catch (error) { ElMessage.error(message(error)) }
}
async function chooseEvidence(hit:KnowledgeHit) {
  if (materialScope.value === '本节' && !canSelectEvidence.value) { evidenceSelectHint.value = '请先在左侧提纲中点选一个章节'; return }
  evidenceSelectHint.value = ''
  evidencePendingHits.value = [hit]
  evidenceReason.value = materialScope.value === '通篇' ? '通篇参考' : (selectedNode.value ? `用于「${selectedNode.value.title}」` : '')
  await nextTick()
  evidenceConfirmRef.value?.scrollIntoView({behavior:'smooth',block:'nearest'})
}
async function chooseEvidenceDocument() {
  if (!evidenceDocument.value || !evidenceChunks.value.length) return
  if (materialScope.value === '本节' && !canSelectEvidence.value) { evidenceSelectHint.value = '请先在左侧提纲中点选一个章节'; return }
  evidenceSelectHint.value = ''
  evidencePendingHits.value = evidenceChunks.value.map(chunk => evidenceChunkHit(evidenceDocument.value!, chunk))
  evidenceReason.value = materialScope.value === '通篇' ? '通篇参考' : (selectedNode.value ? `用于「${selectedNode.value.title}」` : '')
  await nextTick()
  evidenceConfirmRef.value?.scrollIntoView({behavior:'smooth',block:'nearest'})
}
async function attachKnowledgeReference(doc:KnowledgeDocument,chunk?:KnowledgeChunk) {
  if (materialScope.value === '本节' && !selectedNodeId.value) { evidenceSelectHint.value='请先点选一个章节'; return }
  try {
    await attachKnowledgeMaterial(taskId.value,{sourceId:doc.sourceId,documentId:doc.id,chunkId:chunk?.id,outlineNodeId:materialScope.value==='本节'?selectedNodeId.value:undefined})
    materials.value=await listWritingMaterials(taskId.value)
    evidenceSelectHint.value=''
    ElMessage.success(chunk?'已加入片段，待核验资料仅供参考':'已加入整篇，待核验资料仅供参考')
  } catch(error) { evidenceSelectHint.value=message(error); ElMessage.error(message(error)) }
}
async function attachKnowledgeHit(hit:KnowledgeHit) {
  if (materialScope.value === '本节' && !selectedNodeId.value) { evidenceSelectHint.value='请先点选一个章节'; return }
  try {
    await attachKnowledgeMaterial(taskId.value,{sourceId:hit.sourceId,documentId:hit.documentId,chunkId:hit.chunkId,outlineNodeId:materialScope.value==='本节'?selectedNodeId.value:undefined})
    materials.value=await listWritingMaterials(taskId.value)
    evidenceSelectHint.value=''
    ElMessage.success('已加入片段，作为参考资料')
  } catch(error) { evidenceSelectHint.value=message(error); ElMessage.error(message(error)) }
}
async function confirmEvidenceSelection() {
  const hits = evidencePendingHits.value
  if (!hits.length) return
  if (materialScope.value === '本节' && !selectedNodeId.value) { evidenceSelectHint.value = '请先选择章节'; return }
  if (!evidenceReason.value.trim()) { evidenceSelectHint.value = '请填写选用理由'; return }
  evidenceSelectHint.value = ''
  try {
    if (materialScope.value === '通篇') {
      await attachKnowledgeMaterial(taskId.value,{sourceId:hits[0]!.sourceId,documentId:hits[0]!.documentId,chunkId:hits.length===1?hits[0]!.chunkId:undefined})
      materials.value = await listWritingMaterials(taskId.value)
      evidencePendingHits.value = []
      ElMessage.success('已加入通篇参考材料；仅供查阅，不参与自动生成')
      return
    }
    let item:KnowledgeSelection | undefined
    let added = 0
    for (const hit of hits) {
      try {
        item = await selectKnowledge(taskId.value,{outlineNodeId:selectedNodeId.value,sourceId:hit.sourceId,documentId:hit.documentId,chunkId:hit.chunkId,usageType:hit.usageType,selectionReason:evidenceReason.value.trim(),applicabilityConfirmed:true})
        added += 1
      } catch (error) { if (!isConflict(error)) throw error }
    }
    evidenceSelections.value = await listKnowledgeSelections(taskId.value,selectedNodeId.value)
    evidencePendingHits.value = []
    if (item) { evidenceCurrent.value = item; evidenceText.value = item.excerpt; evidenceMode.value=item.completeness==='本地原文可用'&&item.usageType!=='写法参考'?'原文摘录':'起草表述' }
    ElMessage.success(added ? (hits.length > 1 ? `已选用整篇（新增 ${added} 个片段）` : '已选用本节依据') : '所选片段均已在本节选用')
  } catch (error) { evidenceSelectHint.value = message(error); ElMessage.error(message(error)) }
}
async function readEvidence(hit:KnowledgeHit) {
  try {
    const result = await readKnowledgeDocument(hit.sourceId,hit.documentId)
    evidenceSourceId.value = hit.sourceId
    evidenceDocuments.value = await listKnowledgeDocuments(hit.sourceId)
    evidenceDocument.value = result.document
    evidenceChunks.value = result.chunks
  }
  catch(error) { ElMessage.error(message(error)) }
}
async function forgetEvidence(item:KnowledgeSelection) {
  try { await removeKnowledgeSelection(taskId.value,item.id); evidenceSelections.value = await listKnowledgeSelections(taskId.value,selectedNodeId.value); if(evidenceCurrent.value?.id===item.id) evidenceCurrent.value=undefined }
  catch(error) { ElMessage.error(message(error)) }
}
async function draftEvidence() {
  if(!evidenceCurrent.value) return
  evidenceBusy.value=true
  try { const result=await draftFromKnowledge(taskId.value,evidenceCurrent.value.id,evidenceInstruction.value); evidenceText.value=result.text; evidenceMode.value='起草表述' }
  catch(error) { ElMessage.error(message(error)) }
  finally { evidenceBusy.value=false }
}
async function insertEvidence() {
  if(!evidenceCurrent.value || !evidenceText.value.trim()) return
  evidenceBusy.value=true
  try {
    document.value=await insertFromKnowledge(taskId.value,{selectionId:evidenceCurrent.value.id,mode:evidenceMode.value,text:evidenceText.value.trim(),afterParagraphId:selectedParagraphId.value || undefined,confirmed:true})
    materialDialog.value=false; ElMessage.success(evidenceMode.value==='原文摘录'?'原文摘录已插入':'待核表述已插入')
  } catch(error) { ElMessage.error(message(error)) }
  finally { evidenceBusy.value=false }
}
const documentColumnRef = ref<HTMLElement>()
const loading = ref(false)
const generatingId = ref('')
const rebuilding = ref(false)
const rebuildResult = ref('')
const rebuildProgress = ref('')
const generationError = ref('')
const materialDialog = ref(false)
const materialScope = ref<'通篇'|'本节'>('通篇')
const documentMaterials = computed(() => materials.value.filter(item => !item.outlineNodeId))
const sectionMaterials = computed(() => materials.value.filter(item => item.outlineNodeId && item.outlineNodeId === selectedNodeId.value))
const editingMaterial = ref<WritingMaterial>()
const materialFile = ref<File>()
const instruction = ref('')
const streamText = ref('')
/** 当前持有的段落编辑租约（§34B.1），编辑期间每 4 分钟续期一次。 */
const LEASE_RENEW_MS = 4 * 60 * 1000
const lease = ref<{ paragraphId: string; timer: ReturnType<typeof setInterval> }>()
const leaseBlocked = reactive<Record<string, string>>({})
const submitDialog = ref(false)
const submission = ref<SubmissionCheck>()
const submitting = ref(false)
async function openSubmission() {
  try { submission.value = await checkSubmission(taskId.value); submitDialog.value = true } catch (error) { ElMessage.error(message(error)) }
}
async function confirmSubmission() {
  submitting.value = true
  try {
    const result = await submitToOa(taskId.value)
    submitDialog.value = false
    ElMessage.success(`已提交 V${result.documentVersion}${result.callbackJobId ? '，正在回传 OA' : ''}；提交版本已受保护`)
  } catch (error) { ElMessage.error(message(error)); submission.value = await checkSubmission(taskId.value) }
  finally { submitting.value = false }
}
const versionDialog = ref(false)
const versions = ref<DocumentVersion[]>([])
async function openVersions() {
  try { versions.value = await listDocumentVersions(taskId.value); versionDialog.value = true } catch (error) { ElMessage.error(message(error)) }
}
async function restoreVersion(version:DocumentVersion) {
  try {
    await ElMessageBox.confirm(`将以 V${version.versionNumber} 的内容生成新版本，当前内容仍保留在历史版本中。`, '恢复历史版本')
    document.value = await restoreDocumentVersion(taskId.value, version.versionNumber)
    selectedParagraphId.value = document.value.paragraphs[0]?.id ?? ''
    versions.value = await listDocumentVersions(taskId.value)
    ElMessage.success(`已从 V${version.versionNumber} 恢复为 V${document.value.currentVersion}`)
  } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(message(error)) }
}
const versionCompareOpen = ref(false)
const versionCompare = ref<{ before: string[]; after: string[]; beforeLabel: string; afterLabel: string }>()
const documentLines = (value: WritingDocument) => [value.title, ...value.paragraphs.map(item => item.plainText)]
async function compareVersion(version:DocumentVersion) {
  if (!document.value) return
  try {
    const old = await getDocumentVersion(taskId.value, version.versionNumber)
    versionCompare.value = { before: documentLines(old), after: documentLines(document.value), beforeLabel: `V${version.versionNumber}`, afterLabel: `当前 V${document.value.currentVersion}` }
    versionCompareOpen.value = true
  } catch (error) { ElMessage.error(message(error)) }
}
async function toggleProtection(version:DocumentVersion) {
  try {
    const changed = await protectDocumentVersion(taskId.value, version.versionNumber, !version.protectedVersion)
    versions.value = versions.value.map(item => item.versionNumber === changed.versionNumber ? changed : item)
    ElMessage.success(changed.protectedVersion ? '已保护，该版本不会被保留策略清理' : '已取消保护')
  } catch (error) { ElMessage.error(message(error)) }
}
function versionState(version:DocumentVersion) {
  if (version.contentPurged) return { label: '正文已清理', cls: 'purged' }
  if (version.protectedVersion) return { label: '已保护', cls: 'protected' }
  if (!version.retained) return { label: '待清理', cls: 'pending' }
  return null
}
const disclosure = ref<{ aiGeneratedRatio: number; modelVersions: string[] }>()
const includeDisclosure = ref(false)
/** §33 编辑界面标注：蓝色=AI生成/改写/推荐，绿色=引用原文，灰色=人工录入。 */
const ORIGIN_CLASS: Record<string, string> = { AI生成: 'ai', AI改写: 'ai', AI推荐: 'ai', 引用原文: 'quote', 人工录入: 'manual' }
const aiPercent = computed(() => disclosure.value ? Math.round(disclosure.value.aiGeneratedRatio * 100) : 0)
async function refreshDisclosure() { try { disclosure.value = await getAiDisclosure(taskId.value) } catch { disclosure.value = undefined } }
const conflict = ref<{ mine: string; mineRich?: string; mineAdopted?: string[]; latest: DocumentParagraph; latestDocument: WritingDocument }>()
const materialForm = reactive({ materialName:'', sourceType:'上传', authorityLevel:'正式公文', usageMode:'全文参考', citationPurpose:'事实依据', permissionStatus:'允许', selectedFragment:'', locked:true })
const oaMaterials = computed(() => materials.value.filter(item => item.sourceType === 'OA关联' || item.sourceType === 'OA'))
async function selectMaterialSource(source:'上传'|'知识库'|'OA') {
  materialForm.sourceType = source
  materialFile.value = undefined
  if (source === '知识库') {
    try {
      evidenceSources.value = await listKnowledgeSources()
      if (!evidenceSourceId.value && evidenceSources.value.length) evidenceSourceId.value = evidenceSources.value[0]!.id
      if (evidenceSourceId.value) await browseEvidenceSource()
      if (materialScope.value === '本节' && selectedNodeId.value) evidenceSelections.value = await listKnowledgeSelections(taskId.value, selectedNodeId.value)
    } catch (error) { ElMessage.error(message(error)) }
  }
  if (source === 'OA') { try { materials.value = await listWritingMaterials(taskId.value) } catch(error) { ElMessage.error(message(error)) } }
}
function openMaterial(item?: WritingMaterial, scope:'通篇'|'本节' = '通篇') {
  materialScope.value = item?.outlineNodeId ? '本节' : scope
  editingMaterial.value = item
  materialFile.value = undefined
  Object.assign(materialForm, item ? {
    materialName: item.materialName, sourceType: item.sourceType === 'OA关联' || item.sourceType === 'OA' ? 'OA' : item.sourceType === '知识库' ? '知识库' : '上传', authorityLevel: item.authorityLevel,
    usageMode: item.usageMode, citationPurpose: item.citationPurpose, permissionStatus: item.permissionStatus,
    selectedFragment: item.selectedFragment ?? '', locked: item.locked,
  } : { materialName: '', sourceType: '上传', authorityLevel: '正式公文', usageMode: '全文参考', citationPurpose: '事实依据', permissionStatus: '允许', selectedFragment: '', locked: true })
  materialDialog.value = true
  if (!item && materialForm.sourceType === '知识库') void selectMaterialSource('知识库')
}

const selectedNode = computed(() => outline.value?.nodes.find((item) => item.id === selectedNodeId.value))
const outlineLayered = computed(() => Boolean(outline.value?.nodes.some(item => item.parentNodeId)))
const outlineMeta = computed(() => {
  const nodes = outline.value?.nodes ?? []
  const numerals = ['一','二','三','四','五','六','七','八','九','十']
  const numeral = (n:number) => n <= 10 ? numerals[n-1] : n < 20 ? `十${numerals[n-11]}` : `${numerals[Math.floor(n/10)-1]}十${n%10 ? numerals[n%10-1] : ''}`
  const meta = new Map<string,{level:number;label:string;hasChildren:boolean;lastOrder:number}>()
  const counts = new Map<string,number>()
  for (const node of nodes) {
    const parent = node.parentNodeId ? meta.get(node.parentNodeId) : undefined
    const level = parent ? parent.level + 1 : 1
    const key = node.parentNodeId ?? ''
    const index = (counts.get(key) ?? 0) + 1
    counts.set(key, index)
    const label = level === 1 ? `${numeral(index)}、` : level === 2 ? `（${numeral(index)}）` : `${index}.`
    meta.set(node.id, { level, label, hasChildren: false, lastOrder: node.order })
    let cursor = node.parentNodeId
    while (cursor) {
      const ancestor = meta.get(cursor)
      if (!ancestor) break
      ancestor.hasChildren = true
      ancestor.lastOrder = Math.max(ancestor.lastOrder, node.order)
      cursor = nodes.find(item => item.id === cursor)?.parentNodeId
    }
  }
  return meta
})
const selectedIsParent = computed(() => Boolean(selectedNode.value && outlineMeta.value.get(selectedNode.value.id)?.hasChildren))
const selectedParagraph = computed(() => document.value?.paragraphs.find((item) => item.id === selectedParagraphId.value))
async function selectOutlineNode(node: OutlineNode) {
  selectedNodeId.value = node.id
  const paragraph = document.value?.paragraphs.find(item => item.outlineNodeId === node.id)
  selectedParagraphId.value = paragraph?.id ?? ''
  await nextTick()
  const column = documentColumnRef.value
  if (!column) return
  const target = paragraph && [...column.querySelectorAll<HTMLElement>('[data-paragraph-id]')]
    .find(item => item.dataset.paragraphId === paragraph.id)
  if (!target) { column.scrollTo({ top: 0, behavior: 'smooth' }); return }
  column.scrollTo({
    top: column.scrollTop + target.getBoundingClientRect().top - column.getBoundingClientRect().top - 20,
    behavior: 'smooth',
  })
}
function selectParagraph(paragraph: DocumentParagraph) {
  selectedParagraphId.value = paragraph.id
  if (paragraph.outlineNodeId) selectedNodeId.value = paragraph.outlineNodeId
}
const allowedMaterials = computed(() => documentMaterials.value.filter((item) => item.permissionStatus === '允许').length)

function message(error:unknown) { return error instanceof Error ? error.message : '操作失败，请稍后重试' }
function isNotFound(error:unknown) { return typeof error === 'object' && error !== null && 'response' in error && (error as {response?:{status?:number}}).response?.status === 404 }

async function load() {
  loading.value = true
  try {
    task.value = await getWritingTask(taskId.value)
    materials.value = await listWritingMaterials(taskId.value)
    try { outline.value = await getCurrentOutline(taskId.value); selectedNodeId.value ||= outline.value.nodes[0]?.id ?? '' }
    catch (error) { if (!isNotFound(error)) throw error }
    try { document.value = await getWritingDocument(taskId.value); selectedParagraphId.value ||= document.value.paragraphs[0]?.id ?? '' }
    catch (error) { if (!isNotFound(error)) throw error }
  } catch (error) { ElMessage.error(message(error)) }
  finally { loading.value = false }
}

async function addMaterial() {
  if (materialScope.value === '本节' && !selectedNodeId.value) { ElMessage.warning('请先选择提纲章节'); return }
  if (!materialFile.value && !materialForm.materialName.trim()) { ElMessage.warning('请选择文件或填写材料名称'); return }
  const outlineNodeId = materialScope.value === '本节' ? selectedNodeId.value : undefined
  try {
    if(editingMaterial.value) await updateWritingMaterial(taskId.value,editingMaterial.value.id,{...editingMaterial.value,...materialForm,lockVersion:editingMaterial.value.lockVersion})
    else if(materialFile.value) await uploadWritingMaterial(taskId.value,materialFile.value,{authorityLevel:materialForm.authorityLevel,usageMode:materialForm.usageMode,citationPurpose:materialForm.citationPurpose,permissionStatus:materialForm.permissionStatus,outlineNodeId})
    else await createWritingMaterial(taskId.value,{...materialForm, outlineNodeId})
    materialDialog.value=false; materialFile.value=undefined; materials.value=await listWritingMaterials(taskId.value); ElMessage.success(editingMaterial.value ? '材料已更新' : (materialScope.value === '本节' ? '已加入本节材料' : '材料已加入通篇清单'))
  }
  catch(error){ElMessage.error(message(error))}
}
async function removeMaterial(item:WritingMaterial) { try { await deleteWritingMaterial(taskId.value,item.id); materials.value=await listWritingMaterials(taskId.value) } catch(error){ElMessage.error(message(error))} }
async function addOaToSection(item:WritingMaterial) {
  if (!selectedNodeId.value) { ElMessage.warning('请先选择章节'); return }
  try {
    await createWritingMaterial(taskId.value,{
      materialName:item.materialName, sourceType:'OA', authorityLevel:item.authorityLevel, usageMode:item.usageMode,
      citationPurpose:item.citationPurpose, permissionStatus:item.permissionStatus, selectedFragment:item.selectedFragment||'', locked:false, outlineNodeId:selectedNodeId.value,
    })
    materials.value = await listWritingMaterials(taskId.value)
    ElMessage.success('已加入本节材料')
  } catch (error) { ElMessage.error(message(error)) }
}
async function snapshotMaterials() { try { const result=await snapshotWritingMaterials(taskId.value); ElMessage.success(`材料快照 V${result.snapshotVersion} 已固化：允许 ${result.allowedCount}，拒绝 ${result.deniedCount}`) } catch(error){ElMessage.error(message(error))} }

const imitateOpen = ref(false)
async function imitatedOutline(created: unknown) {
  outline.value = created as WritingOutline
  selectedNodeId.value = outline.value.nodes[0]?.id ?? ''
  task.value = await getWritingTask(taskId.value)
  ElMessage.success('已按范文结构生成新提纲版本，请核对后确认')
}
async function createOutline() {
  try { outline.value=await generateOutline(taskId.value) as WritingOutline; selectedNodeId.value=outline.value.nodes[0]?.id??''; task.value=await getWritingTask(taskId.value); ElMessage.success('已按文种配置生成新提纲版本') }
  catch(error){ElMessage.error(message(error))}
}
const outlineEditorOpen = ref(false)
function openOutlineEditor() { outlineEditorOpen.value = true }
function onOutlineUpdated(next:WritingOutline) {
  outline.value = next
  if (!next.nodes.some(item => item.id === selectedNodeId.value)) selectedNodeId.value = next.nodes[0]?.id ?? ''
}
async function onOutlineConfirmed(next:WritingOutline) {
  outline.value = next
  task.value = await getWritingTask(taskId.value)
  ElMessage.success('提纲已人工确认，正文生成门禁已开启')
}
async function lockOutline() { if(!outline.value)return; try { outline.value=await confirmOutline(taskId.value,outline.value.version); task.value=await getWritingTask(taskId.value); ElMessage.success('提纲已人工确认，正文生成门禁已开启') } catch(error){ElMessage.error(message(error))} }

async function generate(node:OutlineNode) {
  if (rebuilding.value || generatingId.value) return
  const existing = document.value?.paragraphs.filter((paragraph) => paragraph.outlineNodeId === node.id) ?? []
  if (existing.some((paragraph) => paragraph.locked)) {
    ElMessage.warning('本节有锁定段落，请先解锁后再重新生成')
    return
  }
  if (existing.length) {
    const manual = existing.filter((paragraph) => paragraph.contentOrigin && paragraph.contentOrigin !== 'AI生成' && paragraph.contentOrigin !== '提纲标题').length
    try {
      await ElMessageBox.confirm(
        manual
          ? `「${node.title}」含 ${existing.length} 段（其中 ${manual} 段为人工/改写内容），重新生成将全部替换为新的 AI 段落，并保存为新版本。`
          : `将替换「${node.title}」现有的 ${existing.length} 段，并保存为新版本。历史版本仍可恢复。`,
        '重新生成本节',
        { type: 'warning', confirmButtonText: '确认重新生成' },
      )
    } catch { return }
  }
  generatingId.value=node.id;streamText.value='';generationError.value='';rebuildResult.value='';rebuildProgress.value=''
  try {
    await savePendingEdits()
    document.value = await generateDocumentSection(taskId.value,node.id,instruction.value, value=>{streamText.value=value})
    await refreshDocumentView(node.id)
    const regenerated = document.value?.paragraphs.filter(p=>p.outlineNodeId===node.id).map(p=>p.plainText).join('\n')
    const unchanged = existing.length > 0 && regenerated === existing.map(p=>p.plainText).join('\n')
    ElMessage({type:unchanged?'warning':'success',message:unchanged?`本节已保存为 V${document.value?.currentVersion}，但文字与上一版相同，请检查模型和写作要求。`:`「${node.title}」已生成（V${document.value?.currentVersion}），请人工复核`})
  }
  catch(error){generationError.value=`本节生成失败：${message(error)}。原正文未被替换。`;ElMessage.error(generationError.value)}
  finally{generatingId.value='';streamText.value=''}
}
async function rebuildDocument() {
  if (rebuilding.value || generatingId.value) return
  if (!outline.value?.confirmed) { ElMessage.warning('请先确认提纲'); return }
  if (document.value?.paragraphs.length) {
    try {
      await ElMessageBox.confirm(
        `将按已确认的提纲 V${outline.value.version} 重建整份正文（${outline.value.nodes.length} 个章节）。现有正文 V${document.value?.currentVersion ?? 0} 会保留在版本记录中。${allowedMaterials.value ? '' : '当前没有可用材料；提纲和输入不变时，生成文字可能与上一版相同。'}`,
        '确认重建正文',
        { confirmButtonText: '确认重建', cancelButtonText: '取消', type: 'warning' },
      )
    } catch { return }
  }
  rebuilding.value = true
  rebuildResult.value = ''
  rebuildProgress.value = ''
  generationError.value = ''
  const previousText = document.value?.paragraphs.map(item => item.plainText) ?? []
  try {
    await savePendingEdits()
    document.value = await rebuildWritingDocument(taskId.value, value=>{rebuildProgress.value=value})
    await refreshDocumentView(outline.value.nodes[0]?.id)
    const sameText = previousText.length === document.value.paragraphs.length
      && document.value.paragraphs.every((item, index) => item.plainText === previousText[index])
    rebuildResult.value = sameText
      ? `已生成 V${document.value.currentVersion}，但正文文字与上一版一致。请检查提纲、材料或模型配置后重试。`
      : `已按提纲生成正文 V${document.value.currentVersion}，共 ${document.value.paragraphs.length} 段，请逐段核对。`
    ElMessage({ type: sameText ? 'warning' : 'success', message: rebuildResult.value, duration: 5000 })
  } catch (error) { generationError.value=`全文重建失败：${message(error)}。原正文未被替换。`; ElMessage.error(generationError.value) }
  finally { rebuilding.value = false; rebuildProgress.value = '' }
}

async function refreshDocumentView(focusNodeId?: string) {
  document.value = await getWritingDocument(taskId.value)
  task.value = await getWritingTask(taskId.value)
  try { outline.value = await getCurrentOutline(taskId.value) } catch { /* 提纲可能尚未生成 */ }
  for (const paragraph of document.value.paragraphs) {
    editorEpochs[paragraph.id] = (editorEpochs[paragraph.id] ?? 0) + 1
  }
  const nodeId = focusNodeId || selectedNodeId.value || outline.value?.nodes[0]?.id || ''
  if (nodeId) selectedNodeId.value = nodeId
  const focused = document.value.paragraphs.find((item) => item.outlineNodeId === nodeId)
    ?? document.value.paragraphs[0]
  selectedParagraphId.value = focused?.id ?? ''
  await nextTick()
  const column = documentColumnRef.value
  if (!column || !focused) { column?.scrollTo({ top: 0, behavior: 'smooth' }); return }
  const target = [...column.querySelectorAll<HTMLElement>('[data-paragraph-id]')]
    .find((item) => item.dataset.paragraphId === focused.id)
  if (!target) { column.scrollTo({ top: 0, behavior: 'smooth' }); return }
  column.scrollTo({
    top: column.scrollTop + target.getBoundingClientRect().top - column.getBoundingClientRect().top - 20,
    behavior: 'smooth',
  })
}
async function beginEditing(paragraph:DocumentParagraph) {
  if (paragraph.locked || lease.value?.paragraphId === paragraph.id) return
  await endEditing()
  try {
    await acquireEditLease(taskId.value, paragraph.id)
    delete leaseBlocked[paragraph.id]
    lease.value = { paragraphId: paragraph.id, timer: setInterval(() => renewLease(paragraph.id), LEASE_RENEW_MS) }
  } catch (error) {
    if (isConflict(error)) { leaseBlocked[paragraph.id] = message(error); ElMessage.warning(message(error)) }
    else ElMessage.error(message(error))
  }
}
async function renewLease(paragraphId:string) {
  try { await acquireEditLease(taskId.value, paragraphId) }
  catch { ElMessage.warning('段落编辑租约续期失败，保存时可能与他人修改冲突') }
}
async function endEditing() {
  const current = lease.value
  if (!current) return
  clearInterval(current.timer)
  lease.value = undefined
  try { await releaseEditLease(taskId.value, current.paragraphId) } catch { /* 租约到期后自动释放 */ }
}
function samePosition(a:DocumentParagraph, b:DocumentParagraph) { return a.outlineNodeId === b.outlineNodeId && a.paragraphOrder === b.paragraphOrder }
async function saveParagraph(paragraph:DocumentParagraph) {
  try {
    document.value = await updateDocumentParagraph(taskId.value, paragraph)
    dirtyParagraphs.delete(`${paragraph.outlineNodeId}:${paragraph.paragraphOrder}`)
    selectedParagraphId.value = document.value.paragraphs.find((item) => samePosition(item, paragraph))?.id ?? ''
    await endEditing()
    ElMessage.success('人工修改已保存为新版本')
  } catch (error) {
    if (!isConflict(error)) { ElMessage.error(message(error)); return }
    try {
      const latestDocument = await getWritingDocument(taskId.value)
      const latest = latestDocument.paragraphs.find((item) => samePosition(item, paragraph))
      if (!latest || (latest.plainText === paragraph.plainText && latest.richContent === paragraph.richContent)) { ElMessage.warning(message(error)); return }
      conflict.value = { mine: paragraph.plainText, mineRich: paragraph.richContent, mineAdopted: paragraph.adoptedGenerationIds, latest, latestDocument }
    } catch (reloadError) { ElMessage.error(message(reloadError)) }
  }
}
async function overwriteWithMine() {
  const current = conflict.value
  if (!current) return
  try {
    document.value = await updateDocumentParagraph(taskId.value, { ...current.latest, plainText: current.mine, richContent: current.mineRich, adoptedGenerationIds: current.mineAdopted })
    selectedParagraphId.value = document.value.paragraphs.find((item) => samePosition(item, current.latest))?.id ?? ''
    conflict.value = undefined
    await endEditing()
    ElMessage.success('已用你的修改覆盖最新版本')
  } catch (error) { ElMessage.error(message(error)) }
}
async function discardMine() {
  const current = conflict.value
  if (!current) return
  document.value = current.latestDocument
  selectedParagraphId.value = current.latest.id
  conflict.value = undefined
  await endEditing()
  ElMessage.info('已放弃本次修改并载入最新内容')
}
/** 富文本编辑结果同时保留纯文本，供字数显示和冲突比对；保存时服务端以富文本为准重新推导纯文本。 */
function onRichUpdate(paragraph:DocumentParagraph, doc:JSONContent, plainText:string) {
  paragraph.richContent = JSON.stringify(doc)
  paragraph.plainText = plainText
  dirtyParagraphs.add(`${paragraph.outlineNodeId}:${paragraph.paragraphOrder}`)
}
const dirtyParagraphs = new Set<string>()
async function savePendingEdits(nodeId?:string) {
  const pending = document.value?.paragraphs.filter(p=>(!nodeId || p.outlineNodeId===nodeId) && dirtyParagraphs.has(`${p.outlineNodeId}:${p.paragraphOrder}`)).map(p=>({...p})) ?? []
  await endEditing()
  for (const edited of pending) {
    if (!edited.plainText.trim()) continue
    const fresh = await getWritingDocument(taskId.value)
    const current = fresh.paragraphs.find(p=>samePosition(p,edited))
    if (!current) throw new Error('正文段落已改变，请刷新后重新生成')
    await updateDocumentParagraph(taskId.value,{...current,plainText:edited.plainText,richContent:edited.richContent})
    dirtyParagraphs.delete(`${edited.outlineNodeId}:${edited.paragraphOrder}`)
  }
}
async function removeParagraph(paragraph:DocumentParagraph) {
  try {
    await ElMessageBox.confirm(`确定删除第 ${paragraph.paragraphOrder} 段整段内容？删除后保存为新版本，可从版本记录恢复。`,'删除段落',{type:'warning',confirmButtonText:'删除整段',cancelButtonText:'取消'})
    await endEditing()
    document.value = await deleteDocumentParagraph(taskId.value,paragraph.id)
    dirtyParagraphs.delete(`${paragraph.outlineNodeId}:${paragraph.paragraphOrder}`)
    await refreshDocumentView(paragraph.outlineNodeId)
    ElMessage.success('段落已删除并保存为新版本')
  } catch(error) { if(error!=='cancel' && error!=='close') ElMessage.error(message(error)) }
}
/** A4 划词改写：编辑器实例按段落 ID 登记，采用候选时替换对应编辑器中的原选区。 */
type ParagraphEditor = InstanceType<typeof RichParagraphEditor>
const editorRefs: Record<string, ParagraphEditor> = {}
function setEditorRef(paragraphId:string, el:unknown) { if (el) editorRefs[paragraphId] = el as ParagraphEditor; else delete editorRefs[paragraphId] }
const rewrite = ref<{ paragraph: DocumentParagraph; request: SelectionRewrite; operation: SelectionOperation; candidates: SelectionCandidate[]; loading: boolean }>()
const rewriteOpen = ref(false)
const typesetOpen = ref(false)
const assistOpen = ref(false)
const assistMode = ref<'summary' | 'polish' | 'expand' | 'format' | 'style'>('summary')
function openAssist(mode: 'summary' | 'polish' | 'expand' | 'format' | 'style') { assistMode.value = mode; assistOpen.value = true }
function appliedAssist(value: WritingDocument) { document.value = value; ElMessage.success('已写入新版本') }
let rewriteSeq = 0
async function loadCandidates(operation:SelectionOperation, instruction?:string) {
  const current = rewrite.value
  if (!current) return
  const seq = ++rewriteSeq
  current.operation = operation
  current.loading = true
  try {
    const result = await requestSelectionCandidates(taskId.value, { paragraphId: current.paragraph.id, operation, selectedText: current.request.text, instruction: instruction || undefined })
    if (seq === rewriteSeq) current.candidates = result.candidates
  } catch (error) { if (seq === rewriteSeq) { current.candidates = []; ElMessage.error(message(error)) } }
  finally { if (seq === rewriteSeq) current.loading = false }
}
function startRewrite(paragraph:DocumentParagraph, request:SelectionRewrite) {
  rewrite.value = { paragraph, request, operation: request.operation, candidates: [], loading: true }
  rewriteOpen.value = true
  loadCandidates(request.operation)
}
function adoptCandidate(candidate:SelectionCandidate) {
  const current = rewrite.value
  if (!current) return
  const { from, to, text } = current.request
  if (!editorRefs[current.paragraph.id]?.replaceRange(from, to, text, candidate.text)) {
    ElMessage.warning('原选中文字已变化，请重新选择后再改写')
    return
  }
  current.paragraph.adoptedGenerationIds = [...(current.paragraph.adoptedGenerationIds ?? []), candidate.generationId]
  rewriteOpen.value = false
  ElMessage.success('已替换选中文字，保存新版本后生效；该段落将标记为“AI改写”')
}
/** 正文批注：服务端把每条批注映射到当前版本同一位置的段落（currentParagraphId），段落每次保存后重新拉取。 */
const comments = ref<DocumentComment[]>([])
const showResolved = ref(false)
const commentDraft = ref<{ paragraph: DocumentParagraph; quotedText: string; commentType: CommentType; commentText: string; saving: boolean }>()
const visible = (comment:DocumentComment) => showResolved.value || !comment.resolved
const commentsFor = (paragraphId:string) => comments.value.filter((comment) => comment.currentParagraphId === paragraphId && visible(comment))
const openCount = (paragraph:DocumentParagraph) => comments.value.filter((comment) => comment.currentParagraphId === paragraph.id && !comment.resolved).length
const orphanComments = computed(() => comments.value.filter((comment) => comment.paragraphId && !comment.currentParagraphId && visible(comment)))
async function loadComments() {
  if (!document.value) return
  try { comments.value = await listDocumentComments(document.value.id) } catch (error) { ElMessage.error(message(error)) }
}
function openComment(paragraph:DocumentParagraph) {
  commentDraft.value = { paragraph, quotedText: editorRefs[paragraph.id]?.selectedText() ?? '', commentType: '意见', commentText: '', saving: false }
}
async function submitComment() {
  const draft = commentDraft.value
  if (!draft || !document.value) return
  if (!draft.commentText.trim()) { ElMessage.warning('请填写批注内容'); return }
  draft.saving = true
  try {
    const created = await createDocumentComment(document.value.id, { paragraphId: draft.paragraph.id, commentType: draft.commentType, commentText: draft.commentText.trim(), quotedText: draft.quotedText || undefined })
    comments.value = [...comments.value, created]
    commentDraft.value = undefined
    ElMessage.success('批注已添加')
  } catch (error) { ElMessage.error(message(error)); draft.saving = false }
}
async function resolveComment(comment:DocumentComment) {
  if (!document.value) return
  try {
    const resolved = await resolveDocumentComment(document.value.id, comment.id)
    comments.value = comments.value.map((item) => item.id === resolved.id ? resolved : item)
  } catch (error) { ElMessage.error(message(error)) }
}
async function editComment(comment:DocumentComment) {
  if (!document.value) return
  try {
    const result = await ElMessageBox.prompt('修改批注内容', '编辑批注', { inputValue: comment.commentText, inputValidator: (value) => value.trim() ? true : '请输入批注内容', confirmButtonText: '保存', cancelButtonText: '取消' })
    const updated = await updateDocumentComment(document.value.id, comment.id, result.value.trim())
    comments.value = comments.value.map((item) => item.id === updated.id ? updated : item)
    ElMessage.success('批注已更新')
  } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(message(error)) }
}
async function removeComment(comment:DocumentComment) {
  if (!document.value) return
  try {
    await ElMessageBox.confirm('确定删除这条批注吗？', '删除批注', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
    await deleteDocumentComment(document.value.id, comment.id)
    comments.value = comments.value.filter((item) => item.id !== comment.id)
    ElMessage.success('批注已删除')
  } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(message(error)) }
}
function revealQuote(paragraph:DocumentParagraph, text:string) {
  if (!editorRefs[paragraph.id]?.revealText(text)) ElMessage.info('引用的文字已在后续修改中变化，未能定位')
}
/**
 * 修订模式（A7）：段落修改作为修订提交，不直接形成新版本；修订在段落下以修订痕迹展示，逐条接受或拒绝。
 * 开关按任务记在本机浏览器，仅影响本人的保存方式。
 */
const TRACK_KEY = `writing-track-changes:${taskId.value}`
function readTrackChanges() { try { return localStorage.getItem(TRACK_KEY) === '1' } catch { return false } }
const trackChanges = ref(readTrackChanges())
watch(trackChanges, (on) => { try { localStorage.setItem(TRACK_KEY, on ? '1' : '0') } catch { /* 无法记住时只在本次页面有效 */ } })
const suggestions = ref<DocumentSuggestion[]>([])
const suggestionBusy = ref<string>()
/** 提交修订后段落内容回到已保存版本；段落 ID 不变，需要按段落重建编辑器才能刷新内容。 */
const editorEpochs = reactive<Record<string, number>>({})
const visibleSuggestion = (item:DocumentSuggestion) => item.status === '待处理' || showResolved.value
const suggestionsFor = (paragraphId:string) => suggestions.value.filter((item) => item.currentParagraphId === paragraphId && visibleSuggestion(item))
const orphanSuggestions = computed(() => suggestions.value.filter((item) => !item.currentParagraphId && visibleSuggestion(item)))
const pendingSuggestions = computed(() => suggestions.value.filter((item) => item.status === '待处理').length)
async function loadSuggestions() {
  try { suggestions.value = await listSuggestions(taskId.value) } catch (error) { ElMessage.error(message(error)) }
}
async function proposeParagraph(paragraph:DocumentParagraph) {
  try {
    await createSuggestion(taskId.value, paragraph)
    await endEditing()
    const fresh = await getWritingDocument(taskId.value)
    const saved = fresh.currentVersion === document.value?.currentVersion ? fresh.paragraphs.find((item) => item.id === paragraph.id) : undefined
    if (saved) {
      Object.assign(paragraph, { plainText: saved.plainText, richContent: saved.richContent, adoptedGenerationIds: undefined })
      editorEpochs[paragraph.id] = (editorEpochs[paragraph.id] ?? 0) + 1
    } else document.value = fresh
    await loadSuggestions()
    ElMessage.success('修订已提交，接受后才会形成新版本')
  } catch (error) { ElMessage.error(message(error)) }
}
async function acceptOne(suggestion:DocumentSuggestion) {
  suggestionBusy.value = suggestion.id
  try {
    document.value = await acceptSuggestion(taskId.value, suggestion.id)
    ElMessage.success(`已接受 ${suggestion.proposerId} 的修订，形成 V${document.value.currentVersion}`)
  } catch (error) { ElMessage.error(message(error)); await loadSuggestions() }
  finally { suggestionBusy.value = undefined }
}
async function rejectOne(suggestion:DocumentSuggestion) {
  suggestionBusy.value = suggestion.id
  try {
    const rejected = await rejectSuggestion(taskId.value, suggestion.id)
    suggestions.value = suggestions.value.map((item) => item.id === rejected.id ? rejected : item)
  } catch (error) { ElMessage.error(message(error)) }
  finally { suggestionBusy.value = undefined }
}
async function toggleLock(paragraph:DocumentParagraph) { try { document.value=await setParagraphLock(taskId.value,paragraph.id,!paragraph.locked); ElMessage.success(paragraph.locked?'段落已解锁':'段落已锁定') } catch(error){ElMessage.error(message(error))} }
async function download(format:'DOCX'|'PDF') { try { const blob=await downloadWritingDocument(taskId.value,format,includeDisclosure.value); const url=URL.createObjectURL(blob); const link=window.document.createElement('a');link.href=url;link.download=`${document.value?.title??'公文'}.${format.toLowerCase()}`;link.click();URL.revokeObjectURL(url) } catch(error){ElMessage.error(message(error))} }
async function startReview(){try{const review=await initiateReview(taskId.value);ElMessage.success('审校任务已创建，正在进入问题工作台');await router.push({path:'/review',query:{taskId:review.id}})}catch(error){ElMessage.error(message(error))}}
function chooseMaterialFile(event:Event){materialFile.value=(event.target as HTMLInputElement).files?.[0]}

onMounted(load)
watch(() => document.value?.currentVersion, (version) => { if (version) { refreshDisclosure(); loadComments(); loadSuggestions() } })
onBeforeUnmount(endEditing)
</script>

<template>
  <AppShell>
    <template #title>正文协同工作区</template>
    <section class="editor-workspace" v-loading="loading">
      <header class="editor-command" v-if="task">
        <div><RouterLink to="/writing">← 返回任务</RouterLink><span class="classification">{{ task.securityLevel }}</span><h2>{{ task.taskName }}</h2><p>{{ task.documentTypeCode }} · {{ task.writingTopic }}</p></div>
        <div class="editor-status"><span>材料 <b>{{ allowedMaterials }}/{{ documentMaterials.length }}</b></span><span>提纲 <b>{{ outline?.confirmed ? '已确认' : outline ? '待确认' : '未生成' }}</b></span><span>正文 <b>V{{ document?.currentVersion ?? 0 }}</b></span><span v-if="disclosure" :title="disclosure.modelVersions.length ? '模型：' + disclosure.modelVersions.join('、') : '平台规则生成'">AI 参与 <b>{{ aiPercent }}%</b></span><label v-if="document" class="disclosure-toggle"><input v-model="includeDisclosure" type="checkbox"> 导出附 AI 说明</label><label v-if="document" class="disclosure-toggle" title="开启后段落修改作为修订提交，接受后才形成新版本"><input v-model="trackChanges" type="checkbox"> 修订模式</label><button v-if="document" type="button" @click="openVersions">版本记录</button><button v-if="document" type="button" @click="openSubmission">{{ task?.sourceSystem === 'OA' ? '提交 OA' : '提交检查' }}</button><button v-if="document" type="button" @click="startReview">一键发起审校</button><button v-if="document" type="button" @click="openAssist('summary')">提取摘要</button><button v-if="document" type="button" @click="openAssist('polish')">润色</button><button v-if="document" type="button" @click="openAssist('expand')">扩写</button><button v-if="document" type="button" title="把全文或本节统一调整为正式公文、汇报、讲话等风格" @click="openAssist('style')">调风格</button><button v-if="document" type="button" title="整理标题、主送、层次序号和落款，确认后存成新版本" @click="openAssist('format')">格式整理</button><button v-if="document" type="button" title="按 GB/T 9704 输出模板排版生成定稿稿" @click="typesetOpen=true">套红排版</button><button v-if="document" type="button" @click="download('DOCX')">导出 DOCX</button><button v-if="document" type="button" @click="download('PDF')">PDF</button></div>
      </header>

      <div class="editor-columns" v-if="task">
        <aside class="material-column">
          <section class="material-block">
            <header class="column-head">
              <div><h3>通篇材料</h3><p class="column-sub">上传 / 知识库 / OA · 各节都会带上</p></div>
              <button class="column-action icon" type="button" title="加入通篇材料" @click="openMaterial(undefined,'通篇')">＋</button>
            </header>
            <article v-for="item in documentMaterials" :key="item.id" :data-permission="item.permissionStatus">
              <header><span>{{ item.sourceType }}</span><b>{{ item.permissionStatus }}</b></header><h4>{{ item.materialName }}</h4><p>{{ item.selectedFragment || '未指定材料片段' }}</p><footer><small>{{ item.authorityLevel }} · {{ item.citationPurpose }}</small><div><button type="button" @click="openMaterial(item)">编辑</button><button type="button" @click="removeMaterial(item)">移除</button></div></footer>
            </article>
            <div v-if="!documentMaterials.length" class="editor-empty">尚无通篇材料。</div>
            <button v-if="documentMaterials.length" class="snapshot-button" type="button" @click="snapshotMaterials">固化材料权限快照</button>
          </section>
          <section class="material-block knowledge-block">
            <header class="column-head">
              <div><h3>本节材料</h3><p class="column-sub">{{ selectedNode?.title || '未选章节' }} · 上传 / 知识库 / OA</p></div>
              <button class="column-action icon" type="button" title="加入本节材料" @click="openMaterial(undefined,'本节')">＋</button>
            </header>
            <article v-for="item in sectionMaterials" :key="item.id" :data-permission="item.permissionStatus">
              <header><span>{{ item.sourceType }}</span><b>{{ item.permissionStatus }}</b></header><h4>{{ item.materialName }}</h4><p>{{ item.selectedFragment || '未指定材料片段' }}</p><footer><small>{{ item.authorityLevel }} · {{ item.citationPurpose }}</small><div><button type="button" @click="openMaterial(item)">编辑</button><button type="button" @click="removeMaterial(item)">移除</button></div></footer>
            </article>
            <article v-for="item in evidenceSelections" :key="item.id" class="knowledge-card">
              <header><span>知识库 · {{ item.usageType }}</span><b>V{{ item.documentVersion }}</b></header><h4>{{ item.documentTitle }}</h4><p>{{ item.excerpt }}</p><footer><small>{{ item.selectionReason }}</small><div><button type="button" @click="openEvidence('本节')">查看</button><button type="button" @click="forgetEvidence(item)">移除</button></div></footer>
            </article>
            <div v-if="!selectedNodeId" class="editor-empty">先在提纲中点选章节。</div>
            <div v-else-if="!sectionMaterials.length && !evidenceSelections.length" class="editor-empty">本节尚未加入材料。</div>
          </section>
        </aside>

        <OutlineEditorDialog v-if="outline" v-model="outlineEditorOpen" :task-id="taskId" :outline="outline" :focus-id="selectedNodeId" @updated="onOutlineUpdated" @confirmed="onOutlineConfirmed" />
        <aside class="outline-column">
          <header class="column-head">
            <div>
              <h3>写作提纲</h3>
              <p v-if="outline" class="column-sub">V{{ outline.version }} · <b :class="{confirmed:outline.confirmed}">{{ outline.confirmed?'已确认':'编辑中' }}</b></p>
              <p v-else class="column-sub">确认后开放正文生成</p>
            </div>
            <button class="column-action" type="button" @click="createOutline">{{ outline ? '新版本' : '生成提纲' }}</button>
            <button class="column-action" type="button" title="按范文的层次结构和写法生成提纲" @click="imitateOpen = true">仿写范文</button>
          </header>
          <template v-if="outline">
            <nav class="outline-tree" aria-label="提纲目录">
              <button v-for="node in outline.nodes" :key="node.id" type="button" class="outline-item" :class="[`level-${outlineMeta.get(node.id)?.level ?? 1}`, {active:selectedNodeId===node.id,parent:outlineMeta.get(node.id)?.hasChildren}]" :title="node.purpose" @click="selectOutlineNode(node)">
                <span class="outline-label">{{ outlineLayered ? outlineMeta.get(node.id)?.label : `${node.order}.` }}</span>
                <span class="outline-text">{{ node.title }}</span>
                <i v-if="document?.paragraphs.some(p => p.outlineNodeId === node.id && p.contentOrigin !== '提纲标题')" class="outline-done" title="已有正文">●</i>
              </button>
            </nav>
            <footer class="outline-actions">
              <button type="button" class="arrange" @click="openOutlineEditor()">{{ outline.confirmed ? '查看提纲详情' : '编排提纲' }}</button>
              <button v-if="!outline.confirmed" class="confirm" type="button" @click="lockOutline">确认提纲</button>
            </footer>
          </template>
          <div v-else class="editor-empty">生成提纲后可逐节调整写作目的、顺序和篇幅。</div>
        </aside>

        <main class="document-column">
          <div class="document-ops">
            <div class="ops-title-row">
              <div>
                <h3>正文纸面</h3>
                <p v-if="document" class="ops-meta">{{ document.totalWordCount }} 字 · V{{ document.currentVersion }}<span v-if="pendingSuggestions" class="pending-suggestions">待处理修订 {{ pendingSuggestions }}</span></p>
              </div>
              <div class="ops-actions">
                <label v-if="document" class="resolved-toggle"><input v-model="showResolved" type="checkbox"> 显示已处理</label>
                <button class="ops-secondary" :class="{'ops-strong':!document?.paragraphs.length}" type="button" :disabled="!outline?.confirmed || rebuilding || Boolean(generatingId)" @click="rebuildDocument">{{ rebuilding ? '生成中…' : document?.paragraphs.length ? '按提纲重建全文' : '一键生成全文' }}</button>
              </div>
            </div>
            <p v-if="rebuilding && rebuildProgress" class="rebuild-result" role="status">{{ rebuildProgress }}</p>
            <p v-if="!rebuilding && rebuildResult" class="rebuild-result" role="status">{{ rebuildResult }}</p>
            <p v-if="generationError" class="rebuild-result" role="alert">{{ generationError }}</p>
            <button v-if="pendingKnowledgeCitations.length" class="rebuild-result" type="button" @click="locatePendingCitation">{{ pendingKnowledgeCitations.length }} 处知识引用待复核，点击定位</button>
            <div v-if="selectedNode" class="generation-bar">
              <span v-if="evidenceSelections.filter(item=>item.outlineNodeId===selectedNodeId).length" class="ops-meta">本节已选 {{ evidenceSelections.filter(item=>item.outlineNodeId===selectedNodeId).length }} 处依据；重新生成时读取</span>
              <div class="generation-fields">
                <span class="generation-label">当前章节</span>
                <strong>{{ selectedNode.title }}</strong>
                <label class="generation-instruction">生成要求<input v-model="instruction" placeholder="可选：补充本节写作要求"></label>
              </div>
              <button class="ops-primary" type="button" :disabled="!outline?.confirmed || rebuilding || Boolean(generatingId) || selectedIsParent" @click="generate(selectedNode)">{{ !outline?.confirmed?'请先确认提纲':selectedIsParent?'上级章节只输出标题':generatingId===selectedNode.id?'生成中…':document?.paragraphs.some((paragraph) => paragraph.outlineNodeId === selectedNode?.id)?'重新生成本节':'生成本节' }}</button>
            </div>
            <p v-else-if="outline?.confirmed" class="ops-hint">在左侧提纲中选择章节，再生成或重写本节正文。</p>
            <div v-if="generatingId && streamText" class="stream-preview"><span>生成中</span><p>{{ streamText }}</p></div>
          </div>
          <div ref="documentColumnRef" class="document-scroll">
            <section v-if="document?.paragraphs.length" class="paper-sheet">
              <header><span>{{ task.documentCategory }}</span><h1>{{ document.title }}</h1><small>{{ document.securityLevel }} · AI 辅助内容须人工复核</small></header>
              <article v-for="(paragraph, paragraphIndex) in document.paragraphs" :key="paragraph.id" :data-paragraph-id="paragraph.id" :class="{active:selectedParagraphId===paragraph.id,'outline-heading':paragraph.contentOrigin==='提纲标题'}" @click="selectParagraph(paragraph)">
                <div class="paragraph-meta"><span><i v-if="paragraph.contentOrigin" class="origin-tag" :class="ORIGIN_CLASS[paragraph.contentOrigin] ?? 'manual'" :title="'证据层级：' + paragraph.contentSourceLevel + (paragraph.sourceMaterialIds.length ? '；引用材料 ' + paragraph.sourceMaterialIds.length + ' 项' : '')">{{ paragraph.contentOrigin }}</i>{{ paragraph.contentSourceLevel }}</span><b>{{ paragraph.locked?'已锁定':leaseBlocked[paragraph.id]?'他人编辑中':lease?.paragraphId===paragraph.id?'编辑中':'可编辑' }}</b></div><p v-if="leaseBlocked[paragraph.id]" class="lease-blocked">{{ leaseBlocked[paragraph.id] }}</p><RichParagraphEditor :key="`${paragraph.id}:${editorEpochs[paragraph.id] ?? 0}`" :ref="(el) => setEditorRef(paragraph.id, el)" :content="toEditorDoc(paragraph.richContent, paragraph.plainText)" :editable="!paragraph.locked && !leaseBlocked[paragraph.id] && !rebuilding && !generatingId" :label="`第 ${paragraph.paragraphOrder} 段正文`" @focus="beginEditing(paragraph)" @update="(doc, text) => onRichUpdate(paragraph, doc, text)" @rewrite-selection="(request) => startRewrite(paragraph, request)" /><footer><span>第 {{ paragraphIndex + 1 }} 段 · {{ paragraph.plainText.length }} 字</span><div><button v-if="!paragraph.locked" type="button" :disabled="rebuilding || Boolean(generatingId)" @click.stop="removeParagraph(paragraph)">删除整段</button><button type="button" title="选中文字后添加批注，可引用该文字" @click.stop="openComment(paragraph)">批注{{ openCount(paragraph) ? `（${openCount(paragraph)}）` : '' }}</button><button type="button" @click.stop="toggleLock(paragraph)">{{ paragraph.locked?'解锁':'锁定' }}</button><button v-if="!paragraph.locked && trackChanges" type="button" class="propose" title="修订模式：提交后由他人或本人接受才会形成新版本" @click.stop="proposeParagraph(paragraph)">提交修订</button><button v-else-if="!paragraph.locked" type="button" :disabled="rebuilding || Boolean(generatingId)" @click.stop="saveParagraph(paragraph)">保存新版本</button></div></footer>
                <ParagraphSuggestions :suggestions="suggestionsFor(paragraph.id)" :busy-id="suggestionBusy" @accept="acceptOne" @reject="rejectOne" />
                <ParagraphComments :comments="commentsFor(paragraph.id)" @resolve="resolveComment" @edit="editComment" @delete="removeComment" @reveal="(text) => revealQuote(paragraph, text)" />
              </article>
              <section v-if="orphanComments.length || orphanSuggestions.length" class="orphan-comments"><h4>原段落已删除的修订和批注</h4><ParagraphSuggestions :suggestions="orphanSuggestions" :busy-id="suggestionBusy" @accept="acceptOne" @reject="rejectOne" /><ParagraphComments :comments="orphanComments" @resolve="resolveComment" @edit="editComment" @delete="removeComment" /></section>
            </section>
            <div v-else class="document-empty"><span>稿</span><h3>正文尚未形成</h3><p>{{ outline?.confirmed ? '可一键按提纲生成全文，也可在中栏选择章节逐节生成。' : '确认提纲后，可一键生成全文或逐节生成。' }}每次人工修改都会形成不可变版本。</p><button v-if="outline?.confirmed" class="empty-generate" type="button" :disabled="rebuilding || Boolean(generatingId)" @click="rebuildDocument">{{ rebuilding ? (rebuildProgress || '生成中…') : '一键生成全文' }}</button></div>
            <aside v-if="selectedParagraph" class="paragraph-inspector"><span>当前段落</span><b>{{ selectedParagraph.contentSourceLevel }}</b><small>{{ selectedParagraph.sourceMaterialIds.length }} 项任务材料 · {{ selectedParagraph.sourceKnowledgeIds?.length || 0 }} 项知识依据</small><div v-for="citation in citations.filter(item=>item.paragraphId===selectedParagraph?.id)" :key="citation.id" class="citation-audit"><strong>{{ citation.citationType }} · {{ citation.reviewStatus || '历史引用' }}</strong><small>来源版本 V{{ citation.knowledgeDocumentVersion || '—' }}</small><p>{{ citation.sourceExcerpt?.slice(0,160) || citation.citedFragment }}</p><button v-if="citation.knowledgeDocumentId && citation.reviewStatus!=='已引用'" type="button" @click="openCitation(citation)">核对引用</button></div></aside>
          </div>
        </main>
      </div>
    </section>

    <el-dialog v-model="materialDialog" :title="editingMaterial ? '编辑材料' : (materialScope==='通篇' ? '加入通篇材料' : '加入本节材料')" :width="materialForm.sourceType==='知识库' && !editingMaterial ? '920px' : '620px'" class="task-dialog">
      <div v-if="!editingMaterial" class="material-source-tabs"><button v-for="source in (['上传','知识库','OA'] as const)" :key="source" type="button" :class="{active:materialForm.sourceType===source}" @click="selectMaterialSource(source)">{{ source==='上传'?'本地上传':source==='知识库'?'知识库选取':'OA 选取' }}</button></div>
      <div v-if="materialForm.sourceType==='上传' || editingMaterial" class="material-form">
        <label v-if="!editingMaterial" class="file-drop">上传文件（DOCX / PDF / TXT，最大 20MB）<input type="file" accept=".docx,.pdf,.txt" @change="chooseMaterialFile"><span>{{ materialFile?.name || '选择本地文件，系统将提取文本并保存原文件哈希' }}</span></label>
        <div v-if="!editingMaterial" class="manual-divider">或录入经核准的材料片段</div>
        <label>材料名称<input v-model="materialForm.materialName" :disabled="Boolean(materialFile)" placeholder="例如：项目论证报告"></label>
        <div><label>权威级别<select v-model="materialForm.authorityLevel"><option v-for="item in authorityOptions" :key="item" :value="item">{{ item }}</option></select></label><label>使用方式<select v-model="materialForm.usageMode"><option v-for="item in usageModeOptions" :key="item" :value="item">{{ item }}</option></select></label></div>
        <label>引用目的<select v-model="materialForm.citationPurpose"><option v-for="item in citationPurposeOptions" :key="item" :value="item">{{ item }}</option></select></label><label>选用片段<textarea v-model="materialForm.selectedFragment" :disabled="Boolean(materialFile)" rows="5" placeholder="粘贴经核准、可供生成使用的材料片段" /></label>
      </div>
      <div v-else-if="materialForm.sourceType==='知识库'" class="material-knowledge-pane">
        <p>{{ materialScope==='通篇' ? '加入通篇参考资料。' : `当前章节：${selectedNode?.title || '未选择'}。` }}可将整篇或单个片段加入材料清单；只有已核验且明确选用的本节片段才参与生成。</p>
        <p v-if="materialScope==='本节' && !canSelectEvidence" class="evidence-readonly-note">请先在提纲中点选章节，再选用依据。</p>
        <p v-if="evidenceSelectHint" class="evidence-readonly-note">{{ evidenceSelectHint }}</p>
        <div v-if="evidencePendingHits.length" ref="evidenceConfirmRef" class="evidence-preview"><h4>确认选用：{{ evidencePendingHits[0]?.documentTitle }}{{ evidencePendingHits.length > 1 ? `（整篇 ${evidencePendingHits.length} 个片段）` : '' }}</h4><p>请核对资料时效、适用地区、对象和事项范围。</p><p>{{ evidencePendingPreview }}</p><el-input v-model="evidenceReason" maxlength="500" show-word-limit placeholder="填写选用理由" /><div class="evidence-confirm-actions"><button class="secondary-button" type="button" @click="evidencePendingHits=[]">取消选用</button><button class="primary-button" type="button" @click="confirmEvidenceSelection">{{ materialScope==='通篇' ? '已核对，加入通篇' : '已核对，选用本节' }}</button></div></div>
        <div class="evidence-search"><el-input v-model="evidenceQuery" clearable placeholder="输入标题片段、发布机关、文号或正文关键词" @keyup.enter="findEvidence" /><button class="secondary-button" type="button" @click="findEvidence">搜正文</button></div>
        <div class="evidence-browser" v-loading="evidenceLoading">
          <aside class="evidence-browser-sources"><strong>知识库</strong><button v-for="source in evidenceSources" :key="source.id" type="button" :class="{active:evidenceSourceId===source.id}" @click="evidenceSourceId=source.id;browseEvidenceSource()">{{ source.sourceName }} <small>{{ source.entryCount }} 份</small></button></aside>
          <section class="evidence-browser-documents"><strong>文档 <small>{{ evidenceFilteredDocuments.length }} 份</small></strong><button v-for="doc in evidenceFilteredDocuments" :key="doc.id" type="button" :class="{active:evidenceDocument?.id===doc.id}" @click="browseEvidenceDocument(doc)">{{ doc.documentTitle }}<small>{{ doc.usageType }} · {{ doc.completeness }} · {{ doc.verificationStatus }}</small></button><p v-if="!evidenceFilteredDocuments.length">当前知识库没有匹配的文档。可清空关键词或换一个知识库。</p></section>
          <section class="evidence-browser-chunks"><strong>{{ evidenceDocument?.documentTitle || '选择文档查看内容' }}</strong><p v-if="evidenceDocument" class="ops-hint">{{ evidenceDocument.publisher || '发布机关未填写' }} · V{{ evidenceDocument.documentVersion }} · {{ evidenceDocument.validityStatus }}</p><div v-if="evidenceDocument && evidenceChunks.length" class="evidence-confirm-actions"><button class="primary-button" type="button" @click="attachKnowledgeReference(evidenceDocument)">加入整篇材料</button><button v-if="materialScope==='本节' && !evidenceUnavailable(evidenceDocument) && outline?.confirmed" class="secondary-button" type="button" @click="chooseEvidenceDocument">整篇用于本节生成</button></div><article v-for="chunk in evidenceChunks" :key="chunk.id" class="evidence-item"><small>切片 {{ chunk.chunkOrder }}</small><p>{{ chunk.chunkText }}</p><button type="button" @click="attachKnowledgeReference(evidenceDocument!,chunk)">加入此片段</button><button v-if="materialScope==='本节' && evidenceDocument && !evidenceUnavailable(evidenceDocument) && outline?.confirmed" type="button" @click="chooseEvidence(evidenceChunkHit(evidenceDocument!,chunk))">用于本节生成</button></article><p v-if="evidenceDocument && !evidenceChunks.length" class="ops-hint">尚无可查看的切片，请到知识库解析或补充本地原文。</p><p v-if="evidenceDocument && evidenceUnavailable(evidenceDocument)" class="ops-hint">当前资料尚不能参与生成，仍可加入材料清单供人工参考。</p></section>
        </div>
        <h4 v-if="evidenceSelectableHits.length">正文搜索结果</h4><div v-for="hit in evidenceSelectableHits" :key="hit.chunkId" class="evidence-item"><strong>{{ hit.documentTitle }} · {{ hit.usageType }} · {{ hit.completeness }}</strong><p>{{ hit.snippet }}</p><button type="button" @click="readEvidence(hit)">查看本地内容</button><button type="button" @click="attachKnowledgeHit(hit)">加入此片段</button><button v-if="materialScope==='本节' && !evidenceUnavailable(hit) && outline?.confirmed" type="button" @click="chooseEvidence(hit)">用于本节生成</button></div>
        <template v-if="materialScope==='本节'">
          <h4>本节已选知识依据</h4><div v-if="!evidenceSelections.length" class="ops-hint">尚未选用任何片段。</div><div v-for="item in evidenceSelections" :key="item.id" class="evidence-item"><strong>{{ item.documentTitle }} · V{{ item.documentVersion }} · {{ item.usageType }}</strong><small>选用理由：{{ item.selectionReason }}</small><p>{{ item.excerpt.slice(0,240) }}</p><button type="button" @click="evidenceCurrent=item;evidenceText=item.excerpt;evidenceMode=item.completeness==='本地原文可用'&&item.usageType!=='写法参考'?'原文摘录':'起草表述'">查看与插入</button><button type="button" @click="forgetEvidence(item)">移除选用</button></div>
          <div v-if="evidenceCurrent" class="evidence-preview"><h4>插入正文预览：{{ evidenceCurrent.documentTitle }}</h4><p>原文摘录须与选中切片完全一致；起草表述插入后标记待核。</p><el-input v-model="evidenceInstruction" placeholder="可选：起草要求" /><button class="secondary-button" type="button" :disabled="evidenceBusy" @click="draftEvidence">{{ evidenceBusy?'处理中…':'根据选用依据起草' }}</button><el-radio-group v-model="evidenceMode"><el-radio value="原文摘录" :disabled="evidenceCurrent.completeness!=='本地原文可用'||evidenceCurrent.usageType==='写法参考'">插入原文摘录</el-radio><el-radio value="起草表述">插入起草表述</el-radio></el-radio-group><el-input v-model="evidenceText" type="textarea" :rows="6" /><button class="primary-button" type="button" :disabled="evidenceBusy||!evidenceText.trim()" @click="insertEvidence">确认插入新版本</button></div>
        </template>
      </div>
      <div v-else class="material-oa-pane"><p>此处显示当前任务由 OA 已同步的材料。{{ materialScope==='本节' ? '可加入本节。' : '已在通篇材料清单中。' }}</p><article v-for="item in oaMaterials" :key="item.id" class="evidence-item"><strong>{{ item.materialName }}</strong><small>{{ item.authorityLevel }} · {{ item.permissionStatus }}</small><p>{{ item.selectedFragment || '已同步文档内容' }}</p><button v-if="materialScope==='本节'" type="button" @click="addOaToSection(item)">加入本节</button></article><p v-if="!oaMaterials.length" class="evidence-readonly-note">当前任务没有 OA 已同步文档。</p><button class="secondary-button" type="button" @click="selectMaterialSource('OA')">刷新已同步材料</button></div>
      <template #footer><button class="secondary-button" type="button" @click="materialDialog=false">{{ materialForm.sourceType==='上传' || editingMaterial ? '取消' : '完成' }}</button><button v-if="materialForm.sourceType==='上传' || editingMaterial" class="primary-button" type="button" @click="addMaterial">{{ editingMaterial ? '保存修改' : '加入清单' }}</button></template>
    </el-dialog>
    <el-dialog v-model="submitDialog" title="提交前检查" width="620px">
      <p class="conflict-intro">按单位配置的提交门禁逐项检查。全部通过后才能提交；提交后该版本受保护，不会被版本保留策略清理。</p>
      <ul v-if="submission" class="gate-rules">
        <li v-for="rule in submission.rules" :key="rule.code" :class="rule.passed ? 'passed' : 'failed'"><b>{{ rule.passed ? '✓' : '✕' }}</b><div><strong>{{ rule.name }}</strong><small>{{ rule.message }}</small></div></li>
      </ul>
      <template #footer><button class="secondary-button" type="button" @click="submitDialog=false">关闭</button><button class="primary-button" type="button" :disabled="!submission?.passed || submitting" @click="confirmSubmission">{{ submitting ? '正在提交…' : task?.sourceSystem === 'OA' ? '提交并回传 OA' : '提交' }}</button></template>
    </el-dialog>
    <el-dialog v-model="versionDialog" title="版本记录" width="720px">
      <p class="conflict-intro">AI 生成版本保留 30 天、每篇最多 50 个，到期标记 7 天后清理正文；人工提交、大纲确认、审校前后版本永久保留。重要版本可手动保护。</p>
      <div class="version-list">
        <article v-for="version in versions" :key="version.versionNumber" :class="{ current: version.versionNumber === document?.currentVersion }">
          <b>V{{ version.versionNumber }}</b>
          <div><strong>{{ version.changeDescription || version.changeSource }}</strong><small>{{ version.versionType }} · {{ new Date(version.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</small></div>
          <span v-if="versionState(version)" class="version-state" :class="versionState(version)!.cls">{{ versionState(version)!.label }}</span>
          <span v-if="version.versionNumber === document?.currentVersion" class="version-state current">当前</span>
          <footer>
            <button v-if="!version.contentPurged && version.versionNumber !== document?.currentVersion" type="button" @click="compareVersion(version)">对比当前</button>
            <button v-if="!version.contentPurged && version.versionNumber !== document?.currentVersion" type="button" @click="restoreVersion(version)">恢复</button>
            <button v-if="!version.contentPurged" type="button" @click="toggleProtection(version)">{{ version.protectedVersion ? '取消保护' : '保护' }}</button>
          </footer>
        </article>
      </div>
    </el-dialog>
    <el-dialog v-model="versionCompareOpen" title="版本对比" width="860px">
      <DocumentDiffView v-if="versionCompare" :before="versionCompare.before" :after="versionCompare.after" :before-label="versionCompare.beforeLabel" :after-label="versionCompare.afterLabel" />
    </el-dialog>
    <TypesetDialog v-if="document && task" v-model="typesetOpen" :task-id="taskId" :document-type-code="task.documentTypeCode" :current-version="document.currentVersion" />
    <ImitateOutlineDialog v-model="imitateOpen" :task-id="taskId" @created="imitatedOutline" />
    <DocumentAssistDialog v-if="document" v-model="assistOpen" :task-id="taskId" :mode="assistMode" :outline-node-id="selectedNodeId" :outline-confirmed="Boolean(outline?.confirmed)" @applied="appliedAssist" />


    <el-dialog v-model="citationDialog" title="核对知识引用" width="620px" class="task-dialog"><p>请把当前段落中的具体表述与本地原文的连续摘录逐一核对。确认后才标为“已引用”。</p><el-form label-position="top"><el-form-item label="当前段落中的具体表述"><el-input v-model="citationFragment" type="textarea" :rows="3" /></el-form-item><el-form-item label="对应的本地原文摘录"><el-input v-model="citationSourceExcerpt" type="textarea" :rows="5" /></el-form-item></el-form><template #footer><button class="secondary-button" type="button" @click="citationDialog=false">取消</button><button class="primary-button" type="button" @click="confirmCitation">核对并确认引用</button></template></el-dialog>
    <SelectionRewriteDialog v-if="rewrite" v-model="rewriteOpen" :operation="rewrite.operation" :selected-text="rewrite.request.text" :candidates="rewrite.candidates" :loading="rewrite.loading" @regenerate="loadCandidates" @adopt="adoptCandidate" />
    <el-dialog :model-value="!!commentDraft" :title="commentDraft ? `批注 · 第 ${commentDraft.paragraph.paragraphOrder} 段` : '批注'" width="560px" @close="commentDraft=undefined">
      <form v-if="commentDraft" class="comment-form" @submit.prevent="submitComment">
        <div v-if="commentDraft.quotedText" class="comment-form-quote"><span>引用</span><p>{{ commentDraft.quotedText }}</p><button type="button" @click="commentDraft.quotedText=''">移除引用</button></div>
        <p v-else class="comment-form-hint">未选中文字，批注将针对整段。可先在正文中选中文字再添加批注。</p>
        <div class="comment-form-types" role="radiogroup" aria-label="批注类型"><label v-for="type in (['意见', '批注'] as const)" :key="type"><input v-model="commentDraft.commentType" type="radio" :value="type"> {{ type }}</label></div>
        <textarea v-model="commentDraft.commentText" rows="5" maxlength="10000" aria-label="批注内容" placeholder="写下意见或修改建议" />
      </form>
      <template #footer><button class="secondary-button" type="button" @click="commentDraft=undefined">取消</button><button class="primary-button" type="button" :disabled="commentDraft?.saving" @click="submitComment">添加批注</button></template>
    </el-dialog>
    <el-dialog :model-value="!!conflict" title="段落已被他人修改" width="760px" @close="conflict=undefined">
      <p class="conflict-intro">你编辑期间，该段落已形成新版本。请比对后选择：用你的修改覆盖最新版本，或放弃你的修改。系统不会自动合并。</p>
      <div v-if="conflict" class="conflict-compare">
        <section><h4>你的修改</h4><p>{{ conflict.mine }}</p></section>
        <section><h4>当前最新版本</h4><p>{{ conflict.latest.plainText }}</p></section>
      </div>
      <template #footer><button class="secondary-button" type="button" @click="conflict=undefined">继续编辑</button><button class="secondary-button" type="button" @click="discardMine">放弃我的修改</button><button class="primary-button" type="button" @click="overwriteWithMine">用我的修改覆盖</button></template>
    </el-dialog>
  </AppShell>
</template>

<style scoped>
.pending-suggestions{margin-left:8px;padding:1px 8px;border-radius:999px;background:#e8f0fe;color:#1a56db;font-size:12px}
.paper-sheet article footer button.propose{color:#1a56db}
.resolved-toggle{display:flex;align-items:center;gap:4px;cursor:pointer;font-size:12px;color:#5b626d;white-space:nowrap}
.orphan-comments{margin-top:24px;padding-top:16px;border-top:1px dashed #e5e7eb}
.orphan-comments h4{margin:0;font-size:13px;color:#4e5561}
.comment-form{display:grid;gap:12px}
.comment-form-quote{display:grid;grid-template-columns:auto 1fr auto;gap:10px;align-items:start;padding:10px 12px;background:#fdf8ec;border-left:3px solid #d8a43a}
.comment-form-quote span{font-size:12px;color:#7a5612}
.comment-form-quote p{margin:0;font-size:14px;line-height:1.7;max-height:120px;overflow:auto;white-space:pre-wrap}
.comment-form-quote button{border:0;background:none;color:#4e5561;cursor:pointer;font-size:12px}
.comment-form-hint{margin:0;color:#4e5561;font-size:13px}
.comment-form-types{display:flex;gap:16px;font-size:14px}
.comment-form textarea{border:1px solid #d0d5dd;padding:10px;font:inherit;resize:vertical}
.gate-rules{margin:0;padding:0;list-style:none;display:grid;gap:8px}
.gate-rules li{display:grid;grid-template-columns:28px 1fr;gap:10px;align-items:start;padding:10px 12px;border-radius:10px;border:1px solid #e5e7eb}
.gate-rules li b{width:24px;height:24px;border-radius:50%;display:grid;place-items:center;color:#fff;font-size:13px}
.gate-rules li.passed b{background:#22a06b}
.gate-rules li.failed{border-color:#f6cfcb;background:#fdf0ef}
.gate-rules li.failed b{background:#c4302b}
.gate-rules div{display:grid;gap:2px}
.gate-rules strong{font-size:14px}
.gate-rules small{color:#646a73;font-size:13px}
.version-list{display:grid;gap:8px;max-height:460px;overflow:auto}
.version-list article{display:grid;grid-template-columns:48px 1fr auto auto auto;gap:10px;align-items:center;padding:10px 12px;border:1px solid #e5e7eb;border-radius:10px}
.version-list article.current{border-color:#f6cfcb;background:#fdf0ef}
.version-list b{color:#c4302b}
.version-list div{display:grid;gap:2px;min-width:0}
.version-list strong{font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.version-list small{color:#6b7280;font-size:12px}
.version-list footer{display:flex;gap:6px}
.version-list footer button{padding:4px 10px;border:1px solid #e5e7eb;border-radius:6px;background:#fff;cursor:pointer;font-size:13px}
.version-state{padding:1px 8px;border-radius:999px;font-size:12px;background:#f0f2f5;color:#646a73}
.version-state.protected{background:#e8f5ee;color:#18794e}
.version-state.pending{background:#fff4e5;color:#9a5b13}
.version-state.purged{background:#f0f2f5;color:#6b7280}
.version-state.current{background:#fdf0ef;color:#c4302b}
.origin-tag{margin-right:8px;padding:1px 8px;border-radius:999px;font-style:normal;font-size:12px;cursor:help}
.origin-tag.ai{background:#e8f0fe;color:#1a56db}
.origin-tag.quote{background:#e8f5ee;color:#18794e}
.origin-tag.manual{background:#f0f2f5;color:#646a73}
.disclosure-toggle{display:flex;align-items:center;gap:6px;padding:0 10px;color:#c3cadb;font-size:13px;cursor:pointer;white-space:nowrap}
.lease-blocked{margin:6px 0 0;padding:6px 10px;border-radius:6px;background:#fff4e5;color:#9a5b13;font-size:13px}
.conflict-intro{margin:0 0 14px;color:#646a73;font-size:14px;line-height:1.7}
.conflict-compare{display:grid;grid-template-columns:1fr 1fr;gap:14px}
.conflict-compare section{padding:14px;border:1px solid #e5e7eb;border-radius:10px;background:#f8f9fb}
.evidence-search{display:flex;gap:8px;margin:14px 0}.evidence-item{padding:12px 0;border-bottom:1px solid #e5e7eb}.evidence-item p{margin:6px 0;color:#555;white-space:pre-wrap;max-height:90px;overflow:auto}.evidence-item button{margin-right:10px;color:#b72b26}.evidence-item small{display:block;color:#9a6a37}.evidence-preview{margin-top:18px;padding:14px;border:1px solid #e5e7eb;background:#ffffff}.evidence-preview>*{margin-bottom:10px}
.knowledge-material-guide{padding:12px 14px;border:1px solid #e5e7eb;border-radius:6px;background:#ffffff;color:#555;line-height:1.6}
.material-source-tabs{display:flex;gap:8px;margin-bottom:16px}.material-source-tabs button{flex:1;padding:10px;border:1px solid #e5e7eb;border-radius:6px;background:#fff;color:#333;cursor:pointer}.material-source-tabs button.active{border-color:#c8322c;background:#fff3f1;color:#b52c27;font-weight:600}.material-knowledge-pane{max-height:62vh;overflow:auto}.material-oa-pane{min-height:160px;line-height:1.6}.evidence-confirm-actions{display:flex;justify-content:flex-end;gap:8px;margin-top:12px}
.evidence-readonly-note{padding:9px 12px;border:1px solid #e5e7eb;border-radius:6px;background:#ffffff;color:#8b4a33}
.evidence-browser{display:grid;grid-template-columns:180px 250px minmax(0,1fr);height:350px;border:1px solid #e5e7eb;border-radius:8px;overflow:hidden;background:#fff}
.evidence-browser>aside,.evidence-browser>section{min-width:0;overflow:auto;padding:12px;border-right:1px solid #e5e7eb}.evidence-browser>section:last-child{border-right:0}
.evidence-browser strong{display:block;margin-bottom:8px}.evidence-browser button{display:block;width:100%;margin:0 0 4px;padding:9px;text-align:left;border:1px solid transparent;border-radius:5px;background:transparent;color:#333;cursor:pointer;line-height:1.4}.evidence-browser button:hover,.evidence-browser button.active{border-color:#e6bbb5;background:#fff5f3}.evidence-browser button small{display:block;color:#777}.evidence-browser .evidence-item button{width:auto;color:#b72b26;border-color:#e5b8b1}.evidence-browser .evidence-item button:disabled{opacity:.5;cursor:not-allowed}
@media(max-width:760px){.evidence-browser{grid-template-columns:1fr;height:auto}.evidence-browser>aside,.evidence-browser>section{max-height:220px;border-right:0;border-bottom:1px solid #e5e7eb}}
.conflict-compare h4{margin:0 0 8px;font-size:14px}
.conflict-compare p{margin:0;white-space:pre-wrap;font-size:14px;line-height:1.8;max-height:320px;overflow:auto}
.editor-workspace{padding:16px 28px 20px;display:flex;flex-direction:column;height:calc(100vh - 56px);box-sizing:border-box;overflow:hidden}
.editor-command{flex-shrink:0;background:#fff;color:var(--ink);padding:14px 22px;display:flex;align-items:flex-end;justify-content:space-between;gap:20px;border:1px solid var(--line);border-top:3px solid var(--red);border-radius:10px 10px 0 0}
.editor-command a{color:var(--muted);font-size:13px;margin-right:14px}
.editor-command h2{font:500 22px/1.25 "Noto Sans SC",sans-serif;margin:8px 0 4px}
.editor-command p{margin:0;color:var(--muted);font-size:13px}
.editor-status{display:flex;flex-wrap:wrap;justify-content:flex-end;align-items:center;gap:8px}
.editor-status span{display:grid;white-space:nowrap;padding:0 12px;border-right:1px solid var(--line);color:var(--muted);font-size:12px}
.editor-status b{color:var(--ink);margin-top:2px;font-size:13px}
.editor-status button{white-space:nowrap;border:1px solid #cbd1db;border-radius:6px;background:#fff;color:var(--ink);padding:7px 11px;cursor:pointer;font-size:13px}
.editor-status button:hover{color:var(--red);border-color:#e8aaa6;background:var(--red-soft)}
.editor-columns{flex:1;min-height:0;display:grid;grid-template-columns:260px 300px minmax(480px,1fr);border:1px solid #e5e7eb;border-top:0;background:#f0f2f5}
.material-column,.outline-column{border-right:1px solid #e5e7eb;padding:16px 14px;overflow:auto;min-height:0;background:#fff}
.column-head{display:flex;justify-content:space-between;align-items:flex-start;gap:10px;margin-bottom:12px}
.column-head h3,.ops-title-row h3{font:600 17px/1.2 "Noto Sans SC",sans-serif;margin:0}
.column-sub,.ops-meta{margin:6px 0 0;color:#7a818c;font-size:12px;line-height:1.5}
.column-sub b{font-weight:600;color:#c4302b}
.column-sub b.confirmed{color:#48705a}
.column-action{flex-shrink:0;border:1px solid #d0d5dd;border-radius:6px;background:#fff;color:var(--ink);padding:6px 10px;font-size:12px;cursor:pointer;white-space:nowrap;line-height:1.2}
.column-action.icon{width:32px;height:32px;padding:0;font-size:18px}
.column-action:hover{border-color:#e8aaa6;color:var(--red)}
.material-block+.material-block{margin-top:18px;padding-top:16px;border-top:1px solid #e5e7eb}
.material-column article{background:#fff;border-left:3px solid #567363;padding:12px;margin-bottom:10px}
.material-column article[data-permission=拒绝]{border-color:#c4302b}
.material-column article.knowledge-card{border-left-color:#8a5a44}
.material-column article header{display:flex;justify-content:space-between;font-size:12px;color:#7a818c}
.material-column article h4{font-size:14px;margin:8px 0}
.material-column article p{font-size:12px;color:#646a73;line-height:1.6;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}
.material-column article footer{display:flex;justify-content:space-between;align-items:end;gap:8px}
.material-column article footer small{font-size:12px;color:#999}
.material-column article button{border:0;background:none;color:#c4302b;cursor:pointer;font-size:12px}
.snapshot-button,.append-node{width:100%;border:1px dashed #aeb4bd;border-radius:6px;background:transparent;padding:10px;cursor:pointer;color:#4e5561;margin-top:8px}
.outline-tree{display:flex;flex-direction:column;gap:2px}
.outline-item{display:flex;align-items:center;gap:6px;width:100%;border:0;border-radius:6px;background:transparent;padding:8px 10px;text-align:left;cursor:pointer;color:var(--ink);font:inherit;font-size:13px;line-height:1.45}
.outline-item:hover{background:#f4f6f9}
.outline-item.active{background:var(--red-soft);color:var(--red)}
.outline-item.level-1{font-weight:600}
.outline-item.level-2{padding-left:26px;color:#374151}
.outline-item.level-3{padding-left:44px;color:#4e5561;font-size:12.5px}
.outline-item.active.level-2,.outline-item.active.level-3{color:var(--red)}
.outline-label{flex-shrink:0;color:#8a919c;font-variant-numeric:tabular-nums}
.outline-item.active .outline-label{color:var(--red)}
.outline-text{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.outline-done{flex-shrink:0;font-style:normal;font-size:8px;color:#18794e}
.outline-heading :deep(.ProseMirror){font-weight:700}.outline-actions{position:sticky;bottom:-16px;display:flex;gap:8px;margin-top:12px;padding:12px 0 16px;background:#fff;border-top:1px solid #e5e7eb}
.outline-actions button{flex:1;border:1px solid #d0d5dd;border-radius:6px;background:#fff;padding:9px;cursor:pointer;font-size:13px;color:var(--ink)}
.outline-actions button.arrange:hover{border-color:#e8aaa6;color:var(--red)}
.outline-actions button.confirm{background:var(--red);color:#fff;border-color:var(--red)}
.document-column{display:flex;flex-direction:column;min-height:0;overflow:hidden;position:relative;background:#eef0f3}
.document-ops{flex-shrink:0;padding:14px 20px 12px;background:#f4f6f9;border-bottom:1px solid #e5e7eb;z-index:2;display:grid;gap:10px}
.ops-title-row{display:flex;justify-content:space-between;align-items:flex-start;gap:12px}
.ops-actions{display:flex;align-items:center;gap:10px;flex-shrink:0}
.ops-secondary,.ops-primary{border-radius:6px;padding:8px 14px;font-size:13px;cursor:pointer;white-space:nowrap;line-height:1.2}
.ops-secondary{border:1px solid #d0d5dd;background:#fff;color:#b8322b}
.ops-secondary:disabled,.ops-primary:disabled{opacity:.55;cursor:not-allowed}
.ops-primary{border:0;background:#c4302b;color:#fff;min-width:112px}
.ops-hint{margin:0;color:#7a818c;font-size:12px}
.rebuild-result{margin:0;padding:8px 12px;border:1px solid #e6d4b7;border-radius:6px;background:#f8f9fb;color:#765a2d;font-size:12px;line-height:1.5}
.generation-bar{display:flex;align-items:stretch;justify-content:space-between;gap:14px;background:#fff;border:1px solid #d9dde3;border-radius:8px;padding:12px 14px}
.generation-fields{display:grid;gap:4px;flex:1;min-width:0}
.generation-label{font-size:11px;color:#7a818c;letter-spacing:.04em}
.generation-fields strong{font-size:14px;color:var(--ink)}
.generation-instruction{display:grid;gap:4px;margin-top:6px;font-size:12px;color:#5b626d}
.generation-instruction input{border:1px solid #d9dde3;border-radius:6px;background:#f8f9fb;padding:7px 10px;font:inherit;color:var(--ink)}
.document-scroll{flex:1;min-height:0;overflow:auto;padding:12px 20px 22px}
.paper-sheet{background:#fff;max-width:760px;margin:0 auto;padding:58px 72px;box-shadow:0 8px 24px rgba(16,24,40,.06)}
.paper-sheet>header{text-align:center;border-bottom:1px solid #eef0f3;padding-bottom:30px}
.paper-sheet>header span,.paper-sheet>header small{font-size:13px;color:#999}
.paper-sheet h1{font:600 26px/1.45 "Noto Sans SC",sans-serif}
.paper-sheet>article{padding:24px 0;border-bottom:1px solid #eef0f3}
.paper-sheet>article.dimmed{opacity:.32}
.paper-sheet>article.active{box-shadow:-3px 0 #c4302b;padding-left:18px}
.paragraph-meta{display:flex;justify-content:space-between;font-size:12px;color:#999}
.paper-sheet textarea{border:0;width:100%;box-sizing:border-box;resize:vertical;font:16px/2 "Noto Sans SC",sans-serif;color:#1f2329;margin-top:8px}
.paper-sheet article footer{display:flex;justify-content:space-between;color:#999;font-size:12px}
.paper-sheet article footer button{border:0;background:none;color:#646a73;cursor:pointer;margin-left:10px}
.document-empty{text-align:center;padding:130px 30px;color:#7a818c}
.document-empty>span{display:inline-grid;place-items:center;width:70px;height:70px;border:1px solid #c3c8d0;font:32px sans-serif}
.document-empty h3{font:500 22px sans-serif}
.empty-generate{margin-top:8px;border:0;border-radius:8px;background:var(--red);color:#fff;padding:11px 28px;font-size:15px;cursor:pointer}
.empty-generate:disabled{opacity:.6;cursor:wait}
.ops-secondary.ops-strong:not(:disabled){background:var(--red);border-color:var(--red);color:#fff}
.paragraph-inspector{position:sticky;bottom:0;margin:20px 0 0 auto;background:#fff;color:var(--ink);padding:10px 16px;width:max-content;display:flex;gap:12px;font-size:13px;border:1px solid var(--line);border-radius:8px;box-shadow:var(--shadow)}
.paragraph-inspector small{color:var(--muted)}
.editor-empty{padding:28px 8px;text-align:center;color:#8a919c;font-size:12px;line-height:1.7}
.material-form{display:grid;gap:15px}
.material-form>div{display:grid;grid-template-columns:1fr 1fr;gap:14px}
.material-form label{display:grid;gap:6px;color:#646a73;font-size:14px}
.material-form input,.material-form select,.material-form textarea{border:1px solid #d0d5dd;background:#f8f9fb;padding:10px;font:inherit;resize:vertical}
.file-drop{border:1px dashed #9aa1ab;padding:18px;background:#f4f6f9;cursor:pointer}
.file-drop span{color:#7a818c}
.manual-divider{text-align:center!important;display:block!important;color:#9aa1ab;font-size:13px}
.manual-divider:before,.manual-divider:after{content:"";display:inline-block;width:32%;border-top:1px solid #d9dde3;vertical-align:middle;margin:0 10px}
.stream-preview{background:#f8f9fb;border:1px solid var(--line);border-left:3px solid var(--red);border-radius:8px;padding:12px 14px;color:var(--ink)}
.stream-preview span{font-size:12px;color:var(--red)}
.stream-preview p{font:13px/1.8 "Noto Sans SC",sans-serif;white-space:pre-wrap;margin:8px 0 0}
@media(max-width:1200px){.editor-columns{grid-template-columns:220px 260px minmax(400px,1fr)}}
</style>

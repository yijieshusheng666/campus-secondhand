<script setup>
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import { useCurrentUser } from '../composables/useCurrentUser'
import { sessionGeneration } from '../session'
import { getPages } from '../utils/pages.js'
import { formatTime } from '../utils/format'
import DisputeEvidenceHistory from './DisputeEvidenceHistory.vue'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  orderId: { type: [Number, String], default: null }
})
const emit = defineEmits(['update:modelValue', 'updated'])
const user = useCurrentUser()
const api = useApiRequest('纠纷操作失败，请刷新后重试')
const records = ref([])
const selectedId = ref(null)
const active = computed(() => records.value.find(d => d.id === selectedId.value) || null)
const loading = ref(false), error = ref(false), busy = ref(false)
const kind = ref('description'), content = ref(''), proofFile = ref(null), appeal = ref('')
const messages = ref([]), messageId = ref(null), messagesLoading = ref(false), olderAvailable = ref(false), messageError = ref(false)
let readRun = 0, actionRun = 0, messageRun = 0
const IMAGE_TYPES = new Set(['image/jpeg', 'image/png', 'image/gif'])
function clearMessages() {
  ++messageRun
  messages.value = []
  messageId.value = null
  olderAvailable.value = false
  messagesLoading.value = false
  messageError.value = false
}
function resetDraft() {
  kind.value = 'description'
  content.value = ''
  proofFile.value = null
  appeal.value = ''
  clearMessages()
}
function clear() {
  ++readRun
  ++actionRun
  loading.value = false
  busy.value = false
  error.value = false
  records.value = []
  selectedId.value = null
  resetDraft()
}
function close() { emit('update:modelValue', false) }
onBeforeUnmount(clear)
watch(() => [props.modelValue, props.orderId, user.value?.id], () => {
  clear()
  if (props.modelValue && props.orderId && user.value) void load()
}, { immediate: true })
watch(selectedId, resetDraft)
watch(kind, type => {
  content.value = ''
  proofFile.value = null
  clearMessages()
  if (type === 'message' && active.value?.canAddEvidence) void loadMessages()
})

async function load() {
  if (!props.modelValue || !props.orderId || !user.value) return
  const ticket = ++readRun, expected = sessionGeneration()
  loading.value = true
  error.value = false
  try {
    const { data } = await getPages(api, '/disputes/order/' + props.orderId)
    if (ticket !== readRun || expected !== sessionGeneration() || !props.modelValue) return
    if (!data?.success || !Array.isArray(data.data)) throw new Error('Invalid dispute response')
    records.value = data.data
    if (!records.value.some(d => d.id === selectedId.value)) {
      selectedId.value = (records.value.find(d => d.status === '待处理') || records.value[0])?.id ?? null
    }
  } catch (e) {
    if (ticket !== readRun || expected !== sessionGeneration() || !props.modelValue) return
    records.value = []
    selectedId.value = null
    if (e.code !== 'ERR_CANCELED') error.value = true
  } finally {
    if (ticket === readRun) loading.value = false
  }
}
function participantPeer(d) {
  return user.value?.id === d.initiatorId ? d.respondentId : d.initiatorId
}
async function loadMessages(older = false) {
  const d = active.value
  if (!d?.canAddEvidence || messagesLoading.value || kind.value !== 'message') return
  const ticket = ++messageRun, expected = sessionGeneration()
  messagesLoading.value = true
  messageError.value = false
  try {
    const params = { goodsId: d.goodsId, peerId: participantPeer(d), size: 100 }
    if (older && messages.value.length) params.beforeId = messages.value[0].id
    const { data } = await api.get('/messages', { params })
    if (ticket !== messageRun || expected !== sessionGeneration() || active.value?.id !== d.id || kind.value !== 'message') return
    if (!Array.isArray(data)) throw new Error('Invalid conversation response')
    // Server page is chronological; keep stable IDs across repeated loads.
    messages.value = older ? [...new Map([...data, ...messages.value].map(m => [m.id, m])).values()] : data
    olderAvailable.value = data.length === params.size
  } catch (e) {
    if (ticket === messageRun && e.code !== 'ERR_CANCELED') messageError.value = true
  } finally {
    if (ticket === messageRun) messagesLoading.value = false
  }
}
function messageLabel(m) {
  const text = String(m.content || '')
  return '#' + m.id + ' · ' + formatTime(m.createdAt, 'minute') + ' · ' +
    (m.fromUserId === user.value?.id ? '我：' : '对方：') + text.slice(0, 60) + (text.length > 60 ? '…' : '')
}
function chooseFile(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  proofFile.value = null
  if (!file) return
  if (!IMAGE_TYPES.has(file.type) || !/\.(?:jpe?g|png|gif)$/i.test(file.name) || !file.size || file.size > 5 * 1024 * 1024) {
    ElMessage.warning('请选择不超过 5MB 的 JPEG、PNG 或 GIF 图片')
    return
  }
  proofFile.value = file
}
async function mutate(d, suffix, payload) {
  if (busy.value || loading.value || !props.modelValue || active.value?.id !== d.id) return
  const ticket = ++actionRun, expected = sessionGeneration()
  busy.value = true
  try {
    const { data } = await api.post('/disputes/' + d.id + suffix, payload)
    if (ticket !== actionRun || expected !== sessionGeneration() || !props.modelValue) return
    if (!data?.success) { ElMessage.error(data?.message || '未确认操作结果，请刷新后重试'); return }
    ElMessage.success(data.message || '已归档')
    resetDraft()
    await load()
    if (ticket === actionRun && expected === sessionGeneration()) emit('updated')
  } catch (e) {
    // Preserve input on failed submissions. Refresh authoritative eligibility after a race/deadline refusal.
    if (ticket === actionRun && expected === sessionGeneration() && e.response?.status === 409) await load()
  } finally {
    if (ticket === actionRun) busy.value = false
  }
}
function submitEvidence() {
  const d = active.value
  if (!d?.canAddEvidence || busy.value) return
  if (kind.value === 'image') {
    if (!proofFile.value) { ElMessage.warning('请先选择图片证据'); return }
    const form = new FormData()
    form.append('file', proofFile.value)
    form.append('content', content.value.trim())
    void mutate(d, '/evidence/image', form)
  } else if (kind.value === 'message') {
    if (!messages.value.some(m => m.id === messageId.value)) { ElMessage.warning('请选择有效的站内聊天记录'); return }
    // Send only the server message ID: the backend snapshots the authorized conversation entry.
    void mutate(d, '/evidence', { kind: 'message', messageId: messageId.value })
  } else {
    const text = content.value.trim()
    if (!text || text.length > 2000) { ElMessage.warning('请填写 1–2000 字证据说明'); return }
    void mutate(d, '/evidence', { kind: kind.value, content: text })
  }
}
function submitAppeal() {
  const d = active.value, text = appeal.value.trim()
  if (!d?.canAppeal || busy.value) return
  if (!text || text.length > 2000) { ElMessage.warning('请填写 1–2000 字申诉说明'); return }
  void mutate(d, '/appeal', { content: text })
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="交易纠纷记录与举证" width="min(720px, 94vw)" destroy-on-close
    @update:model-value="value => { if (!value) close() }">
    <section class="workbench" v-loading="loading">
      <div class="case-toolbar">
        <p>订单 #{{ orderId }} · 仅交易双方与有权平台管理员可查看本记录。</p>
        <el-button size="small" :loading="loading" :disabled="busy" @click="load">刷新纠纷状态</el-button>
      </div>
      <el-alert v-if="error" type="error" :closable="false" title="无法读取纠纷记录，请刷新重试。" />
      <el-empty v-else-if="!loading && !records.length" description="这笔订单暂无纠纷记录" :image-size="70" />
      <template v-if="active">
        <div v-if="records.length > 1" class="record-select">
          <label for="dispute-record">选择纠纷记录</label>
          <el-select id="dispute-record" v-model="selectedId" :disabled="busy || loading" aria-label="选择纠纷记录">
            <el-option v-for="d in records" :key="d.id" :value="d.id"
              :label="'纠纷 #' + d.id + ' · ' + d.status + ' · ' + formatTime(d.createdAt)" />
          </el-select>
        </div>
        <div class="case-title">
          <strong>{{ active.goodsTitle }} · 纠纷 #{{ active.id }}</strong>
          <el-tag :type="active.status === '待处理' ? 'warning' : 'success'">{{ active.status }}</el-tag>
        </div>
        <p>申请原因：{{ active.reason }}</p>
        <p class="case-detail" v-if="active.detail">情况说明：{{ active.detail }}</p>
        <p>申请时间：{{ formatTime(active.createdAt) }}</p>
        <div class="case-progress">
          <strong>举证截止：{{ formatTime(active.evidenceDeadline) || '待确认' }}（服务器时间）</strong>
          <div>买家已提交 {{ active.buyerEvidenceCount ?? '—' }} 条 · 卖家已提交 {{ active.sellerEvidenceCount ?? '—' }} 条</div>
          <p v-if="active.status === '待处理'">双方各有证据或 72 小时举证期届满后，才进入管理员裁定；期间仅冻结模拟交易状态。</p>
          <p v-else-if="active.appealDeadline">申诉截止：{{ formatTime(active.appealDeadline) }}（服务器时间，败诉方仅一次）</p>
          <p v-if="active.ruling">裁定结论：{{ active.ruling }} · {{ active.rulingNote }}</p>
        </div>
        <DisputeEvidenceHistory :key="active.id" :dispute="active" />
        <section v-if="active.canAddEvidence" class="composer">
          <h4>补充证据（{{ active.myEvidenceCount }} / {{ active.maxEvidencePerParticipant }} 条，提交后不可修改或删除）</h4>
          <p class="muted">仅提交与本纠纷相关的信息，不上传身份证、银行卡或无关个人信息。证据将展示给交易双方及平台管理员。</p>
          <label for="evidence-kind">证据类型</label>
          <el-select id="evidence-kind" v-model="kind" :disabled="busy || loading" aria-label="证据类型" class="full">
            <el-option label="情况说明" value="description" />
            <el-option label="交付凭证说明" value="delivery" />
            <el-option label="站内聊天记录" value="message" />
            <el-option label="图片证据" value="image" />
          </el-select>
          <template v-if="kind === 'message'">
            <p>仅可引用这笔交易双方的真实站内聊天记录，系统将留存服务器原始内容。</p>
            <el-select v-model="messageId" :loading="messagesLoading" :disabled="busy || loading" class="full"
              placeholder="选择聊天记录" aria-label="选择真实站内聊天记录" filterable>
              <el-option v-for="m in messages" :key="m.id" :label="messageLabel(m)" :value="m.id" />
            </el-select>
            <el-button v-if="olderAvailable" size="small" :loading="messagesLoading" :disabled="busy" @click="loadMessages(true)">加载更早聊天记录</el-button>
            <el-button v-if="messageError" size="small" :disabled="busy" @click="loadMessages(false)">重试聊天记录</el-button>
            <p v-if="!messages.length && !messagesLoading && !messageError" class="muted">双方暂无站内聊天记录，可选择其他证据类型。</p>
          </template>
          <template v-else>
            <div v-if="kind === 'image'" class="proof-file">
              <label for="dispute-image">选择图片证据（JPEG/PNG/GIF，最多 5MB）</label>
              <input id="dispute-image" type="file" accept="image/jpeg,image/png,image/gif" :disabled="busy || loading" @change="chooseFile" />
              <p v-if="proofFile">{{ proofFile.name }}<el-button text @click="proofFile = null" :disabled="busy">移除</el-button></p>
            </div>
            <el-input v-model="content" type="textarea" :rows="3" maxlength="2000" show-word-limit :disabled="busy || loading"
              :placeholder="kind === 'image' ? '图片说明（选填）' : '填写本次证据的说明（必填）'"
              aria-label="证据说明" />
          </template>
          <el-button class="submit-evidence" type="primary" :loading="busy" :disabled="loading || messagesLoading" @click="submitEvidence">提交证据并归档</el-button>
        </section>
        <el-alert v-else-if="active.status === '待处理'" type="info" :closable="false"
          :title="active.evidenceOpen ? '当前证据额度已用完，请等待平台处理。' : '举证期已结束，等待平台裁定；请刷新以查看最新状态。'" />
        <section v-if="active.canAppeal" class="composer">
          <h4>提交申诉（一次性）</h4>
          <p class="muted">申诉会登记并由人工复核，原模拟裁定和资金状态不会自动撤销。</p>
          <el-input v-model="appeal" type="textarea" :rows="3" maxlength="2000" show-word-limit :disabled="busy || loading"
            placeholder="填写需要复核的事实和理由" aria-label="申诉说明" />
          <el-button type="primary" :loading="busy" :disabled="loading" @click="submitAppeal">提交申诉</el-button>
        </section>
      </template>
    </section>
    <template #footer><el-button @click="close">关闭</el-button></template>
  </el-dialog>
</template>
<style scoped>
.workbench { min-height: 76px; text-align:left; }
.case-toolbar { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:8px; }
.case-toolbar p,.muted { font-size:12px; color:var(--el-text-color-secondary); }
.case-title { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px; margin:12px 0; }
.case-detail { white-space:pre-wrap; overflow-wrap:anywhere; }
.case-progress { background:var(--el-fill-color-light); border-radius:8px; padding:12px; line-height:1.7; }
.record-select { display:grid; gap:6px; margin:10px 0; }
.composer { border-top:1px solid var(--el-border-color); padding:12px 0; display:grid; gap:8px; }
.composer h4 { margin:0; }
.full,.proof-file { width:100%; }
.proof-file { display:grid; gap:5px; }
.proof-file p { overflow-wrap:anywhere; }
</style>

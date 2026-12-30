<script setup>
import { getPages } from '../../utils/pages.js'
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useApiRequest } from '../../composables/useApiRequest'
import { useCurrentUser } from '../../composables/useCurrentUser'
import { sessionGeneration } from '../../session'
import { formatTime } from '../../utils/format'
import DisputeEvidenceHistory from '../../components/DisputeEvidenceHistory.vue'

const user = useCurrentUser()
const api = useApiRequest('纠纷操作失败，请刷新后重试')
const pending = ref([]), handled = ref([])
const loading = ref(false), failed = ref(false)
const rulingNote = ref({}), appealNote = ref({})
const submitting = ref(null)
let sequence = 0
let alive = true
onBeforeUnmount(() => { alive = false; sequence++ })

async function loadDisputes() {
  if (!user.value) return
  const ticket = ++sequence, expected = sessionGeneration()
  loading.value = true
  failed.value = false
  try {
    const { data } = await getPages(api, '/disputes/pending', { fields: ['data', 'handledList'] })
    if (!alive || ticket !== sequence || expected !== sessionGeneration()) return
    if (!data?.success) throw new Error('Invalid dispute response')
    pending.value = data.data
    handled.value = data.handledList
  } catch (e) {
    if (!alive || ticket !== sequence || expected !== sessionGeneration()) return
    pending.value = []
    handled.value = []
    if (e.code !== 'ERR_CANCELED') failed.value = true
  } finally {
    if (alive && ticket === sequence) loading.value = false
  }
}
function sellerOutcome(d) {
  if (d.sellerRulingOrderStatus === '已完成') return '驳回诉求 · 模拟结算'
  if (['待发货', '已发货'].includes(d.sellerRulingOrderStatus)) return '驳回诉求 · 恢复' + d.sellerRulingOrderStatus
  return '驳回诉求 · 履约来源待核实'
}
function pendingHint(d) {
  if (d.canRule) return '已满足裁定条件。请先阅读全部证据、核对事实并记录裁定依据。'
  if (d.evidenceOpen && (!d.buyerEvidenceCount || !d.sellerEvidenceCount)) return '尚待双方举证或举证截止；现在不能裁定。'
  return '当前账号或订单状态不满足裁定条件，请刷新核对。'
}
async function act(d, suffix, payload, confirmation, label) {
  if (submitting.value !== null || loading.value) return
  const expected = sessionGeneration()
  // A modal decision belongs to the session that opened it.
  submitting.value = d.id
  try {
    try { await ElMessageBox.confirm(confirmation, label, { type: 'warning' }) }
    catch { return }
    if (!alive || expected !== sessionGeneration()) return
    const { data } = await api.post('/disputes/' + d.id + suffix, payload)
    if (!alive || expected !== sessionGeneration()) return
    if (!data?.success) { ElMessage.error(data?.message || '未确认处理结果，请刷新'); return }
    ElMessage.success(data.message || '已记录')
    if (suffix === '/rule') delete rulingNote.value[d.id]
    else delete appealNote.value[d.id]
    await loadDisputes()
  } catch (e) {
    if (alive && expected === sessionGeneration() && [403, 404, 409].includes(e.response?.status)) await loadDisputes()
  } finally {
    if (alive) submitting.value = null
  }
}
function rule(d, ruling) {
  if (!d.canRule) return
  const note = (rulingNote.value[d.id] || '').trim()
  if (!note || note.length > 500) { ElMessage.warning('请填写 1–500 字裁定依据和说明'); return }
  if (ruling === '支持买家') {
    void act(d, '/rule', { ruling, note }, '记录模拟退款，符合恢复条件的商品重新上架；不会真实转账。确定提交裁定？', '支持买家 · 模拟退款')
  } else {
    const target = d.sellerRulingOrderStatus
    if (!['已完成', '待发货', '已发货'].includes(target)) {
      ElMessage.warning('该订单缺少可靠履约来源，不能自动恢复或模拟结算')
      return
    }
    void act(d, '/rule', { ruling, note }, '驳回诉求后订单将进入「' + target + '」；不会产生真实放款。确定提交裁定？', sellerOutcome(d))
  }
}
function respond(d) {
  if (!d.canRespondAppeal) return
  const content = (appealNote.value[d.id] || '').trim()
  if (!content || content.length > 2000) { ElMessage.warning('请填写 1–2000 字复核意见'); return }
  void act(d, '/appeal-response', { content }, '记录一次正式人工申诉复核意见，原裁定和模拟交易状态不会自动撤销。确定提交？', '记录申诉复核意见')
}
onMounted(loadDisputes)
</script>
<template>
  <div class="dispute-toolbar">
    <el-alert type="info" :closable="false" title="所有退款和结算均为模拟交易。证据仅限有权处理人员阅览，不应传播。"/>
    <el-button :loading="loading" :disabled="submitting !== null" @click="loadDisputes">刷新纠纷列表</el-button>
  </div>
  <el-alert v-if="failed" type="error" :closable="false" title="纠纷列表加载失败，请刷新，不应将加载失败视为零条记录。" />
  <el-card class="section-card" shadow="never" v-loading="loading">
    <div class="section-header">
      <h3>待处理纠纷</h3>
      <el-tag v-if="pending.length" type="warning" size="small">{{ pending.length }} 条待处理</el-tag>
    </div>
    <el-empty v-if="!failed && !loading && !pending.length" description="没有待处理的纠纷" />
    <article v-for="d in pending" :key="d.id" class="dispute-card">
      <div class="dispute-head">
        <strong>{{ d.goodsTitle }}</strong>
        <el-tag size="small" type="warning">{{ d.reason }}</el-tag>
      </div>
      <p>订单号 {{ d.orderId }} ｜ 买家：{{ d.initiatorName }} ｜ 卖家：{{ d.respondentName }}</p>
      <p class="case-detail">{{ d.detail || '（申请人未填写补充说明）' }}</p>
      <div class="case-progress">
        <div>申请时间：{{ formatTime(d.createdAt) }}</div>
        <strong>举证截止：{{ formatTime(d.evidenceDeadline) || '待确认' }}（服务器时间）</strong>
        <p>买家 {{ d.buyerEvidenceCount ?? '—' }} 条 · 卖家 {{ d.sellerEvidenceCount ?? '—' }} 条</p>
        <el-tag :type="d.canRule ? 'success' : 'info'">{{ d.canRule ? '可裁定' : '暂不可裁定' }}</el-tag>
        <p>{{ pendingHint(d) }}</p>
      </div>
      <DisputeEvidenceHistory :dispute="d" />
      <el-input v-model="rulingNote[d.id]" type="textarea" :rows="3" maxlength="500" show-word-limit
        :disabled="loading || submitting !== null"
        aria-label="裁定依据和说明" placeholder="裁定依据和说明（必填，会记录在处理结果里）" />
      <div class="dispute-actions">
        <el-button type="danger" :loading="submitting === d.id" :disabled="!d.canRule || loading || submitting !== null"
          @click="rule(d, '支持买家')">支持买家 · 模拟退款</el-button>
        <el-button type="primary" :loading="submitting === d.id"
          :disabled="!d.canRule || !d.sellerRulingOrderStatus || loading || submitting !== null"
          @click="rule(d, '驳回买家')">{{ sellerOutcome(d) }}</el-button>
      </div>
    </article>
  </el-card>
  <el-card class="section-card" shadow="never" v-loading="loading">
    <div class="section-header"><h3>已裁定与申诉记录</h3></div>
    <el-empty v-if="!failed && !loading && !handled.length" description="还没有裁定记录" :image-size="70" />
    <article v-for="d in handled" :key="d.id" class="dispute-card done-card">
      <div class="dispute-head">
        <strong>{{ d.goodsTitle }}</strong>
        <el-tag size="small" :type="d.ruling === '支持买家' ? 'success' : 'info'">{{ d.ruling }}</el-tag>
      </div>
      <p>订单号 {{ d.orderId }} ｜ 买家：{{ d.initiatorName }} ｜ 卖家：{{ d.respondentName }}</p>
      <p v-if="d.rulingNote" class="case-detail">裁定说明：{{ d.rulingNote }}</p>
      <p>裁定时间：{{ formatTime(d.handledAt) }} ｜ 处理人：{{ d.handlerName || '平台' }}</p>
      <p v-if="d.appealDeadline">申诉截止：{{ formatTime(d.appealDeadline) }}（服务器时间）</p>
      <DisputeEvidenceHistory :dispute="d" />
      <section v-if="d.canRespondAppeal" class="appeal-section">
        <h4>待人工复核的申诉</h4>
        <p>复核意见只追加记录，不自动撤销裁定或产生真实资金交易。</p>
        <el-input v-model="appealNote[d.id]" type="textarea" :rows="3" maxlength="2000" show-word-limit
          :disabled="loading || submitting !== null" aria-label="申诉复核意见" placeholder="填写人工复核意见（必填）" />
        <el-button type="primary" :loading="submitting === d.id" :disabled="loading || submitting !== null" @click="respond(d)">提交申诉复核意见</el-button>
      </section>
    </article>
  </el-card>
</template>
<style scoped>
.dispute-toolbar { display:flex; align-items:center; flex-wrap:wrap; gap:12px; margin-bottom:12px; }
.dispute-toolbar .el-alert { flex:1 1 300px; }
.section-card { margin-bottom:16px; }
.section-header { display:flex; align-items:center; gap:8px; margin-bottom:10px; }
.section-header h3 { margin:0; font-size:15px; color:var(--ink-color); }
.dispute-card { border:1px solid var(--el-border-color-lighter); border-radius:10px; padding:14px; margin-bottom:12px; }
.done-card { background:var(--el-fill-color-lighter); }
.dispute-head { display:flex; align-items:center; flex-wrap:wrap; gap:10px; justify-content:space-between; }
.dispute-card p { font-size:13px; line-height:1.6; margin:6px 0; }
.case-detail { overflow-wrap:anywhere; white-space:pre-wrap; }
.case-progress { background:var(--el-fill-color-light); border-radius:8px; padding:12px; }
.dispute-actions { display:flex; flex-wrap:wrap; gap:8px; margin-top:12px; }
.dispute-actions :deep(.el-button + .el-button) { margin-left:0; }
.appeal-section { margin-top:12px; padding-top:12px; border-top:1px solid var(--el-border-color); }
.appeal-section .el-button { margin-top:8px; }
</style>

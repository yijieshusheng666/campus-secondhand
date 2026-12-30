<script setup>
import { getPages } from '../../utils/pages.js'
/**
 * 用户管理
 *
 * <p>数据源 GET /api/admin/users（AdminQueryController）。那个接口是白名单组装的，
 * **不返回 password** —— 这里不要试图在前端加任何"看密码"入口。</p>
 *
 * <p>写操作（改角色 / 禁用启用 / 重置密码）都走 /api/admin/**，由后端拦截器校验 admin 角色，
 * 且禁止对自己的账号做改角色 / 禁用操作，避免把自己锁在管理端外面。</p>
 */
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request, { friendlyError } from '../../api'
import PageNav from '../../components/PageNav.vue'
import { validStrongPassword } from '../../utils/sessionPolicy'
import { adminUserListRow, verificationLabel, validEvidenceReference, pendingVerificationDetail, verificationHistoryEntry } from '../../utils/verificationPolicy'
import { avatarUrl } from '../../avatars'
import { useCurrentUser } from '../../composables/useCurrentUser'

const currentUser = useCurrentUser()
const rows = ref([])
const loading = ref(false)
const acting = ref(false)
let sequence = 0
const kw = ref('')
const role = ref('')
const verified = ref('')
const detailVisible = ref(false)
const detailRow = ref(null)
const reviewDetail = ref(null)
const reviewLoading = ref(false)
const reviewError = ref('')
const historyVisible = ref(false)
const historyRows = ref([])
const historyLoading = ref(false)
const historyError = ref('')
const historyPage = ref(1)
const historyTotal = ref(null)
const HISTORY_SIZE = 20
let detailSequence = 0
let historySequence = 0
let detailController = null
let historyController = null
let detailExpiry = null
let historyExpiry = null
const PRIVATE_VIEW_MS = 10 * 60 * 1000
// History is an independent, explicit and audited read, not an action on
// the pending queue. It remains available after rejection, approval or withdrawal.
const canReadHistory = computed(() => detailVisible.value && !!detailRow.value?.id
  && currentUser.value?.role === 'admin' && currentUser.value.id !== detailRow.value.id)
const canReadPendingDetail = computed(() => canReadHistory.value && detailRow.value?.verificationStatus === 'PENDING')
const canDecide = computed(() => !!reviewDetail.value && canReadPendingDetail.value
  && detailRow.value.id === reviewDetail.value.id)


async function load() {
  const run = ++sequence
  loading.value = true
  try {
    const params = {}
    if (kw.value.trim()) params.kw = kw.value.trim()
    if (role.value) params.role = role.value
    if (verified.value !== '') params.verified = verified.value
    const { data } = await getPages(request, '/admin/users', { params })
    if (run !== sequence) return
    // Do not retain unexpected raw identity material from a list response, even if a stale API returns it.
    rows.value = (Array.isArray(data.data) ? data.data : []).map(adminUserListRow).filter(Boolean)
  } catch (e) {
    if (run === sequence) rows.value = []
  } finally {
    if (run === sequence) loading.value = false
  }
}

const stats = computed(() => {
  const total = rows.value.length
  const admins = rows.value.filter(r => r.role === 'admin').length
  const verifiedCount = rows.value.filter(r => r.verified).length
  const disabled = rows.value.filter(r => r.enabled === false).length
  return { total, admins, verified: verifiedCount, disabled }
})

function errorMessage(e, fallback) {
  return friendlyError(e?.response?.status, e?.response?.data, fallback)
}

async function changeRole(row) {
  const next = row.role === 'admin' ? 'user' : 'admin'
  const nextLabel = next === 'admin' ? '管理员' : '普通用户'
  try {
    await ElMessageBox.confirm(`确定将「${row.username}」设为${nextLabel}吗？`, '修改角色', { type: 'warning' })
  } catch { return }
  try {
    const { data } = await request.put(`/admin/users/${row.id}/role`, { role: next })
    if (data.success) {
      ElMessage.success(data.message || '角色已更新')
      load()
    } else {
      ElMessage.error(data.message || '操作失败')
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '操作失败，请稍后重试'))
  }
}

async function toggleEnabled(row) {
  const next = !row.enabled
  try {
    await ElMessageBox.confirm(
      next ? `确定启用「${row.username}」的账号吗？审核通过且仍有库存的商品将恢复交易资格。`
        : `禁用后「${row.username}」无法登录或接受新交易，未付款预订不可付款并将自动释放；已付款订单的退款和仲裁权益仍保留。确定禁用吗？`,
      next ? '启用账号' : '禁用账号', { type: 'warning' })
  } catch { return }
  try {
    const { data } = await request.put(`/admin/users/${row.id}/status`, { enabled: next })
    if (data.success) {
      ElMessage.success(data.message || '操作成功')
      load()
    } else {
      ElMessage.error(data.message || '操作失败')
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '操作失败，请稍后重试'))
  }
}

async function resetPassword(row) {
  let password
  try {
    const { value } = await ElMessageBox.prompt(
      '输入独立的12–64位临时强密码（字母和数字）。重置后旧会话立即失效，用户首次登录须改密；请通过可信渠道告知当事人。',
      '重置密码', {
        inputType: 'password', confirmButtonText: '重置', cancelButtonText: '取消',
        inputValidator: value => validStrongPassword(value) || '密码须满足强度和长度要求'
      })
    password = value
  } catch { return }
  try {
    const { data } = await request.post('/admin/users/' + row.id + '/reset-password', { password })
    if (data.success) ElMessage.success('密码已重置，首次登录需要改密')
    else ElMessage.error('密码重置失败')
  } catch (e) {
    ElMessage.error(errorMessage(e, '重置失败，请稍后重试'))
  } finally { password = '' }
}

function discardReviewDetails() {
  clearTimeout(detailExpiry)
  detailExpiry = null
  detailSequence++
  detailController?.abort()
  detailController = null
  reviewDetail.value = null
  reviewLoading.value = false
  reviewError.value = ''
}

function discardHistory() {
  clearTimeout(historyExpiry)
  historyExpiry = null
  historySequence++
  historyController?.abort()
  historyController = null
  historyRows.value = []
  historyVisible.value = false
  historyLoading.value = false
  historyError.value = ''
  historyPage.value = 1
  historyTotal.value = null
}

// Explicit, auditable retrieval of one pending applicant. Never load raw
// identity material automatically for every row or ordinary account details.
async function readPendingVerification() {
  discardReviewDetails()
  const id = detailRow.value?.id
  if (!canReadPendingDetail.value) return
  const run = ++detailSequence
  const controller = new AbortController()
  detailController = controller
  reviewLoading.value = true
  try {
    const { data } = await request.get('/admin/users/' + id + '/verification-detail', {
      signal: controller.signal, headers: { 'Cache-Control': 'no-store' }
    })
    if (run !== detailSequence || !canReadPendingDetail.value || detailRow.value?.id !== id) return
    reviewDetail.value = data?.success ? pendingVerificationDetail(data.data, id) : null
    if (!reviewDetail.value) reviewError.value = '未取得有效待核验资料，请刷新状态后重试。'
    else detailExpiry = setTimeout(discardReviewDetails, PRIVATE_VIEW_MS)
  } catch (e) {
    if (run === detailSequence) reviewError.value = errorMessage(e, '暂时无法读取待核验资料')
  } finally {
    if (run === detailSequence) {
      reviewLoading.value = false
      detailController = null
    }
  }
}

async function readHistory(next = 1) {
  const id = detailRow.value?.id
  if (!canReadHistory.value) return
  clearTimeout(historyExpiry)
  const run = ++historySequence
  historyController?.abort()
  const controller = new AbortController()
  historyController = controller
  historyVisible.value = true
  historyLoading.value = true
  historyError.value = ''
  historyPage.value = typeof next === 'number' ? next : 1
  historyRows.value = []
  historyTotal.value = null
  try {
    const { data } = await request.get('/admin/users/' + id + '/verification-history', {
      params: { page: historyPage.value, size: HISTORY_SIZE }, signal: controller.signal,
      headers: { 'Cache-Control': 'no-store' }
    })
    if (run !== historySequence || !canReadHistory.value || detailRow.value?.id !== id) return
    if (!data?.success || !Array.isArray(data.data)) {
      historyError.value = '未取得有效核验历史，请重试。'
      return
    }
    historyRows.value = data.data.map(record => verificationHistoryEntry(record, id)).filter(Boolean)
    historyTotal.value = Number.isFinite(data.total) ? data.total : null
    historyExpiry = setTimeout(discardHistory, PRIVATE_VIEW_MS)
  } catch (e) {
    if (run === historySequence && canReadHistory.value) historyError.value = errorMessage(e, '暂时无法读取核验历史')
  } finally {
    if (run === historySequence) {
      historyLoading.value = false
      historyController = null
    }
  }
}

async function verifyIdentity(row, approved) {
  if (acting.value || !canDecide.value || row.id !== reviewDetail.value?.id) return
  let reference
  const reviewId = row.id
  try {
    const { value } = await ElMessageBox.prompt(
      approved ? '请独立核对当前待审姓名、学号及真实校方权威记录。只填写可追溯的校方记录编号，不粘贴证件号码、姓名、照片、原始材料或网址。'
        : '只有完成资料核对后才可驳回。请填写对应校方核验或人工审核记录编号，不粘贴原始身份材料。',
      approved ? '人工核验通过' : '核验驳回',
      {
        inputPlaceholder: '校方核验记录编号', confirmButtonText: '提交人工结论', cancelButtonText: '取消',
        inputValidator: value => validEvidenceReference(value) || '请输入1–120位记录编号（字母、数字或编号符号，不含空格）'
      })
    reference = value.trim()
  } catch { return }
  if (!canDecide.value || reviewId !== reviewDetail.value?.id || !currentUser.value?.id) return
  acting.value = true
  try {
    const { data } = await request.put('/admin/users/' + reviewId + '/verification', { approved, evidenceReference: reference })
    if (data.success) {
      ElMessage.success('人工核验结果已记录')
      detailVisible.value = false
      await load()
    } else ElMessage.error('未确认核验结果，请刷新后重试')
  } catch (e) {
    ElMessage.error(errorMessage(e, '核验操作失败'))
    if ([403, 404, 409].includes(e.response?.status)) {
      discardReviewDetails()
      detailVisible.value = false
      await load()
    }
  } finally {
    reference = ''
    acting.value = false
  }
}

function detail(row) {
  discardReviewDetails()
  discardHistory()
  detailRow.value = adminUserListRow(row)
  detailVisible.value = true
}

// Closing/switching users or losing the page clears sensitive one-person reads
// immediately (not after dialog animation). Late responses cannot restore them.
watch(detailVisible, visible => {
  if (!visible) {
    discardReviewDetails()
    discardHistory()
    detailRow.value = null
  }
}, { flush: 'sync' })
watch(canReadHistory, allowed => {
  if (!allowed) {
    discardReviewDetails()
    discardHistory()
  }
}, { flush: 'sync' })
onBeforeUnmount(() => {
  discardReviewDetails()
  discardHistory()
  detailRow.value = null
})

function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : '—'
}

function reset() {
  kw.value = ''; role.value = ''; verified.value = ''
  load()
}

onMounted(load)
</script>

<template>
  <div>
    <div class="stat-row">
      <el-card shadow="never" class="stat-card">
        <div class="stat-value">{{ stats.total }}</div>
        <div class="stat-label">当前结果</div>
        <div class="stat-hint">按筛选条件统计</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-value">{{ stats.verified }}</div>
        <div class="stat-label">已实名</div>
        <div class="stat-hint">{{ stats.total ? Math.round(stats.verified / stats.total * 100) : 0 }}%</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-value">{{ stats.admins }}</div>
        <div class="stat-label">管理员</div>
        <div class="stat-hint">role = admin</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-value">{{ stats.disabled }}</div>
        <div class="stat-label">已禁用</div>
        <div class="stat-hint">按筛选条件统计</div>
      </el-card>
    </div>

    <el-alert type="info" show-icon :closable="false" class="mb"
      title="操作立即生效"
      description="禁用账号将暂停登录、新交易及未付款模拟支付，未付款预订会自动释放，已有已付款订单的售后权益保留；启用后合法在售商品重新可交易。修改角色后权限立即生效；重置时需指定临时密码，首次登录须改密。"
    />

    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="kw" placeholder="搜索昵称 / 学号" clearable style="width: 200px"
                  @keyup.enter="load" @clear="load" />
        <el-select v-model="role" placeholder="全部角色" clearable style="width: 130px" @change="load">
          <el-option label="普通用户" value="user" />
          <el-option label="管理员" value="admin" />
        </el-select>
        <el-select v-model="verified" placeholder="实名状态" clearable style="width: 130px" @change="load">
          <el-option label="已实名" :value="true" />
          <el-option label="未实名" :value="false" />
        </el-select>
        <el-button @click="load">查询</el-button>
        <el-button text @click="reset">重置</el-button>
        <span class="grow" />
        <span class="count">共 {{ rows.length }} 条</span>
      </div>

      <div class="table-wrap">
        <el-table :data="rows" v-loading="loading" size="small" empty-text="没有匹配的用户">
          <el-table-column label="用户" min-width="180">
            <template #default="{ row }">
              <div class="u-cell">
                <el-avatar :size="30" class="u-avatar" :src="avatarUrl(row)">
                  {{ (row.username || '?').charAt(0) }}
                </el-avatar>
                <div>
                  <div class="u-name">{{ row.username }}</div>
                  <div class="u-stuid">学号 {{ row.stuid || '—' }}</div>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="实名" width="130">
            <template #default="{ row }">
              <el-tag size="small" :type="row.verified ? 'success' : 'info'">
                {{ row.verified ? '已实名' : verificationLabel(row) }}
              </el-tag>
              <span v-if="row.realNameMasked" class="mask">{{ row.realNameMasked }}</span>
            </template>
          </el-table-column>
          <el-table-column label="角色" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="row.role === 'admin' ? 'danger' : 'info'">
                {{ row.role === 'admin' ? '管理员' : '普通用户' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.enabled ? 'success' : 'danger'">
                {{ row.enabled ? '正常' : '已禁用' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="注册时间" width="140">
            <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="270" align="right" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text @click="detail(row)">详情</el-button>
              <el-button size="small" text type="primary" :disabled="row.id === currentUser?.id"
                @click="changeRole(row)">{{ row.role === 'admin' ? '设为普通用户' : '设为管理员' }}</el-button>
              <el-button size="small" text :type="row.enabled ? 'danger' : 'success'"
                :disabled="row.id === currentUser?.id" @click="toggleEnabled(row)">
                {{ row.enabled ? '禁用' : '启用' }}
              </el-button>
              <el-button size="small" text type="warning" @click="resetPassword(row)">重置密码</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>
  </div>

    <el-dialog v-model="detailVisible" destroy-on-close :title="`用户 #${detailRow?.id ?? ''}`" width="480px">
      <el-descriptions v-if="detailRow" :column="1" border size="small">
        <el-descriptions-item label="昵称">{{ detailRow.username }}</el-descriptions-item>
        <el-descriptions-item label="学号">{{ detailRow.stuid || '—' }}</el-descriptions-item>
        <el-descriptions-item label="实名">
          <el-tag size="small" :type="detailRow.verified ? 'success' : 'info'">
            {{ detailRow.verified ? '已实名' : verificationLabel(detailRow) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="角色">
          {{ detailRow.role === 'admin' ? '管理员' : '普通用户' }}
        </el-descriptions-item>
        <el-descriptions-item label="账号状态">
          <el-tag size="small" :type="detailRow.enabled ? 'success' : 'danger'">
            {{ detailRow.enabled ? '正常' : '已禁用' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="注册时间">{{ fmt(detailRow.createdAt) }}</el-descriptions-item>
      </el-descriptions>
      <div v-if="canReadPendingDetail" class="review-box">
        <el-alert type="warning" :closable="false" title="仅为人工核验读取必要资料；读取操作会记录，页面10分钟自动隐藏。完成校方材料核对后才可提交结论。" />
        <el-button v-if="!reviewDetail" size="small" type="primary" plain :loading="reviewLoading" @click="readPendingVerification">读取待核验资料</el-button>
        <p v-if="reviewError" class="muted">{{ reviewError }}</p>
        <el-descriptions v-if="reviewDetail" :column="1" border size="small">
          <el-descriptions-item label="待核验姓名">{{ reviewDetail.realName }}</el-descriptions-item>
          <el-descriptions-item label="完整学号">{{ reviewDetail.stuid }}</el-descriptions-item>
        </el-descriptions>
        <el-button v-if="reviewDetail" size="small" text @click="discardReviewDetails">隐藏待核验资料</el-button>
      </div>
      <div v-if="canReadHistory" class="review-box">
        <el-button v-if="!historyVisible" size="small" @click="readHistory()">查看核验历史</el-button>
        <template v-else>
          <div class="history-head">
            <strong>历史人工审核记录</strong>
            <el-button size="small" text @click="discardHistory">隐藏核验历史</el-button>
          </div>
          <p class="muted">读取操作会记录。历史证据按运营留存政策处理。仅显示授权审核记录和仍保留的证据编号；不含原始身份材料，10分钟自动隐藏。</p>
          <div v-if="historyError" role="alert">
            <p class="muted">{{ historyError }}</p>
            <el-button size="small" @click="readHistory(historyPage)">重试读取</el-button>
          </div>
          <div v-else v-loading="historyLoading" class="history-scroll">
            <el-empty v-if="!historyLoading && !historyRows.length" description="暂无核验历史" :image-size="48" />
            <article v-for="entry in historyRows" :key="entry.id" class="history-item">
              <el-tag :type="entry.approved ? 'success' : 'info'" size="small">{{ entry.approved ? '人工审核通过' : '未通过' }}</el-tag>
              <span class="muted">审核人 #{{ entry.reviewerId }} · {{ fmt(entry.reviewedAt) }}</span>
              <p>审核记录编号：{{ entry.evidenceReference || (entry.evidenceRedactedAt ? '已按留存政策清除' : entry.evidenceHidden ? '历史格式不符合最小披露要求，已隐藏' : '无') }}</p>
              <p v-if="entry.evidenceRedactedAt" class="muted">清除时间：{{ fmt(entry.evidenceRedactedAt) }}</p>
            </article>
          </div>
          <PageNav v-if="!historyError" :page="historyPage" :size="HISTORY_SIZE" :count="historyRows.length" :has-next="historyTotal === null ? undefined : historyPage * HISTORY_SIZE < historyTotal" :loading="historyLoading" @change="readHistory" />
        </template>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <template v-if="canReadPendingDetail">
          <el-button type="danger" plain :loading="acting" :disabled="!canDecide" @click="verifyIdentity(detailRow, false)">驳回</el-button>
          <el-button type="primary" :loading="acting" :disabled="!canDecide" @click="verifyIdentity(detailRow, true)">人工核验通过</el-button>
        </template>
      </template>
    </el-dialog>
</template>

<style scoped>
.stat-row { display: flex; gap: 12px; margin-bottom: 12px; flex-wrap: wrap; }
.stat-card { flex: 1; min-width: 150px; }
.stat-value { font-size: 26px; font-weight: 700; color: var(--ink-color); line-height: 1.2; }
.stat-label { font-size: 13px; margin-top: 4px; color: #666; }
.stat-hint { font-size: 11px; margin-top: 2px; color: #bbb; }
.mb { margin-bottom: 12px; }
.toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }
.grow { flex: 1; }
.count { font-size: 12px; color: #999; }
.table-wrap { overflow-x: auto; }
.u-cell { display: flex; align-items: center; gap: 9px; }
.u-avatar { background: #f2f3f5; flex-shrink: 0; }
.u-name { font-size: 13px; color: var(--ink-color); font-weight: 500; }
.u-stuid { font-size: 11px; color: #aaa; }
.mask { font-size: 11px; color: #999; margin-left: 6px; }
</style>

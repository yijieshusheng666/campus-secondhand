<script setup>
/**
 * 用户管理
 *
 * <p>数据源 GET /api/admin/users（AdminQueryController）。那个接口是白名单组装的，
 * **不返回 password** —— 这里不要试图在前端加任何"看密码"入口。</p>
 *
 * <p>写操作（改角色 / 禁用启用 / 重置密码）都走 /api/admin/**，由后端拦截器校验 admin 角色，
 * 且禁止对自己的账号做改角色 / 禁用操作，避免把自己锁在管理端外面。</p>
 */
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request, { friendlyError } from '../../api'
import PageNav from '../../components/PageNav.vue'
import { validStrongPassword } from '../../utils/sessionPolicy'
import { avatarUrl } from '../../avatars'
import { useCurrentUser } from '../../composables/useCurrentUser'

const currentUser = useCurrentUser()
const rows = ref([])
const loading = ref(false)
const PAGE_SIZE = 30
const page = ref(1), total = ref(null)
const acting = ref(false)
let sequence = 0
const kw = ref('')
const role = ref('')
const verified = ref('')
const detailVisible = ref(false)
const detailRow = ref(null)

async function load(next = 1) {
  const run = ++sequence
  page.value = typeof next === 'number' ? next : 1
  loading.value = true
  try {
    const params = { page: page.value, size: PAGE_SIZE }
    if (kw.value.trim()) params.kw = kw.value.trim()
    if (role.value) params.role = role.value
    if (verified.value !== '') params.verified = verified.value
    const { data } = await request.get('/admin/users', { params })
    if (run !== sequence) return
    rows.value = data.data || []
    total.value = Number.isFinite(data.total) ? data.total : null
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
      next ? `确定启用「${row.username}」的账号吗？`
        : `禁用后「${row.username}」将无法登录，已登录状态也会立即失效。确定禁用吗？`,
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

function verificationLabel(row) {
  return row?.verified ? '已实名' : row?.verificationStatus === 'PENDING' ? '待人工核验'
    : row?.verificationStatus === 'REJECTED' ? '核验未通过' : '未实名'
}

async function verifyIdentity(row, approved) {
  if (acting.value) return
  let reference
  try {
    const { value } = await ElMessageBox.prompt(
      approved ? '请先独立核对真实姓名、学号及校方权威记录。填写可追溯的证据编号，不要粘贴证件图片或无关个人信息。'
        : '填写核验不通过的可追溯参考编号或原因。不接受无依据的实名认证。',
      approved ? '人工核验通过' : '核验驳回',
      { inputPlaceholder: '校方核验记录编号 / 原因', inputValidator: v => (!!v?.trim() && v.trim().length <= 200) || '请填写1–200字的记录编号或原因' })
    reference = value.trim()
  } catch { return }
  acting.value = true
  try {
    const { data } = await request.put('/admin/users/' + row.id + '/verification', { approved, evidenceReference: reference })
    if (data.success) { ElMessage.success('核验结果已记录'); detailVisible.value = false; await load(page.value) }
    else ElMessage.error('核验操作失败')
  } catch (e) { ElMessage.error(errorMessage(e, '核验操作失败')) }
  finally { acting.value = false }
}
// 见 GoodsManage 的 preview()：MessageBox 不处理换行，长文本会塌成一段并触发抖动，
// 结构化字段用 el-descriptions 呈现更稳也更好读。
function detail(row) {
  detailRow.value = row
  detailVisible.value = true
}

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
        <div class="stat-hint">当前页统计</div>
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
        <div class="stat-hint">当前页统计</div>
      </el-card>
    </div>

    <el-alert type="info" show-icon :closable="false" class="mb"
      title="操作立即生效"
      description="禁用账号后该用户无法登录，已签发的登录令牌也会立即失效；修改角色后权限立即生效；重置密码需独立强密码且首次登录改密；实名认证仅允许依据真实校方材料进行人工核验。"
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
        <span class="count">{{ total === null ? '本页 ' + rows.length + ' 条' : '筛选后 ' + total + ' 条' }}</span>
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
                {{ verificationLabel(row) }}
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
              <el-button size="small" text type="warning" :disabled="row.id === currentUser?.id" @click="resetPassword(row)">重置密码</el-button>
              <el-button v-if="row.verificationStatus === 'PENDING'" size="small" text type="primary" @click="detail(row)">核验申请</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <PageNav :page="page" :size="PAGE_SIZE" :count="rows.length" :has-next="total === null ? undefined : page * PAGE_SIZE < total" :loading="loading" @change="load" />
    </el-card>
  </div>

    <el-dialog v-model="detailVisible" :title="`用户 #${detailRow?.id ?? ''}`" width="480px">
      <el-descriptions v-if="detailRow" :column="1" border size="small">
        <el-descriptions-item label="昵称">{{ detailRow.username }}</el-descriptions-item>
        <el-descriptions-item label="学号">{{ detailRow.stuid || '—' }}</el-descriptions-item>
        <el-descriptions-item label="实名">
          <el-tag size="small" :type="detailRow.verified ? 'success' : 'info'">
            {{ verificationLabel(detailRow) }}
          </el-tag>
          <span v-if="detailRow.realNameMasked" class="mask">{{ detailRow.realNameMasked }}</span>
        </el-descriptions-item>
        <el-descriptions-item v-if="detailRow.verificationStatus === 'PENDING' && detailRow.realName" label="待核验姓名">{{ detailRow.realName }}</el-descriptions-item>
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
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <template v-if="detailRow?.verificationStatus === 'PENDING'">
          <el-button type="danger" plain :loading="acting" @click="verifyIdentity(detailRow, false)">驳回</el-button>
          <el-button type="primary" :loading="acting" @click="verifyIdentity(detailRow, true)">人工核验通过</el-button>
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

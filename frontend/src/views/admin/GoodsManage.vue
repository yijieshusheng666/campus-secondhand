<script setup>
import { getPages } from '../../utils/pages.js'
/**
 * 商品管理 + 商品审核
 *
 * <p>数据来自 GET /api/admin/goods（包含待审核 / 在售 / 已下架 / 已售 / 未通过全部状态）。
 * 待审核商品可「通过」或「驳回」（驳回需填写原因），在售商品可下架，已下架商品可重新上架。</p>
 */
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request, { friendlyError } from '../../api'
import { categories as categoryList, loadCategories } from '../../categories'
import { GOODS_STATUSES, GOODS_STATUS_TAG } from '../../constants/goods'
import { useCurrentUser } from '../../composables/useCurrentUser'
import { goodsAuditBlockReason } from '../../utils/goodsAuditPolicy'

const currentUser = useCurrentUser()

const goods = ref([])
const loading = ref(false)
const kw = ref('')
const cat = ref('')
const statusFilter = ref('')
const selected = ref([])
const detailVisible = ref(false)
const detailRow = ref(null)
const auditLogs = ref([])

const STATUSES = GOODS_STATUSES
const categories = computed(() => categoryList.value.map(c => c.name))

async function load() {
  loading.value = true
  try {
    const { data } = await getPages(request, '/admin/goods')
    goods.value = data.data || []
  } catch (e) {
    goods.value = []
  } finally {
    loading.value = false
  }
}

const filtered = computed(() => {
  const k = kw.value.trim().toLowerCase()
  return goods.value.filter(g => {
    if (cat.value && g.category !== cat.value) return false
    if (statusFilter.value && (g.status || '在售') !== statusFilter.value) return false
    if (k && !(`${g.title} ${g.description || ''}`.toLowerCase().includes(k))) return false
    return true
  })
})

const selectedIds = computed({
  get: () => selected.value,
  set: v => { selected.value = v }
})

function toggleAll(val) {
  selected.value = val ? filtered.value.filter(g => g.status === '在售').map(g => g.id) : []
}

const allChecked = computed({
  get: () => {
    const selectable = filtered.value.filter(g => g.status === '在售')
    return selectable.length > 0 && selectable.every(g => selected.value.includes(g.id))
  },
  set: toggleAll
})

const someChecked = computed(() =>
  filtered.value.some(g => g.status === '在售' && selected.value.includes(g.id)) && !allChecked.value
)

function errorMessage(e, fallback) {
  return friendlyError(e?.response?.status, e?.response?.data, fallback)
}

function auditBlockReason(g) {
  return goodsAuditBlockReason(currentUser.value, g)
}

function canStartAudit(g) {
  const reason = auditBlockReason(g)
  if (reason) ElMessage.warning(reason)
  return !reason
}

async function doAudit(g, approved, reason, reviewerId) {
  // A confirmation opened by an earlier session must not act as a new admin.
  if (currentUser.value?.id !== reviewerId || !canStartAudit(g)) return
  loading.value = true
  try {
    const { data } = await request.put(`/admin/goods/${g.id}/audit`, { approved, reason })
    if (data.success) ElMessage.success(data.message || '操作成功')
    else ElMessage.error(data.message || '操作失败')
  } catch (e) {
    ElMessage.error(errorMessage(e, '操作失败，请稍后重试'))
  } finally {
    loading.value = false
    await load()
  }
}

async function approveOne(g) {
  if (!canStartAudit(g)) return
  const reviewerId = currentUser.value.id
  try {
    await ElMessageBox.confirm(`确定通过「${g.title}」的审核并上架吗？`, '审核通过', { type: 'success' })
  } catch { return }
  await doAudit(g, true, undefined, reviewerId)
}

async function rejectOne(g) {
  if (!canStartAudit(g)) return
  const reviewerId = currentUser.value.id
  let reason
  try {
    const { value } = await ElMessageBox.prompt('请输入驳回原因（会展示给卖家）', '驳回商品', {
      confirmButtonText: '确认驳回',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：商品描述不完整 / 图片与内容不符',
      inputValidator: v => (v && v.trim() ? true : '请填写驳回原因')
    })
    reason = value.trim()
  } catch { return }
  await doAudit(g, false, reason, reviewerId)
}

async function changeStatus(g, status) {
  const actionText = status === '已下架' ? '下架' : '上架'
  try {
    await ElMessageBox.confirm(
      `确定${actionText}「${g.title}」吗？`, `${actionText}商品`, { type: 'warning' })
  } catch { return }
  loading.value = true
  try {
    const { data } = await request.put(`/goods/${g.id}/status`, { status })
    if (data.success) ElMessage.success(data.message || '操作成功')
    else ElMessage.error(data.message || '操作失败')
  } catch (e) {
    ElMessage.error(errorMessage(e, '操作失败，请稍后重试'))
  } finally {
    loading.value = false
    await load()
  }
}

async function batchOffShelf() {
  const targets = filtered.value.filter(g => g.status === '在售' && selected.value.includes(g.id))
  if (!targets.length) {
    ElMessage.warning('请先勾选「在售」的商品')
    return
  }
  try {
    await ElMessageBox.confirm(`将下架选中的 ${targets.length} 件商品，下架后前台不可见。确定吗？`,
      '批量下架', { type: 'warning' })
  } catch { return }
  loading.value = true
  const failed = []
  for (const g of targets) {
    try {
      const { data } = await request.put(`/goods/${g.id}/status`, { status: '已下架' })
      if (data && data.success === false) failed.push(g.id)
    } catch (e) { failed.push(g.id) }
  }
  loading.value = false
  if (failed.length) ElMessage.error(`${failed.length} 件下架失败，请稍后重试`)
  if (failed.length < targets.length) ElMessage.success(`已下架 ${targets.length - failed.length} 件商品`)
  selected.value = []
  await load()
}

async function preview(g) {
  detailRow.value = g
  auditLogs.value = []
  detailVisible.value = true
  try {
    const { data } = await getPages(request, `/admin/goods/${g.id}/audits`)
    auditLogs.value = data.data || []
  } catch (e) {
    auditLogs.value = []
  }
}

function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : '—'
}

onMounted(async () => {
  await loadCategories()
  await load()
})
</script>

<template>
  <div>
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="kw" placeholder="搜索标题 / 描述" clearable style="width: 220px"
                  @keyup.enter="load" @clear="load" />
        <el-select v-model="cat" placeholder="全部分类" clearable style="width: 140px">
          <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
        </el-select>
        <el-select v-model="statusFilter" placeholder="全部状态" clearable style="width: 130px">
          <el-option v-for="s in STATUSES" :key="s" :label="s" :value="s" />
        </el-select>
        <el-button @click="load">查询</el-button>
        <el-button text @click="kw = ''; cat = ''; statusFilter = ''; load()">重置</el-button>
        <span class="grow" />
        <span class="count">共 {{ filtered.length }} 条</span>
      </div>

      <!-- 批量操作条：只在有勾选时出现，避免常驻占空间 -->
      <transition name="slide">
        <div v-if="selected.length" class="action-bar">
          <span>已选 <b>{{ selected.length }}</b> 项</span>
          <el-button size="small" type="danger" plain @click="batchOffShelf">批量下架</el-button>
          <el-button size="small" text @click="selected = []">取消选择</el-button>
        </div>
      </transition>

      <div class="table-wrap">
        <el-table :data="filtered" v-loading="loading" size="small" empty-text="没有匹配的商品">
          <el-table-column width="42">
            <template #header>
              <el-checkbox :model-value="allChecked" :indeterminate="someChecked" @change="toggleAll" />
            </template>
            <template #default="{ row }">
              <el-checkbox :value="row.id" v-model="selectedIds" :disabled="row.status !== '在售'" />
            </template>
          </el-table-column>
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column label="商品" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="g-name">{{ row.title }}</div>
              <div class="g-desc">{{ row.description || '（无描述）' }}</div>
            </template>
          </el-table-column>
          <el-table-column prop="category" label="分类" width="100" />
          <el-table-column prop="price" label="价格" width="90" align="right">
            <template #default="{ row }"><span class="price">¥{{ row.price }}</span></template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="GOODS_STATUS_TAG[row.status] || 'info'">
                {{ row.status || '在售' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="发布时间" width="140">
            <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="190" align="right" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text @click="preview(row)">详情</el-button>
              <template v-if="row.status === '待审核'">
                <span v-if="auditBlockReason(row)" class="audit-block-reason">{{ auditBlockReason(row) }}</span>
                <template v-else>
                  <el-button size="small" text type="success" @click="approveOne(row)">通过</el-button>
                  <el-button size="small" text type="danger" @click="rejectOne(row)">驳回</el-button>
                </template>
              </template>
              <el-button v-else-if="row.status === '在售'" size="small" text type="danger"
                @click="changeStatus(row, '已下架')">下架</el-button>
              <el-button v-else-if="row.status === '已下架'" size="small" text type="success"
                @click="changeStatus(row, '在售')">上架</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>

    <el-dialog v-model="detailVisible" :title="detailRow?.title || '商品详情'" width="560px">
      <el-descriptions v-if="detailRow" :column="1" border size="small">
        <el-descriptions-item label="商品 ID">{{ detailRow.id }}</el-descriptions-item>
        <el-descriptions-item label="分类">{{ detailRow.category || '未分类' }}</el-descriptions-item>
        <el-descriptions-item label="价格">
          <span class="price">¥{{ detailRow.price }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag size="small" :type="GOODS_STATUS_TAG[detailRow.status] || 'info'">
            {{ detailRow.status || '在售' }}
          </el-tag>
          <span v-if="detailRow.rejectReason" class="reject-reason">驳回原因：{{ detailRow.rejectReason }}</span>
          <div v-if="detailRow.status === '待审核' && auditBlockReason(detailRow)" class="audit-block-reason">{{ auditBlockReason(detailRow) }}</div>
        </el-descriptions-item>
        <el-descriptions-item label="卖家 ID">#{{ detailRow.userId }}</el-descriptions-item>
        <el-descriptions-item label="发布时间">{{ fmt(detailRow.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="描述">
          <span class="desc-text">{{ detailRow.description || '（卖家未填写描述）' }}</span>
        </el-descriptions-item>
      </el-descriptions>

      <div v-if="auditLogs.length" class="audit-list">
        <h4>审核记录</h4>
        <div v-for="log in auditLogs" :key="log.id" class="audit-item">
          <el-tag size="small" :type="log.action === '通过' ? 'success' : 'danger'">{{ log.action }}</el-tag>
          <span class="audit-admin">{{ log.adminName }}</span>
          <span class="audit-time">{{ fmt(log.createdAt) }}</span>
          <span v-if="log.reason" class="audit-reason">原因：{{ log.reason }}</span>
        </div>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }
.grow { flex: 1; }
.count { font-size: 12px; color: #999; }
.action-bar {
  display: flex; align-items: center; gap: 10px;
  padding: 8px 12px; margin-bottom: 10px;
  background: #fff7d6; border-radius: 8px;
  font-size: 13px; color: var(--ink-color);
}
.slide-enter-active, .slide-leave-active { transition: opacity .18s ease, transform .18s ease; }
.slide-enter-from, .slide-leave-to { opacity: 0; transform: translateY(-4px); }
/* 表格横向滚动兜底，避免窄屏把布局撑破 */
.table-wrap { overflow-x: auto; }
.g-name { font-size: 13px; color: var(--ink-color); font-weight: 500; }
.g-desc { font-size: 11px; color: #aaa; margin-top: 2px; }
.price { color: var(--price-color); font-weight: 600; font-variant-numeric: tabular-nums; }
/* 商品描述是多行文本，必须保留换行并给一个最大高度，
   否则超长描述会把弹窗撑得很高、滚动条忽隐忽现，那又会变成另一种抖动 */
.desc-text { white-space: pre-wrap; line-height: 1.6; display: block;
  max-height: 180px; overflow-y: auto; }
.audit-block-reason { color: var(--el-text-color-secondary); font-size: 12px; white-space: normal; }
.reject-reason { font-size: 12px; color: var(--el-color-danger); margin-left: 8px; }
.audit-list { margin-top: 14px; }
.audit-list h4 { margin: 0 0 8px; font-size: 13px; color: var(--ink-color); }
.audit-item { display: flex; align-items: center; gap: 8px; flex-wrap: wrap;
  padding: 5px 0; font-size: 12px; border-top: 1px dashed #eee; }
.audit-admin { color: #666; }
.audit-time { color: #aaa; }
.audit-reason { color: var(--el-color-danger); }
</style>

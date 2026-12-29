<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import { escrowTag, statusTag, escrowLabel } from '../constants/order'
import { useCurrentUser } from '../composables/useCurrentUser'
import ReviewDialog from '../components/ReviewDialog.vue'
import PageNav from '../components/PageNav.vue'
import UserDisputes from '../components/UserDisputes.vue'
import { statusIcon, escrowIcon, actionIcon } from '../icons'
import { formatTime } from '../utils/format'

const router = useRouter()
const orders = ref([])
const PAGE_SIZE = 20
const page = ref(1)
const disputesPanel = ref(null)
const loading = ref(false)
const user = useCurrentUser()

const ordersApi = useApiRequest('订单操作失败')
const disputeApi = useApiRequest('提交失败，请检查后端服务')
const actionApi = useApiRequest('操作失败，请检查后端服务')

// statusTag / escrowTag 来自 src/constants/order.js（曾与 User.vue 各抄一份导致配色漂移）
// formatTime 来自 src/utils/format.js（曾在 5 个页面各写一份，精度各不相同）

async function loadOrders(next = page.value) {
  page.value = typeof next === 'number' ? next : 1
  if (!user.value) return
  loading.value = true
  try {
    const { data } = await ordersApi.get('/orders', { params: { role: 'buyer', page: page.value, size: PAGE_SIZE } })
    orders.value = Array.isArray(data) ? data : []
  } catch (e) {
    // useApiRequest 已统一提示
  } finally {
    loading.value = false
  }
}

// 我能对这笔订单做的操作：由后端状态机给出 nextActions，再按身份过滤
function myActions(order) {
  const role = order.buyerId === user.value.id ? 'buyer' : 'seller'
  return (order.nextActions || []).filter(a => a.actor === role)
}

// 各流转的确认文案：担保交易的关键节点要说清楚钱去哪了
const ACTION_TIPS = {
  '待发货': '确认模拟付款吗？此操作仅推进演示订单状态，不会扣款，也没有真实资金托管。',
  '已取消': '确定取消这笔订单吗？商品会重新上架。',
  '已发货': '确认已经发货了吗？',
  '已完成': '确认收到商品吗？仅记录模拟结算状态，不进行真实放款。',
  '退款中': '确定申请退款吗？',
  '已退款': '同意买家的退款申请吗？仅记录模拟退款，不会进行真实转账；符合恢复条件的商品重新上架。'
}

// —— B4 申请平台介入：需要填理由，所以不走通用的状态流转，单独走纠纷接口 ——
const disputeVisible = ref(false)
const disputeOrder = ref(null)
const disputeForm = ref({ reason: '货不对板', detail: '' })
const disputeSubmitting = ref(false)
const DISPUTE_REASONS = ['货不对板', '未收到货', '卖家拒绝退款', '其他']

function openDispute(order) {
  disputeOrder.value = order
  disputeForm.value = { reason: '货不对板', detail: '' }
  disputeVisible.value = true
}

async function submitDispute() {
  disputeSubmitting.value = true
  try {
    const { data } = await disputeApi.post('/disputes', {
      orderId: disputeOrder.value.id,
      reason: disputeForm.value.reason,
      detail: disputeForm.value.detail
    })
    if (data.success) {
      ElMessage.success(data.message || '已提交平台介入')
      disputeVisible.value = false
      await loadOrders()
      loadReviewedFlags()
      disputesPanel.value?.reload()
    } else {
      ElMessage.error(data.message || '提交失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示
  } finally {
    disputeSubmitting.value = false
  }
}

async function handleAction(order, action) {
  // 申请平台介入要带理由，交给纠纷弹窗处理
  if (action.status === '仲裁中') {
    openDispute(order)
    return
  }
  try {
    await ElMessageBox.confirm(ACTION_TIPS[action.status] || `确定要「${action.label}」吗？`,
      action.label, { type: 'info' })
  } catch {
    return
  }
  try {
    const { data } = await actionApi.put(`/orders/${order.id}/status`, {
      status: action.status
    })
    if (data.success) {
      ElMessage.success(data.message || '操作成功')
      await loadOrders()
      loadReviewedFlags()
    } else {
      ElMessage.error(data.message || '操作失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示
  }
}

// —— B3 双向评价：弹窗抽成共用组件（卖家侧在个人中心复用同一个） ——
const reviewVisible = ref(false)
const reviewOrder = ref(null)
const reviewedOrders = ref(new Set())

async function loadReviewedFlags() {
  const flags = new Set()
  for (const order of orders.value) {
    if (order.status !== '已完成') continue
    try {
      // silent：这是「已完成订单逐笔查评价标记」的循环，一笔失败就该当未评价处理；
      // 不 silent 的话 AI/后端抖动时会一次性弹出十几条错误提示
      const { data } = await ordersApi.get('/reviews/order', {
        params: { orderId: order.id },
        silent: true
      })
      if (data.reviewed) flags.add(order.id)
    } catch (e) {
      // 查不到就当作未评价，不影响页面
    }
  }
  reviewedOrders.value = flags
}

function openReview(order) {
  reviewOrder.value = order
  reviewVisible.value = true
}

function onReviewed() {
  if (reviewOrder.value) {
    reviewedOrders.value = new Set([...reviewedOrders.value, reviewOrder.value.id])
  }
}

onMounted(async () => {
  if (!user.value) return
  await loadOrders()
  loadReviewedFlags()
})
</script>
<template>
  <div class="orders-page">
    <header class="page-head">
      <h1 class="page-head__title">我的订单</h1>
      <p class="page-head__sub">追踪交易进度、评价与售后</p>
    </header>

    <div v-if="!user" class="empty-wrap">
      <el-empty description="请先登录">
        <el-button type="primary" @click="router.push('/login')">去登录</el-button>
      </el-empty>
    </div>

    <div v-else v-loading="loading">
      <el-alert type="info" title="模拟担保交易 · 不发生真实支付、托管、退款或放款" :closable="false" show-icon style="margin-bottom:12px" />
      <el-empty v-if="!loading && orders.length === 0" description="暂无订单" />

      <article v-for="order in orders" :key="order.id" class="order-card">
        <div class="order-header">
          <span class="order-id">订单 #{{ order.id }}<template v-if="order.buyerName"> · {{ order.buyerName }}</template></span>
          <div class="order-tags">
            <el-tag size="small" :type="escrowTag[order.escrowStatus] || 'info'">
              <img  loading="lazy" v-if="escrowIcon(order.escrowStatus)" class="tag-icon" :src="escrowIcon(order.escrowStatus)" alt="">
              模拟资金：{{ order.escrowDisplay || escrowLabel(order.escrowStatus) }}
            </el-tag>
            <el-tag :type="statusTag[order.status] || 'info'" effect="plain">
              <img loading="lazy" v-if="statusIcon(order.status)" class="tag-icon" :src="statusIcon(order.status)" alt="">
              {{ order.status }}
            </el-tag>
          </div>
        </div>

        <div class="order-content">
          <img v-img-fallback loading="lazy" class="order-img" :src="order.goodsImage" alt="商品">
          <div class="order-info">
            <div class="order-title">{{ order.goodsTitle }}</div>
            <div class="order-address">
              {{ order.receiver }} {{ order.phone }} · {{ order.address }}
            </div>
            <div class="order-price">¥{{ order.goodsPrice }}</div>
          </div>
        </div>
        <div class="order-address">
          <div><strong>收货人：</strong>{{ order.receiver }} {{ order.phone }}</div>
          <div><strong>地址：</strong>{{ order.address }}</div>
        </div>
        <div class="order-footer">
          <span class="order-time">下单时间：{{ formatTime(order.createdAt) }}<br v-if="order.status === '待付款'"><span v-if="order.status === '待付款'">30分钟内模拟付款，超时取消</span></span>
          <div class="order-actions">
            <!-- 状态机给什么按钮就渲染什么：非法操作在界面上根本不会出现 -->
            <el-button v-for="a in myActions(order)" :key="a.status"
              :type="a.status === '已取消' || a.status === '退款中' ? 'danger' : 'primary'"
              :plain="a.status === '已取消' || a.status === '退款中'"
              @click="handleAction(order, a)">
              <img  loading="lazy" v-if="actionIcon(a.label)" class="btn-icon" :src="actionIcon(a.label)" alt="">{{ a.status === '待发货' ? '模拟付款' : a.label }}
            </el-button>
            <span v-if="order.status === '退款中'" class="order-hint">等待卖家处理退款</span>
            <span v-if="order.status === '仲裁中'" class="order-hint">平台处理中（模拟资金状态）</span>
            <template v-if="order.status === '已完成'">
              <el-tag v-if="reviewedOrders.has(order.id)" type="success" effect="plain">已评价</el-tag>
              <el-button v-else @click="openReview(order)">去评价</el-button>
            </template>
          </div>
        </div>
      </article>
      <PageNav :page="page" :size="PAGE_SIZE" :count="orders.length" :loading="loading" @change="async p => { await loadOrders(p); loadReviewedFlags() }" />
      <UserDisputes ref="disputesPanel" />
    </div>

    <!-- B3 评价卖家（共用组件）：未登录时不渲染，否则 :user-id="user.id" 会在 user 为 null 时抛错 -->
    <ReviewDialog v-if="user" v-model="reviewVisible" :order="reviewOrder" :user-id="user.id"
      target="卖家" @submitted="onReviewed" />

    <!-- B4 申请平台介入 -->
    <el-dialog v-model="disputeVisible" title="申请平台介入" width="440px">
      <div class="dispute-body">
        <div class="dispute-goods">{{ disputeOrder?.goodsTitle }}</div>
        <div class="dispute-row">
          <span class="dispute-label">申请理由</span>
          <el-select v-model="disputeForm.reason" style="flex: 1">
            <el-option v-for="r in DISPUTE_REASONS" :key="r" :label="r" :value="r" />
          </el-select>
        </div>
        <el-input v-model="disputeForm.detail" type="textarea" :rows="3" maxlength="500" show-word-limit
          placeholder="说明一下具体情况，比如货物与描述不符的地方（选填）" />
        <p class="dispute-note">
          提交后订单进入「仲裁中」，由管理员依据提交的证据裁定；本项目只有模拟资金状态，不冻结真实货款。
        </p>
      </div>
      <template #footer>
        <el-button @click="disputeVisible = false">取消</el-button>
        <el-button type="primary" :loading="disputeSubmitting" @click="submitDispute">提交申请</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.orders-page { max-width: 900px; margin: 0 auto; }
.empty-wrap { background: #fff; border-radius: var(--radius-card); padding: 40px; }

.order-card {
  background: #ffffff;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
  padding: 18px 20px 14px;
  margin-bottom: 16px;
  transition: box-shadow 200ms ease;
}
.order-card:hover { box-shadow: var(--shadow-search); }

.order-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--border-hairline);
}
.order-id { font-size: 13px; color: var(--ink-secondary); }
.order-tags { display: flex; align-items: center; gap: 8px; flex-shrink: 0; }
/* 标签 / 按钮里的小图标：统一 15px，靠 baseline 微调对齐文字 */
.tag-icon {
  width: 15px;
  height: 15px;
  border-radius: 4px;
  object-fit: cover;
  vertical-align: -3px;
  margin-right: 3px;
}
.btn-icon {
  width: 15px;
  height: 15px;
  border-radius: 4px;
  object-fit: cover;
  vertical-align: -3px;
  margin-right: 4px;
}
.order-hint { font-size: 12px; color: var(--ink-secondary); }

.order-content {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 16px 0;
}
.order-img {
  width: 72px;
  height: 72px;
  object-fit: cover;
  border-radius: 12px;
  background: var(--bg-surface);
  flex-shrink: 0;
}
.order-info { flex: 1; min-width: 0; }
.order-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.order-address {
  font-size: 13px;
  color: var(--ink-secondary);
  margin: 4px 0 6px;
  line-height: 1.7;
}
.order-price {
  color: var(--price-color);
  font-size: 17px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.order-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.order-footer {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-top: 10px;
  border-top: 1px solid var(--border-hairline);
}
.order-time { font-size: 12px; color: var(--ink-muted); }

.dispute-goods { font-weight: 600; margin-bottom: 12px; color: var(--ink-primary); }
.dispute-row { display: flex; align-items: center; gap: 12px; margin-bottom: 12px; }
.dispute-label { color: var(--ink-secondary); font-size: 13px; width: 64px; flex-shrink: 0; }
.dispute-note { font-size: 12px; color: var(--ink-muted); margin: 8px 0 0; line-height: 1.6; }

/* ============================================================
   移动端适配（≤768px）
   ============================================================ */
@media (max-width: 768px) {
  .order-card { padding: 14px 14px 12px; margin-bottom: 12px; }
  .order-header { flex-wrap: wrap; }
  .order-content { flex-wrap: wrap; gap: 12px; }
  .order-img { width: 60px; height: 60px; }
  .order-actions { flex: 1 1 100%; justify-content: flex-start; }
  .order-actions :deep(.el-button) { margin-left: 0; }
}
</style>

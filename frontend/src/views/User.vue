<script setup>
import { getPages } from '../utils/pages.js'
import { reactive, ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import request from '../api'
import { useAddressBook } from '../composables/useAddressBook'
import ReviewDialog from '../components/ReviewDialog.vue'
import DisputeWorkbench from '../components/DisputeWorkbench.vue'
import { statusIcon, escrowIcon, actionIcon } from '../icons'
import { escrowTag, statusTag } from '../constants/order'
import { GOODS_STATUS_TAG } from '../constants/goods'
import { categories as categoryList, loadCategories } from '../categories'
import { AVATARS, avatarUrl } from '../avatars'
import { formatTime } from '../utils/format'
import { currentUser as user, patchUser, logoutSession, reloadUser, sessionGeneration } from '../session'
import { verificationState, verificationLabel, canWithdrawVerification, validRealName, REAL_NAME_ERROR } from '../utils/verificationPolicy'

const router = useRouter()

// 统一错误提示口径：网络/HTTP 错误由 useApiRequest 自动 ElMessage.error 并抛异常
const api = useApiRequest('操作失败，请检查后端服务')

// user 来自共享会话对象（见 src/session.js）：这里改了昵称/头像，导航栏会同步更新

// 我的商品
const myGoods = ref([])
const selectedIds = ref([])

// 售出记录
const sales = ref([])

// 昵称弹窗
const nameDialog = ref(false)
const newName = ref('')

// 头像弹窗（只能在内置的 4 张里选）
const avatarDialog = ref(false)
const selectedAvatar = ref('')
const savingAvatar = ref(false)

// 地址弹窗
const addrDialog = ref(false)
const addresses = useAddressBook()
const selectedAddrId = ref(null)
const addrForm = ref({ receiver: '', phone: '', address: '' })

// Campus identity is manually reviewed against authoritative school records.
// Only the current applicant can access/withdraw their current identity application.
const verified = ref(false)
const verificationStatus = ref('UNKNOWN')
const verifyStatusLabel = computed(() => verificationLabel({ verificationStatus: verificationStatus.value }))
const realNameMasked = ref('')
const verifyVisible = ref(false)
const verifyForm = ref({ realName: '' })
const verifying = ref(false)
const withdrawing = ref(false)
const verifyReady = computed(() => verificationStatus.value !== 'UNKNOWN')
const canWithdraw = computed(() => canWithdrawVerification(verificationStatus.value))
const canSubmitVerification = computed(() => ['NONE', 'REJECTED'].includes(verificationStatus.value))
const verifyActionLabel = computed(() => ({
  UNKNOWN: '刷新核验状态', NONE: '实名认证', PENDING: '查看实名认证',
  APPROVED: '查看实名认证', REJECTED: '重新申请认证'
})[verificationStatus.value])
const confirmingWithdrawal = ref(false)
let verifySequence = 0
let activeView = true
function sameSession(generation, id) {
  return activeView && sessionGeneration() === generation && user.value?.id === id
}

function applyVerification(data) {
  const state = verificationState(data)
  verificationStatus.value = state
  verified.value = state === 'APPROVED' && data.verified === true
  realNameMasked.value = verified.value ? data.realNameMasked || '' : ''
}

async function loadVerifyStatus({ silent = true } = {}) {
  if (!user.value) return
  const id = user.value.id
  const generation = sessionGeneration()
  const run = ++verifySequence
  try {
    const { data } = await api.get('/users/' + id, { silent, headers: { 'Cache-Control': 'no-store' } })
    if (run === verifySequence && sameSession(generation, id)) applyVerification(data)
  } catch {
    if (run === verifySequence && sameSession(generation, id)) {
      verified.value = false
      verificationStatus.value = 'UNKNOWN'
      realNameMasked.value = ''
    }
  }
}

watch(verifyVisible, visible => {
  // Discard a private-name draft as soon as the dialog closes.
  if (!visible) verifyForm.value.realName = ''
}, { flush: 'sync' })
watch(() => user.value?.verificationStatus, (next, old) => {
  if (next && next !== old && !verifying.value && !withdrawing.value) void loadVerifyStatus()
})

async function withdrawVerification() {
  if (!user.value || !canWithdraw.value || withdrawing.value || verifying.value || confirmingWithdrawal.value) return
  const id = user.value.id
  const generation = sessionGeneration()
  confirmingWithdrawal.value = true
  try {
    await ElMessageBox.confirm(
      '撤回后取消当前身份认证标识，清除当前实名姓名和核验证据编号；历史审核结果与历史证据按运营留存政策保存，已配置留存期限的证据到期清理。登录学号、账号与交易记录不删除。确定撤回吗？',
      '撤回身份核验', { type: 'warning', confirmButtonText: '确认撤回', cancelButtonText: '保留认证' }
    )
  } catch { return }
  finally { confirmingWithdrawal.value = false }
  // Confirmations may outlive a cross-tab login/logout or route change. Never
  // send a self-withdrawal with the newly authenticated account's cookie.
  if (!sameSession(generation, id) || !canWithdraw.value) return
  withdrawing.value = true
  ++verifySequence
  try {
    const { data } = await api.post('/user/verification/withdraw')
    if (!sameSession(generation, id)) return
    if (data.success && data.verified === false && data.verificationStatus === 'NONE') {
      applyVerification(data)
      verifyVisible.value = false
      ElMessage.success('当前身份核验已撤回')
      void reloadUser()
    } else {
      ElMessage.warning('未确认撤回结果，正在刷新真实核验状态')
      await loadVerifyStatus({ silent: false })
    }
  } catch {
    // The API reported an error; a refresh prevents a stale approved badge.
    if (sameSession(generation, id)) await loadVerifyStatus()
  } finally { withdrawing.value = false }
}

// B3 信用分与收到的评价
const credit = ref({ creditScore: 60, avgScore: 0, reviewCount: 0, creditLevel: '新用户' })
const reviews = ref([])

async function loadReviews() {
  if (!user.value) return
  try {
    // silent：同上，评价加载失败不影响页面其他部分
    const { data } = await getPages(api, '/reviews', { fields: ['data', 'sent'], silent: true })
    reviews.value = data.data || []
    reviewedOrderIds.value = new Set(data.sent.map(review => review.orderId))
    if (data.credit) credit.value = data.credit
  } catch (e) {
    // 评价加载失败不影响页面其他部分
  }
}

// —— 评价买家（卖家侧）：复用 ReviewDialog，只有文案不同 ——
const saleReviewVisible = ref(false)
const saleReviewOrder = ref(null)
const reviewedOrderIds = ref(new Set())

function openSaleReview(order) {
  saleReviewOrder.value = order
  saleReviewVisible.value = true
}

function onSaleReviewed() {
  loadSales()
  loadReviews()
}

function openVerifyDialog() {
  if (withdrawing.value || verifying.value || confirmingWithdrawal.value) return
  if (!verifyReady.value) return loadVerifyStatus({ silent: false })
  verifyForm.value.realName = ''
  verifyVisible.value = true
}

async function submitVerify() {
  if (verifying.value || withdrawing.value || confirmingWithdrawal.value || !user.value || !canSubmitVerification.value) return
  const id = user.value.id
  const generation = sessionGeneration()
  const realName = verifyForm.value.realName.trim()
  if (!validRealName(realName)) {
    ElMessage.warning(REAL_NAME_ERROR)
    return
  }
  verifying.value = true
  ++verifySequence
  try {
    const { data } = await api.post('/user/verify', { realName })
    if (!sameSession(generation, id)) return
    if (data.success && data.verificationStatus === 'PENDING' && data.verified === false) {
      applyVerification(data)
      verifyVisible.value = false
      ElMessage.success('身份核验申请已提交，等待人工审核')
      void reloadUser()
    } else {
      ElMessage.warning('未确认核验申请结果，正在刷新状态')
      await loadVerifyStatus({ silent: false })
    }
  } catch {
    // useApiRequest displays safe errors. Never assume approval on failure.
  } finally {
    verifyForm.value.realName = ''
    verifying.value = false
  }
}

// statusTag / escrowTag 来自 src/constants/order.js，不要再本地抄一份
// formatTime 来自 src/utils/format.js

function toLogin() {
  if (!user.value) router.push('/login')
}

async function onLogout() {
  try {
    await ElMessageBox.confirm('退出后需要重新登录才能发布商品、下单和查看订单。确定退出吗？', '退出登录', {
      type: 'warning',
      confirmButtonText: '确定退出',
      cancelButtonText: '再想想'
    })
  } catch {
    return
  }
  try {
    await logoutSession()
    ElMessage.success('已退出登录')
    router.replace('/login')
  } catch { ElMessage.error('退出失败，请检查网络后重试') }
}

// 修改昵称（保存到数据库）
function openNameDialog() {
  if (!user.value) return toLogin()
  newName.value = user.value.username || ''
  nameDialog.value = true
}

async function saveNickname() {
  if (newName.value.trim().length < 2 || newName.value.trim().length > 20) {
    ElMessage.warning('昵称长度需为2–20个字符')
    return
  }
  try {
    const { data } = await api.post('/user/update', { username: newName.value.trim() })
    if (data.success) {
      patchUser({ username: newName.value.trim() })
      nameDialog.value = false
      ElMessage.success('昵称修改成功')
    } else {
      ElMessage.error(data.message || '修改失败')
    }
  } catch { /* useApiRequest 已提示 */ }
}

// 更换头像：只在内置的 4 张之间选，选中项存到后端 users.avatar，前端写进共享会话对象
function openAvatarDialog() {
  if (!user.value) return toLogin()
  selectedAvatar.value = user.value.avatar || ''
  avatarDialog.value = true
}

async function saveAvatar() {
  if (savingAvatar.value) return
  if (!AVATARS.some(avatar => avatar.key === selectedAvatar.value)) {
    ElMessage.warning('请先选一张头像')
    return
  }
  savingAvatar.value = true
  try {
    const { data } = await api.post('/user/update', { avatar: selectedAvatar.value })
    if (data.success) {
      // 写进共享会话对象：导航栏右上角、聊天面板里的头像会立刻一起变
      patchUser({ avatar: selectedAvatar.value })
      avatarDialog.value = false
      ElMessage.success('头像已更换')
    } else {
      ElMessage.error(data.message || '更换失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示（或当前是 request.* 直调，由后端 message 自动展示）
  } finally {
    savingAvatar.value = false
  }
}

// 我的商品：包含全部状态（待审核 / 在售 / 已下架 / 已售 / 未通过）
async function loadMyGoods() {
  if (!user.value) return
  try {
    const { data } = await getPages(request, '/goods/mine')
    myGoods.value = data
    selectedIds.value = []
  } catch (e) {
    ElMessage.error('商品加载失败')
  }
}

// 编辑商品：仅作者本人，保存后重新进入「待审核」
const editVisible = ref(false)
const editGoods = ref(null)
const editSaving = ref(false)
const editForm = reactive({ title: '', category: '', price: null, description: '' })

async function openEditGoods(goods) {
  editGoods.value = goods
  editForm.title = goods.title || ''
  editForm.category = goods.category || ''
  editForm.price = Number(goods.price)
  editForm.description = goods.description || ''
  await loadCategories()
  editVisible.value = true
}

async function saveEditGoods() {
  const priceMissing = editForm.price === null || editForm.price === undefined || editForm.price === ''
  if (!editForm.title.trim() || priceMissing || !editForm.description.trim()) {
    ElMessage.warning('请填写完整信息')
    return
  }
  if (!editForm.category) {
    ElMessage.warning('请选择商品分类')
    return
  }
  editSaving.value = true
  try {
    const { data } = await api.put(`/goods/${editGoods.value.id}`, {
      title: editForm.title.trim(),
      category: editForm.category,
      price: editForm.price,
      description: editForm.description.trim()
    })
    if (data.success) {
      ElMessage.success(data.message || '修改成功，商品需重新审核后上架')
      editVisible.value = false
      loadMyGoods()
    } else {
      ElMessage.error(data.message || '修改失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示
  } finally {
    editSaving.value = false
  }
}

async function offShelfGoods(goods) {
  try {
    await ElMessageBox.confirm('下架后商品将不在首页展示，之后可以重新上架。确定下架吗？', '下架商品', { type: 'warning' })
  } catch {
    return
  }
  try {
    const { data } = await api.put(`/goods/${goods.id}/status`, { status: '已下架' })
    if (data.success) {
      ElMessage.success(data.message || '商品已下架')
      loadMyGoods()
    } else {
      ElMessage.error(data.message || '下架失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示
  }
}

async function relistGoods(goods) {
  try {
    await ElMessageBox.confirm('重新上架后商品会再次出现在首页。确定上架吗？', '重新上架', { type: 'info' })
  } catch {
    return
  }
  try {
    const { data } = await api.put(`/goods/${goods.id}/status`, { status: '在售' })
    if (data.success) {
      ElMessage.success(data.message || '商品已重新上架')
      loadMyGoods()
    } else {
      ElMessage.error(data.message || '上架失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示
  }
}

async function batchOffShelf() {
  const ids = selectedIds.value.filter(id => myGoods.value.some(g => g.id === id && g.status === '在售'))
  if (ids.length === 0) {
    ElMessage.warning('请先勾选「在售」的商品')
    return
  }
  try {
    await ElMessageBox.confirm(`确定下架选中的 ${ids.length} 个商品吗？`, '批量下架', { type: 'warning' })
  } catch {
    return
  }
  let successCount = 0
  for (const id of ids) {
    try {
      const { data } = await api.put(`/goods/${id}/status`, { status: '已下架' }, { silent: true })
      if (data.success) successCount++
    } catch { /* 忽略单个失败 */ }
  }
  if (successCount > 0) {
    ElMessage.success(`成功下架 ${successCount} 个商品`)
    loadMyGoods()
  } else {
    ElMessage.error('下架失败')
  }
}

const saleEvidenceVisible = ref(false)
const saleEvidenceOrderId = ref(null)
function openSaleEvidence(order) {
  saleEvidenceOrderId.value = order.id
  saleEvidenceVisible.value = true
}

// 售出记录（卖家视角）
async function loadSales() {
  if (!user.value) return
  try {
    // silent：下面 catch 里已有更具体的中文提示
    const { data } = await getPages(api, '/orders',
      { params: { role: 'seller' }, silent: true })
    sales.value = Array.isArray(data) ? data : []
  } catch (e) {
    ElMessage.error('售出记录加载失败')
  }
}

// 卖家能做的操作同样来自后端状态机，前端不重复维护状态规则
function sellerActions(order) {
  return (order.nextActions || []).filter(a => a.actor === 'seller')
}

// 按操作名给文案：同一个目标状态可能对应不同动作（标记发货 / 拒绝退款都指向「已发货」）
const SALE_TIPS = {
  '标记发货': '确认已经发货了吗？',
  '同意退款': '同意买家的退款申请吗？仅记录模拟退款状态，符合恢复条件的商品重新上架。',
  '拒绝退款': '拒绝后订单退回申请退款前的合法状态；买家可根据订单状态申请平台介入。确定拒绝吗？'
}

async function handleSaleAction(order, action) {
  try {
    await ElMessageBox.confirm(SALE_TIPS[action.label] || `确定要「${action.label}」吗？`,
      action.label, { type: action.label === '拒绝退款' ? 'warning' : 'info' })
  } catch {
    return
  }
  try {
    const { data } = await api.put(`/orders/${order.id}/status`, {
      status: action.status
    })
    if (data.success) {
      ElMessage.success(data.message || '操作成功')
      loadSales()
    } else {
      ElMessage.error(data.message || '操作失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示（或当前是 request.* 直调，由后端 message 自动展示）
  }
}

// 临时地址仅保留在当前标签页的运行内存，不写浏览器存储或服务器。
function resetAddressDraft() {
  selectedAddrId.value = null
  addrForm.value = { receiver: '', phone: '', address: '' }
}
watch(addrDialog, visible => {
  if (!visible) resetAddressDraft()
}, { flush: 'sync' })

function openAddrDialog() {
  if (!user.value) return toLogin()
  resetAddressDraft()
  addrDialog.value = true
}

function selectAddr(idx) {
  selectedAddrId.value = idx
  const addr = addresses.value[idx]
  addrForm.value = { receiver: addr.receiver, phone: addr.phone, address: addr.address }
}

function saveAddress() {
  const { receiver, phone, address } = addrForm.value
  if (!receiver.trim() || !/^[+0-9() -]{6,30}$/.test(phone.trim()) || !address.trim() || receiver.length > 100 || address.length > 255) {
    ElMessage.warning('请检查收货人、联系电话格式和详细地址长度')
    return
  }
  const entry = { receiver: receiver.trim(), phone: phone.trim(), address: address.trim() }
  if (selectedAddrId.value !== null && addresses.value[selectedAddrId.value]) {
    addresses.value[selectedAddrId.value] = entry
  } else {
    if (addresses.value.length >= 10) { ElMessage.warning('当前标签页最多暂存10条地址'); return }
    addresses.value.push(entry)
    selectedAddrId.value = addresses.value.length - 1
  }
  ElMessage.success('已暂存到当前标签页，刷新或退出后清空')
}

async function deleteAddr(idx) {
  const id = user.value?.id
  const generation = sessionGeneration()
  const entry = addresses.value[idx]
  try {
    await ElMessageBox.confirm('确定删除本标签页的临时地址吗？已提交的订单地址不受影响。', '删除临时地址', { type: 'warning' })
  } catch { return }
  if (!sameSession(generation, id) || !entry || addresses.value[idx] !== entry) return
  addresses.value.splice(idx, 1)
  if (selectedAddrId.value === idx) resetAddressDraft()
  else if (selectedAddrId.value !== null && selectedAddrId.value > idx) selectedAddrId.value--
  ElMessage.success('临时地址已删除')
}

// 首屏骨架屏的开关。个人中心一进来就并发打 4 个接口（我的商品 / 售出记录 /
// 实名状态 / 收到的评价），最坏要 500ms 才回。在这之前下面全是空的，
// 用户看到的就是「只有头像和名字、底下光秃秃一片」，然后内容整块弹出来。
// 用骨架块填掉这段空窗，高度贴近真实卡片，数据到位后原地替换不产生跳动。
const ready = ref(false)

onMounted(() => {
  // allSettled 而不是 all：任意一个接口挂了都不该让整页永远卡在骨架屏上
  Promise.allSettled([
    loadMyGoods(),
    loadSales(),
    loadVerifyStatus(),
    loadReviews()
  ]).finally(() => { ready.value = true })
})
onBeforeUnmount(() => {
  activeView = false
  ++verifySequence
  verifyForm.value.realName = ''
  resetAddressDraft()
})
</script>

<template>
  <div class="user-page">
    <!-- 未登录也能进个人中心：给一张明确的提示卡，而不是空白或报错 -->
    <div v-if="!user" class="guest-card">
      <img class="guest-logo" src="/images/logo.png" alt="校园二手交易平台">
      <h3 class="guest-title">未登录</h3>
      <p class="guest-hint">
        你还没有登录，登录后才能发布闲置、管理商品、查看订单和信用分。<br>
        新同学用学号注册即可，全程免费。
      </p>
      <el-button type="primary" round size="large" @click="router.push('/login')">
        去登录 / 注册
      </el-button>
    </div>

    <div v-else>
      <!-- 用户信息 -->
      <el-card class="user-card" shadow="never">
        <div class="user-info" @click="toLogin">
          <el-avatar :size="72" class="user-avatar" :src="avatarUrl(user)">
            {{ user.username?.charAt(0) }}
          </el-avatar>
          <h3>
            {{ user.username }}
            <el-tag v-if="verified" size="small" type="success" class="verify-tag">✅ 已实名</el-tag>
            <el-tag v-else size="small" type="warning" class="verify-tag">{{ verifyStatusLabel }}</el-tag>
          </h3>
          <p class="stuid">学号：{{ user.stuid }}</p>
          <p v-if="verified" class="stuid">实名：{{ realNameMasked || '已脱敏' }}（已由管理员人工核验）</p>
        </div>
        <div class="menu-row">
          <el-button type="primary" plain :disabled="withdrawing || verifying || confirmingWithdrawal" @click="openVerifyDialog">
            {{ verifyActionLabel }}
          </el-button>
          <el-button v-if="canWithdraw" type="danger" plain :loading="withdrawing" :disabled="verifying || confirmingWithdrawal" @click="withdrawVerification">
            撤回身份核验
          </el-button>
          <el-button @click="openNameDialog">修改昵称</el-button>
          <el-button @click="openAvatarDialog">更换头像</el-button>
          <el-button @click="openAddrDialog">临时收货地址</el-button>
          <el-button type="danger" plain @click="onLogout">退出登录</el-button>
        </div>
      </el-card>

      <!-- 首屏空窗：骨架块高度贴近真实卡片，数据到位后原地替换 -->
      <div v-if="!ready" class="user-skeleton">
        <el-card v-for="n in 3" :key="n" class="section-card" shadow="never">
          <el-skeleton :rows="n === 1 ? 2 : 3" animated />
        </el-card>
      </div>

      <template v-else>

      <!-- B3 信用分与收到的评价 -->
      <el-card class="section-card" shadow="never">
        <div class="section-header">
          <h3>我的信用</h3>
          <el-tag size="small" :type="credit.creditScore >= 75 ? 'success' : 'info'">
            {{ credit.creditLevel }}
          </el-tag>
        </div>
        <div class="credit-row">
          <div class="credit-score">{{ credit.creditScore }}<span class="credit-unit">分</span></div>
          <div class="credit-meta">
            <div>平均星级：{{ credit.reviewCount ? credit.avgScore + ' 星' : '暂无评价' }}</div>
            <div>收到评价：{{ credit.reviewCount }} 条</div>
            <div class="credit-formula">根据有效评价、交易对方数量和纠纷记录计算</div>
          </div>
        </div>
        <el-empty v-if="reviews.length === 0" description="还没有收到评价" :image-size="60" />
        <div v-for="r in reviews" :key="r.id" class="review-item">
          <div class="review-item-head">
            <span class="review-from">
              {{ r.reviewerName }}（{{ r.role === 'buyer' ? '买家评我' : '卖家评我' }}）
            </span>
            <el-rate :model-value="r.score" disabled size="small" />
          </div>
          <div class="review-text">{{ r.content || '未填写评价内容' }}</div>
          <div class="review-sub">{{ r.goodsTitle }} · {{ formatTime(r.createdAt) }}</div>
        </div>
      </el-card>

      <!-- 我的商品 -->
      <el-card class="section-card" shadow="never">
        <div class="section-header">
          <h3>我发布的商品</h3>
          <el-button size="small" type="danger" plain @click="batchOffShelf">批量下架</el-button>
        </div>
        <el-empty v-if="myGoods.length === 0" description="暂无发布商品" :image-size="80" />
        <div v-for="item in myGoods" :key="item.id" class="goods-row">
          <el-checkbox :value="item.id" v-model="selectedIds" :disabled="item.status !== '在售'" />
          <div class="goods-row-main">
            <div class="goods-row-title">
              {{ item.title }}
              <el-tag size="small" :type="GOODS_STATUS_TAG[item.status] || 'info'" class="goods-status-tag">
                {{ item.status }}
              </el-tag>
            </div>
            <div class="goods-row-price">¥{{ item.price }} <el-tag size="small" type="info">{{ item.category }}</el-tag></div>
            <div class="goods-row-desc">{{ item.description }}</div>
            <div v-if="item.status === '未通过' && item.rejectReason" class="goods-row-reject">
              驳回原因：{{ item.rejectReason }}
            </div>
          </div>
          <div class="goods-row-actions">
            <el-button v-if="['待审核', '在售', '已下架', '未通过'].includes(item.status)"
              size="small" type="primary" plain @click="openEditGoods(item)">编辑</el-button>
            <el-button v-if="item.status === '在售'" size="small" type="warning" plain
              @click="offShelfGoods(item)">下架</el-button>
            <el-button v-if="item.status === '已下架'" size="small" type="success" plain
              @click="relistGoods(item)">重新上架</el-button>
          </div>
        </div>
      </el-card>

      <!-- 售出记录 -->
      <el-card class="section-card" shadow="never">
        <div class="section-header">
          <h3>售出记录</h3>
        </div>
        <el-empty v-if="sales.length === 0" description="暂无售出记录" :image-size="80" />
        <div v-for="order in sales" :key="order.id" class="sale-row">
          <div class="sale-header">
            <span class="sale-buyer">买家：{{ order.buyerName }}</span>
            <div class="sale-tags">
              <el-tag size="small" :type="escrowTag[order.escrowStatus] || 'info'">
                <img v-if="escrowIcon(order.escrowStatus)" loading="lazy" class="tag-icon" :src="escrowIcon(order.escrowStatus)" alt="">
                资金：{{ order.escrowDisplay || order.escrowStatus || '—' }}
              </el-tag>
              <el-tag size="small" :type="statusTag[order.status] || 'info'">
                <img  loading="lazy" v-if="statusIcon(order.status)" class="tag-icon" :src="statusIcon(order.status)" alt="">
                {{ order.status }}
              </el-tag>
            </div>
          </div>
          <div class="sale-line">商品：{{ order.goodsTitle }}</div>
          <div class="sale-price">¥{{ order.goodsPrice }}</div>
          <div class="sale-line">收货人：{{ order.receiver }} {{ order.phone }} / {{ order.address }}</div>
          <div class="sale-time">下单时间：{{ formatTime(order.createdAt) }}</div>
            <div class="sale-actions" v-if="sellerActions(order).length || order.status === '已完成' || order.hasDispute || order.status === '仲裁中'">
              <el-button v-if="order.hasDispute || order.status === '仲裁中'" size="small" plain type="warning"
                @click="openSaleEvidence(order)">纠纷记录与举证</el-button>
            <el-tag v-if="order.status === '已完成' && reviewedOrderIds.has(order.id)"
              size="small" type="success">已评价买家</el-tag>
            <el-button v-else-if="order.status === '已完成'" size="small" type="primary" plain
              @click="openSaleReview(order)">评价买家</el-button>
            <el-button v-for="a in sellerActions(order)" :key="a.status" size="small"
              :type="a.status === '已退款' ? 'danger' : 'primary'" :plain="a.status === '已退款'"
              @click="handleSaleAction(order, a)">
              <img  loading="lazy" v-if="actionIcon(a.label)" class="btn-icon" :src="actionIcon(a.label)" alt="">{{ a.label }}
            </el-button>
          </div>
        </div>
      </el-card>
    </template>
    </div>
  </div>

  <!-- 下面这些弹窗都跟「当前登录用户」有关：未登录时整个不渲染，
       否则 :user-id="user.id" 这类绑定会在 user 为 null 时直接抛错 -->
  <template v-if="user">
  <!-- 头像弹窗：只给内置的 4 张，点一下即选中 -->
  <el-dialog v-model="avatarDialog" title="更换头像" width="400px">
    <fieldset class="avatar-picker" :disabled="savingAvatar">
      <legend class="avatar-legend">选择头像</legend>
      <label v-for="a in AVATARS" :key="a.key" class="avatar-option"
        :class="{ active: selectedAvatar === a.key }">
        <input v-model="selectedAvatar" class="avatar-radio" type="radio" name="profile-avatar" :value="a.key">
        <img loading="lazy" :src="a.url" alt="">
        <span class="avatar-name">{{ a.name }}</span>
      </label>
    </fieldset>
    <p class="avatar-note">头像只能从上面这几张里选，保存后全站（导航、聊天、个人中心）都会同步。</p>
    <template #footer>
      <el-button @click="avatarDialog = false">取消</el-button>
      <el-button type="primary" :loading="savingAvatar" @click="saveAvatar">保存</el-button>
    </template>
  </el-dialog>

  <!-- 昵称弹窗 -->
  <el-dialog v-model="nameDialog" title="修改昵称" width="360px">
    <el-input v-model="newName" placeholder="请输入新昵称" @keyup.enter="saveNickname" />
    <template #footer>
      <el-button @click="nameDialog = false">取消</el-button>
      <el-button type="primary" @click="saveNickname">保存</el-button>
    </template>
  </el-dialog>

  <!-- 地址弹窗 -->
  <el-dialog v-model="addrDialog" title="临时收货地址" width="440px" destroy-on-close>
    <el-alert class="addr-notice" type="info" :closable="false" title="仅在当前标签页暂存"
      description="仅供本标签页内下单选择。刷新、关闭标签页、退出或重新登录后清空；不会保存为账号地址，也不会跨设备同步。提交订单时才会将所选地址作为订单履约资料提交。" />
    <div class="addr-list">
      <div v-for="(addr, idx) in addresses" :key="idx" class="addr-item" :class="{ active: selectedAddrId === idx }"
        @click="selectAddr(idx)">
        <div>
          <div>{{ addr.receiver }} {{ addr.phone }}</div>
          <div class="addr-detail">{{ addr.address }}</div>
        </div>
        <el-button size="small" type="danger" link @click.stop="deleteAddr(idx)">删除</el-button>
      </div>
      <div v-if="addresses.length === 0" class="addr-empty">暂无临时地址，请在下方添加</div>
    </div>
    <el-button v-if="selectedAddrId !== null" text type="primary" @click="resetAddressDraft">新增另一条临时地址</el-button>
    <el-input v-model="addrForm.receiver" placeholder="收货人" style="margin-bottom: 10px" />
    <el-input v-model="addrForm.phone" placeholder="联系电话" style="margin-bottom: 10px" />
    <el-input v-model="addrForm.address" type="textarea" placeholder="详细地址" />
    <template #footer>
      <el-button @click="addrDialog = false">关闭</el-button>
      <el-button type="primary" @click="saveAddress">暂存地址</el-button>
    </template>
  </el-dialog>

  <!-- B1 学号实名认证 -->
  <el-dialog v-model="verifyVisible" title="校园身份核验" width="420px" destroy-on-close>
    <div class="verify-body">
      <div class="verify-row">
        <span class="verify-label">核验状态</span>
        <span class="verify-value">{{ verifyStatusLabel }}</span>
      </div>
      <div class="verify-row">
        <span class="verify-label">学号</span>
        <span class="verify-value">{{ user.stuid }}</span>
      </div>
      <div v-if="verified" class="verify-row">
        <span class="verify-label">脱敏姓名</span>
        <span class="verify-value">{{ realNameMasked || '已脱敏' }}</span>
      </div>
      <template v-if="canSubmitVerification">
        <p v-if="verificationStatus === 'REJECTED'" class="verify-tip">上次核验未通过，可重新申请或撤回当前资料。</p>
        <div class="verify-row">
          <span class="verify-label">真实姓名</span>
          <el-input v-model="verifyForm.realName" placeholder="请输入 2-10 位中文真实姓名" autocomplete="off" />
        </div>
        <p class="verify-note">请输入2–10个中文字符，间隔点（·或・）只能分隔姓名；不能仅填写间隔点。提交后需等待管理员依据校方记录人工核验，通过后才显示实名标识。</p>
      </template>
      <p v-else-if="verified" class="verify-tip">当前校园身份已由管理员依据校方记录人工核验。</p>
      <p v-else-if="verificationStatus === 'PENDING'" class="verify-tip">申请已提交，等待管理员人工核验，尚未实名认证。</p>
      <p v-else class="verify-tip">核验状态暂不可用，请关闭后刷新状态。</p>
      <p v-if="canWithdraw" class="verify-note">可随时撤回当前身份核验，撤回会清除当前核验资料并取消实名标识；不删除账号或交易记录，历史审核记录按运营留存政策保存。</p>
    </div>
    <template #footer>
      <el-button @click="verifyVisible = false">关闭</el-button>
      <el-button v-if="canWithdraw" type="danger" plain :loading="withdrawing" :disabled="verifying || confirmingWithdrawal" @click="withdrawVerification">撤回当前身份核验</el-button>
      <el-button v-if="canSubmitVerification" type="primary" :loading="verifying" :disabled="withdrawing || confirmingWithdrawal" @click="submitVerify">提交认证</el-button>
    </template>
  </el-dialog>

  <!-- 编辑商品：保存后需管理员重新审核 -->
  <el-dialog v-model="editVisible" title="编辑商品" width="500px">
    <el-form label-position="top" @submit.prevent="saveEditGoods">
      <el-form-item label="商品标题">
        <el-input v-model="editForm.title" placeholder="请输入商品名称" />
      </el-form-item>
      <el-form-item label="商品分类">
        <el-select v-model="editForm.category" placeholder="请选择商品分类" style="width: 100%">
          <el-option v-for="c in categoryList" :key="c.name" :label="c.name" :value="c.name" />
        </el-select>
      </el-form-item>
      <el-form-item label="商品价格（元）">
        <el-input-number v-model="editForm.price" :min="0" :precision="2" :controls="false" style="width: 100%" />
      </el-form-item>
      <el-form-item label="商品描述">
        <el-input v-model="editForm.description" type="textarea" :rows="4" placeholder="详细描述商品成色、使用情况等" />
      </el-form-item>
      <p class="edit-note">修改保存后商品会重新进入「待审核」，管理员审核通过后再次上架。</p>
    </el-form>
    <template #footer>
      <el-button @click="editVisible = false">取消</el-button>
      <el-button type="primary" :loading="editSaving" @click="saveEditGoods">保存修改</el-button>
    </template>
  </el-dialog>

  <!-- B3 评价买家：与 Orders.vue 共用同一个 ReviewDialog 组件 -->
  <ReviewDialog v-model="saleReviewVisible" :order="saleReviewOrder" :user-id="user.id"
    target="买家" @submitted="onSaleReviewed" />
  <DisputeWorkbench v-if="saleEvidenceVisible" v-model="saleEvidenceVisible"
    :order-id="saleEvidenceOrderId" @updated="loadSales" />
  </template>
</template>

<style scoped>
.user-page { max-width: 800px; margin: 0 auto; }
/* 首屏骨架：只在数据回来前出现，占位高度贴近真实卡片 */
.user-skeleton .section-card :deep(.el-skeleton__item) { border-radius: 6px; }
/* 未登录提示卡 */
.guest-card { background: #fff; border-radius: 12px; padding: 48px 24px; text-align: center; }
.guest-logo { height: 56px; width: auto; display: block; margin: 0 auto 14px; }
.guest-title { font-size: 18px; color: var(--ink-color); margin: 0 0 8px; }
.guest-hint { font-size: 13px; color: #999; line-height: 1.8; margin: 0 0 22px; }
.user-card { margin-bottom: 16px; }
.verify-tag { margin-left: 8px; vertical-align: middle; }
.verify-body { font-size: 13px; }
.verify-tip { color: #666; margin: 0 0 12px; }
.verify-row { display: flex; align-items: center; gap: 10px; margin-bottom: 10px; }
.verify-label { width: 64px; color: #888; flex-shrink: 0; }
.verify-value { color: var(--ink-color); font-weight: 600; }
.verify-note { color: #666; font-size: 12px; line-height: 1.6; margin: 4px 0 0; }

/* B3 信用分 */
.credit-row { display: flex; align-items: center; gap: 20px; padding: 6px 0 14px; }
.credit-score { font-size: 40px; font-weight: bold; color: var(--price-color); line-height: 1; }
.credit-unit { font-size: 14px; margin-left: 2px; color: #999; }
.credit-meta { font-size: 13px; color: #666; line-height: 1.9; }
.credit-formula { font-size: 11px; color: #bbb; }
.review-item { padding: 10px 0; border-top: 1px solid #f0f0f0; }
.review-item-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.review-from { font-size: 13px; font-weight: 600; color: var(--ink-color); }
.review-text { font-size: 13px; color: #555; line-height: 1.6; margin: 4px 0; }
.review-sub { font-size: 11px; color: #bbb; }
.sale-tags { display: flex; align-items: center; gap: 6px; }
.goods-status-tag { margin-left: 6px; vertical-align: middle; }
.goods-row-reject { font-size: 12px; color: var(--el-color-danger); margin-top: 4px; }
.goods-row-actions { display: flex; gap: 6px; flex-shrink: 0; }
.edit-note { font-size: 12px; color: #b8860b; margin: 0; line-height: 1.6; }

/* 头像选盘：4 张内置头像，选中项描边高亮 */
.avatar-picker { display: flex; flex-wrap: wrap; gap: 14px; justify-content: center; border: 0; margin: 0; padding: 0; min-width: 0; }
.avatar-legend, .avatar-radio { position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; border: 0; }
.avatar-option {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 8px;
  border: 2px solid transparent;
  border-radius: 12px;
  cursor: pointer;
  transition: all 0.2s;
}
.avatar-option:hover { background: #fffbea; }
.avatar-option:focus-within { outline: 2px solid #705600; outline-offset: 2px; }
.avatar-option.active { border-color: var(--el-color-primary-dark-2); background: #fffbea; }
.avatar-option img { width: 56px; height: 56px; border-radius: 50%; display: block; }
.avatar-name { font-size: 12px; color: #666; }
.avatar-note { font-size: 12px; color: #bbb; text-align: center; margin: 12px 0 0; line-height: 1.6; }
/* 标签 / 按钮里的小图标（与订单页保持一致） */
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

.section-hint { font-size: 12px; color: #bbb; }
.user-info { text-align: center; cursor: default; }
.user-avatar { background: #ffd21e; color: #23201a; font-size: 28px; font-weight: 600; margin-bottom: 8px; }
.stuid { color: #999; font-size: 13px; margin-top: 4px; }
.menu-row { display: flex; flex-wrap: wrap; gap: 8px; justify-content: center; margin-top: 16px; }
.menu-row .el-button { margin-left: 0; }
.section-card { margin-bottom: 16px; }
.section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}
.section-header h3 { font-size: 16px; }
.goods-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 0;
  border-bottom: 1px solid #f0f0f0;
}
.goods-row:last-child { border-bottom: none; }
.goods-row-main { flex: 1; }
.goods-row-title { font-weight: bold; margin-bottom: 4px; }
.goods-row-price { color: var(--price-color); margin-bottom: 4px; }
.goods-row-desc { font-size: 13px; color: #666; }
.sale-row { padding: 12px 0; border-bottom: 1px solid #f0f0f0; }
.sale-row:last-child { border-bottom: none; }
.sale-header { display: flex; justify-content: space-between; margin-bottom: 8px; }
.sale-buyer { font-weight: bold; }
.sale-line { font-size: 13px; color: #333; margin-bottom: 4px; }
.sale-price { color: var(--price-color); font-weight: bold; margin-bottom: 4px; }
.sale-time { font-size: 12px; color: #999; }
.sale-actions { margin-top: 8px; text-align: right; }
.addr-notice { margin-bottom: 12px; }
.addr-list { margin-bottom: 14px; max-height: 240px; overflow-y: auto; }
.addr-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px;
  border: 1px solid #ddd;
  border-radius: 8px;
  margin-bottom: 8px;
  cursor: pointer;
  font-size: 14px;
}
.addr-item.active { border-color: #ffd21e; background: #fffbea; }
.addr-detail { font-size: 13px; color: #666; margin-top: 2px; }
.addr-empty { color: #999; font-size: 13px; padding: 8px 0; }

/* ============================================================
   移动端适配（≤768px）
   ============================================================ */
@media (max-width: 768px) {
  /* 个人中心头部这一排有 5 个按钮（实名/昵称/头像/地址/退出）。
     桌面靠 justify-content: center 居中，但**没有 wrap**：5 个按钮总宽约 480px，
     在 375px 屏上会向两侧同时溢出 —— 最左边那个被裁掉一半，
     而且因为居中，左边溢出部分滚不到（没有滚动容器）。
     改成居中 + 换行即可，每行 2~3 个。 */
  .menu-row {
    flex-wrap: wrap;
    gap: 8px;
    justify-content: center;
  }
  /* Element 给相邻按钮加了 margin-left: 12px，和上面的 gap 叠加会变成 20px，
     换来换去间距忽大忽小，移动端统一交给 gap */
  .menu-row .el-button {
    margin-left: 0;
    flex: 0 1 auto;
  }

  /* 头像区收紧一点，避免「头像 + 昵称 + 学号 + 实名」占掉大半屏 */
  .user-avatar { margin-bottom: 6px; }
  .stuid { font-size: 12px; }

  /* 信用分：大数字 + 说明在窄屏上并排会挤，改成上下 */
  .credit-row {
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
  }
  .credit-score { font-size: 34px; }

  /* 我的商品行：勾选框 + 文字，让文字占满剩余宽度 */
  .goods-row { gap: 6px; }
  .goods-row-main { min-width: 0; }
}

@media (max-width: 480px) {
  .menu-row .el-button { padding: 8px 12px; font-size: 13px; }
  .section-header h3 { font-size: 15px; }
}
</style>

<script setup>
import { getPages } from '../utils/pages.js'
import { isRouteId } from '../utils/sessionPolicy.js'
import { readRecipientAvailability, isRecipientUnavailable } from '../utils/conversationPolicy.js'
import { ref, onMounted, onUnmounted, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import { AI_TIMEOUT, friendlyError } from '../api'
import { useCurrentUser } from '../composables/useCurrentUser'
import { formatTime } from '../utils/format'

const route = useRoute()
const router = useRouter()

// 统一错误提示口径：网络/HTTP 错误由 useApiRequest 自动 ElMessage.error 并抛异常
const api = useApiRequest('操作失败，请检查后端服务')

const user = useCurrentUser()

const conversations = ref([])   // { goodsId, goodsTitle, peerId, peerName, lastContent, lastTime }
const active = ref(null)        // 当前正在沟通的会话
const messages = ref([])        // 当前会话的消息
const input = ref('')
const loading = ref(false)
const opening = ref(false), canSend = ref(false), conversationError = ref('')
const sending = ref(false), hasOlder = ref(false), olderLoading = ref(false)
const MESSAGE_SIZE = 100
const REFRESH_INTERVAL = 5000
const MIN_REFRESH_INTERVAL = 4000
let convSeq = 0, messageSeq = 0, conversationRevision = 0, refreshing = false
let alive = true
let openController = null, assistController = null
const bodyRef = ref(null)

// A5 助手：对话摘要 / 议价话术
const assistVisible = ref(false)
const assistLoading = ref(false)
const assistType = ref('')      // 'summary' | 'negotiate'
const assistMode = ref('')
const assistSummary = ref('')
const assistPoints = ref([])
const assistScripts = ref([])

let timer = null, lastRefreshAt = 0

function isActive(c) {
  return active.value && active.value.goodsId === c.goodsId && active.value.peerId === c.peerId
}

function scrollToBottom() {
  const revision = conversationRevision
  nextTick(() => {
    if (alive && revision === conversationRevision && bodyRef.value) bodyRef.value.scrollTop = bodyRef.value.scrollHeight
  })
}

async function loadConversations() {
  const run = ++convSeq
  if (!user.value) return
  try {
    const { data } = await getPages(api, '/messages/conversations', { silent: true })
    if (alive && run === convSeq) conversations.value = Array.isArray(data) ? data : []
  } catch { /* Poll silently; never reuse another account's session data. */ }
}

function conversationKey() {
  return active.value ? active.value.goodsId + ':' + active.value.peerId : ''
}
async function loadMessages({ quiet = false, older = false } = {}) {
  if (!active.value || !user.value) return
  const key = conversationKey(), revision = conversationRevision, run = ++messageSeq, accountId = user.value.id
  const isCurrent = () => alive && run === messageSeq && revision === conversationRevision
    && key === conversationKey() && user.value?.id === accountId
  const params = { goodsId: active.value.goodsId, peerId: active.value.peerId, size: MESSAGE_SIZE }
  const scrollHeight = bodyRef.value?.scrollHeight || 0
  const scrollTop = bodyRef.value?.scrollTop || 0
  if (older && messages.value.length) params.beforeId = messages.value[0].id
  if (!quiet && !older) loading.value = true
  if (older) olderLoading.value = true
  try {
    const { data, response } = await api.get('/messages', { params, silent: quiet })
    if (!isCurrent() || !Array.isArray(data)) return
    // Resolve eligibility in the same authorized history request; no separate
    // polling endpoint or inference from an empty list / failed HTTP request.
    const available = readRecipientAvailability(response?.headers)
    if (available !== null) canSend.value = available
    const batch = data
    if (older || !messages.value.length) hasOlder.value = batch.length >= MESSAGE_SIZE
    const merged = new Map([...messages.value, ...batch].map(m => [m.id, m]))
    messages.value = [...merged.values()].sort((a, b) => a.id - b.id)
    await nextTick()
    if (!isCurrent()) return
    if (older && bodyRef.value) bodyRef.value.scrollTop = scrollTop + (bodyRef.value.scrollHeight - scrollHeight)
    else if (!quiet || scrollHeight - scrollTop - (bodyRef.value?.clientHeight || 0) < 80) scrollToBottom()
  } catch (e) {
    if (isCurrent() && [400, 403, 404].includes(e.response?.status)) {
      resetConversation('当前会话已不可用，请选择其他会话。')
    }
  }
  finally {
    if (run === messageSeq) { loading.value = false; olderLoading.value = false }
  }
}

function onHistoryScroll() {
  if (bodyRef.value?.scrollTop === 0 && hasOlder.value && !loading.value && !olderLoading.value && !refreshing) {
    void loadMessages({ older: true })
  }
}

// A conversation is not active until the server confirms that the current
// account may actually read this goods/peer pair. A public user profile alone
// is not evidence of a permitted conversation.
function resetConversation(error = '') {
  conversationRevision++
  messageSeq++
  openController?.abort()
  openController = null
  assistController?.abort()
  assistController = null
  assistVisible.value = false
  assistLoading.value = false
  active.value = null
  activeGoods.value = null
  canSend.value = false
  opening.value = false
  input.value = ''
  messages.value = []
  hasOlder.value = false
  loading.value = false
  olderLoading.value = false
  sending.value = false
  conversationError.value = error
}

async function openConversation(conv) {
  resetConversation()
  const { goodsId, peerId } = conv
  const accountId = user.value?.id
  if (!accountId || !Number.isSafeInteger(goodsId) || goodsId <= 0
    || !Number.isSafeInteger(peerId) || peerId <= 0 || peerId === accountId) {
    conversationError.value = '会话参数无效，请选择其他会话。'
    return
  }
  const revision = conversationRevision
  const controller = new AbortController()
  openController = controller
  const isCurrent = () => alive && revision === conversationRevision && user.value?.id === accountId
    && openController === controller && !controller.signal.aborted
  const options = { silent: true, signal: controller.signal }
  opening.value = true
  try {
    const { data: batch, response } = await api.get('/messages', {
      ...options, params: { goodsId, peerId, size: MESSAGE_SIZE }
    })
    if (!isCurrent()) return
    if (!Array.isArray(batch)) throw new Error('Invalid conversation response')
    const available = readRecipientAvailability(response?.headers)

    // A previously authorized conversation remains readable even if the peer
    // is disabled or a former listing is no longer publicly visible. It must
    // not display an enabled composer when the recipient cannot be resolved.
    let peer = null
    try {
      const { data } = await api.get(`/users/${peerId}`, options)
      if (!isCurrent()) return
      if (data?.id === peerId && typeof data.username === 'string') peer = data
    } catch {
      if (!isCurrent()) return
    }
    if (!isCurrent()) return
    if (!peer && !batch.length && !conversations.value.some(c => c.goodsId === goodsId && c.peerId === peerId)) {
      conversationError.value = '对方或会话暂不可用，请选择其他会话或稍后重试。'
      return
    }
    active.value = {
      ...conv,
      goodsTitle: conv.goodsTitle || batch[0]?.goodsTitle || '',
      peerName: peer?.username || conv.peerName || ''
    }
    canSend.value = !!peer && available !== false
    messages.value = [...batch].sort((a, b) => a.id - b.id)
    hasOlder.value = batch.length >= MESSAGE_SIZE
    await nextTick()
    if (!isCurrent()) return
    scrollToBottom()
    await loadActiveGoods(controller.signal)
  } catch (e) {
    if (isCurrent()) {
      conversationError.value = [400, 403, 404].includes(e.response?.status)
        ? '会话不存在或暂不可访问，请选择其他会话。'
        : '暂时无法读取会话，请稍后重试。'
    }
  } finally {
    if (isCurrent()) {
      opening.value = false
      openController = null
    }
  }
}

function selectConversation(conv) {
  const query = { goodsId: String(conv.goodsId), peerId: String(conv.peerId) }
  if (route.query.goodsId === query.goodsId && route.query.peerId === query.peerId) return openConversation(conv)
  return router.push({ path: '/messages', query })
}

function backToList() {
  resetConversation()
  if ('goodsId' in route.query || 'peerId' in route.query) router.replace({ path: '/messages' })
}

// 会话对应的商品详情：既给头部卡片用（图片/价格），也给 AI 摘要/议价提供商品信息
const activeGoods = ref(null)

async function loadActiveGoods(signal) {
  activeGoods.value = null
  const revision = conversationRevision
  if (!active.value?.goodsId) return null
  try {
    // 非在售商品对买家返回 404，历史会话仍可使用消息中保存的标题。
    const { data } = await api.get(`/goods/${active.value.goodsId}`, { silent: true, signal })
    if (!alive || revision !== conversationRevision) return null
    activeGoods.value = data
    active.value.goodsTitle = data.title
    return data
  } catch (e) {
    if (revision === conversationRevision && e.response?.status === 404) {
      active.value.unavailable = true
    }
    return null
  }
}

function goGoods() {
  if (active.value?.unavailable) {
    ElMessage.info('商品已售出或下架，仍可查看聊天记录')
    return
  }
  if (!active.value?.goodsId) {
    ElMessage.info('这个会话没有关联的宝贝')
    return
  }
  router.push({ path: '/', query: { goodsId: active.value.goodsId } })
}

// 从商品页「联系卖家」跳转过来时，会话可能还不存在，需要先补齐商品标题和卖家昵称
function resolveFromQuery() {
  if (route.path !== '/messages') return
  const { goodsId, peerId } = route.query
  if (goodsId === undefined && peerId === undefined) {
    resetConversation()
    return
  }
  if (![goodsId, peerId].every(isRouteId)) {
    resetConversation('会话参数无效，请选择其他会话。')
    return
  }
  const goods = Number(goodsId), peer = Number(peerId)
  const existing = conversations.value.find(c => c.goodsId === goods && c.peerId === peer)
  return openConversation(existing || { goodsId: goods, peerId: peer })
}

watch(() => [route.query.goodsId, route.query.peerId], () => { void resolveFromQuery() })

async function sendMessage() {
  const text = input.value.trim()
  if (!text || !active.value || !canSend.value || sending.value) return
  if (text.length > 1000) { ElMessage.warning('消息最多1000字'); return }
  if (!user.value) {
    ElMessage.warning('请先登录')
    return
  }
  const payload = {
    goodsId: active.value.goodsId,
    toUserId: active.value.peerId,
    content: text
  }
  const key = conversationKey(), revision = conversationRevision, accountId = user.value.id
  const isCurrent = () => alive && revision === conversationRevision
    && key === conversationKey() && user.value?.id === accountId
  sending.value = true
  try {
    const { data } = await api.post('/messages', payload, { silent: true })
    if (!isCurrent()) return
    if (data.success) {
      if (input.value.trim() === text) input.value = ''
      await loadMessages()
      if (isCurrent()) await loadConversations()
    } else {
      ElMessage.error(data.message || '发送失败')
    }
  } catch (e) {
    if (!isCurrent()) return
    const status = e.response?.status, data = e.response?.data
    if (isRecipientUnavailable(status, data)) {
      // Fence a previously sent history poll (possibly showing the recipient
      // enabled). Keep authorized history and this conversation's unsent draft.
      messageSeq++
      canSend.value = false
      ElMessage.warning('对方暂不可联系，未发送的内容已保留')
      // A fresh authorized snapshot is allowed to re-enable it, e.g. if an
      // administrator restored the peer meanwhile. Never resend the draft.
      await loadMessages({ quiet: true })
    } else {
      ElMessage.error(friendlyError(status, data, '发送失败，请稍后重试'))
      // Losing the conversation relationship is different from a disabled
      // peer. Recheck via the ACL-enforced GET before changing active state.
      if ([403, 404].includes(status)) await loadMessages({ quiet: true })
    }
  } finally {
    if (isCurrent()) sending.value = false
  }
}

// 把当前会话整理成 AI 服务认识的对话记录（mine = 我发的）
function currentTranscript() {
  return messages.value
    .filter(m => m.content)
    .slice(-60)
    .map(m => ({ role: m.fromUserId === user.value.id ? 'mine' : 'peer', content: String(m.content).slice(0, 1000) }))
}

function beginAssist() {
  assistController?.abort()
  const controller = new AbortController()
  assistController = controller
  const revision = conversationRevision, accountId = user.value?.id
  const isCurrent = () => alive && assistController === controller
    && revision === conversationRevision && user.value?.id === accountId && !controller.signal.aborted
  return {
    options: { timeout: AI_TIMEOUT, silent: true, signal: controller.signal },
    isCurrent,
    finish: () => {
      if (isCurrent()) {
        assistLoading.value = false
        assistController = null
      }
    }
  }
}
watch(assistVisible, visible => {
  if (!visible) {
    assistController?.abort()
    assistController = null
    assistLoading.value = false
  }
})

// A5-1 对话摘要：总结与卖家的长对话，抽价格/见面约定/待确认事项
async function doSummarize() {
  if (!active.value || !messages.value.length) {
    ElMessage.warning('这个会话还没有消息，先聊两句吧')
    return
  }
  assistType.value = 'summary'
  assistVisible.value = true
  assistLoading.value = true
  assistSummary.value = ''
  assistPoints.value = []
  assistMode.value = ''
  const request = beginAssist()
  try {
    const goods = activeGoods.value
    const { data } = await api.post('/ai/summarize', {
      messages: currentTranscript(),
      goodsTitle: goods?.title || active.value.goodsTitle || '',
      goodsPrice: goods?.price ?? null
    }, request.options)
    if (!request.isCurrent()) return
    if (!data.available) {
      ElMessage.error('AI 服务未启动，摘要暂时不可用')
      assistVisible.value = false
      return
    }
    assistSummary.value = data.summary
    assistPoints.value = data.points || []
    assistMode.value = data.mode
  } catch (e) {
    if (!request.isCurrent()) return
    ElMessage.error('摘要生成失败')
    assistVisible.value = false
  } finally {
    request.finish()
  }
}

// A5-2 议价话术：按商品价格给三档可直接发送的说法
async function doNegotiate() {
  if (!active.value) return
  assistType.value = 'negotiate'
  assistVisible.value = true
  assistLoading.value = true
  assistScripts.value = []
  assistMode.value = ''
  const request = beginAssist()
  try {
    const goods = activeGoods.value
    const { data } = await api.post('/ai/negotiate', {
      goodsTitle: goods?.title || active.value.goodsTitle || '',
      goodsPrice: goods?.price ?? null,
      description: goods?.description || ''
    }, request.options)
    if (!request.isCurrent()) return
    if (!data.available) {
      ElMessage.error('AI 服务未启动，话术暂时不可用')
      assistVisible.value = false
      return
    }
    assistScripts.value = data.scripts || []
    assistMode.value = data.mode
  } catch (e) {
    if (!request.isCurrent()) return
    ElMessage.error('话术生成失败')
    assistVisible.value = false
  } finally {
    request.finish()
  }
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制，去发给卖家吧')
  } catch (e) {
    ElMessage.warning('复制失败，请手动选中文字')
  }
}

function modeText(mode) {
  return mode === 'api' ? 'AI 生成' : '规则模板'
}

async function refreshConversation() {
  if (!alive || refreshing || opening.value || loading.value || olderLoading.value || document.hidden) return
  const now = performance.now()
  if (now - lastRefreshAt < MIN_REFRESH_INTERVAL) return
  lastRefreshAt = now
  refreshing = true
  try { await Promise.all([loadMessages({ quiet: true }), loadConversations()]) }
  finally { refreshing = false }
}

onMounted(() => {
  if (!user.value) return
  lastRefreshAt = performance.now()
  void loadConversations()
  void resolveFromQuery()
  // Existing five-second history refresh also reconciles recipient capability.
  // Focus/visibility is coalesced with this same refresh, including bursts.
  timer = setInterval(refreshConversation, REFRESH_INTERVAL)
  window.addEventListener('focus', refreshConversation)
  document.addEventListener('visibilitychange', refreshConversation)
})

onUnmounted(() => {
  alive = false
  conversationRevision++
  openController?.abort()
  assistController?.abort()
  if (timer) clearInterval(timer)
  window.removeEventListener('focus', refreshConversation)
  document.removeEventListener('visibilitychange', refreshConversation)
})
</script>

<template>
  <div class="msg-page">
    <div v-if="!user" class="empty-wrap">
      <el-empty description="请先登录后查看消息">
        <el-button type="primary" @click="router.push('/login')">去登录</el-button>
      </el-empty>
    </div>

    <div v-else class="msg-layout" :class="{ 'has-active': !!active, 'show-chat': !!active || opening || !!conversationError }">
      <!-- 会话列表 -->
      <aside class="conv-list">
        <div class="conv-head">我的消息</div>
        <el-empty v-if="conversations.length === 0" description="还没有会话" :image-size="56" />
        <div v-for="c in conversations" :key="c.goodsId + '-' + c.peerId" class="conv-item"
          :class="{ active: isActive(c) }" @click="selectConversation(c)">
          <div class="conv-title">{{ c.goodsTitle || '（商品信息缺失）' }}</div>
          <div class="conv-sub">{{ c.peerName }}：{{ c.lastContent }}</div>
          <div class="conv-time">{{ formatTime(c.lastTime, 'short') }}</div>
        </div>
      </aside>

      <!-- 聊天窗口 -->
      <section class="chat-area">
        <template v-if="active">
          <div class="chat-head">
            <div class="chat-head-main">
              <!-- 只在小屏显示：桌面两栏并排，不需要返回 -->
              <button type="button" class="chat-back" @click="backToList">‹ 会话列表</button>
              <div class="chat-peer">与「{{ active.peerName || '对方' }}」沟通中</div>
              <!-- 点卡片直接回首页看这件宝贝的详情 -->
              <div class="chat-goods-card" :class="{ empty: !active.goodsId }" @click="goGoods">
                <img  loading="lazy" v-if="activeGoods?.images?.length" class="cg-img" :src="activeGoods.images[0].imageUrl" alt="宝贝">
                <div v-else class="cg-img cg-img-empty">🎁</div>
                <div class="cg-body">
                  <div class="cg-title">{{ active.goodsTitle || '（商品信息缺失）' }}</div>
                  <div class="cg-sub">
                    <span v-if="activeGoods" class="cg-price">¥{{ activeGoods.price }}</span>
                    <span v-if="activeGoods && !activeGoods.status" class="cg-price">—</span>
                    <span class="cg-link">查看宝贝详情 ›</span>
                  </div>
                </div>
              </div>
            </div>
            <div class="chat-actions">
              <el-button size="small" round :disabled="opening || assistLoading" @click="doSummarize">AI 摘要</el-button>
              <el-button size="small" round type="primary" plain :disabled="opening || assistLoading" @click="doNegotiate">帮我砍价</el-button>
            </div>
          </div>

          <div class="chat-body" ref="bodyRef" @scroll="onHistoryScroll" v-loading="loading">
            <el-empty v-if="messages.length === 0" description="还没有消息，先打个招呼吧" :image-size="56" />
            <div v-for="m in messages" :key="m.id" class="msg-row" :class="{ mine: m.fromUserId === user.id }">
              <div class="msg-bubble">{{ m.content }}</div>
              <div class="msg-time">{{ formatTime(m.createdAt, 'short') }}</div>
            </div>
          </div>

          <p v-if="!canSend" class="conversation-unavailable" role="status">对方暂不可联系，可以查看历史消息。</p>
          <div class="chat-input">
            <el-input v-model="input" :disabled="!canSend || sending" placeholder="问一问成色、能不能便宜点…" @keyup.enter="sendMessage" />
            <el-button type="primary" :disabled="!canSend || sending" @click="sendMessage">发送</el-button>
          </div>
        </template>

        <div v-else-if="opening" class="chat-placeholder">
          <div>
            <button type="button" class="chat-back" @click="backToList">← 会话列表</button>
            <p role="status">正在读取会话…</p>
          </div>
        </div>
        <div v-else-if="conversationError" class="chat-placeholder">
          <div class="conversation-error">
            <button type="button" class="chat-back" @click="backToList">← 会话列表</button>
            <p role="status">{{ conversationError }}</p>
            <el-button v-if="isRouteId(route.query.goodsId) && isRouteId(route.query.peerId)" @click="resolveFromQuery">重试</el-button>
          </div>
        </div>
        <div v-else class="chat-placeholder">
          <el-empty description="从左侧选择一个会话开始沟通" />
        </div>
      </section>
    </div>

    <!-- A5 助手结果：对话摘要 / 议价话术 -->
    <el-dialog v-model="assistVisible" :title="assistType === 'summary' ? '对话摘要' : '议价话术'"
      width="520px" round>
      <div v-loading="assistLoading" class="assist-body">
        <template v-if="assistType === 'summary'">
          <p class="assist-summary">{{ assistSummary }}</p>
          <ul class="assist-points">
            <li v-for="(p, i) in assistPoints" :key="i">{{ p }}</li>
          </ul>
        </template>
        <template v-else>
          <div v-if="activeGoods?.price === 0" class="assist-tip">0 元赠送：确认领取与交接方式。</div>
          <div v-else class="assist-tip">按价格递进的三档话术，点「复制」直接发给卖家：</div>
          <div v-for="(s, i) in assistScripts" :key="i" class="script-item">
            <div class="script-label">{{ s.label }}</div>
            <div class="script-text">{{ s.text }}</div>
            <el-button size="small" round @click="copyText(s.text)">复制</el-button>
          </div>
        </template>
      </div>
      <template #footer>
        <span v-if="assistMode" class="assist-mode">{{ modeText(assistMode) }}</span>
        <el-button @click="assistVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.conversation-unavailable { margin: 0; padding: 8px 16px; color: #666; font-size: 13px; }
.conversation-error { text-align: center; color: #666; padding: 16px; }
.msg-page { max-width: 1000px; margin: 0 auto; }
.empty-wrap { background: #fff; border-radius: 12px; padding: 40px; }

.msg-layout {
  display: flex;
  gap: 16px;
  height: calc(100vh - 140px);
  min-height: 420px;
}

/* 会话列表 */
.conv-list {
  width: 280px;
  flex-shrink: 0;
  background: #fff;
  border-radius: 12px;
  overflow-y: auto;
  border: 1px solid #f0f0f0;
}
.conv-head {
  padding: 14px 16px;
  font-weight: bold;
  font-size: 15px;
  border-bottom: 1px solid #f0f0f0;
  position: sticky;
  top: 0;
  background: #fff;
  color: var(--ink-color);
}
.conv-item {
  padding: 12px 14px;
  border-bottom: 1px solid #f7f7f7;
  cursor: pointer;
  transition: background 0.2s;
}
.conv-item:hover { background: #fffbea; }
.conv-item.active { background: #fff3c2; }
.conv-title {
  font-size: 14px;
  font-weight: 600;
  color: #222;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-bottom: 4px;
}
.conv-sub {
  font-size: 12px;
  color: #888;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.conv-time { font-size: 11px; color: #bbb; margin-top: 4px; }

/* 聊天窗口 */
.chat-area {
  flex: 1;
  background: #fff;
  border-radius: 12px;
  border: 1px solid #f0f0f0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.chat-head {
  padding: 14px 18px;
  border-bottom: 1px solid #f0f0f0;
  background: linear-gradient(135deg, #fff8e0, #ffffff);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.chat-head-main { min-width: 0; }
.chat-actions { flex-shrink: 0; display: flex; gap: 8px; }
.chat-peer { font-weight: bold; font-size: 15px; color: var(--ink-color); }

/* A5 助手结果面板 */
.assist-body { min-height: 60px; }
.assist-summary { font-size: 14px; line-height: 1.7; color: var(--ink-color); margin: 0 0 10px; }
.assist-points { margin: 0; padding-left: 18px; font-size: 13px; color: #666; line-height: 1.9; }
.assist-tip { font-size: 12px; color: #999; margin-bottom: 10px; }
.script-item {
  position: relative;
  padding: 10px 12px;
  border: 1px solid #f0f0f0;
  border-radius: 10px;
  margin-bottom: 10px;
  background: #fbfbfb;
}
.script-label { font-size: 12px; font-weight: 600; color: #8a6100; margin-bottom: 4px; }
.script-text { font-size: 13px; line-height: 1.6; color: #444; margin-bottom: 8px; }
.assist-mode { font-size: 12px; color: #bbb; margin-right: 10px; }
/* 会话头部：可点击的宝贝卡片 */
.chat-goods-card {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
  padding: 6px 10px 6px 6px;
  background: #fff;
  border: 1px solid #f0e2b0;
  border-radius: 10px;
  max-width: 340px;
  cursor: pointer;
  transition: all 0.2s;
}
.chat-goods-card:hover { border-color: #ffd21e; box-shadow: 0 2px 8px rgba(255, 210, 30, 0.3); }
.chat-goods-card.empty { cursor: default; opacity: 0.6; }
.cg-img { width: 42px; height: 42px; border-radius: 8px; object-fit: cover; flex-shrink: 0; }
.cg-img-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f7f8fa;
  font-size: 18px;
}
.cg-body { min-width: 0; }
.cg-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-color);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cg-sub { display: flex; align-items: center; gap: 8px; margin-top: 2px; }
.cg-price { font-size: 13px; font-weight: bold; color: var(--price-color); }
.cg-link { font-size: 12px; color: #1a5fb4; }
.chat-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px 18px;
  background: #f7f8fa;
}
.msg-row { display: flex; flex-direction: column; align-items: flex-start; margin-bottom: 14px; }
.msg-row.mine { align-items: flex-end; }
.msg-bubble {
  max-width: 72%;
  padding: 9px 14px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid #e8e8e8;
  font-size: 14px;
  line-height: 1.6;
  word-break: break-word;
}
.msg-row.mine .msg-bubble {
  background: #ffd21e;
  color: var(--ink-color);
  border: none;
  font-weight: 500;
}
.msg-time { font-size: 11px; color: #bbb; margin-top: 4px; }
.chat-input {
  display: flex;
  gap: 10px;
  padding: 12px 16px;
  border-top: 1px solid #f0f0f0;
}
.chat-placeholder {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}

/* 返回按钮：桌面不显示（两栏并排，不存在"返回"这个概念） */
.chat-back { display: none; }

/* ============================================================
   移动端适配（≤768px）
   桌面是「左会话列表 280px + 右聊天窗」两栏并排。
   手机上两栏各占一半都放不下一句话，所以改成**主从切换**：
   没选会话时只显示列表，选了之后只显示聊天窗，用「‹ 会话列表」返回。
   ============================================================ */
@media (max-width: 768px) {
  .msg-layout {
    /* 140px 是按桌面单行头部算的；手机头部是两行、高度不固定，
       用 dvh 让聊天区自动吃满剩余高度（地址栏收起/展开时也不会跳动） */
    height: calc(100dvh - 132px);
    min-height: 380px;
    gap: 0;
  }

  .conv-list {
    width: 100%;
    border-radius: 12px;
  }

  /* 主从切换的两个方向 */
  .msg-layout.show-chat .conv-list { display: none; }
  .msg-layout:not(.show-chat) .chat-area { display: none; }

  .chat-back {
    display: inline-flex;
    align-items: center;
    gap: 2px;
    margin: 0 0 6px -4px;
    padding: 2px 6px;
    border: none;
    background: transparent;
    color: #1a5fb4;
    font-size: 13px;
    font-family: inherit;
    cursor: pointer;
  }

  /* 头部：标题 + 两个 AI 按钮在 375px 上会挤成两行并顶出宝贝卡片，
     让操作区换到下一行、右对齐 */
  .chat-head {
    padding: 10px 12px;
    flex-wrap: wrap;
    gap: 8px;
  }
  .chat-head-main { flex: 1 1 100%; }
  .chat-actions { flex: 1 1 100%; justify-content: flex-end; }
  .chat-peer { font-size: 14px; }
  .chat-goods-card { max-width: 100%; }

  .chat-body { padding: 12px; }
  /* 气泡占宽从 72% 放到 82%：手机上一句话本来就短，太窄会折成三段 */
  .msg-bubble { max-width: 82%; font-size: 14px; }
  .chat-input { padding: 8px 10px; gap: 8px; }
  .chat-input .el-button { flex: 0 0 auto; }

  /* 会话列表项：加大点击高度，手指点得准 */
  .conv-item { padding: 12px; }
  .conv-head { padding: 12px 14px; font-size: 14px; }
}

@media (max-width: 480px) {
  .msg-layout { height: calc(100dvh - 124px); }
  .chat-actions :deep(.el-button) { padding: 6px 10px; font-size: 12px; }
}
</style>

<script setup>
import { ref, computed, watch, onMounted, onUnmounted, nextTick } from 'vue'
import { streamResponse, AI_TIMEOUT } from '../api'
import { readSse } from '../utils/sse.js'
import { normalizeKnowledgeSources, completeKnowledgeSources } from '../utils/knowledgeSources.js'
import { aiHealth } from '../utils/aiHealth.js'
import { MAX_CHAT_CODEPOINTS, codePointLength, chatQuestionError, chatHistoryContent } from '../utils/chatInput.js'
import { avatarUrl } from '../avatars'
import { useCurrentUser } from '../composables/useCurrentUser'
import { looksPersonal } from '../composables/usePersonalContext'

const currentUser = useCurrentUser()

const emit = defineEmits(['go-home', 'close'])
const props = defineProps({ visible: {type:Boolean,default:false} })

// 一条消息的完整形态：
// { type, text, goods, sources, mode, refused, confidence, hint, safetyTip, streaming }
const messages = ref([])
const input = ref('')
const questionLength = computed(() => codePointLength(input.value.trim()))
const questionError = computed(() => chatQuestionError(input.value))
const streaming = ref(false)

const quickAsks = ['怎么退款', '怎么发布闲置', '中区在哪面交', '教材一般多少钱']

// 可中止的流控制器：用户点"停止"时用它断开 fetch
let streamAbort = null


// -----------------------------------------------------------------------
// 「贴底跟随」：自动滚动只在用户本来就在底部时才生效
// -----------------------------------------------------------------------
// 问题：打字机每帧（60fps，长回答十几秒）都无条件 scrollTop = scrollHeight，
// 用户想往回看历史就被立刻拽回底部 —— 表现为「往上滑滑不动，要等一会儿」，
// 而且越到后面越难滑，因为帧率越高拽得越狠。
// 方案：滚之前先判断用户是否已经离开底部；离开了就停止跟随，
// 只在流式结束时（或用户点按钮）才把视角拉回来。
const STICK_THRESHOLD = 56   // 距底部小于这个像素就算「贴着底部」
const chatBodyRef = ref(null)
const stickToBottom = ref(true)      // 自动跟随开关
const showJumpBtn = computed(() => streaming.value && !stickToBottom.value)

function onBodyScroll() {
  const box = chatBodyRef.value
  if (!box) return
  stickToBottom.value =
    box.scrollHeight - box.scrollTop - box.clientHeight <= STICK_THRESHOLD
}

function getChatBody() {
  return chatBodyRef.value
}

// force=true 用于「用户主动发消息」：这时必须无条件跳到底，
// 哪怕他刚才在翻历史 —— 新问题当然要从最新位置开始看。
function scrollToBottom(force = false) {
  if (!force && !stickToBottom.value) return
  nextTick(() => {
    const box = getChatBody()
    if (!box) return
    box.scrollTop = box.scrollHeight
    stickToBottom.value = true
  })
}

// 来源卡片 / 安全提示是在 meta 事件时一次性插入的，会把正文顶出视口。
// delta 阶段的滚动发生在插入之前，所以 done 之后要再滚一次。
function scrollAfterRender() {
  if (!stickToBottom.value) return
  nextTick(() => {
    requestAnimationFrame(() => {
      const box = getChatBody()
      if (!box) return
      box.scrollTop = box.scrollHeight
      stickToBottom.value = true
    })
  })
}

// 流式期间每个 delta 都会请求滚到底。一条回答实测 104 个 delta，
// 也就是 104 次 nextTick + querySelector + 样式回写，跟主线程抢帧。
// 用 rAF 合并成「每帧最多一次」：视觉上一样（本来也看不见帧间跳变），但省掉九成开销。
let scrollRafPending = false
function scrollToBottomThrottled() {
  if (!stickToBottom.value) return   // 用户在翻历史，别抢方向盘
  if (scrollRafPending) return
  scrollRafPending = true
  requestAnimationFrame(() => {
    scrollRafPending = false
    if (!stickToBottom.value) return
    const box = getChatBody()
    if (!box) return
    box.scrollTop = box.scrollHeight
    stickToBottom.value = true
  })
}

// 「回到底部」按钮：点了才重新接管滚动
function jumpToLatest() {
  stickToBottom.value = true
  scrollToBottom(true)
}

// ---------------------------------------------------------------------------
// 打字机缓冲层：SSE 之上的一层「匀速出字」队列
// ---------------------------------------------------------------------------
// 为什么需要它：GLM-4-flash 的实测时序是 2.9s 先吐 meta、3.0s 把全文一次性推完。
// 也就是说后端虽然逐块 flush，浏览器几乎在同一瞬间就拿到了全部内容，
// 直接贴到 DOM 的观感就是「整段闪现」——SSE 协议正确 != 用户看得到流式。
//
// 所以 delta 先入队，再由 requestAnimationFrame 按固定节奏吐字：
// 队列空就停下等上游，队列有货就匀速放。这才是「屏幕上字在浮现」的观感。
//
// 速率必须用时间累加器控制，这点很关键：
//   写成 Math.max(1, Math.round(rate * dt)) 是错的 —— rAF 每秒 60 帧，
//   rate=10 时 rate*dt 只有 0.16，四舍五入为 0，再被 max(1,…) 兜成 1，
//   于是实际速度变成「每帧必吐 1 字」= 60 字/秒，跟 rate 毫无关系，调速永远没效果。
//   累加器把秒数存起来、只取整数部分，平均速度才真正等于 rate。
const CHAR_RATE = 34       // 恒定出字速度（字/秒）
const charRate = CHAR_RATE

// 版本探针：模块每次被加载都会打这一行，用来确认浏览器跑的是不是最新代码。
// 只在 dev 输出：生产包里留一行 console.log 没有价值，还会被误当成调试残留。
if (import.meta.env.DEV) {
  console.log('[ChatPanel] build=tps-34cps loaded at', new Date().toLocaleTimeString())
}

let currentTw = null       // 同时只有一路流，用模块级变量，避免塞进响应式对象

function createTypewriter(target) {
  let queue = ''
  let raf = null
  let lastTs = 0
  let acc = 0              // 决定本帧吐几个字
  let settleTimer = null
  // 流是否已彻底结束。AI 挂掉时可能一个 delta 都没有，那种情况下收尾定时器
  // 没机会被安装（见 pump 注释），只能由调用方通过 endOfStream() 显式告知。
  let ended = false
  let resolveDone
  const done = new Promise(r => { resolveDone = r })

  function pump() {
    const now = performance.now()
    if (lastTs === 0) lastTs = now
    // dt 上限 120ms：切标签页回来时 dt 巨大，否则会一口气把队列喷完
    const dt = Math.min(now - lastTs, 120) / 1000
    lastTs = now

    if (queue) {
      acc += charRate * dt
      const n = Math.floor(acc)
      if (n > 0) {
        acc -= n
        if (n >= queue.length) {
          target.text += queue
          queue = ''
        } else {
          target.text += queue.slice(0, n)
          queue = queue.slice(n)
        }
        scrollToBottomThrottled()
      }
    }

    if (queue) {
      raf = requestAnimationFrame(pump)
    } else {
      raf = null
      lastTs = 0
      acc = 0
      if (ended) {
        // 调用方已声明流结束、且队列见底 → 立刻收尾
        finish()
      }
    }
  }

  function schedule() {
    if (settleTimer) { clearTimeout(settleTimer); settleTimer = null }
    if (raf === null) raf = requestAnimationFrame(pump)
  }

  function finish() {
    if (settleTimer) { clearTimeout(settleTimer); settleTimer = null }
    if (raf !== null) { cancelAnimationFrame(raf); raf = null }
    resolveDone()
  }

  return {
    done,
    push(chunk) { if (chunk) { queue += chunk; schedule() } },
    pending() { return queue.length > 0 },
    // 流结束通知。sendMessage 必须在 await done 之前调用。
    //
    // ⚠️ 这里曾经只靠 pump() 装 settleTimer，而 pump() 只由 push() 触发：
    //   AI 挂掉 → Java 95ms 内返回 event:error → 前端零个 delta
    //   → push() 从没调用 → pump() 从没跑 → settleTimer 从没装上
    //   → done 永不 resolve → await 永久挂起 → finally 不执行
    //   → 骨架屏和「正在检索」无限转圈，发送按钮永远卡在「停止」。
    // 正常路径（至少有一个 delta）不会暴露，所以这个坑一直没被碰到。
    endOfStream() {
      ended = true
      if (settleTimer) { clearTimeout(settleTimer); settleTimer = null }
      // 队列空 → 直接收尾；非空 → pump 下一帧吐完后走 ended 分支
      if (!queue && raf === null) finish()
      else {
        settleTimer = setTimeout(() => {
          if (queue) { target.text += queue; queue = '' }
          finish()
        }, document.hidden ? 0 : 2500)
      }
    },
    // 用户点「停止」：已收到的字要留下，剩下的不再吐
    flush() {
      if (queue) { target.text += queue; queue = '' }
      scrollToBottomThrottled()
      finish()
    },
    // 走错误/回退分支：丢弃未渲染的半截，避免和兜底文案混在一起
    clear() { queue = ''; finish() }
  }
}

// 14 字/秒下一段长回答要放十几秒，给个逃生舱：生成中点一下气泡立刻显示全部
function skipToEnd() {
  if (currentTw) currentTw.flush()
}

// 用户头像：优先用户自己选的那张，没选过就退回内置剪影。
// 兜底必须是真实存在的文件。之前这里写死 '/images/3.png'，
// 但 public/images 下只有 logo.png 和 avatars/ 目录，3.png 从来不存在，
// 于是「我」的气泡旁边全是裂图，看上去就是用户头像不见了。
const DEFAULT_AVATAR = '/images/avatars/avatar-1.png'
const myAvatar = computed(() => avatarUrl(currentUser.value) || DEFAULT_AVATAR)

// 只降级一次：换成 data URI 之后它再失败也不会触发 error 事件（现代浏览器行为），
// 也就不会出现「error → 换 src → 再 error」的死循环。
const FALLBACK_PIXEL = 'data:image/svg+xml;base64,' + btoa(
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><circle cx="16" cy="16" r="16" fill="#dfe6ef"/>' +
  '<text x="16" y="22" font-size="15" text-anchor="middle" fill="#8892a4">?</text></svg>'
)
function onAvatarError(e) {
  if (e.target.src !== FALLBACK_PIXEL) e.target.src = FALLBACK_PIXEL
}

function addMessage(type, text, extra = {}) {
  const msg = {
    type,
    text,
    goods: extra.goods || [],
    sources: extra.sources || [],
    mode: extra.mode || '',
    refused: extra.refused ?? false,
    confidence: extra.confidence ?? 0,
    hint: extra.hint || '',
    safetyTip: extra.safetyTip || '',
    traceId: extra.traceId || '',
    // 必须是 extra.streaming：sendMessage 用 addMessage('ai', '', { streaming: true })
    // 占位后再往里填流式内容。这里原来硬编码 false，把传进来的 true 丢了，
    // 于是模板里骨架屏/跳动点/头像呼吸（条件都是 msg.streaming）永远不成立，
    // 表现就是「发问后只有一个空白气泡，什么动画都没有」。
    streaming: extra.streaming ?? false,
    personal: extra.personal ?? false,
  }
  messages.value.push(msg)
  scrollToBottom()
  // 关键：必须返回「数组里那个响应式代理」，而不是刚 push 进去的裸对象。
  //
  // Vue 3 的 ref([]) 是深层响应式，但只有经由 messages.value[i] 访问才拿到 proxy；
  // 拿裸对象去写 target.text 会绕过 proxy 的 set 拦截器，dep 不被 trigger，
  // 于是所有 delta 全写进内存、界面一动不动，直到 finally 里 streaming.value = false
  // 触发一次整体重渲染，DOM 才被一次性 patch 成完整文本 —— 表现就是「流式变成整段闪现」。
  return messages.value[messages.value.length - 1]
}

// 只取最近几轮真实问答，别把"正在流式输出的半句话"也送进去
function buildHistory() {
  // A private response and its user question are never forwarded as history.
  // Pair our previous questions with their answers; the current question is sent separately.
  const history = []
  const list = messages.value
  for (let i = 0; i < list.length - 1; i++) {
    const message = list[i]
    if (message.type !== 'user' || !message.text) continue
    const answer = list[i+1]
    if (!answer || answer.type !== 'ai' || answer.streaming || !answer.text
      || message.personal || answer.personal
      || ['unavailable', 'personal_unavailable', 'incomplete', 'stopped'].includes(answer.mode)) continue
    const questionText = chatHistoryContent(message.text)
    const answerText = chatHistoryContent(answer.text)
    if (!questionText || !answerText) continue
    history.push({ role:'user', content:questionText }, { role:'assistant', content:answerText })
    i++
  }
  return history.slice(-6)
}

/**
 * 第一层：SSE 流式问答。
 *
 * 用 fetch + ReadableStream 而不是 EventSource，原因有二：
 *  1. EventSource 只支持 GET，这里要 POST 带 question + history；
 *  2. 需要 AbortController 支持"停止生成"。
 *
 * 事件协议（见 ai-service/app/routers/chat_stream.py）：
 *   meta  → traceId / refused / confidence / sources / safetyTip / hint
 *   delta → text 增量
 *   done  → mode / answer / hitIds
 *   error → Java 代理在 AI 服务不可用时补发（AiClient.streamChat 的兜底）
 */
async function askStream(text, target, signal, run, writer) {
  const body = await streamResponse('/ai/chat/stream', {
    question: text,
    history: buildHistory()
  }, { signal })
  return readSse(body, payload => {
    // The old transport may already have bytes buffered when the user stops or
    // starts another request. Never let it touch the new writer or message.
    if (mounted && run === activeRequest && !signal.aborted) handleEvent(payload, target, writer)
  })
}

function handleEvent(payload, target, writer) {
  const kind = payload.event
  if (kind === 'meta') {
    // meta 先到：先把"依据来源"渲染出来，不等正文
    target.personal = target.personal || payload.personal === true
    target.sources = target.personal ? [] : normalizeKnowledgeSources(payload.sources)
    target.refused = !!payload.refused
    target.confidence = payload.confidence || 0
    target.safetyTip = payload.safetyTip || ''
    target.hint = payload.hint || ''
    target.traceId = payload.traceId || ''

    scrollAfterRender()
  } else if (kind === 'delta') {
    // 交给打字机匀速吐出，而不是直接贴上去（见 createTypewriter 的说明）
    writer.push(payload.text || '')
  } else if (kind === 'done') {
    target.personal = target.personal || payload.personal === true || ['personal','personal_unavailable'].includes(payload.mode)
    target.mode = payload.mode || ''
    if (target.personal || payload.refused) target.sources = []
    // 兜底：万一 delta 全丢了，用 done.answer 补上
    if (!target.text && !writer.pending() && payload.answer) target.text = payload.answer
    // 正文长度在这之后还会变（补齐 / 兜底文案），必须再滚一次
    scrollAfterRender()
  } else if (kind === 'error') {
    writer.clear()
    target.text = typeof payload.text === 'string' ? payload.text : ''
    target.sources = []
    target.mode = payload.mode || (payload.personal ? 'personal_unavailable' : 'unavailable')
  }
}

let activeRequest = 0
let activeTarget = null
let activeQuestion = null
let mounted = true
async function sendMessage() {
  const text = input.value.trim()
  if (!text || streaming.value) return
  if (chatQuestionError(text)) return
  input.value = ''
  const questionMsg = addMessage('user', text, { personal: looksPersonal(text) })
  scrollToBottom(true)
  const target = addMessage('ai', '', { streaming: true, personal: questionMsg.personal })
  const controller = new AbortController()
  const run = ++activeRequest
  streamAbort = controller
  streaming.value = true
  const writer = createTypewriter(target)
  currentTw = writer
  activeTarget = target
  activeQuestion = questionMsg
  let timedOut = false
  const timeout = setTimeout(() => { timedOut = true; controller.abort() }, AI_TIMEOUT)
  try {
    const result = await askStream(text, target, controller.signal, run, writer)
    if (!mounted || run !== activeRequest) return
    target.personal = target.personal || !!result.personal
    questionMsg.personal = target.personal
    if (!result.complete) {
      writer.clear()
      target.sources = []
      target.mode = result.personal || looksPersonal(text) ? 'personal_unavailable' : 'incomplete'
      target.text = target.mode === 'personal_unavailable'
        ? '暂时无法可靠获取个人数据，请在个人中心或订单页查看。'
        : '回复未完整返回，请稍后重试。'
      if (result.error?.status === 429 && !target.personal) {
        target.text = '请求过于频繁，请稍后重试。'
        healthSequence++
        aiOnline.value = null
        aiLimited.value = true
        aiReason.value = '请求受到限流，服务状态待确认'
      } else {
        healthSequence++
        aiOnline.value = false
        aiLimited.value = false
        aiReason.value = '回复中断或未完成'
      }
      // A complete public health check can restore this state; no model request is made.
      return
    }
    writer.endOfStream()
    await writer.done
    if (!mounted || run !== activeRequest) return
    target.text = result.answer || '暂未获得有效回答，请稍后重试。'
    target.mode = result.mode || 'extractive'
    target.refused = !!result.payload?.refused
    target.sources = completeKnowledgeSources(result, target.sources, {
      personal:target.personal, refused:target.refused
    })
    if (result.ok && !result.personal) {
      healthSequence++
      aiLimited.value = false
      aiOnline.value = true
      aiReason.value = ''
    } else if (target.mode === 'unavailable') {
      healthSequence++
      aiLimited.value = false
      aiOnline.value = false
      aiReason.value = '服务暂不可用'
    }
  } catch (e) {
    if (!mounted || run !== activeRequest) return
    writer.clear()
    target.sources = []
    if (e.name === 'AbortError' && !timedOut) {
      target.mode = 'stopped'
      target.text = target.text ? target.text + '\n（已停止，回答不完整）' : '已停止生成'
    } else {
      target.mode = 'unavailable'
      target.text = e.status === 429 ? '请求过于频繁，请稍后重试。'
        : e.status === 400 || e.status === 413 || e.status === 422 ? '问题格式或长度不符合要求，请调整后重试。'
        : e.status === 401 ? '登录已失效，请重新登录。'
        : e.status === 403 ? '暂时无法执行此请求，请检查账号状态。'
        : looksPersonal(text) ? '暂时无法可靠处理个人数据，请在个人中心或订单页查看。'
        : timedOut ? '回答超时，请稍后重试。' : '未能完整返回回答，请稍后重试。'
      if (e.status === 429) {
        healthSequence++
        aiLimited.value = true
        aiOnline.value = null
        aiReason.value = '请求受到限流，服务状态待确认'
      } else if (!e.status || e.status >= 500) {
        healthSequence++
        aiLimited.value = false
        aiOnline.value = false
        aiReason.value = timedOut ? '响应超时' : '连接或流式响应异常'
      }
    }
  } finally {
    clearTimeout(timeout)
    if (mounted && run === activeRequest) {
      questionMsg.personal = questionMsg.personal || target.personal
      writer.clear()
      currentTw = null
      activeTarget = null
      activeQuestion = null
      target.streaming = false
      streaming.value = false
      streamAbort = null
      scrollToBottom()
    }
  }
}

function stopStreaming() {
  if (!streaming.value || !activeTarget) return
  const target = activeTarget
  // A network abort cannot stop text already buffered in the typewriter. Invalidate
  // the run BEFORE aborting, discard unshown bytes, and settle the UI immediately.
  activeRequest++
  streamAbort?.abort()
  currentTw?.clear()
  streamAbort = null
  currentTw = null
  if (activeQuestion) activeQuestion.personal = activeQuestion.personal || target.personal
  activeTarget = null
  activeQuestion = null
  target.sources = []
  target.hint = ''
  target.safetyTip = ''
  target.refused = false
  target.mode = 'stopped'
  target.text = target.text ? target.text + '\n（已停止，回答不完整）' : '已停止生成'
  target.streaming = false
  streaming.value = false
  scrollToBottom()
}

function sendQuick(q) {
  input.value = q
  sendMessage()
}

function viewGoods() {
  emit('go-home')
}

// This panel is keyed by sessionRevision in App; it is destroyed on any account
// switch. Chats may contain private order data, so they are never persisted locally.
function clearHistory() {
  activeRequest++
  streamAbort?.abort()
  streamAbort = null
  currentTw?.clear()
  currentTw = null
  activeTarget = null
  activeQuestion = null
  streaming.value = false
  messages.value = []
  addMessage('ai', '对话已清空，有什么可以帮你的吗？')
}

function modeLabel(mode) {
  if (mode === 'personal') return '基于我的数据'
  if (mode === 'personal_unavailable') return '个人数据不可用'
  if (mode === 'api' || mode === 'llm') return 'AI 生成'
  if (mode === 'extractive') return '资料摘录'
  if (mode === 'rule') return '本地规则'
  if (mode === 'incomplete' || mode === 'unavailable') return '未完成'
  if (mode === 'stopped') return '已停止'
  return ''
}

const aiOnline = ref(null)
const aiReason = ref('')
const aiMode = ref('')
const aiLimited = ref(false)
const aiChecking = ref(false)
let healthSequence = 0
async function probeAi() {
  if (!props.visible || aiChecking.value) return
  const run = ++healthSequence
  aiChecking.value = true
  try {
    const result = await aiHealth.check()
    if (!mounted || run !== healthSequence) return
    aiOnline.value = result.state === 'ready' ? true : result.state === 'unavailable' ? false : null
    aiLimited.value = result.state === 'limited'
    aiMode.value = result.mode
    aiReason.value = result.reason
  } finally {
    aiChecking.value = false
  }
}
watch(() => props.visible, visible => { if (visible) probeAi() }, { immediate:true })

onMounted(() => {
  addMessage('ai', '你好，我是校园小助手 🎓 想找什么宝贝？也可以问我平台规则，比如“怎么退款”。')
})
onUnmounted(() => {
  mounted = false
  activeRequest++
  healthSequence++
  streamAbort?.abort()
  currentTw?.clear()
  activeTarget = null
  activeQuestion = null
  messages.value = []
})
</script>

<template>
  <div class="chat-panel">
    <div class="panel-header">
      <img class="bot-avatar" src="/images/icons/bot.svg" alt="客服">
      <div>
        <div class="bot-name">校园小助手</div>
        <div class="bot-status">
          {{ aiLimited ? "检测暂受限" : aiOnline === null ? (aiChecking ? "检测服务状态…" : "状态待确认") : aiOnline ? (aiMode === "tfidf" ? "可用 · 词项匹配检索" : aiMode === "vector" ? "可用 · 语义检索" : "AI 服务可用") : "服务暂不可用" }}
          <span class="stream-badge">SSE 流式</span>
        </div>
      </div>
      <div class="header-actions">
        <el-button size="small" text class="clear-btn" @click="clearHistory">清空</el-button>
        <span class="close-btn" title="关闭" @click="emit('close')">×</span>
      </div>
    </div>

    <!-- 只在离线时出现的一条极细状态条。历史消息里的离线提示会长期留在
     localStorage，光看那些没法判断「现在还能不能用」，所以给一个实时信号。 -->
    <div v-if="aiReason" class="ai-offline-bar" role="status">
      <span>{{ aiLimited ? '检测暂受限，并非服务离线' : aiOnline === false ? 'AI 服务未完成响应' : '服务状态待确认' }}</span>
      <el-tooltip v-if="aiReason" :content="aiReason" placement="bottom">
        <span class="ai-offline-reason">{{ aiReason }}</span>
      </el-tooltip>
      <el-button text size="small" :loading="aiChecking" @click="probeAi">重新检测</el-button>
    </div>

    <div ref="chatBodyRef" class="chat-body" @scroll.passive="onBodyScroll">
      <div v-for="(msg, idx) in messages" :key="idx" class="message" :class="msg.type">
        <img
          v-if="msg.type === 'ai'"
          class="msg-avatar"
          :class="{ 'is-thinking': msg.streaming && !msg.text }"
          src="/images/icons/bot.svg"
          alt="AI"
        >
        <div class="bubble-wrap">
          <div
            class="message-content"
            :class="{ 'is-refused': msg.refused, 'is-skippable': msg.streaming && msg.text }"
            :title="msg.streaming && msg.text ? '点击立即显示全部内容' : ''"
            @click="skipToEnd"
          >
            <!-- 等首个 delta 的「思考中」气泡。
                 为什么放气泡里而不是面板底部另起一行：首个 delta 要等 2~3 秒，
                 这段时间界面完全静止会被当成卡死；配合骨架行预留高度，
                 首字到达时下方内容不会被顶走（无布局跳动）。 -->
            <div v-if="msg.streaming && !msg.text" class="thinking-bubble">
              <div class="thinking-dots" aria-hidden="true"><span></span><span></span><span></span></div>
              <span class="thinking-text">正在检索知识库并生成回答</span>
              <div class="skeleton-lines" aria-hidden="true"><i></i><i></i><i></i></div>
            </div>

            <span v-else class="msg-text">{{ msg.text }}</span>
            <span v-if="msg.streaming && msg.text" class="caret"></span>
            <span v-if="msg.type === 'ai' && modeLabel(msg.mode)" class="mode-tag">{{ modeLabel(msg.mode) }}</span>
            <span v-if="msg.refused" class="refuse-tag">未找到依据</span>
          </div>

          <!-- 风险提示：转账/微信/面交/退款/定金场景自动追加 -->
          <!-- 风险提示不单独渲染：后端 chat_stream.py 已把 safetyTip 拼进 answer
               末尾并以 delta 推出来（与非流式 /ai/chat 保持一致），正文里就有一份。
               这里再画一个黄色框等于同一段提示显示两遍（截图抓到过），故移除。
               msg.safetyTip 仍保留在消息对象里，便于将来改成独立气泡。 -->

          <!-- 模糊引导：给可点击的追问建议。
               ⚠️ 后端已把 hint 拼进 answer 末尾（与非流式接口保持一致），所以正文里
               已经有一份；这里只在"流式中途就已渲染完整"时才有意义 —— 实际做法是
               检测正文是否已含 hint，避免同一个提示显示两遍（实测确实重复了）。 -->
          <div v-if="msg.hint && !msg.text.includes(msg.hint)" class="hint-box">💡 {{ msg.hint }}</div>

          <section v-if="msg.type === 'ai' && !msg.streaming && !msg.personal && !msg.refused && msg.sources.length"
            class="knowledge-sources" aria-label="检索参考资料">
            <div class="knowledge-heading">检索参考资料（{{ msg.sources.length }}）</div>
            <details v-for="source in msg.sources" :key="source.id" class="knowledge-source">
              <summary>{{ source.title }} · {{ source.source }}</summary>
              <p v-if="source.snippet">{{ source.snippet }}</p>
              <p class="knowledge-id">条目编号：{{ source.id }}<span v-if="source.updated"> · 更新：{{ source.updated }}</span></p>
            </details>
            <div class="knowledge-note">以上为本次检索到的知识条目，不代表逐句核验。</div>
          </section>

          <div v-if="msg.goods && msg.goods.length" class="goods-cards">
            <div v-for="g in msg.goods" :key="g.id" class="goods-card" @click="viewGoods(g)">
              <img :src="g.images?.[0]?.imageUrl" alt="宝贝">
              <div class="goods-card-title">{{ g.title }}</div>
              <div class="goods-card-price">¥{{ g.price }}</div>
              <div class="goods-card-btn">去看看</div>
            </div>
          </div>
        </div>
        <!-- @error 兜底：头像 URL 万一失效（历史脏数据、后端换成自定义图），
             自动降级，绝不给用户看裂图。 -->
        <img
          v-if="msg.type === 'user'"
          class="msg-avatar user-avatar"
          :src="myAvatar"
          alt="我"
          @error="onAvatarError"
        >
      </div>

    </div>

    <!-- 生成过程中用户往上翻历史时出现；点了才把视角拉回最新 -->
    <button v-if="showJumpBtn" class="jump-latest" @click="jumpToLatest">
      <span>回到底部</span><i>↓</i>
    </button>

    <div class="quick-row">
      <span v-for="q in quickAsks" :key="q" class="quick-chip" @click="sendQuick(q)">{{ q }}</span>
    </div>

    <div class="question-limit" :class="{ invalid: questionError }" role="status" aria-live="polite">
      <span>{{ questionError || `${questionLength} / ${MAX_CHAT_CODEPOINTS}` }}</span>
    </div>
    <div class="chat-input">
      <el-input
        v-model="input"
        :aria-invalid="Boolean(questionError)" placeholder="输入你的问题或想要的宝贝…"
        @keyup.enter="sendMessage"
      />
      <el-button v-if="streaming" type="danger" @click="stopStreaming">停止</el-button>
      <el-button v-else type="primary" :disabled="!input.trim() || Boolean(questionError)" @click="sendMessage">发送</el-button>
    </div>
  </div>
</template>

<style scoped>
.chat-panel {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: #fff;
}
.panel-header {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  border-bottom: 1px solid #f0f0f0;
  background: linear-gradient(135deg, #fff8e0, #ffffff);
}
.bot-avatar { width: 38px; height: 38px; border-radius: 50%; object-fit: cover; }
.bot-name { font-weight: bold; font-size: 15px; }
.bot-status { font-size: 12px; color: #999; display: flex; align-items: center; gap: 6px; }
.stream-badge {
  font-size: 10px;
  color: #2e7d32;
  background: #e8f5e9;
  border-radius: 8px;
  padding: 1px 6px;
}
.header-actions { margin-left: auto; display: flex; align-items: center; gap: 4px; }
.close-btn {
  width: 26px;
  height: 26px;
  line-height: 24px;
  text-align: center;
  font-size: 20px;
  color: #999;
  border-radius: 50%;
  cursor: pointer;
  user-select: none;
}
.close-btn:hover { background: #f2f2f2; color: #333; }
.ai-offline-reason {
  max-width: 320px; overflow: hidden; text-overflow: ellipsis;
  white-space: nowrap; opacity: .75; cursor: help;
}

.ai-offline-bar {
  display: flex; align-items: center; gap: 6px;
  padding: 5px 16px;
  background: #fff4d6; border-bottom: 1px solid #ffe4a3;
  font-size: 12px; color: #8a6100;
}

.chat-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px;
  background: #f7f8fa;
}
/* 「回到底部」浮动按钮：贴在消息区右下角，不随内容滚动 */
.jump-latest {
  align-self: center;
  margin: -6px 16px 4px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 12px;
  border: none;
  border-radius: 14px;
  background: #23201a;
  color: #ffd21e;
  font-size: 12px;
  cursor: pointer;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.18);
}
.jump-latest i { font-style: normal; animation: jump-hint 1.2s ease-in-out infinite; }
.jump-latest:hover { background: #35302a; }
@keyframes jump-hint {
  0%, 100% { transform: translateY(0); }
  50%      { transform: translateY(2px); }
}
.message { display: flex; gap: 10px; margin-bottom: 16px; }
.message.user { flex-direction: row-reverse; }
.msg-avatar { width: 32px; height: 32px; border-radius: 50%; object-fit: cover; flex-shrink: 0; }
.bubble-wrap { max-width: 78%; }
.message-content {
  padding: 10px 14px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid #e8e8e8;
  font-size: 14px;
  line-height: 1.6;
  word-break: break-word;
}
/* 拒答态：灰底 + 左边框，和正常回答视觉上区分开 */
.message-content.is-refused {
  background: #fafafa;
  border-left: 3px solid #bbb;
  color: #555;
}
.msg-text { white-space: pre-wrap; }
/* 流式光标 */
/* 生成中可点击「跳过」：手型 + 极淡悬停，不破坏气泡观感 */
.message-content.is-skippable { cursor: pointer; }
.message-content.is-skippable:hover { background: rgba(0, 0, 0, 0.012); }

/* ---------- 思考中：跳动点 + 骨架 + 头像呼吸 ---------- */
.thinking-bubble { padding: 2px 0; }
.thinking-dots { display: inline-flex; gap: 4px; vertical-align: middle; }
.thinking-dots span {
  width: 6px; height: 6px; border-radius: 50%;
  background: #f0b429;
  animation: dot-bounce 1.2s ease-in-out infinite;
}
.thinking-dots span:nth-child(2) { animation-delay: .15s; }
.thinking-dots span:nth-child(3) { animation-delay: .3s; }
@keyframes dot-bounce {
  0%, 60%, 100% { transform: translateY(0); opacity: .45; }
  30%           { transform: translateY(-5px); opacity: 1; }
}
.thinking-text {
  margin-left: 8px; font-size: 12px; color: #9aa4b8;
  animation: text-pulse 1.6s ease-in-out infinite;
}
@keyframes text-pulse { 0%,100% { opacity: .6; } 50% { opacity: 1; } }

.skeleton-lines { display: flex; flex-direction: column; gap: 7px; margin-top: 8px; }
.skeleton-lines i {
  height: 8px; border-radius: 4px;
  background: linear-gradient(90deg, #eef1f6 25%, #f7f9fc 50%, #eef1f6 75%);
  background-size: 200% 100%;
  animation: skeleton-shimmer 1.4s ease-in-out infinite;
}
.skeleton-lines i:nth-child(1) { width: 92%; }
.skeleton-lines i:nth-child(2) { width: 78%; }
.skeleton-lines i:nth-child(3) { width: 54%; }
@keyframes skeleton-shimmer {
  0%   { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}
.msg-avatar.is-thinking { animation: avatar-breathe 1.8s ease-in-out infinite; }
@keyframes avatar-breathe {
  0%,100% { transform: scale(1); opacity: .85; }
  50%     { transform: scale(1.08); opacity: 1; }
}
.caret {
  display: inline-block;
  width: 2px;
  height: 14px;
  background: #ffd21e;
  vertical-align: text-bottom;
  margin-left: 2px;
  animation: blink 0.9s steps(2, start) infinite;
}
@keyframes blink { 50% { opacity: 0; } }
.message.user .message-content { background: #ffd21e; color: #23201a; border: none; font-weight: 500; }
.mode-tag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  font-size: 11px;
  color: #8a6100;
  background: #fff3c2;
  border-radius: 8px;
  vertical-align: middle;
}
.refuse-tag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  font-size: 11px;
  color: #666;
  background: #eee;
  border-radius: 8px;
  vertical-align: middle;
}
.hint-box {
  margin-top: 8px;
  padding: 8px 10px;
  font-size: 12px;
  line-height: 1.6;
  color: #555;
  background: #f6f8ff;
  border: 1px solid #dde5ff;
  border-radius: 10px;
}
.knowledge-sources { margin-top: 8px; border: 1px solid #dedfe4; border-radius: 8px; padding: 8px 10px; background: #fff; color: #40444b; font-size: 12px; overflow-wrap: anywhere; }
.knowledge-heading { font-weight: 600; margin-bottom: 5px; }
.knowledge-source { border-top: 1px solid #ececf0; padding: 5px 0; }
.knowledge-source summary { cursor: pointer; color: #26466f; line-height: 1.5; }
.knowledge-source summary:focus-visible { outline: 2px solid #26466f; outline-offset: 2px; }
.knowledge-source p { margin: 4px 0; white-space: pre-wrap; }
.knowledge-id, .knowledge-note { color: #565d69; }
.goods-cards { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 10px; }
.goods-card {
  background: #fff;
  border: 1px solid #e8e8e8;
  border-radius: 10px;
  padding: 8px;
  width: 140px;
  cursor: pointer;
  transition: all 0.3s;
}
.goods-card:hover { border-color: #ffd21e; box-shadow: 0 2px 10px rgba(255, 210, 30, 0.35); }
.goods-card > img { width: 100%; height: 96px; object-fit: cover; border-radius: 6px; margin-bottom: 6px; }
.goods-card-title {
  font-size: 13px;
  font-weight: bold;
  margin-bottom: 4px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.goods-card-price { color: var(--price-color); font-size: 15px; font-weight: bold; }
.goods-card-btn {
  text-align: center;
  background: #ffd21e;
  color: #23201a;
  border-radius: 14px;
  padding: 5px 0;
  margin-top: 6px;
  font-size: 12px;
  font-weight: 600;
}
.quick-row {
  display: flex;
  gap: 8px;
  padding: 10px 16px 0;
  flex-wrap: wrap;
}
.quick-chip {
  font-size: 12px;
  color: #8a6100;
  background: #fff3c2;
  border-radius: 12px;
  padding: 4px 12px;
  cursor: pointer;
}
.quick-chip:hover { background: #ffe89a; }
.question-limit { padding: 0 12px 3px; font-size: 12px; text-align: right; color: #565d69; }
.question-limit.invalid { color: #a63a2d; }
.chat-input {
  display: flex;
  gap: 10px;
  padding: 12px 16px 14px;
}
</style>
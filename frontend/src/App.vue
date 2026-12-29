<script setup>
import { ref, watch, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import ChatPanel from './components/ChatPanel.vue'
import { avatarUrl } from './avatars'
import { currentUser, sessionChecking, sessionRevision, logoutSession } from './session'
import { protectedRedirect } from './router'

const route = useRoute()
const router = useRouter()

const navs = [
  { path: '/', label: '首页' },
  { path: '/wanted', label: '求购' },
  { path: '/messages', label: '消息' },
  { path: '/publish', label: '发布商品' },
  { path: '/orders', label: '我的订单' },
  { path: '/user', label: '个人中心' }
]

// 当前用户来自共享会话对象：个人中心改昵称/换头像后，这里（含右上角头像）会立刻跟着变
const user = currentUser

// B4：管理端入口只对 role=admin 的账号显示
const visibleNavs = computed(() => (user.value?.role === 'admin'
  ? [...navs, { path: '/admin', label: '管理端' }]
  : navs))

// A cross-tab login/logout must hide private views immediately, not just on navigation.
watch([currentUser, sessionChecking], ([next, checking]) => {
  if (checking) return
  const redirect = protectedRedirect(route, next)
  if (redirect) router.replace(redirect)
}, { flush: 'post' })

// 悬浮智能客服：纯自控面板，不依赖任何 UI 库组件
const chatVisible = ref(false)
const fabTipVisible = ref(true)
try { fabTipVisible.value = !localStorage.getItem('fabTipClosed') } catch { /* Optional preference only. */ }

// 移动端隐藏悬浮客服按钮的页面。
// 「消息」页本身就是一个聊天窗，底部还有输入框和发送按钮 ——
// 悬浮按钮固定在右下角时正好压住「发送」，实测点不到（375px 屏）。
const hideFabOnMobile = computed(() => route.path.startsWith('/messages'))

function toggleChat() {
  chatVisible.value = !chatVisible.value
  if (chatVisible.value) {
    fabTipVisible.value = false
    try { localStorage.setItem('fabTipClosed', '1') } catch { /* Optional preference only. */ }
  }
}

// Chat is below modal overlays; do not intercept document-level pointer events.
watch(sessionRevision, () => { chatVisible.value = false })

function onGoHome() {
  chatVisible.value = false
  router.push('/')
}

// 退出登录先二次确认，避免误点直接把登录态清了
async function onLogout() {
  chatVisible.value = false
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
</script>

<template>
  <div class="layout">
    <header class="app-header">
      <div class="header-inner">
        <div class="logo" @click="router.push('/')">
          <!-- 品牌 logo（书 + 双向箭头）：public/images/logo.png，原图白底已抠成透明 -->
          <img class="logo-mark" src="/images/logo.png" alt="校园二手交易平台">
          <span class="logo-text">校园二手交易平台</span>
        </div>

        <nav class="nav-links">
          <router-link v-for="n in visibleNavs" :key="n.path" :to="n.path" class="nav-item"
            :class="{ 'is-active': route.path === n.path }">
            {{ n.label }}
          </router-link>
        </nav>

        <div class="user-area">
          <template v-if="user">
            <!-- 选过头像就显示头像，没选过 el-avatar 会自动回退到下面的昵称首字 -->
            <el-avatar :size="32" class="avatar" :src="avatarUrl(user)">
              {{ user.username?.charAt(0) }}
            </el-avatar>
            <span class="username">{{ user.username }}</span>
            <el-button link @click="onLogout">退出</el-button>
          </template>
          <el-button v-else type="primary" round @click="router.push('/login')">登录 / 注册</el-button>
        </div>
      </div>
    </header>

    <main class="main">
      <router-view v-if="!sessionChecking || !!user || !route.meta.requiresAuth" :key="sessionRevision" />
      <el-skeleton v-else :rows="3" animated />
    </main>

    <!-- 悬浮智能客服：传送到 body，彻底脱离页面布局与层叠上下文影响 -->
    <Teleport to="body">
      <button v-if="!user?.mustChangePassword && (!sessionChecking || !!user)" @click="toggleChat" class="chat-fab" :class="{ 'hide-on-mobile': hideFabOnMobile }" type="button" data-version="v3" title="智能客服 (v3)">
        <img class="chat-fab-icon" src="/images/icons/bot.svg" alt="智能客服" />
        <transition name="fade">
          <span v-if="fabTipVisible" class="fab-tip">有问题？问一问</span>
        </transition>
      </button>

      <transition name="slide">
        <div v-show="chatVisible" class="chat-widget">
          <ChatPanel v-if="!user?.mustChangePassword && (!sessionChecking || !!user)" :key="sessionRevision" @close="chatVisible = false" @go-home="onGoHome" />
        </div>
      </transition>
    </Teleport>
  </div>
</template>

<style scoped>
.layout { min-height: 100vh; }

/* ===== 顶部导航：三段式，留足呼吸感 ===== */
.header-inner {
  max-width: 1200px;
  margin: 0 auto;
  height: 68px;
  padding: 0 24px;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 32px;
}
.logo {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  flex-shrink: 0;
}
/* 品牌 logo：素材已抠成透明底，直接贴在白色头部上，不用外框 */
.logo-mark {
  height: 30px;
  width: auto;
  display: block;
}
.logo-text {
  font-size: 17px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--ink-primary);
  white-space: nowrap;
}

.nav-links {
  display: flex;
  align-items: center;
  gap: 26px;
  flex: 1;
  justify-content: center;
}

.user-area {
  display: flex;
  align-items: center;
  gap: 10px;
  white-space: nowrap;
  flex-shrink: 0;
}
.avatar {
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-size: 14px;
  font-weight: 600;
}
.username { font-size: 14px; color: var(--ink-primary); }

.main {
  max-width: 1200px;
  margin: 0 auto;
  width: 100%;
  padding: 28px 24px 80px;
  box-sizing: border-box;
}

/* ===== 悬浮客服按钮（右侧垂直居中，避开底部任务栏遮挡区） ===== */
.chat-fab {
  position: fixed;
  right: 24px;
  top: calc(50% - 30px);
  width: 60px;
  height: 60px;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: var(--ink-primary);
  box-shadow: var(--shadow-float);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1500;
  transition: transform 140ms var(--ease-press), box-shadow 200ms ease;
  outline: none;
}
.chat-fab:hover {
  transform: translateY(-2px);
  box-shadow: 0 16px 40px rgba(0, 0, 0, 0.22);
}
.chat-fab:active { transform: scale(0.96); }

/* ===== 智能客服面板（悬浮气泡，位于按钮左侧并垂直居中） ===== */
.chat-widget {
  position: fixed;
  right: 100px;
  top: 50%;
  transform: translateY(-50%);
  width: 380px;
  height: min(560px, calc(100vh - 40px));
  max-width: calc(100vw - 32px);
  background: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(18px);
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-modal);
  box-shadow: var(--shadow-modal);
  overflow: hidden;
  z-index: 1500;
  display: flex;
  flex-direction: column;
}
.chat-fab img { width: 40px; height: 40px; border-radius: 50%; object-fit: cover; }
.fab-tip {
  position: absolute;
  right: 70px;
  top: 50%;
  transform: translateY(-50%);
  background: var(--ink-primary);
  color: #ffffff;
  font-size: 13px;
  padding: 6px 14px;
  border-radius: var(--radius-pill);
  white-space: nowrap;
}
.fab-tip::after {
  content: '';
  position: absolute;
  right: -5px;
  top: 50%;
  transform: translateY(-50%);
  border-left: 6px solid var(--ink-primary);
  border-top: 5px solid transparent;
  border-bottom: 5px solid transparent;
}

/* ============================================================
   移动端适配（≤768px）
   桌面是「一行三段式」：logo | 导航 | 用户区。
   手机上这一行放不下 6~7 个入口（实测 375px 屏溢出约 180px），
   所以改成两行：第一行 logo + 用户区，第二行导航（横向可滚动）。
   选择横向滚动而不是换行堆叠，是因为入口数量会随角色变化（管理员多一个「管理端」），
   换行会让头部高度不稳定，还会把首屏内容顶下去。
   ============================================================ */
@media (max-width: 768px) {
  .header-inner {
    height: auto;
    padding: 10px 14px 0;
    gap: 8px;
    flex-wrap: wrap;
  }

  /* 品牌区：手机上只留 logo 图形 + 主标题 */
  .logo { gap: 8px; }
  .logo-mark { height: 26px; }
  .logo-text { font-size: 15px; }

  /* 用户区：只留头像和退出，昵称省掉（点头像进个人中心能看到） */
  .user-area { gap: 6px; }
  .username { display: none; }
  .user-area :deep(.el-button) { padding: 4px 2px; }

  /* 导航：第二行整行铺开、横向滚动，不换行 */
  .nav-links {
    flex: 1 1 100%;
    order: 3;
    justify-content: flex-start;
    gap: 18px;
    overflow-x: auto;
    overflow-y: hidden;
    -webkit-overflow-scrolling: touch;
    /* 隐藏滚动条：iOS 上惯性滚动仍然可用，只是不显示那条灰线 */
    scrollbar-width: none;
  }
  .nav-links::-webkit-scrollbar { display: none; }

  .nav-item {
    flex: 0 0 auto;      /* 关键：不压缩，否则 7 个入口会被挤成竖排文字 */
  }

  /* 主内容区：左右留白收到 14px，底部留出悬浮客服按钮的高度，
     否则最后一张卡片会被按钮压住点不到 */
  .main {
    padding: 16px 14px calc(88px + env(safe-area-inset-bottom, 0px));
  }

  /* 「消息」页底部有输入框和发送按钮，悬浮按钮会正好压住「发送」（实测点不到） */
  .chat-fab.hide-on-mobile { display: none; }

  /* 手机上 380px 宽的浮窗在 375px 屏上只剩边角，直接铺满 */
  .chat-widget {
    inset: 0;
    right: 0;
    top: 0;
    transform: none;
    width: 100%;
    height: 100%;
    max-width: none;
    border-radius: 0;
    border: none;
    padding-top: env(safe-area-inset-top, 0px);
    padding-bottom: env(safe-area-inset-bottom, 0px);
    box-sizing: border-box;
  }
}

@media (max-width: 480px) {
  .logo-text { font-size: 14px; }
  .logo-mark { height: 24px; }
  .nav-links { gap: 14px; }
  .main { padding: 14px 12px calc(84px + env(safe-area-inset-bottom, 0px)); }
}
</style>

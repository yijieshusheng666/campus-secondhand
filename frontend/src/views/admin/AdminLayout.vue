<script setup>
/**
 * 管理端外壳：左侧导航 + 子路由出口。
 *
 * <p>为什么用嵌套路由而不是单页切换：管理台每个模块都要能被直接链接
 * （/admin/goods、/admin/kb），运营同学可以直接把某个页甩给同事，
 * 也方便答辩时精准跳到某一屏。技能库 UX 指南「Navigation Patterns」把
 * Deep linking 列为必做项。</p>
 *
 * <p>全局路由守卫与此处的显示逻辑用于用户体验；权限安全边界始终是服务端校验。</p>
 */
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useCurrentUser } from '../../composables/useCurrentUser'

const router = useRouter()
const route = useRoute()
const user = useCurrentUser()

const allowed = computed(() => user.value?.role === 'admin')

const MENU = [
  { path: '/admin/overview', label: '平台概览' },
  { path: '/admin/goods', label: '商品管理' },
  { path: '/admin/categories', label: '分类管理' },
  { path: '/admin/orders', label: '订单管理' },
  { path: '/admin/users', label: '用户管理' },
  { path: '/admin/disputes', label: '纠纷仲裁' },
  { path: '/admin/kb', label: '知识库运营' }
]

const current = computed(() => route.path)
const title = computed(() => MENU.find(m => current.value.startsWith(m.path))?.label || '管理端')
</script>
<template>
  <div class="admin-shell">
    <div v-if="!allowed" class="deny">
      <el-empty description="该页面仅平台管理员可见">
        <el-button type="primary" @click="router.push('/')">回首页</el-button>
      </el-empty>
    </div>

    <template v-else>
      <aside class="side">
        <nav class="side-nav">
          <RouterLink
            v-for="m in MENU" :key="m.path" :to="m.path" class="side-item"
            :class="{ active: current.startsWith(m.path) }"
          >
            <span>{{ m.label }}</span>
          </RouterLink>
        </nav>
      </aside>

      <main class="content">
        <header class="topbar">
          <h1 class="topbar-title">{{ title }}</h1>
          <div class="grow" />
          <el-button @click="router.push('/')">回前台</el-button>
        </header>
        <div class="body">
          <RouterView />
        </div>
      </main>
    </template>
  </div>
</template>

<style scoped>
.admin-shell {
  display: flex;
  gap: 28px;
  align-items: flex-start;
}
.deny { flex: 1; display: flex; align-items: center; justify-content: center; padding: 60px 0; }

.side {
  width: 190px;
  flex-shrink: 0;
  position: sticky;
  top: 96px;
}
.side-nav { display: flex; flex-direction: column; gap: 2px; }
.side-item {
  display: flex;
  align-items: center;
  padding: 10px 14px;
  border-radius: 12px;
  font-size: 14px;
  color: var(--ink-secondary);
  text-decoration: none;
  transition: background-color 180ms ease, color 180ms ease;
  min-height: 42px;
}
.side-item:hover { background: var(--bg-surface); color: var(--ink-primary); }
.side-item.active {
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-weight: 600;
}
.side-item:focus-visible { outline: 2px solid var(--ink-primary); outline-offset: -2px; }

.content { flex: 1; min-width: 0; }
.topbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}
.topbar-title {
  margin: 0;
  font-size: 26px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--ink-primary);
}
.grow { flex: 1; }

@media (max-width: 768px) {
  .admin-shell { flex-direction: column; gap: 12px; }
  .side { width: 100%; position: static; }

  /* ⚠️ 竖排后 .content 在交叉轴上是 auto 尺寸（fit-content），el-table 的 min-width: 680px
     会把它撑到比屏幕还宽（实测 944px）、整页跟着横向滚。钉死宽度，
     让 .table-wrap 自己在内部横向滚动 —— 这正是 mobile.css 那段注释要的「页面整体不跟着滚」。 */
  .content { width: 100%; }

  .side-nav { flex-direction: row; gap: 4px; overflow-x: auto; scrollbar-width: none; }
  .side-nav::-webkit-scrollbar { display: none; }

  /* ⚠️ 这两行是必须的：侧边栏从竖排改成横排后，每个 item 仍是 flex 容器，
     没有 nowrap 时「平台概览」会被压成一列一个字（实测 375px 屏上就是竖排的）。
     flex: 0 0 auto 保证不被压缩，多出来的宽度交给 .side-nav 的横向滚动。 */
  .side-item { flex: 0 0 auto; white-space: nowrap; padding: 8px 12px; min-height: 36px; font-size: 13px; }

  .topbar { margin-bottom: 14px; }
  .topbar-title { font-size: 21px; }
}

@media (max-width: 480px) {
  .side-item { padding: 7px 10px; font-size: 12.5px; }
}
</style>

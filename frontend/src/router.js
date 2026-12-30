import { createRouter, createWebHistory } from 'vue-router'
import { sessionReady, refreshSession, sessionStatus } from './session.js'
import { routeRedirect } from './utils/sessionPolicy.js'

const privateRoute = { requiresAuth: true }
const routes = [
  { path: '/', component: () => import('./views/Home.vue') },
  { path: '/login', component: () => import('./views/Login.vue') },
  { path: '/change-password', component: () => import('./views/ChangePassword.vue'), meta: privateRoute },
  { path: '/messages', component: () => import('./views/Messages.vue'), meta: privateRoute },
  { path: '/publish', component: () => import('./views/Publish.vue'), meta: privateRoute },
  { path: '/wanted', component: () => import('./views/Wanted.vue'), meta: privateRoute },
  { path: '/wanted/square', component: () => import('./views/WantedSquare.vue') },
  { path: '/orders', component: () => import('./views/Orders.vue'), meta: privateRoute },
  { path: '/user', component: () => import('./views/User.vue'), meta: privateRoute },
  { path: '/forbidden', component: () => import('./views/NotFound.vue'), props: { forbidden: true } },
  {
    path: '/admin',
    component: () => import('./views/admin/AdminLayout.vue'),
    meta: { requiresAuth: true, adminOnly: true },
    children: [
      { path: '', redirect: '/admin/overview' },
      { path: 'overview', component: () => import('./views/admin/Overview.vue') },
      { path: 'goods', component: () => import('./views/admin/GoodsManage.vue') },
      { path: 'categories', component: () => import('./views/admin/CategoriesManage.vue') },
      { path: 'orders', component: () => import('./views/admin/OrdersManage.vue') },
      { path: 'users', component: () => import('./views/admin/UsersManage.vue') },
      { path: 'disputes', component: () => import('./views/admin/Disputes.vue') },
      { path: 'kb', component: () => import('./views/admin/KbConsole.vue') }
    ]
  },
  { path: '/:pathMatch(.*)*', component: () => import('./views/NotFound.vue') }
]

const router = createRouter({ history: createWebHistory(), routes })

export function protectedRedirect(route, user, status = sessionStatus.value) {
  return routeRedirect({ ...route.meta, path: route.path, fullPath: route.fullPath }, user, status)
}
router.beforeEach(async to => {
  const user = to.meta.adminOnly ? await refreshSession({ force: true }) : await sessionReady()
  return protectedRedirect(to, user) || true
})
export default router

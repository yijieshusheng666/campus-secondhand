import test from 'node:test'
import assert from 'node:assert/strict'
import { publicUser, profilePatch, safeReturnPath, routeRedirect, validStrongPassword } from '../src/utils/sessionPolicy.js'
import { friendlyError, isUnsafeMethod } from '../src/utils/httpPolicy.js'
import { escrowLabel } from '../src/constants/order.js'

test('profile patch cannot promote a role, change identity or inject a token', () => {
  assert.deepEqual(profilePatch({ id: 2, role: 'admin', token: 'x', mustChangePassword: false, username: '新名字', avatar:'avatar-1' }),
    { username: '新名字', avatar: 'avatar-1' })
  assert.equal(publicUser({ id: 2, password:'bad', token:'bad', role:'user' }).token, undefined)
  assert.equal(publicUser({ id:'oops' }), null)
})
test('route guard rejects absent, demoted and forced-change users', () => {
  const admin = { requiresAuth:true, adminOnly:true, path:'/admin/users', fullPath:'/admin/users' }
  assert.equal(routeRedirect(admin, null).path, '/login')
  assert.equal(routeRedirect(admin, { id:1, role:'user' }).path, '/forbidden')
  assert.equal(routeRedirect(admin, { id:1, role:'admin', mustChangePassword:true }).path, '/change-password')
  assert.equal(routeRedirect(admin, { id:1, role:'admin' }), null)
  assert.equal(routeRedirect({ path:'/' }, null), null)
})
test('redirect only to a safe local path', () => {
  for (const bad of ['https://untrusted.example', '//evil.example', '/\\evil.example', '/%2Fexample', '/%5Cexample', '/login', '/change-password', '/%00']) {
    assert.equal(safeReturnPath(bad), '/', bad)
  }
  assert.equal(safeReturnPath('/messages?goodsId=1&peerId=3'), '/messages?goodsId=1&peerId=3')
})
test('password checks preserve exact characters and byte limit', () => {
  assert.equal(validStrongPassword('Short1'), false)
  assert.equal(validStrongPassword('OnlyLettersLong'), false)
  assert.equal(validStrongPassword('TestAccount2026#'), true)
  assert.equal(validStrongPassword('字'.repeat(30) + 'a1'), false)
})
test('safe errors never expose backend failures and classify csrf methods', () => {
  assert.equal(friendlyError(500, { message:'java.lang.Exception at localhost:3306' }), '服务暂时不可用，请稍后重试')
  assert.equal(friendlyError(400, { message:'java.lang.Exception 数据库 localhost' }, '失败'), '失败')
  assert.equal(friendlyError(429, { message: 'secret' }), '操作过于频繁，请稍后重试')
  assert.equal(friendlyError(403, {code:'PASSWORD_CHANGE_REQUIRED'}), '请先修改初始密码')
  assert.equal(friendlyError(409, {message:'商品状态已变化'}), '商品状态已变化')
  assert.equal(isUnsafeMethod('get'), false)
  assert.equal(isUnsafeMethod('post'), true)
})
test('legacy escrow statuses are explicitly simulation labels', () => {
  assert.equal(escrowLabel('平台托管'), '模拟托管')
  assert.equal(escrowLabel('已放款'), '模拟放款')
})


test('temporary unknown or unavailable session keeps intended private route for gated recovery', () => {
  const route = { requiresAuth: true, adminOnly: true, path: '/admin/overview', fullPath: '/admin/overview' }
  assert.equal(routeRedirect(route, null, 'unavailable'), null)
  assert.equal(routeRedirect(route, null, 'unknown'), null)
  assert.deepEqual(routeRedirect(route, null, 'anonymous'), { path: '/login', query: { redirect: '/admin/overview' } })
})

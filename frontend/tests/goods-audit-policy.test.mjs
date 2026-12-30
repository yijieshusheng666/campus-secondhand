import test from 'node:test'
import assert from 'node:assert/strict'
import { goodsAuditBlockReason } from '../src/utils/goodsAuditPolicy.js'

test('review denies own goods, permits a different authenticated admin', () => {
  const pending = { userId: 1, status: '待审核' }
  assert.match(goodsAuditBlockReason({ id: 1, role: 'admin' }, pending), /需其他管理员审核/)
  assert.equal(goodsAuditBlockReason({ id: 2, role: 'admin' }, pending), '')
})
test('review fails closed without authoritative principal or seller', () => {
  const pending = { userId: 1, status: '待审核' }
  for (const user of [null, { id: 2, role: 'user' }, { id: 2, role: 'admin', mustChangePassword: true },
    { id: '2', role: 'admin' }, { id: 0, role: 'admin' }]) {
    assert.notEqual(goodsAuditBlockReason(user, pending), '')
  }
  assert.notEqual(goodsAuditBlockReason({ id: 2, role: 'admin' }, { status: '待审核' }), '')
  assert.notEqual(goodsAuditBlockReason({ id: 2, role: 'admin' }, { ...pending, status: '在售' }), '')
})

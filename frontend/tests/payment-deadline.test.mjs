import test from 'node:test'
import assert from 'node:assert/strict'
import { snapshotPaymentDeadline, paymentSecondsLeft, paymentCountdown } from '../src/utils/paymentDeadline.js'

test('pending countdown follows server duration and monotonic elapsed time, not wall clock', () => {
  const snapshot = snapshotPaymentDeadline({ status: '待付款', expiresAt: '2026-12-30T00:00:00', paymentRemainingSeconds: 65 }, 100)
  assert.equal(paymentSecondsLeft(snapshot, 100), 65)
  assert.equal(paymentSecondsLeft(snapshot, 1100), 64)
  assert.equal(paymentCountdown(paymentSecondsLeft(snapshot, 5100)), '1:00')
  assert.equal(paymentSecondsLeft(snapshot, 65100), 0)
  assert.equal(paymentSecondsLeft(snapshot, 70000), 0)
  assert.equal(paymentSecondsLeft(snapshot, 0), 65)
})

test('terminal and malformed server data cannot fabricate pending countdowns', () => {
  for (const status of ['待发货', '已取消', '已完成', '仲裁中']) {
    assert.equal(snapshotPaymentDeadline({ status, paymentRemainingSeconds: 65 }, 100), null)
  }
  for (const value of [null, undefined, NaN, -1, 'invalid']) {
    assert.equal(snapshotPaymentDeadline({ status: '待付款', paymentRemainingSeconds: value }, 100), null)
  }
  assert.equal(paymentSecondsLeft(null, 0), null)
  assert.equal(paymentCountdown(null), '')
})

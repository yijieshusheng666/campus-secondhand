import test from 'node:test'
import assert from 'node:assert/strict'
import { formatBudget } from '../src/utils/format.js'
import { goodsImageUrls, purchaseIntent } from '../src/utils/goodsIntent.js'
import { MAX_IMAGE_BYTES, validateGoodsImages } from '../src/utils/goodsUploads.js'
import { imgFallback, IMG_PLACEHOLDER } from '../src/directives/imgFallback.js'
import { safeReturnPath } from '../src/utils/sessionPolicy.js'

test('budget treats numeric and textual zero as free-only, null as unlimited', () => {
  assert.equal(formatBudget(0), '¥0')
  assert.equal(formatBudget('0.00'), '¥0.00')
  assert.equal(formatBudget(123.45), '¥123.45')
  assert.equal(formatBudget(null), '不限')
  assert.equal(formatBudget(undefined), '不限')
})

test('return intent carries a validated goods ID and a non-mutating action only', () => {
  assert.deepEqual(purchaseIntent(7, 'buy'), { goodsId: '7', action: 'buy' })
  assert.deepEqual(purchaseIntent('7', 'contact'), { goodsId: '7', action: 'contact' })
  for (const id of ['7/8', '0', '1e3', ['7'], '9007199254740992', null, undefined]) {
    assert.equal(purchaseIntent(id, 'buy'), null)
  }
  for (const action of ['pay', 'submit', 'delete', ['buy'], '', null]) {
    assert.equal(purchaseIntent(7, action), null)
  }
  assert.equal(safeReturnPath('/?goodsId=7&action=buy'), '/?goodsId=7&action=buy')
  assert.equal(safeReturnPath('//evil.invalid'), '/')
})

test('gallery presents all actual images in persisted order and handles absent images', () => {
  assert.deepEqual(goodsImageUrls({ images: [{ imageUrl: '/a.png' }, null, {}, { imageUrl: '' }, { imageUrl: '/b.png' }] }), ['/a.png', '/b.png'])
  for (const goods of [null, {}, { images: [] }, { images: 'malformed' }]) {
    assert.deepEqual(goodsImageUrls(goods), [])
  }
})

const file = (type, size) => ({ raw: { type, size } })
test('multiple image validation preserves good neighbours and enforces count and byte limits', () => {
  const a = file('image/png', MAX_IMAGE_BYTES)
  const b = file('image/jpeg', 4 * 1024 * 1024)
  const bad = file('text/plain', 1)
  const empty = file('image/gif', 0)
  const huge = file('image/png', MAX_IMAGE_BYTES + 1)
  const overflow = file('image/png', 1024 * 1024)
  const small = file('image/gif', 512 * 1024)
  const inputs = [a,b,bad,empty,huge,overflow,small]
  assert.deepEqual(validateGoodsImages(inputs), { accepted: [a,b,small], rejected: [bad,empty,huge,overflow] })
  const seven = Array.from({ length: 7 }, () => file('image/png', 1))
  assert.deepEqual(validateGoodsImages(seven), { accepted: seven.slice(0, 6), rejected: seven.slice(6) })
})

function fakeImage(src = null) {
  const classes = new Set()
  const el = new EventTarget()
  el.getAttribute = () => el.src
  el.src = src
  el.complete = !src
  el.naturalWidth = 0
  el.classList = { add: c => classes.add(c), remove: c => classes.delete(c), contains: c => classes.has(c) }
  return el
}

test('fallback immediately handles absent source, repeated failures, successful change and cleanup', () => {
  const el = fakeImage()
  imgFallback.mounted(el, {})
  assert.equal(el.src, IMG_PLACEHOLDER)
  assert.ok(el.classList.contains('img-fallback'))
  for (const failed of ['/bad1.png','/bad2.png']) {
    el.src = failed
    el.complete = false
    imgFallback.updated(el, {})
    assert.ok(!el.classList.contains('img-fallback'))
    el.dispatchEvent(new Event('error'))
    assert.equal(el.src, IMG_PLACEHOLDER)
  }
  el.src = '/good.png'
  el.complete = true
  el.naturalWidth = 100
  imgFallback.updated(el, {})
  assert.equal(el.src, '/good.png')
  assert.ok(!el.classList.contains('img-fallback'))
  imgFallback.unmounted(el)
  el.dispatchEvent(new Event('error'))
  assert.equal(el.src, '/good.png')
})

import { aiSearchAvailable, noteAiSearchRateLimit, retryAfterMs } from '../src/utils/aiSearchBackoff.js'

test('AI search cooldown honours delta-seconds and HTTP date without shortening an active cooldown', () => {
  const now = Date.UTC(2026, 11, 30, 10, 0)
  assert.equal(retryAfterMs(undefined, now), 60_000)
  assert.equal(retryAfterMs('1', now), 60_000)
  assert.equal(retryAfterMs('120', now), 120_000)
  assert.equal(retryAfterMs(new Date(now + 150_000).toUTCString(), now), 150_000)
  assert.equal(retryAfterMs(new Date(now - 1000).toUTCString(), now), 60_000)
  assert.ok(aiSearchAvailable(now))
  noteAiSearchRateLimit('120', now)
  assert.ok(!aiSearchAvailable(now + 119_999))
  noteAiSearchRateLimit('1', now + 1000)
  assert.ok(!aiSearchAvailable(now + 119_999))
  assert.ok(aiSearchAvailable(now + 120_000))
})

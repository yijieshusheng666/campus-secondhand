import test from 'node:test'
import assert from 'node:assert/strict'
import { formatBudget } from '../src/utils/format.js'
import { goodsImageUrls, purchaseIntent } from '../src/utils/goodsIntent.js'
import { MAX_IMAGE_BYTES, MAX_TOTAL_BYTES, DEFAULT_IMAGE_POLICY, goodsUploadLimitsText, normalizeGoodsImagePolicy, validateGoodsImages } from '../src/utils/goodsUploads.js'
import { requestFailureMessage } from '../src/utils/httpPolicy.js'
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
  const small = file('image/gif', 1)
  const inputs = [a,b,bad,empty,huge,overflow,small]
  assert.equal(MAX_TOTAL_BYTES, 9 * 1024 * 1024)
  assert.deepEqual(validateGoodsImages(inputs), { accepted: [a,b], rejected: [bad,empty,huge,overflow,small] })
  const plusOne = file('image/jpeg', 4 * 1024 * 1024 + 1)
  assert.deepEqual(validateGoodsImages([a,plusOne]), { accepted: [a], rejected: [plusOne] })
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


test('server image policy can tighten limits without relaxing safe browser transport caps', () => {
  assert.equal(normalizeGoodsImagePolicy(null), DEFAULT_IMAGE_POLICY)
  assert.equal(normalizeGoodsImagePolicy({ maxImageCount: -1 }), DEFAULT_IMAGE_POLICY)
  const stricter = normalizeGoodsImagePolicy({
    maxImageCount: 2, maxImageBytes: 2 * 1024 * 1024, maxTotalBytes: 3 * 1024 * 1024,
    allowedMimeTypes: ['image/png', 'image/svg+xml']
  })
  const p = file('image/png', 2 * 1024 * 1024)
  const gif = file('image/gif', 1)
  const exceeds = file('image/png', 1024 * 1024 + 1)
  assert.deepEqual(validateGoodsImages([p,gif,exceeds], stricter), { accepted: [p], rejected: [gif,exceeds] })
  assert.match(goodsUploadLimitsText(stricter), /最多2张.*2 MiB.*3 MiB/)
  assert.match(goodsUploadLimitsText(), /5 MiB.*9 MiB/)
  const unsafe = normalizeGoodsImagePolicy({ maxImageCount: 99, maxImageBytes: 99 * 1024 * 1024,
    maxTotalBytes: 99 * 1024 * 1024, allowedMimeTypes: ['image/png', 'text/plain'] })
  assert.equal(unsafe.maxImageCount, 6)
  assert.equal(unsafe.maxImageBytes, MAX_IMAGE_BYTES)
  assert.equal(unsafe.maxTotalBytes, MAX_TOTAL_BYTES)
  assert.deepEqual(unsafe.allowedMimeTypes, ['image/png'])
})

test('publish owns one structured error: business or transport, never both', () => {
  const fallback = '发布失败，请稍后重试'
  assert.equal(requestFailureMessage({ response: { status: 400, data: { message: '不是有效图片' } } }, fallback), '不是有效图片')
  assert.equal(requestFailureMessage({ response: { status: 400, data: '<html>bad request</html>' } }, fallback), fallback)
  assert.equal(requestFailureMessage({ response: { status: 413, data: '<html>large</html>' } }, fallback), '上传内容过大，请减少内容后重试')
  assert.equal(requestFailureMessage({ response: { status: 503, data: { message: 'upstream' } } }, fallback), '服务暂时不可用，请稍后重试')
  assert.equal(requestFailureMessage({ code: 'ERR_NETWORK', request: {} }, fallback), '网络连接失败，请检查网络后重试')
  assert.equal(requestFailureMessage({ code: 'ECONNABORTED', request: {} }, fallback), '请求超时，请稍后重试')
  assert.equal(requestFailureMessage({ code: 'ERR_CANCELED' }, fallback), null)
  assert.equal(requestFailureMessage(new Error('private internal error'), fallback), fallback)
})

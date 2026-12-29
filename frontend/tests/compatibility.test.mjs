import test from 'node:test'
import assert from 'node:assert/strict'
import { getPages } from '../src/utils/pages.js'
import { isRouteId } from '../src/utils/sessionPolicy.js'

test('contact seller accepts numeric query IDs and rejects ambiguous or unsafe values', () => {
  for (const id of ['1', '31', '246810', '9007199254740991']) assert.ok(isRouteId(id))
  for (const id of [null, undefined, ['1'], '0', '-1', '1e3', '1/2', '9007199254740992']) {
    assert.equal(isRouteId(id), false)
  }
})

const rows = Array.from({ length: 100 }, (_, id) => ({ id }))

test('plain list keeps filters when fetching later pages', async () => {
  const calls = []
  const client = { async get(url, { params }) {
    calls.push(params)
    return { data: params.page === 1 ? rows : [{ id: 100 }] }
  } }
  const { data } = await getPages(client, '/orders', { params: { role: 'buyer' } })
  assert.deepEqual(calls, [{ role: 'buyer', page: 1, size: 100 }, { role: 'buyer', page: 2, size: 100 }])
  assert.deepEqual(data, [...rows, { id: 100 }])
})

test('reviews combine received and sent independently and preserve credit', async () => {
  const client = { async get(url, { params }) {
    return { data: params.page === 1
      ? { credit: { creditScore: 80 }, data: [{ id: 5 }], sent: rows }
      : { data: [], sent: [{ id: 101 }] } }
  } }
  const { data } = await getPages(client, '/reviews', { fields: ['data', 'sent'] })
  assert.equal(data.credit.creditScore, 80)
  assert.deepEqual(data.data, [{ id: 5 }])
  assert.deepEqual(data.sent, [...rows, { id: 101 }])
})

test('offset pagination starts at zero and stops after an empty batch', async () => {
  const calls = []
  const client = { async get(url, { params }) {
    calls.push(params)
    return { data: { data: params.offset === 0 ? rows : [] } }
  } }
  const { data } = await getPages(client, '/wanted/open', { offset: true })
  assert.deepEqual(calls, [{ limit: 100, offset: 0 }, { limit: 100, offset: 100 }])
  assert.deepEqual(data.data, rows)
})

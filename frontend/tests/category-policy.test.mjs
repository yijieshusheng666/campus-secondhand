import test from 'node:test'
import assert from 'node:assert/strict'
import { categoryPayload, categoryTextLength, nextCategorySort } from '../src/utils/categoryPolicy.js'

test('category maximum counts Unicode scalars, not UTF-16; compound emoji stay whole', () => {
  const name='𠮷'.repeat(20), emoji='📦'.repeat(8)
  assert.equal(categoryTextLength(name),20)
  assert.equal(categoryTextLength(emoji),8)
  assert.deepEqual(categoryPayload({name,emoji,sortOrder:999}).payload,{name,emoji,sortOrder:999})
  assert.equal(categoryPayload({name:'图书',emoji:'👨‍👩‍👧‍👦',sortOrder:0}).payload.emoji,'👨‍👩‍👧‍👦')
})
test('category rejects invalid names, icons, unsafe scalars and ordering without coercion', () => {
  for(const form of [{name:''},{name:'甲'.repeat(21)},{name:'甲\u0000乙'}, {name:42},
    {name:'图书',emoji:'x'.repeat(21)},{name:'图书',emoji:'📦'.repeat(9)},{name:'图书',emoji:'\ud800'},{name:'图书',emoji:42},
    ...[-1,1000,1.5,'1',true,NaN,Infinity].map(sortOrder=>({name:'图书',sortOrder}))]) {
    assert.ok(categoryPayload(form).error,JSON.stringify(form))
  }
})
test('optional image and ordering use default and preserve contract instead of silent coercion', () => {
  assert.deepEqual(categoryPayload({name:'　图书　',emoji:' '}).payload,{name:'图书',emoji:'📦',sortOrder:null})
  assert.equal(categoryPayload({name:'图书',sortOrder:0}).payload.sortOrder,0)
  assert.equal(nextCategorySort([]),0)
  assert.equal(nextCategorySort([{sortOrder:999}]),999)
  assert.equal(nextCategorySort([{sortOrder:-1},{sortOrder:12}]),13)
})

import test from 'node:test'
import assert from 'node:assert/strict'
import { searchInputLength, searchInputError, mergeCatalogPages, catalogSearchMode, catalogFallbackAllowed } from '../src/utils/catalogSearch.js'

test('500 Unicode code points accepted without silently truncating, 501 and NUL explicitly rejected', () => {
  const keyword = '汉'.repeat(499) + '😀'
  assert.equal(searchInputLength(keyword), 500)
  assert.equal(searchInputError(keyword), '')
  assert.match(searchInputError(keyword + '字'), /500/)
  assert.match(searchInputError('bad\0'), /空字符/)
})
test('ranked pages keep order, deduplicate, and never render nonpublic or category-mismatch rows', () => {
  const row = (id, title, status = '在售', category = '教材') => ({ id, title, status, category })
  assert.deepEqual(mergeCatalogPages([row(1,'exact'), row(2,'semantic')],
    [row(2,'new data'), row(3,'new page'), row(4,'sold','已售'), row(5,'wrong','在售','电子')], '教材')
    .map(g => [g.id,g.title]), [[1,'exact'],[2,'new data'],[3,'new page']])
  assert.deepEqual(mergeCatalogPages([row(1,'exact')], [row(1,'now sold','已售')]), [])
})
test('validation errors are not fallback; only rate limits, upstream unavailability and network errors qualify', () => {
  for (const status of [400,401,403,404,422]) assert.equal(catalogFallbackAllowed({response:{status}}), false)
  for (const status of [429,500,503]) assert.equal(catalogFallbackAllowed({response:{status}}), true)
  assert.equal(catalogFallbackAllowed({code:'ERR_CANCELED'}), false)
  assert.equal(catalogFallbackAllowed({code:'ECONNABORTED'}), true)
  assert.equal(catalogSearchMode({semantic:true,embeddingMode:'tfidf'}), 'keyword')
  assert.equal(catalogSearchMode({semantic:false,embeddingMode:'vector'}), 'keyword')
  assert.equal(catalogSearchMode({semantic:true,embeddingMode:'vector'}), 'hybrid')
})

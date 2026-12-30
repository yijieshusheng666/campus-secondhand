// Public catalog search boundary: 500 Unicode code points, identical to Java/Python.
export const MAX_SEARCH_CODE_POINTS = 500
export const searchInputLength = value => Array.from(String(value ?? '')).length
export function searchInputError(value) {
  return searchInputLength(value) > MAX_SEARCH_CODE_POINTS || String(value ?? '').includes('\0')
    ? '搜索关键词最多500个字符，且不能包含空字符'
    : ''
}

// A backend search combines live lexical rows and bounded AI candidates. The browser should
// never merge stale query responses, duplicate page IDs, or render a non-public row.
export function mergeCatalogPages(current, rows, category = null) {
  const goods = new Map()
  for (const row of [...current, ...rows]) {
    if (!row || row.id == null) continue
    if (row.status !== '在售' || row.publiclyPurchasable === false || (category && row.category !== category)) {
      goods.delete(row.id)
      continue
    }
    goods.set(row.id, row)
  }
  return [...goods.values()]
}

export function catalogSearchMode(data) {
  return data?.searchMode === 'hybrid' || (data?.semantic && data?.embeddingMode === 'vector')
    ? 'hybrid' : 'keyword'
}

// Validation, authentication and permission errors are not "AI offline".
export function catalogFallbackAllowed(error) {
  const status = error?.response?.status
  return error?.code !== 'ERR_CANCELED' && (!status || status === 429 || status >= 500)
}

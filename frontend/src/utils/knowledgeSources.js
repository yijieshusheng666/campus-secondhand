// Transport-provided public knowledge metadata, not model-written links or HTML.
// Display inert text only and never show personal, refused, or incomplete answers.
export function normalizeKnowledgeSources(raw) {
  if (!Array.isArray(raw)) return []
  const clean = (value, max) => typeof value === 'string' ? value.trim().slice(0,max) : ''
  const seen = new Set()
  const result = []
  for (const item of raw.slice(0,20)) {
    if (!item || item.type !== 'knowledge' || typeof item.id !== 'string'
      || !/^[A-Za-z0-9_-]{1,80}$/.test(item.id) || seen.has(item.id)) continue
    const title = clean(item.title, 200)
    const source = clean(item.source, 200)
    if (!title || !source) continue
    seen.add(item.id)
    result.push({id:item.id,title,source,snippet:clean(item.snippet,240),updated:clean(item.updated,40)})
  }
  return result
}

export function completeKnowledgeSources(result, metaSources, {personal=false, refused=false}={}) {
  if (!result?.complete || !result.ok || result.personal || personal || result.payload?.refused || refused
      || !['api','llm','extractive','rule'].includes(result.mode)) return []
  // The terminal event is authoritative, including an explicit empty list after
  // a fallback. Older servers only send metadata, so use that only if still valid.
  const raw = Array.isArray(result.payload?.sources) ? result.payload.sources : metaSources
  return normalizeKnowledgeSources(raw)
}

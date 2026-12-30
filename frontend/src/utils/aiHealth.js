// Public service readiness is account-independent; never send cookies or private
// context. One in-flight probe + bounded TTL across panel mounts prevents bursts.
export function retryAfterMs(value, now = Date.now()) {
  const text = String(value ?? '').trim()
  const delay = /^\d+$/.test(text) ? Number(text) * 1000 : Date.parse(text) - now
  return Number.isFinite(delay) && delay > 0 ? Math.min(Math.max(delay, 1000), 86400000) : 60000
}

export function createAiHealthClient(fetchProbe, now = Date.now) {
  let value = null
  let until = 0
  let pending = null
  return {
    check() {
      if (value && now() < until) return Promise.resolve(value)
      if (pending) return pending
      pending = (async () => {
        let result
        let ttl
        try {
          const response = await fetchProbe()
          if (response.status === 429) {
            ttl = retryAfterMs(response.headers?.get('Retry-After'), now())
            result = { state:'limited', mode:'', reason:'健康检测请求受限，稍后再试；不代表 AI 服务离线。' }
          } else if (!response.ok) {
            ttl = 10000
            result = { state:'unknown', mode:'', reason:'暂未取得服务状态，请稍后重新检测。' }
          } else {
            const data = await response.json()
            const ready = data?.ready === true && data?.available === true
            const mode = ['tfidf','vector'].includes(data?.embedding?.mode) ? data.embedding.mode : ''
            result = ready ? {state:'ready', mode, reason:''}
              : {state:'unavailable', mode:'', reason:'服务暂未就绪'}
            ttl = ready ? 30000 : 10000
          }
        } catch {
          ttl = 10000
          result = {state:'unknown', mode:'', reason:'未能检测服务状态，请检查网络后重试。'}
        }
        value = result
        until = now() + ttl
        return value
      })().finally(() => { pending = null })
      return pending
    }
  }
}

const getPublicHealth = async () => {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 5000)
  try {
    const response = await fetch('/api/ai/health', {credentials:'omit',cache:'no-store',signal:controller.signal})
    // Consume the bounded readiness JSON within the same timeout.
    if (response.ok) {
      const data = await response.json()
      return {ok:true,status:response.status,headers:response.headers,json:async () => data}
    }
    await response.body?.cancel().catch(() => {})
    return {ok:false,status:response.status,headers:response.headers}
  } finally { clearTimeout(timer) }
}
export const aiHealth = createAiHealthClient(getPublicHealth)

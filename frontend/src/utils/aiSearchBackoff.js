// Server rate limits are shared per client IP; leaving/re-entering Home must not
// reset this in-memory per-tab cooldown. No account data is stored or persisted.
let blockedUntil = 0

export function retryAfterMs(retryAfter, now = Date.now()) {
  const value = typeof retryAfter === 'string' ? retryAfter.trim() : ''
  const delay = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - now
  return Number.isFinite(delay) ? Math.max(60_000, delay) : 60_000
}

export function noteAiSearchRateLimit(retryAfter, now = Date.now()) {
  blockedUntil = Math.max(blockedUntil, now + retryAfterMs(retryAfter, now))
}

export function aiSearchAvailable(now = Date.now()) {
  return now >= blockedUntil
}

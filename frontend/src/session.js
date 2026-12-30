import { ref } from 'vue'
import { publicUser, profilePatch } from './utils/sessionPolicy.js'

// The only credential is the server-issued HttpOnly cookie. Authentication is
// an authoritative snapshot, not a boolean inferred from the success of a
// network connection. A transport failure removes private state but is not a
// confirmed logout and must not cause recursive login redirects.
export const currentUser = ref(null)
export const sessionChecking = ref(false)
export const sessionRevision = ref(0)
export const sessionStatus = ref('unknown') // unknown | authenticated | anonymous | unavailable
export const sessionRetryReady = ref(true)
const SIGNAL = 'campus-session-changed'
const CACHE_MS = 15_000
const REQUEST_TIMEOUT_MS = 9_000
const FIRST_RETRY_MS = 2_000
const MAX_RETRY_MS = 30_000
let generation = 0
let lastCheck = 0
let pending = null
let retryAt = 0
let failures = 0
let retryTimer = null

function eraseLegacyStorage() {
  try {
    const keys = Array.from({ length: localStorage.length }, (_, i) => localStorage.key(i))
    for (const key of keys) {
      if (key === 'token' || key === 'user' || key === 'addressList' || key?.startsWith('chatHistory')) {
        localStorage.removeItem(key)
      }
    }
  } catch { /* Browser storage may be unavailable; no auth state depends on it. */ }
}
eraseLegacyStorage()

export function sessionGeneration() { return generation }

function applySnapshot(status, candidate = null, force = false) {
  const user = status === 'authenticated' ? publicUser(candidate) : null
  if (status === 'authenticated' && !user) return false
  const before = currentUser.value
  const changed = (before?.id ?? null) !== (user?.id ?? null)
    || before?.role !== user?.role
    || Boolean(before?.mustChangePassword) !== Boolean(user?.mustChangePassword)
  if (force || changed) {
    generation++
    sessionRevision.value++
  }
  currentUser.value = user
  sessionStatus.value = status
  return true
}

function cancelPending() {
  const previous = pending
  pending = null
  if (previous) previous.controller.abort()
  sessionChecking.value = false
}

function clearRetry() {
  if (retryTimer !== null) clearTimeout(retryTimer)
  retryTimer = null
  failures = 0
  retryAt = 0
  sessionRetryReady.value = true
}

function markUnavailable() {
  // Retire any previous private view and invalidate its in-flight API replies.
  // No cross-tab logout notification: the cookie may still be valid.
  applySnapshot('unavailable')
  lastCheck = 0
  failures++
  const delay = Math.min(MAX_RETRY_MS, FIRST_RETRY_MS * 2 ** Math.min(failures - 1, 4))
  retryAt = Date.now() + delay
  sessionRetryReady.value = false
  if (retryTimer !== null) clearTimeout(retryTimer)
  retryTimer = setTimeout(() => {
    retryTimer = null
    sessionRetryReady.value = true
  }, delay)
  // The timer changes only the button state. It never sends a request, so
  // an abandoned/offline tab cannot poll the backend indefinitely.
  retryTimer?.unref?.()
}

function notifySessionChange() {
  try {
    localStorage.setItem(SIGNAL, String(Date.now()) + ':' + Math.random())
    return
  } catch { /* BroadcastChannel is a fallback. */ }
  try { channel?.postMessage('changed') } catch { /* The next focus revalidates. */ }
}

export function setUser(user) {
  cancelPending()
  clearRetry()
  if (!applySnapshot('authenticated', user, true)) {
    markUnavailable()
    return
  }
  lastCheck = Date.now()
  notifySessionChange()
}

export function patchUser(patch) {
  if (!currentUser.value || sessionStatus.value !== 'authenticated') return
  currentUser.value = { ...currentUser.value, ...profilePatch(patch) }
  // Other tabs re-read the authoritative account, not the patch.
  notifySessionChange()
}

export function clearSession() {
  const hadUser = !!currentUser.value
  cancelPending()
  clearRetry()
  applySnapshot('anonymous', null, true)
  lastCheck = Date.now()
  if (hadUser) notifySessionChange()
}

export async function refreshSession({ force = false, invalidate = false } = {}) {
  if (invalidate) {
    // A cross-tab identity transition must fence every earlier response.
    cancelPending()
    clearRetry()
    applySnapshot('unknown', null, true)
    lastCheck = 0
  } else if (pending) {
    return pending.promise
  }
  const now = Date.now()
  // A forced route/focus refresh may not bypass the transport-error backoff.
  if (sessionStatus.value === 'unavailable') {
    if (now < retryAt) return null
    sessionRetryReady.value = true
  } else if (!force && sessionStatus.value !== 'unknown' && now - lastCheck < CACHE_MS) {
    return currentUser.value
  }
  const expected = generation
  const controller = new AbortController()
  const flight = { controller, promise: null }
  pending = flight
  sessionChecking.value = true
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS)
  timer?.unref?.()
  const isCurrent = () => pending === flight && generation === expected
  flight.promise = (async () => {
    try {
      const response = await fetch('/api/auth/me', {
        credentials: 'same-origin',
        cache: 'no-store',
        headers: { Accept: 'application/json' },
        signal: controller.signal
      })
      if (!isCurrent()) return currentUser.value
      if (response.status === 401) {
        clearRetry()
        applySnapshot('anonymous')
        lastCheck = Date.now()
      } else if (response.ok) {
        const data = await response.json()
        if (!isCurrent()) return currentUser.value
        // A malformed or unexpected response is not proof of a logout.
        if (data?.success !== true || !applySnapshot('authenticated', data.user)) {
          markUnavailable()
        } else {
          clearRetry()
          lastCheck = Date.now()
        }
      } else {
        markUnavailable()
      }
    } catch {
      // Failed transport/protocol validation is distinct from a 401. Private
      // state is hidden but the server cookie is not revoked or guessed.
      if (isCurrent()) markUnavailable()
    } finally {
      clearTimeout(timer)
      if (pending === flight) {
        pending = null
        sessionChecking.value = false
      }
    }
    return currentUser.value
  })()
  return flight.promise
}

export function sessionReady() { return refreshSession() }
export function reloadUser() { return refreshSession({ force: true }) }

export async function logoutSession() {
  const response = await fetch('/api/auth/logout', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'X-CSRF-Guard': '1', Accept: 'application/json' },
    signal: AbortSignal.timeout(10000)
  })
  if (!response.ok && response.status !== 401) throw new Error('退出失败')
  const hadUser = !!currentUser.value
  clearSession()
  if (!hadUser) notifySessionChange()
}

// Cross-tab signals contain no user ID, token, or profile. Immediately hide stale
// data and verify the new shared cookie before granting access to protected views.
let channel = null
function remoteChange() {
  void refreshSession({ force: true, invalidate: true })
}
if (typeof window !== 'undefined') {
  if (typeof BroadcastChannel !== 'undefined') {
    channel = new BroadcastChannel(SIGNAL)
    channel.addEventListener('message', remoteChange)
  }
  window.addEventListener('storage', e => { if (e.key === SIGNAL) remoteChange() })
  window.addEventListener('focus', () => { void refreshSession({ force: true }) })
  window.addEventListener('online', () => {
    if (sessionStatus.value === 'unavailable') void refreshSession({ force: true })
  })
}

import { ref } from 'vue'
import { publicUser, profilePatch } from './utils/sessionPolicy.js'

// The only credential is the server-issued HttpOnly cookie. Never trust or persist
// a client-created identity, password, or bearer token in browser storage.
export const currentUser = ref(null)
export const sessionChecking = ref(false)
export const sessionRevision = ref(0)
const SIGNAL = 'campus-session-changed'
let generation = 0
let lastCheck = 0
let pending = null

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

function applyUser(candidate, force = false) {
  const user = publicUser(candidate)
  if (force || (currentUser.value?.id ?? null) !== (user?.id ?? null)) {
    generation++
    sessionRevision.value++
  }
  currentUser.value = user
}

function notifySessionChange() {
  try {
    localStorage.setItem(SIGNAL, String(Date.now()) + ':' + Math.random())
    return
  } catch { /* BroadcastChannel is a fallback. */ }
  try { channel?.postMessage('changed') } catch { /* The next focus revalidates. */ }
}

export function setUser(user) {
  applyUser(user, true)
  lastCheck = Date.now()
  notifySessionChange()
}

export function patchUser(patch) {
  if (!currentUser.value) return
  currentUser.value = { ...currentUser.value, ...profilePatch(patch) }
  // Other tabs re-read the authoritative account, not the patch.
  notifySessionChange()
}

export function clearSession() {
  const hadUser = !!currentUser.value
  applyUser(null, true)
  lastCheck = Date.now()
  if (hadUser) notifySessionChange()
}

export async function refreshSession({ force = false, invalidate = false } = {}) {
  if (invalidate) {
    applyUser(null, true)
    pending = null
    lastCheck = 0
  } else if (pending) return pending
  if (!force && Date.now() - lastCheck < 15_000) return currentUser.value
  const expected = generation
  sessionChecking.value = true
  const task = (async () => {
    try {
      const response = await fetch('/api/auth/me', {
        credentials: 'same-origin',
        cache: 'no-store',
        headers: { Accept: 'application/json' },
        signal: AbortSignal.timeout(9000)
      })
      const data = response.ok ? await response.json() : null
      if (expected === generation) {
        applyUser(data?.success === true ? data.user : null)
        lastCheck = Date.now()
      }
    } catch {
      // Fail closed for protected navigation; clear previously rendered private data.
      if (expected === generation) {
        applyUser(null)
        lastCheck = 0
      }
    }
    return currentUser.value
  })()
  pending = task
  try { return await task }
  finally {
    if (pending === task) {
      pending = null
      sessionChecking.value = false
    }
  }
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

// Cross-tab signals contain no user ID, token, or profile. Immediately hide stale data
// and verify the new shared cookie before granting access to protected views.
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
}

// Only accept defined presentation fields. The server remains the authorization boundary.
const VIEW_FIELDS = ['id', 'username', 'stuid', 'role', 'avatar', 'createdAt',
  'verified', 'verificationStatus', 'verifiedAt', 'realNameMasked', 'mustChangePassword']

export function publicUser(value) {
  if (!value || !Number.isSafeInteger(value.id) || value.id <= 0) return null
  return Object.fromEntries(VIEW_FIELDS.filter(k => Object.hasOwn(value, k)).map(k => [k, value[k]]))
}

export function profilePatch(value) {
  if (!value || typeof value !== 'object') return {}
  const patch = {}
  if (typeof value.username === 'string') patch.username = value.username.slice(0, 100)
  if (typeof value.avatar === 'string' || value.avatar === null) patch.avatar = value.avatar
  return patch
}

// Redirect only within this application, never to a supplied remote URL.
function unsafePathChars(value) {
  return [...value].some(char => char === '\\' || char.charCodeAt(0) < 32)
}
export function safeReturnPath(value) {
  if (typeof value !== 'string' || !/^\/(?!\/)/.test(value) || unsafePathChars(value)) return '/'
  try {
    const path = decodeURIComponent(value.split(/[?#]/, 1)[0])
    if (!/^\/(?!\/)/.test(path) || unsafePathChars(path) || path.startsWith('/login') || path.startsWith('/change-password')) return '/'
    return value
  } catch { return '/' }
}

export function routeRedirect({ requiresAuth, adminOnly, path, fullPath }, user, status = user ? 'authenticated' : 'anonymous') {
  // An unavailable/unknown snapshot is not a confirmed logout. The App view
  // gates private rendering and shows a recovery action on the intended route.
  if (status === 'unavailable' || status === 'unknown') return null
  if (user?.mustChangePassword && path !== '/change-password' && path !== '/login') return { path: '/change-password' }
  if ((requiresAuth || adminOnly) && !user) return { path: '/login', query: { redirect: safeReturnPath(fullPath) } }
  if (adminOnly && user?.role !== 'admin') return { path: '/forbidden' }
  if (path === '/change-password' && !user) return { path: '/login' }
  return null
}

export function isRouteId(value) {
  return typeof value === 'string' && /^[1-9][0-9]*$/.test(value) && Number.isSafeInteger(Number(value))
}

export function validStrongPassword(value) {
  return typeof value === 'string' && value.length >= 12 && value.length <= 64
    && new TextEncoder().encode(value).length <= 72 && /[a-zA-Z]/.test(value) && /[0-9]/.test(value)
}

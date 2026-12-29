import axios from 'axios'
import { currentUser, clearSession, sessionGeneration } from './session.js'
import { CSRF_HEADER, isUnsafeMethod, friendlyError } from './utils/httpPolicy.js'

const request = axios.create({ baseURL: '/api', timeout: 10000, withCredentials: true })
export const AI_TIMEOUT = 120000
export { friendlyError }

function handleAuthFailure(status, data) {
  if (status === 401) clearSession()
  if (status === 403 && data?.code === 'PASSWORD_CHANGE_REQUIRED' && currentUser.value) {
    currentUser.value = { ...currentUser.value, mustChangePassword: true }
  }
}

request.interceptors.request.use(config => {
  config.sessionGeneration = sessionGeneration()
  if (isUnsafeMethod(config.method)) config.headers.set(CSRF_HEADER, '1')
  return config
})
request.interceptors.response.use(
  response => {
    // A response from an earlier login/account is never rendered into the current view.
    if (response.config.sessionGeneration !== sessionGeneration()) throw new axios.CanceledError('Session changed')
    return response
  },
  error => {
    const { response, config } = error
    if ((config?.sessionGeneration ?? sessionGeneration()) !== sessionGeneration()) {
      return Promise.reject(new axios.CanceledError('Session changed'))
    }
    if (response) handleAuthFailure(response.status, response.data)
    return Promise.reject(error)
  }
)

// The browser streams a POST via fetch (Axios' XHR adapter buffers SSE).
// Share the same cookie, CSRF and auth rules instead of inventing another transport.
export async function streamResponse(path, body, { signal } = {}) {
  const expected = sessionGeneration()
  const response = await fetch('/api' + path, {
    method: 'POST', credentials: 'same-origin', cache: 'no-store',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream', [CSRF_HEADER]: '1' },
    body: JSON.stringify(body), signal
  })
  if (expected !== sessionGeneration()) {
    await response.body?.cancel()
    throw new DOMException('Session changed', 'AbortError')
  }
  if (!response.ok) {
    let data
    try { data = await response.json() } catch { /* Not a JSON error body. */ }
    handleAuthFailure(response.status, data)
    const error = new Error(friendlyError(response.status, data))
    error.status = response.status
    throw error
  }
  if (!response.body || !response.headers.get('content-type')?.includes('text/event-stream')) {
    await response.body?.cancel()
    throw new Error('未收到有效的流式响应')
  }
  return response.body
}

export default request

export const CSRF_HEADER = 'X-CSRF-Guard'
export function isUnsafeMethod(method = 'GET') {
  return !['GET', 'HEAD', 'OPTIONS'].includes(method.toUpperCase())
}

// Never display raw exception text or infrastructure details to public visitors.
// Business endpoints can return a short Chinese explanation for expected 4xx responses.
export function friendlyError(status, body, fallback = '请求失败，请稍后重试') {
  if (status === 401) return '登录已失效，请重新登录'
  if (status === 403) return body?.code === 'PASSWORD_CHANGE_REQUIRED' ? '请先修改初始密码' : '无权执行该操作'
  if (status === 429) return '操作过于频繁，请稍后重试'
  if (status >= 500) return '服务暂时不可用，请稍后重试'
  const message = body?.message || body?.msg
  if (status >= 400 && status < 500 && typeof message === 'string' && message.length <= 160
    && /[\u4e00-\u9fff]/.test(message)
    && !/Exception|Traceback|SQLException|localhost|127\.0\.0\.1|java\.|password=|https?:\/\//i.test(message)) return message
  return fallback
}

/** A caller that owns its error presentation must classify the failure once.
 *  Only Axios transport failures without an HTTP response are described as network errors.
 *  Cancellation on route/session change must not produce an obsolete account toast.
 */
export function requestFailureMessage(error, fallback = '请求失败，请稍后重试') {
  if (error?.code === 'ERR_CANCELED') return null
  if (error?.code === 'ECONNABORTED' || error?.code === 'ETIMEDOUT') return '请求超时，请稍后重试'
  if (error?.response) {
    const status = error.response.status
    const defaultMessage = status === 413 ? '上传内容过大，请减少内容后重试' : fallback
    return friendlyError(status, error.response.data, defaultMessage)
  }
  if (error?.code === 'ERR_NETWORK' || error?.request) return '网络连接失败，请检查网络后重试'
  return fallback
}

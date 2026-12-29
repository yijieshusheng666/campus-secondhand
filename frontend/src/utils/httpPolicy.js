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

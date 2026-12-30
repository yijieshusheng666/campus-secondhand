// Presentation guard only. The server independently rejects self-review (403).
// Require the authenticated session's server-provided identity and seller ID.
export function goodsAuditBlockReason(user, goods) {
  if (goods?.status !== '待审核') return '只能审核待审核的商品'
  if (user?.role !== 'admin' || user.mustChangePassword || !Number.isSafeInteger(user.id) || user.id <= 0
    || !Number.isSafeInteger(goods.userId) || goods.userId <= 0) return '无法确认审核权限，请刷新页面'
  if (user.id === goods.userId) return '本人发布，需其他管理员审核'
  return ''
}

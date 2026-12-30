// The server supplies time remaining computed from its own clock and expiresAt.
// The browser uses elapsed monotonic time only, so local wall-clock skew/timezone cannot
// extend a reservation, and reaching zero never fabricates a terminal order state.
export function snapshotPaymentDeadline(order, observedAt) {
  if (order?.status !== '待付款' || order.paymentRemainingSeconds === null ||
      order.paymentRemainingSeconds === undefined) return null
  const seconds = Number(order.paymentRemainingSeconds)
  if (!Number.isFinite(seconds) || seconds < 0 || !Number.isFinite(observedAt)) return null
  return { remaining: Math.ceil(seconds), observedAt }
}

export function paymentSecondsLeft(snapshot, now) {
  if (!snapshot || !Number.isFinite(now)) return null
  const elapsed = Math.max(0, now - snapshot.observedAt)
  return Math.max(0, Math.ceil(snapshot.remaining - elapsed / 1000))
}

export function paymentCountdown(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) return ''
  const minutes = Math.floor(seconds / 60), remainder = Math.floor(seconds % 60)
  return minutes + ':' + String(remainder).padStart(2, '0')
}

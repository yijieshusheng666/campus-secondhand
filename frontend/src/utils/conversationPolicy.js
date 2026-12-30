// Only an explicit capability returned by an authorized conversation response
// may update recipient eligibility. Missing/unknown headers are not a denial.
const HEADER = 'X-Conversation-Recipient-Available'

export function readRecipientAvailability(headers) {
  const value = headers?.get?.(HEADER) ?? headers?.[HEADER.toLowerCase()] ?? headers?.[HEADER]
  if (value === 'true') return true
  if (value === 'false') return false
  return null
}

export function isRecipientUnavailable(status, data) {
  return (status === 400 || status === 403) && data?.code === 'RECIPIENT_UNAVAILABLE'
}

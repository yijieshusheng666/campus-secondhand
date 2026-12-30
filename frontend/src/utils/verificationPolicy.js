import { codePointLength, hasUnsafeScalar } from './unicodeInput.js'

// Defense in depth: the admin list must never carry the pending applicant's raw
// name, evidence record or unmasked student number into its rendered row.
export function maskedStudentId(value) {
  const s = typeof value === 'string' ? value.trim() : ''
  if (!s) return '—'
  if (s.length <= 4) return '****'
  return s.slice(0, 2) + '***' + s.slice(-2)
}

export function verificationState(data) {
  if (!data || typeof data !== 'object') return 'UNKNOWN'
  if (data.verificationStatus === 'APPROVED' && data.verified === false) return 'UNKNOWN'
  if (['NONE', 'PENDING', 'APPROVED', 'REJECTED'].includes(data.verificationStatus)) return data.verificationStatus
  if (data.verificationStatus === 'UNVERIFIED') return 'NONE'
  if (data.verified === true) return 'APPROVED'
  if (data.verified === false) return 'NONE'
  return 'UNKNOWN'
}

export function verificationLabel(data) {
  return ({
    UNKNOWN: '核验状态暂不可用',
    NONE: '未实名',
    PENDING: '待人工核验',
    APPROVED: '人工核验通过',
    REJECTED: '核验未通过'
  })[verificationState(data)]
}

export function canWithdrawVerification(state) {
  return ['PENDING', 'APPROVED', 'REJECTED'].includes(state)
}

export function adminUserListRow(value) {
  if (!value || !Number.isSafeInteger(value.id) || value.id <= 0) return null
  const keys = ['id', 'username', 'role', 'avatar', 'enabled', 'createdAt',
    'verificationSubmittedAt', 'verificationReviewedAt', 'mustChangePassword']
  return {
    ...Object.fromEntries(keys.filter(k => Object.hasOwn(value, k)).map(k => [k, value[k]])),
    stuid: maskedStudentId(value.stuid),
    verified: value.verified === true,
    verificationStatus: verificationState(value)
  }
}

// Mirrors the server IdentityInput contract. Count code points (not UTF-16 units)
// so supplementary Han characters and multilingual school references are supported.
export const REAL_NAME_ERROR = '请填写2–10个中文字符的真实姓名；间隔点（·或・）只能分隔姓名'
export function validRealName(value) {
  if (typeof value !== 'string') return false
  const name = value.trim()
  const length = codePointLength(name)
  return length >= 2 && length <= 10 && /^\p{Script=Han}+(?:[·・]\p{Script=Han}+)*$/u.test(name)
}

export function validEvidenceReference(value) {
  if (typeof value !== 'string' || hasUnsafeScalar(value)) return false
  const reference = value.trim()
  const length = codePointLength(reference)
  if (length < 1 || length > 120 || !/^[\p{L}\p{N}_.:/#-]+$/u.test(reference)
      || !/[\p{L}\p{N}]/u.test(reference)) return false
  if (reference.includes('://') || /^www\.|^\/\//i.test(reference)
      || /^(?:https?|ftp|file|mailto|data|javascript|tel|sms):/i.test(reference)) return false
  // Record identifiers are not raw phone/ID shaped values, including Unicode
  // decimal digits and otherwise-allowed formatting separators.
  const compact = reference.replace(/[_.:/#-]/g, '')
  return !/^(?:\p{Nd}{11}|\p{Nd}{15}|\p{Nd}{17}[\p{Nd}Xx])$/u.test(compact)
}

export function pendingVerificationDetail(data, id) {
  if (!data || data.id !== id || data.verificationStatus !== 'PENDING'
      || typeof data.stuid !== 'string' || !data.stuid.trim()
      || typeof data.realName !== 'string' || !data.realName.trim()) return null
  return { id, stuid: data.stuid, realName: data.realName, verificationStatus: 'PENDING' }
}

/** Retained review metadata is scoped to the selected person; never show raw or
 * already-redacted evidence even if a stale API returned it. */
export function verificationHistoryEntry(record, selectedId) {
  if (!record || record.userId !== selectedId || !Number.isSafeInteger(record.id)
      || record.id <= 0 || !Number.isSafeInteger(record.reviewerId) || record.reviewerId <= 0
      || typeof record.approved !== 'boolean') return null
  const redacted = !!record.evidenceRedactedAt
  const referenceValid = validEvidenceReference(record.evidenceReference)
  const hidden = record.evidenceHidden === true || (!!record.evidenceReference && !referenceValid)
  return {
    id: record.id, reviewerId: record.reviewerId, approved: record.approved,
    evidenceReference: !redacted && !hidden && referenceValid ? record.evidenceReference.trim() : null,
    evidenceHidden: !redacted && hidden,
    reviewedAt: record.reviewedAt, evidenceRedactedAt: record.evidenceRedactedAt
  }
}

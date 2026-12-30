import { codePointLength, hasUnsafeScalar } from './unicodeInput.js'

// Mirrors the server CategoryInput policy. No UTF-16 based maxlength truncation:
// supplementary characters and emoji sequences remain intact.
export const CATEGORY_NAME_MAX = 20
export const CATEGORY_EMOJI_MAX = 8
export const CATEGORY_SORT_MIN = 0
export const CATEGORY_SORT_MAX = 999
export function categoryTextLength(value) {
  return typeof value === 'string' ? codePointLength(value.trim()) : 0
}

export function categoryPayload(form) {
  if (typeof form?.name !== 'string' || !form.name.trim()) return { error: '请填写分类名称' }
  const name = form.name.trim()
  if (categoryTextLength(name) > CATEGORY_NAME_MAX || hasUnsafeScalar(name)) {
    return { error: '分类名称须为1–20个有效字符' }
  }
  if (form.emoji != null && typeof form.emoji !== 'string') return { error: '分类图标须为文本' }
  const emoji = form.emoji?.trim() || ''
  if (categoryTextLength(emoji) > CATEGORY_EMOJI_MAX || hasUnsafeScalar(emoji)) {
    return { error: '分类图标不能超过8个有效字符' }
  }
  const sortOrder = form.sortOrder ?? null
  if (sortOrder !== null && (!Number.isInteger(sortOrder) || sortOrder < CATEGORY_SORT_MIN || sortOrder > CATEGORY_SORT_MAX)) {
    return { error: '排序须为0–999的整数' }
  }
  return { payload: { name, emoji: emoji || '📦', sortOrder } }
}

export function nextCategorySort(rows) {
  if (!rows.length) return CATEGORY_SORT_MIN
  const largest = rows.reduce((max, r) => Number.isInteger(r?.sortOrder) ? Math.max(max, r.sortOrder) : max, CATEGORY_SORT_MIN)
  return Math.min(CATEGORY_SORT_MAX, largest + 1)
}

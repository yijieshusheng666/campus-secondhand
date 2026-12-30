// Java and Python both bound input by Unicode code points, not UTF-16 units.
export const MAX_CHAT_CODEPOINTS = 500
export const codePointLength = value => Array.from(String(value ?? '')).length
export function chatQuestionError(value) {
  const text = String(value ?? '').trim()
  if (text.includes('\0')) return '问题包含无效字符，请修改后重试'
  if (codePointLength(text) > MAX_CHAT_CODEPOINTS) return `问题最多 ${MAX_CHAT_CODEPOINTS} 字，请缩短后发送`
  return ''
}
// Bound transport history without altering what the person sees. A completed
// answer can exceed 500 characters; do not make the next otherwise valid turn fail.
export function chatHistoryContent(value) {
  return Array.from(String(value ?? '').replaceAll('\0', '')).slice(0, MAX_CHAT_CODEPOINTS).join('')
}

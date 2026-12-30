// Count Unicode code points rather than UTF-16 units; reject control characters
// and lone surrogate code units before storage as UTF-8.
export function codePointLength(value) { return [...value].length }
export function hasUnsafeScalar(value) {
  return [...value].some(character => {
    const cp = character.codePointAt(0)
    return cp <= 0x1f || (cp >= 0x7f && cp <= 0x9f) || (cp >= 0xd800 && cp <= 0xdfff)
  })
}

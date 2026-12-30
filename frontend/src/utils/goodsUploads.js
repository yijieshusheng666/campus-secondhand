export const IMAGE_TYPES = Object.freeze({ 'image/jpeg': 'jpg', 'image/png': 'png', 'image/gif': 'gif' })
const IMAGE_LABELS = Object.freeze({ 'image/jpeg': 'JPEG', 'image/png': 'PNG', 'image/gif': 'GIF' })
const MIB = 1024 * 1024
export const MAX_IMAGE_COUNT = 6
export const MAX_IMAGE_BYTES = 5 * MIB
export const MAX_TOTAL_BYTES = 9 * MIB

// The built-in fallback is deliberately conservative and byte-exact; the server
// publishes its current authoritative policy. Never relax transport ceilings from arbitrary data.
export const DEFAULT_IMAGE_POLICY = Object.freeze({
  maxImageCount: MAX_IMAGE_COUNT,
  maxImageBytes: MAX_IMAGE_BYTES,
  maxTotalBytes: MAX_TOTAL_BYTES,
  allowedMimeTypes: Object.freeze(Object.keys(IMAGE_TYPES))
})

export function normalizeGoodsImagePolicy(value) {
  if (!value || !Number.isSafeInteger(value.maxImageCount) || value.maxImageCount < 1
    || !Number.isSafeInteger(value.maxImageBytes) || value.maxImageBytes < 1
    || !Number.isSafeInteger(value.maxTotalBytes) || value.maxTotalBytes < 1
    || !Array.isArray(value.allowedMimeTypes)) return DEFAULT_IMAGE_POLICY
  const allowedMimeTypes = DEFAULT_IMAGE_POLICY.allowedMimeTypes.filter(type => value.allowedMimeTypes.includes(type))
  if (!allowedMimeTypes.length) return DEFAULT_IMAGE_POLICY
  return Object.freeze({
    maxImageCount: Math.min(value.maxImageCount, MAX_IMAGE_COUNT),
    maxImageBytes: Math.min(value.maxImageBytes, MAX_IMAGE_BYTES),
    maxTotalBytes: Math.min(value.maxTotalBytes, MAX_TOTAL_BYTES),
    allowedMimeTypes: Object.freeze(allowedMimeTypes)
  })
}

function formatBytes(bytes) {
  return bytes % MIB === 0 ? (bytes / MIB) + ' MiB' : bytes + ' 字节'
}

export function goodsUploadLimitsText(policy = DEFAULT_IMAGE_POLICY) {
  return '仅支持非空 ' + policy.allowedMimeTypes.map(type => IMAGE_LABELS[type]).join('、')
    + '；最多' + policy.maxImageCount + '张，每张不超过' + formatBytes(policy.maxImageBytes)
    + '，总计不超过' + formatBytes(policy.maxTotalBytes) + '（1 MiB = 1,048,576 字节）'
}

// Choose valid files in selection order. A single invalid file cannot discard a valid neighbour.
export function validateGoodsImages(files, policy = DEFAULT_IMAGE_POLICY) {
  const accepted = []
  const rejected = []
  let total = 0
  for (const file of files) {
    const raw = file?.raw
    if (!raw || !policy.allowedMimeTypes.includes(raw.type) || !Number.isSafeInteger(raw.size)
      || raw.size <= 0 || raw.size > policy.maxImageBytes || total + raw.size > policy.maxTotalBytes
      || accepted.length >= policy.maxImageCount) {
      rejected.push(file)
    } else {
      accepted.push(file)
      total += raw.size
    }
  }
  return { accepted, rejected }
}

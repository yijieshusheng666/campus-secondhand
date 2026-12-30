export const IMAGE_TYPES = Object.freeze({ 'image/jpeg': 'jpg', 'image/png': 'png', 'image/gif': 'gif' })
export const MAX_IMAGE_COUNT = 6
export const MAX_IMAGE_BYTES = 5 * 1024 * 1024
export const MAX_TOTAL_BYTES = 9.5 * 1024 * 1024

// Choose valid files in selection order. A single invalid file cannot discard a valid neighbour.
export function validateGoodsImages(files) {
  const accepted = []
  const rejected = []
  let total = 0
  for (const file of files) {
    const raw = file?.raw
    if (!raw || !Object.hasOwn(IMAGE_TYPES, raw.type) || !Number.isFinite(raw.size)
      || raw.size <= 0 || raw.size > MAX_IMAGE_BYTES || total + raw.size > MAX_TOTAL_BYTES
      || accepted.length >= MAX_IMAGE_COUNT) {
      rejected.push(file)
    } else {
      accepted.push(file)
      total += raw.size
    }
  }
  return { accepted, rejected }
}

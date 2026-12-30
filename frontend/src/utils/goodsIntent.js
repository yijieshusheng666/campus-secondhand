import { isRouteId } from './sessionPolicy.js'

// Only a public goods ID and an allow-listed, non-mutating intent are carried through login.
const INTENTS = new Set(['buy', 'contact'])
export function purchaseIntent(goodsId, action) {
  const id = typeof goodsId === 'number' ? String(goodsId) : goodsId
  return isRouteId(id) && INTENTS.has(action) ? { goodsId: id, action } : null
}

export function goodsImageUrls(goods) {
  return Array.isArray(goods?.images)
    ? goods.images.map(image => image?.imageUrl).filter(url => typeof url === 'string' && url.trim())
    : []
}

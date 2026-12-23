/**
 * 商品分类的运行时数据源。
 *
 * 分类由后台「分类管理」维护、存于 categories 表，前端不再写死清单：
 * constants/goods.js 里的 CATEGORIES 只作为接口失败时的兜底。
 */
import { ref } from 'vue'
import request from './api'
import { CATEGORIES } from './constants/goods'

export const categories = ref(CATEGORIES.map(c => ({ name: c.name, emoji: c.emoji })))

let loaded = false

export async function loadCategories(force = false) {
  if (loaded && !force) return categories.value
  try {
    const { data } = await request.get('/categories')
    if (Array.isArray(data) && data.length) {
      categories.value = data
      loaded = true
    }
  } catch (e) {
    // 接口失败时保留内置默认分类，页面仍可用
  }
  return categories.value
}

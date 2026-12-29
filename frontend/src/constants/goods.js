/**
 * 商品分类与商品状态的兜底常量。
 *
 * 分类运行时从 /api/categories 读取（见 src/categories.js），
 * 这里的 CATEGORIES 只在接口不可用时兜底；新增/改名在后台「分类管理」完成。
 */

/** 分类名 + 首页胶囊用的 emoji（兜底） */
export const CATEGORIES = [
  { name: '电子产品', emoji: '📱' },
  { name: '图书教材', emoji: '📚' },
  { name: '生活用品', emoji: '🧺' },
  { name: '运动户外', emoji: '🏀' },
  { name: '二手家具', emoji: '🪑' },
  { name: '美妆护肤', emoji: '💄' }
]

/** 纯分类名数组，给下拉框 / 筛选器用 */
export const CATEGORY_NAMES = CATEGORIES.map(c => c.name)

/** 商品状态枚举：发布/编辑 → 待审核 → 在售 / 未通过；在售 ↔ 已下架；下单后 → 已售 */
export const GOODS_STATUSES = ['待审核', '在售', '已下架', '已预订', '已售', '未通过']

/** 商品状态 → el-tag type */
export const GOODS_STATUS_TAG = {
  '待审核': 'warning',
  '在售': 'success',
  '已下架': 'info',
  '已售': 'info',
  '已预订': 'warning',
  '未通过': 'danger'
}

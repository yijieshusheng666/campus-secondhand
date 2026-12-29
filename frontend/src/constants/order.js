export const statusTag = {
  '待付款': 'danger', '待发货': 'warning', '已发货': 'primary', '已完成': 'success',
  '退款中': 'info', '已退款': 'info', '已取消': 'info', '仲裁中': 'warning'
}

export const escrowTag = {
  '未付款': 'info', '平台托管': 'warning', '已放款': 'success', '已退回': 'info',
  '模拟托管': 'warning', '模拟放款': 'success', '模拟退款': 'info', '模拟退回': 'info'
}

// Compatibility with older API values: this project has a simulation, not real escrow.
export function escrowLabel(status) {
  const labels = { '未付款': '未模拟付款', '平台托管': '模拟托管', '已放款': '模拟放款', '已退回': '模拟退款' }
  return labels[status] || status || '—'
}

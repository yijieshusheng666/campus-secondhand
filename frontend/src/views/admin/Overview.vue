<script setup>
/**
 * 平台概览：聚合用户 / 商品 / 订单三个维度的统计数据。
 *
 * <p>数据来源：
 *   - GET /api/admin/stats/overview → 用户数、商品数（按状态/分类）、订单数、成交额
 *   - GET /api/ai/ops/stats/summary → 助手问答量、成功率、知识条目数
 * AI 服务不可用时只降级 AI 那两张卡，平台统计照常展示。</p>
 */
import { ref, computed, onMounted } from 'vue'
import request from '../../api'
import { pct } from '../../utils/format'

const stats = ref(null)
const ai = ref(null)
const aiOffline = ref(false)
const loading = ref(true)
const risk = ref(null)

async function load() {
  loading.value = true
  const [s, a, r] = await Promise.allSettled([
    request.get('/admin/stats/overview'),
    request.get('/ai/ops/stats/summary'),
    request.get('/admin/risk/signals')
  ])
  stats.value = s.status === 'fulfilled' && s.value.data?.success ? s.value.data : null
  if (a.status === 'fulfilled' && a.value.data?.available !== false) {
    ai.value = a.value.data?.data || null
    aiOffline.value = false
  } else {
    ai.value = null
    aiOffline.value = true
  }
  risk.value = r.status === 'fulfilled' && r.value.data?.success ? r.value.data.data || r.value.data : null
  loading.value = false
}

function money(value) {
  const n = Number(value)
  return Number.isFinite(n) ? n.toLocaleString('zh-CN', { maximumFractionDigits: 2 }) : '0'
}

const cards = computed(() => {
  const s = stats.value
  const u = s?.users || {}
  const g = s?.goods || {}
  const o = s?.orders || {}
  const aiSummary = ai.value
  return [
    { label: '用户总数', value: u.total ?? '—', hint: `已实名 ${u.verified ?? 0} · 管理员 ${u.admins ?? 0}` },
    { label: '商品总数', value: g.total ?? '—', hint: `在售 ${g.onSale ?? 0} · 待审核 ${g.pending ?? 0}` },
    { label: '订单总数', value: o.totalCount ?? '—', hint: `已完成 ${o.completedCount ?? 0} 单` },
    { label: '已完成模拟金额', value: o.completedAmount != null ? `¥${money(o.completedAmount)}` : '—',
      hint: o.totalAmount != null ? `模拟订单总额 ¥${money(o.totalAmount)}` : '暂无数据' },
    { label: '助手问答', value: aiSummary ? aiSummary.total ?? 0 : '—',
      hint: aiSummary ? `非拒答占比 ${pct(aiSummary.successRate)}` : aiOffline.value ? 'AI 服务未启动' : '加载中' },
    { label: '知识条目', value: aiSummary ? aiSummary.knowledgeCount ?? 0 : '—',
      hint: aiSummary ? `${aiSummary.embeddingMode || '-'} 索引` : aiOffline.value ? 'AI 服务未启动' : '加载中' }
  ]
})

const byCategory = computed(() => stats.value?.goods?.byCategory || [])
const goodsByStatus = computed(() => stats.value?.goods?.byStatus || [])
const ordersByStatus = computed(() => stats.value?.orders?.byStatus || [])
const priceStat = computed(() => {
  const p = stats.value?.goods?.price
  if (!p) return null
  const nums = [p.minPrice, p.maxPrice, p.avgPrice].map(Number)
  if (!nums.some(Number.isFinite)) return null
  return p
})

function maxOf(rows) {
  return Math.max(1, ...rows.map(r => Number(r.value) || 0))
}

function widthOf(row, rows) {
  return ((Number(row.value) || 0) / maxOf(rows)) * 100 + '%'
}

onMounted(load)
</script>
<template>
  <div v-loading="loading">
    <div class="stat-row">
      <div v-for="c in cards" :key="c.label" class="stat-card">
        <div class="stat-label">{{ c.label }}</div>
        <div class="stat-value">{{ c.value }}</div>
        <div class="stat-hint">{{ c.hint }}</div>
      </div>
    </div>

    <el-alert
      v-if="aiOffline" type="warning" show-icon :closable="false"
      title="AI 服务暂不可用，助手相关指标无法读取"
      description="稍后刷新本页重试。"
      class="mb"
    />

    <el-alert title="订单金额与结算指标仅为模拟，不代表真实资金流水。" type="info" :closable="false" show-icon class="mb" />
    <el-row :gutter="16">
      <el-col :xs="24" :lg="14">
        <div class="panel">
          <div class="card-head"><h3>商品分类分布</h3></div>
          <el-empty v-if="!byCategory.length" description="还没有商品" :image-size="70" />
          <div v-else class="bars">
            <div v-for="r in byCategory" :key="r.name" class="bar-row">
              <span class="bar-name">{{ r.name }}</span>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: widthOf(r, byCategory) }" />
              </div>
              <span class="bar-val">{{ r.value }}</span>
            </div>
          </div>
        </div>
      </el-col>

      <el-col :xs="24" :lg="10">
        <div class="panel">
          <div class="card-head"><h3>商品价格区间</h3></div>
          <el-empty v-if="!priceStat" description="暂无有效价格" :image-size="70" />
          <el-descriptions v-else :column="1" size="small" border>
            <el-descriptions-item label="最低价">¥{{ priceStat.minPrice }}</el-descriptions-item>
            <el-descriptions-item label="均价">¥{{ priceStat.avgPrice }}</el-descriptions-item>
            <el-descriptions-item label="最高价">¥{{ priceStat.maxPrice }}</el-descriptions-item>
          </el-descriptions>
        </div>
      </el-col>
    </el-row>

    <el-row :gutter="16">
      <el-col :xs="24" :lg="14">
        <div class="panel">
          <div class="card-head"><h3>订单状态分布</h3></div>
          <el-empty v-if="!ordersByStatus.length" description="还没有订单" :image-size="70" />
          <div v-else class="bars">
            <div v-for="r in ordersByStatus" :key="r.name" class="bar-row">
              <span class="bar-name">{{ r.name }}</span>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: widthOf(r, ordersByStatus) }" />
              </div>
              <span class="bar-val">{{ r.value }}</span>
            </div>
          </div>
        </div>
      </el-col>

      <el-col :xs="24" :lg="10">
        <div class="panel">
          <div class="card-head"><h3>商品状态分布</h3></div>
          <el-empty v-if="!goodsByStatus.length" description="还没有商品" :image-size="70" />
          <div v-else class="bars">
            <div v-for="r in goodsByStatus" :key="r.name" class="bar-row">
              <span class="bar-name">{{ r.name }}</span>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: widthOf(r, goodsByStatus) }" />
              </div>
              <span class="bar-val">{{ r.value }}</span>
            </div>
          </div>
        </div>
      </el-col>
    </el-row>
    <el-card shadow="never" class="mb">
      <div class="card-head"><h3>交易风险线索 · 待人工复核</h3></div>
      <el-alert title="重复交易、频繁占用与不利裁定是风险线索，不直接认定欺诈。请核对具体业务上下文后处理。" type="info" :closable="false" />
      <el-empty v-if="!risk" description="暂未取得风险线索数据" :image-size="60" />
      <template v-else>
        <h4>重复交易组合（{{ risk.repeatedPairs?.length || 0 }} 条）</h4>
        <p v-for="(r, i) in risk.repeatedPairs" :key="i">用户 #{{ r.userA }} 与 #{{ r.userB }}：近30日完成 {{ r.completedCount }} 笔</p>
        <h4>频繁预订或取消（{{ risk.reservationAbuse?.length || 0 }} 条）</h4>
        <p v-for="(r, i) in risk.reservationAbuse" :key="i">用户 #{{ r.userId }}：近24小时取消 {{ r.cancelledCount }} 笔</p>
        <h4>不利纠纷裁定（{{ risk.adverseRulings?.length || 0 }} 条）</h4>
        <p v-for="(r, i) in risk.adverseRulings" :key="i">用户 #{{ r.userId }}：近30日 {{ r.adverseCount }} 条不利裁定</p>
      </template>
    </el-card>
  </div>
</template>

<style scoped>
.stat-row {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}
.stat-card {
  background: #ffffff;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
  padding: 18px 20px;
}
.stat-label { font-size: 13px; color: var(--ink-secondary); }
.stat-value {
  margin: 8px 0 6px;
  font-size: 30px;
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
  font-variant-numeric: tabular-nums;
}
.stat-hint { font-size: 12px; color: var(--ink-muted); }

.mb { margin-bottom: 16px; }

.panel {
  background: #ffffff;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
  padding: 18px 20px;
  margin-bottom: 16px;
}
.card-head { margin-bottom: 14px; }
.card-head h3 { margin: 0; font-size: 15px; font-weight: 600; color: var(--ink-primary); }

.bars { display: flex; flex-direction: column; gap: 12px; }
.bar-row { display: flex; align-items: center; gap: 10px; font-size: 13px; }
.bar-name { width: 76px; text-align: right; color: var(--ink-secondary); flex-shrink: 0; }
.bar-track {
  flex: 1;
  height: 8px;
  background: var(--bg-surface);
  border-radius: var(--radius-pill);
  overflow: hidden;
}
.bar-fill {
  height: 100%;
  background: var(--ink-primary);
  border-radius: var(--radius-pill);
  transition: width 320ms var(--ease-smooth);
}
.bar-val {
  width: 36px;
  color: var(--ink-secondary);
  flex-shrink: 0;
  font-variant-numeric: tabular-nums;
}

@media (max-width: 768px) {
  .stat-row { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
  .stat-card { padding: 14px 16px; }
  .stat-value { font-size: 24px; }
  .panel { padding: 14px 16px; }
  .bar-name { width: 64px; }
}

@media (max-width: 480px) {
  .stat-row { grid-template-columns: minmax(0, 1fr); }
}
</style>

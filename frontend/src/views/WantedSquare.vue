<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import { useCurrentUser } from '../composables/useCurrentUser'
import SectionTabs from '../components/SectionTabs.vue'
import { formatTime } from '../utils/format'

const router = useRouter()
const user = useCurrentUser()

// 统一错误提示口径：网络/HTTP 错误由 useApiRequest 自动 ElMessage.error 并抛异常
const squareApi = useApiRequest('求购广场加载失败，请重试')
const matchApi = useApiRequest('匹配失败，请重试')

const openList = ref([])
const loading = ref(false)
const loadingMatch = ref(0)
const matches = ref({})      // { [wantedId]: [goods...] }
const matchMeta = ref({})    // { [wantedId]: { scanned, semanticCount, reasons } }


async function loadSquare() {
  loading.value = true
  try {
    // 广场展示所有进行中的求购，自己发的也保留（并打标）
    const { data } = await squareApi.get('/wanted/open')
    openList.value = data.data || []
  } catch {
    // useApiRequest 已统一提示过网络/HTTP 错误
  } finally {
    loading.value = false
  }
}

async function findMatches(wanted) {
  loadingMatch.value = wanted.id
  try {
    const { data } = await matchApi.get(`/wanted/${wanted.id}/matches`)
    matches.value = { ...matches.value, [wanted.id]: data.data || [] }
    const reasons = {}
    for (const info of data.matchInfo || []) {
      reasons[info.goodsId] = info.reason
    }
    matchMeta.value = {
      ...matchMeta.value,
      [wanted.id]: { scanned: data.scanned, semanticCount: data.semanticCount, reasons }
    }
    if (!data.data?.length) {
      ElMessage.info(`已比对站上 ${data.scanned} 件商品，暂时没有能买的匹配项`)
    }
  } catch {
    // 同上
  } finally {
    loadingMatch.value = 0
  }
}

function chatWithSeller(goods) {
  if (!user.value) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  router.push({ path: '/messages', query: { goodsId: goods.id, peerId: goods.userId } })
}

onMounted(loadSquare)
</script>

<template>
  <div class="square-page">
    <header class="page-head page-head--row">
      <div>
        <h1 class="page-head__title">求购广场</h1>
        <p class="page-head__sub">发出需求，让校内闲置主动找到你</p>
      </div>
      <SectionTabs active="square" />
    </header>

    <div v-loading="loading">
      <el-empty v-if="!loading && openList.length === 0" description="还没有人发布求购，去「我要求购」发一条吧" />

      <div class="wanted-grid">
        <article v-for="w in openList" :key="w.id" class="wanted-card">
          <div class="wanted-head">
            <span class="pill">{{ w.category || '不限' }}</span>
            <span class="wanted-status">求购中</span>
          </div>

          <h3 class="wanted-title">{{ w.title }}</h3>
          <p v-if="w.description" class="wanted-desc">{{ w.description }}</p>

          <div class="wanted-budget">
            预算 <template v-if="w.maxPrice">¥{{ w.maxPrice }}</template><template v-else>不限</template>
          </div>

          <div class="wanted-foot">
            <span class="wanted-user">
              <span class="wanted-avatar">{{ (w.userName || '?').charAt(0) }}</span>
              {{ w.userName }} · {{ formatTime(w.createdAt, 'minute') }}
              <el-tag v-if="user && w.userId === user.id" size="small" effect="plain">我发布的</el-tag>
            </span>
            <el-button size="small" :loading="loadingMatch === w.id" @click="findMatches(w)">
              看看有哪些在售的
            </el-button>
          </div>

          <!-- 匹配依据：让他自己核对"是不是真的匹配了站上所有商品" -->
          <div v-if="matches[w.id]" class="match-meta">
            已比对站上 <b>{{ matchMeta[w.id]?.scanned }}</b> 件商品
            （语义候选 {{ matchMeta[w.id]?.semanticCount }} 件），
            其中 <b>{{ matches[w.id].length }}</b> 件可买并入选
          </div>
          <div v-if="matches[w.id]" class="goods-grid">
            <el-empty v-if="matches[w.id].length === 0" description="目前没有匹配且在售的商品" :image-size="60" />
            <div v-for="g in matches[w.id]" :key="g.id" class="match-card">
              <img v-img-fallback loading="lazy" :src="g.images?.[0]?.imageUrl" alt="宝贝">
              <div class="match-body">
                <div class="match-title">{{ g.title }}</div>
                <div class="match-price">¥{{ g.price }}</div>
                <div v-if="matchMeta[w.id]?.reasons?.[g.id]" class="match-reason">
                  {{ matchMeta[w.id].reasons[g.id] }}
                </div>
              </div>
              <el-button size="small" @click="chatWithSeller(g)">聊一聊</el-button>
            </div>
          </div>
        </article>
      </div>
    </div>
  </div>
</template>

<style scoped>
.square-page { max-width: 1100px; margin: 0 auto; }

.page-head--row {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.wanted-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 18px;
}
.wanted-card {
  display: flex;
  flex-direction: column;
  background: #ffffff;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
  padding: 18px 20px 16px;
  transition: box-shadow 200ms ease, border-color 200ms ease;
}
.wanted-card:hover {
  border-color: var(--ink-primary);
  box-shadow: var(--shadow-search);
}

.wanted-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.wanted-status {
  font-size: 12px;
  font-weight: 600;
  color: var(--brand-accent);
}
.wanted-title {
  margin: 14px 0 6px;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.45;
  color: var(--ink-primary);
}
.wanted-desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--ink-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.wanted-budget {
  margin: 12px 0 14px;
  font-size: 14px;
  font-weight: 700;
  color: var(--price-color);
  font-variant-numeric: tabular-nums;
}

.wanted-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--border-hairline);
}
.wanted-user {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: 12px;
  color: var(--ink-secondary);
}
.wanted-avatar {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  flex-shrink: 0;
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

/* ---------- 匹配结果 ---------- */
.match-meta {
  margin-top: 12px;
  font-size: 12px;
  color: var(--ink-secondary);
  background: var(--bg-surface);
  border-radius: 10px;
  padding: 8px 12px;
  line-height: 1.6;
}
.goods-grid { display: flex; flex-direction: column; gap: 10px; margin-top: 10px; }
.match-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px;
  border: 1px solid var(--border-hairline);
  border-radius: 12px;
}
.match-card > img {
  width: 48px;
  height: 48px;
  border-radius: 8px;
  object-fit: cover;
  flex-shrink: 0;
  background: var(--bg-surface);
}
.match-body { min-width: 0; flex: 1; }
.match-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.match-price {
  color: var(--price-color);
  font-weight: 700;
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
.match-reason {
  font-size: 11px;
  color: var(--ink-secondary);
  margin-top: 2px;
  line-height: 1.5;
}

/* ============================================================
   移动端适配（≤768px）
   ============================================================ */
@media (max-width: 768px) {
  .wanted-grid { grid-template-columns: minmax(0, 1fr); gap: 12px; }
  .wanted-card { padding: 14px 16px 12px; }
  .wanted-foot { flex-wrap: wrap; }
}

@media (max-width: 480px) {
  .wanted-title { font-size: 15px; }
}
</style>

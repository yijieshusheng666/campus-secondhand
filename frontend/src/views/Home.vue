<script setup>
import { computed, ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import request from '../api'
import { categories as categoryList, loadCategories } from '../categories'
import { useCurrentUser } from '../composables/useCurrentUser'
import { categoryIcon } from '../icons'
import { avatarUrl } from '../avatars'
import { formatTime } from '../utils/format'
import { useAddressBook } from '../composables/useAddressBook'
import PageNav from '../components/PageNav.vue'

const route = useRoute()
const router = useRouter()

// 统一错误提示口径：网络/HTTP 错误由 useApiRequest 自动 ElMessage.error 并抛异常
const api = useApiRequest('操作失败，请检查后端服务')

// 分类胶囊（来自后台分类表；图标见 icons.js，某个分类还没图时回退成 emoji）
const categories = computed(() => [{ name: '全部', emoji: '✨' }, ...categoryList.value])

const goodsList = ref([])
const activeCategory = ref('全部')
const keyword = ref('')
const loading = ref(false)
const page = ref(1)
const PAGE_SIZE = 24
let searchSequence = 0
const buying = ref(false)
// 本次搜索实际走的链路：''（浏览）/ 'semantic'（语义召回）/ 'keyword'（关键词兜底）
const searchMode = ref('')

// 商品详情弹窗
const detailVisible = ref(false)
const detailGoods = ref(null)
const sellerName = ref('')
const sellerInfo = ref(null)

// 下单弹窗
const buyVisible = ref(false)
const buyGoods = ref(null)
const buyForm = ref({ receiver: '', phone: '', address: '' })
const addresses = useAddressBook()
const selectedAddress = ref(null)

// 收藏：后端没有收藏接口，纯本地记录（按用户隔离，和客服聊天记录同一套做法）
const LIKE_PREFIX = 'likedGoods'
const likedIds = ref(new Set())

function likeKey() {
  const id = useCurrentUser().value?.id
  return id ? `${LIKE_PREFIX}:${id}` : `${LIKE_PREFIX}:anon`
}

function loadLikes() {
  try {
    const saved = JSON.parse(localStorage.getItem(likeKey()) || '[]')
    likedIds.value = new Set(saved)
  } catch {
    likedIds.value = new Set()
  }
}

function toggleLike(item) {
  const next = new Set(likedIds.value)
  if (next.has(item.id)) next.delete(item.id)
  else next.add(item.id)
  likedIds.value = next
  localStorage.setItem(likeKey(), JSON.stringify([...next]))
}

// —— B3 商品评价：详情页展示这件宝贝收到的评分与评价 ——
const EMPTY_REVIEW_SUMMARY = { count: 0, avgScore: 0, fromBuyers: 0, fromSellers: 0 }
const goodsReviews = ref({ summary: { ...EMPTY_REVIEW_SUMMARY }, data: [] })
const detailReviewPage = ref(1), DETAIL_REVIEW_SIZE = 20

async function loadGoodsReviews(goodsId, next = 1) {
  detailReviewPage.value = next
  try {
    // silent：拿不到评价不影响详情展示，不该为此弹一条错误提示
    const { data } = await api.get(`/reviews/goods/${goodsId}`, { params: { page: next, size: DETAIL_REVIEW_SIZE }, silent: true })
    if (detailGoods.value?.id !== goodsId) return
    goodsReviews.value = {
      summary: data.summary || { ...EMPTY_REVIEW_SUMMARY },
      data: data.data || []
    }
  } catch (e) {
    goodsReviews.value = { summary: { ...EMPTY_REVIEW_SUMMARY }, data: [] }
  }
}

async function loadGoods(next = 1, sequence = ++searchSequence) {
  if (typeof next !== 'number') next = 1
  page.value = next
  loading.value = true
  try {
    const params = { page: next, size: PAGE_SIZE }
    if (activeCategory.value !== '全部') params.category = activeCategory.value
    if (keyword.value.trim()) params.keyword = keyword.value.trim()
    const { data } = await api.get('/goods', { params, silent: true })
    if (sequence === searchSequence) goodsList.value = Array.isArray(data) ? data : []
  } catch {
    if (sequence === searchSequence) {
      goodsList.value = []
      ElMessage.error('宝贝加载失败，请稍后重试')
    }
  } finally {
    if (sequence === searchSequence) loading.value = false
  }
}

function selectCategory(cate) {
  activeCategory.value = cate
  doSearch()
}

async function doSearch() {
  const kw = keyword.value.trim()
  const sequence = ++searchSequence
  page.value = 1
  searchMode.value = ''
  if (!kw) return loadGoods(1, sequence)
  loading.value = true
  try {
    const params = { keyword: kw, topK: 12 }
    if (activeCategory.value !== '全部') params.category = activeCategory.value
    const { data } = await api.get('/ai/search', { params, silent: true })
    if (sequence !== searchSequence) return
    if (data.success && data.semantic && Array.isArray(data.data) && data.data.length) {
      goodsList.value = data.data
      const mode = data.embeddingMode || data.mode
      searchMode.value = mode === 'vector' ? 'vector' : mode === 'tfidf' ? 'tfidf' : 'ai'
      loading.value = false
      return
    }
  } catch { /* Bounded local keyword search, never label it as semantic. */ }
  if (sequence !== searchSequence) return
  searchMode.value = 'keyword'
  await loadGoods(1, sequence)
}

function keywordOnly() {
  searchMode.value = 'keyword'
  loadGoods(1)
}

const searchLabel = computed(() => ({
  vector: '语义向量检索 · 推荐候选',
  tfidf: 'TF-IDF 检索 · 词项候选',
  ai: 'AI 检索候选（未报告检索模式）',
  keyword: '关键词匹配'
})[searchMode.value] || '')
const candidateMode = computed(() => ['vector', 'tfidf', 'ai'].includes(searchMode.value))

async function showDetail(goods) {
  detailGoods.value = goods
  detailVisible.value = true
  sellerName.value = ''
  sellerInfo.value = null
  goodsReviews.value = { summary: { ...EMPTY_REVIEW_SUMMARY }, data: [] }
  try {
    const { data } = await request.get(`/users/${goods.userId}`)
    if (detailGoods.value?.id !== goods.id) return
    sellerName.value = data.username
    // B1/B3：卖家实名标识与信用分（接口只返回脱敏姓名）
    sellerInfo.value = data
  } catch (e) {
    // 卖家信息拿不到不影响详情展示
  }
  // B3：这件宝贝收到的评价
  loadGoodsReviews(goods.id)
}

// 联系卖家：登录后才能聊，自己发布的宝贝不能聊自己
function contactSeller(goods) {
  const user = useCurrentUser()
  if (!user.value) {
    ElMessage.warning('请先登录')
    setTimeout(() => router.push('/login'), 800)
    return
  }
  if (user.value.id === goods.userId) {
    ElMessage.warning('这是你自己发布的宝贝')
    return
  }
  detailVisible.value = false
  router.push({ path: '/messages', query: { goodsId: goods.id, peerId: goods.userId } })
}

function buyFromDetail() {
  detailVisible.value = false
  openBuy(detailGoods.value)
}

function openBuy(goods) {
  const user = useCurrentUser()
  if (!user.value) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  if (!goods || goods.status !== '在售' || goods.userId === user.value.id) { ElMessage.warning('当前商品不可购买'); return }
  buyGoods.value = goods
  selectedAddress.value = null
  buyForm.value = { receiver: '', phone: '', address: '' }
  buyVisible.value = true
}

function chooseAddress(idx) {
  selectedAddress.value = idx
}

async function confirmOrder() {
  const user = useCurrentUser()
  if (!user.value || buying.value || !buyGoods.value) return
  let receiver, phone, address

  if (selectedAddress.value !== null) {
    const addr = addresses.value[selectedAddress.value]
    if (!addr) { selectedAddress.value = null; return }
    receiver = addr.receiver
    phone = addr.phone
    address = addr.address
  } else {
    receiver = buyForm.value.receiver.trim()
    phone = buyForm.value.phone.trim()
    address = buyForm.value.address.trim()
    if (!receiver || !phone || !address) {
      ElMessage.warning('请选择收货地址或填写新地址')
      return
    }
  }

  buying.value = true
  try {
    const { data } = await api.post('/orders', {
      goodsId: buyGoods.value.id,
      receiver,
      phone,
      address
    })
    if (data.success) {
      ElMessage.success({ message: data.message || '下单成功，请在30分钟内模拟付款（无真实资金交易）', duration: 2500 })
      buyVisible.value = false
      doSearch()
    } else {
      ElMessage.error(data.message || '下单失败')
    }
  } catch (e) {
    // useApiRequest 已统一提示。
  } finally { buying.value = false }
}

onMounted(async () => {
  loadLikes()
  await loadCategories()
  loadGoods()
  openFromQuery()
})

// 从别处带 goodsId 跳过来时（如消息页的宝贝卡片），直接把详情弹窗打开
async function openFromQuery() {
  const goodsId = route.query.goodsId
  if (!goodsId) return
  try {
    const { data } = await api.get(`/goods/${goodsId}`, { silent: true })
    if (data && data.id) {
      showDetail(data)
    }
  } catch (e) {
    ElMessage.info('这件宝贝可能已经下架了')
  }
}
</script>

<template>
  <div class="home">
    <!-- 搜索胶囊：整条可提交，右端品牌色圆钮 -->
    <form class="search-pill" @submit.prevent="doSearch">
      <svg class="search-pill__icon" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor"
        stroke-width="2" stroke-linecap="round" aria-hidden="true">
        <circle cx="11" cy="11" r="7" />
        <path d="M20 20l-3.6-3.6" />
      </svg>
      <el-input v-model="keyword" class="search-pill__field" placeholder="搜索教材、数码、课程号（如 CS101）"
        clearable @clear="doSearch" />
      <button type="submit" class="search-pill__submit" aria-label="搜索">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2.2"
          stroke-linecap="round" aria-hidden="true">
          <circle cx="11" cy="11" r="7" />
          <path d="M20 20l-3.6-3.6" />
        </svg>
      </button>
    </form>

    <!-- 分类：文字 + 2px 下划线激活态 -->
    <div class="cate-bar">
      <div v-for="c in categories" :key="c.name" class="cate-chip" :class="{ active: activeCategory === c.name }"
        @click="selectCategory(c.name)">
        <img loading="lazy" v-if="categoryIcon(c.name)" class="cate-icon" :src="categoryIcon(c.name)" :alt="c.name">
        <span v-else class="cate-emoji">{{ c.emoji }}</span>
        <span>{{ c.name }}</span>
      </div>
    </div>

    <!-- 搜索链路提示：让"这次是怎么找到的"可见 -->
    <div v-if="keyword.trim() && searchMode" class="search-mode">
      <span class="sm-tag" :class="searchMode">
        {{ searchLabel }}
      </span>
      <span class="sm-count">本页 {{ goodsList.length }} 件</span>
      <el-button v-if="candidateMode" text type="primary" @click="keywordOnly">查看全部关键词匹配</el-button>
    </div>

    <!-- 宝贝卡片流：无边框画廊 -->
    <div class="feed" v-loading="loading">
      <el-empty v-if="!loading && goodsList.length === 0"
        :description="keyword.trim() ? '没找到匹配的宝贝，换个说法试试' : '这个分类暂无宝贝，去看看别的吧'" />
      <div class="feed-grid">
        <article v-for="item in goodsList" :key="item.id" class="goods-card" @click="showDetail(item)">
          <div class="goods-card__media">
            <img v-img-fallback loading="lazy" :src="item.images?.[0]?.imageUrl" :alt="item.title">
            <button type="button" class="heart-btn" :class="{ 'is-liked': likedIds.has(item.id) }"
              :aria-label="likedIds.has(item.id) ? '取消收藏' : '收藏'" @click.stop="toggleLike(item)">
              <svg viewBox="0 0 24 24" width="18" height="18" :fill="likedIds.has(item.id) ? 'currentColor' : 'none'"
                stroke="currentColor" stroke-width="1.8">
                <path d="M12 20.5s-7.5-4.7-9.5-9.1C1 8.1 3.1 4.5 6.8 4.5c2 0 3.7 1.1 5.2 2.8 1.5-1.7 3.2-2.8 5.2-2.8 3.7 0 5.8 3.6 4.3 6.9-2 4.4-9.5 9.1-9.5 9.1z" />
              </svg>
            </button>
          </div>
          <h3 class="goods-card__title">{{ item.title }}</h3>
          <div class="goods-card__meta">
            {{ item.category }}<template v-if="item.courseCode"> · {{ item.courseCode }}</template>
          </div>
          <div class="goods-card__price">¥<span>{{ item.price }}</span></div>
        </article>
      </div>
    </div>
    <PageNav v-if="!candidateMode" :page="page" :size="PAGE_SIZE" :count="goodsList.length" :loading="loading" @change="loadGoods" />
  </div>

  <!-- 宝贝详情 -->
  <el-dialog v-model="detailVisible" width="860px" class="detail-dialog">
    <div v-if="detailGoods" class="detail">
      <div class="detail-media">
        <img v-img-fallback loading="lazy" :src="detailGoods.images?.[0]?.imageUrl" :alt="detailGoods.title">
      </div>

      <div class="detail-info">
        <div class="detail-tags">
          <span class="pill">{{ detailGoods.category }}</span>
          <span v-if="detailGoods.courseCode" class="pill">{{ detailGoods.courseCode }}</span>
        </div>
        <h2 class="detail-title">{{ detailGoods.title }}</h2>
        <div class="detail-price">¥<span>{{ detailGoods.price }}</span></div>

        <div class="detail-seller">
          <el-avatar :size="42" class="seller-avatar" :src="avatarUrl(sellerInfo)">
            {{ sellerName?.charAt(0) || '?' }}
          </el-avatar>
          <div class="seller-main">
            <div class="seller-name">
              {{ sellerName || '—' }}
              <span v-if="sellerInfo?.verified" class="seller-verified">人工身份核验通过</span>
            </div>
            <div class="seller-credit">
              信用 {{ sellerInfo?.creditScore ?? 60 }} 分 · {{ sellerInfo?.creditLevel || '新用户' }}
              <template v-if="sellerInfo?.reviewCount"> · {{ sellerInfo.reviewCount }} 笔评价</template>
            </div>
          </div>
        </div>

        <p class="detail-desc">{{ detailGoods.description || '暂无描述' }}</p>

        <el-collapse class="detail-extra">
          <!-- B3 商品评价：买家评卖家 + 卖家评买家，双向可见 -->
          <el-collapse-item name="review">
            <template #title>
              <span class="extra-title">商品评价</span>
              <span v-if="goodsReviews.summary.count" class="extra-badge score">
                ★{{ goodsReviews.summary.avgScore }} · {{ goodsReviews.summary.count }} 条
              </span>
              <span v-else class="extra-badge">暂无评价</span>
            </template>

            <el-empty v-if="goodsReviews.data.length === 0"
              description="这件宝贝还没有人评价，交易完成后可在这里看到评价" :image-size="50" />

            <div v-for="r in goodsReviews.data" :key="r.id" class="rv-item">
              <div class="rv-head">
                <span class="rv-name">{{ r.reviewerName }}</span>
                <el-tag size="small" :type="r.role === 'buyer' ? 'success' : 'warning'">
                  {{ r.role === 'buyer' ? '买家评价卖家' : '卖家评价买家' }}
                </el-tag>
                <el-rate :model-value="r.score" disabled size="small" />
              </div>
              <div class="rv-text">{{ r.content || '这位同学没有填写评价内容' }}</div>
              <div class="rv-time">{{ formatTime(r.createdAt, 'minute') }}</div>
            </div>

            <PageNav :page="detailReviewPage" :size="DETAIL_REVIEW_SIZE" :count="goodsReviews.data.length" @change="p => loadGoodsReviews(detailGoods.id, p)" />
            <div class="rv-foot">
              <span v-if="goodsReviews.summary.count" class="rv-stat">
                买家评价 {{ goodsReviews.summary.fromBuyers }} 条 ·
                卖家评价 {{ goodsReviews.summary.fromSellers }} 条
              </span>
              <el-button size="small" type="primary" plain @click="router.push('/orders')">
                去我的订单评价
              </el-button>
            </div>
          </el-collapse-item>
        </el-collapse>
      </div>
    </div>
    <template #footer>
      <el-button round @click="detailVisible = false">关闭</el-button>
      <el-button round @click="contactSeller(detailGoods)">联系卖家</el-button>
      <el-button type="primary" round :disabled="detailGoods?.status !== '在售'" @click="buyFromDetail">我想要</el-button>
    </template>
  </el-dialog>

  <!-- 确认订单 -->
  <el-dialog v-model="buyVisible" title="确认订单" width="520px">
    <div v-if="buyGoods" class="order-goods">
      <img v-img-fallback loading="lazy" :src="buyGoods.images?.[0]?.imageUrl" alt="宝贝">
      <div class="order-goods-info">
        <div class="order-goods-title">{{ buyGoods.title }}</div>
        <div class="order-goods-price">¥{{ buyGoods.price }}</div>
      </div>
    </div>

    <h4 class="block-title">选择收货地址</h4>
    <div v-if="addresses.length === 0" class="addr-empty">暂无地址，请填写新地址</div>
    <div v-for="(addr, idx) in addresses" :key="idx" class="addr-item" :class="{ selected: selectedAddress === idx }"
      @click="chooseAddress(idx)">
      <div class="addr-name">{{ addr.receiver }} {{ addr.phone }}</div>
      <div class="addr-detail">{{ addr.address }}</div>
    </div>

    <h4 class="block-title">或输入新地址</h4>
    <el-input v-model="buyForm.receiver" placeholder="收货人" style="margin-bottom: 10px" />
    <el-input v-model="buyForm.phone" placeholder="联系电话" style="margin-bottom: 10px" />
    <el-input v-model="buyForm.address" type="textarea" placeholder="详细地址" maxlength="255" />
    <el-alert title="此处仅创建待模拟付款订单，30分钟内未操作将自动取消，不发生真实资金交易。" type="info" :closable="false" show-icon style="margin-top:12px" />

    <template #footer>
      <el-button round @click="buyVisible = false">取消</el-button>
      <el-button type="primary" round :loading="buying" @click="confirmOrder">确认下单（模拟）</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.home { display: block; }

/* ---------- 搜索胶囊 ---------- */
.search-pill {
  max-width: 680px;
  margin: 4px auto 0;
}
.search-pill__icon {
  flex: 0 0 auto;
  color: var(--ink-muted);
}
.search-pill__field { flex: 1; min-width: 0; }
.search-pill__field :deep(.el-input__wrapper) {
  background: transparent;
  border-color: transparent;
  padding: 0 8px;
  box-shadow: none !important;
}
.search-pill__field :deep(.el-input__inner) {
  height: 40px;
  font-size: 15px;
  color: var(--ink-primary);
}
.search-pill__field :deep(.el-input__inner::placeholder) { color: var(--ink-muted); }

.search-mode {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 4px 14px;
}
.sm-tag {
  font-size: 12px;
  padding: 4px 12px;
  border-radius: var(--radius-pill);
  background: var(--bg-surface);
  color: var(--ink-secondary);
}
.sm-tag.semantic { background: var(--brand-accent-soft); color: var(--brand-accent); }
.sm-count { font-size: 12px; color: var(--ink-muted); }

/* ---------- 分类栏 ---------- */
.cate-bar {
  display: flex;
  gap: 28px;
  margin: 26px 0 22px;
  overflow-x: auto;
  scrollbar-width: none;
}
.cate-bar::-webkit-scrollbar { display: none; }
.cate-chip {
  position: relative;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 0 2px 14px;
  font-size: 14px;
  color: var(--ink-secondary);
  cursor: pointer;
  user-select: none;
  white-space: nowrap;
  flex: 0 0 auto;
  transition: color 180ms ease;
}
.cate-chip::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  background: var(--ink-primary);
  transform: scaleX(0);
  transform-origin: center;
  transition: transform 240ms var(--ease-smooth);
}
.cate-chip:hover { color: var(--ink-primary); }
.cate-chip.active { color: var(--ink-primary); font-weight: 600; }
.cate-chip.active::after { transform: scaleX(1); }
/* 分类图标：图片本身已带圆角透明，深浅底色都不露白角；高度和文字行高对齐，
   这样「全部」（emoji 兜底）和带图标的胶囊高度一致 */
.cate-icon {
  width: 20px;
  height: 20px;
  object-fit: cover;
  display: block;
  flex-shrink: 0;
}
.cate-emoji { font-size: 15px; line-height: 20px; }

/* ---------- 宝贝卡片流 ---------- */
.feed { min-height: 300px; }
.feed-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 28px 22px;
}
.goods-card__title {
  margin: 12px 0 4px;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.45;
  color: var(--ink-primary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.goods-card__meta {
  font-size: 13px;
  color: var(--ink-secondary);
  margin-bottom: 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.goods-card__price { font-size: 14px; }
.goods-card__price span { font-size: 18px; margin-left: 1px; }
.goods-card .heart-btn {
  position: absolute;
  top: 12px;
  right: 12px;
}

/* ---------- 详情弹窗 ---------- */
.detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 32px;
}
.detail-media {
  border-radius: var(--radius-card);
  overflow: hidden;
  background: var(--bg-surface);
  aspect-ratio: 1 / 1;
}
.detail-media img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.detail-info {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.detail-tags { display: flex; gap: 8px; flex-wrap: wrap; }
.detail-title {
  margin: 14px 0 10px;
  font-size: 22px;
  font-weight: 700;
  line-height: 1.35;
  color: var(--ink-primary);
}
.detail-price {
  color: var(--price-color);
  font-weight: 700;
  font-size: 16px;
  font-variant-numeric: tabular-nums;
}
.detail-price span { font-size: 30px; margin-left: 2px; }

.detail-seller {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 18px 0 16px;
  padding: 12px 14px;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
}
.seller-avatar {
  flex-shrink: 0;
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-weight: 600;
}
.seller-main { min-width: 0; flex: 1; }
.seller-name {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-primary);
}
.seller-credit { font-size: 12px; color: var(--ink-secondary); margin-top: 2px; }
.seller-verified {
  flex-shrink: 0;
  font-size: 11px;
  font-weight: 500;
  color: var(--ink-secondary);
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  background: var(--bg-surface);
}

.detail-desc {
  margin: 0 0 16px;
  font-size: 14px;
  line-height: 1.75;
  color: var(--ink-primary);
}

/* C3/C4 详情弹窗里的附加区 */
.detail-extra { border-top: 1px solid var(--border-hairline); }
.extra-title { font-size: 14px; font-weight: 600; color: var(--ink-primary); }
.extra-badge {
  margin-left: 8px;
  font-size: 11px;
  color: var(--ink-secondary);
  background: var(--bg-surface);
  border-radius: var(--radius-pill);
  padding: 2px 10px;
}
/* B3 商品评价 */
.rv-item { padding: 10px 0; border-top: 1px solid var(--border-hairline); }
.rv-item:first-of-type { border-top: none; }
.rv-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rv-name { font-size: 13px; font-weight: 600; color: var(--ink-primary); }
.rv-text { font-size: 13px; color: var(--ink-secondary); line-height: 1.6; margin: 6px 0 4px; }
.rv-time { font-size: 11px; color: var(--ink-muted); }
.rv-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--border-hairline);
}
.rv-stat { font-size: 12px; color: var(--ink-secondary); }

/* ---------- 确认订单弹窗 ---------- */
.order-goods {
  background: var(--bg-surface);
  padding: 12px;
  border-radius: var(--radius-card);
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}
.order-goods img { width: 72px; height: 72px; object-fit: cover; border-radius: 10px; }
.order-goods-title { font-weight: 600; margin-bottom: 6px; }
.order-goods-price { color: var(--price-color); font-size: 17px; font-weight: 700; }
.block-title { margin: 14px 0 8px; font-size: 14px; }
.addr-empty { color: var(--ink-muted); font-size: 13px; margin-bottom: 8px; }
.addr-item {
  padding: 12px;
  border: 1px solid var(--border-hairline);
  border-radius: 12px;
  margin-bottom: 8px;
  cursor: pointer;
  transition: border-color 180ms ease, background-color 180ms ease;
}
.addr-item:hover { border-color: var(--ink-primary); }
.addr-item.selected { border-color: var(--ink-primary); background: var(--bg-surface); }
.addr-name { font-weight: 600; }
.addr-detail { font-size: 13px; color: var(--ink-secondary); margin-top: 4px; }

/* ============================================================
   移动端适配（≤768px）
   ============================================================ */
@media (max-width: 768px) {
  .search-pill { margin-top: 0; }

  /* 分类：7 个横排会换行成 3 行、把首屏挤没，改成横向滚动一行 */
  .cate-bar {
    margin: 18px 0 16px;
    gap: 20px;
  }
  .cate-chip { padding-bottom: 12px; font-size: 13px; }

  /* 商品流：桌面 4 列 → 手机上两列瀑布 */
  .feed-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 20px 12px;
  }
  .goods-card__title { font-size: 13px; margin: 8px 0 3px; }
  .goods-card__meta { font-size: 12px; margin-bottom: 4px; }
  .goods-card__price span { font-size: 16px; }
  .goods-card .heart-btn { top: 8px; right: 8px; width: 30px; height: 30px; }

  /* 详情弹窗：左图右文改成上图下文 */
  .detail { grid-template-columns: minmax(0, 1fr); gap: 16px; }
  .detail-media { aspect-ratio: 4 / 3; }
  .detail-title { font-size: 18px; margin: 10px 0 6px; }
  .detail-price span { font-size: 24px; }
  .detail-seller { margin: 14px 0 12px; padding: 10px 12px; flex-wrap: wrap; }
  .detail-desc { font-size: 13px; }

  /* 评价区页脚：统计文字和按钮并排会换行错位，允许折行 */
  .rv-foot { flex-wrap: wrap; }
}

@media (max-width: 480px) {
  .feed-grid { gap: 16px 10px; }
  .cate-bar { gap: 16px; }
}
</style>

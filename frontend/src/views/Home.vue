<script setup>
import { getPages } from '../utils/pages.js'
import { computed, ref, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import request, { friendlyError } from '../api'
import { categories as categoryList, loadCategories } from '../categories'
import { useCurrentUser } from '../composables/useCurrentUser'
import { categoryIcon } from '../icons'
import { formatTime } from '../utils/format'
import { useAddressBook } from '../composables/useAddressBook'
import TemporaryAddressOptions from '../components/TemporaryAddressOptions.vue'
import { isRouteId } from '../utils/sessionPolicy'
import { goodsImageUrls, purchaseIntent } from '../utils/goodsIntent'
import { aiSearchAvailable, noteAiSearchRateLimit } from '../utils/aiSearchBackoff'
import { searchInputLength, searchInputError, mergeCatalogPages, catalogSearchMode, catalogFallbackAllowed } from '../utils/catalogSearch'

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
let searchSequence = 0
let currentSearch = null
const buying = ref(false)
let goodsIntentSequence = 0
onBeforeUnmount(() => { goodsIntentSequence++ })
const canTrade = goods => !!goods && goods.status === '在售' && goods.publiclyPurchasable !== false
// Search state belongs to the submitted query, never whatever is currently being typed.
const searchMode = ref('')
const submittedKeyword = ref('')
const submittedRaw = ref('')
const searchError = ref('')
const inputError = computed(() => searchInputError(keyword.value))
const inputLength = computed(() => searchInputLength(keyword.value))
const searchHasMore = ref(false)
const searchPage = ref(1)
const pendingInput = ref(false)
const isCurrentSearch = ctx => currentSearch === ctx && ctx.sequence === searchSequence && !ctx.controller.signal.aborted
function stopSearch() {
  ++searchSequence
  currentSearch?.controller.abort()
  currentSearch = null
}
onBeforeUnmount(stopSearch)

// 商品详情弹窗
const detailVisible = ref(false)
const detailGoods = ref(null)
const sellerName = ref('')
const sellerInfo = ref(null)
const detailPhotoIndex = ref(0)
const detailPhotos = computed(() => goodsImageUrls(detailGoods.value))

// 下单弹窗
const buyVisible = ref(false)
const buyGoods = ref(null)
const buyForm = ref({ receiver: '', phone: '', address: '' })
const addresses = useAddressBook()
const selectedAddress = ref(null)


// —— B3 商品评价：详情页展示这件宝贝收到的评分与评价 ——
const EMPTY_REVIEW_SUMMARY = { count: 0, avgScore: 0, fromBuyers: 0, fromSellers: 0 }
const goodsReviews = ref({ summary: { ...EMPTY_REVIEW_SUMMARY }, data: [] })

async function loadGoodsReviews(goodsId) {
  try {
    // silent：拿不到评价不影响详情展示，不该为此弹一条错误提示
    const { data } = await getPages(api, `/reviews/goods/${goodsId}`, { silent: true })
    if (detailGoods.value?.id !== goodsId) return
    goodsReviews.value = {
      summary: data.summary || { ...EMPTY_REVIEW_SUMMARY },
      data: data.data || []
    }
  } catch (e) {
    goodsReviews.value = { summary: { ...EMPTY_REVIEW_SUMMARY }, data: [] }
  }
}

function searchParams(ctx) {
  return {
    ...(ctx.category ? { category: ctx.category } : {}),
    ...(ctx.keyword ? { keyword: ctx.keyword } : {})
  }
}
function failSearch(ctx, error) {
  if (!isCurrentSearch(ctx)) return
  searchError.value = friendlyError(error?.response?.status, error?.response?.data,
    '搜索请求失败，请检查关键词或稍后重试')
  searchHasMore.value = false
}
async function loadKeyword(ctx) {
  if (!isCurrentSearch(ctx)) return
  loading.value = true
  try {
    const { data } = await getPages(api, '/goods', {
      params: searchParams(ctx), signal: ctx.controller.signal, silent: true
    })
    if (!isCurrentSearch(ctx)) return
    if (!Array.isArray(data)) throw new Error('Invalid catalog response')
    goodsList.value = mergeCatalogPages([], data, ctx.category)
    searchMode.value = ctx.keyword ? 'keyword' : ''
    searchHasMore.value = false
  } catch (error) {
    failSearch(ctx, error)
  } finally {
    if (isCurrentSearch(ctx)) loading.value = false
  }
}
async function fetchSearchPage(ctx, page) {
  if (!isCurrentSearch(ctx)) return
  loading.value = true
  try {
    const { data } = await api.get('/ai/search', {
      params: { ...searchParams(ctx), topK: 12, page },
      signal: ctx.controller.signal, silent: true
    })
    if (!isCurrentSearch(ctx)) return
    if (!data?.success || !Array.isArray(data.data)) throw new Error('Invalid catalog response')
    // The server's ranked union contains current DB matches even when AI returns
    // nonempty unrelated hits, or no hits. A genuine empty result stays empty.
    goodsList.value = mergeCatalogPages(page === 1 ? [] : goodsList.value, data.data, ctx.category)
    searchMode.value = catalogSearchMode(data)
    searchPage.value = page
    searchHasMore.value = data.hasMore === true
  } catch (error) {
    if (!isCurrentSearch(ctx)) return
    if (!catalogFallbackAllowed(error)) {
      failSearch(ctx, error)
      return
    }
    // Only a real rate limit starts cooldown. Unavailable AI/proxy falls back
    // to the same authoritative lexical ranking, never to a truncated query.
    if (error.response?.status === 429) noteAiSearchRateLimit(error.response.headers?.['retry-after'])
    await loadKeyword(ctx)
  } finally {
    if (isCurrentSearch(ctx)) loading.value = false
  }
}
function selectCategory(cate) {
  activeCategory.value = cate
  doSearch()
}
function onSearchInput() {
  // Changing the text while a search is in flight invalidates that request.
  if (loading.value && currentSearch && keyword.value !== currentSearch.raw) {
    stopSearch()
    loading.value = false
    searchHasMore.value = false
    pendingInput.value = true
  }
  if (searchError.value) searchError.value = ''
}
async function doSearch() {
  ++goodsIntentSequence
  stopSearch()
  const raw = keyword.value
  searchError.value = ''
  searchMode.value = ''
  searchHasMore.value = false
  searchPage.value = 1
  pendingInput.value = false
  goodsList.value = []
  submittedRaw.value = raw
  submittedKeyword.value = raw.trim()
  if (inputError.value) {
    // Preserve the whole input for correction; do not issue either HTTP request.
    searchError.value = inputError.value
    loading.value = false
    return
  }
  const ctx = {
    sequence: searchSequence, controller: new AbortController(), raw,
    keyword: raw.trim(), category: activeCategory.value === '全部' ? null : activeCategory.value
  }
  currentSearch = ctx
  loading.value = true
  if (!ctx.keyword || !aiSearchAvailable()) return loadKeyword(ctx)
  await fetchSearchPage(ctx, 1)
}
function loadMoreSearch() {
  if (loading.value || !searchHasMore.value || !currentSearch || pendingInput.value ||
      keyword.value !== currentSearch.raw || !isCurrentSearch(currentSearch)) return
  if (!aiSearchAvailable()) return loadKeyword(currentSearch)
  return fetchSearchPage(currentSearch, searchPage.value + 1)
}

// A visible card is only a prior snapshot. Before opening an actionable detail or
// checkout, ask the same-origin authoritative detail endpoint for current eligibility.
async function loadCurrentGoods(goods, requireTrade = false) {
  if (!goods?.id) return null
  try {
    const { data } = await api.get('/goods/' + goods.id, { silent: true })
    if (!data || data.id !== goods.id || (requireTrade && !canTrade(data))) return null
    return data
  } catch {
    return null
  }
}
function unavailableGoods() {
  ElMessage.warning('商品暂不可交易，可能已下架或卖家账号不可用，请刷新后重试')
  doSearch()
}
async function showDetail(goods, alreadyCurrent = false) {
  const sequence = ++goodsIntentSequence
  const current = alreadyCurrent ? goods : await loadCurrentGoods(goods)
  if (sequence !== goodsIntentSequence) return
  if (!current) { unavailableGoods(); return }
  goods = current
  detailGoods.value = goods
  detailPhotoIndex.value = 0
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
function loginForGoods(goods, action) {
  const intent = purchaseIntent(goods?.id, action)
  if (!intent) return
  detailVisible.value = false
  ElMessage.warning('请先登录')
  router.push({ path: '/login', query: { redirect: router.resolve({ path: '/', query: intent }).fullPath } })
}

async function contactSeller(goods, alreadyCurrent = false) {
  if (!canTrade(goods)) { ElMessage.warning('当前商品不可联系'); return }
  const sequence = ++goodsIntentSequence
  const current = alreadyCurrent ? goods : await loadCurrentGoods(goods, true)
  if (sequence !== goodsIntentSequence) return
  if (!canTrade(current)) { unavailableGoods(); return }
  goods = current
  const user = useCurrentUser()
  if (!user.value) {
    loginForGoods(goods, 'contact')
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

async function openBuy(goods, alreadyCurrent = false) {
  if (!canTrade(goods)) { ElMessage.warning('当前商品不可购买'); return }
  const sequence = ++goodsIntentSequence
  const current = alreadyCurrent ? goods : await loadCurrentGoods(goods, true)
  if (sequence !== goodsIntentSequence) return
  if (!canTrade(current)) { unavailableGoods(); return }
  goods = current
  const user = useCurrentUser()
  if (!user.value) {
    loginForGoods(goods, 'buy')
    return
  }
  if (goods.userId === user.value.id) { ElMessage.warning('当前商品不可购买'); return }
  buyGoods.value = goods
  selectedAddress.value = null
  buyForm.value = { receiver: '', phone: '', address: '' }
  buyVisible.value = true
}

function chooseAddress(idx) {
  if (buying.value || !addresses.value[idx]) return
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

  if (!/^[+0-9() -]{6,30}$/.test(phone) || receiver.length > 100 || address.length > 255) {
    ElMessage.warning('请检查收货人、电话格式和地址长度')
    return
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
    // The seller may have been suspended after the dialog opened. The backend
    // performs the transactional check; discard the stale checkout and refresh.
    if (e.response?.data?.code === 'SELLER_UNAVAILABLE') {
      buyVisible.value = false
      buyGoods.value = null
      doSearch()
    }
    // useApiRequest 已统一提示。
  } finally { buying.value = false }
}

onMounted(async () => {
  if (searchSequence === 0) doSearch()
  await loadCategories()
  openFromQuery()
})

// 从别处带 goodsId 跳过来时（如消息页的宝贝卡片），直接把详情弹窗打开
async function openFromQuery() {
  const goodsId = route.query.goodsId
  if (!isRouteId(goodsId)) return
  const intent = purchaseIntent(goodsId, route.query.action)
  try {
    const { data } = await api.get('/goods/' + goodsId, { silent: true })
    if (!data || data.id !== Number(goodsId)) throw new Error('Unavailable goods')
    if (route.path !== '/' || route.query.goodsId !== goodsId) return
    // Resume only an authenticated, explicitly requested opening action; never submit an order.
    if (intent && useCurrentUser().value) {
      const query = { ...route.query }
      delete query.goodsId
      delete query.action
      await router.replace({ path: '/', query })
      if (route.path !== '/') return
      if (intent.action === 'buy') openBuy(data, true)
      else contactSeller(data, true)
      return
    }
    showDetail(data, true)
  } catch {
    ElMessage.info('商品暂不可交易，可能已下架或卖家账号不可用')
  }
}

</script>

<template>
  <div class="home">
    <!-- 顶部黄色横幅 + 搜索（自定义校园元素） -->
    <section class="hero">
      <div class="hero-info">
        <h2 class="hero-title">同学，淘点好物再走吧 🎓</h2>
        <p class="hero-sub">校园里的二手宝贝 · 学长学姐放心转</p>
      </div>
      <div class="hero-search">
        <div class="search-input">
          <el-input v-model="keyword" placeholder="搜校园好物，比如 MacBook、高数书" size="large" clearable
            aria-describedby="catalog-search-limit" @input="onSearchInput"
            @keyup.enter="doSearch" @clear="doSearch" />
          <span id="catalog-search-limit" :class="['search-limit', { invalid: inputError }]">
            {{ inputLength }} / 500 字符
          </span>
        </div>
        <el-button type="primary" size="large" round @click="doSearch">搜一搜</el-button>
      </div>
    </section>

    <!-- 分类胶囊 -->
    <div class="cate-bar" role="group" aria-label="商品分类">
      <button v-for="c in categories" :key="c.name" type="button" class="cate-chip"
        :class="{ active: activeCategory === c.name }" :aria-pressed="activeCategory === c.name"
        @click="selectCategory(c.name)">
        <img loading="lazy" v-if="categoryIcon(c.name)" class="cate-icon" :src="categoryIcon(c.name)" alt="">
        <span v-else class="cate-emoji" aria-hidden="true">{{ c.emoji }}</span>
        <span>{{ c.name }}</span>
      </button>
    </div>

    <!-- 搜索链路提示：让"这次是怎么找到的"可见 -->
    <el-alert v-if="inputError || searchError" class="search-alert" type="warning" :closable="false"
      :title="inputError || searchError" />
    <p v-else-if="pendingInput" class="search-alert" role="status">关键词已修改，请重新搜索。</p>
    <div v-if="submittedKeyword && searchMode" class="search-mode" aria-live="polite">
      <span class="sm-tag" :class="searchMode">
        {{ searchMode === 'hybrid' ? '🤖 关键词 + 语义匹配' : '🔤 关键词匹配' }}
      </span>
      <span class="sm-count">{{ searchHasMore ? '已显示' : '共' }} {{ goodsList.length }} 件</span>
      <span class="sm-query" :title="submittedKeyword">搜索：{{ submittedKeyword }}</span>
    </div>

    <!-- 宝贝卡片流 -->
    <div class="feed" v-loading="loading">
      <el-empty v-if="!loading && !inputError && !searchError && !pendingInput && goodsList.length === 0"
        :description="submittedKeyword ? '没找到匹配的宝贝，换个说法试试' : '这个分类暂无宝贝，去看看别的吧'" />
      <div class="feed-grid">
        <div v-for="item in goodsList" :key="item.id" class="goods-card">
          <button type="button" class="gc-image-button" :aria-label="'查看' + item.title + '的详情'" @click="showDetail(item)">
            <img v-img-fallback loading="lazy" class="gc-img" :src="goodsImageUrls(item)[0]" alt="">
          </button>
          <div class="gc-body">
            <button type="button" class="gc-title" @click="showDetail(item)">{{ item.title }}</button>
            <div class="gc-tags">
              <span class="gc-tag gc-tag-school">🎓 校园面交</span>
              <span class="gc-tag gc-tag-student">学生自用</span>
            </div>
            <div class="gc-bottom">
              <div class="gc-price">¥<span class="gc-price-num">{{ item.price }}</span></div>
              <div class="gc-actions">
                <el-button size="small" round class="chat-btn" @click="contactSeller(item)">聊一聊</el-button>
                <el-button type="primary" size="small" round class="want-btn" @click="openBuy(item)">我想要</el-button>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div v-if="searchHasMore && !pendingInput && keyword === submittedRaw" class="search-more">
        <el-button :loading="loading" :disabled="loading" @click="loadMoreSearch">加载更多</el-button>
      </div>
    </div>
  </div>

  <!-- 宝贝详情 -->
  <el-dialog v-model="detailVisible" title="宝贝详情" width="560px" round>
    <div v-if="detailGoods" class="detail">
      <div class="detail-gallery">
        <img v-img-fallback class="detail-img" :src="detailPhotos[detailPhotoIndex]"
          :alt="detailPhotos.length ? detailGoods.title + '，图片 ' + (detailPhotoIndex + 1) : '暂无商品图片'">
        <template v-if="detailPhotos.length > 1">
          <div class="gallery-thumbnails" role="group" aria-label="查看商品图片">
            <button v-for="(photo, index) in detailPhotos" :key="index" type="button"
              class="gallery-thumbnail" :aria-pressed="detailPhotoIndex === index"
              :aria-label="'查看第 ' + (index + 1) + ' 张图片'" @click="detailPhotoIndex = index">
              <img v-img-fallback :src="photo" alt="">
            </button>
          </div>
          <p class="gallery-position" aria-live="polite">{{ detailPhotoIndex + 1 }} / {{ detailPhotos.length }}</p>
        </template>
      </div>
      <div class="detail-info">
        <div class="detail-price">¥<span>{{ detailGoods.price }}</span></div>
        <div class="detail-title">{{ detailGoods.title }}</div>
        <div class="detail-tags">
          <span class="gc-tag gc-tag-school">🎓 校园面交</span>
          <span class="gc-tag gc-tag-cate">{{ detailGoods.category }}</span>
        </div>
        <div class="detail-seller">
          卖家：{{ sellerName || '—' }}
          <el-tag v-if="sellerInfo?.verified" size="small" type="success" class="seller-tag">已实名</el-tag>
          <el-tag size="small" type="info" class="seller-tag">
            信用 {{ sellerInfo?.creditScore ?? 60 }} 分 · {{ sellerInfo?.creditLevel || '新用户' }}
          </el-tag>
        </div>
        <div class="detail-desc-title">宝贝描述</div>
        <p class="detail-desc">{{ detailGoods.description || '暂无描述' }}</p>

        <el-collapse class="detail-extra">
        <!-- B3 商品评价：买家评卖家 + 卖家评买家，双向可见 -->
          <el-collapse-item name="review">
            <template #title>
              <span class="extra-title">💬 商品评价</span>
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
      <span v-if="!canTrade(detailGoods)" class="seller-tag">商品暂不可交易</span>
      <el-button round :disabled="!canTrade(detailGoods)" @click="contactSeller(detailGoods)">联系卖家</el-button>
      <el-button type="primary" round :disabled="!canTrade(detailGoods)" @click="buyFromDetail">我想要</el-button>
    </template>
  </el-dialog>

  <!-- 确认订单 -->
  <el-dialog v-model="buyVisible" title="确认订单" width="520px">
    <div v-if="buyGoods" class="order-goods">
      <img v-img-fallback loading="lazy" :src="goodsImageUrls(buyGoods)[0]" alt="宝贝">
      <div class="order-goods-info">
        <div class="order-goods-title">{{ buyGoods.title }}</div>
        <div class="order-goods-price">¥{{ buyGoods.price }}</div>
      </div>
    </div>

    <h4 class="block-title">选择临时收货地址</h4>
    <p class="addr-empty">仅显示本标签页暂存的地址；刷新或退出后清空。提交订单时才提交所选收货信息。</p>
    <div v-if="addresses.length === 0" class="addr-empty">暂无临时地址，请填写本次订单地址</div>
    <TemporaryAddressOptions mode="checkout" :addresses="addresses" :selected-index="selectedAddress"
      :disabled="buying" @select="chooseAddress" />

    <h4 class="block-title">或填写本次订单地址</h4>
    <el-input v-model="buyForm.receiver" placeholder="收货人" style="margin-bottom: 10px" />
    <el-input v-model="buyForm.phone" placeholder="联系电话" style="margin-bottom: 10px" />
    <el-input v-model="buyForm.address" type="textarea" placeholder="详细地址" />

    <p class="order-payment-note">此操作仅创建待付款订单。平台仅支持模拟付款，不发生真实扣款，请在订单有效期内前往「我的订单」完成模拟付款。</p>
    <template #footer>
      <el-button round :disabled="buying" @click="buyVisible = false">取消</el-button>
      <el-button type="primary" round :loading="buying" @click="confirmOrder">创建订单</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.home { display: block; }

/* 顶部横幅 */
.hero {
  background: linear-gradient(120deg, #ffd21e 0%, #ffc400 60%, #ffb800 100%);
  border-radius: 16px;
  padding: 22px 26px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  box-shadow: 0 4px 14px rgba(255, 184, 0, 0.3);
}
.hero-title { font-size: 22px; color: var(--ink-color); font-weight: bold; }
.hero-sub { font-size: 13px; color: #6b5400; margin-top: 6px; }
.hero-search { display: flex; gap: 10px; flex: 1; max-width: 460px; min-width: 280px; }
.search-mode {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 4px 0;
}
.sm-tag {
  font-size: 12px;
  padding: 3px 10px;
  border-radius: 12px;
  background: #fff3c2;
  color: #8a6100;
}
.sm-tag.hybrid { background: #e8f3ff; color: #1a5fb4; }
.search-input { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 4px; }
.search-limit { font-size: 11px; color: #6b5400; text-align: right; }
.search-limit.invalid { color: #a12a25; font-weight: 600; }
.search-alert { margin: 10px 0; }
.sm-query { font-size: 12px; color: #666; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.search-more { text-align: center; margin: 18px 0; }
.sm-count { font-size: 12px; color: #999; }

/* C3/C4 详情弹窗里的附加区 */
.detail-extra { margin-top: 12px; }
.extra-title { font-size: 14px; font-weight: 600; color: var(--ink-color); }
.extra-badge {
  margin-left: 8px;
  font-size: 11px;
  color: #8a6100;
  background: #fff3c2;
  border-radius: 8px;
  padding: 1px 8px;
}
/* B3 商品评价 */
.rv-item { padding: 10px 0; border-top: 1px solid #f0f0f0; }
.rv-item:first-of-type { border-top: none; }
.rv-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rv-name { font-size: 13px; font-weight: 600; color: var(--ink-color); }
.rv-text { font-size: 13px; color: #555; line-height: 1.6; margin: 6px 0 4px; }
.rv-time { font-size: 11px; color: #bbb; }
.rv-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed #eee;
}
.rv-stat { font-size: 12px; color: #999; }
.extra-badge.score { background: #fff3c2; color: #8a6100; }
.seller-tag { margin-left: 6px; }
.hero-search :deep(.el-input__wrapper) { border-radius: 20px; }

/* 分类胶囊 */
.cate-bar {
  display: flex;
  gap: 10px;
  margin: 16px 0 18px;
  flex-wrap: wrap;
}
.cate-chip {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  background: #fff;
  border-radius: 20px;
  font-size: 14px;
  color: #333;
  cursor: pointer;
  border: 1px solid #f0f0f0;
  transition: all 0.2s;
  user-select: none;
}
.cate-chip:focus-visible, .gc-title:focus-visible, .gc-image-button:focus-visible, .gallery-thumbnail:focus-visible {
  outline: 2px solid #705600;
  outline-offset: -2px;
}
.cate-chip:hover { border-color: #ffd21e; background: #fffbea; }
.cate-chip.active {
  background: var(--ink-color);
  color: #ffd21e;
  border-color: var(--ink-color);
  font-weight: 600;
}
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

/* 宝贝卡片流 */
.feed { min-height: 300px; }
.feed-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(216px, 1fr));
  gap: 14px;
}
.goods-card {
  background: #fff;
  border-radius: 12px;
  overflow: hidden;
  cursor: pointer;
  transition: transform 0.2s, box-shadow 0.2s;
  border: 1px solid #f2f2f2;
}
.goods-card:hover {
  transform: translateY(-3px);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.08);
}
.gc-image-button, .gc-title {
  border: 0;
  padding: 0;
  width: 100%;
  text-align: left;
  background: transparent;
  cursor: pointer;
  font: inherit;
}
.gc-image-button { display: block; }
.gc-img {
  width: 100%;
  height: 175px;
  object-fit: cover;
  display: block;
  background: #eee;
}
.gc-body { padding: 10px 12px 12px; }
.gc-title {
  font-size: 14px;
  color: #222;
  line-height: 1.4;
  height: 40px;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  margin-bottom: 8px;
}
.gc-tags { display: flex; gap: 6px; margin-bottom: 8px; flex-wrap: wrap; }
.gc-tag {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 4px;
  line-height: 18px;
}
.gc-tag-school { background: #fff3c2; color: #8a6100; }
.gc-tag-student { background: #e8f7ee; color: #1a9e5c; }
.gc-tag-cate { background: #eef4ff; color: #3a6fd8; }
.gc-bottom { display: flex; justify-content: space-between; align-items: center; gap: 6px; }
.gc-actions { display: flex; gap: 6px; flex-shrink: 0; }
.gc-price { color: var(--price-color); font-weight: bold; font-size: 14px; white-space: nowrap; }
.gc-price-num { font-size: 19px; margin-left: 1px; }
.want-btn { padding: 6px 12px; }
.chat-btn { padding: 6px 10px; font-size: 12px; }

/* 详情弹窗 */
.detail { display: flex; gap: 16px; }
.detail-gallery { width: 200px; flex-shrink: 0; min-width: 0; }
.detail-img { display: block; width: 100%; height: 200px; object-fit: contain; border-radius: 12px; background: #eee; }
.gallery-thumbnails { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.gallery-thumbnail { padding: 2px; border-radius: 6px; border: 1px solid #d8d8d8; background: #fff; cursor: pointer; }
.gallery-thumbnail[aria-pressed="true"] { border: 2px solid #705600; padding: 1px; }
.gallery-thumbnail img { display: block; width: 46px; height: 46px; object-fit: contain; border-radius: 4px; }
.gallery-position { margin: 6px 0 0; font-size: 12px; color: #666; text-align: center; }
.detail-info { flex: 1; min-width: 0; }
.detail-price { color: var(--price-color); font-size: 16px; font-weight: bold; margin-bottom: 8px; }
.detail-price span { font-size: 24px; }
.detail-title { font-size: 17px; font-weight: bold; margin-bottom: 10px; line-height: 1.4; }
.detail-tags { display: flex; gap: 6px; margin-bottom: 10px; }
.detail-seller { font-size: 13px; color: #666; margin-bottom: 12px; }
.detail-desc-title { font-size: 13px; color: #666; margin-bottom: 6px; }
.detail-desc { font-size: 14px; line-height: 1.6; color: #333; }

/* 确认订单弹窗 */
.order-goods {
  background: #fffbea;
  padding: 12px;
  border-radius: 10px;
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}
.order-goods img { width: 72px; height: 72px; object-fit: cover; border-radius: 8px; }
.order-goods-title { font-weight: bold; margin-bottom: 6px; }
.order-payment-note { font-size: 13px; color: #6b5400; line-height: 1.6; }
.order-goods-price { color: var(--price-color); font-size: 17px; font-weight: bold; }
.block-title { margin: 14px 0 8px; font-size: 14px; }
.addr-empty { color: #999; font-size: 13px; margin-bottom: 8px; }

/* ============================================================
   移动端适配（≤768px）
   ============================================================ */
@media (max-width: 768px) {
  /* 横幅：桌面是「文字左 / 搜索右」，手机上改成上下堆叠 */
  .hero {
    padding: 16px;
    gap: 12px;
    border-radius: 12px;
    flex-direction: column;
    align-items: stretch;
  }
  .hero-title { font-size: 18px; }
  .hero-sub { font-size: 12px; }

  /* min-width: 280px 在 320px 屏上会让整行溢出（280 + 按钮 + gap > 320），必须解掉 */
  .hero-search {
    min-width: 0;
    max-width: none;
    width: 100%;
    gap: 8px;
  }
  /* 搜索框和按钮在窄屏上并排太挤，按钮收窄成一个图标式的短词 */
  .hero-search .el-button {
    flex: 0 0 auto;
    padding: 0 14px;
  }

  /* 分类胶囊：7 个横排会换行成 3 行、把首屏挤没，改成横向滚动一行 */
  .cate-bar {
    margin: 12px 0 14px;
    gap: 8px;
    flex-wrap: nowrap;
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
    scrollbar-width: none;
    /* 左右各留 2px 负边距补偿，让首尾胶囊贴边时不被裁掉圆角 */
    padding: 2px;
  }
  .cate-bar::-webkit-scrollbar { display: none; }
  .cate-chip {
    flex: 0 0 auto;         /* 不压缩，否则文字被挤成竖排 */
    padding: 7px 12px;
    font-size: 13px;
  }

  /* 商品流：桌面 auto-fill 最小 216px → 375px 上只能排 1 列，
     手机上要的是「两列瀑布」。148px 是实测能放下 ¥2899 这种价位的下限。 */
  .feed-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  /* 图片高度跟随宽度，不再是桌面固定的 175px（两列时卡片只有约 175px 宽） */
  .gc-img {
    height: auto;
    aspect-ratio: 1 / 1;
  }
  .gc-body { padding: 8px 9px 10px; }
  .gc-title { font-size: 13px; height: 36px; margin-bottom: 6px; }
  /* 标签在窄卡片上会折两行，去掉「学生自用」这类装饰性标签的换行压力 */
  .gc-tags { gap: 4px; margin-bottom: 6px; }
  .gc-tag { font-size: 10px; padding: 0 5px; line-height: 16px; }

  /* 价格 + 两个按钮在 ~165px 宽的卡片里放不下一行，改成上下两行：
     上排价格，下排两个等宽按钮（也顺带把点击区域做大了） */
  .gc-bottom {
    flex-direction: column;
    align-items: stretch;
    gap: 6px;
  }
  .gc-price { font-size: 13px; }
  .gc-price-num { font-size: 17px; }
  .gc-actions { gap: 6px; }
  .gc-actions .el-button {
    flex: 1;
    min-width: 0;
    margin-left: 0;
    padding: 6px 0;
  }
  .want-btn, .chat-btn { padding: 6px 0; font-size: 12px; }

  /* 详情弹窗：左图右文改成上图下文 */
  .detail { flex-direction: column; gap: 12px; }
  .detail-gallery { width: 100%; }
  .detail-img {
    width: 100%;
    height: auto;
    aspect-ratio: 1 / 1;
    max-height: 240px;
    border-radius: 10px;
  }
  .detail-title { font-size: 16px; }
  .detail-price span { font-size: 21px; }
  .detail-desc { font-size: 13px; }

  /* 评价区页脚：统计文字和按钮并排会换行错位，允许折行 */
  .rv-foot { flex-wrap: wrap; }
}

@media (max-width: 480px) {
  .hero-title { font-size: 16px; }
  .feed-grid { gap: 8px; }
  .gc-img { aspect-ratio: 1 / 1; }
  /* 小屏上「聊一聊」两个字 + 图标容易超宽，再收一档 */
  .want-btn, .chat-btn { font-size: 11.5px; }
}
</style>

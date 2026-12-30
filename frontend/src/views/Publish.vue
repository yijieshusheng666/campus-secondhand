<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import request, { AI_TIMEOUT, friendlyError } from '../api'
import { categories, loadCategories } from '../categories'
import { requestFailureMessage } from '../utils/httpPolicy'
import { useCurrentUser } from '../composables/useCurrentUser'
import { IMAGE_TYPES, DEFAULT_IMAGE_POLICY, normalizeGoodsImagePolicy, goodsUploadLimitsText, validateGoodsImages } from '../utils/goodsUploads'

const router = useRouter()

// 统一错误提示口径：网络/HTTP 错误由 useApiRequest 自动 ElMessage.error 并抛异常
const api = useApiRequest('操作失败，请稍后重试')

const form = reactive({ title: '', category: '', price: null, description: '' })
const fileList = ref([])
const uploadRef = ref(null)
const submitting = ref(false)
const imagePolicy = ref(DEFAULT_IMAGE_POLICY)
const imagePolicyLoading = ref(true)
const imageWarning = computed(() => goodsUploadLimitsText(imagePolicy.value))

// A4 智能定价建议
const priceHint = ref(null)
const priceLoading = ref(false)

// A3 图片识别
const recognizing = ref(false)

async function suggestPrice() {
  if (!form.title.trim()) {
    ElMessage.warning('先填商品标题，我才能找同类商品估价')
    return
  }
  priceLoading.value = true
  priceHint.value = null
  try {
    const { data } = await api.get('/ai/price-suggest', {
      params: { title: form.title, category: form.category, description: form.description }
    })
    if (data.available) {
      priceHint.value = data
    } else {
      ElMessage.info(data.message || '暂时估不出参考价')
    }
  } catch {
    // useApiRequest has already shown the appropriate structured failure once.
  } finally {
    priceLoading.value = false
  }
}

function useSuggestedPrice() {
  if (priceHint.value) {
    form.price = Number(priceHint.value.suggested)
    ElMessage.success('已填入建议价')
  }
}

function fileToBase64(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result).split(',')[1] || '')
    reader.onerror = reject
    reader.readAsDataURL(file)
  })
}

// A3：上传图片后交给多模态模型预填字段（未配置模型时会如实提示）
async function recognizeImage() {
  if (!fileList.value.length) {
    ElMessage.warning('请先上传一张商品图片')
    return
  }
  const raw = fileList.value[0].raw
  recognizing.value = true
  try {
    const image = await fileToBase64(raw)
    const { data } = await api.post('/ai/vision', { image, mime: raw.type || 'image/jpeg' },
      { timeout: AI_TIMEOUT, silent: true })
    if (!data.available) {
      ElMessage.info({ message: data.message || '图片识别暂不可用', duration: 4000 })
      return
    }
    if (data.title) form.title = data.title
    if (data.category) form.category = data.category
    const desc = [data.condition, data.description].filter(Boolean).join('，')
    if (desc) form.description = desc
    ElMessage.success(data.message || '已根据图片预填，请核对后再发布')
  } catch (e) {
    ElMessage.error('图片识别失败')
  } finally {
    recognizing.value = false
  }
}

// A6：发布前先过一遍内容风控，block 直接拦下，warn 让用户确认
async function checkContent() {
  try {
    // silent：风控服务不可用时按设计不阻塞发布（下面直接 return null），
    // 弹一条错误提示会让用户以为发布失败
    const { data } = await api.post('/ai/moderate', {
      title: form.title, description: form.description
    }, { timeout: AI_TIMEOUT, silent: true })
    return data
  } catch (e) {
    return null   // 风控服务不可用时不阻塞发布，后端还有兜底
  }
}

async function loadImagePolicy() {
  try {
    const { data } = await api.get('/goods/upload-policy', { silent: true })
    imagePolicy.value = normalizeGoodsImagePolicy(data)
    // If a stricter server policy arrives after selection, revalidate the current draft.
    onChange(null, fileList.value)
  } catch {
    // A conservative byte-exact default remains usable; the server validates every upload.
  } finally {
    imagePolicyLoading.value = false
  }
}

onMounted(async () => {
  const user = useCurrentUser()
  if (!user.value) {
    ElMessage.warning('请先登录')
    setTimeout(() => router.push('/login'), 800)
    return
  }
  await Promise.all([loadCategories(), loadImagePolicy()])
  if (!form.category && categories.value.length) {
    form.category = categories.value[0].name
  }
})
const warnedFiles = new WeakSet()

function onChange(_file, list) {
  const { accepted, rejected } = validateGoodsImages(list, imagePolicy.value)
  if (!rejected.length) return
  fileList.value = accepted
  let warn = false
  for (const file of rejected) {
    if (warnedFiles.has(file)) continue
    warnedFiles.add(file)
    warn = true
    if (file.url?.startsWith('blob:')) URL.revokeObjectURL(file.url)
  }
  if (warn) ElMessage.warning(imageWarning.value)
}

function onExceed() {
  ElMessage.warning('最多上传' + imagePolicy.value.maxImageCount + '张图片，请减少本次选择的图片数量或先移除旧图')
}

async function onPublish() {
  if (submitting.value || imagePolicyLoading.value) return
  if (validateGoodsImages(fileList.value, imagePolicy.value).rejected.length) {
    ElMessage.warning(imageWarning.value)
    return
  }
  // 价格必须显式判空，不能写 !form.price：输入框是 :min="0"（允许填 0 表示赠送），
  // 而 !0 为真，会把「0 元赠送」误判成「没填价格」直接拦下。
  const priceMissing = form.price === null || form.price === undefined || form.price === ''
  if (form.title.trim().length > 80 || form.description.trim().length > 1000 || form.price > 10000000) {
    ElMessage.warning('标题最多80字，描述最多1000字，价格不能超过1000万元')
    return
  }
  if (!form.title.trim() || priceMissing || !form.description.trim()) {
    ElMessage.warning('请填写完整信息')
    return
  }
  const user = useCurrentUser()
  if (!user.value) {
    ElMessage.warning('请先登录')
    setTimeout(() => router.push('/login'), 800)
    return
  }

  submitting.value = true
  // AI unavailable is not approval. Backend still applies rules and keeps listings pending manual audit.
  const risk = await checkContent()
  if (risk && risk.level === 'block') {
    ElMessage.error({ message: risk.message || '内容不符合规则', duration: 5000 })
    submitting.value = false
    return
  }
  if (risk && risk.level === 'warn') {
    try {
      await ElMessageBox.confirm(risk.message, '内容提醒', {
        type: 'warning', confirmButtonText: '我知道了，继续发布', cancelButtonText: '我去改改'
      })
    } catch {
      submitting.value = false
      return
    }
  }
  if (!risk || !risk.level) ElMessage.info('AI 审核暂不可用，商品提交后仍须人工审核，不会自动上架。')

  const formData = new FormData()
  formData.append('title', form.title.trim())
  formData.append('category', form.category)
  formData.append('price', form.price)
  formData.append('description', form.description.trim())
  fileList.value.forEach((f, i) => {
    if (f.raw && IMAGE_TYPES[f.raw.type]) formData.append('images', f.raw, 'image' + i + '.' + IMAGE_TYPES[f.raw.type])
  })

  try {
    // This call owns its message. Suppress the wrapper's automatic toast to avoid duplicates.
    const { data } = await api.post('/goods', formData, { silent: true })
    if (data.success) {
      // 发布后进入「待审核」，审核通过才会在首页展示
      let hint = '发布成功，等待管理员审核后上架'
      try {
        const matched = await request.get('/wanted/match-for-goods', {
          params: { goodsId: data.goodsId }
        })
        const count = matched.data?.data?.length || 0
        if (count > 0) {
          hint = `发布成功！有 ${count} 条求购需求正在找类似的宝贝（审核通过后上架，可在「求购」页查看）`
        }
      } catch (e) {
        // 撮合查询失败不影响发布结果
      }
      ElMessage.success({ message: hint, duration: hint.length > 6 ? 4000 : 2000 })
      router.push('/user')
    } else {
      ElMessage.error(friendlyError(400, data, '发布失败，请稍后重试'))
    }
  } catch (error) {
    const message = requestFailureMessage(error, '发布失败，请稍后重试')
    if (message) ElMessage.error(message)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="publish-page">
    <el-card class="publish-card">
      <el-form label-position="top" @submit.prevent="onPublish">
        <el-form-item label="商品标题">
          <el-input v-model="form.title" placeholder="请输入商品名称" />
        </el-form-item>
        <el-form-item label="商品分类">
          <el-select v-model="form.category" placeholder="请选择商品分类" style="width: 100%">
            <el-option v-for="c in categories" :key="c.name" :label="c.name" :value="c.name" />
          </el-select>
        </el-form-item>
        <el-form-item label="商品价格（元）">
          <div class="price-row">
            <el-input-number v-model="form.price" :min="0" :precision="2" :controls="false"
              placeholder="请输入出售价格" style="flex: 1" />
            <el-button :loading="priceLoading" @click="suggestPrice">🤖 参考价</el-button>
          </div>
          <div v-if="priceHint" class="price-hint" :class="{ coarse: priceHint.coarse }">
            {{ priceHint.message }}
            ｜区间 ¥{{ priceHint.low }} ~ ¥{{ priceHint.high }}
            <el-button size="small" text type="primary" @click="useSuggestedPrice">用这个价</el-button>
          </div>
          <div v-else class="field-tip">填好标题后点「参考价」，我按同类在售商品帮你估个价</div>
        </el-form-item>
        <el-form-item label="商品描述">
          <el-input v-model="form.description" type="textarea" :rows="4"
            placeholder="详细描述商品成色、使用情况等" />
        </el-form-item>
        <el-form-item :label="'商品图片（最多' + imagePolicy.maxImageCount + '张）'">
          <el-upload
            ref="uploadRef"
            v-model:file-list="fileList"
            list-type="picture-card"
            :auto-upload="false"
            multiple
            :disabled="submitting || imagePolicyLoading"
            :accept="imagePolicy.allowedMimeTypes.join(',')"
            :limit="imagePolicy.maxImageCount"
            :on-change="onChange"
            :on-exceed="onExceed"
          >
            <el-icon size="20"><span style="font-size: 22px">+</span></el-icon>
          </el-upload>
          <div class="field-tip">{{ imageWarning }}。第一张为封面图。</div>
          <!-- A3：交给多模态模型看图预填标题/分类/成色 -->
          <div class="ai-upload-row">
            <el-button size="small" :loading="recognizing" @click="recognizeImage">
              🤖 AI 识别图片并预填
            </el-button>
            <span class="field-tip" style="margin: 0">先用第一张图识别，结果请自行核对</span>
          </div>
        </el-form-item>
        <div class="submit-tip">提交后进入「待审核」，管理员审核通过后会在首页展示</div>
        <el-button type="primary" class="submit-btn" :loading="submitting" :disabled="imagePolicyLoading" @click="onPublish">提交发布</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<style scoped>
.field-tip { font-size: 12px; color: #bbb; margin-top: 4px; line-height: 1.5; }
.price-row { display: flex; gap: 10px; width: 100%; align-items: center; }
.price-hint { font-size: 12px; color: #1a5fb4; margin-top: 6px; line-height: 1.6; }
.price-hint.coarse { color: #b8860b; }
.ai-upload-row { display: flex; align-items: center; gap: 10px; margin-top: 8px; }
.publish-page { display: flex; justify-content: center; }
.publish-card { width: 100%; max-width: 640px; }
.submit-tip { font-size: 12px; color: #b8860b; margin-bottom: 8px; text-align: center; }
.submit-btn { width: 100%; }
</style>

<script setup>
import { ref, computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'

/**
 * 评价弹窗（双向共用）。
 * 买家在「我的订单」评价卖家，卖家在「售出记录」评价买家，只有文案不同。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  order: { type: Object, default: null },
  userId: { type: [Number, String], required: true },
  target: { type: String, default: '卖家' }   // '卖家' 或 '买家'
})
const emit = defineEmits(['update:modelValue', 'submitted'])

const reviewApi = useApiRequest('评价失败，请检查后端服务')

const form = ref({ score: 5, content: '' })
const submitting = ref(false)

const SCORE_TEXTS = ['很差', '较差', '一般', '满意', '非常满意']
const scoreText = computed(() => SCORE_TEXTS[form.value.score - 1] || '')

watch(() => props.modelValue, (open) => {
  if (open) form.value = { score: 5, content: '' }
})

function close() {
  emit('update:modelValue', false)
}

async function submit() {
  if (!form.value.score) {
    ElMessage.warning('请先给个星级')
    return
  }
  submitting.value = true
  try {
    const { data } = await reviewApi.post('/reviews', {
      orderId: props.order?.id,
      reviewerId: props.userId,
      score: form.value.score,
      content: form.value.content
    })
    if (data.success) {
      ElMessage.success(data.message || '评价已提交')
      close()
      emit('submitted')
    } else {
      ElMessage.error(data.message || '评价失败')
    }
  } catch {
    // useApiRequest 已统一提示过网络/HTTP 错误
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="评价交易" width="460px"
    @update:model-value="close">
    <div class="review-body">
      <div v-if="order" class="review-goods">
        <img v-if="order.goodsImage" class="review-thumb" :src="order.goodsImage" alt="">
        <div class="review-goods-main">
          <div class="review-goods-title">{{ order.goodsTitle }}</div>
          <div class="review-goods-meta">
            <template v-if="target === '买家' && order.buyerName">买家：{{ order.buyerName }} · </template>
            ¥{{ order.goodsPrice }}
          </div>
        </div>
      </div>

      <!-- 星级居中，文案单独一行（el-rate 自带的 show-text 是右侧横排） -->
      <div class="review-score">
        <el-rate v-model="form.score" size="large" />
        <div class="review-score-text">{{ scoreText }}</div>
      </div>

      <el-input v-model="form.content" type="textarea" :rows="4" maxlength="200" show-word-limit
        :placeholder="target === '卖家' ? '说说成色、沟通和发货速度吧（选填）' : '说说买家是否爽快、沟通是否顺畅（选填）'" />

      <p class="review-note">评价会累计到对方的信用分，请如实反馈。</p>
    </div>

    <template #footer>
      <el-button type="primary" class="review-submit" :loading="submitting" @click="submit">提交评价</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.review-body { display: flex; flex-direction: column; gap: 18px; }

.review-goods {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px;
  border-radius: var(--radius-card);
  background: var(--bg-surface);
}
.review-thumb {
  width: 48px;
  height: 48px;
  border-radius: 10px;
  object-fit: cover;
  flex-shrink: 0;
  background: #ffffff;
}
.review-goods-main { min-width: 0; }
.review-goods-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.review-goods-meta { font-size: 12px; color: var(--ink-secondary); margin-top: 2px; }

.review-score {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}
/* 星级放大到截图里的大红星；Element 的默认灰星换成品牌点缀色 */
.review-score :deep(.el-rate) { height: auto; }
.review-score :deep(.el-rate__icon) {
  font-size: 34px;
  margin-right: 8px;
}
.review-score :deep(.el-rate__decimal) { color: var(--price-color); }
.review-score-text {
  font-size: 13px;
  font-weight: 600;
  color: var(--price-color);
  min-height: 18px;
}

.review-note { font-size: 12px; color: var(--ink-muted); margin: 0; }

.review-submit {
  width: 100%;
  height: 46px;
  font-size: 15px;
}
</style>

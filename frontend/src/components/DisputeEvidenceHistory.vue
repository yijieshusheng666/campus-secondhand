<script setup>
import { computed } from 'vue'
import { formatTime } from '../utils/format'
import DisputeEvidenceImage from './DisputeEvidenceImage.vue'

const props = defineProps({ dispute: { type: Object, required: true } })
const evidence = computed(() => Array.isArray(props.dispute.evidence) ? props.dispute.evidence : [])
const labels = {
  description: '情况说明', delivery: '交付凭证说明', message: '站内聊天记录',
  image: '图片证据', ruling: '平台裁定', appeal: '申诉', appeal_response: '申诉复核意见'
}
function actorLabel(entry) {
  const d = props.dispute
  if (entry.authorId === d.initiatorId) return '买家：' + d.initiatorName
  if (entry.authorId === d.respondentId) return '卖家：' + d.respondentName
  return '平台'
}
</script>

<template>
  <section class="evidence-history" aria-label="纠纷证据和处理记录">
    <h4>证据与处理记录</h4>
    <el-empty v-if="!evidence.length" description="暂无已归档记录" :image-size="44" />
    <article v-for="entry in evidence" :key="entry.id" class="evidence-entry">
      <div class="entry-meta">
        <el-tag size="small" type="info">{{ labels[entry.kind] || '归档记录' }}</el-tag>
        <span>{{ actorLabel(entry) }}</span>
        <time>{{ formatTime(entry.submittedAt) }}</time>
      </div>
      <p v-if="entry.content" class="entry-content">{{ entry.content }}</p>
      <DisputeEvidenceImage v-if="entry.kind === 'image' && entry.imageUrl"
        :dispute-id="dispute.id" :evidence-id="entry.id" />
      <details v-if="entry.sha256" class="integrity">
        <summary>记录完整性校验（SHA-256）</summary>
        <code>{{ entry.sha256 }}</code>
      </details>
    </article>
  </section>
</template>
<style scoped>
.evidence-history { margin: 12px 0; text-align: left; }
.evidence-history h4 { margin: 6px 0; font-size: 14px; }
.evidence-entry { border: 1px solid var(--el-border-color-lighter); border-radius: 8px; padding: 10px; margin-bottom: 8px; }
.entry-meta { display:flex; align-items:center; flex-wrap:wrap; gap:8px; font-size:12px; color:#606266; }
.entry-meta time { margin-left:auto; }
.entry-content { white-space:pre-wrap; overflow-wrap:anywhere; margin:8px 0; color:var(--el-text-color-primary); }
.integrity { color:var(--el-text-color-secondary); font-size:12px; }
.integrity code { display:block; overflow-wrap:anywhere; margin: 5px 0; }
</style>

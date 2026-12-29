<script setup>
import { computed } from 'vue'
import { formatTime } from '../utils/format'
const props = defineProps({ dispute: { type: Object, required: true } })
const evidence = computed(() => Array.isArray(props.dispute.evidence) ? props.dispute.evidence : [])
const kindNames = { description: '情况说明', message: '聊天记录', delivery: '交付凭证', image: '图片凭证', appeal: '人工复核申诉', appeal_response: '管理员复核意见' }
function imagePath(value) {
  return typeof value === 'string' && /^\/api\/disputes\/[A-Za-z0-9_/-]+$/.test(value) ? value : ''
}
</script>
<template>
  <div class="evidence-list">
    <div v-if="dispute.evidenceDeadline" class="muted">提交截止：{{ formatTime(dispute.evidenceDeadline) }}</div>
    <div v-if="dispute.appealDeadline" class="muted">申诉截止：{{ formatTime(dispute.appealDeadline) }}</div>
    <span v-if="!evidence.length" class="muted">暂无补充证据</span>
    <article v-for="e in evidence" :key="e.id" class="evidence-row">
      <strong>{{ kindNames[e.kind] || '补充证据' }}</strong>
      <small>用户 #{{ e.authorId }} · {{ formatTime(e.submittedAt) }}</small>
      <p>{{ e.content || '（见附件）' }}</p>
      <div v-if="e.messageId" class="muted">消息记录 #{{ e.messageId }}</div>
      <img v-if="imagePath(e.imageUrl)" :src="imagePath(e.imageUrl)" alt="已提交的纠纷图片凭证" loading="lazy">
    </article>
  </div>
</template>
<style scoped>
.evidence-list { margin:10px 0; color:#555; font-size:13px; }
.evidence-row { border-left:3px solid #e6e8ea; padding:8px 12px; margin:6px 0; overflow-wrap:anywhere; }
.evidence-row p { white-space:pre-wrap; margin:6px 0; }
.evidence-row small { display:block; font-size:12px; color:#777; }
.evidence-row img { max-width:100%; max-height:260px; object-fit:contain; display:block; margin-top:8px; border-radius:6px; }
.muted { color:#777; font-size:12px; line-height:1.6; }
</style>

<script setup>
defineProps({
  page: { type: Number, required: true },
  size: { type: Number, required: true },
  count: { type: Number, required: true },
  hasNext: { type: Boolean, default: undefined },
  loading: Boolean
})
const emit = defineEmits(['change'])
</script>

<template>
  <div v-if="page > 1 || (hasNext ?? count >= size)" class="page-nav" aria-label="分页">
    <el-button :disabled="loading || page <= 1" @click="emit('change', page - 1)">上一页</el-button>
    <span>第 {{ page }} 页 · 本页 {{ count }} 条</span>
    <el-button :disabled="loading || !(hasNext ?? count >= size)" @click="emit('change', page + 1)">下一页</el-button>
  </div>
</template>

<style scoped>
.page-nav { display:flex; justify-content:center; align-items:center; gap:12px; flex-wrap:wrap; padding:16px 0 6px; font-size:13px; color:#666; }
</style>

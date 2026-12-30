<script setup>
import { ref, watch, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../api'
import { sessionRevision } from '../session'

const props = defineProps({
  disputeId: { type: [Number, String], required: true },
  evidenceId: { type: [Number, String], required: true }
})
const url = ref('')
const busy = ref(false)
let run = 0
function clear() {
  run++
  if (url.value) URL.revokeObjectURL(url.value)
  url.value = ''
  busy.value = false
}
watch(() => [props.disputeId, props.evidenceId, sessionRevision.value], clear)
onBeforeUnmount(clear)

async function reveal() {
  if (busy.value || url.value) return
  const d = String(props.disputeId), e = String(props.evidenceId)
  if (!/^[1-9]\d*$/.test(d) || !/^[1-9]\d*$/.test(e)) return
  const ticket = ++run
  busy.value = true
  try {
    // Construct the scoped, same-origin path. Never trust an arbitrary image URL from data.
    const { data } = await request.get('/disputes/' + d + '/evidence/' + e + '/image', {
      responseType: 'blob'
    })
    if (ticket !== run) return
    if (!(data instanceof Blob) || data.type !== 'image/png' || data.size < 1 || data.size > 12 * 1024 * 1024) {
      throw new Error('Invalid evidence image')
    }
    url.value = URL.createObjectURL(data)
  } catch (e) {
    if (ticket === run && e.code !== 'ERR_CANCELED') ElMessage.error('图片证据无法读取，请刷新权限或稍后重试')
  } finally {
    if (ticket === run) busy.value = false
  }
}
</script>

<template>
  <div class="evidence-image">
    <el-button v-if="!url" text type="primary" :loading="busy" @click="reveal">查看图片证据</el-button>
    <template v-else>
      <img :src="url" alt="已归档的纠纷图片证据" />
      <el-button text @click="clear">隐藏图片</el-button>
    </template>
  </div>
</template>
<style scoped>
.evidence-image { margin: 6px 0; }
.evidence-image img { display: block; max-width: 100%; max-height: 360px; object-fit: contain; margin-bottom: 6px; border: 1px solid var(--el-border-color); border-radius: 6px; }
</style>

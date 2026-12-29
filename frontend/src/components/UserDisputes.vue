<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import { formatTime } from '../utils/format'
import PageNav from './PageNav.vue'
import DisputeEvidence from './DisputeEvidence.vue'
const api = useApiRequest('纠纷操作失败')
const rows = ref([]), loading = ref(false), page = ref(1)
const PAGE_SIZE = 20
const dialog = ref(false), target = ref(null), kind = ref('description'), content = ref('')
const messageId = ref(''), evidenceFile = ref(null), submitting = ref(false)
const appealDialog = ref(false), appealContent = ref('')
async function load(next = page.value) {
  page.value = typeof next === 'number' ? next : 1
  loading.value = true
  try {
    const { data } = await api.get('/disputes', { params: { page: page.value, size: PAGE_SIZE } })
    rows.value = data.data || []
  } catch { rows.value = [] }
  finally { loading.value = false }
}
function openEvidence(row) {
  target.value = row
  kind.value = 'description'
  content.value = ''
  messageId.value = ''
  evidenceFile.value = null
  dialog.value = true
}
function selectFile(e) { evidenceFile.value = e.target.files?.[0] || null }
async function submitEvidence() {
  if (submitting.value || !target.value) return
  const text = content.value.trim()
  if (kind.value === 'image') {
    if (!evidenceFile.value || evidenceFile.value.size > 5 * 1024 * 1024
      || !['image/jpeg', 'image/png', 'image/gif'].includes(evidenceFile.value.type)) {
      ElMessage.warning('请选择5MB以内的 JPEG、PNG 或 GIF 图片')
      return
    }
  } else if (kind.value === 'message') {
    if (!/^[1-9]\d{0,15}$/.test(messageId.value) || !Number.isSafeInteger(Number(messageId.value))) {
      ElMessage.warning('请填写有效的站内消息编号')
      return
    }
  } else if (!text) {
    ElMessage.warning('请填写证据说明')
    return
  }
  submitting.value = true
  try {
    let result
    if (kind.value === 'image') {
      const form = new FormData()
      form.append('file', evidenceFile.value)
      form.append('content', text)
      result = await api.post('/disputes/' + target.value.id + '/evidence/image', form)
    } else {
      const payload = { kind: kind.value, content: text }
      if (kind.value === 'message') payload.messageId = Number(messageId.value)
      result = await api.post('/disputes/' + target.value.id + '/evidence', payload)
    }
    if (result.data.success) {
      dialog.value = false
      ElMessage.success('证据已提交，提交记录不可撤改')
      await load()
    } else ElMessage.error('证据提交失败，请确认截止时间和提交内容')
  } catch { /* useApiRequest reports expected errors. */ }
  finally { submitting.value = false }
}
function openAppeal(row) {
  target.value = row
  appealContent.value = ''
  appealDialog.value = true
}
async function appeal() {
  if (submitting.value || !target.value || !appealContent.value.trim()) return
  try {
    await ElMessageBox.confirm('申诉会追加到纠纷证据链，供管理员人工复核，不自动改变已裁定状态。', '提交申诉', { type: 'info' })
  } catch { return }
  submitting.value = true
  try {
    const { data } = await api.post('/disputes/' + target.value.id + '/appeal', { content: appealContent.value.trim() })
    if (data.success) {
      appealDialog.value = false
      ElMessage.success('申诉已提交')
      await load()
    } else ElMessage.error('申诉提交失败，请确认截止时间')
  } catch { /* Already displayed. */ }
  finally { submitting.value = false }
}
defineExpose({ reload: load })
onMounted(load)
</script>
<template>
  <el-card shadow="never" class="my-disputes" v-loading="loading">
    <h3>我的纠纷与证据</h3>
    <el-alert type="info" title="证据仅交易参与方和有权限的管理员可查看。裁定及申诉仅涉及模拟交易。" :closable="false" />
    <el-empty v-if="!loading && !rows.length" description="暂无纠纷" :image-size="60" />
    <article v-for="row in rows" :key="row.id" class="dispute">
      <strong>订单 #{{ row.orderId }} · {{ row.goodsTitle }}</strong>
      <el-tag size="small" :type="row.status === '待处理' ? 'warning' : 'info'">{{ row.status }}</el-tag>
      <p>{{ row.reason }}：{{ row.detail || '未填写说明' }}</p>
      <small>申请时间：{{ formatTime(row.createdAt) }}</small>
      <DisputeEvidence :dispute="row" />
      <p v-if="row.ruling">裁定：{{ row.ruling }} · {{ row.rulingNote }}</p>
      <el-button v-if="row.canAddEvidence" size="small" type="primary" plain @click="openEvidence(row)">补充证据</el-button>
      <el-button v-if="row.canAppeal" size="small" @click="openAppeal(row)">14日内申诉</el-button>
    </article>
    <PageNav :page="page" :size="PAGE_SIZE" :count="rows.length" :loading="loading" @change="load" />
    <el-dialog v-model="dialog" title="提交纠纷证据" width="460px">
      <el-form label-position="top">
        <el-form-item label="证据类型">
          <el-select v-model="kind" style="width:100%">
            <el-option label="情况说明" value="description"/><el-option label="站内消息记录" value="message"/>
            <el-option label="交付凭证" value="delivery"/><el-option label="图片凭证" value="image"/>
          </el-select>
        </el-form-item>
        <el-form-item v-if="kind === 'message'" label="站内消息编号"><el-input v-model="messageId" /></el-form-item>
        <el-form-item v-if="kind === 'image'" label="图片（5MB内）">
          <input type="file" accept="image/jpeg,image/png,image/gif" @change="selectFile">
        </el-form-item>
        <el-form-item label="说明（请避免提交无关个人信息）">
          <el-input v-model="content" type="textarea" :rows="4" maxlength="500" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="dialog = false">取消</el-button><el-button type="primary" :loading="submitting" @click="submitEvidence">提交证据</el-button></template>
    </el-dialog>
    <el-dialog v-model="appealDialog" title="提交人工复核申诉" width="460px">
      <el-input v-model="appealContent" type="textarea" :rows="5" maxlength="500" show-word-limit placeholder="说明原裁定存在的问题及证据" />
      <template #footer><el-button @click="appealDialog = false">取消</el-button><el-button type="primary" :loading="submitting" @click="appeal">提交申诉</el-button></template>
    </el-dialog>
  </el-card>
</template>
<style scoped>
.my-disputes { margin-top:16px; }
.my-disputes h3 { margin:0 0 12px; }
.dispute { padding:12px 0; border-bottom:1px solid #eee; }
.dispute strong { margin-right:10px; }
.dispute small { color:#888; }
.dispute p { white-space:pre-wrap; overflow-wrap:anywhere; color:#555; }
</style>

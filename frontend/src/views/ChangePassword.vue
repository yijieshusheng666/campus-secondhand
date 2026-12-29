<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request, { friendlyError } from '../api'
import { currentUser, clearSession } from '../session'
import { validStrongPassword } from '../utils/sessionPolicy'

const router = useRouter()
const form = reactive({ currentPassword: '', newPassword: '', confirm: '' })
const submitting = ref(false)
async function changePassword() {
  if (submitting.value) return
  if (!form.currentPassword || !validStrongPassword(form.newPassword) || form.confirm !== form.newPassword) {
    ElMessage.warning('请填写当前密码，新密码需为12–64位且包含字母和数字，两次输入必须一致')
    return
  }
  submitting.value = true
  try {
    const { data } = await request.post('/auth/change-password', {
      currentPassword: form.currentPassword, newPassword: form.newPassword
    })
    if (!data.success) {
      ElMessage.error('密码修改失败，请检查当前密码和新密码要求')
      return
    }
    clearSession()
    ElMessage.success('密码已修改，请重新登录')
    await router.replace('/login')
  } catch (e) {
    ElMessage.error(friendlyError(e.response?.status, e.response?.data, '密码修改失败，请稍后重试'))
  } finally {
    Object.assign(form, { currentPassword: '', newPassword: '', confirm: '' })
    submitting.value = false
  }
}
</script>

<template>
  <div class="password-page">
    <el-card shadow="never">
      <h2>{{ currentUser?.mustChangePassword ? '首次登录 · 修改密码' : '修改密码' }}</h2>
      <p>新密码至少12位、包含字母和数字，修改后旧会话全部失效，请重新登录。</p>
      <el-form label-position="top" @submit.prevent="changePassword">
        <el-form-item label="当前密码"><el-input v-model="form.currentPassword" type="password" autocomplete="current-password" show-password /></el-form-item>
        <el-form-item label="新密码"><el-input v-model="form.newPassword" type="password" autocomplete="new-password" show-password /></el-form-item>
        <el-form-item label="确认新密码"><el-input v-model="form.confirm" type="password" autocomplete="new-password" show-password /></el-form-item>
        <el-button native-type="submit" :loading="submitting" type="primary" style="width:100%">保存新密码</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<style scoped>
.password-page { max-width: 430px; margin: 36px auto; padding: 0 10px; }
.password-page p { line-height: 1.6; color: #666; }
</style>

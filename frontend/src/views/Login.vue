<script setup>
import { ref, reactive } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useApiRequest } from '../composables/useApiRequest'
import { setUser } from '../session'
import { safeReturnPath, validStrongPassword } from '../utils/sessionPolicy'

const router = useRouter()
const route = useRoute()
const submitting = ref(false)
const activeTab = ref('login')
const loginForm = reactive({ stuid: '', password: '' })
const regForm = reactive({ username: '', stuid: '', password: '' })

// 统一错误提示口径：网络/HTTP 错误由 useApiRequest 自动 ElMessage.error
// 并抛异常，业务字段失败（data.success=false）由调用方处理
const loginApi = useApiRequest('登录失败，请重试')
const registerApi = useApiRequest('注册失败，请重试')

async function onLogin() {
  if (submitting.value) return
  if (!loginForm.stuid.trim() || !loginForm.password) {
    ElMessage.warning('请输入账号和密码')
    return
  }
  const params = new URLSearchParams()
  params.append('stuid', loginForm.stuid.trim())
  params.append('password', loginForm.password)
  submitting.value = true
  try {
    const { data } = await loginApi.post('/login', params)
    if (!data.success) {
      ElMessage.error(data.msg || data.message || '登录失败')
      return
    }
    // Cookie issued by the server stays HttpOnly; only presentation fields enter memory.
    setUser(data.user)
    ElMessage.success('登录成功')
    router.replace(data.user?.mustChangePassword || data.mustChangePassword ? '/change-password' : safeReturnPath(route.query.redirect))
  } catch {
    // useApiRequest 已统一提示。
  } finally {
    loginForm.password = ''
    submitting.value = false
  }
}

async function onRegister() {
  if (submitting.value) return
  if (!regForm.username.trim() || !regForm.stuid.trim() || !regForm.password) {
    ElMessage.warning('请填写完整信息')
    return
  }
  const params = new URLSearchParams()
  params.append('username', regForm.username.trim())
  params.append('stuid', regForm.stuid.trim())
  if (!validStrongPassword(regForm.password)) {
    ElMessage.warning('密码须为12–64位并包含字母和数字')
    return
  }
  params.append('password', regForm.password)
  submitting.value = true
  try {
    const { data } = await registerApi.post('/register', params)
    if (!data.success) {
      ElMessage.error(data.message || '注册失败')
      return
    }
    ElMessage.success('注册成功，请登录')
    activeTab.value = 'login'
    loginForm.stuid = regForm.stuid
  } catch {
    // 同上：网络/HTTP 错误已被 useApiRequest 处理
  } finally {
    regForm.password = ''
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <el-tabs v-model="activeTab">
        <el-tab-pane label="用户登录" name="login">
          <el-form label-position="top" @submit.prevent="onLogin">
            <el-form-item label="账号">
              <el-input v-model="loginForm.stuid" placeholder="请输入学号" />
            </el-form-item>
            <el-form-item label="密码">
              <el-input v-model="loginForm.password" type="password" placeholder="请输入密码" autocomplete="current-password" show-password
                @keyup.enter="onLogin" />
            </el-form-item>
            <el-button type="primary" class="submit-btn" :loading="submitting" @click="onLogin">登录</el-button>
          </el-form>
        </el-tab-pane>

        <el-tab-pane label="用户注册" name="register">
          <el-form label-position="top" @submit.prevent="onRegister">
            <el-form-item label="用户名">
              <el-input v-model="regForm.username" placeholder="请输入用户名" />
            </el-form-item>
            <el-form-item label="学号">
              <el-input v-model="regForm.stuid" placeholder="请输入学号" />
            </el-form-item>
            <el-form-item label="密码">
              <el-input v-model="regForm.password" type="password" placeholder="12–64位，包含字母和数字" autocomplete="new-password" show-password
                @keyup.enter="onRegister" />
            </el-form-item>
            <el-button type="primary" class="submit-btn" :loading="submitting" @click="onRegister">注册</el-button>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
.login-card {
  width: 100%;
  max-width: 400px;
  box-sizing: border-box;
  background: #ffffff;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
  padding: 24px 28px 28px;
}
.submit-btn { width: 100%; margin-top: 8px; }

@media (max-width: 768px) {
  .login-page { padding: 20px 0; }
  .login-card { padding: 18px 16px 20px; }
}
</style>

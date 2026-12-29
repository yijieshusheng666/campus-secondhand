<script setup>
/**
 * 分类管理：维护商品分类（名称 / emoji / 排序）。
 * 分类存于 categories 表，前台首页、发布页的动态分类都读这里维护的数据。
 */
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request, { friendlyError } from '../../api'
import { loadCategories } from '../../categories'

const rows = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive({ id: null, name: '', emoji: '', sortOrder: 0 })

async function load() {
  loading.value = true
  try {
    const { data } = await request.get('/categories')
    rows.value = Array.isArray(data) ? data : []
  } catch (e) {
    rows.value = []
  } finally {
    loading.value = false
  }
}

function errorMessage(e, fallback) {
  return friendlyError(e?.response?.status, e?.response?.data, fallback)
}

function openCreate() {
  form.id = null
  form.name = ''
  form.emoji = '📦'
  form.sortOrder = rows.value.length ? Math.max(...rows.value.map(r => r.sortOrder || 0)) + 1 : 0
  dialogVisible.value = true
}

function openEdit(row) {
  form.id = row.id
  form.name = row.name
  form.emoji = row.emoji || ''
  form.sortOrder = row.sortOrder ?? 0
  dialogVisible.value = true
}

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('请填写分类名称')
    return
  }
  saving.value = true
  const payload = {
    name: form.name.trim(),
    emoji: form.emoji.trim(),
    sortOrder: Number(form.sortOrder) || 0
  }
  try {
    const { data } = form.id
      ? await request.put(`/admin/categories/${form.id}`, payload)
      : await request.post('/admin/categories', payload)
    if (data.success) {
      ElMessage.success(data.message || '保存成功')
      dialogVisible.value = false
      await load()
      await loadCategories(true)
    } else {
      ElMessage.error(data.message || '保存失败')
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败，请稍后重试'))
  } finally {
    saving.value = false
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除分类「${row.name}」吗？该分类下还有商品时不能删除。`, '删除分类', { type: 'warning' })
  } catch { return }
  try {
    const { data } = await request.delete(`/admin/categories/${row.id}`)
    if (data.success) {
      ElMessage.success(data.message || '分类已删除')
      await load()
      await loadCategories(true)
    } else {
      ElMessage.error(data.message || '删除失败')
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '删除失败，请稍后重试'))
  }
}

function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : '—'
}

onMounted(load)
</script>

<template>
  <div>
    <div class="panel">
      <div class="toolbar">
        <el-button type="primary" @click="openCreate">新增分类</el-button>
        <el-button @click="load">刷新</el-button>
        <span class="grow" />
        <span class="count">共 {{ rows.length }} 个分类</span>
      </div>

      <div class="table-wrap">
        <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有分类">
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column label="分类" min-width="180">
            <template #default="{ row }">
              <span class="cat-emoji">{{ row.emoji || '📦' }}</span>
              <span class="cat-name">{{ row.name }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="sortOrder" label="排序" width="90" align="center" />
          <el-table-column label="商品数" width="90" align="center">
            <template #default="{ row }">{{ row.goodsCount ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="创建时间" width="150">
            <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="140" align="right" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text type="primary" @click="openEdit(row)">编辑</el-button>
              <el-button size="small" text type="danger" @click="remove(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>

    <el-dialog v-model="dialogVisible" :title="form.id ? '编辑分类' : '新增分类'" width="420px">
      <el-form label-position="top" @submit.prevent="save">
        <el-form-item label="分类名称">
          <el-input v-model="form.name" placeholder="例如：图书教材" maxlength="20" show-word-limit />
        </el-form-item>
        <el-form-item label="图标 emoji（首页胶囊没有专属图片时显示）">
          <el-input v-model="form.emoji" placeholder="例如：📚" maxlength="8" />
        </el-form-item>
        <el-form-item label="排序（数字越小越靠前）">
          <el-input-number v-model="form.sortOrder" :min="0" :max="999" />
        </el-form-item>
        <p v-if="form.id" class="rename-tip">改名会同步更新该分类下商品与求购里保存的分类名。</p>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.panel {
  background: #ffffff;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-card);
  padding: 18px 20px;
  margin-bottom: 16px;
}
.toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }
.grow { flex: 1; }
.count { font-size: 12px; color: var(--ink-muted); }
.table-wrap { overflow-x: auto; }
.cat-emoji { font-size: 18px; margin-right: 8px; vertical-align: middle; }
.cat-name { font-size: 13px; color: var(--ink-primary); font-weight: 500; }
.rename-tip { font-size: 12px; color: var(--ink-secondary); margin: 0; line-height: 1.6; }

@media (max-width: 768px) {
  .panel { padding: 14px 16px; }
}
</style>

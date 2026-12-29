<script setup>
defineProps({ forbidden: Boolean })
</script>

<template>
  <section class="error-page">
    <el-empty :description="forbidden ? '403 · 无权访问此页面' : '404 · 这个页面不存在'">
      <router-link to="/"><el-button type="primary" round>返回首页</el-button></router-link>
    </el-empty>
  </section>
</template>

<style scoped>
.error-page { background: #fff; border-radius: 14px; padding: 42px 18px; margin: 22px auto; max-width: 660px; }
</style>

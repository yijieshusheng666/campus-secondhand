<script setup>
import { useRouter } from 'vue-router'

defineProps({ active: { type: String, required: true } })

const router = useRouter()
const tabs = [
  { key: 'mine', label: '我要求购', path: '/wanted' },
  { key: 'square', label: '求购广场', path: '/wanted/square' }
]
</script>

<template>
  <div class="tabs">
    <div v-for="t in tabs" :key="t.key" class="tab" :class="{ active: t.key === active }"
      @click="router.push(t.path)">{{ t.label }}</div>
  </div>
</template>

<style scoped>
.tabs {
  display: inline-flex;
  background: var(--bg-surface);
  border-radius: var(--radius-pill);
  padding: 4px;
}
.tab {
  padding: 7px 18px;
  font-size: 13px;
  color: var(--ink-secondary);
  border-radius: var(--radius-pill);
  cursor: pointer;
  transition: background-color 180ms ease, color 180ms ease, box-shadow 200ms ease;
  user-select: none;
  white-space: nowrap;
}
.tab:hover { color: var(--ink-primary); }
.tab.active {
  background: #ffffff;
  color: var(--ink-primary);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}
</style>

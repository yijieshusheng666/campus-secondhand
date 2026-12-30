<script setup>
import { ref, useId } from 'vue'

// Both screens render the same in-memory address data. The component only emits
// an index; it never copies addresses into props on a DOM node, storage, or a request.
const props = defineProps({
  addresses: { type: Array, required: true },
  selectedIndex: { type: Number, default: null },
  mode: { type: String, default: 'checkout', validator: value => ['checkout', 'edit'].includes(value) },
  disabled: { type: Boolean, default: false }
})
const emit = defineEmits(['select', 'remove'])
const radioName = 'temporary-address-' + useId()
const editList = ref(null)

function choose(index) {
  if (!props.disabled && props.addresses[index]) emit('select', index)
}

function remove(index) {
  if (!props.disabled && props.mode === 'edit' && props.addresses[index]) emit('remove', index)
}

// A confirmed deletion removes its focused control. Restore focus to a nearby
// edit button, without selecting it or changing a draft.
function focusEdit(index) {
  const button = editList.value?.querySelectorAll('.address-edit-button')[index]
  if (!button || button.disabled) return false
  button.focus()
  return document.activeElement === button
}
defineExpose({ focusEdit })
</script>

<template>
  <!-- Editing and deletion are distinct native buttons; no nested controls. -->
  <div v-if="mode === 'edit' && addresses.length" ref="editList" class="address-options" role="group" aria-label="编辑临时收货地址">
    <div v-for="(addr, idx) in addresses" :key="idx" class="addr-item address-edit-row"
      :class="{ active: selectedIndex === idx }">
      <button type="button" class="address-edit-button" :disabled="disabled"
        :aria-pressed="selectedIndex === idx" @click="choose(idx)">
        <span class="address-sr-only">编辑第{{ idx + 1 }}条临时地址：</span>
        <span class="address-short">{{ addr.receiver }} {{ addr.phone }}</span>
        <span class="addr-detail">{{ addr.address }}</span>
      </button>
      <button type="button" class="address-delete-button" :disabled="disabled"
        :aria-label="'删除第' + (idx + 1) + '条临时地址'" @click="remove(idx)">删除</button>
    </div>
  </div>

  <!-- Native radios supply checked semantics, a single group Tab stop and arrow navigation. -->
  <fieldset v-else-if="mode === 'checkout' && addresses.length" class="address-options address-choice-group" :disabled="disabled">
    <legend class="address-sr-only">选择临时收货地址</legend>
    <label v-for="(addr, idx) in addresses" :key="idx" class="addr-item address-choice-row"
      :class="{ selected: selectedIndex === idx }">
      <input class="address-radio" type="radio" :name="radioName" :value="idx"
        :checked="selectedIndex === idx" @change="choose(idx)">
      <span class="address-summary">
        <span class="address-sr-only">第{{ idx + 1 }}条临时地址：</span>
        <span class="address-short">{{ addr.receiver }} {{ addr.phone }}</span>
        <span class="addr-detail">{{ addr.address }}</span>
      </span>
    </label>
  </fieldset>
</template>

<style scoped>
.address-options { min-width: 0; width: 100%; border: 0; margin: 0; padding: 0; }
.addr-item {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  box-sizing: border-box;
  border: 1px solid #ddd;
  border-radius: 8px;
  margin-bottom: 8px;
  font-size: 14px;
}
.addr-item.active, .addr-item.selected { border-color: #d1a800; background: #fffbea; }
.address-edit-row { justify-content: space-between; padding: 0 6px 0 0; }
.address-edit-button {
  display: block;
  flex: 1 1 auto;
  min-width: 0;
  align-self: stretch;
  margin: 0;
  padding: 10px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  text-align: left;
  font: inherit;
  color: inherit;
  cursor: pointer;
}
.address-edit-button:hover:not(:disabled) { background: #fffbea; }
.address-delete-button {
  flex: 0 0 auto;
  padding: 8px 6px;
  min-height: 36px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #b42318;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.address-delete-button:hover:not(:disabled) { background: #fef0f0; text-decoration: underline; }
.address-choice-row { padding: 10px; cursor: pointer; border-radius: 10px; }
.address-choice-row:hover { border-color: #d1a800; }
.address-radio { flex: 0 0 auto; width: 18px; height: 18px; margin: 0; accent-color: #806000; cursor: pointer; }
.address-summary { flex: 1; min-width: 0; }
.address-short, .addr-detail { display: block; overflow-wrap: anywhere; }
.address-choice-row .address-short { font-weight: 600; }
.addr-detail { font-size: 13px; color: #666; margin-top: 3px; }
.address-sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}
.address-edit-button:focus-visible, .address-delete-button:focus-visible, .address-radio:focus-visible {
  outline: 2px solid #705600;
  outline-offset: -2px;
}
.address-choice-row:focus-within { outline: 2px solid #705600; outline-offset: -2px; }
button:disabled, input:disabled { cursor: default; }
</style>

<script setup lang="ts">
import { ref, useId, watchEffect } from "vue";
import { X } from "lucide-vue-next";

const props = defineProps<{ open: boolean; title: string; busy?: boolean; wide?: boolean }>();
const emit = defineEmits<{ close: [] }>();
const dialog = ref<HTMLDialogElement>();
const titleId = useId();

watchEffect(() => {
  const element = dialog.value;
  if (!element) return;
  if (props.open && !element.open) element.showModal();
  if (!props.open && element.open) element.close();
});

function close(): void {
  if (!props.busy) emit("close");
}
</script>

<template>
  <dialog ref="dialog" class="admin-dialog" :class="{ 'admin-dialog-wide': wide }" :aria-labelledby="titleId" @cancel.prevent="close">
    <header><h2 :id="titleId">{{ title }}</h2><button type="button" aria-label="关闭" :disabled="busy" @click="close"><X :size="18" /></button></header>
    <div class="admin-dialog-body"><slot v-if="open" /></div>
  </dialog>
</template>

<style scoped>
.admin-dialog { width: min(620px, calc(100% - 28px)); max-height: calc(100dvh - 28px); border: 1px solid var(--line); border-radius: 14px; color: var(--text); background: #fff; padding: 0; box-shadow: 0 20px 80px #192e2450; }
.admin-dialog-wide { width: min(880px, calc(100% - 28px)); }
.admin-dialog::backdrop { background: #12271d9e; }
.admin-dialog > header { display: flex; align-items: center; justify-content: space-between; gap: 10px; position: sticky; z-index: 1; top: 0; padding: 12px 16px; border-bottom: 1px solid var(--line); background: #fff; }
.admin-dialog header button { display: inline-grid; place-items: center; width: 35px; height: 35px; padding: 0; color: var(--muted); }
.admin-dialog h2 { margin: 0; overflow-wrap: anywhere; }
.admin-dialog-body { padding: 16px; }
</style>

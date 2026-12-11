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

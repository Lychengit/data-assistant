<script setup lang="ts">
import { computed, ref } from "vue";

const props = defineProps<{ atMs: number; label: string; timeZone?: string; alwaysVisible?: boolean }>();
const open = ref(false);

const date = computed(() => new Date(props.atMs));
const shortTime = computed(() => new Intl.DateTimeFormat("zh-CN", {
  hour: "2-digit", minute: "2-digit", hour12: false, timeZone: props.timeZone
}).format(date.value));
const fullTime = computed(() => new Intl.DateTimeFormat("zh-CN", {
  year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit",
  second: "2-digit", hour12: false, timeZone: props.timeZone, timeZoneName: "short"
}).format(date.value));
</script>

<template>
  <span class="message-time" :class="{ 'time-open': open }">
    <button type="button" :aria-label="`${label}时间 ${fullTime}`" :aria-expanded="open"
      @click="open = !open" @blur="open = false" @keydown.esc="open = false">
      <time :datetime="date.toISOString()">{{ alwaysVisible ? label + ' ' : '' }}{{ shortTime }}</time>
    </button>
    <span class="message-time-tooltip" aria-hidden="true">{{ label }} {{ fullTime }}</span>
  </span>
</template>

<style scoped>
.message-time { white-space: normal; }
button {
  border: 0; background: transparent; padding: 2px 4px; border-radius: 4px; cursor: pointer;
  color: var(--chat-muted); font-size: 12px; font-variant-numeric: tabular-nums;
}
button:focus-visible { outline: 2px solid var(--chat-accent); outline-offset: 1px; }
.message-time-tooltip {
  visibility: hidden; position: absolute; z-index: 2; margin-top: 22px; inset-inline-start: 0;
  border-radius: 5px; padding: 4px 8px; max-width: min(240px, 80vw); width: max-content;
  background: #25382e; color: #fff; font-size: 12px; line-height: 1.35; pointer-events: none;
}
.message-time { position: relative; display: inline-flex; align-items: flex-start; }
.time-open .message-time-tooltip, .message-time:has(button:focus-visible) .message-time-tooltip { visibility: visible; }
@media (hover: none), (pointer: coarse) {
  .message-time { flex-direction: column; }
  button { min-height: 32px; min-width: 44px; }
  .message-time-tooltip { display: none; position: static; margin-top: 0; }
  .time-open .message-time-tooltip, .message-time:has(button:focus-visible) .message-time-tooltip {
    display: block;
  }
}
</style>

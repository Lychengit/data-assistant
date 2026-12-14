import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from "vue";
import { personalState, type PersonalState } from "@/api/personal";

/** 只保留当前聊天的功能与使用状态。切换会话、注销或读取失败后不沿用旧权限和技能。 */
export function usePersonalState(sessionId: Ref<string | null>) {
  const personal = ref<PersonalState | null>(null);
  const personalFailed = ref(false);
  let request: AbortController | undefined;
  let disposed = false;

  async function refreshPersonal(): Promise<void> {
    if (disposed) return;
    request?.abort();
    const current = request = new AbortController();
    personalFailed.value = false;
    try {
      const state = await personalState(sessionId.value, current.signal);
      if (!current.signal.aborted) personal.value = state;
    } catch {
      if (current.signal.aborted) return;
      personal.value = null;
      personalFailed.value = true;
    }
  }

  function visible(): void {
    if (!document.hidden) void refreshPersonal();
  }
  watch(sessionId, () => {
    personal.value = null;
    void refreshPersonal();
  }, { flush: "sync" });
  onMounted(() => document.addEventListener("visibilitychange", visible));
  onBeforeUnmount(() => {
    disposed = true;
    request?.abort();
    document.removeEventListener("visibilitychange", visible);
  });

  return {
    personal,
    personalFailed,
    refreshPersonal,
    memoryAvailable: computed(() => personal.value?.features.includes("USER_MEMORY") ?? false),
    skillsAvailable: computed(() => personal.value?.features.includes("PERSONAL_SKILL") ?? false),
    plansAvailable: computed(() => personal.value?.features.includes("SCHEDULED_TASK") ?? false),
  };
}

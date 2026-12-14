<script setup lang="ts">
import { computed, ref } from "vue";
import { useRouter } from "vue-router";
import { Archive, ArchiveRestore, ArrowUpRight, BookMarked, ChartNoAxesCombined, ChevronDown, Clock3, LogOut, MessageSquare, Plus, Search, Settings2, Sparkles, UserRoundCog, X } from "lucide-vue-next";
import type { SessionSummary } from "@/api/agent";
import { auth, isAdmin, logout } from "@/stores/auth";

const props = defineProps<{
  sessions: SessionSummary[];
  selected: string | null;
  loaded: boolean;
  failed: boolean;
  archiving: string | null;
  navigationLocked: boolean;
  memoryAvailable: boolean;
  skillsAvailable: boolean;
  drawer?: boolean;
}>();
const emit = defineEmits<{
  new: [];
  open: [id: string];
  archive: [item: SessionSummary];
  retry: [];
  close: [];
  personal: [kind: "preference" | "skill" | "settings"];
}>();
const router = useRouter();
const query = ref("");
const account = computed(() => auth.displayName || auth.userId || "当前账号");
const matched = computed(() => {
  const keyword = query.value.trim().toLocaleLowerCase();
  return props.sessions.filter(({ title }) => title.toLocaleLowerCase().includes(keyword));
});
const visible = computed(() => matched.value.filter(({ archived }) => !archived));
const archived = computed(() => matched.value.filter((item) => item.archived));
const dateLabel = new Intl.DateTimeFormat("zh-CN", { month: "numeric", day: "numeric" });

async function signOut(): Promise<void> {
  emit("close");
  await logout();
  await router.push({ name: "login" });
}
</script>

<template>
  <aside class="history" aria-label="历史对话">
    <div class="brand">
      <span class="brand-icon"><ChartNoAxesCombined :size="21" :stroke-width="2.3" /></span>
      <span>数据助手</span>
      <button v-if="drawer" class="icon-button close-drawer" type="button" aria-label="关闭历史对话" @click="emit('close')"><X :size="19" /></button>
    </div>

    <div class="history-actions">
      <button type="button" class="new-chat" :disabled="navigationLocked" @click="emit('new')">
        <Plus :size="18" /> 新建对话
      </button>
      <label class="search">
        <Search :size="16" aria-hidden="true" />
        <input v-model="query" type="search" placeholder="搜索对话" aria-label="搜索对话" />
      </label>
    </div>

    <div class="history-list">
      <h2><Clock3 :size="15" /> 最近对话</h2>
      <p v-if="failed" class="history-hint">
        历史读取失败 <button type="button" @click="emit('retry')">重试</button>
      </p>
      <p v-else-if="!loaded" class="history-hint" role="status">正在加载历史…</p>
      <p v-else-if="query.trim() && !matched.length" class="history-hint">没有匹配的对话</p>
      <p v-else-if="!sessions.length" class="history-hint">暂无历史对话</p>

      <template v-for="group in [{ label: '最近对话', items: visible }, { label: '已归档', items: archived }]" :key="group.label">
        <details v-if="group.label === '已归档' && group.items.length" class="archive-list" :open="query.trim() ? true : undefined">
          <summary><Archive :size="15" /> 已归档 <span>{{ group.items.length }}</span><ChevronDown :size="14" /></summary>
          <ul>
            <li v-for="item in group.items" :key="item.sessionId" class="history-row" :class="{ selected: selected === item.sessionId }">
              <button type="button" class="session" :aria-current="selected === item.sessionId ? 'true' : undefined"
                :title="item.title" :disabled="navigationLocked" @click="emit('open', item.sessionId)">
                <MessageSquare :size="15" /><span>{{ item.title || "未命名对话" }}</span>
              </button>
              <button type="button" class="icon-button archive-action" title="恢复对话" :aria-label="`恢复：${item.title || '未命名对话'}`"
                :disabled="archiving !== null" @click="emit('archive', item)"><ArchiveRestore :size="15" aria-hidden="true" /></button>
            </li>
          </ul>
        </details>
        <ul v-else-if="group.label === '最近对话' && group.items.length">
          <li v-for="item in group.items" :key="item.sessionId" class="history-row" :class="{ selected: selected === item.sessionId }">
            <button type="button" class="session" :aria-current="selected === item.sessionId ? 'true' : undefined"
              :title="item.title" :disabled="navigationLocked" @click="emit('open', item.sessionId)">
              <MessageSquare :size="15" aria-hidden="true" /><span>{{ item.title || "未命名对话" }}</span>
            </button>
            <span v-if="item.lastActiveMs" class="session-date">{{ dateLabel.format(item.lastActiveMs) }}</span>
            <button type="button" class="icon-button archive-action" title="归档对话" :aria-label="`归档：${item.title || '未命名对话'}`"
              :disabled="archiving !== null" @click="emit('archive', item)"><Archive :size="15" aria-hidden="true" /></button>
          </li>
        </ul>
      </template>
    </div>

    <div class="history-footer">
      <div v-if="memoryAvailable || skillsAvailable" class="personal">
        <button v-if="memoryAvailable" type="button" @click="emit('personal', 'preference')"><BookMarked :size="16" /> 我的记忆</button>
        <button v-if="skillsAvailable" type="button" @click="emit('personal', 'skill')"><Sparkles :size="16" /> 我的技能</button>
      </div>
      <RouterLink v-if="isAdmin" class="manage" to="/admin" @click="emit('close')">
        <Settings2 :size="16" /> 管理后台 <ArrowUpRight :size="14" />
      </RouterLink>
      <div class="account">
        <span class="avatar">{{ Array.from(account)[0]?.toLocaleUpperCase() }}</span>
        <span class="account-name" :title="account">{{ account }}</span>
        <button type="button" class="icon-button" aria-label="个人设置" title="个人设置" @click="emit('personal', 'settings')"><UserRoundCog :size="17" /></button>
        <button type="button" class="icon-button" aria-label="退出登录" title="退出登录" @click="signOut"><LogOut :size="17" /></button>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.history { height: 100%; min-height: 0; display: flex; flex-direction: column; background: var(--chat-side); color: var(--chat-ink); }
.brand { min-height: 72px; padding: 0 20px; display: flex; align-items: center; gap: 11px; font-size: 17px; font-weight: 710; letter-spacing: .015em; }
.brand-icon { display: grid; place-items: center; width: 38px; height: 38px; background: var(--chat-accent); color: white; border-radius: 11px; box-shadow: 0 2px 5px #143b2920; }
.close-drawer { margin-left: auto; }
.history-actions { display: grid; gap: 12px; padding: 4px 16px 0; }
.new-chat { height: 42px; display: flex; align-items: center; justify-content: center; gap: 8px; background: var(--chat-accent); color: #fff; border: 1px solid var(--chat-accent); border-radius: 9px; font-weight: 650; }
.new-chat:hover:not(:disabled) { background: var(--chat-accent-hover); }
.search { height: 38px; display: flex; gap: 8px; align-items: center; padding: 0 10px; color: var(--chat-muted); background: #fff; border: 1px solid var(--chat-line); border-radius: 8px; }
.search:focus-within { border-color: var(--chat-accent); }
.search svg { flex: none; }
.search input { border: 0; width: 100%; min-width: 0; padding: 0; background: transparent; outline: none; font-size: 13px; }
.history-list { flex: 1; min-height: 0; overflow-y: auto; scrollbar-width: thin; padding: 24px 12px 14px; }
.history-list h2 { display: flex; align-items: center; gap: 7px; margin: 0 6px 9px; color: var(--chat-muted); font-size: 12px; font-weight: 650; }
.history-hint { margin: 7px 7px 12px; font-size: 12px; color: var(--chat-muted); }
.history-hint button { padding: 0 2px; color: var(--chat-accent); border: 0; background: none; text-decoration: underline; }
.history-list ul { list-style: none; margin: 0; padding: 0; display: grid; grid-template-columns: minmax(0, 1fr); gap: 2px; }
.history-row { position: relative; display: flex; align-items: center; border-radius: 8px; min-height: 40px; }
.history-row:hover { background: #e9edea; }
.history-row.selected { background: var(--chat-accent-soft); color: var(--chat-accent); }
.session { display: flex; align-items: center; gap: 8px; width: 100%; min-width: 0; min-height: 40px; padding: 0 43px 0 9px; text-align: left; color: inherit; font-size: 13px; border: 0; border-radius: inherit; background: transparent; }
.session svg { flex: none; opacity: .7; }
.session span, .account-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.selected .session { font-weight: 660; }
.session-date { position: absolute; right: 8px; font-size: 10px; color: var(--chat-muted); pointer-events: none; }
.icon-button { border: 0; padding: 0; background: transparent; display: grid; place-items: center; width: 32px; height: 32px; border-radius: 7px; color: var(--chat-muted); }
.icon-button:hover:not(:disabled) { background: #dfe7e2; color: var(--chat-ink); }
.archive-action { position: absolute; right: 4px; opacity: 0; pointer-events: none; }
.history-row:hover .archive-action, .history-row:focus-within .archive-action { opacity: 1; pointer-events: auto; }
.history-row:hover .session-date, .history-row:focus-within .session-date { visibility: hidden; }
.archive-list { border-top: 1px solid var(--chat-line); margin-top: 15px; padding-top: 8px; }
.archive-list summary, .manage { display: flex; align-items: center; gap: 8px; min-height: 36px; padding: 0 8px; cursor: pointer; border-radius: 7px; color: var(--chat-muted); font-size: 12px; list-style: none; }
summary::-webkit-details-marker { display: none; }
.archive-list summary span, .manage svg:last-child { margin-left: auto; }
.archive-list summary:hover, .manage:hover { background: #e9edea; }
.archive-list[open] summary svg:last-child { transform: rotate(180deg); }
.history-footer { padding: 10px 12px 11px; border-top: 1px solid var(--chat-line); }
.personal { display: flex; gap: 4px; }
.personal button { flex: 1; display: flex; align-items: center; gap: 6px; background: transparent; padding: 7px; border: 0; color: var(--chat-accent); font-size: 13px; }
.personal button:hover { background: var(--chat-accent-soft); }
.account { display: flex; align-items: center; gap: 9px; min-width: 0; padding: 6px 4px 1px; }
.avatar { flex: none; display: grid; place-items: center; width: 30px; height: 30px; border-radius: 50%; background: #dfeae2; color: var(--chat-accent); font-size: 13px; font-weight: 650; }
.account-name { flex: 1; font-size: 13px; font-weight: 560; }
@media (hover: none) { .archive-action { opacity: 1; pointer-events: auto; } .session-date { display: none; } }
@media (max-height: 480px) {
  .history { overflow-y: auto; }
  .history-list { min-height: 132px; }
}
</style>

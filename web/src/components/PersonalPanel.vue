<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ChevronRight, Search, Settings2 } from "lucide-vue-next";
import AdminDialog from "@/views/admin/AdminDialog.vue";
import PersonalItemDetail from "@/components/PersonalItemDetail.vue";
import { ApiError } from "@/api/http";
import { acceptPreference, clearPersonalData, personalItems, removeItem, updateItem, updateMemorySettings,
  type PersonalItem, type PersonalKind, type PersonalSource, type PersonalState } from "@/api/personal";

type Section = PersonalKind | "settings";
const props = defineProps<{ state: PersonalState; initial: Section; skillCode?: string; refresh: () => Promise<void> }>();
const emit = defineEmits<{
  close: [];
  source: [source: PersonalSource];
  prompt: [text: string];
  fresh: [];
}>();
const memory = computed(() => props.state.features.includes("USER_MEMORY"));
const skills = computed(() => props.state.features.includes("PERSONAL_SKILL"));
const sections = computed(() => [
  { kind: "preference", title: "长期偏好", available: memory.value },
  { kind: "work", title: "工作摘要", available: memory.value },
  { kind: "suggestion", title: "待采纳", available: memory.value },
  { kind: "skill", title: "我的技能", available: skills.value },
  { kind: "settings", title: "个人设置", available: true },
] as const);
const hints: Record<PersonalKind, string> = {
  preference: "告诉助手“以后报告用表格展示”，就能在这里查看和调整已保存的偏好。",
  work: "摘要可以带你回到原对话。最近一次活动满 30 天后过期，固定后保留。",
  suggestion: "自动学习发现的建议由你决定是否采纳。忽略后不会生效。",
  skill: "在对话中说“把刚才的做法保存为个人技能”。你可以按名称使用，也能让定时任务复用。",
};
const section = ref<Section>(props.initial);
const rows = ref<PersonalItem[]>([]);
const selected = ref<PersonalItem | null>(null);
const query = ref(props.skillCode ?? "");
const keyword = ref("");
const more = ref(false);
const loading = ref(false);
const busy = ref(false);
const error = ref("");
const message = ref("");
const showFresh = ref(false);
let request: AbortController | undefined;
let disposed = false;

function failed(reason: unknown): void {
  error.value = reason instanceof ApiError ? reason.message : "请求未完成，请稍后重试。";
  if (reason instanceof ApiError && reason.status === 403) {
    rows.value = [];
    selected.value = null;
    void props.refresh();
  }
}

// 检索词和翻页条件分开维护，避免在尚未提交新的搜索词时拼接了两次查询的结果。
async function load(append = false, openCode?: string): Promise<void> {
  request?.abort();
  const current = request = new AbortController();
  error.value = "";
  if (!append) {
    keyword.value = query.value.trim();
    selected.value = null;
    rows.value = [];
    more.value = false;
  }
  if (section.value === "settings") {
    loading.value = false;
    return;
  }
  loading.value = true;
  try {
    const page = await personalItems(section.value, keyword.value, rows.value.length, current.signal);
    if (current.signal.aborted) return;
    rows.value.push(...page.items);
    more.value = page.hasMore;
    if (openCode) {
      selected.value = page.items.find(row => row.skillCode === openCode) ?? null;
      if (!selected.value) message.value = "该技能已不可用，请刷新后查看。";
    }
  } catch (reason) {
    if (!current.signal.aborted) failed(reason);
  } finally {
    if (!current.signal.aborted) loading.value = false;
  }
}

function switchSection(kind: Section): void {
  section.value = kind;
  query.value = "";
  message.value = "";
  showFresh.value = false;
  void load();
}

async function change(action: () => Promise<void>, result: string, fresh = false): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  error.value = message.value = "";
  showFresh.value = false;
  try {
    await action();
    await props.refresh();
    if (disposed) return;
    message.value = result;
    showFresh.value = fresh;
    await load();
  } catch (reason) {
    if (!disposed) failed(reason);
  } finally {
    busy.value = false;
  }
}

function forget(item: PersonalItem): void {
  const skill = item.kind === "skill";
  const suggestion = item.kind === "suggestion";
  const verb = skill ? "删除技能" : suggestion ? "忽略建议" : "忘记";
  const note = skill ? "点名使用该技能的定时任务将无法按原要求执行。" : "原对话仍会保留，当前聊天中也可能出现原话。";
  if (!window.confirm("确定" + verb + "「" + item.title + "」？" + note)) return;
  void change(() => removeItem(item), "已" + verb + "。" + (skill ? "" : note), !skill && !suggestion);
}

function clear(kind: "memories" | "skills"): void {
  const title = kind === "memories" ? "全部偏好、工作摘要和待采纳建议" : "全部个人技能";
  const note = kind === "skills" ? "点名使用这些技能的计划将无法按原要求执行。" : "不会删除个人技能。";
  if (!window.confirm("确定清空" + title + "？此操作无法撤销，原对话仍会保留。" + note)) return;
  void change(() => clearPersonalData(kind), "已清空" + title + "。原对话仍会保留。", kind === "memories");
}

// 角色撤权时立即收起详情，个人设置仍允许本人清除数据。
watch(sections, tabs => {
  if (!tabs.some(tab => tab.kind === section.value && tab.available)) switchSection("settings");
});
onMounted(() => { void load(false, props.skillCode); });
onBeforeUnmount(() => { disposed = true; request?.abort(); });
</script>

<template>
  <AdminDialog class="personal-panel" open title="我的记忆与技能" :busy="busy" @close="emit('close')">
    <nav v-if="!selected" aria-label="个人数据">
      <button v-for="tab in sections.filter(tab => tab.available)" :key="tab.kind" type="button"
        :aria-pressed="section === tab.kind" :disabled="busy" @click="switchSection(tab.kind)">
        <Settings2 v-if="tab.kind === 'settings'" :size="15" /> {{ tab.title }}
      </button>
    </nav>
    <div v-if="message" class="notice" role="status">
      {{ message }} <button v-if="showFresh" type="button" class="link" :disabled="busy" @click="emit('fresh')">开启新对话</button>
    </div>
    <div v-if="error" class="notice error" role="alert">
      {{ error }} <button type="button" class="link" :disabled="busy" @click="refresh(); load()">重新读取</button>
    </div>
    <PersonalItemDetail v-if="selected" :key="selected.id" :item="selected" :busy="busy" :skills-available="skills"
      @back="selected = null; error = ''" @source="emit('source', $event)" @prompt="emit('prompt', $event)"
      @save="item => change(() => updateItem(item), '已保存修改。')"
      @accept="change(() => acceptPreference(selected!), '已保存到长期偏好。')" @remove="forget(selected)" />
    <section v-else-if="section === 'settings'" class="settings">
      <template v-if="memory">
        <div class="setting">
          <div><strong>跨对话记忆</strong><p>使用你的长期偏好与工作摘要。关闭后保留已存内容。</p></div>
          <button type="button" role="switch" aria-label="跨对话记忆" :aria-checked="state.memoryEnabled" :disabled="busy"
            @click="change(() => updateMemorySettings(!state.memoryEnabled, state.autoLearn), '已更新记忆设置。')" />
        </div>
        <div class="setting">
          <div><strong>自动学习</strong><p>从新的普通对话中整理工作摘要和建议，暂停期间的对话不会补学。</p></div>
          <button type="button" role="switch" aria-label="自动学习" :aria-checked="state.memoryEnabled && state.autoLearn" :disabled="busy || !state.memoryEnabled"
            @click="change(() => updateMemorySettings(true, !state.autoLearn), '已更新自动学习设置。')" />
        </div>
      </template>
      <div class="cleanup">
        <strong>清除个人数据</strong>
        <p>即使功能权限已关闭，你仍可清空自己的数据。清空后无法恢复，原对话会保留。</p>
        <button type="button" class="danger" :disabled="busy" @click="clear('memories')">清空全部记忆</button>
        <button type="button" class="danger" :disabled="busy" @click="clear('skills')">清空个人技能</button>
      </div>
    </section>
    <section v-else>
      <p>{{ hints[section] }}</p>
      <p v-if="section !== 'skill' && !state.memoryEnabled" class="notice">跨对话记忆已关闭，可在个人设置中开启。</p>
      <form role="search" @submit.prevent="message = ''; load()">
        <input v-model="query" type="search" maxlength="512" placeholder="搜索标题或内容" aria-label="搜索标题或内容" />
        <button v-if="keyword" type="button" @click="query = ''; load()">重置</button>
        <button type="submit" class="primary"><Search :size="15" /> 搜索</button>
      </form>
      <div v-if="rows.length" class="rows">
        <button v-for="item in rows" :key="item.id" type="button" :disabled="loading" @click="selected = item; message = ''; error = ''">
          <span class="summary">
            <strong>{{ item.title }}</strong>
            <small>{{ item.description || item.content }}</small>
          </span>
          <span class="meta">
            <span v-if="item.kind === 'suggestion'">{{ item.scope === 'skill' ? '技能建议' : item.scope === 'conflict' ? '偏好冲突' : '偏好建议' }}</span>
            <span v-else-if="!item.enabled">已停用</span>
            <span v-else-if="item.pinned">已固定</span>
            <time :datetime="item.updatedAt">{{ new Date(item.updatedAt).toLocaleDateString() }}</time>
          </span>
          <ChevronRight :size="15" />
        </button>
      </div>
      <p v-if="loading" class="empty" role="status">正在加载…</p>
      <p v-else-if="!rows.length && !error" class="empty">{{ keyword ? "没有匹配的结果" : "暂无记录" }}</p>
      <button v-else-if="more" class="more" type="button" @click="load(true)">加载更多</button>
    </section>
  </AdminDialog>
</template>

<style scoped>
.personal-panel { --brand: var(--chat-accent); --line: var(--chat-line); --text: var(--chat-ink); --muted: var(--chat-muted); }
nav, form, .setting, button { display: flex; align-items: center; gap: 6px; }
button { flex: none; justify-content: center; font-size: 13px; }
button:not(:disabled):hover { border-color: var(--brand); }
nav { flex-wrap: wrap; gap: 4px; margin: -3px 0 13px; }
nav button { padding: 6px 9px; border: 1px solid transparent; color: var(--muted); }
nav button[aria-pressed="true"] { background: var(--chat-accent-soft); color: var(--brand); font-weight: 650; }
p, .notice { color: var(--muted); margin: 0; font-size: 13px; }
.notice { margin: 8px 0 10px; padding: 8px 10px; border-radius: 8px; background: var(--chat-side); overflow-wrap: anywhere; }
.error { background: #fff2ed; color: #8b342e; }
.link { display: inline-block; padding: 0; background: none; color: inherit; text-decoration: underline; border: 0; }
form { margin: 14px 0 10px; }
form input { min-width: 0; }
.empty, .more { text-align: center; margin: 22px auto; }
.rows { max-height: 50dvh; overflow-y: auto; overscroll-behavior: contain; }
.rows button { width: 100%; text-align: left; padding: 12px 5px; border: 0; border-bottom: 1px solid var(--line); border-radius: 0; }
.rows button:hover { background: var(--chat-side); }
.summary { flex: 1; min-width: 0; }
.summary > * { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.summary small, .meta { color: var(--muted); font-size: 12px; }
.meta { text-align: right; }
.meta span { color: var(--brand); display: block; }
.setting, .cleanup { padding: 14px 4px; }
.setting { justify-content: space-between; gap: 16px; border-bottom: 1px solid var(--line); }
.setting p, .cleanup p { margin-top: 3px; }
.cleanup button { display: inline-block; margin: 10px 10px 0 0; }
[role="switch"] { width: 42px; padding: 3px; justify-content: flex-start; border: none; border-radius: 20px; background: #78887f; }
[role="switch"]::before { content: ""; width: 18px; height: 18px; border-radius: 50%; background: #fff; }
[role="switch"][aria-checked="true"] { justify-content: flex-end; background: var(--brand); }
@media (max-width: 760px) { form input { font-size: 16px; } nav button { padding: 5px; } }
</style>

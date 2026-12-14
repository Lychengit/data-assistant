<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { request } from "@/api/http";
import AdminDialog from "./admin/AdminDialog.vue";

interface Plan {
  id: string;
  name: string;
  instruction: string;
  sessionId: string;
  timezone: string;
  nextRunAt: string | null;
  cron?: string;
  paused: boolean;
  pauseReason?: string | null;
  catchUp: "latest" | "all";
  lastRunId?: string;
  lastState?: string;
  lastReason?: string;
  lastScheduledAt?: string;
  recentRunId?: string;
  recentState?: string;
  recentScheduledAt?: string;
  unresolvedRunId?: string;
}
interface Run { id: string; sessionId: string; turnId?: string; scheduledAt: string; state: string; reason?: string; configRevision?: number }

const path = "/v1/agent/my-plans";
const plans = ref<Plan[]>([]);
const editing = ref<Plan>();
const history = ref<Plan>();
const runs = ref<Run[]>([]);
const schedule = ref("");
const scheduleType = ref<"keep" | "once" | "cron">("keep");
const previewDate = ref("");
const originalTimezone = ref("");
const resuming = ref(false);
const loading = ref(true);
const historyLoading = ref(false);
const busy = ref(false);
const error = ref("");
const editorError = ref("");
const historyError = ref("");
const message = ref("");

function state(value?: string): string {
  return ({ queued: "等待执行", starting: "准备中", running: "执行中", awaiting_confirmation: "等待确认", waiting_confirmation: "等待确认", succeeded: "已完成", completed: "已完成", failed: "失败", outcome_unknown: "结果待核实", cancelled: "已取消" } as Record<string, string>)[value ?? ""] ?? value ?? "暂无执行";
}

function date(value: string | null, timeZone: string): string {
  if (!value) return "暂无下次时间";
  return new Date(value).toLocaleString("zh-CN", { timeZone, hour12: false });
}

async function load(): Promise<void> {
  loading.value = true;
  error.value = "";
  try { plans.value = (await request<{ tasks: Plan[] }>(path)).tasks; }
  catch (e) {
    // 角色授权变化后不再保留上一批内容。
    plans.value = [];
    error.value = e instanceof Error ? e.message : "无法读取计划";
  }
  finally { loading.value = false; }
}

function expiredOnce(plan: Plan): boolean {
  return plan.paused && !plan.cron && !!plan.nextRunAt && Date.parse(plan.nextRunAt) <= Date.now();
}

function edit(plan: Plan, resume = false): void {
  editing.value = { ...plan };
  resuming.value = resume;
  scheduleType.value = resume ? "once" : "keep";
  schedule.value = "";
  previewDate.value = "";
  originalTimezone.value = plan.timezone;
  editorError.value = "";
}

function planSettings(plan: Plan) {
  return {
    id: plan.id, name: plan.name.trim(), instruction: plan.instruction.trim(), catchUp: plan.catchUp,
    paused: resuming.value ? false : undefined,
    at: scheduleType.value === "once" ? schedule.value.trim() : undefined,
    cron: scheduleType.value === "cron" ? schedule.value.trim() : undefined,
    timezone: scheduleType.value !== "keep" && plan.timezone !== originalTimezone.value ? plan.timezone.trim() : undefined,
  };
}

async function previewPlan(plan: Plan): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  editorError.value = previewDate.value = "";
  try {
    const result = await request<{nextRunAt: string}>(`${path}/preview`, { method: "POST", body: planSettings(plan) });
    previewDate.value = result.nextRunAt.replace(/\[.+\]$/, "");
  } catch (e) { editorError.value = e instanceof Error ? e.message : "无法计算下次时间"; }
  finally { busy.value = false; }
}

watch([schedule, scheduleType, () => editing.value?.timezone], () => { previewDate.value = ""; });

async function update(plan: Plan, saveForm = false): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  error.value = editorError.value = message.value = "";
  try {
    const body = saveForm ? planSettings(plan) : { id: plan.id, paused: !plan.paused };
    await request(path, { method: "PUT", body });
    editing.value = undefined;
    message.value = saveForm && resuming.value ? "已设置新的执行时间并恢复计划。"
      : !saveForm && plan.paused && plan.pauseReason ? "计划已恢复，未授权期间的任务不会补跑。"
      : (saveForm ? "计划已保存" : plan.paused ? "计划已恢复" : "计划已暂停") + "。已生成的期次保留原指令和时间。";
    await load();
  } catch (e) {
    const text = e instanceof Error ? e.message : "修改计划失败";
    if (saveForm) editorError.value = text;
    else error.value = text;
  } finally { busy.value = false; }
}

async function remove(plan: Plan): Promise<void> {
  if (busy.value || !window.confirm(`删除计划「${plan.name}」？尚未开始的期次将取消，已送达的回复会保留。`)) return;
  busy.value = true;
  error.value = "";
  try {
    await request(`${path}/${encodeURIComponent(plan.id)}`, { method: "DELETE" });
    message.value = "计划已删除";
    await load();
  } catch (e) { error.value = e instanceof Error ? e.message : "删除计划失败"; }
  finally { busy.value = false; }
}

async function loadHistory(plan: Plan): Promise<void> {
  history.value = plan;
  runs.value = [];
  historyLoading.value = true;
  historyError.value = "";
  try { runs.value = await request(`${path}/${encodeURIComponent(plan.id)}/history`); }
  catch (e) { historyError.value = e instanceof Error ? e.message : "无法读取执行记录"; }
  finally { historyLoading.value = false; }
}

onMounted(load);
</script>

<template>
  <main class="plans-page">
    <RouterLink :to="{ name: 'chat' }">返回聊天</RouterLink>
    <header><h1>我的定时任务</h1><p class="muted">在聊天中创建计划，在这里调整时间、暂停、恢复或查看执行结果。</p></header>
    <p v-if="message" class="banner" role="status">{{ message }}</p>
    <p v-if="error" class="banner error" role="alert">{{ error }} <button type="button" @click="load">重新读取</button></p>
    <p v-if="loading" role="status">正在读取计划…</p>
    <p v-else-if="!error && !plans.length">暂无活动计划。你可以在聊天中说「每天 8 点给我一份简报」。</p>
    <div class="plans-list">
      <article v-for="plan in plans" :key="plan.id" class="card">
        <div class="row"><h2>{{ plan.name }}</h2><span class="tag" :class="plan.paused ? 'warn' : 'ok'">{{ plan.paused ? '已暂停' : '已启用' }}</span></div>
        <p v-if="plan.paused && plan.pauseReason" class="banner warn">
          {{ plan.pauseReason }}。{{ plan.cron ? "恢复后从当前时间计算下一期，不补跑暂停期间的任务。" : "请手动恢复计划。" }}
        </p>
        <p v-if="expiredOnce(plan)" class="banner warn">原定执行时间已过，恢复时请指定新的时间。</p>
        <p>{{ plan.instruction }}</p>
        <p class="muted">{{ plan.cron || '一次性' }} · {{ date(plan.nextRunAt, plan.timezone) }} · {{ plan.timezone }}</p>
        <p>最近执行　{{ state(plan.recentState ?? plan.lastState) }}
          <span v-if="plan.recentScheduledAt"> · {{ date(plan.recentScheduledAt, plan.timezone) }}</span>
          <span v-if="(!plan.recentRunId || plan.recentRunId === plan.lastRunId) && plan.lastReason"> · {{ plan.lastReason }}</span>
        </p>
        <p v-if="plan.unresolvedRunId && plan.unresolvedRunId !== plan.recentRunId">
          另有一期结果待核实<span v-if="plan.lastScheduledAt"> · {{ date(plan.lastScheduledAt, plan.timezone) }}</span>
          <span v-if="plan.lastReason"> · {{ plan.lastReason }}</span>
        </p>
        <div class="row">
          <RouterLink :to="{ name: 'chat', query: { session: plan.sessionId } }">打开原聊天</RouterLink>
          <button type="button" :disabled="busy" @click="loadHistory(plan)">执行记录</button>
          <button type="button" :disabled="busy" @click="edit(plan)">修改</button>
          <button type="button" :disabled="busy" @click="expiredOnce(plan) ? edit(plan, true) : update(plan)">
            {{ expiredOnce(plan) ? '改期并恢复' : plan.paused ? '恢复' : '暂停' }}
          </button>
          <button type="button" class="danger" :disabled="busy" @click="remove(plan)">删除</button>
        </div>
      </article>
    </div>
    <AdminDialog :open="!!editing" :title="resuming ? '改期并恢复' : '修改计划'" :busy="busy" @close="editing = undefined">
      <form v-if="editing" class="plan-form" @submit.prevent="update(editing, true)">
        <fieldset :disabled="busy" class="plan-form">
        <label>计划名称<input v-model="editing.name" maxlength="120" required /></label>
        <label>到期时执行的内容<textarea v-model="editing.instruction" rows="4" maxlength="8000" required /></label>
        <label v-if="!resuming">时间规则<select v-model="scheduleType"><option value="keep">保持当前时间</option><option value="once">指定一次性时间</option><option value="cron">指定 Cron 表达式</option></select></label>
        <label v-if="scheduleType !== 'keep'">{{ scheduleType === 'cron' ? 'Cron（秒 分 时 日 月 周）' : `时间（${editing.timezone}）` }}<input v-model="schedule" required :placeholder="scheduleType === 'cron' ? '0 0 8 * * *' : '12:01 或 2027-01-01T12:01:00'" /></label>
        <label>时区<input v-model.trim="editing.timezone" :disabled="scheduleType === 'keep'" required placeholder="Asia/Shanghai" /></label>
        <label v-if="!resuming">错过周期时<select v-model="editing.catchUp"><option value="latest">补最近一期</option><option value="all">逐期补跑</option></select></label>
        <p v-if="editorError" class="banner error" role="alert">{{ editorError }}</p>
        <p v-if="previewDate" role="status">预计下次执行 {{ date(previewDate, editing.timezone) }} · {{ editing.timezone }}</p>
        <div class="row"><button type="button" @click="previewPlan(editing)">预览下次时间</button><button class="primary">{{ resuming ? '保存并恢复' : '保存' }}</button></div>
        </fieldset>
      </form>
    </AdminDialog>
    <AdminDialog :open="!!history" :title="`${history?.name ?? ''} · 执行记录`" @close="history = undefined">
      <p v-if="historyLoading" role="status">正在读取执行记录…</p>
      <p v-else-if="historyError" class="banner error" role="alert">{{ historyError }} <button v-if="history" type="button" @click="loadHistory(history)">重试</button></p>
      <p v-else-if="!runs.length">暂无执行记录</p>
      <ul v-else-if="history" class="plan-form">
        <li v-for="run in runs" :key="run.id">
          {{ date(run.scheduledAt, history.timezone) }} · {{ state(run.state) }}
          <span v-if="run.configRevision"> · 计划版本 {{ run.configRevision }}</span>
          <span v-if="run.reason"> · {{ run.reason }}</span>
          <RouterLink v-if="run.turnId" :to="{ name: 'chat', query: { session: run.sessionId, turn: 'scheduled-' + run.id } }">打开原回复</RouterLink>
        </li>
      </ul>
    </AdminDialog>
  </main>
</template>

<style scoped>
.plans-page { width: min(960px, calc(100% - 36px)); margin: 24px auto; }
.plans-page header { margin-block: 20px; }
.plans-list, .plan-form, .plan-form label { display: grid; gap: 12px; }
.plans-list h2 { font-size: 1.1rem; margin: 0; }
.plans-list .row { align-items: center; flex-wrap: wrap; }
.plans-list p { overflow-wrap: anywhere; }
</style>

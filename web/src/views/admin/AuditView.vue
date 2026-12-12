<script setup lang="ts">
import { useRoute } from "vue-router";
import { computed, onMounted, ref } from "vue";
import {
  auditConfig,
  auditDataAccess,
  auditOverview,
  auditPermission,
  auditReads,
  auditTrace
} from "@/api/admin";
import { ApiError } from "@/api/http";
import AdminDialog from "./AdminDialog.vue";
import { defaultWindow, display, MAX_LIMIT, MAX_SPAN_DAYS, normalizeLocal, validateWindow, type AuditWindow } from "@/lib/time";

/**
 * M6 审计 / 回放 / 监控（§18.4.6 M6 / §20.4 / §20.5）。
 *
 * 三条硬口径，界面照做：
 *  - 审计**不走数据网关**（不套用户范围过滤），但只有 admin 能进；
 *  - 查询**必须带时间范围**，左闭右开、UTC、单次 ≤31 天——前端提前拦，服务端同样会拦；
 *  - 每次查询本身都会被记一条 `audit_read_audit`：所以页面上专门有一栏「谁查了审计」。
 */
type Tab = "overview" | "data-access" | "permission" | "config" | "reads" | "trace";

const tabs: { key: Tab; label: string }[] = [
  { key: "overview", label: "总览" },
  { key: "data-access", label: "数据访问" },
  { key: "permission", label: "权限判定" },
  { key: "config", label: "配置变更" },
  { key: "reads", label: "审计查询" },
  { key: "trace", label: "链路回放" }
];

const tab = ref<Tab>("overview");
/** 输入框用本地时间（datetime-local），发出去一律转 UTC */
const initialWindow = defaultWindow();
const fromLocal = ref(localInput(initialWindow.from));
const toLocal = ref(localInput(initialWindow.to));
const limit = ref(initialWindow.limit);
const filter = ref("");
const filterKey = ref("");
const userId = { key: "userId", label: "用户编号" };
const actor = { key: "who", label: "操作人" };
const requestId = { key: "requestId", label: "请求编号" };
const traceId = { key: "traceId", label: "链路编号" };
const fields = {
  overview: [],
  "data-access": [userId, requestId, { key: "httpPath", label: "接口路径" }, { key: "outcome", label: "访问结果" }],
  permission: [userId, traceId, { key: "decision", label: "判定结果" }],
  config: [actor, { key: "target", label: "变更对象" }],
  reads: [actor],
  trace: [requestId, traceId]
};

const rows = ref<Record<string, any>[]>([]);
const overview = ref<Record<string, any> | null>(null);
const trace = ref<Record<string, any> | null>(null);
const auditCorrelation: Record<string, string> = {
  business_audit_found: "已匹配业务审计",
  gateway_audit_found: "已匹配网关审计",
  missing_business_audit: "当前时间窗缺少业务审计",
  legacy_unlinked: "缺少逐次请求编号",
  not_sent: "未送达",
  rejected: "调用被拒绝",
  outcome_unknown: "结果待核实",
  no_audit_found: "当前时间窗未找到审计"
};
const error = ref<string | null>(null);
const loading = ref(false);
const route = useRoute();
const selectedChange = ref<Record<string, unknown>>();
const page = ref(1);
const pageSize = 25;
const pageCount = computed(() => Math.max(1, Math.ceil(rows.value.length / pageSize)));
const visibleRows = computed(() => rows.value.slice((page.value - 1) * pageSize, page.value * pageSize));
const rowsColumns = computed(() => {
  const keys = [...new Set(rows.value.flatMap(Object.keys))];
  if (tab.value === "config") return ["createdAt", "who", "kind", "target", "requestId"].filter(key => keys.includes(key));
  return keys.includes("createdAt") ? ["createdAt", ...keys.filter(key => key !== "createdAt")] : keys;
});
const labels: Record<string, string> = {
  id: "编号", createdAt: "时间", userId: "用户", requestId: "请求编号", traceId: "链路编号",
  who: "操作人", target: "对象", httpPath: "接口路径", outcome: "访问结果", decision: "判定结果",
  action: "操作", reason: "原因", latencyMs: "用时（ms）", effectiveScope: "数据范围",
  before: "变更前", after: "变更后", source: "来源", service: "业务服务", endpointCode: "接口编码"
};

const changedFields = computed(() => {
  const before: Record<string, unknown> = selectedChange.value?.before as Record<string, unknown> ?? {};
  const after: Record<string, unknown> = selectedChange.value?.after as Record<string, unknown> ?? {};
  return [...new Set([...Object.keys(before), ...Object.keys(after)])].sort()
    .filter(key => JSON.stringify(before[key]) !== JSON.stringify(after[key]))
    .map(key => ({ key, before: before[key], after: after[key] }));
});

function traceRequest(id: string): void {
  selectTab("trace");
  filterKey.value = "requestId";
  filter.value = id;
  void run();
}

function localInput(iso: string): string {
  const date = new Date(iso);
  const pad = (value: number) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function queryWindow(): AuditWindow {
  return {
    from: normalizeLocal(fromLocal.value),
    to: normalizeLocal(toLocal.value),
    limit: tab.value === "overview" ? initialWindow.limit : limit.value
  };
}

function selectTab(next: Tab): void {
  if (tab.value === next || loading.value) return;
  tab.value = next;
  filterKey.value = fields[next][0]?.key ?? "";
  filter.value = "";
  rows.value = [];
  page.value = 1;
  overview.value = trace.value = null;
  error.value = null;
  if (next !== "trace") void run();
}

async function run(): Promise<void> {
  if (loading.value) return;
  error.value = null;
  const current = queryWindow();
  const invalid = validateWindow(current);
  if (invalid) {
    error.value = `请填写有效的开始和结束时间，查询范围最长 ${MAX_SPAN_DAYS} 天。`;
    return;
  }
  if (tab.value === "trace" && !filter.value.trim()) {
    error.value = "请输入请求编号或链路编号。";
    return;
  }
  if (!Number.isInteger(current.limit) || current.limit < 1 || current.limit > MAX_LIMIT) {
    error.value = `记录数必须在 1 到 ${MAX_LIMIT} 之间。`;
    return;
  }
  loading.value = true;
  rows.value = [];
  page.value = 1;
  overview.value = null;
  trace.value = null;
  try {
    const params = filterKey.value ? { [filterKey.value]: filter.value.trim() } : {};
    switch (tab.value) {
      case "overview":
        overview.value = await auditOverview(current);
        break;
      case "data-access":
        rows.value = await auditDataAccess(current, params);
        break;
      case "permission":
        rows.value = await auditPermission(current, params);
        break;
      case "config":
        rows.value = await auditConfig(current, params);
        break;
      case "reads":
        rows.value = await auditReads(current, params);
        break;
      case "trace":
        trace.value = await auditTrace(current, params);
        break;
    }
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : String(e);
  } finally {
    loading.value = false;
  }
}

function cell(key: string, value: unknown): string {
  if (value === null || value === undefined) return "—";
  return key === "createdAt" ? display(String(value)) : String(value);
}

onMounted(() => {
  if (route.query.tab === "config") selectTab("config");
  else void run();
});
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head"><div><h1>审计与监控</h1><p>按时间查看运行情况、访问记录和配置变更。</p></div></header>

    <div class="admin-tabs" role="group" aria-label="审计类型">
      <button v-for="item in tabs" :key="item.key" type="button" :aria-pressed="tab === item.key" :disabled="loading" @click="selectTab(item.key)">{{ item.label }}</button>
    </div>

    <form class="panel admin-form" @submit.prevent="run">
      <div class="admin-toolbar audit-toolbar">
        <label class="grow">开始时间 <input v-model="fromLocal" type="datetime-local" required /></label>
        <label class="grow">结束时间（不含）<input v-model="toLocal" type="datetime-local" required /></label>
        <label v-if="tab !== 'overview'">最多显示 <input v-model.number="limit" type="number" min="1" :max="MAX_LIMIT" required /></label>
      </div>
      <div v-if="fields[tab].length" class="admin-toolbar audit-toolbar">
        <label>筛选字段 <select v-model="filterKey"><option v-for="field in fields[tab]" :key="field.key" :value="field.key">{{ field.label }}</option></select></label>
        <label class="grow">筛选值 <input v-model="filter" :required="tab === 'trace'" /></label>
      </div>
      <div class="admin-panel-title audit-toolbar"><span class="muted">使用本地时间，单次最多 {{ MAX_SPAN_DAYS }} 天</span><button class="primary" :disabled="loading">{{ loading ? '查询中…' : '查询' }}</button></div>
      <p v-if="error" class="banner error" role="alert">{{ error }}</p>
    </form>

    <div v-if="overview" class="admin-page" aria-label="运行总览">
      <div class="audit-metrics">
        <div class="panel"><span>数据访问</span><strong>{{ overview.dataAccess?.total ?? '—' }}</strong><small>失败 {{ overview.dataAccess?.errors ?? '—' }} · 截断 {{ overview.dataAccess?.truncated ?? '—' }}</small></div>
        <div class="panel"><span>权限判定</span><strong>{{ overview.permission?.total ?? '—' }}</strong><small>权限及访问拦截 {{ overview.blocked ?? '—' }}</small></div>
        <div class="panel"><span>模型调用</span><strong>{{ overview.llm?.calls ?? '—' }}</strong><small>失败 {{ overview.llm?.failed ?? '—' }} · P95 延迟 {{ overview.llm?.latencyP95Ms ?? '—' }} ms</small></div>
        <div class="panel"><span>工具调用</span><strong>{{ overview.toolCalls?.calls ?? '—' }}</strong><small>接口调用 {{ overview.toolCalls?.ifaceCalls ?? '—' }} · 失败 {{ overview.toolCalls?.failed ?? '—' }}</small></div>
      </div>
      <details class="panel"><summary>完整统计数据</summary><pre class="mono">{{ JSON.stringify(overview, null, 2) }}</pre></details>
    </div>

    <div v-if="trace" class="panel section">
      <h2>链路回放</h2>
      <p v-if="trace.correlation === 'partial'">当前仅按输入编号显示可关联的记录。</p>
      <p v-if="trace.correlation === 'unverified'">无法证实请求编号与链路编号的关联，请核对后再查。</p>
      <ul v-if="trace.toolCalls?.some((call: any) => auditCorrelation[call.correlation])">
        <template v-for="call in trace.toolCalls" :key="call.id">
          <li v-if="auditCorrelation[call.correlation]">
            {{ call.endpointCode || call.toolName }} · {{ auditCorrelation[call.correlation] }}
            <code v-if="call.requestId">{{ call.requestId }}</code>
            <small v-if="call.endpointOutcome"> · 执行状态 {{ call.endpointOutcome }}</small>
          </li>
        </template>
      </ul>
      <details><summary>详细审计记录</summary><pre class="mono">{{ JSON.stringify(trace, null, 2) }}</pre></details>
    </div>

    <div v-if="rows.length" class="panel">
      <div class="admin-panel-title"><h2>{{ rows.length }} 条记录</h2><span v-if="rows.length === limit" class="muted">已达到本次查询上限，可缩小时间范围。</span></div>
      <div class="scroll-x">
        <table>
          <thead>
            <tr><th v-for="name in rowsColumns" :key="name">{{ labels[name] ?? name }}</th><th v-if="tab === 'config'">变更详情</th></tr>
          </thead>
          <tbody>
            <tr v-for="(row, index) in visibleRows" :key="row.id ?? index">
              <td v-for="name in rowsColumns" :key="name" class="mono">
                <button v-if="name === 'requestId' && row[name] && tab !== 'config'" type="button" @click="traceRequest(String(row[name]))">{{ row[name] }}</button>
                <details v-else-if="row[name] && typeof row[name] === 'object'"><summary>详情</summary><pre>{{ JSON.stringify(row[name], null, 2) }}</pre></details>
                <template v-else>{{ cell(name, row[name]) }}</template>
              </td>
              <td v-if="tab === 'config'"><button type="button" @click="selectedChange = row">对照变更</button></td>
            </tr>
          </tbody>
        </table>
      </div>
      <nav v-if="pageCount > 1" class="admin-actions audit-pagination" aria-label="审计记录分页">
        <button type="button" :disabled="page === 1" @click="page--">上一页</button><span role="status">第 {{ page }} / {{ pageCount }} 页</span><button type="button" :disabled="page === pageCount" @click="page++">下一页</button>
      </nav>
    </div>
    <AdminDialog :open="!!selectedChange" title="配置变更对照" wide @close="selectedChange = undefined">
      <p v-if="!changedFields.length" class="muted">这条记录没有字段变化。</p>
      <div v-else class="scroll-x"><table><thead><tr><th>字段</th><th>变更前</th><th>变更后</th></tr></thead>
        <tbody><tr v-for="field in changedFields" :key="field.key"><th>{{ labels[field.key] ?? field.key }}</th><td><pre>{{ JSON.stringify(field.before, null, 2) ?? '—' }}</pre></td><td><pre>{{ JSON.stringify(field.after, null, 2) ?? '—' }}</pre></td></tr></tbody>
      </table></div>
    </AdminDialog>

    <p v-if="!rows.length && !loading && !overview && !trace && !error && tab !== 'trace'" class="panel admin-empty">该时间范围内没有记录</p>
  </div>
</template>

<style scoped>
.audit-toolbar { margin: 0; }
.audit-metrics { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(210px, 100%), 1fr)); gap: 12px; }
.audit-metrics .panel { display: grid; gap: 5px; }
.audit-metrics strong { font-size: 28px; line-height: 1.25; font-variant-numeric: tabular-nums; }
.audit-metrics :is(span, small) { color: var(--muted); }
.audit-metrics span { font-weight: 650; }
summary { cursor: pointer; }
.scroll-x td { min-width: 110px; }
.scroll-x pre { min-width: 230px; }
.audit-pagination { margin-top: 12px; }
</style>

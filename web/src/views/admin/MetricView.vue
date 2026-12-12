<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { Plus } from "lucide-vue-next";
import {
  deleteMetric,
  listApis,
  listMetrics,
  setMetricEnabled,
  upsertMetric,
  type MetricDefinition
} from "@/api/admin";
import { ApiError } from "@/api/http";
import { previewMetric, type MetricDraftChange, type MetricDraftPreview } from "@/api/workbench";
import AdminDialog from "./AdminDialog.vue";

/**
 * M5 口径字典（§6.1 / §18.4.6 M5）。
 *
 * 为什么这些字段要填全：数字复算靠的就是它们——精度（`scale` / `rounding`）和
 * 派生算子的来源。少一个字段，口径就复现不出来，答案就不可争议（§6.3）。
 */
const metrics = ref<MetricDefinition[]>([]);
const error = ref<string | null>(null);
const message = ref<string | null>(null);
const editing = ref(false);
const editorOpen = ref(false);
const loading = ref(true);
const busy = ref(false);
const query = ref("");
const visibleMetrics = computed(() => {
  const term = query.value.trim().toLowerCase();
  return metrics.value.filter(metric => [metric.metricKey, metric.name, metric.domain, metric.definition,
    ...(metric.aliases ?? [])].join(" ").toLowerCase().includes(term));
});

const defaults = {
  metricKey: "",
  domain: "",
  name: "",
  aliases: "",
  definition: "",
  formula: "",
  timeBasis: "natural_month",
  unit: "",
  scale: "" as string,
  rounding: "2",
  derivedOf: "",
  timezone: "Asia/Shanghai",
  basis: "",
  enabled: true
};
const form = reactive({ ...defaults });
const version = ref<string>();
const latest = ref<MetricDefinition>();
const smart = ref(false);
const requirement = ref("");
const followup = ref("");
const fillEmpty = ref(false);
const generating = ref(false);
const generationError = ref("");
const draft = ref<MetricDraftPreview>();
let generation: AbortController | undefined;
let baseline = { ...defaults };
const labels = { metricKey: "指标编码", domain: "业务域", name: "名称", aliases: "别名",
  definition: "定义", formula: "公式说明", timeBasis: "时间基准", unit: "单位", scale: "单位换算系数",
  rounding: "小数位数", derivedOf: "派生说明", timezone: "时区", basis: "口径依据" } as const;
type DraftField = keyof typeof labels;
const fields = Object.keys(labels) as DraftField[];
const selectedFields = ref<DraftField[]>([...fields]);
const contextEndpoints = ref<string[]>([]);
const availableEndpoints = ref<string[]>([]);
const sources = { input: "管理员原话", dictionary: "正式字典", endpoint: "接口声明", suggestion: "模型建议" };
const conflictFields = computed(() => latest.value && editing.value
  ? fields.filter(field => metricForm(latest.value!)[field] !== form[field]) : []);

function stopGeneration(): void {
  generation?.abort();
  generation = undefined;
  generating.value = false;
}

function resetPreview(enabled = false): void {
  stopGeneration();
  smart.value = enabled;
  requirement.value = followup.value = generationError.value = "";
  draft.value = undefined;
  baseline = { ...form };
  selectedFields.value = [...fields];
  fillEmpty.value = false;
  contextEndpoints.value = form.domain === "doctor_performance" && availableEndpoints.value.includes("doctor.performance")
    ? ["doctor.performance"] : [];
}

function previewText(value: unknown): string {
  if (value === null || value === undefined || value === "") return "空";
  if (Array.isArray(value)) return value.join("、");
  return typeof value === "object" ? JSON.stringify(value) : String(value);
}

async function generate(targetKey = editing.value ? form.metricKey : undefined): Promise<void> {
  if (generating.value || busy.value || !requirement.value.trim() || !selectedFields.value.length) return;
  const controller = new AbortController();
  generation = controller;
  generating.value = true;
  generationError.value = "";
  const snapshot = { ...form };
  const text = [requirement.value.trim(), followup.value.trim()].filter(Boolean).join("\n补充说明：");
  const searchable = text.toLowerCase();
  const candidateKeys = metrics.value.map(metric => ({
    key: metric.metricKey,
    score: [metric.metricKey, metric.name, ...(metric.aliases ?? [])].reduce<number>((score, term) =>
      Math.max(score, term && searchable.includes(term.toLowerCase()) ? term.length : 0), 0)
  })).filter(item => item.score > 0).sort((a, b) => b.score - a.score).slice(0, 15).map(item => item.key);
  const existing = Object.fromEntries(fields.filter(field =>
    snapshot[field] !== "" && (editing.value || snapshot[field] !== defaults[field])).map(field => [field, snapshot[field]]));
  try {
    const endpoints = contextEndpoints.value.length ? [...contextEndpoints.value]
      : availableEndpoints.value.includes("doctor.performance") && /医生[\s\S]{0,12}(绩效|门诊)/.test(text) ? ["doctor.performance"] : [];
    const result = await previewMetric({ requirement: text, targetKey, fields: [...selectedFields.value],
      endpointCodes: endpoints, fillEmpty: fillEmpty.value, existing, candidateKeys }, controller.signal);
    if (generation !== controller) return;
    if (result.action === "update" && !editing.value && result.targetKey) {
      const target = metrics.value.find(metric => metric.metricKey === result.targetKey);
      if (!target) { generationError.value = "原指标已变化，请刷新口径字典后重试"; return; }
      Object.assign(form, metricForm(target), Object.fromEntries(fields.filter(field => form[field] !== defaults[field])
        .map(field => [field, form[field]])));
      form.metricKey = target.metricKey;
      version.value = target.updatedAt;
      editing.value = true;
      baseline = metricForm(target);
    } else baseline = snapshot;
    draft.value = result;
  } catch (e) {
    if (!controller.signal.aborted && generation === controller) generationError.value = textError(e);
  } finally {
    if (generation === controller) stopGeneration();
  }
}

function keepManual(field: DraftField): boolean {
  return form[field] !== baseline[field];
}

function adopt(change: MetricDraftChange, explicitly = false): void {
  if (!Object.hasOwn(labels, change.field)) return;
  const field = change.field as DraftField;
  if ((editing.value && field === "metricKey") || (!explicitly && keepManual(field))) return;
  const value = change.value;
  form[field] = value === null || value === undefined ? "" :
    field === "aliases" && Array.isArray(value) ? [...new Set([...aliasesOf(form.aliases), ...value])].join(", ") :
    field === "derivedOf" ? JSON.stringify(value) : String(value);
  baseline[field] = form[field];
}

function removedAliases(change: MetricDraftChange): string[] {
  if (change.field !== 'aliases' || !Array.isArray(change.value)) return [];
  const proposed = change.value;
  return aliasesOf(form.aliases).filter(alias => !proposed.includes(alias));
}

function replaceAliases(change: MetricDraftChange): void {
  if (change.field !== 'aliases' || !Array.isArray(change.value)) return;
  form.aliases = [...new Set(change.value as string[])].join(', ');
  baseline.aliases = form.aliases;
}

function textError(e: unknown): string { return e instanceof ApiError ? e.message : String(e); }
function aliasesOf(value: string): string[] {
  return value.split(/[,，]/).map(item => item.trim()).filter(Boolean);
}

async function load(): Promise<void> {
  error.value = null;
  try {
    metrics.value = await listMetrics();
  } catch (e) {
    error.value = text(e);
  } finally { loading.value = false; }
}

async function save(): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  message.value = null;
  error.value = null;
  try {
    await upsertMetric({
      metricKey: form.metricKey.trim(),
      domain: form.domain.trim() || null,
      name: form.name.trim(),
      aliases: aliasesOf(form.aliases),
      definition: form.definition.trim() || null,
      formula: form.formula.trim() || null,
      timeBasis: form.timeBasis.trim() || null,
      unit: form.unit.trim() || null,
      scale: form.scale ? Number(form.scale) : null,
      rounding: form.rounding ? Number(form.rounding) : null,
      derivedOf: form.derivedOf ? JSON.parse(form.derivedOf) : null,
      timezone: form.timezone.trim() || null,
      basis: form.basis.trim() || null,
      enabled: form.enabled
    }, editing.value ? "edit" : "create", version.value);
    message.value = "口径已保存";
    editorOpen.value = false;
    await load();
  } catch (e) {
    error.value = e instanceof SyntaxError ? "派生算子不是合法 JSON" : text(e);
    if (e instanceof ApiError && e.status === 409) {
      try { latest.value = (await listMetrics()).find(metric => metric.metricKey === form.metricKey.trim()); }
      catch { /* 保留表单和原错误，管理员可重试。 */ }
    }
  } finally { busy.value = false; }
}

async function toggle(metric: MetricDefinition): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  message.value = null;
  error.value = null;
  try {
    await setMetricEnabled(metric.metricKey, metric.enabled === false);
    await load();
  } catch (e) {
    error.value = text(e);
  } finally { busy.value = false; }
}

async function remove(metric: MetricDefinition): Promise<void> {
  if (busy.value || !window.confirm(`删除口径「${metric.name || metric.metricKey}」？`)) return;
  busy.value = true;
  message.value = null;
  error.value = null;
  try {
    await deleteMetric(metric.metricKey);
    await load();
  } catch (e) {
    error.value = text(e);
  } finally { busy.value = false; }
}

function metricForm(metric: MetricDefinition): typeof defaults {
  return { metricKey: metric.metricKey, domain: metric.domain ?? "", name: metric.name ?? "",
    aliases: (metric.aliases ?? []).join(", "), definition: metric.definition ?? "", formula: metric.formula ?? "",
    timeBasis: metric.timeBasis ?? "", unit: metric.unit ?? "", scale: metric.scale == null ? "" : String(metric.scale),
    rounding: metric.rounding == null ? "" : String(metric.rounding),
    derivedOf: metric.derivedOf && Object.keys(metric.derivedOf).length ? JSON.stringify(metric.derivedOf) : "",
    timezone: metric.timezone ?? "", basis: metric.basis ?? "", enabled: metric.enabled !== false };
}

function edit(metric: MetricDefinition, useDraft = false): void {
  Object.assign(form, metricForm(metric));
  version.value = metric.updatedAt;
  latest.value = undefined;
  editing.value = true;
  resetPreview(useDraft);
  error.value = null;
  editorOpen.value = true;
}

function create(useDraft = false): void {
  Object.assign(form, defaults);
  version.value = undefined;
  latest.value = undefined;
  editing.value = false;
  if (useDraft) form.enabled = false;
  resetPreview(useDraft);
  error.value = null;
  editorOpen.value = true;
}

function closeEditor(): void {
  resetPreview();
  editorOpen.value = false;
  error.value = null;
}

function text(error: unknown): string {
  return error instanceof ApiError ? error.message : String(error);
}

onMounted(() => {
  void load();
  void listApis().then(apis => {
    availableEndpoints.value = apis.filter(api => api.enabled && api.endpointCode).map(api => api.endpointCode);
  }).catch(() => { availableEndpoints.value = []; });
});
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head">
      <div><h1>口径字典</h1><p>维护业务指标的名称、单位、计算精度和口径依据。</p></div>
      <div class="admin-actions">
        <button :disabled="loading || busy" @click="create(true)">智能填写</button>
        <button class="primary" :disabled="loading || busy" @click="create()"><Plus :size="17" /> 新增口径</button>
      </div>
    </header>

    <p v-if="message" class="banner" role="status">{{ message }}</p>
    <p v-if="error && !editorOpen" class="banner error" role="alert">{{ error }}</p>

    <AdminDialog :open="editorOpen" :title="editing ? '编辑口径' : '新增口径'" :busy="busy" wide @close="closeEditor">
      <form class="admin-form" @submit.prevent="save">
        <details v-if="smart" open class="panel section">
          <summary>根据描述生成建议</summary>
          <label class="admin-field">要补充的口径 <textarea v-model="requirement" rows="3" maxlength="5000"
            placeholder="例如：给医生门诊人次加上‘门诊挂号人次’这个说法" /></label>
          <details><summary>选择要补充的字段</summary>
            <label v-for="field in fields" :key="field" class="metric-choice">
              <input v-model="selectedFields" type="checkbox" :value="field" /> {{ labels[field] }}
            </label>
          </details>
          <details v-if="availableEndpoints.length"><summary>参考业务接口</summary>
            <label v-for="code in availableEndpoints" :key="code" class="metric-choice">
              <input v-model="contextEndpoints" type="checkbox" :value="code"
                :disabled="contextEndpoints.length >= 5 && !contextEndpoints.includes(code)" /> {{ code }}
            </label>
          </details>
          <label class="metric-choice"><input v-model="fillEmpty" type="checkbox" /> 只填空白项</label>
          <div class="admin-actions">
            <button type="button" :disabled="generating || busy || !requirement.trim() || !selectedFields.length" @click="generate()">{{ generating ? "生成中…" : "生成预览" }}</button>
            <button v-if="generating" type="button" @click="stopGeneration">取消生成</button>
          </div>
          <p v-if="generationError" class="banner error" role="alert">{{ generationError }}</p>
          <section v-if="draft" class="section">
            <p>{{ draft.action === "update" ? "补充 " + draft.targetKey : draft.action === "create" ? "拟新增指标" : "请先确认口径" }}
              <span class="muted"> · 业务查询支持待核实</span></p>
            <p v-if="!draft.candidatesComplete" class="muted">当前只比较了部分候选，可补充名称或编码再次查找。</p>
            <ul v-if="draft.questions.length"><li v-for="question in draft.questions" :key="question">{{ question }}</li></ul>
            <div v-if="draft.action === 'clarify'" v-for="item in draft.candidates" :key="item.metric_key">
              <button type="button" :disabled="generating || editing" @click="generate(item.metric_key)">{{ item.name || item.metric_key }}</button>
              <span class="muted">{{ item.definition }}</span>
            </div>
            <ul v-if="draft.action !== 'clarify'">
              <li v-for="change in draft.changes" :key="change.field" class="metric-suggestion">
                <strong>{{ labels[change.field as DraftField] }}</strong> · {{ sources[change.source] }}
                <p>{{ previewText(form[change.field as DraftField]) }} → {{ previewText(change.value) }}</p>
                <p v-if="change.excerpt" class="muted">参考原文「{{ change.excerpt }}」</p>
                <p v-if="change.note" class="muted">{{ change.note }}</p>
                <p v-if="removedAliases(change).length" class="muted">如果只保留建议值，将从表单移除 {{ removedAliases(change).join('、') }}。</p>
                <button type="button" @click="adopt(change, true)">{{ change.field === 'aliases' && Array.isArray(change.value) ? '合并别名' : keepManual(change.field as DraftField) ? '替换手工修改' : '采纳此项' }}</button>
                <button v-if="removedAliases(change).length" type="button" @click="replaceAliases(change)">仅保留建议别名</button>
              </li>
            </ul>
            <button v-if="draft.action !== 'clarify' && draft.changes.length > 0" type="button"
              @click="draft.changes.forEach(change => adopt(change))">采纳全部并保留手工修改</button>
            <details v-if="Object.keys(draft.evidence).length"><summary>查看生成依据</summary>
              <p v-for="(value, key) in draft.evidence" :key="key">{{ sources[key as keyof typeof sources] }} · {{ previewText(value) }}</p>
            </details>
            <label class="admin-field">继续补充或修改要求 <textarea v-model="followup" rows="2" maxlength="850" /></label>
            <button type="button" :disabled="generating || busy || !followup.trim()" @click="generate()">按补充重新生成</button>
          </section>
        </details>
        <div class="admin-field-grid">
          <label class="admin-field">名称 <input v-model="form.name" required /></label>
          <label class="admin-field">口径编码 <input v-model="form.metricKey" :disabled="editing" required /></label>
          <label class="admin-field">业务域 <input v-model="form.domain" placeholder="doctor_performance" /></label>
          <label class="admin-field">单位 <input v-model="form.unit" /></label>
          <label class="admin-field">四舍五入位数 <input v-model="form.rounding" inputmode="numeric" /></label>
          <label class="admin-field">口径依据 <input v-model="form.basis" /></label>
          <label class="admin-field">定义 <textarea v-model="form.definition" rows="2" /></label>
          <label class="admin-field">常见别名（逗号分隔）<input v-model="form.aliases" /></label>
        </div>
        <details><summary>定义与高级配置</summary>
          <div class="admin-field-grid metric-advanced">
            <label class="admin-field">公式 <textarea v-model="form.formula" rows="2" /></label>
            <label class="admin-field">时间基准 <input v-model="form.timeBasis" /></label>
            <label class="admin-field">单位换算系数 <input v-model="form.scale" inputmode="decimal" /></label>
            <label class="admin-field">时区 <input v-model="form.timezone" /></label>
          </div>
          <label class="admin-field metric-advanced">派生算子（JSON）<textarea v-model="form.derivedOf" rows="3" class="mono" /></label>
        </details>
        <label v-if="!editing" class="metric-choice"><input v-model="form.enabled" type="checkbox" /> 保存后启用</label>
        <p class="muted">医生绩效读取业务库已有的指标结果，公式和派生说明用于记录定义。</p>
        <p v-if="error" class="banner error" role="alert">{{ error }}</p>
        <div v-if="latest" class="panel section">
          <button v-if="!editing" type="button" @click="edit(latest)">打开已有指标</button>
          <template v-else>
            <p>当前表单与最新定义的差异</p>
            <p v-for="field in conflictFields" :key="field">{{ labels[field] }} · 最新 {{ previewText(metricForm(latest)[field]) }} · 表单 {{ previewText(form[field]) }}
              <button type="button" @click="form[field] = metricForm(latest)[field]">采用最新值</button></p>
            <button type="button" @click="version = latest.updatedAt; form.enabled = latest.enabled !== false; latest = undefined; error = null">已核对，保留表单并继续</button>
          </template>
        </div>
        <div class="admin-actions"><button class="primary" :disabled="busy || generating || !!latest">保存</button><button type="button" :disabled="busy" @click="closeEditor">取消</button></div>
      </form>
    </AdminDialog>

    <div class="panel section">
      <div class="admin-toolbar"><label class="grow">搜索口径 <input v-model="query" type="search" placeholder="名称、编码、别名、定义或业务域" /></label></div>
      <p v-if="loading" class="admin-empty" role="status">正在读取口径…</p>
      <p v-else-if="!visibleMetrics.length" class="admin-empty">{{ metrics.length ? '没有匹配的口径' : '暂无口径' }}</p>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="口径列表"><table>
        <thead><tr><th>口径</th><th>业务域</th><th>单位</th><th>小数位数</th><th>口径依据</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="metric in visibleMetrics" :key="metric.metricKey">
            <td><span class="admin-cell-main">{{ metric.name || metric.metricKey }}</span><span class="admin-cell-sub mono">{{ metric.metricKey }}</span></td>
            <td class="muted">{{ metric.domain || '—' }}</td>
            <td>{{ metric.unit ?? "-" }}</td>
            <td>{{ metric.rounding ?? '—' }}</td>
            <td>{{ metric.basis || '—' }}</td>
            <td><span class="tag" :class="metric.enabled === false ? 'warn' : 'ok'">{{ metric.enabled === false ? '已停用' : '已启用' }}</span></td>
            <td class="row">
              <button :disabled="busy" @click="edit(metric)">编辑</button>
              <button :disabled="busy" @click="edit(metric, true)">智能补充</button>
              <button :disabled="busy" @click="toggle(metric)">{{ metric.enabled === false ? "启用" : "停用" }}</button>
              <button class="danger" :disabled="busy" @click="remove(metric)">删除</button>
            </td>
          </tr>
        </tbody>
      </table></div>
    </div>
  </div>
</template>

<style scoped>
.metric-advanced { margin-top: 10px; }
.metric-choice { display: inline-flex; align-items: center; gap: 6px; margin: 6px 12px 6px 0; }
.metric-suggestion { margin: 10px 0; }
.metric-suggestion p { margin: 4px 0; overflow-wrap: anywhere; }
.admin-table-wrap table { min-width: 560px; }
</style>

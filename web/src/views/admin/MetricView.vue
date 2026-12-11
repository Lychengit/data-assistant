<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { Plus } from "lucide-vue-next";
import {
  deleteMetric,
  listMetrics,
  setMetricEnabled,
  upsertMetric,
  type MetricDefinition
} from "@/api/admin";
import { ApiError } from "@/api/http";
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
  return metrics.value.filter(metric => `${metric.metricKey} ${metric.name ?? ''} ${metric.domain ?? ''}`.toLowerCase().includes(term));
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
      aliases: form.aliases.split(",").map((item) => item.trim()).filter(Boolean),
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
    });
    message.value = "口径已保存";
    editorOpen.value = false;
    await load();
  } catch (e) {
    error.value = e instanceof SyntaxError ? "派生算子不是合法 JSON" : text(e);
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

function edit(metric: MetricDefinition): void {
  form.metricKey = metric.metricKey;
  form.domain = metric.domain ?? "";
  form.name = metric.name ?? "";
  form.aliases = (metric.aliases ?? []).join(", ");
  form.definition = metric.definition ?? "";
  form.formula = metric.formula ?? "";
  form.timeBasis = metric.timeBasis ?? "";
  form.unit = metric.unit ?? "";
  form.scale = metric.scale === null || metric.scale === undefined ? "" : String(metric.scale);
  form.rounding = metric.rounding === null || metric.rounding === undefined ? "" : String(metric.rounding);
  form.derivedOf = metric.derivedOf ? JSON.stringify(metric.derivedOf) : "";
  form.timezone = metric.timezone ?? "";
  form.basis = metric.basis ?? "";
  form.enabled = metric.enabled !== false;
  editing.value = true;
  error.value = null;
  editorOpen.value = true;
}

function create(): void {
  Object.assign(form, defaults);
  editing.value = false;
  error.value = null;
  editorOpen.value = true;
}

function closeEditor(): void {
  editorOpen.value = false;
  error.value = null;
}

function text(error: unknown): string {
  return error instanceof ApiError ? error.message : String(error);
}

onMounted(load);
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head">
      <div><h1>口径字典</h1><p>维护业务指标的名称、单位、计算精度和口径依据。</p></div>
      <button class="primary admin-actions" :disabled="loading || busy" @click="create"><Plus :size="17" /> 新增口径</button>
    </header>

    <p v-if="message" class="banner" role="status">{{ message }}</p>
    <p v-if="error && !editorOpen" class="banner error" role="alert">{{ error }}</p>

    <AdminDialog :open="editorOpen" :title="editing ? '编辑口径' : '新增口径'" :busy="busy" wide @close="closeEditor">
      <form class="admin-form" @submit.prevent="save">
        <div class="admin-field-grid">
          <label class="admin-field">名称 <input v-model="form.name" required /></label>
          <label class="admin-field">口径编码 <input v-model="form.metricKey" :disabled="editing" required /></label>
          <label class="admin-field">业务域 <input v-model="form.domain" placeholder="doctor_performance" /></label>
          <label class="admin-field">单位 <input v-model="form.unit" /></label>
          <label class="admin-field">四舍五入位数 <input v-model="form.rounding" inputmode="numeric" /></label>
          <label class="admin-field">口径依据 <input v-model="form.basis" /></label>
        </div>
        <details><summary>定义与高级配置</summary>
          <div class="admin-field-grid metric-advanced">
            <label class="admin-field">定义 <textarea v-model="form.definition" rows="2" /></label>
            <label class="admin-field">公式 <textarea v-model="form.formula" rows="2" /></label>
            <label class="admin-field">别名（逗号分隔）<input v-model="form.aliases" /></label>
            <label class="admin-field">时间基准 <input v-model="form.timeBasis" /></label>
            <label class="admin-field">精度 <input v-model="form.scale" inputmode="numeric" /></label>
            <label class="admin-field">时区 <input v-model="form.timezone" /></label>
          </div>
          <label class="admin-field metric-advanced">派生算子（JSON）<textarea v-model="form.derivedOf" rows="3" class="mono" /></label>
        </details>
        <p class="muted">医生绩效查询按指标编码读取启用的口径，使用名称、单位、四舍五入位数和口径依据。公式和派生算子保存在字典中，当前医生绩效接口直接读取业务库已有结果。</p>
        <p v-if="error" class="banner error" role="alert">{{ error }}</p>
        <div class="admin-actions"><button class="primary" :disabled="busy">保存</button><button type="button" :disabled="busy" @click="closeEditor">取消</button></div>
      </form>
    </AdminDialog>

    <div class="panel section">
      <div class="admin-toolbar"><label class="grow">搜索口径 <input v-model="query" type="search" placeholder="名称、编码或业务域" /></label></div>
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
.admin-table-wrap table { min-width: 560px; }
</style>

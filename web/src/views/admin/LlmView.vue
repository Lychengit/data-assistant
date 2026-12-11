<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from "vue";
import { Plus } from "lucide-vue-next";
import {
  deleteLlmProvider,
  listLlmAdapters,
  listLlmProviders,
  setLlmProviderEnabled,
  upsertLlmProvider,
  type LlmAdapterInfo,
  type LlmProvider
} from "@/api/admin";
import { ApiError } from "@/api/http";
import { testModel, testUnsavedModel } from "@/api/workbench";
import AdminDialog from "./AdminDialog.vue";

/**
 * 模型供应商配置（ADR-14 / §20.1.6 / §20.7）。
 *
 * 三条要点：
 *  - **Key 只写不回读**：列表里显示的是 `keyHint`（`sk-****1234`），任何一个响应都不含明文，
 *    所以这个页面拿不到「能拿去调模型」的字符串，也不可能把它泄进浏览器存储或前端日志；
 *  - **同一时刻至多一个生效**：启用一个会自动关掉其它（服务端同事务处理，库里另有唯一索引兜底）；
 *  - 编辑时 `apiKey` 留空 = **密钥不改**（只改端点/模型/开关），不必为了换个 baseUrl 把 Key 重贴一遍。
 */
const providers = ref<LlmProvider[]>([]);
const adapters = ref<LlmAdapterInfo[]>([]);
const error = ref<string | null>(null);
const message = ref<string | null>(null);
const editing = ref(false);
const editorOpen = ref(false);
const busy = ref(false);
const loading = ref(true);
const activeProvider = computed(() => providers.value.find(provider => provider.enabled));
const testing = ref("");
const editorMessage = ref("");

async function probe(provider: LlmProvider): Promise<void> {
  if (testing.value || busy.value) return;
  testing.value = provider.providerId;
  error.value = message.value = null;
  try {
    const result = await testModel(provider.providerId);
    message.value = `「${provider.providerId}」连接成功，耗时 ${result.latencyMs} 毫秒。请求编号 ${result.requestId}`;
  } catch (e) { error.value = text(e); }
  finally { testing.value = ""; }
}

async function probeDraft(): Promise<void> {
  if (testing.value || busy.value) return;
  testing.value = "draft";
  error.value = null;
  editorMessage.value = "";
  try {
    const result = await testUnsavedModel({ adapter: form.adapter, baseUrl: form.baseUrl.trim(), model: form.model.trim(), apiKey: form.apiKey.trim() });
    editorMessage.value = `连接成功，耗时 ${result.latencyMs} 毫秒。请求编号 ${result.requestId}`;
  } catch (e) { error.value = text(e); }
  finally { testing.value = ""; }
}

const form = reactive({
  providerId: "",
  adapter: "deepseek",
  baseUrl: "",
  model: "",
  apiKey: "",
  enabled: false
});

async function load(): Promise<void> {
  error.value = null;
  try {
    providers.value = await listLlmProviders();
  } catch (e) {
    error.value = text(e);
  }
}

async function loadAdapters(): Promise<void> {
  try {
    adapters.value = await listLlmAdapters();
    applyAdapterDefaults();
  } catch (e) {
    error.value = text(e);
  }
}

/** 切适配器时把空的端点/模型补上默认值；已经填过的不覆盖。 */
function applyAdapterDefaults(): void {
  const adapter = adapters.value.find((item) => item.id === form.adapter);
  if (!adapter) {
    return;
  }
  if (!form.baseUrl.trim() && adapter.defaultBaseUrl) {
    form.baseUrl = adapter.defaultBaseUrl;
  }
  if (!form.model.trim() && adapter.defaultModel) {
    form.model = adapter.defaultModel;
  }
}

watch(() => form.adapter, applyAdapterDefaults);

async function save(): Promise<void> {
  if (busy.value || testing.value) return;
  if (form.enabled && !confirmSwitch(form.providerId)) return;
  busy.value = true;
  message.value = null;
  error.value = null;
  try {
    const saved = await upsertLlmProvider({
      providerId: form.providerId.trim(),
      adapter: form.adapter,
      baseUrl: form.baseUrl.trim(),
      model: form.model.trim(),
      // 空串按「不变」处理：新增时服务端会明确拒绝「没有 Key 的新供应商」
      apiKey: form.apiKey.trim() || null,
      enabled: form.enabled
    });
    message.value = `已保存 ${saved.providerId}`;
    form.apiKey = "";
    editorOpen.value = false;
    await load();
  } catch (e) {
    error.value = text(e);
  } finally { busy.value = false; }
}

async function toggle(provider: LlmProvider): Promise<void> {
  if (busy.value || testing.value) return;
  if (!provider.enabled && !confirmSwitch(provider.providerId)) return;
  busy.value = true;
  error.value = null;
  message.value = null;
  try {
    await setLlmProviderEnabled(provider.providerId, !provider.enabled);
    message.value = provider.enabled
      ? `${provider.providerId} 已停用`
      : `已切换到 ${provider.providerId}`;
    await load();
  } catch (e) {
    error.value = text(e);
  } finally { busy.value = false; }
}

function confirmSwitch(providerId: string): boolean {
  return !activeProvider.value || activeProvider.value.providerId === providerId
    || window.confirm(`切换到「${providerId}」？新的聊天、技能生成和使用当前模型的索引请求将采用新配置。`);
}

async function remove(provider: LlmProvider): Promise<void> {
  if (busy.value || !window.confirm(`删除模型供应商「${provider.providerId}」？`)) return;
  busy.value = true;
  error.value = null;
  editorMessage.value = "";
  message.value = null;
  try {
    await deleteLlmProvider(provider.providerId);
    await load();
  } catch (e) {
    error.value = text(e);
  } finally { busy.value = false; }
}

function edit(provider: LlmProvider): void {
  editing.value = true;
  form.providerId = provider.providerId;
  form.adapter = provider.adapter;
  form.baseUrl = provider.baseUrl;
  form.model = provider.model;
  form.apiKey = "";
  form.enabled = provider.enabled;
  error.value = null;
  editorMessage.value = "";
  editorOpen.value = true;
}

function reset(): void {
  editing.value = false;
  form.providerId = "";
  form.adapter = "deepseek";
  form.baseUrl = "";
  form.model = "";
  form.apiKey = "";
  form.enabled = false;
  applyAdapterDefaults();
}

function create(): void {
  reset();
  error.value = null;
  editorOpen.value = true;
}

function closeEditor(): void {
  editorOpen.value = false;
  form.apiKey = "";
  error.value = null;
}

function text(error: unknown): string {
  return error instanceof ApiError ? error.message : String(error);
}

onMounted(async () => {
  await load();
  await loadAdapters();
  loading.value = false;
});
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head">
      <div><h1>模型供应商</h1><p>配置 OpenAI 兼容模型。启用新供应商时会切换当前生效配置。</p></div>
      <button class="primary admin-actions" :disabled="loading || busy" @click="create"><Plus :size="17" /> 新增供应商</button>
    </header>
    <p v-if="message" class="banner" role="status">{{ message }}</p>
    <p v-if="error && !editorOpen" class="banner error" role="alert">{{ error }}</p>
    <div v-if="!loading && providers.length" class="panel">
      <div class="admin-actions"><strong>当前生效</strong><span class="tag" :class="activeProvider ? 'ok' : 'warn'">{{ activeProvider?.providerId ?? '无生效供应商' }}</span>
        <span v-if="activeProvider" class="mono muted">{{ activeProvider.model }}</span>
      </div>
    </div>

    <AdminDialog :open="editorOpen" :title="editing ? '编辑模型供应商' : '新增模型供应商'" :busy="busy || testing === 'draft'" @close="closeEditor">
      <form class="admin-form" @submit.prevent="save">
      <div class="admin-field-grid">
        <label class="admin-field">供应商标识<input v-model="form.providerId" placeholder="deepseek" :disabled="editing" required /></label>
        <label class="admin-field">
          适配器
          <select v-model="form.adapter">
            <option v-for="adapter in adapters" :key="adapter.id" :value="adapter.id">{{ adapter.id }}</option>
          </select>
        </label>
      </div>
        <label class="admin-field">模型名<input v-model="form.model" placeholder="deepseek-flash" required /></label>
        <label class="admin-field">接口地址<input v-model="form.baseUrl" placeholder="https://api.deepseek.com" required /></label>
        <label class="admin-field">
          API Key
          <input v-model="form.apiKey" type="password" autocomplete="new-password" :required="!editing" :placeholder="editing ? '留空则保留现有密钥' : '输入 API Key'" />
        </label>
        <label class="admin-check"><input type="checkbox" v-model="form.enabled" />保存后启用</label>
        <p v-if="error" class="banner error" role="alert">{{ error }}</p>
        <p v-if="editorMessage" class="banner" role="status">{{ editorMessage }}</p>
        <div class="admin-actions"><button class="primary" :disabled="busy || !!testing">保存</button><button type="button" :disabled="busy || !!testing || !form.baseUrl.trim() || !form.model.trim() || !form.apiKey.trim()" @click="probeDraft">{{ testing === 'draft' ? '测试中…' : '测试当前输入' }}</button><button type="button" :disabled="busy || testing === 'draft'" @click="closeEditor">取消</button></div>
      </form>
    </AdminDialog>

    <div class="panel">
      <h2>供应商列表</h2>
      <p v-if="loading" class="admin-empty" role="status">正在读取供应商…</p>
      <p v-else-if="!providers.length" class="admin-empty">尚未配置模型供应商</p>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="供应商列表"><table>
        <thead>
          <tr>
            <th>供应商</th><th>模型与接口</th><th>密钥</th><th>状态</th><th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="provider in providers" :key="provider.providerId">
            <td><span class="admin-cell-main">{{ provider.providerId }}</span><span class="admin-cell-sub">{{ provider.adapter }}</span></td>
            <td><span class="mono admin-cell-main">{{ provider.model }}</span><span class="admin-cell-sub">{{ provider.baseUrl }}</span></td>
            <td class="mono muted">{{ provider.keyHint }}</td>
            <td><span class="tag" :class="provider.enabled ? 'ok' : 'danger'">{{ provider.enabled ? "生效中" : "停用" }}</span></td>
            <td class="row">
              <button :disabled="busy || !!testing" @click="probe(provider)">{{ testing === provider.providerId ? '测试中…' : '测试连接' }}</button>
              <button :disabled="busy" @click="edit(provider)">编辑</button>
              <button :disabled="busy" @click="toggle(provider)">{{ provider.enabled ? "停用" : "启用" }}</button>
              <button class="danger" :disabled="busy" @click="remove(provider)">删除</button>
            </td>
          </tr>
        </tbody>
      </table></div>
    </div>
  </div>
</template>

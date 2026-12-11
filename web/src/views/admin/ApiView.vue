<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listApis, setApiEnabled, type ApiRegistration } from "@/api/admin";
import { ApiError } from "@/api/http";

const apis = ref<ApiRegistration[]>([]);
const error = ref<string | null>(null);
const busy = ref<string | null>(null);
const loading = ref(true);
const query = ref("");
const status = ref("all");
const visibleApis = computed(() => {
  const term = query.value.trim().toLowerCase();
  return apis.value.filter(api => `${api.endpointCode} ${api.service}`.toLowerCase().includes(term)
    && (status.value === "all" || api.enabled === (status.value === "enabled")));
});

async function load(): Promise<void> {
  loading.value = true;
  try {
    apis.value = await listApis();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : String(e);
  } finally { loading.value = false; }
}

async function toggle(api: ApiRegistration): Promise<void> {
  if (busy.value) return;
  busy.value = api.endpointCode;
  error.value = null;
  try {
    await setApiEnabled(api.endpointCode, !api.enabled);
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : String(e);
  } finally {
    busy.value = null;
  }
}

onMounted(load);
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head"><div><h1>业务接口</h1><p>管理已登记接口。停用会阻止调用，授权记录会保留。</p></div></header>
    <p v-if="error" class="banner error" role="alert">{{ error }}</p>
    <div class="panel">
      <div class="admin-toolbar">
        <label class="grow">搜索接口 <input v-model="query" type="search" placeholder="接口编码或业务服务" /></label>
        <label>状态 <select v-model="status"><option value="all">全部</option><option value="enabled">已启用</option><option value="disabled">已停用</option></select></label>
      </div>
      <p v-if="loading && !apis.length" class="admin-empty" role="status">正在读取接口…</p>
      <p v-else-if="!visibleApis.length" class="admin-empty">{{ apis.length ? '没有符合条件的接口' : '暂无已登记接口' }}</p>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="业务接口列表"><table>
        <thead><tr><th>接口编码</th><th>业务服务</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="api in visibleApis" :key="api.endpointCode">
            <td><span class="mono admin-cell-main">{{ api.endpointCode }}</span><span v-if="api.requiredSkillCode" class="admin-cell-sub">专属技能 · {{ api.requiredSkillCode }}</span></td>
            <td>{{ api.service }}</td>
            <td><span class="tag" :class="api.enabled ? 'ok' : 'danger'">{{ api.enabled ? "启用" : "停用" }}</span></td>
            <td><button :disabled="!!busy" @click="toggle(api)">{{ busy === api.endpointCode ? '保存中…' : api.enabled ? '停用' : '启用' }}</button></td>
          </tr>
        </tbody>
      </table></div>
    </div>
  </div>
</template>

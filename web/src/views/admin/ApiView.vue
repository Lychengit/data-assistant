<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listApis, listRoles, listRoleApi, listRoleFeatures, listRoleSkill, listSkills, setApiEnabled, skillDetail, type ApiRegistration } from "@/api/admin";
import { ApiError } from "@/api/http";
import { endpointMetadata, type EndpointMetadata } from "@/api/workbench";
import AdminDialog from "./AdminDialog.vue";

const apis = ref<ApiRegistration[]>([]);
const error = ref<string | null>(null);
const busy = ref<string | null>(null);
const loading = ref(true);
const query = ref("");
const status = ref("all");
const metadata = ref<Record<string, EndpointMetadata>>({});
const metadataFailed = ref(false);
const detail = ref<ApiRegistration>();
const dependencies = ref<{ skillCode: string; name: string; active: boolean }[]>([]);
const affectedRoles = ref<{ roleCode: string; roleName: string; direct: boolean; via: string[] }[]>([]);
const impactLoading = ref(false);
const impactError = ref("");
const service = ref("");
const services = computed(() => [...new Set(apis.value.map(api => api.service))].sort());
const visibleApis = computed(() => {
  const term = query.value.trim().toLowerCase();
  return apis.value.filter(api => `${api.endpointCode} ${api.service} ${metadata.value[api.endpointCode]?.name ?? ''} ${metadata.value[api.endpointCode]?.summary ?? ''}`.toLowerCase().includes(term)
    && (!service.value || api.service === service.value)
    && (status.value === "all" || api.enabled === (status.value === "enabled")));
});

async function load(): Promise<void> {
  loading.value = true;
  error.value = null;
  try {
    apis.value = await listApis();
    await loadMetadata();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : String(e);
  } finally { loading.value = false; }
}

async function loadMetadata(): Promise<void> {
  metadataFailed.value = false;
  try { metadata.value = await endpointMetadata(apis.value.map(api => api.endpointCode)); }
  catch { metadata.value = {}; metadataFailed.value = true; }
}

let detailsGeneration = 0;

async function openDetails(api: ApiRegistration): Promise<void> {
  const generation = ++detailsGeneration;
  const current = () => detailsGeneration === generation && detail.value?.endpointCode === api.endpointCode;
  detail.value = api;
  impactLoading.value = true;
  impactError.value = "";
  dependencies.value = [];
  affectedRoles.value = [];
  try {
    const [skills, roles] = await Promise.all([listSkills(), listRoles()]);
    const bindings = await Promise.all(skills.map(skill => skillDetail(skill.skillCode)));
    const linked = skills.filter((_, i) => bindings[i].boundEndpointCodes.includes(api.endpointCode));
    const grants = await Promise.all(roles.map(async role => {
      if (api.requiredSkillCode) {
        const grants = await listRoleFeatures(role.roleCode);
        const feature = grants.find(item => item.skillCode === api.requiredSkillCode && item.enabled);
        return { ...role, direct: false, via: feature ? [`功能权限 · ${feature.name}`] : [] };
      }
      const [direct, skill] = await Promise.all([listRoleApi(role.roleCode), listRoleSkill(role.roleCode)]);
      return { ...role, direct: direct.some(grant => grant.endpointCode === api.endpointCode),
        via: linked.filter(item => item.status === "active" && !item.featureCode
          && skill.some(grant => grant.skillCode === item.skillCode && grant.canView)).map(item => item.name) };
    }));
    if (!current()) return;
    dependencies.value = linked.map(skill => ({ skillCode: skill.skillCode, name: skill.name, active: skill.status === "active" }));
    affectedRoles.value = grants.filter(grant => grant.direct || grant.via.length);
  } catch (e) { if (current()) impactError.value = e instanceof Error ? e.message : "无法核对授权影响"; }
  finally { if (current()) impactLoading.value = false; }
}

async function toggle(api: ApiRegistration): Promise<void> {
  if (busy.value) return;
  if (api.enabled && !window.confirm(`停用「${metadata.value[api.endpointCode]?.name ?? api.endpointCode}」？所有已授权角色和技能都会暂时无法调用。`)) return;
  busy.value = api.endpointCode;
  error.value = null;
  try {
    await setApiEnabled(api.endpointCode, !api.enabled);
    detail.value = undefined;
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
    <p v-if="metadataFailed" class="banner" role="status">暂时无法读取业务服务的接口说明。 <button type="button" @click="loadMetadata">重试读取说明</button></p>
    <AdminDialog :open="!!detail" :title="detail ? metadata[detail.endpointCode]?.name || detail.endpointCode : '接口详情'" :busy="!!busy" wide @close="detail = undefined">
      <div v-if="detail" class="admin-form">
        <p>{{ metadata[detail.endpointCode]?.summary || '当前未取得接口用途说明' }}</p>
        <p>服务 {{ detail.service }} · 编码 {{ detail.endpointCode }} · {{ detail.enabled ? '配置已启用' : '配置已停用' }}</p>
        <p v-if="metadata[detail.endpointCode]">{{ metadata[detail.endpointCode].write ? '写入' : '读取' }} · {{ metadata[detail.endpointCode].write && metadata[detail.endpointCode].confirmation === 'DEFAULT' ? '需要二次确认' : '无需二次确认' }} · 代码目录可读</p>
        <p v-else>代码目录中暂未取得该接口，执行可用性待核对。</p>
        <p v-if="detail.requiredSkillCode">此接口仅供系统内置技能使用。可在「角色授权 → 功能权限」中调整使用范围。</p>
        <details v-if="metadata[detail.endpointCode]?.paramSchema"><summary>请求参数契约</summary><pre>{{ JSON.stringify(metadata[detail.endpointCode].paramSchema, null, 2) }}</pre></details>
        <details v-if="metadata[detail.endpointCode]?.resultSchema"><summary>成功响应契约</summary><pre>{{ JSON.stringify(metadata[detail.endpointCode].resultSchema, null, 2) }}</pre></details>
        <details v-if="metadata[detail.endpointCode]?.metadataVersion"><summary>契约版本</summary><pre>{{ metadata[detail.endpointCode].metadataVersion }}</pre></details>
        <p v-if="metadata[detail.endpointCode]?.whenToUse?.length">适用场景　{{ metadata[detail.endpointCode].whenToUse?.join('、') }}</p>
        <p v-if="metadata[detail.endpointCode]?.whenNotToUse?.length">不适用场景　{{ metadata[detail.endpointCode].whenNotToUse?.join('、') }}</p>
        <p v-if="impactLoading" role="status">正在核对关联技能和角色…</p>
        <p v-else-if="impactError" role="alert">{{ impactError }} <button type="button" @click="openDetails(detail)">重试</button></p>
        <template v-else>
          <p>关联技能　{{ dependencies.map(item => item.active ? item.name : `${item.name}（未启用）`).join('、') || '无' }}</p>
          <ul v-if="affectedRoles.length"><li v-for="role in affectedRoles" :key="role.roleCode">{{ role.roleName }} · {{ [role.direct ? '角色直配' : '', ...role.via].filter(Boolean).join('、') }}</li></ul>
          <p v-else>暂无相关角色授权。</p>
          <p v-if="!detail.enabled">接口已停用，配置的授权将在接口启用后生效。</p>
        </template>
        <div class="admin-actions"><button type="button" :disabled="!!busy || impactLoading || !!impactError" @click="toggle(detail)">{{ detail.enabled ? '停用接口' : '启用接口' }}</button><RouterLink :to="{ name: 'admin-role-grant' }">角色授权</RouterLink></div>
      </div>
    </AdminDialog>
    <div class="panel">
      <div class="admin-toolbar">
        <label class="grow">搜索接口 <input v-model="query" type="search" placeholder="名称、用途、编码或服务" /></label>
        <label>服务 <select v-model="service"><option value="">全部服务</option><option v-for="name in services" :key="name">{{ name }}</option></select></label>
        <label>状态 <select v-model="status"><option value="all">全部</option><option value="enabled">已启用</option><option value="disabled">已停用</option></select></label>
      </div>
      <p v-if="loading && !apis.length" class="admin-empty" role="status">正在读取接口…</p>
      <p v-else-if="!visibleApis.length" class="admin-empty">{{ apis.length ? '没有符合条件的接口' : '暂无已登记接口' }}</p>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="业务接口列表"><table>
        <thead><tr><th>接口编码</th><th>业务服务</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="api in visibleApis" :key="api.endpointCode">
            <td><span class="admin-cell-main">{{ metadata[api.endpointCode]?.name || api.endpointCode }}</span><span v-if="metadata[api.endpointCode]?.name" class="admin-cell-sub mono">{{ api.endpointCode }}</span><span v-if="api.requiredSkillCode" class="admin-cell-sub">系统功能专用</span></td>
            <td>{{ api.service }}</td>
            <td><span class="tag" :class="api.enabled ? 'ok' : 'danger'">{{ api.enabled ? "启用" : "停用" }}</span></td>
            <td><button type="button" :disabled="!!busy || impactLoading" @click="openDetails(api)">查看详情</button></td>
          </tr>
        </tbody>
      </table></div>
    </div>
  </div>
</template>

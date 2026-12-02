<script setup lang="ts">
import { onMounted, ref } from "vue";
import { listApis, setApiEnabled, type ApiRegistration } from "@/api/admin";
import { ApiError } from "@/api/http";

const apis = ref<ApiRegistration[]>([]);
const error = ref<string | null>(null);
const busy = ref<string | null>(null);

async function load(): Promise<void> {
  try {
    apis.value = await listApis();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : String(e);
  }
}

async function toggle(api: ApiRegistration): Promise<void> {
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
  <div>
    <h1>接口启停</h1>
    <p class="muted">接口由业务服务代码声明并自动登记。停用后，网关拒绝调用；角色和技能的授权记录保留。</p>
    <p v-if="error" class="banner error">{{ error }}</p>
    <div class="panel">
      <table>
        <thead><tr><th>接口编码</th><th>业务服务</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="api in apis" :key="api.endpointCode">
            <td class="mono">{{ api.endpointCode }}</td>
            <td>{{ api.service }}</td>
            <td><span class="tag" :class="api.enabled ? 'ok' : 'danger'">{{ api.enabled ? "启用" : "停用" }}</span></td>
            <td><button :disabled="busy === api.endpointCode" @click="toggle(api)">{{ api.enabled ? "停用" : "启用" }}</button></td>
          </tr>
          <tr v-if="!apis.length"><td colspan="4" class="muted">暂无已登记的接口编码。</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

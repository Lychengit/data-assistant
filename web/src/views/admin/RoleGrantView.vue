<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { BookMarked, Clock3, Sparkles } from "lucide-vue-next";
import {
  listApis,
  listRoleApi,
  listRoleFeatures,
  listRoles,
  listRoleSkill,
  listSkills,
  skillDetail,
  revokeRoleApi,
  revokeRoleSkill,
  saveRoleFeature,
  upsertRoleApi,
  upsertRoleSkill,
  type ApiRegistration,
  type RoleApiGrant,
  type RoleFeatureGrant,
  type RoleSkillGrant,
  type RoleSummary,
  type SkillSummary
} from "@/api/admin";
import { ApiError } from "@/api/http";
import { endpointMetadata, type EndpointMetadata } from "@/api/workbench";
import { useRouter } from "vue-router";
import AdminDialog from "./AdminDialog.vue";

/**
 * M2 角色授权（§18.4.6 M2 / §4.6 / §19.1）：「哪些角色能用哪些技能 / 能调哪些接口」就在这一页配。
 *
 * 内置管理技能只由功能权限授予。以下授权并集适用于普通业务技能和接口：
 *  - `role_skill`（技能）：配了技能，这个角色**就获得了该技能绑定并审核通过的接口**（`skill_api`），
 *    同时这一轮模型看得到这个技能包。所以**技能是不用再逐个接口授一遍的**；
 *  - `role_api`（直配）：只管**没绑进技能**的接口。写接口也可以绑进技能给（2026-09-27 起不再限制），
 *    直配留给「不想让整个技能都拿到、只想单授给某个角色」的接口。
 *  - 接口是否真的能调，看页面「实际来源」列：技能带的、直配的、两者都有，都算。
 *
 * <p>数据范围**不在这里配**：范围由接口服务基于登录人自己推导（写在接口 SQL 里，§19.1）。
 * 把范围挂到授权行上，等于让权限库去猜业务表结构，接口一复杂就得改权限库。
 */
const router = useRouter();

const roles = ref<RoleSummary[]>([]);
const roleCode = ref("admin");
const features = ref<RoleFeatureGrant[]>([]);
const featureIcons = { USER_MEMORY: BookMarked, PERSONAL_SKILL: Sparkles, SCHEDULED_TASK: Clock3 };
const skills = ref<SkillSummary[]>([]);
const apis = ref<ApiRegistration[]>([]);
const metadata = ref<Record<string, EndpointMetadata>>({});
const catalogStatus = ref<Record<string, boolean>>({});
const catalogRequests = new Map<string, symbol>();
const receipt = ref<{ endpoint: string; configured: boolean; availability: string }[]>([]);
const skillGrants = ref<RoleSkillGrant[]>([]);
const apiGrants = ref<RoleApiGrant[]>([]);
/** 技能绑定并已审核的接口（`skill_api`），形如 `doctor.list`；键是技能编码 */
const boundEndpointCodes = ref<Record<string, string[]>>({});
const busy = ref(false);
const loading = ref(true);
const grantsReady = ref(false);
const message = ref<string | null>(null);
const error = ref<string | null>(null);
const tab = ref<"features" | "skills" | "apis">("features");
const query = ref("");
const batchOpen = ref(false);
const batchCodes = ref<string[]>([]);
const batchMode = ref<"grant" | "revoke">("grant");
const batchPreview = ref(false);
const batchFailed = ref<string[]>([]);
const term = computed(() => query.value.trim().toLowerCase());
const visibleSkills = computed(() => skills.value.filter(skill => `${skill.name} ${skill.skillCode}`.toLowerCase().includes(term.value)));
const visibleApis = computed(() => apis.value.filter(api => `${api.endpointCode} ${api.service} ${metadata.value[api.endpointCode]?.name ?? ''} ${metadata.value[api.endpointCode]?.summary ?? ''}`.toLowerCase().includes(term.value)));

const currentRole = computed(() => roles.value.find((role) => role.roleCode === roleCode.value) ?? null);
const batchOptions = computed(() => visibleApis.value.filter(api =>
  (batchMode.value === "grant" ? !apiGrant(api.endpointCode) : !!apiGrant(api.endpointCode))));

function startBatch(): void {
  batchCodes.value = [];
  batchMode.value = "grant";
  batchPreview.value = false;
  batchFailed.value = [];
  batchOpen.value = true;
}

async function applyBatch(): Promise<void> {
  if (busy.value || !grantsReady.value || !batchPreview.value) return;
  const role = roleCode.value;
  const selected = [...batchCodes.value];
  busy.value = true;
  const failures: string[] = [];
  const updated: { endpoint: string; configured: boolean }[] = [];
  try {
    for (const code of selected) {
      try {
        const result = batchMode.value === "grant" ? await upsertRoleApi(role, code) : await revokeRoleApi(role, code);
        updated.push({ endpoint: code, configured: result.configured });
      } catch { failures.push(code); }
    }
    await loadGrants();
    await refreshAvailability(updated.map(item => item.endpoint));
    showReceipt(updated);
    batchFailed.value = failures;
    batchCodes.value = failures;
    message.value = `已处理 ${selected.length - failures.length} 项${failures.length ? `，${failures.length} 项失败` : ''}。`;
    if (!failures.length) batchOpen.value = false;
  } finally { busy.value = false; }
}

/** 授权行的存在就是"配过"；`canView` 只在这一行配过但被设成不可见时才有区别（界面上单独标出来）。 */
function skillGrant(skillCode: string): RoleSkillGrant | undefined {
  return skillGrants.value.find((grant) => grant.skillCode === skillCode);
}

function apiGrant(endpointCode: string | null | undefined): RoleApiGrant | undefined {
  return endpointCode ? apiGrants.value.find((grant) => grant.endpointCode === endpointCode) : undefined;
}

async function loadCatalog(): Promise<void> {
  loading.value = true;
  grantsReady.value = false;
  error.value = null;
  try {
    const [allRoles, allSkills, allApis] = await Promise.all([listRoles(), listSkills(), listApis()]);
    roles.value = allRoles;
    // 内置技能及专属管理接口都随功能授权，不能走业务技能或单独直配入口。
    skills.value = allSkills.filter(skill => !skill.featureCode);
    apis.value = allApis.filter(api => !api.requiredSkillCode);
    void refreshAvailability(apis.value.map(api => api.endpointCode));
    if (roles.value.length && !roles.value.some((role) => role.roleCode === roleCode.value)) {
      roleCode.value = roles.value[0].roleCode;
    }
    // 绑定接口是「配了技能就顺带拿到哪些接口」的唯一事实，必须取回来——否则管理员配之前看不到它会带来什么，
    // 只能靠猜（这也正是"要不要再逐个接口授一遍"这个疑问的来源）。
    const details = await Promise.all(skills.value.map((skill) => skillDetail(skill.skillCode)));
    boundEndpointCodes.value = Object.fromEntries(
      skills.value.map((skill, index) => [skill.skillCode, details[index].boundEndpointCodes ?? []])
    );
    if (roles.value.length) await loadGrants();
  } catch (e) {
    error.value = text(e);
  } finally { loading.value = false; }
}

async function refreshAvailability(codes: string[]): Promise<void> {
  if (!codes.length) return;
  // 授权提交已经结束。目录故障仅影响可用性核验，迟到的旧响应不能覆盖新状态。
  const generation = Symbol();
  for (const code of codes) catalogRequests.set(code, generation);
  let current: Record<string, EndpointMetadata> | undefined;
  try { current = await endpointMetadata(codes); } catch { /* 保留为待核验。 */ }
  const states = { ...catalogStatus.value };
  const details = { ...metadata.value };
  for (const code of codes) {
    if (catalogRequests.get(code) !== generation) continue;
    if (current?.[code]) details[code] = current[code];
    if (current) states[code] = code in current;
    else delete states[code];
  }
  catalogStatus.value = states;
  metadata.value = details;
}

function availability(api: ApiRegistration): string {
  if (!(apiGrant(api.endpointCode)?.endpointEnabled ?? api.enabled)) return "接口已停用";
  if (!apiGrant(api.endpointCode) && !skillsBringing(api).length) return "此角色无调用授权";
  const verified = catalogStatus.value[api.endpointCode];
  return verified === true ? "网关目录已核验" : verified === false ? "服务目录暂不可用" : "服务目录待核验";
}

function showReceipt(updated: { endpoint: string; configured: boolean }[]): void {
  receipt.value = updated.map(item => {
    const api = apis.value.find(row => row.endpointCode === item.endpoint);
    return { ...item, availability: api && grantsReady.value ? availability(api) : "当前状态待核验" };
  });
}

async function loadGrants(): Promise<void> {
  const role = roleCode.value.trim();
  if (!role) {
    error.value = "请选择要配置的角色";
    return;
  }
  error.value = null;
  if (!busy.value) grantsReady.value = false;
  loading.value = true;
  try {
    const [grantedFeatures, grantedSkills, grantedApis] = await Promise.all([
      listRoleFeatures(role), listRoleSkill(role), listRoleApi(role)
    ]);
    features.value = grantedFeatures;
    skillGrants.value = grantedSkills;
    apiGrants.value = grantedApis;
    grantsReady.value = true;
  } catch (e) {
    grantsReady.value = false;
    error.value = text(e);
  } finally { loading.value = false; }
}

function selectRole(): void {
  message.value = null;
  receipt.value = [];
  void loadGrants();
}

async function toggleFeature(feature: RoleFeatureGrant, event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const wanted = input.checked;
  if (!wanted && feature.featureCode === "SCHEDULED_TASK" &&
    !window.confirm("关闭定时任务后，失去全部定时授权的用户将暂停现有计划。重新获得授权后，需由本人恢复计划。继续关闭？")) {
    input.checked = true;
    return;
  }
  await toggle(input, wanted, async () => {
    const saved = await saveRoleFeature(roleCode.value, feature.featureCode, wanted);
    message.value = `${currentRole.value?.roleName ?? roleCode.value}已${saved.enabled ? "开启" : "关闭"}「${saved.name}」`;
  });
}

async function toggleSkill(skill: SkillSummary, event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const wanted = input.checked;
  await toggle(input, wanted, async () => {
    if (wanted) {
      await upsertRoleSkill(roleCode.value, skill.skillCode, true);
      message.value = `已保存 ${roleCode.value} 的技能授权：${skill.skillCode}${skill.status === "active" ? "" : "（技能启用后生效）"}`;
    } else {
      await revokeRoleSkill(roleCode.value, skill.skillCode);
      message.value = `已撤销：${roleCode.value} 不再可用技能 ${skill.skillCode}`;
    }
  });
}

async function toggleApi(api: ApiRegistration, event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const wanted = input.checked;
  if (!api.endpointCode) {
    input.checked = false;
    error.value = "这条接口尚无接口编码，不能授权";
    return;
  }
  await toggle(input, wanted, async () => {
    const role = roleCode.value;
    const code = api.endpointCode;
    const result = wanted ? await upsertRoleApi(role, code) : await revokeRoleApi(role, code);
    message.value = `${role} 的接口直配授权${result.configured ? '已保存' : '已撤销'}`;
    await loadGrants();
    await refreshAvailability([code]);
    showReceipt([{ endpoint: code, configured: result.configured }]);
  });
}

/**
 * 勾选即落库：授权改动零缓存、下一轮对话就生效（§0.3-4），所以不留"保存"按钮——
 * 留了反而会出现"界面勾着、库里没有"的中间态。提交失败时把勾**弹回去**，不让界面撒谎。
 */
async function toggle(input: HTMLInputElement, wanted: boolean, write: () => Promise<void>): Promise<void> {
  if (busy.value || !grantsReady.value) {
    input.checked = !wanted;
    return;
  }
  busy.value = true;
  message.value = null;
  error.value = null;
  receipt.value = [];
  try {
    await write();
    if (!receipt.value.length) await loadGrants();
  } catch (e) {
    input.checked = !wanted;
    error.value = text(e);
  } finally {
    busy.value = false;
  }
}

function label(api: ApiRegistration): string {
  return metadata.value[api.endpointCode]?.name || api.endpointCode;
}

/** 这个技能绑定并已审核的接口。 */
function routesOf(skillCode: string): string[] {
  return boundEndpointCodes.value[skillCode] ?? [];
}

/** 技能绑定使用接口编码。 */
function routeOf(api: ApiRegistration): string {
  return api.endpointCode ?? "";
}

/**
 * 技能表「自带接口」列：服务名对这一眼判断没帮助（整包都挂在同一个接口服务上），
 * 去掉前缀只留「方法 路径」。空包要说清楚是空的，别让人以为是没加载出来。
 */
function routesLabel(skillCode: string): string {
  const routes = routesOf(skillCode);
  return routes.length ? routes.map(code => metadata.value[code]?.name || code).join("、") : "无";
}

/**
 * 去「技能包 M3」配这个技能的绑定接口。
 * 「技能 ↔ 接口」只有那一个写口子（`skill_api`，见 SkillView），这页管的是"哪个角色能看到这个技能"；
 * 但管理员在这页看到「自带接口」是空的时，第一反应就是在这里改——给条直达路径，
 * 不然只会得出"没地方配"的结论。
 */
function editBindings(skillCode: string): void {
  router.push({ path: "/admin/skill", query: { bind: skillCode } });
}

/**
 * 接口表「实际来源」列：这行的调用权到底从哪来。
 * 技能带过来的也要算——这行的勾没打，不代表这个角色调不动它，界面必须说出来（§4.6 并集）。
 */
function apiSource(api: ApiRegistration): string {
  const bySkills = skillsBringing(api);
  const direct = apiGrant(api.endpointCode) !== undefined;
  const names = bySkills.map(code => skills.value.find(skill => skill.skillCode === code)?.name ?? code);
  if (bySkills.length && direct) return `技能（${names.join("、")}）+ 角色直配`;
  if (bySkills.length) return `技能（${names.join("、")}）`;
  return direct ? "仅直配" : "无";
}

/** 当前角色已配的技能里，谁把这个接口带进来了。 */
function skillsBringing(api: ApiRegistration): string[] {
  return skillGrants.value
    .filter(grant => grant.canView && skills.value.some(skill => skill.skillCode === grant.skillCode && skill.status === "active"))
    .map((grant) => grant.skillCode)
    .filter((skillCode) => routesOf(skillCode).includes(routeOf(api)));
}

function text(error: unknown): string {
  return error instanceof ApiError ? error.message : String(error);
}

onMounted(loadCatalog);
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head"><div><h1>角色授权</h1><p>选择角色，配置系统功能、业务技能和接口。勾选后即时保存。</p></div><RouterLink :to="{ name: 'admin-audit', query: { tab: 'config' } }">查看配置审计</RouterLink></header>

    <div class="panel section">
      <div class="admin-toolbar role-select">
        <label class="grow">
          <span>当前角色</span>
          <select v-model="roleCode" :disabled="loading || busy || !roles.length" @change="selectRole">
            <option v-if="!roles.length" :value="roleCode">{{ loading ? '正在读取角色…' : '暂无可配置角色' }}</option>
            <option v-for="role in roles" :key="role.roleCode" :value="role.roleCode">
              {{ role.roleName }}（{{ role.roleCode }}）
            </option>
          </select>
        </label>
        <button v-if="error && !loading" type="button" :disabled="busy" @click="loadCatalog">重新加载</button>
      </div>
      <p v-if="currentRole?.remark" class="muted">{{ currentRole.remark }}</p>
      <p v-if="message" class="banner" role="status">{{ message }}</p>
      <p v-if="error" class="banner error" role="alert">{{ error }}</p>
    </div>

    <div v-if="grantsReady" class="admin-tabs" role="group" aria-label="授权类型">
      <button type="button" :aria-pressed="tab === 'features'" @click="tab = 'features'; query = ''">功能权限</button>
      <button type="button" :aria-pressed="tab === 'skills'" @click="tab = 'skills'; query = ''">技能授权</button>
      <button type="button" :aria-pressed="tab === 'apis'" @click="tab = 'apis'; query = ''">接口直配</button>
    </div>

    <section v-if="grantsReady && tab === 'features'" class="panel feature-panel" aria-label="系统功能授权">
      <h2>系统功能</h2>
      <p class="muted">开启后自动提供对应的内置技能，无需再授权技能或接口。用户拥有的多个角色权限合并生效。</p>
      <label v-for="feature in features" :key="feature.featureCode" class="feature-row">
        <span class="feature-icon"><component :is="featureIcons[feature.featureCode]" :size="19" /></span>
        <span class="feature-details">
          <strong>{{ feature.name }}</strong>
          <span>{{ feature.description }}</span>
          <small>内置技能 · {{ feature.skillName }}</small>
        </span>
        <span class="feature-state">{{ feature.enabled ? "已开启" : "未开启" }}</span>
        <input type="checkbox" :aria-label="`授权功能 ${feature.name}`" :checked="feature.enabled" :disabled="busy" @change="toggleFeature(feature, $event)" />
      </label>
      <p v-if="!features.length" class="admin-empty">暂无可配置的功能。</p>
    </section>
    <div v-else-if="grantsReady" class="panel">
      <div class="admin-toolbar"><label class="grow">{{ tab === 'skills' ? '搜索技能' : '搜索接口' }} <input v-model="query" type="search" :placeholder="tab === 'skills' ? '技能名称或编码' : '名称、用途、编码或服务'" /></label><button v-if="tab === 'apis'" type="button" :disabled="busy" @click="startBatch">批量配置</button></div>
      <p class="muted">{{ tab === 'skills' ? '授予技能时，该角色同时获得技能已绑定的接口。' : '「授权来源」显示接口来自技能或角色直配；技能已授予的接口无需重复配置。' }}</p>
      <div v-if="tab === 'skills'" class="admin-table-wrap" tabindex="0" aria-label="技能授权表"><table>
        <thead>
          <tr>
            <th>技能</th>
            <th>关联接口</th>
            <th>状态</th>
            <th>可用</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="skill in visibleSkills" :key="skill.skillCode">
            <td><span class="admin-cell-main">{{ skill.name }}</span><span class="admin-cell-sub mono">{{ skill.skillCode }}</span></td>
            <td><div class="admin-actions"><span class="mono muted">{{ routesLabel(skill.skillCode) }}</span><button v-if="skill.databaseSkill" @click="editBindings(skill.skillCode)">配置</button></div></td>
            <td>
              <span class="tag" :class="skill.status === 'active' ? 'ok' : 'warn'">{{ skill.status === 'active' ? '已启用' : skill.status === 'archived' ? '已归档' : '已停用' }}</span>
            </td>
            <td>
              <label class="row check">
                <input
                  type="checkbox"
                  :checked="skillGrant(skill.skillCode) !== undefined"
                  :disabled="busy"
                  :aria-label="`授权技能 ${skill.name}`"
                  @change="toggleSkill(skill, $event)"
                />
                <span v-if="skillGrant(skill.skillCode)?.canView === false" class="tag warn">已有授权，技能不可见</span>
              </label>
            </td>
          </tr>
          <tr v-if="!visibleSkills.length">
            <td colspan="4" class="admin-empty">{{ skills.length ? '没有匹配的技能' : '还没有已发布的技能' }}</td>
          </tr>
        </tbody>
      </table></div>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="接口直配表"><table>
        <thead>
          <tr>
            <th>接口</th>
            <th>业务服务</th>
            <th>注册状态</th>
            <th>授权来源</th>
            <th>当前状态</th>
            <th>角色直配</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="api in visibleApis" :key="api.endpointCode">
            <td>{{ label(api) }}<span v-if="label(api) !== api.endpointCode" class="admin-cell-sub mono">{{ api.endpointCode }}</span></td>
            <td>{{ api.service }}</td>
            <td>
              <span class="tag" :class="api.enabled ? 'ok' : 'warn'">{{ api.enabled ? '已启用' : '已停用' }}</span>
            </td>
            <td class="muted">{{ apiSource(api) }}</td>
            <td>{{ availability(api) }}</td>
            <td>
              <label class="row check">
                <input
                  type="checkbox"
                  :checked="apiGrant(api.endpointCode) !== undefined"
                  :disabled="busy"
                  :aria-label="`直配接口 ${api.endpointCode}`"
                  @change="toggleApi(api, $event)"
                />
              </label>
            </td>
          </tr>
          <tr v-if="!visibleApis.length">
            <td colspan="6" class="admin-empty">{{ apis.length ? '没有匹配的接口' : '暂无已登记接口' }}</td>
          </tr>
        </tbody>
      </table></div>
    </div>
    <p v-else-if="loading" class="admin-empty" role="status">正在读取授权…</p>
    <section v-if="receipt.length" class="panel" aria-label="接口直配回执">
      <ul>
        <li v-for="item in receipt" :key="item.endpoint">
          {{ item.endpoint }} · {{ item.configured ? '直配已保存' : '直配已撤销' }} · {{ item.availability }}
        </li>
      </ul>
    </section>
    <AdminDialog :open="batchOpen" :title="`批量配置 · ${currentRole?.roleName ?? roleCode}`" :busy="busy" @close="batchOpen = false">
      <div class="admin-form">
        <label v-if="!batchPreview" class="admin-field">操作<select v-model="batchMode" @change="batchCodes = []"><option value="grant">新增角色直配</option><option value="revoke">撤销角色直配</option></select></label>
        <template v-if="!batchPreview">
          <label v-for="api in batchOptions" :key="api.endpointCode" class="admin-check"><input v-model="batchCodes" type="checkbox" :value="api.endpointCode" /> {{ label(api) }}<span v-if="!api.enabled" class="muted">（已停用）</span></label>
          <p v-if="!batchOptions.length" class="muted">当前筛选下没有可配置的接口。</p>
          <button class="primary" type="button" :disabled="!batchCodes.length" @click="batchPreview = true">预览变更</button>
        </template>
        <template v-else>
          <p>{{ batchMode === 'grant' ? '新增' : '撤销' }} {{ batchCodes.length }} 项角色直配。技能授权仍按角色配置生效。</p>
          <ul><li v-for="code in batchCodes" :key="code">{{ metadata[code]?.name ?? code }}<span v-if="batchMode === 'grant' && apis.find(api => api.endpointCode === code)?.enabled === false">（已停用，启用后生效）</span></li></ul>
          <p v-if="batchFailed.length" class="banner error" role="alert">其余项目已保存。可重试未完成的 {{ batchFailed.length }} 项。</p>
          <div class="admin-actions"><button class="primary" type="button" :disabled="busy || !batchCodes.length" @click="applyBatch">{{ busy ? '保存中…' : batchFailed.length ? '重试失败项' : '保存变更' }}</button><button type="button" :disabled="busy" @click="batchPreview = false; batchFailed = []">返回选择</button></div>
        </template>
      </div>
    </AdminDialog>
  </div>
</template>

<style scoped>
.role-select:last-child { margin-bottom: 0; }
.admin-table-wrap table { min-width: 530px; }
.feature-panel > p { margin: 0 0 14px; }
.feature-row { display: flex; align-items: center; gap: 14px; padding: 17px 4px; border-top: 1px solid var(--line); cursor: pointer; }
.feature-row:last-child { padding-bottom: 4px; }
.feature-row:has(:disabled) { cursor: wait; }
.feature-icon { display: grid; place-items: center; width: 38px; height: 38px; flex: none; border-radius: 11px; background: #f0f3f1; color: var(--muted); }
.feature-row:has(:checked) .feature-icon { color: var(--brand); background: var(--brand-soft); }
.feature-details { display: grid; min-width: 0; flex: 1; overflow-wrap: anywhere; gap: 2px; }
.feature-details strong { font-size: 15px; }
.feature-details span, .feature-state { font-size: 13px; color: var(--muted); }
.feature-details small { font-size: 12px; color: var(--muted); }
.feature-row:has(:checked) .feature-state { color: var(--brand); }
.feature-row input[type=checkbox] { width: 18px; height: 18px; cursor: pointer; }
@media (max-width: 540px) {
  .feature-row { gap: 10px; padding: 14px 2px; }
  .feature-icon { align-self: flex-start; width: 32px; height: 32px; }
  .feature-state { display: none; }
  .admin-tabs { display: flex; width: 100%; flex-wrap: nowrap; }
  .admin-tabs button { flex: 1; padding: 5px 1px; white-space: nowrap; }
}
</style>

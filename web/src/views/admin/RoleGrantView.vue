<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
  listApis,
  listRoleApi,
  listRoles,
  listRoleSkill,
  listSkills,
  skillDetail,
  revokeRoleApi,
  revokeRoleSkill,
  upsertRoleApi,
  upsertRoleSkill,
  type ApiRegistration,
  type RoleApiGrant,
  type RoleSkillGrant,
  type RoleSummary,
  type SkillSummary
} from "@/api/admin";
import { ApiError } from "@/api/http";
import { useRouter } from "vue-router";

/**
 * M2 角色授权（§18.4.6 M2 / §4.6 / §19.1）：「哪些角色能用哪些技能 / 能调哪些接口」就在这一页配。
 *
 * <p>口径是**并集**，两张表分工不同但结果取并：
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
const skills = ref<SkillSummary[]>([]);
const apis = ref<ApiRegistration[]>([]);
const skillGrants = ref<RoleSkillGrant[]>([]);
const apiGrants = ref<RoleApiGrant[]>([]);
/** 技能绑定并已审核的接口（`skill_api`），形如 `doctor.list`；键是技能编码 */
const boundEndpointCodes = ref<Record<string, string[]>>({});
const busy = ref(false);
const loading = ref(true);
const grantsReady = ref(false);
const message = ref<string | null>(null);
const error = ref<string | null>(null);
const tab = ref<"skills" | "apis">("skills");
const query = ref("");
const term = computed(() => query.value.trim().toLowerCase());
const visibleSkills = computed(() => skills.value.filter(skill => `${skill.name} ${skill.skillCode}`.toLowerCase().includes(term.value)));
const visibleApis = computed(() => apis.value.filter(api => `${api.endpointCode} ${api.service}`.toLowerCase().includes(term.value)));

const currentRole = computed(() => roles.value.find((role) => role.roleCode === roleCode.value) ?? null);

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
    [roles.value, skills.value, apis.value] = await Promise.all([listRoles(), listSkills(), listApis()]);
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
    // 两张表一次拉完：它们回答的是同一个问题（这个角色能干什么），分两次拉只会让界面闪两下
    const [grantedSkills, grantedApis] = await Promise.all([listRoleSkill(role), listRoleApi(role)]);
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
  void loadGrants();
}

async function toggleSkill(skill: SkillSummary, event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const wanted = input.checked;
  await toggle(input, wanted, async () => {
    if (wanted) {
      await upsertRoleSkill(roleCode.value, skill.skillCode, true);
      message.value = `已授权：${roleCode.value} 可用技能 ${skill.skillCode}`;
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
    if (wanted) {
      await upsertRoleApi(roleCode.value, api.endpointCode as string);
      message.value = `已授权：${roleCode.value} 可调 ${api.endpointCode}`;
    } else {
      await revokeRoleApi(roleCode.value, api.endpointCode as string);
      message.value = `已撤销 ${roleCode.value} 对 ${api.endpointCode} 的直配授权`;
    }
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
  try {
    await write();
    await loadGrants();
  } catch (e) {
    input.checked = !wanted;
    error.value = text(e);
  } finally {
    busy.value = false;
  }
}

function label(api: ApiRegistration): string {
  return `${api.endpointCode}`;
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
  return routes.length ? routes.join("；") : "无";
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
// 区分由技能授予和由角色直配的接口。专属端点显示固定的技能授权入口。
function apiSource(api: ApiRegistration): string {
  if (api.requiredSkillCode) {
    const code = api.requiredSkillCode;
    const name = skills.value.find(skill => skill.skillCode === code)?.name ?? code;
    const granted = skillGrant(code)?.canView && routesOf(code).includes(routeOf(api));
    return granted ? `技能（${name}）` : `需通过技能「${name}」授权`;
  }
  const bySkills = skillsBringing(api);
  const direct = apiGrant(api.endpointCode) !== undefined;
  if (bySkills.length && direct) return `技能（${bySkills.join("、")}）+ 直配`;
  if (bySkills.length) return `技能（${bySkills.join("、")}）`;
  return direct ? "仅直配" : "无";
}

/** 当前角色已配的技能里，谁把这个接口带进来了。 */
function skillsBringing(api: ApiRegistration): string[] {
  return skillGrants.value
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
    <header class="admin-page-head"><div><h1>角色授权</h1><p>选择角色，配置技能和可直接调用的接口。勾选后即时保存。</p></div></header>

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
      <button type="button" :aria-pressed="tab === 'skills'" @click="tab = 'skills'; query = ''">技能授权</button>
      <button type="button" :aria-pressed="tab === 'apis'" @click="tab = 'apis'; query = ''">接口直配</button>
    </div>

    <div v-if="grantsReady" class="panel">
      <div class="admin-toolbar"><label class="grow">{{ tab === 'skills' ? '搜索技能' : '搜索接口' }} <input v-model="query" type="search" :placeholder="tab === 'skills' ? '技能名称或编码' : '接口编码或业务服务'" /></label></div>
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
              <span class="tag" :class="skill.status === 'active' ? 'ok' : 'warn'">{{ skill.status === 'active' ? '已启用' : '已停用' }}</span>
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
            <th>允许直调</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="api in visibleApis" :key="api.endpointCode">
            <td class="mono">{{ label(api) }}</td>
            <td>{{ api.service }}</td>
            <td>
              <span class="tag" :class="api.enabled ? 'ok' : 'warn'">{{ api.enabled ? '已启用' : '已停用' }}</span>
            </td>
            <td class="muted">{{ apiSource(api) }}</td>
            <td>
              <span v-if="api.requiredSkillCode && !apiGrant(api.endpointCode)" class="muted">仅技能授权</span>
              <label v-else class="row check">
                <input
                  type="checkbox"
                  :checked="apiGrant(api.endpointCode) !== undefined"
                  :disabled="busy"
                  :aria-label="`直配接口 ${api.endpointCode}`"
                  @change="toggleApi(api, $event)"
                />
                <span v-if="api.requiredSkillCode">撤销旧直配</span>
              </label>
            </td>
          </tr>
          <tr v-if="!visibleApis.length">
            <td colspan="5" class="admin-empty">{{ apis.length ? '没有匹配的接口' : '暂无已登记接口' }}</td>
          </tr>
        </tbody>
      </table></div>
    </div>
    <p v-else-if="loading" class="admin-empty" role="status">正在读取授权…</p>
  </div>
</template>

<style scoped>
.role-select:last-child { margin-bottom: 0; }
.admin-table-wrap table { min-width: 530px; }
</style>

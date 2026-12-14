<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute } from "vue-router";
import { Plus } from "lucide-vue-next";
import { changeSkillLifecycle, discardSkillDraft, listApis, listSkillDrafts, listSkills, setSkillEnabled, skillWorkspace, type ApiRegistration, type SkillDraftSummary, type SkillSummary, type SkillWorkspace } from "@/api/admin";
import { endpointMetadata, type EndpointMetadata } from "@/api/workbench";
import { ApiError } from "@/api/http";
import { display } from "@/lib/time";
import SkillDraftEditor from "./SkillDraftEditor.vue";
import AdminDialog from "./AdminDialog.vue";

const route = useRoute();
const skills = ref<SkillSummary[]>([]);
const drafts = ref<SkillDraftSummary[]>([]);
const apis = ref<ApiRegistration[]>([]);
const metadata = ref<Record<string, EndpointMetadata>>({});
const selectedSkill = ref<SkillSummary>();
const detail = ref<SkillWorkspace>();
const detailError = ref("");
const message = ref("");
const error = ref("");
const loading = ref(true);
const busy = ref(false);
const editorOpen = ref(false);
const editCode = ref<string>();
const tab = ref<"published" | "drafts" | "archived">("published");
const query = ref("");
const term = computed(() => query.value.trim().toLowerCase());
const visibleSkills = computed(() => skills.value.filter(item => item.databaseSkill && matches(item) && (item.status === "archived") === (tab.value === "archived")));
const visibleDrafts = computed(() => drafts.value.filter(item => matches(item) && !skills.value.some(skill => skill.skillCode === item.skillCode)));

function matches(item: SkillSummary | SkillDraftSummary): boolean {
  return `${item.name} ${item.skillCode}`.toLowerCase().includes(term.value);
}

function hasUnpublishedDraft(skill: SkillSummary): boolean {
  return drafts.value.some(item => item.skillCode === skill.skillCode && item.revision > Number(skill.latestVersion ?? 0));
}

async function load(): Promise<void> {
  error.value = "";
  loading.value = true;
  try {
    [skills.value, apis.value, drafts.value] = await Promise.all([listSkills(), listApis(), listSkillDrafts()]);
    void endpointMetadata(apis.value.map(api => api.endpointCode)).then(rows => { metadata.value = rows; }).catch(() => { metadata.value = {}; });
  } catch (e) { error.value = e instanceof ApiError ? e.message : String(e); }
  finally { loading.value = false; }
}
function edit(code?: string): void {
  editCode.value = code;
  editorOpen.value = true;
}
async function toggle(skill: SkillSummary): Promise<void> {
  if (busy.value || skill.featureCode) return;
  if (skill.status === "active" && !window.confirm(`停用「${skill.name}」？角色授权会保留，单独授权的普通接口仍按其授权生效。`)) return;
  busy.value = true;
  try {
    await setSkillEnabled(skill.skillCode, skill.status !== "active");
    await load();
  } catch (e) { error.value = e instanceof ApiError ? e.message : String(e); }
  finally { busy.value = false; }
}
async function openDetail(skill: SkillSummary): Promise<void> {
  selectedSkill.value = skill;
  detail.value = undefined;
  detailError.value = "";
  try {
    const workspace = await skillWorkspace(skill.skillCode);
    if (selectedSkill.value === skill) detail.value = workspace;
  } catch (e) { detailError.value = e instanceof Error ? e.message : "读取技能详情失败"; }
}

async function change(action: "archive" | "restore" | "delete"): Promise<void> {
  const skill = selectedSkill.value;
  const workspace = detail.value;
  if (!skill || !workspace || skill.featureCode || workspace.protectedSkill || busy.value) return;
  const title = { archive: "归档", restore: "恢复为停用", delete: "删除" }[action];
  if (!window.confirm(`${title}「${skill.name}」？${action === 'delete' ? '将移除关联接口、角色授权和编辑草稿，保留发布记录。' : '归档和恢复后的停用状态均停止新的技能调用。'}`)) return;
  busy.value = true;
  detailError.value = "";
  try {
    await changeSkillLifecycle(skill.skillCode, workspace.revision, action);
    selectedSkill.value = undefined;
    message.value = `已${title}「${skill.name}」`;
    await load();
  } catch (e) { detailError.value = e instanceof Error ? e.message : "更新技能失败"; }
  finally { busy.value = false; }
}

async function discard(draft: SkillDraftSummary): Promise<void> {
  if (busy.value || !window.confirm(`删除未发布草稿「${draft.name}」？`)) return;
  busy.value = true;
  try { await discardSkillDraft(draft.skillCode, draft.revision); await load(); message.value = "草稿已移除"; }
  catch (e) { error.value = e instanceof Error ? e.message : "删除草稿失败"; }
  finally { busy.value = false; }
}
onMounted(async () => {
  await load();
  const code = typeof route.query.bind === "string" ? route.query.bind : "";
  if (skills.value.some(skill => skill.skillCode === code && skill.databaseSkill)) {
    edit(code);
  }
});
</script>

<template>
  <div class="admin-page">
    <header class="admin-page-head">
      <div><h1>技能管理</h1><p>编辑技能、关联业务接口，发布后在角色授权中分配使用权限。</p></div>
      <button type="button" class="primary admin-actions" :disabled="loading" @click="edit()"><Plus :size="17" /> 新建技能</button>
    </header>
    <p v-if="error" class="banner error" role="alert">{{ error }}</p>
    <p v-if="message" class="banner" role="status">{{ message }}</p>
    <SkillDraftEditor v-if="editorOpen" :selected-code="editCode" :published="!!editCode && skills.some(skill => skill.skillCode === editCode)"
      :built-in="skills.some(skill => skill.skillCode === editCode && skill.featureCode)" :apis="apis" :metadata="metadata"
      @saved="load" @published="tab = 'published'; load()" @close="editorOpen = false" />
    <AdminDialog :open="!!selectedSkill" :title="selectedSkill?.name ?? '技能详情'" :busy="busy" wide @close="selectedSkill = undefined">
      <p v-if="detailError" class="banner error" role="alert">{{ detailError }} <button v-if="selectedSkill" type="button" @click="openDetail(selectedSkill)">重新读取</button></p>
      <p v-else-if="!detail" role="status">正在读取技能详情…</p>
      <div v-if="detail" class="admin-form">
        <p>{{ selectedSkill?.description || '暂无说明' }}</p>
        <p v-if="!detail.protectedSkill && !selectedSkill?.featureCode">角色授权　{{ detail.roles.join('、') || '无' }}</p>
        <p>关联接口　{{ detail.endpoints.map(code => metadata[code]?.name ?? code).join('、') || '无' }}</p>
        <div><h3>发布记录</h3><ul><li v-for="version in detail.versions" :key="version.revision">修订 {{ version.revision }} · {{ version.name }} · {{ display(version.publishedAt) }}<span v-if="version.attachment"> · {{ version.attachment }}</span></li></ul></div>
        <p v-if="detail.protectedSkill || selectedSkill?.featureCode" class="muted">系统内置技能随功能开启。请前往 <RouterLink :to="{ name: 'admin-role-grant' }">角色授权 → 功能权限</RouterLink> 调整使用范围。</p>
        <div v-else class="admin-actions">
          <button v-if="detail.status !== 'archived'" type="button" :disabled="busy" @click="change('archive')">归档</button>
          <template v-else><button type="button" :disabled="busy" @click="change('restore')">恢复为停用</button><button class="danger" type="button" :disabled="busy" @click="change('delete')">删除技能</button></template>
        </div>
      </div>
    </AdminDialog>
    <div class="admin-tabs" role="group" aria-label="技能列表类型">
      <button type="button" :aria-pressed="tab === 'published'" @click="tab = 'published'">已发布</button>
      <button type="button" :aria-pressed="tab === 'drafts'" @click="tab = 'drafts'">草稿</button>
      <button type="button" :aria-pressed="tab === 'archived'" @click="tab = 'archived'">归档</button>
    </div>
    <div class="panel section">
      <div class="admin-toolbar"><label class="grow">搜索技能 <input v-model="query" type="search" placeholder="技能名称或编码" /></label></div>
      <p v-if="loading" class="admin-empty" role="status">正在读取技能…</p>
      <p v-else-if="!(tab === 'drafts' ? visibleDrafts.length : visibleSkills.length)" class="admin-empty">{{ term ? '没有匹配的技能' : tab === 'drafts' ? '暂无未发布草稿' : tab === 'archived' ? '暂无归档技能' : '尚未发布技能' }}</p>
      <div v-else-if="tab !== 'drafts'" class="admin-table-wrap" tabindex="0" aria-label="技能列表"><table>
        <thead><tr><th>技能</th><th>状态</th><th>版本</th><th>更新时间</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="skill in visibleSkills" :key="skill.skillCode">
            <td><span class="admin-cell-main">{{ skill.name }} <span v-if="skill.featureCode" class="tag">系统内置</span></span><span class="admin-cell-sub mono">{{ skill.skillCode }}</span></td>
            <td><span class="tag" :class="skill.status === 'active' ? 'ok' : 'warn'">{{ skill.status === 'active' ? '已启用' : skill.status === 'archived' ? '已归档' : '已停用' }}</span></td>
            <td>{{ skill.latestVersion ?? '—' }}<span v-if="hasUnpublishedDraft(skill)" class="admin-cell-sub">有未发布改动</span></td><td>{{ display(skill.updatedAt) }}</td>
            <td class="row"><button :disabled="busy" @click="openDetail(skill)">详情</button><template v-if="skill.status !== 'archived'"><button :disabled="busy" @click="edit(skill.skillCode)">{{ skill.featureCode ? '编辑说明' : '编辑' }}</button>
              <button v-if="!skill.featureCode" :disabled="busy" @click="toggle(skill)">{{ skill.status === 'active' ? '停用' : '启用' }}</button></template></td>
          </tr>
        </tbody>
      </table></div>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="技能草稿"><table>
        <thead><tr><th>技能</th><th>修订</th><th>操作</th></tr></thead>
        <tbody><tr v-for="draft in visibleDrafts" :key="draft.skillCode">
          <td><span class="admin-cell-main">{{ draft.name }}</span><span class="admin-cell-sub mono">{{ draft.skillCode }}</span></td>
          <td>{{ draft.revision }}</td><td class="row"><button @click="edit(draft.skillCode)">编辑草稿</button><button class="danger" :disabled="busy" @click="discard(draft)">删除草稿</button></td>
        </tr></tbody>
      </table></div>
    </div>
  </div>
</template>

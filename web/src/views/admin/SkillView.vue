<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute } from "vue-router";
import { Plus } from "lucide-vue-next";
import { listApis, listSkillDrafts, listSkills, setSkillEnabled, type ApiRegistration, type SkillDraftSummary, type SkillSummary } from "@/api/admin";
import { ApiError } from "@/api/http";
import { display } from "@/lib/time";
import SkillDraftEditor from "./SkillDraftEditor.vue";

const route = useRoute();
const skills = ref<SkillSummary[]>([]);
const drafts = ref<SkillDraftSummary[]>([]);
const apis = ref<ApiRegistration[]>([]);
const error = ref("");
const loading = ref(true);
const busy = ref(false);
const editorOpen = ref(false);
const editCode = ref<string>();
const tab = ref<"published" | "drafts">("published");
const query = ref("");
const term = computed(() => query.value.trim().toLowerCase());
const visibleSkills = computed(() => skills.value.filter(item => item.databaseSkill && matches(item)));
const visibleDrafts = computed(() => drafts.value.filter(matches));

function matches(item: SkillSummary | SkillDraftSummary): boolean {
  return `${item.name} ${item.skillCode}`.toLowerCase().includes(term.value);
}

async function load(): Promise<void> {
  error.value = "";
  loading.value = true;
  try {
    [skills.value, apis.value, drafts.value] = await Promise.all([listSkills(), listApis(), listSkillDrafts()]);
  } catch (e) { error.value = e instanceof ApiError ? e.message : String(e); }
  finally { loading.value = false; }
}
function edit(code?: string): void {
  editCode.value = code;
  editorOpen.value = true;
}
async function toggle(skill: SkillSummary): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  try {
    await setSkillEnabled(skill.skillCode, skill.status !== "active");
    await load();
  } catch (e) { error.value = e instanceof ApiError ? e.message : String(e); }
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
    <SkillDraftEditor v-if="editorOpen" :selected-code="editCode" :apis="apis" @saved="load" @published="tab = 'published'; load()" @close="editorOpen = false" />
    <div class="admin-tabs" role="group" aria-label="技能列表类型">
      <button type="button" :aria-pressed="tab === 'published'" @click="tab = 'published'">已发布</button>
      <button type="button" :aria-pressed="tab === 'drafts'" @click="tab = 'drafts'">草稿</button>
    </div>
    <div class="panel section">
      <div class="admin-toolbar"><label class="grow">搜索技能 <input v-model="query" type="search" placeholder="技能名称或编码" /></label></div>
      <p v-if="loading" class="admin-empty" role="status">正在读取技能…</p>
      <p v-else-if="!(tab === 'published' ? visibleSkills.length : visibleDrafts.length)" class="admin-empty">{{ term ? '没有匹配的技能' : tab === 'published' ? '尚未发布技能' : '暂无技能草稿' }}</p>
      <div v-else-if="tab === 'published'" class="admin-table-wrap" tabindex="0" aria-label="已发布技能"><table>
        <thead><tr><th>技能</th><th>状态</th><th>版本</th><th>更新时间</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="skill in visibleSkills" :key="skill.skillCode">
            <td><span class="admin-cell-main">{{ skill.name }}</span><span class="admin-cell-sub mono">{{ skill.skillCode }}</span></td>
            <td><span class="tag" :class="skill.status === 'active' ? 'ok' : 'warn'">{{ skill.status === 'active' ? '已启用' : '已停用' }}</span></td>
            <td>{{ skill.latestVersion ?? '—' }}</td><td>{{ display(skill.updatedAt) }}</td>
            <td class="row"><button :disabled="busy" @click="edit(skill.skillCode)">编辑</button>
              <button :disabled="busy" @click="toggle(skill)">{{ skill.status === 'active' ? '停用' : '启用' }}</button></td>
          </tr>
        </tbody>
      </table></div>
      <div v-else class="admin-table-wrap" tabindex="0" aria-label="技能草稿"><table>
        <thead><tr><th>技能</th><th>修订</th><th>操作</th></tr></thead>
        <tbody><tr v-for="draft in visibleDrafts" :key="draft.skillCode">
          <td><span class="admin-cell-main">{{ draft.name }}</span><span class="admin-cell-sub mono">{{ draft.skillCode }}</span></td>
          <td>{{ draft.revision }}</td><td><button @click="edit(draft.skillCode)">编辑草稿</button></td>
        </tr></tbody>
      </table></div>
    </div>
  </div>
</template>

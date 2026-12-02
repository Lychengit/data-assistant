<script setup lang="ts">
import { nextTick, onMounted, ref } from "vue";
import { useRoute } from "vue-router";
import { listApis, listSkills, setSkillEnabled, type ApiRegistration, type SkillSummary } from "@/api/admin";
import { ApiError } from "@/api/http";
import { display } from "@/lib/time";
import SkillDraftEditor from "./SkillDraftEditor.vue";

const route = useRoute();
const editor = ref<InstanceType<typeof SkillDraftEditor> | null>(null);
const skills = ref<SkillSummary[]>([]);
const apis = ref<ApiRegistration[]>([]);
const error = ref("");

async function load(): Promise<void> {
  error.value = "";
  try {
    [skills.value, apis.value] = await Promise.all([listSkills(), listApis()]);
  } catch (e) { error.value = e instanceof ApiError ? e.message : String(e); }
}
async function edit(code: string): Promise<void> {
  await editor.value?.open(code);
  document.getElementById("skill-draft-editor")?.scrollIntoView({ block: "start" });
}
async function toggle(skill: SkillSummary): Promise<void> {
  try {
    await setSkillEnabled(skill.skillCode, skill.status !== "active");
    await load();
  } catch (e) { error.value = e instanceof ApiError ? e.message : String(e); }
}
onMounted(async () => {
  await load();
  const code = typeof route.query.bind === "string" ? route.query.bind : "";
  if (skills.value.some(skill => skill.skillCode === code && skill.databaseSkill)) {
    await nextTick();
    await edit(code);
  }
});
</script>

<template>
  <div>
    <h1>技能管理</h1>
    <p v-if="error" class="banner error">{{ error }}</p>
    <div id="skill-draft-editor"><SkillDraftEditor ref="editor" :apis="apis" @published="load" /></div>
    <div class="panel section">
      <h2>已发布技能</h2>
      <table>
        <thead><tr><th>技能</th><th>名称</th><th>状态</th><th>版本</th><th>更新时间</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="skill in skills.filter(s => s.databaseSkill)" :key="skill.skillCode">
            <td class="mono">{{ skill.skillCode }}</td><td>{{ skill.name }}</td>
            <td>{{ skill.status === "active" ? "启用" : "停用" }}</td>
            <td>{{ skill.latestVersion ?? "-" }}</td><td>{{ display(skill.updatedAt) }}</td>
            <td class="row"><button @click="edit(skill.skillCode)">编辑</button>
              <button @click="toggle(skill)">{{ skill.status === "active" ? "停用" : "启用" }}</button></td>
          </tr>
          <tr v-if="!skills.some(s => s.databaseSkill)"><td colspan="6" class="muted">尚未发布技能。</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

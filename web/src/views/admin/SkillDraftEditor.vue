<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { getSkillDraft, publishSkillDraft, saveSkillDraft, uploadSkillAttachment, removeSkillAttachment, type ApiRegistration, type SkillDraft, type SkillDraftInput } from "@/api/admin";
import { ApiError } from "@/api/http";
import AdminDialog from "./AdminDialog.vue";

const props = defineProps<{ apis: ApiRegistration[]; selectedCode?: string }>();
const emit = defineEmits<{ published: []; saved: []; close: [] }>();
const code = ref<string | undefined>();
const form = ref<SkillDraftInput>(empty());
const useText = ref("");
const avoidText = ref("");
const examplesText = ref("");
const filter = ref("");
const selectableApis = computed(() => {
  const term = filter.value.toLowerCase();
  const dedicated = !!code.value && props.apis.some(api => api.requiredSkillCode === code.value);
  return props.apis.filter(api => {
    const assignable = api.requiredSkillCode ? api.requiredSkillCode === code.value : !dedicated;
    const selected = form.value.endpointCodes.includes(api.endpointCode);
    return (assignable || selected) && (api.endpointCode.toLowerCase().includes(term) || api.service.toLowerCase().includes(term));
  });
});
const busy = ref(false);
const ready = ref(!props.selectedCode);
const error = ref("");
const message = ref("");
const attachmentName = ref<string | null>(null);
const selectedFile = ref<File | null>(null);
const removeAttachment = ref(false);

function empty(): SkillDraftInput {
  return { name: "", description: "", content: "", whenToUse: [], whenNotToUse: [], examples: [], endpointCodes: [] };
}
function lines(value: string): string[] {
  return value.split(/\r?\n/).map((item) => item.trim()).filter(Boolean);
}
function fail(e: unknown): void { error.value = e instanceof ApiError ? e.message : String(e); }
async function open(selected: string): Promise<void> {
  busy.value = true;
  error.value = message.value = "";
  try {
    const draft = await getSkillDraft(selected);
    code.value = draft.skillCode;
    form.value = draft;
    attachmentName.value = draft.attachmentName ?? null;
    selectedFile.value = null;
    removeAttachment.value = false;
    useText.value = draft.whenToUse.join("\n");
    avoidText.value = draft.whenNotToUse.join("\n");
    examplesText.value = draft.examples.join("\n");
    ready.value = true;
  } catch (e) { fail(e); } finally { busy.value = false; }
}
async function save(): Promise<SkillDraft | undefined> {
  if (busy.value || !ready.value) return;
  busy.value = true;
  error.value = message.value = "";
  try {
    const input: SkillDraftInput = { ...form.value, whenToUse: lines(useText.value), whenNotToUse: lines(avoidText.value), examples: lines(examplesText.value) };
    let draft = await saveSkillDraft(input, code.value);
    code.value = draft.skillCode;
    form.value = draft;
    if (selectedFile.value) {
      draft = await uploadSkillAttachment(draft.skillCode, draft.revision, selectedFile.value);
      selectedFile.value = null;
    } else if (removeAttachment.value && draft.attachmentName) {
      draft = await removeSkillAttachment(draft.skillCode, draft.revision);
    }
    form.value = draft;
    attachmentName.value = draft.attachmentName ?? null;
    removeAttachment.value = false;
    message.value = "草稿已保存；尚未发布，也未授予任何权限。";
    return draft;
  } catch (e) { fail(e); } finally { busy.value = false; }
}
async function saveOnly(): Promise<void> {
  if (await save()) emit("saved");
}
// 先保存当前草稿，再按服务端返回的修订号发布，避免覆盖其他管理员刚提交的版本。
async function publish(): Promise<void> {
  const draft = await save();
  if (!draft) return;
  busy.value = true;
  error.value = message.value = "";
  try {
    await publishSkillDraft(draft.skillCode, draft.revision);
    message.value = "技能已发布。请在角色授权页面为需要使用的角色授予该技能。";
    emit("published");
  } catch (e) { fail(e); } finally { busy.value = false; }
}
onMounted(() => { if (props.selectedCode) void open(props.selectedCode); });
</script>

<template>
  <AdminDialog open :title="code ? '编辑技能草稿' : '新建技能'" :busy="busy" wide @close="emit('close')">
    <p v-if="!ready && busy" class="admin-empty" role="status">正在读取技能…</p>
    <p v-if="!ready && error" class="banner error" role="alert">{{ error }}</p>
    <form v-if="ready" class="admin-form" @submit.prevent="saveOnly">
      <label class="admin-field">技能名称 <input v-model="form.name" required maxlength="128" /></label>
      <label class="admin-field">简短说明 <textarea v-model="form.description" maxlength="4000" rows="2" /></label>
      <label class="admin-field">执行步骤 <textarea v-model="form.content" maxlength="20000" rows="5" /></label>
      <label class="admin-field">脚本附件（可选，PY、SH、JS 或 ZIP，最大 5 MB）
        <input type="file" accept=".py,.sh,.js,.zip" :disabled="busy" @change="selectedFile = ($event.target as HTMLInputElement).files?.[0] ?? null; removeAttachment = false" />
      </label>
      <p v-if="attachmentName && !removeAttachment">当前附件：{{ attachmentName }} <button type="button" :disabled="busy" @click="removeAttachment = true; selectedFile = null">移除附件</button></p>
      <p v-if="removeAttachment" class="muted">保存草稿后移除附件。</p>
      <details class="skill-options">
        <summary>补充适用场景和示例（可选，每行一项）</summary>
        <p><label>适用场景 <textarea v-model="useText" rows="3" /></label></p>
        <p><label>不适用场景 <textarea v-model="avoidText" rows="3" /></label></p>
        <p><label>问题示例 <textarea v-model="examplesText" rows="3" /></label></p>
      </details>
      <details class="skill-options">
        <summary>手动选择关联接口（已选 {{ form.endpointCodes.length }} 个）</summary>
        <input v-model="filter" type="search" aria-label="搜索关联接口" placeholder="按接口编码或服务搜索" />
        <p v-for="api in selectableApis" :key="api.endpointCode">
          <label><input v-model="form.endpointCodes" type="checkbox" :value="api.endpointCode" :disabled="!api.enabled && !form.endpointCodes.includes(api.endpointCode)" /> {{ api.endpointCode }} · {{ api.service }} {{ api.enabled ? '' : '（已停用，请取消选择）' }}</label>
        </p>
        <p v-for="missing in form.endpointCodes.filter(c => !apis.some(a => a.endpointCode === c))" :key="missing">
          <label><input v-model="form.endpointCodes" type="checkbox" :value="missing" /> {{ missing }}（接口不存在，请取消选择）</label>
        </p>
        <p v-if="!apis.length" class="muted">暂无已登记接口。</p>
      </details>
      <p v-if="error" class="banner error" role="alert">{{ error }}</p>
      <p v-if="message" class="banner" role="status">{{ message }}</p>
      <div class="admin-actions"><button type="submit" :disabled="busy">保存草稿</button><button class="primary" type="button" :disabled="busy || !form.name.trim() || !form.description.trim() || !form.content.trim()" @click="publish">保存并发布</button></div>
    </form>
  </AdminDialog>
</template>

<style scoped>
.skill-options { border: 1px solid var(--line); padding: 8px 10px; border-radius: 8px; }
.skill-options summary { cursor: pointer; }
.skill-options[open] summary { margin-bottom: 6px; }
</style>

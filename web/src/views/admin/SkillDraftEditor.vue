<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { getSkillDraft, publishSkillDraft, saveSkillDraft, skillWorkspace, uploadSkillAttachment, removeSkillAttachment, type ApiRegistration, type SkillDraft, type SkillDraftInput, type SkillWorkspace } from "@/api/admin";
import { ApiError } from "@/api/http";
import { previewSkill, type DraftPreview, type EndpointMetadata } from "@/api/workbench";
import AdminDialog from "./AdminDialog.vue";

const props = defineProps<{ apis: ApiRegistration[]; metadata: Record<string, EndpointMetadata>; selectedCode?: string; published: boolean; builtIn: boolean }>();
const emit = defineEmits<{ published: []; saved: []; close: [] }>();
const code = ref<string | undefined>();
const form = ref<SkillDraftInput>(empty());
const useText = ref("");
const avoidText = ref("");
const examplesText = ref("");
const filter = ref("");
const selectableApis = computed(() => {
  const term = filter.value.toLowerCase();
  return props.apis.filter(api => {
    const info = props.metadata[api.endpointCode];
    return !api.requiredSkillCode && `${api.endpointCode} ${api.service} ${info?.name ?? ''} ${info?.summary ?? ''}`.toLowerCase().includes(term);
  });
});
const busy = ref(false);
const ready = ref(!props.selectedCode);
const error = ref("");
const message = ref("");
const attachmentName = ref<string | null>(null);
const selectedFile = ref<File | null>(null);
const removeAttachment = ref(false);
let savedDraft: SkillDraft | undefined;
const hasPublished = ref(props.published);
const publication = ref<{ draft: SkillDraft; previous?: SkillWorkspace }>();
const releaseError = ref("");
const changedTextFields = computed(() => {
  const review = publication.value;
  const before = review?.previous?.publishedText;
  if (!before || !review) return [];
  return (["name", "description", "content"] as const).filter(field => before[field] !== review.draft[field]);
});
const requirement = ref("");
const preview = ref<DraftPreview>();
const generating = ref(false);
const generationError = ref("");
const fields = { name: "技能名称", description: "简短说明", content: "执行步骤", whenToUse: "适用场景", whenNotToUse: "不适用场景", examples: "问题示例" } as const;
type DraftField = keyof typeof fields;
const selectedFields = ref<DraftField[]>(Object.keys(fields) as DraftField[]);
const previewFields = ref<DraftField[]>([]);
let generation: AbortController | undefined;

async function generate(): Promise<void> {
  if (generating.value || busy.value || !requirement.value.trim() || !selectedFields.value.length) return;
  const request = new AbortController();
  generation = request;
  generating.value = true;
  generationError.value = "";
  const requestedFields = [...selectedFields.value];
  const revision = form.value.revision;
  const existing = { name: form.value.name, description: form.value.description, content: form.value.content,
    whenToUse: useText.value, whenNotToUse: avoidText.value, examples: examplesText.value };
  try {
    const draft = await previewSkill({ requirement: requirement.value.trim(), endpointCodes: [...form.value.endpointCodes],
      fields: requestedFields, existing: Object.fromEntries(Object.entries(existing).filter(([, value]) => value.trim()).map(([key, value]) => [key, value.slice(0, 1600)])) }, request.signal);
    if (revision !== form.value.revision) { generationError.value = "草稿已变化，请重新生成预览"; return; }
    previewFields.value = requestedFields;
    preview.value = draft;
  }
  catch (e) { if (!request.signal.aborted) generationError.value = e instanceof Error ? e.message : "生成失败"; }
  finally { generating.value = false; }
}

function apply(field: DraftField): void {
  const draft = preview.value;
  if (!draft) return;
  if (field === "whenToUse") useText.value = draft.whenToUse.join("\n");
  else if (field === "whenNotToUse") avoidText.value = draft.whenNotToUse.join("\n");
  else if (field === "examples") examplesText.value = draft.examples.join("\n");
  else form.value[field] = draft[field];
}

function applyAll(): void {
  previewFields.value.forEach(apply);
  preview.value = undefined;
}

function empty(): SkillDraftInput {
  return { name: "", description: "", content: "", whenToUse: [], whenNotToUse: [], examples: [], endpointCodes: [] };
}
function lines(value: string): string[] {
  return value.split(/\r?\n/).map((item) => item.trim()).filter(Boolean);
}
function textFields(input: SkillDraftInput): string {
  return JSON.stringify([input.name.trim(), input.description.trim(), input.content.trim(), input.whenToUse,
    input.whenNotToUse, input.examples, [...input.endpointCodes].sort(), input.scriptEntries ?? null]);
}
function copyDraft(draft: SkillDraft): SkillDraftInput {
  return { ...draft, scriptEntries: draft.scriptEntries?.map(entry => ({ ...entry,
    parameters: entry.parameters?.map(parameter => ({ ...parameter })) ?? null })) ?? null };
}
function fail(e: unknown): void { error.value = e instanceof ApiError ? e.message : String(e); }
async function open(selected: string): Promise<void> {
  busy.value = true;
  error.value = message.value = "";
  try {
    const draft = await getSkillDraft(selected);
    code.value = draft.skillCode;
    savedDraft = draft;
    form.value = copyDraft(draft);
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
    let draft = savedDraft;
    if (!draft || textFields(input) !== textFields(draft)) {
      draft = await saveSkillDraft(input, code.value);
      savedDraft = draft;
      message.value = "文案已保存。";
      emit("saved");
    }
    code.value = draft.skillCode;
    form.value = copyDraft(draft);
    if (selectedFile.value) {
      draft = await uploadSkillAttachment(draft.skillCode, draft.revision, selectedFile.value);
      selectedFile.value = null;
    } else if (removeAttachment.value && draft.attachmentName) {
      draft = await removeSkillAttachment(draft.skillCode, draft.revision);
    }
    savedDraft = draft;
    form.value = copyDraft(draft);
    attachmentName.value = draft.attachmentName ?? null;
    removeAttachment.value = false;
    message.value = "草稿已保存；尚未发布，也未授予任何权限。";
    emit("saved");
    return draft;
  } catch (e) {
    fail(e);
    if (savedDraft) message.value = "草稿已记录，未完成的修改仍保留在表单中。";
  } finally { busy.value = false; }
}
async function saveOnly(): Promise<void> {
  await save();
}
async function reviewPublish(): Promise<void> {
  const draft = await save();
  if (!draft) return;
  busy.value = true;
  error.value = releaseError.value = "";
  try {
    const previous = hasPublished.value ? await skillWorkspace(draft.skillCode) : undefined;
    publication.value = { draft, previous };
  } catch (e) { fail(e); }
  finally { busy.value = false; }
}

// 发布时提交预览使用的草稿修订号，管理员并发修改后须重新查看差异。
async function publish(): Promise<void> {
  const draft = publication.value?.draft;
  if (!draft || busy.value) return;
  busy.value = true;
  releaseError.value = "";
  try {
    await publishSkillDraft(draft.skillCode, draft.revision);
    hasPublished.value = true;
    publication.value = undefined;
    message.value = props.builtIn ? "内置技能说明已发布。使用范围由角色的功能权限控制。" : "技能已发布。请在角色授权页面为需要使用的角色授予该技能。";
    emit("published");
  } catch (e) { releaseError.value = e instanceof Error ? e.message : "发布失败"; }
  finally { busy.value = false; }
}
onMounted(() => { if (props.selectedCode) void open(props.selectedCode); });
onBeforeUnmount(() => generation?.abort());
</script>

<template>
  <AdminDialog open :title="code ? '编辑技能草稿' : '新建技能'" :busy="busy" wide @close="emit('close')">
    <p v-if="!ready && busy" class="admin-empty" role="status">正在读取技能…</p>
    <p v-if="!ready && error" class="banner error" role="alert">{{ error }}</p>
    <form v-if="ready" class="admin-form" @submit.prevent="saveOnly">
      <p v-if="builtIn" class="banner">系统内置技能可修改说明和执行步骤，关联接口由系统维护。使用范围在「角色授权 → 功能权限」中配置。</p>
      <details class="skill-options" :open="!selectedCode">
        <summary>一句话生成草稿</summary>
        <label class="admin-field">描述技能要做什么 <textarea v-model="requirement" rows="3" maxlength="6000" placeholder="例如：按月份查询医生绩效，按科室汇总，并说明数据口径" /></label>
        <fieldset v-if="code"><legend>本次要生成的字段</legend><div class="admin-actions"><label v-for="(label, field) in fields" :key="field" class="admin-check"><input v-model="selectedFields" type="checkbox" :value="field" :disabled="generating" /> {{ label }}</label></div></fieldset>
        <div class="admin-actions">
          <button type="button" :disabled="busy || generating || !requirement.trim() || !selectedFields.length || form.endpointCodes.length > 8" @click="generate">{{ generating ? '正在生成…' : '生成预览' }}</button>
          <button v-if="generating" type="button" @click="generation?.abort()">取消生成</button>
          <span v-if="form.endpointCodes.length > 8" class="muted">生成时最多参考 8 个接口。</span>
        </div>
        <p v-if="generationError" class="banner error" role="alert">{{ generationError }}</p>
        <section v-if="preview" class="admin-form" aria-label="生成预览">
          <div v-if="preview.questions.length" class="banner"><strong>需要确认</strong><ul><li v-for="(question, i) in preview.questions" :key="i">{{ question }}</li></ul></div>
          <div v-for="field in previewFields" :key="field" class="card">
            <strong>{{ fields[field] }}</strong>
            <p style="white-space: pre-wrap">{{ Array.isArray(preview[field]) ? (preview[field] as string[]).join('\n') : preview[field] }}</p>
            <button type="button" @click="apply(field)">使用这项内容</button>
          </div>
          <div class="admin-actions"><button type="button" class="primary" @click="applyAll">应用全部文案</button><button type="button" @click="preview = undefined">关闭预览</button></div>
        </section>
      </details>
      <label class="admin-field">技能名称 <input v-model="form.name" required maxlength="128" /></label>
      <label class="admin-field">简短说明 <textarea v-model="form.description" maxlength="4000" rows="2" /></label>
      <label class="admin-field">执行步骤 <textarea v-model="form.content" maxlength="20000" rows="5" /></label>
      <template v-if="!builtIn">
      <label class="admin-field">脚本附件（可选，PY、SH、JS 或 ZIP，最大 5 MB）
        <input type="file" accept=".py,.sh,.js,.zip" :disabled="busy" @change="selectedFile = ($event.target as HTMLInputElement).files?.[0] ?? null; removeAttachment = false" />
      </label>
      <p v-if="attachmentName && !removeAttachment">当前附件：{{ attachmentName }} <button type="button" :disabled="busy" @click="removeAttachment = true; selectedFile = null">移除附件</button></p>
      <p v-if="removeAttachment" class="muted">保存草稿后移除附件。</p>
      <p v-if="selectedFile" class="muted">先保存新附件，系统会识别脚本入口。随后可以逐个补充参数和输出说明。</p>
      <details v-if="!selectedFile && !removeAttachment && form.scriptEntries?.length" class="skill-options" open>
        <summary>脚本参数和输出</summary>
        <details v-for="entry in form.scriptEntries" :key="entry.path" class="skill-options">
          <summary>{{ entry.path }} · {{ entry.interpreter }}</summary>
          <label class="admin-field">输出说明 <textarea v-model="entry.outputDescription" rows="2" maxlength="500" placeholder="例如：标准输出为汇总 JSON，文件另由报告工具交付" /></label>
          <div v-if="entry.parameters" class="admin-form">
            <p v-if="!entry.parameters.length" class="muted">当前声明无需参数。</p>
            <div v-for="(parameter, index) in entry.parameters" :key="index" class="admin-field-grid">
              <label class="admin-field">参数 {{ index + 1 }} <input v-model.trim="parameter.name" maxlength="64" required /></label>
              <label class="admin-field">用途 <input v-model.trim="parameter.description" maxlength="500" required /></label>
              <label class="admin-check"><input v-model="parameter.required" type="checkbox" /> 必填</label>
              <button type="button" @click="entry.parameters.splice(index, 1)">移除参数</button>
            </div>
            <div class="admin-actions">
              <button type="button" :disabled="entry.parameters.length >= 50" @click="entry.parameters.push({name: '', description: '', required: true})">添加位置参数</button>
              <button type="button" @click="entry.parameters = null">清除参数声明</button>
            </div>
          </div>
          <button v-else type="button" @click="entry.parameters = []">配置位置参数</button>
        </details>
      </details>
      </template>
      <details class="skill-options">
        <summary>补充适用场景和示例（可选，每行一项）</summary>
        <p><label>适用场景 <textarea v-model="useText" rows="3" /></label></p>
        <p><label>不适用场景 <textarea v-model="avoidText" rows="3" /></label></p>
        <p><label>问题示例 <textarea v-model="examplesText" rows="3" /></label></p>
      </details>
      <p v-if="builtIn" class="muted">固定接口　{{ form.endpointCodes.map(item => metadata[item]?.name || item).join('、') }}</p>
      <details v-else class="skill-options">
        <summary>手动选择关联接口（已选 {{ form.endpointCodes.length }} 个）</summary>
        <input v-model="filter" type="search" aria-label="搜索关联接口" placeholder="按名称、用途、编码或服务搜索" />
        <p v-for="api in selectableApis" :key="api.endpointCode">
          <label><input v-model="form.endpointCodes" type="checkbox" :value="api.endpointCode" :disabled="!api.enabled && !form.endpointCodes.includes(api.endpointCode)" /> {{ metadata[api.endpointCode]?.name || api.endpointCode }} · {{ api.service }} {{ api.enabled ? '' : '（已停用，请取消选择）' }}</label>
          <span v-if="metadata[api.endpointCode]" class="admin-cell-sub">{{ api.endpointCode }} · {{ metadata[api.endpointCode].write ? '写入' : '读取' }} · {{ metadata[api.endpointCode].summary }}</span>
        </p>
        <p v-for="missing in form.endpointCodes.filter(c => !apis.some(a => a.endpointCode === c))" :key="missing">
          <label><input v-model="form.endpointCodes" type="checkbox" :value="missing" /> {{ missing }}（接口不存在，请取消选择）</label>
        </p>
        <p v-if="!apis.length" class="muted">暂无已登记接口。</p>
      </details>
      <p v-if="error" class="banner error" role="alert">{{ error }}</p>
      <p v-if="message" class="banner" role="status">{{ message }}</p>
      <div class="admin-actions"><button type="submit" :disabled="busy">保存草稿</button><button class="primary" type="button" :disabled="busy || !form.name.trim() || !form.description.trim() || !form.content.trim()" @click="reviewPublish">预览发布</button></div>
    </form>
  </AdminDialog>
  <AdminDialog :open="!!publication" title="确认发布技能" :busy="busy" wide @close="publication = undefined">
    <div v-if="publication" class="admin-form">
      <p><strong>{{ publication.draft.name }}</strong> · 将发布修订 {{ publication.draft.revision }}</p>
      <p>接口　{{ publication.draft.endpointCodes.map(code => metadata[code]?.name || code).join('、') || '无' }}</p>
      <p>附件　{{ publication.draft.attachmentName || '无' }}</p>
      <ul v-if="publication.draft.scriptEntries?.length">
        <li v-for="entry in publication.draft.scriptEntries" :key="entry.path">{{ entry.path }} · {{ entry.parameters === null ? '参数待补充' : `${entry.parameters.length} 个参数` }}</li>
      </ul>
      <template v-if="publication.previous">
        <p v-if="!builtIn">当前角色　{{ publication.previous.roles.join('、') || '无' }}</p>
        <p v-if="publication.previous.endpoints.some(code => !publication?.draft.endpointCodes.includes(code))">将移除　{{ publication.previous.endpoints.filter(code => !publication?.draft.endpointCodes.includes(code)).join('、') }}</p>
        <details v-for="field in changedTextFields" :key="field"><summary>{{ fields[field] }}变更</summary><p>发布前</p><pre>{{ publication.previous.publishedText?.[field] }}</pre><p>发布后</p><pre>{{ publication.draft[field] }}</pre></details>
      </template>
      <p v-else>发布后到角色授权页为需要使用的角色分配权限。</p>
      <p v-if="releaseError" class="banner error" role="alert">{{ releaseError }}</p>
      <div class="admin-actions"><button class="primary" type="button" :disabled="busy" @click="publish">确认发布</button><button type="button" :disabled="busy" @click="publication = undefined">返回编辑</button></div>
    </div>
  </AdminDialog>
</template>

<style scoped>
.skill-options { border: 1px solid var(--line); padding: 8px 10px; border-radius: 8px; }
.skill-options summary { cursor: pointer; }
.skill-options[open] summary { margin-bottom: 6px; }
</style>

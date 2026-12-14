<script setup lang="ts">
import { computed, ref } from "vue";
import { ArrowLeft, ArrowUpRight, FilePenLine, Pin, Trash2 } from "lucide-vue-next";
import type { PersonalItem, PersonalSource } from "@/api/personal";

const props = defineProps<{ item: PersonalItem; busy: boolean; skillsAvailable: boolean }>();
const emit = defineEmits<{
  back: [];
  save: [item: PersonalItem];
  remove: [];
  accept: [];
  source: [source: PersonalSource];
  prompt: [text: string];
}>();
const editing = ref(false);
const draft = ref({ ...props.item });
const isSkillSuggestion = computed(() => props.item.kind === "suggestion" && props.item.scope === "skill");
const isConflict = computed(() => props.item.kind === "suggestion" && props.item.scope === "conflict");
function suggestSkill(): void {
  const { title, content, sources } = props.item;
  // 预填到聊天框，由用户审阅发送。来源只供定位，服务端回查时仍按当前用户授权。
  const source = sources?.[0];
  emit("prompt", "请核对以下待采纳建议及原对话，将这套做法保存为我的个人技能。\n建议标题：" + title
    + "\n建议内容：" + content + (source ? "\n原对话：" + source.sessionId + "，轮次：" + source.turnId : ""));
}
const lists = [
  { key: "whenToUse", label: "适用场景" },
  { key: "whenNotToUse", label: "排除场景" },
  { key: "examples", label: "示例话术" },
  { key: "endpointCodes", label: "依赖接口编码" },
] as const;

// 多行输入保留正在编辑的空白行，提交时才清理。修改副本，取消时不改变正在使用的定义。
const fields = ref<Record<string, string>>({});
function edit(): void {
  draft.value = { ...props.item };
  if (draft.value.kind === "preference" && draft.value.scope === "global") draft.value.scope = "";
  for (const { key } of lists) fields.value[key] = (props.item[key] ?? []).join("\n");
  editing.value = true;
}
function save(): void {
  const updated = { ...draft.value, title: draft.value.title.trim(), content: draft.value.content.trim() };
  if (updated.kind === "preference" && !updated.scope) updated.scope = "global";
  if (updated.kind === "skill") {
    updated.description = updated.description?.trim();
    for (const { key } of lists) updated[key] = fields.value[key].split("\n").map(row => row.trim()).filter(Boolean);
  }
  emit("save", updated);
}
</script>

<template>
  <div class="detail">
    <button type="button" class="link" :disabled="busy" @click="editing ? editing = false : emit('back')">
      <ArrowLeft :size="15" /> {{ editing ? "取消编辑" : "返回列表" }}
    </button>
    <form v-if="editing" @submit.prevent="save">
      <label>{{ item.kind === 'skill' ? '技能名称' : '标题' }}<input v-model="draft.title" :maxlength="item.kind === 'skill' ? 128 : 160" required /></label>
      <label v-if="item.kind === 'preference'">适用场景（留空表示全局）<input v-model.trim="draft.scope" maxlength="160" placeholder="例如，仅生成周报时" /></label>
      <label v-if="item.kind === 'skill'">用途<textarea v-model="draft.description" maxlength="2000" rows="2" required /></label>
      <label>{{ item.kind === 'skill' ? '处理步骤与输出要求' : '内容' }}<textarea v-model="draft.content" :maxlength="item.kind === 'skill' ? 20000 : 4000" rows="6" required /></label>
      <template v-if="item.kind === 'skill'">
        <p>以下内容每行一项。接口仍需单独授权，保存技能不会扩大权限。</p>
        <label v-for="field in lists" :key="field.key">{{ field.label }}<textarea v-model="fields[field.key]" rows="2" /></label>
      </template>
      <div class="actions">
        <button type="submit" class="primary" :disabled="busy || !draft.title.trim() || !draft.content.trim()">保存修改</button>
        <button type="button" :disabled="busy" @click="editing = false">取消</button>
      </div>
    </form>
    <template v-else>
      <h3>{{ item.title }}</h3>
      <p v-if="item.kind !== 'suggestion'">{{ item.enabled ? "已启用" : "已停用" }} · {{ new Date(item.updatedAt).toLocaleString() }} 更新</p>
      <p v-if="isConflict">与已保存的偏好有冲突。原偏好仍然有效，请在聊天中核对后决定是否修改。</p>
      <p v-else-if="item.kind === 'preference' || item.kind === 'suggestion' && !isSkillSuggestion">适用场景 · {{ !item.scope || item.scope === 'global' ? '全局' : item.scope }}</p>
      <p v-if="item.kind === 'work'">{{ item.pinned ? "已固定，长期保留" : "最近一次活动满 30 天后自动过期" }}</p>
      <p v-if="item.kind === 'skill'">{{ item.description }}</p>
      <div class="content">{{ item.content }}</div>
      <template v-if="item.kind === 'skill'">
        <div v-for="field in lists.filter(f => item[f.key]?.length)" :key="field.key">
          <h4>{{ field.label }}</h4>
          <ul><li v-for="(line, index) in item[field.key]" :key="index">{{ line }}</li></ul>
        </div>
        <p>技能只保存做法，实际使用时仍会核对当前权限。</p>
      </template>
      <div v-if="item.sources?.length" class="actions">
        <span>来自</span>
        <button v-for="(source, index) in item.sources" :key="index" class="link" type="button" :disabled="busy" @click="emit('source', source)">
          原对话{{ item.sources.length > 1 ? ' ' + (index + 1) : '' }}<ArrowUpRight :size="14" />
        </button>
      </div>
      <div class="actions controls">
        <template v-if="item.kind === 'suggestion'">
          <button v-if="isConflict" class="primary" type="button" :disabled="busy"
            @click="emit('prompt', '请对照已保存的偏好，解释这条建议有什么冲突，先不要修改。\n' + item.content)">核对冲突</button>
          <button v-else-if="!isSkillSuggestion" class="primary" type="button" :disabled="busy" @click="emit('accept')">采纳为偏好</button>
          <button v-else-if="skillsAvailable" class="primary" type="button" :disabled="busy" @click="suggestSkill">在聊天中创建技能</button>
          <button type="button" :disabled="busy" @click="emit('remove')">忽略建议</button>
        </template>
        <template v-else>
          <button v-if="item.kind === 'skill' && item.enabled" class="primary" type="button" :disabled="busy"
            @click="emit('prompt', '请使用我的个人技能「' + item.title + '」完成以下任务：')">使用技能</button>
          <button type="button" :disabled="busy" @click="edit"><FilePenLine :size="14" /> 编辑</button>
          <button v-if="item.kind === 'work'" type="button" :disabled="busy" @click="emit('save', { ...item, pinned: !item.pinned })">
            <Pin :size="14" /> {{ item.pinned ? '取消固定' : '固定摘要' }}
          </button>
          <button type="button" :disabled="busy" @click="emit('save', { ...item, enabled: !item.enabled })">{{ item.enabled ? "停用" : "启用" }}</button>
          <button type="button" class="danger" :disabled="busy" @click="emit('remove')"><Trash2 :size="14" /> {{ item.kind === 'skill' ? '删除技能' : '忘记' }}</button>
        </template>
      </div>
    </template>
  </div>
</template>

<style scoped>
.detail, form { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; overflow-wrap: anywhere; }
h3, h4, p, ul { margin: 0; }
p, .actions { font-size: 13px; color: var(--muted); }
ul { padding-left: 20px; }
.content { padding: 12px 14px; background: var(--chat-side); border-radius: 9px; white-space: pre-wrap; }
.actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
button { display: inline-flex; align-items: center; gap: 4px; }
.link { justify-self: start; padding: 4px 0; color: var(--brand); border: none; font-size: 13px; }
.link:hover { text-decoration: underline; }
.controls { border-top: 1px solid var(--line); padding-top: 14px; }
label { display: grid; gap: 4px; font-size: 13px; }
textarea { resize: vertical; }
@media (max-width: 760px) { input, textarea { font-size: 16px; } }
</style>

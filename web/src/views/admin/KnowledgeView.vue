<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from "vue";
import { FolderInput, Plus, Upload } from "lucide-vue-next";
import { request } from "@/api/http";
import { listRoles, type RoleSummary } from "@/api/admin";
import AdminDialog from "./AdminDialog.vue";
import { useKnowledgeDirectory } from "./useKnowledgeDirectory";
import { useKnowledgeDocuments, type Library } from "./useKnowledgeDocuments";

const items = ref<Library[]>([]);
const roles = ref<RoleSummary[]>([]);
const form = reactive<Library>({ code:"", name:"", description:"", enabled:true, relationEnabled:false, documentEnabled:false, roles:[] });
const editing = ref(false);
const editorOpen = ref(false);
const importMode = ref<"upload" | "directory" | null>(null);
const message = ref("");
const editorError = ref("");
const loadingLibraries = ref(true);
const libraryLoadFailed = ref(false);
const loadingDocuments = ref(false);
const busy = ref(false);
const selectedLibrary = ref("");
const library = computed(() => items.value.find((item) => item.code === selectedLibrary.value));

const pageState = { selectedLibrary, busy, message };
const {
  documentQuery, documentFilter, documentLoadFailed, detailId, deletingId, processingId, replacementFile,
  selectedDocument, visibleDocuments, selectedFiles, fileInput,
  taskLabel, groupBusy, parseLabel, indexLabel, supportsIndex, documentNote,
  refreshDocuments, resetDocuments, downloadDocument, deleteDocument, replaceDocument,
  activateVersion, reprocessDocument, retryDocument, retryDocumentIndex, retryRelationIndex, uploadDocument,
} = useKnowledgeDocuments(pageState, library);
const {
  directories, sourceId, sourceForm, sourceDirty, directoryEntries, selectedPaths, scanRevision, importProgress,
  loadDirectories, resetDirectories, selectDirectory, saveDirectory, scanDirectory, importDirectory,
  directoryState, replaceDirectoryFile,
} = useKnowledgeDirectory(pageState, {
  refreshDocuments,
  openDocument: (id) => { detailId.value = id; },
});

async function loadDocuments() {
  loadingDocuments.value = true;
  importMode.value = null;
  message.value = "";
  resetDocuments();
  resetDirectories();
  try { await Promise.all([refreshDocuments(), loadDirectories()]); }
  finally { loadingDocuments.value = false; }
}

async function load() {
  loadingLibraries.value = true;
  libraryLoadFailed.value = false;
  try { [items.value, roles.value] = await Promise.all([request<Library[]>("/v1/admin/knowledge"), listRoles()]); }
  catch (e) {
    libraryLoadFailed.value = true;
    message.value = e instanceof Error ? e.message : "加载知识库失败";
  } finally { loadingLibraries.value = false; }
}
function reset() { Object.assign(form, { code:"", name:"", description:"", enabled:true, relationEnabled:false, documentEnabled:false, roles:[] }); editing.value=false; }
function openEditor(item?: Library): void {
  reset();
  if (item) Object.assign(form, { ...item, roles: [...item.roles] });
  editing.value = !!item;
  editorError.value = "";
  editorOpen.value = true;
}
function chooseLibrary(code: string): void {
  if (code === selectedLibrary.value || busy.value || loadingDocuments.value) return;
  selectedLibrary.value = code;
  void loadDocuments();
}
async function reloadLibraries(): Promise<void> {
  message.value = "";
  await load();
  if (items.value.length && !selectedLibrary.value) chooseLibrary(items.value[0].code);
}
async function save() {
  if (busy.value) return;
  busy.value=true; editorError.value="";
  try {
    const { code, ...input } = form;
    await request(`/v1/admin/knowledge/${encodeURIComponent(code)}`, { method:"PUT", body:input });
    editorOpen.value = false;
    await load();
    if (!selectedLibrary.value) {
      selectedLibrary.value = code;
      await loadDocuments();
    }
  } catch (e) { editorError.value=e instanceof Error ? e.message : "保存失败"; }
  finally { busy.value=false; }
}
let timer: ReturnType<typeof setInterval> | undefined;
onMounted(() => {
  timer = setInterval(() => { if (!loadingDocuments.value) void refreshDocuments(); }, 5000);
  void reloadLibraries();
});
onBeforeUnmount(() => { if (timer) clearInterval(timer); });
</script>
<template>
  <section class="admin-page">
    <header class="admin-page-head">
      <div><h1>知识库</h1><p>选择知识库，管理资料、检索能力和访问角色。</p></div>
      <button type="button" class="primary admin-actions" :disabled="busy || loadingLibraries || libraryLoadFailed" @click="openEditor()"><Plus :size="17" /> 新建知识库</button>
    </header>

    <AdminDialog :open="editorOpen" :title="editing ? '编辑知识库' : '新建知识库'" :busy="busy" @close="editorOpen = false">
      <form class="admin-form" @submit.prevent="save">
        <p v-if="editorError" class="banner error" role="alert">{{ editorError }}</p>
        <div class="admin-field-grid">
          <label class="admin-field">名称 <input v-model.trim="form.name" required maxlength="128" /></label>
          <label class="admin-field">编码 <input v-model.trim="form.code" :disabled="editing" required maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9._\-]*" /></label>
        </div>
        <label class="admin-field">用途说明 <textarea v-model.trim="form.description" maxlength="4000" rows="3" /></label>
        <fieldset><legend>检索能力</legend><div class="admin-actions">
          <label class="admin-check"><input v-model="form.relationEnabled" type="checkbox" /> 实体关系</label>
          <label class="admin-check"><input v-model="form.documentEnabled" type="checkbox" /> 文档结构</label>
        </div></fieldset>
        <fieldset><legend>可访问角色</legend><div class="admin-actions">
          <label v-for="role in roles" :key="role.roleCode" class="admin-check"><input v-model="form.roles" type="checkbox" :value="role.roleCode" /> {{ role.roleName }}</label>
          <span v-if="!roles.length" class="muted">暂无可配置角色</span>
        </div></fieldset>
        <label class="admin-check"><input v-model="form.enabled" type="checkbox" /> 启用知识库</label>
        <div class="admin-actions"><button class="primary" :disabled="busy">保存</button><button type="button" :disabled="busy" @click="editorOpen = false">取消</button></div>
      </form>
    </AdminDialog>

    <p v-if="message && !selectedDocument" class="banner" role="status">{{ message }}</p>
    <div v-if="!items.length" class="admin-panel">
      <p v-if="loadingLibraries" class="admin-empty" role="status">正在读取知识库…</p>
      <div v-else-if="libraryLoadFailed" class="admin-empty"><button type="button" @click="reloadLibraries">重新加载</button></div>
      <p v-else class="admin-empty">暂无知识库</p>
    </div>
    <div v-else class="admin-panel">
      <div class="admin-toolbar">
        <label class="grow">当前知识库 <select :value="selectedLibrary" :disabled="busy || loadingDocuments" @change="chooseLibrary(($event.target as HTMLSelectElement).value)"><option disabled value="">请选择知识库</option><option v-for="item in items" :key="item.code" :value="item.code">{{ item.name }}</option></select></label>
        <button v-if="library" type="button" :disabled="busy" @click="openEditor(library)">配置知识库</button>
      </div>
      <div v-if="library" class="admin-actions">
        <span class="tag" :class="library.enabled ? 'ok' : 'warn'">{{ library.enabled ? '已启用' : '已停用' }}</span>
        <span v-if="library.relationEnabled" class="tag">实体关系</span><span v-if="library.documentEnabled" class="tag">文档结构</span>
        <span v-if="!library.relationEnabled && !library.documentEnabled" class="tag">未启用检索能力</span>
        <span class="muted">{{ library.roles.length ? `可访问角色 ${library.roles.map(code => roles.find(role => role.roleCode === code)?.roleName ?? code).join('、')}` : '尚未授权角色' }}</span>
      </div>
    </div>

    <div v-if="selectedLibrary" class="admin-panel">
      <div class="admin-panel-title"><h2>资料列表</h2><div class="admin-actions">
        <button type="button" class="admin-actions" :aria-expanded="importMode === 'directory'" :disabled="busy" @click="importMode = importMode === 'directory' ? null : 'directory'"><FolderInput :size="16" /> 导入目录</button>
        <button type="button" class="primary admin-actions" :aria-expanded="importMode === 'upload'" :disabled="busy" @click="importMode = importMode === 'upload' ? null : 'upload'"><Upload :size="16" /> 上传文件</button>
      </div></div>
      <form v-show="importMode === 'upload'" class="admin-form card import-box" @submit.prevent="uploadDocument">
        <label class="admin-field">选择要上传的文件 <input ref="fileInput" type="file" multiple required @change="selectedFiles=Array.from(($event.target as HTMLInputElement).files ?? [])" /></label>
        <div><button class="primary" :disabled="busy || !selectedFiles.length">{{ busy ? '处理中…' : '上传并保存' }}</button></div>
      </form>
      <div v-show="importMode === 'directory'" class="card import-box">
        <h3>服务端目录来源</h3>
        <p class="muted">填写知识库服务所在节点可访问的绝对目录；浏览器所在电脑的路径不一定可用。</p>
        <div class="admin-field"><label for="directory-source">目录来源</label><select id="directory-source" v-model="sourceId" :disabled="busy" @change="selectDirectory"><option value="">新建目录来源</option><option v-for="source in directories" :key="source.id" :value="source.id">{{ source.name }}{{ source.enabled ? '' : '（已停用）' }}</option></select></div>
        <form class="admin-form" @submit.prevent="saveDirectory">
          <div class="admin-field-grid">
            <label class="admin-field">名称 <input v-model.trim="sourceForm.name" required maxlength="128" /></label>
            <label class="admin-field">知识库服务目录 <input v-model.trim="sourceForm.rootPath" required placeholder="例如 D:\\资料 或 /data/notes" /></label>
          </div>
          <label class="admin-check"><input v-model="sourceForm.enabled" type="checkbox" /> 启用来源</label>
          <div class="admin-actions"><button :disabled="busy">保存来源</button><button type="button" :disabled="busy || !sourceId || !sourceForm.enabled || sourceDirty" @click="scanDirectory">扫描文件</button></div>
        </form>
        <template v-if="directoryEntries.length">
          <p>默认选中尚未导入的非空 PDF 和 XMind；其他新文件可自行选择，仅保存原文。大小和时间只能提示变化，不能证明内容相同。</p>
          <div v-for="entry in directoryEntries" :key="entry.relativePath">
            <label><input v-model="selectedPaths" type="checkbox" :value="entry.relativePath" :disabled="busy || entry.sizeBytes === 0 || entry.state !== 'new'" /> {{ entry.relativePath }}（{{ entry.sizeBytes }} 字节{{ entry.supported ? '' : '，暂未接入解析' }}；{{ directoryState(entry.state) }}）</label>
            <button v-if="entry.documentId && (entry.state === 'observed' || entry.state === 'changed') && entry.sizeBytes > 0" type="button" :disabled="busy || sourceDirty || scanRevision === null" @click="replaceDirectoryFile(entry)">作为新版本导入</button>
          </div>
          <button type="button" :disabled="busy || !selectedPaths.length || sourceDirty || scanRevision === null" @click="importDirectory">导入所选 {{ selectedPaths.length }} 个文件</button>
        </template>
        <p v-if="importProgress">{{ importProgress }}</p>
      </div>
      <div class="admin-toolbar">
        <label class="grow">文件名 <input v-model.trim="documentQuery" type="search" placeholder="搜索文件名" /></label>
        <label>处理状态 <select v-model="documentFilter"><option value="all">全部</option><option value="failed">包含失败</option><option value="indexed">已满足检索配置</option><option value="unindexed">尚未满足检索配置</option></select></label>
      </div>
      <p v-if="loadingDocuments" class="admin-empty" role="status">正在读取资料…</p>
      <div v-else-if="documentLoadFailed && !visibleDocuments.length" class="admin-empty"><button type="button" @click="refreshDocuments">重新读取资料</button></div>
      <p v-else-if="!visibleDocuments.length" class="admin-empty">{{ documentQuery || documentFilter !== 'all' ? '没有符合条件的资料' : '这个知识库还没有资料' }}</p>
      <div v-else class="admin-table-wrap knowledge-table" tabindex="0" aria-label="资料列表"><table role="table"><thead><tr><th>文件名</th><th>解析状态</th><th>关系索引</th><th>文档索引</th><th>说明</th></tr></thead>
        <tbody>
          <tr v-for="doc in visibleDocuments" :key="doc.id">
            <td><button class="document-name" type="button" @click="message = ''; detailId = doc.id" :aria-label="`查看 ${doc.fileName} 详情`">{{ doc.fileName }}</button><span class="admin-cell-sub">版本 {{ doc.versionNo }} · {{ doc.versionState === 'active' ? '当前' : doc.versionState === 'staged' ? '待切换' : '历史' }}</span></td>
            <td data-label="解析状态"><span class="tag" :class="doc.status === 'parsed' ? 'ok' : doc.status === 'failed' ? 'danger' : ''">{{ doc.status === 'parsed' ? '已解析' : doc.status === 'failed' ? '解析失败' : '已保存' }}</span></td>
            <td data-label="关系索引"><span class="tag" :class="doc.relationStatus === 'indexed' ? 'ok' : doc.relationStatus === 'failed' ? 'danger' : ''">{{ indexLabel(doc.relationStatus) }}</span></td>
            <td data-label="文档索引"><span class="tag" :class="doc.documentIndexStatus === 'indexed' ? 'ok' : doc.documentIndexStatus === 'failed' ? 'danger' : ''">{{ indexLabel(doc.documentIndexStatus) }}</span></td>
            <td class="muted" :class="{ 'empty-note': !documentNote(doc) }">{{ documentNote(doc) || '—' }}</td>
          </tr>
        </tbody>
      </table></div>
    </div>

    <AdminDialog :open="!!selectedDocument" :title="selectedDocument?.fileName || '资料详情'" :busy="busy" wide @close="detailId = null">
      <div v-if="selectedDocument" class="admin-form document-detail">
        <p v-if="message" class="banner" role="status">{{ message }}</p>
        <details><summary>资料标识与导入信息</summary>
          <p>资料标识：{{ selectedDocument.id }}</p>
          <p>资料组标识：{{ selectedDocument.documentGroupId }}</p>
          <p>所属知识库：{{ selectedLibrary }}</p>
          <p v-if="selectedDocument.directorySourceId">导入来源：{{ selectedDocument.directoryRootPath }} / {{ selectedDocument.directoryRelativePath }}</p>
          <p>文件大小：{{ selectedDocument.sizeBytes }} 字节</p>
          <p>上传时间：{{ new Date(selectedDocument.createdAt).toLocaleString() }}</p>
        </details>
        <p v-if="selectedDocument.historicalIndexCleanupState === 'pending'">旧索引等待清理</p>
        <p v-if="selectedDocument.historicalIndexCleanupState === 'failed'">{{ selectedDocument.historicalIndexCleanupError || '旧索引清理失败，等待重试' }}</p>
        <p>版本：{{ selectedDocument.versionNo }}（{{ selectedDocument.versionState === 'active' ? '当前版本' : selectedDocument.versionState === 'staged' ? '待切换' : '历史版本' }}）</p>
        <p>解析：{{ parseLabel(selectedDocument.status) }}<span v-if="selectedDocument.failureReason">（{{ selectedDocument.failureReason }}）</span></p>
        <p>关系索引：{{ indexLabel(selectedDocument.relationStatus) }}<span v-if="selectedDocument.relationFailureReason">（{{ selectedDocument.relationFailureReason }}）</span></p>
        <p>文档索引：{{ indexLabel(selectedDocument.documentIndexStatus) }}<span v-if="selectedDocument.documentIndexFailureReason">（{{ selectedDocument.documentIndexFailureReason }}）</span></p>
        <p v-if="taskLabel(selectedDocument)">当前任务：{{ taskLabel(selectedDocument) }}</p>
        <p v-if="groupBusy(selectedDocument)">资料处理中或结果待核实，相关操作暂不可用。</p>
        <p v-if="selectedDocument.reprocessState === 'failed'">重建失败，可重试<span v-if="selectedDocument.reprocessFailureReason">（{{ selectedDocument.reprocessFailureReason }}）</span></p>
        <p v-else-if="selectedDocument.reprocessState === 'preparing' && !taskLabel(selectedDocument)">重建结果待核实</p>
        <p v-if="selectedDocument.deletionState === 'failed'">删除失败，可重试<span v-if="selectedDocument.deletionFailureReason">（{{ selectedDocument.deletionFailureReason }}）</span></p>
        <p v-else-if="selectedDocument.deletionState === 'deleting' && !taskLabel(selectedDocument)">删除结果待核实</p>
        <div class="admin-actions">
          <button v-if="selectedDocument.deletionState === 'active'" type="button" @click="downloadDocument(selectedDocument)">下载原文件</button>
          <template v-if="selectedDocument.deletionState === 'active' && selectedDocument.reprocessState === 'idle' && selectedDocument.versionState !== 'historical' && !taskLabel(selectedDocument)">
            <button v-if="selectedDocument.status === 'failed'" type="button" @click="retryDocument(selectedDocument.id)">重试解析</button>
            <button v-if="library?.relationEnabled && (selectedDocument.relationStatus === 'failed' || selectedDocument.relationStatus === 'duplicate')" type="button" @click="retryRelationIndex(selectedDocument.id)">{{ selectedDocument.relationStatus === 'duplicate' ? '建立关系索引' : '重试关系索引' }}</button>
            <button v-if="library?.documentEnabled && selectedDocument.documentIndexStatus === 'failed'" type="button" @click="retryDocumentIndex(selectedDocument.id)">重试文档索引</button>
          </template>
        </div>
        <template v-if="selectedDocument.deletionState === 'active' && selectedDocument.versionState === 'active' && selectedDocument.reprocessState === 'idle'">
          <fieldset class="admin-form"><legend>上传替换版本</legend>
            <input :key="selectedDocument.id" type="file" aria-label="选择替换文件" @change="replacementFile=($event.target as HTMLInputElement).files?.[0] ?? null" />
            <div><button type="button" :disabled="!replacementFile || busy || !!taskLabel(selectedDocument)" @click="replaceDocument(selectedDocument)">上传替换版本</button></div>
          </fieldset>
          <div class="admin-actions">
          <button v-if="supportsIndex(selectedDocument.fileName)" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,'full')">重新处理</button>
          <button v-if="library?.relationEnabled && supportsIndex(selectedDocument.fileName) && (!/\.xmind$/i.test(selectedDocument.fileName) || selectedDocument.status === 'parsed')" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,'relation')">重建关系索引</button>
          <button v-if="library?.documentEnabled && supportsIndex(selectedDocument.fileName) && (!/\.xmind$/i.test(selectedDocument.fileName) || selectedDocument.status === 'parsed')" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,'document')">重建文档索引</button>
          </div>
        </template>
        <div class="admin-actions">
          <button v-if="selectedDocument.deletionState === 'active' && selectedDocument.reprocessState === 'failed' && selectedDocument.reprocessKind" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,selectedDocument.reprocessKind)">重试重新处理</button>
          <button v-if="selectedDocument.deletionState === 'active' && selectedDocument.versionState === 'staged'" type="button" @click="activateVersion(selectedDocument)">检查是否可以切换</button>
          <button type="button" class="danger" :disabled="deletingId === selectedDocument.id || selectedDocument.reprocessState === 'preparing' || (selectedDocument.versionState === 'active' ? groupBusy(selectedDocument) : !!taskLabel(selectedDocument))" @click="deleteDocument(selectedDocument)">{{ selectedDocument.deletionState === 'failed' ? '重试删除' : selectedDocument.versionState === 'active' ? '删除资料及全部版本' : '删除此版本' }}</button>
        </div>
      </div>
    </AdminDialog>
  </section>
</template>
<style scoped>
.import-box { margin-bottom: 14px; }
.import-box > form { margin-top: 12px; }
.admin-table-wrap table { min-width: 660px; }
.document-name { color: var(--brand); background: transparent; border: 0; padding: 0 2px; margin-left: -2px; min-height: 28px; text-align: left; font-weight: 650; overflow-wrap: anywhere; }
.document-name:hover { text-decoration: underline; }
.document-detail { overflow-wrap: anywhere; }
.document-detail summary { color: var(--brand); cursor: pointer; }
@media (max-width: 640px) {
  .knowledge-table table, .knowledge-table tbody { display: block; min-width: 0; }
  .knowledge-table thead { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  .knowledge-table tbody tr { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 6px 8px; padding: 10px; border-bottom: 1px solid var(--line); }
  .knowledge-table tbody tr:last-child { border-bottom: 0; }
  .knowledge-table td { border: 0; padding: 0; }
  .knowledge-table td:first-child, .knowledge-table td:last-child { grid-column: 1 / -1; }
  .knowledge-table td[data-label]::before { content: attr(data-label); display: block; font-size: 11px; color: var(--muted); margin-bottom: 2px; }
  .knowledge-table td.empty-note { display: none; }
}
</style>

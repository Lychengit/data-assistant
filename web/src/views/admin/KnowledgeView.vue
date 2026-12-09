<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from "vue";
import { request } from "@/api/http";
import { listRoles, type RoleSummary } from "@/api/admin";
import { useKnowledgeDirectory } from "./useKnowledgeDirectory";
import { useKnowledgeDocuments, type Library } from "./useKnowledgeDocuments";

const items = ref<Library[]>([]);
const roles = ref<RoleSummary[]>([]);
const form = reactive<Library>({ code:"", name:"", description:"", enabled:true, relationEnabled:false, documentEnabled:false, roles:[] });
const editing = ref(false);
const message = ref("");
const busy = ref(false);
const selectedLibrary = ref("");
const library = computed(() => items.value.find((item) => item.code === selectedLibrary.value));

const pageState = { selectedLibrary, busy, message };
const {
  documentQuery, documentFilter, detailId, deletingId, processingId, replacementFile,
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
  resetDocuments();
  resetDirectories();
  await Promise.all([refreshDocuments(), loadDirectories()]);
}

async function load() {
  try { [items.value, roles.value] = await Promise.all([request<Library[]>("/v1/admin/knowledge"), listRoles()]); }
  catch (e) { message.value = e instanceof Error ? e.message : "加载失败"; }
}
function reset() { Object.assign(form, { code:"", name:"", description:"", enabled:true, relationEnabled:false, documentEnabled:false, roles:[] }); editing.value=false; }
function edit(item: Library) { Object.assign(form, { ...item, roles:[...item.roles] }); editing.value=true; message.value=""; }
async function save() {
  busy.value=true; message.value="";
  try {
    const { code, ...input } = form;
    await request(`/v1/admin/knowledge/${encodeURIComponent(code)}`, { method:"PUT", body:input });
    reset(); await load(); message.value="已保存";
  } catch (e) { message.value=e instanceof Error ? e.message : "保存失败"; }
  finally { busy.value=false; }
}
let timer: ReturnType<typeof setInterval> | undefined;
onMounted(() => { void load(); timer=setInterval(() => { void refreshDocuments(); }, 5000); });
onBeforeUnmount(() => { if (timer) clearInterval(timer); });
</script>
<template>
  <section>
    <h1>知识库管理</h1>
    <p class="muted">配置知识库及可访问角色。文档结构检索适用于已完成索引的 PDF。</p>
    <form class="card" @submit.prevent="save">
      <h2>{{ editing ? "编辑知识库" : "新建知识库" }}</h2>
      <label>编码 <input v-model.trim="form.code" :disabled="editing" required maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9._-]*" /></label>
      <label>名称 <input v-model.trim="form.name" required maxlength="128" /></label>
      <label>用途说明 <textarea v-model.trim="form.description" maxlength="4000" /></label>
      <div><label><input v-model="form.enabled" type="checkbox" /> 启用知识库</label></div>
      <div>配置的检索能力： <label><input v-model="form.relationEnabled" type="checkbox" /> 实体关系</label> <label><input v-model="form.documentEnabled" type="checkbox" /> 文档结构</label></div>
      <div>可访问角色： <label v-for="role in roles" :key="role.roleCode"><input v-model="form.roles" type="checkbox" :value="role.roleCode" /> {{ role.roleName }} </label></div>
      <div class="row"><button :disabled="busy">保存</button><button type="button" @click="reset">新建</button></div>
    </form>
    <p v-if="message">{{ message }}</p>
    <div class="card">
      <h2>上传资料</h2>
      <label>知识库 <select v-model="selectedLibrary" :disabled="busy" @change="loadDocuments"><option value="">请选择</option><option v-for="item in items" :key="item.code" :value="item.code">{{ item.name }}</option></select></label>
      <form v-if="selectedLibrary" @submit.prevent="uploadDocument">
        <input ref="fileInput" type="file" multiple required @change="selectedFiles=Array.from(($event.target as HTMLInputElement).files ?? [])" />
        <button :disabled="busy || !selectedFiles.length">上传并保存原文件</button>
      </form>
      <div v-if="selectedLibrary" class="card">
        <h3>服务端目录来源</h3>
        <p class="muted">填写知识库服务所在节点可访问的绝对目录；浏览器所在电脑的路径不一定可用。</p>
        <label>目录来源 <select v-model="sourceId" :disabled="busy" @change="selectDirectory"><option value="">新建目录来源</option><option v-for="source in directories" :key="source.id" :value="source.id">{{ source.name }}{{ source.enabled ? '' : '（已停用）' }}</option></select></label>
        <form @submit.prevent="saveDirectory">
          <label>名称 <input v-model.trim="sourceForm.name" required maxlength="128" /></label>
          <label>知识库服务目录 <input v-model.trim="sourceForm.rootPath" required placeholder="例如 D:\\资料 或 /data/notes" /></label>
          <label><input v-model="sourceForm.enabled" type="checkbox" /> 启用来源</label>
          <div class="row"><button :disabled="busy">保存来源</button><button type="button" :disabled="busy || !sourceId || !sourceForm.enabled || sourceDirty" @click="scanDirectory">扫描文件</button></div>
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
      <div v-if="selectedLibrary" class="row">
        <label>文件名 <input v-model.trim="documentQuery" placeholder="搜索文件名" /></label>
        <label>状态 <select v-model="documentFilter"><option value="all">全部</option><option value="failed">包含失败</option><option value="indexed">有已建立索引</option><option value="unindexed">尚无已建立索引</option></select></label>
      </div>
      <table v-if="selectedLibrary"><thead><tr><th>文件名</th><th>大小</th><th>解析状态</th><th>关系索引</th><th>文档索引</th><th>说明</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="doc in visibleDocuments" :key="doc.id">
            <td>{{ doc.fileName }}（版本 {{ doc.versionNo }}：{{ doc.versionState === 'active' ? '当前' : doc.versionState === 'staged' ? '待切换' : '历史' }}）</td>
            <td>{{ doc.sizeBytes }} 字节</td>
            <td>{{ doc.status === 'parsed' ? '结构已解析' : doc.status === 'failed' ? '解析失败' : '已保存' }}</td>
            <td>{{ indexLabel(doc.relationStatus) }}</td>
            <td>{{ indexLabel(doc.documentIndexStatus) }}</td>
            <td>{{ documentNote(doc) }}</td>
            <td>
              <button type="button" @click="detailId=doc.id">详情</button>
              <template v-if="doc.deletionState === 'active' && doc.reprocessState === 'idle' && doc.versionState !== 'historical' && !taskLabel(doc)">
                <button v-if="doc.status === 'failed'" type="button" @click="retryDocument(doc.id)">重试解析</button>
                <button v-if="library?.relationEnabled && (doc.relationStatus === 'failed' || doc.relationStatus === 'duplicate')" type="button" @click="retryRelationIndex(doc.id)">{{ doc.relationStatus === 'duplicate' ? '建立关系索引' : '重试关系索引' }}</button>
                <button v-if="library?.documentEnabled && doc.documentIndexStatus === 'failed'" type="button" @click="retryDocumentIndex(doc.id)">重试文档索引</button>
              </template>
            </td>
          </tr>
        </tbody>
      </table>
      <p v-if="selectedLibrary && !visibleDocuments.length" class="muted">没有符合条件的资料</p>
      <div v-if="selectedDocument" class="card">
        <h3>资料详情</h3>
        <p>文件名：{{ selectedDocument.fileName }}</p>
        <p>资料标识：{{ selectedDocument.id }}</p>
        <p>资料组标识：{{ selectedDocument.documentGroupId }}</p>
        <p v-if="selectedDocument.historicalIndexCleanupState === 'pending'">旧索引等待清理</p>
        <p v-if="selectedDocument.historicalIndexCleanupState === 'failed'">{{ selectedDocument.historicalIndexCleanupError || '旧索引清理失败，等待重试' }}</p>
        <p>版本：{{ selectedDocument.versionNo }}（{{ selectedDocument.versionState === 'active' ? '当前版本' : selectedDocument.versionState === 'staged' ? '待切换' : '历史版本' }}）</p>
        <p>所属知识库：{{ selectedLibrary }}</p>
        <p v-if="selectedDocument.directorySourceId">导入来源：{{ selectedDocument.directoryRootPath }} / {{ selectedDocument.directoryRelativePath }}</p>
        <p>文件大小：{{ selectedDocument.sizeBytes }} 字节</p>
        <p>上传时间：{{ new Date(selectedDocument.createdAt).toLocaleString() }}</p>
        <p>解析：{{ parseLabel(selectedDocument.status) }}<span v-if="selectedDocument.failureReason">（{{ selectedDocument.failureReason }}）</span></p>
        <p>关系索引：{{ indexLabel(selectedDocument.relationStatus) }}<span v-if="selectedDocument.relationFailureReason">（{{ selectedDocument.relationFailureReason }}）</span></p>
        <p>文档索引：{{ indexLabel(selectedDocument.documentIndexStatus) }}<span v-if="selectedDocument.documentIndexFailureReason">（{{ selectedDocument.documentIndexFailureReason }}）</span></p>
        <p v-if="taskLabel(selectedDocument)">当前任务：{{ taskLabel(selectedDocument) }}</p>
        <p v-if="groupBusy(selectedDocument)">资料处理中或结果待核实，相关操作暂不可用。</p>
        <p v-if="selectedDocument.reprocessState === 'failed'">重建失败，可重试<span v-if="selectedDocument.reprocessFailureReason">（{{ selectedDocument.reprocessFailureReason }}）</span></p>
        <p v-else-if="selectedDocument.reprocessState === 'preparing' && !taskLabel(selectedDocument)">重建结果待核实</p>
        <p v-if="selectedDocument.deletionState === 'failed'">删除失败，可重试<span v-if="selectedDocument.deletionFailureReason">（{{ selectedDocument.deletionFailureReason }}）</span></p>
        <p v-else-if="selectedDocument.deletionState === 'deleting' && !taskLabel(selectedDocument)">删除结果待核实</p>
        <button v-if="selectedDocument.deletionState === 'active'" type="button" @click="downloadDocument(selectedDocument)">下载原文件</button>
        <template v-if="selectedDocument.deletionState === 'active' && selectedDocument.versionState === 'active' && selectedDocument.reprocessState === 'idle'">
          <input type="file" @change="replacementFile=($event.target as HTMLInputElement).files?.[0] ?? null" />
          <button type="button" :disabled="!replacementFile || busy || !!taskLabel(selectedDocument)" @click="replaceDocument(selectedDocument)">上传替换版本</button>
          <button v-if="supportsIndex(selectedDocument.fileName)" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,'full')">重新处理</button>
          <button v-if="library?.relationEnabled && supportsIndex(selectedDocument.fileName) && (!/\.xmind$/i.test(selectedDocument.fileName) || selectedDocument.status === 'parsed')" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,'relation')">重建关系索引</button>
          <button v-if="library?.documentEnabled && supportsIndex(selectedDocument.fileName) && (!/\.xmind$/i.test(selectedDocument.fileName) || selectedDocument.status === 'parsed')" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,'document')">重建文档索引</button>
        </template>
        <button v-if="selectedDocument.deletionState === 'active' && selectedDocument.reprocessState === 'failed' && selectedDocument.reprocessKind" type="button" :disabled="processingId === selectedDocument.id || !!taskLabel(selectedDocument)" @click="reprocessDocument(selectedDocument,selectedDocument.reprocessKind)">重试重新处理</button>
        <button v-if="selectedDocument.deletionState === 'active' && selectedDocument.versionState === 'staged'" type="button" @click="activateVersion(selectedDocument)">检查是否可以切换</button>
        <button type="button" :disabled="deletingId === selectedDocument.id || selectedDocument.reprocessState === 'preparing' || (selectedDocument.versionState === 'active' ? groupBusy(selectedDocument) : !!taskLabel(selectedDocument))" @click="deleteDocument(selectedDocument)">{{ selectedDocument.deletionState === 'failed' ? '重试删除' : selectedDocument.versionState === 'active' ? '删除资料及全部版本' : '删除此版本' }}</button>
        <button type="button" @click="detailId=null">关闭</button>
      </div>
    </div>
    <table><thead><tr><th>编码</th><th>名称</th><th>状态</th><th>角色</th><th>操作</th></tr></thead>
      <tbody><tr v-for="item in items" :key="item.code"><td>{{ item.code }}</td><td>{{ item.name }}</td><td>{{ item.enabled ? "启用" : "停用" }}</td><td>{{ item.roles.join("、") || "无" }}</td><td><button @click="edit(item)">编辑</button></td></tr></tbody>
    </table>
  </section>
</template>
<style scoped>
form { display:grid; gap:12px; margin:16px 0; }
form > label { display:grid; gap:4px; }
</style>

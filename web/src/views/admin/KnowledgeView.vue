<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { request } from "@/api/http";
import { listRoles, type RoleSummary } from "@/api/admin";
import { downloadFile } from "@/lib/download";

interface Library { code: string; name: string; description: string; enabled: boolean; relationEnabled: boolean; documentEnabled: boolean; roles: string[] }
const items = ref<Library[]>([]);
const roles = ref<RoleSummary[]>([]);
const form = reactive<Library>({ code:"", name:"", description:"", enabled:true, relationEnabled:false, documentEnabled:false, roles:[] });
const editing = ref(false);
const message = ref("");
const busy = ref(false);
interface DocumentItem { id: string; fileName: string; sizeBytes: number; status: string; failureReason: string | null; relationStatus: string; relationFailureReason: string | null; documentIndexStatus: string; documentIndexFailureReason: string | null; deletionState: string; deletionFailureReason: string | null; documentGroupId: string; versionNo: number; versionState: string; reprocessState: string; reprocessKind: string | null; reprocessFailureReason: string | null; historicalIndexCleanupState: string; historicalIndexCleanupError: string | null; directorySourceId: string | null; directoryRootPath: string | null; directoryRelativePath: string | null; createdAt: string }
const selectedLibrary = ref("");
const library = computed(() => items.value.find((item) => item.code === selectedLibrary.value));
const documents = ref<DocumentItem[]>([]);
interface DocumentTask { document_id: string; kind: string; state: string }
const documentTasks = ref<DocumentTask[]>([]);
function taskLabel(doc: DocumentItem) {
  const tasks=documentTasks.value.filter(task=>task.document_id===doc.id);
  const task=tasks.find(task=>task.state==='reconcile') ?? tasks.find(task=>task.state==='running') ?? tasks[0];
  if(!task) return '';
  const action=task.kind==='delete_document' ? '删除' : task.kind==='reprocess_document' ? '重建' : '处理';
  if(task.state==='reconcile') return `${action}结果待核实`;
  return task.state==='running' ? `${action}中` : `等待${action}`;
}
function groupBusy(doc: DocumentItem) {
  return documents.value.some(item=>item.documentGroupId===doc.documentGroupId
    && (!!taskLabel(item) || item.reprocessState==='preparing'));
}
const documentQuery = ref("");
const documentFilter = ref("all");
const detailId = ref<string | null>(null);
const deletingId = ref<string | null>(null);
const processingId = ref<string | null>(null);
const replacementFile = ref<File | null>(null);
watch(detailId, () => { replacementFile.value=null; });
const selectedDocument = computed(() => documents.value.find((doc) => doc.id === detailId.value));
function parseLabel(status: string) {
  return ({ stored: "已保存，等待处理或暂不支持", parsed: "结构已解析", failed: "解析失败" } as Record<string,string>)[status] ?? status;
}
function indexLabel(status: string) {
  return ({ pending: "未建立", indexed: "已建立", duplicate: "文本重复，未建立索引", failed: "索引失败" } as Record<string,string>)[status] ?? status;
}
function supportsIndex(fileName: string) {
  return /\.(xmind|pdf|md|markdown)$/i.test(fileName);
}
function ready(doc: DocumentItem) {
  const config = library.value;
  return config?.enabled && supportsIndex(doc.fileName)
    && doc.deletionState === "active" && doc.reprocessState === "idle"
    && (config.relationEnabled || config.documentEnabled)
    && (!config.relationEnabled || doc.relationStatus === "indexed")
    && (!config.documentEnabled || doc.documentIndexStatus === "indexed");
}
function documentNote(doc: DocumentItem) {
  const task = taskLabel(doc);
  if (task) return task;
  if (doc.deletionState !== "active") return doc.deletionFailureReason || "删除结果待核实";
  if (doc.reprocessState !== "idle") return doc.reprocessFailureReason || "重建结果待核实";
  return doc.failureReason || doc.relationFailureReason || doc.documentIndexFailureReason
    || (doc.status === "stored" && !supportsIndex(doc.fileName) ? "该格式处理尚未接入" : "");
}
const visibleDocuments = computed(() => {
  const query = documentQuery.value.trim().toLocaleLowerCase();
  return documents.value.filter((doc) => {
    if (query && !doc.fileName.toLocaleLowerCase().includes(query)) return false;
    const hasFailure = doc.status === "failed" || doc.relationStatus === "failed" || doc.documentIndexStatus === "failed" || doc.deletionState === "failed" || doc.reprocessState === "failed";
    const hasIndex = ready(doc);
    return documentFilter.value === "all"
      || (documentFilter.value === "failed" && hasFailure)
      || (documentFilter.value === "indexed" && hasIndex)
      || (documentFilter.value === "unindexed" && !hasIndex);
  });
});
const selectedFiles = ref<File[]>([]);
const fileInput = ref<HTMLInputElement | null>(null);
interface DirectorySource { id: string; name: string; rootPath: string; enabled: boolean; revision: number }
interface DirectoryEntry { relativePath: string; sizeBytes: number; modifiedMillis: number; supported: boolean; state: string; documentId: string | null }
const directories=ref<DirectorySource[]>([]);
const sourceId=ref("");
const sourceForm=reactive({name:"",rootPath:"",enabled:true});
const sourceDirty=computed(() => {
  const saved=directories.value.find(item=>item.id===sourceId.value);
  return !saved || saved.name!==sourceForm.name || saved.rootPath!==sourceForm.rootPath || saved.enabled!==sourceForm.enabled;
});
const directoryEntries=ref<DirectoryEntry[]>([]);
const selectedPaths=ref<string[]>([]);
const scanRevision=ref<number | null>(null);
const importProgress=ref("");
async function loadDirectories() {
  const code=selectedLibrary.value;
  if(!code) return;
  try {
    const rows=await request<DirectorySource[]>(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources`);
    if(code===selectedLibrary.value) directories.value=rows;
  } catch(e) { message.value=e instanceof Error ? e.message : "读取目录来源失败"; }
}
function selectDirectory() {
  const source=directories.value.find(item=>item.id===sourceId.value);
  Object.assign(sourceForm,source ? {name:source.name,rootPath:source.rootPath,enabled:source.enabled} : {name:"",rootPath:"",enabled:true});
  directoryEntries.value=[]; selectedPaths.value=[]; scanRevision.value=null; importProgress.value="";
}
async function saveDirectory() {
  const code=selectedLibrary.value;
  if(!code || busy.value) return;
  busy.value=true; message.value="";
  try {
    if(sourceId.value) await request(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources/${encodeURIComponent(sourceId.value)}`,{method:"PUT",body:{...sourceForm}});
    else {
      const created=await request<{id:string}>(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources`,{method:"POST",body:{...sourceForm}});
      sourceId.value=created.id;
    }
    await loadDirectories(); directoryEntries.value=[]; selectedPaths.value=[]; scanRevision.value=null; message.value="目录来源已保存，请扫描确认";
  } catch(e) { message.value=e instanceof Error ? e.message : "保存目录来源失败"; }
  finally { busy.value=false; }
}
async function scanDirectory() {
  const source=directories.value.find(item=>item.id===sourceId.value);
  if(!source || busy.value || sourceDirty.value) return;
  busy.value=true; message.value=""; directoryEntries.value=[]; selectedPaths.value=[]; scanRevision.value=null;
  try {
    const result=await request<{entries:DirectoryEntry[]}>(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/sources/${encodeURIComponent(sourceId.value)}/scan`,{method:"POST",body:{revision:source.revision}});
    directoryEntries.value=result.entries;
    scanRevision.value=source.revision;
    selectedPaths.value=result.entries.filter(entry=>entry.state==='new' && entry.supported && entry.sizeBytes>0).map(entry=>entry.relativePath);
    message.value=`扫描到 ${result.entries.length} 个文件，请确认导入范围`;
  } catch(e) { message.value=e instanceof Error ? e.message : "目录扫描失败，请检查知识库服务所在节点的路径"; }
  finally { busy.value=false; }
}
async function importDirectory() {
  if(!sourceId.value || !selectedPaths.value.length || busy.value || sourceDirty.value || scanRevision.value===null) return;
  const code=selectedLibrary.value, source=sourceId.value, paths=[...selectedPaths.value], revision=scanRevision.value;
  let imported=0; busy.value=true; message.value="";
  try {
    for(const relativePath of paths) {
      importProgress.value=`正在导入 ${imported+1} / ${paths.length}：${relativePath}`;
      const doc=await request<DocumentItem>(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources/${encodeURIComponent(source)}/import`,{method:"POST",body:{relativePath,revision}});
      const entry=directoryEntries.value.find(item=>item.relativePath===relativePath);
      if(entry) { entry.state='imported'; entry.documentId=doc.id; }
      imported++;
      selectedPaths.value=selectedPaths.value.filter(path=>path!==relativePath);
    }
    message.value=`已导入 ${imported} 个文件，后续处理状态请查看资料列表`;
  } catch(e) { message.value=`已导入 ${imported} 个文件，后续导入中断：${e instanceof Error ? e.message : "导入失败"}`; }
  finally { busy.value=false; importProgress.value=""; await refreshDocuments(); }
}
function directoryState(state: string) {
  return ({new:"未导入",observed:"已导入，大小和时间未检测到变化（未校验内容）",changed:"可能变化",missing:"来源缺失，已存资料保留",pending:"新版本待处理",imported:"已导入，请重新扫描"} as Record<string,string>)[state] ?? state;
}
async function replaceDirectoryFile(entry: DirectoryEntry) {
  if(busy.value || sourceDirty.value || scanRevision.value===null || !entry.documentId || !sourceId.value) return;
  busy.value=true; message.value="";
  try {
    const result=await request<{document:DocumentItem}>(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/sources/${encodeURIComponent(sourceId.value)}/replace`,
      {method:"POST",body:{relativePath:entry.relativePath,revision:scanRevision.value,documentId:entry.documentId}});
    entry.state='pending'; detailId.value=result.document.id; await refreshDocuments();
    message.value=result.document.versionState === "active" ? "已切换到新版本" : "新版本已保存，处理完成后切换";
  } catch(e) { message.value=e instanceof Error ? e.message : "目录文件替换失败"; }
  finally { busy.value=false; }
}
async function refreshDocuments() {
  const code=selectedLibrary.value;
  if (!code) return;
  try {
    const [result,tasks]=await Promise.all([
      request<DocumentItem[]>(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents`),
      request<DocumentTask[]>(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents/tasks`),
    ]);
    if (code===selectedLibrary.value) { documents.value=result; documentTasks.value=tasks; }
  } catch(e) { message.value=e instanceof Error ? e.message : "读取资料失败"; }
}
async function loadDocuments() {
  documents.value=[]; documentTasks.value=[]; selectedFiles.value=[]; detailId.value=null; directories.value=[]; sourceId.value=""; selectDirectory();
  if (fileInput.value) fileInput.value.value="";
  await Promise.all([refreshDocuments(),loadDirectories()]);
}
async function downloadDocument(doc: DocumentItem) {
  try {
    await downloadFile(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/documents/${encodeURIComponent(doc.id)}/content`,doc.fileName);
  } catch(e) {
    if (!(e instanceof DOMException && e.name === "AbortError")) message.value=e instanceof Error ? e.message : "下载失败";
  }
}
async function deleteDocument(doc: DocumentItem) {
  const wholeDocument=doc.versionState === "active";
  const description=wholeDocument ? `“${doc.fileName}”及其所有版本、索引和原文件` : `“${doc.fileName}”的版本 ${doc.versionNo} 及其索引和原文件`;
  if (deletingId.value || (doc.deletionState === "active" && !window.confirm(`确定删除${description}？`))) return;
  const code=selectedLibrary.value;
  deletingId.value=doc.id; message.value="";
  try {
    await request(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents/${encodeURIComponent(doc.id)}${wholeDocument ? '' : '/version'}`,{method:"DELETE"});
    message.value="已提交删除，完成后资料将从列表移除";
  } catch(e) { message.value=e instanceof Error ? e.message : "删除未完成，请查看状态后重试"; }
  finally { deletingId.value=null; await refreshDocuments(); }
}
async function replaceDocument(doc: DocumentItem) {
  if (!replacementFile.value || busy.value) return;
  const code=selectedLibrary.value;
  const data=new FormData(); data.append("file",replacementFile.value);
  busy.value=true; message.value="";
  try {
    const result=await request<{document: DocumentItem}>(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents/${encodeURIComponent(doc.id)}/replace`,{method:"POST",body:data});
    replacementFile.value=null; await refreshDocuments(); detailId.value=result.document.id;
    message.value=result.document.versionState === "active" ? "已切换到新版本" : "新版本已保存，处理完成后切换";
  } catch(e) { message.value=e instanceof Error ? e.message : "替换失败"; }
  finally { busy.value=false; }
}
async function activateVersion(doc: DocumentItem) {
  try {
    const result=await request<{activated: boolean}>(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/documents/${encodeURIComponent(doc.id)}/activate-version`,{method:"POST"});
    await refreshDocuments(); message.value=result.activated ? "新版本已切换" : "新版本尚未就绪或已切换，请查看状态";
  } catch(e) { message.value=e instanceof Error ? e.message : "版本切换检查失败"; }
}
async function reprocessDocument(doc: DocumentItem,kind: string) {
  if(processingId.value) return;
  const code=selectedLibrary.value; processingId.value=doc.id; message.value="";
  try {
    await request(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents/${encodeURIComponent(doc.id)}/reprocess`,{method:"POST",body:{kind}});
    message.value="已提交重新处理，后续状态请查看资料列表";
  } catch(e) { message.value=e instanceof Error ? e.message : "重新处理未完成，请查看状态后重试"; }
  finally { processingId.value=null; await refreshDocuments(); }
}
async function retryDocument(id: string) {
  try {
    await request(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/documents/${encodeURIComponent(id)}/retry`,{method:"POST"});
    await refreshDocuments(); message.value="已提交重试";
  } catch(e) { message.value=e instanceof Error ? e.message : "重试失败"; }
}
async function retryDocumentIndex(id: string) {
  try {
    await request(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/documents/${encodeURIComponent(id)}/retry-document-index`,{method:"POST"});
    await refreshDocuments(); message.value="已提交文档索引重试";
  } catch(e) { message.value=e instanceof Error ? e.message : "重试失败"; }
}
async function retryRelationIndex(id: string) {
  try {
    await request(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/documents/${encodeURIComponent(id)}/retry-relation-index`,{method:"POST"});
    await refreshDocuments(); message.value="已提交关系索引重试";
  } catch(e) { message.value=e instanceof Error ? e.message : "重试失败"; }
}
async function uploadDocument() {
  if (!selectedFiles.value.length || !selectedLibrary.value) return;
  const code=selectedLibrary.value; const files=selectedFiles.value; let uploaded=0;
  busy.value=true; message.value="";
  try {
    for (const file of files) {
      const data=new FormData(); data.append("file",file);
      await request(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents`,{method:"POST",body:data});
      uploaded++;
    }
    if (fileInput.value) fileInput.value.value="";
    selectedFiles.value=[]; await refreshDocuments(); message.value=`已保存 ${uploaded} 个文件，处理状态请查看列表`;
  } catch(e) {
    if (fileInput.value) fileInput.value.value="";
    selectedFiles.value=[]; await refreshDocuments();
    message.value=`已保存 ${uploaded} 个文件，后续文件上传失败，请重新选择未上传的文件：${e instanceof Error ? e.message : "上传失败"}`;
  }
  finally { busy.value=false; }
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

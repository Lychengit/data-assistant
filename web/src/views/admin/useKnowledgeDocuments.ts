import { computed, ref, watch, type Ref } from "vue";
import { request } from "@/api/http";
import { downloadFile } from "@/lib/download";
import { auth } from "@/stores/auth";

export interface Library {
  code: string;
  name: string;
  description: string;
  enabled: boolean;
  relationEnabled: boolean;
  documentEnabled: boolean;
  roles: string[];
  revision?: number;
  lifecycle?: string;
  documents?: number;
  versions?: number;
  directories?: number;
  failed?: number;
  processing?: number;
}

export interface DocumentActions {
  download: boolean;
  replace: boolean;
  retryParse: boolean;
  retryRelation: boolean;
  retryDocument: boolean;
  reprocess: boolean;
  rebuildRelation: boolean;
  rebuildDocument: boolean;
  resumeReprocess: boolean;
  activate: boolean;
  delete: boolean;
  recheckCleanup: boolean;
}

export interface DocumentItem {
  actions?: DocumentActions;
  id: string;
  fileName: string;
  sizeBytes: number;
  status: string;
  failureReason: string | null;
  relationStatus: string;
  relationFailureReason: string | null;
  documentIndexStatus: string;
  documentIndexFailureReason: string | null;
  relationSearchable?: boolean;
  documentSearchable?: boolean;
  deletionState: string;
  deletionFailureReason: string | null;
  documentGroupId: string;
  versionNo: number;
  versionState: string;
  reprocessState: string;
  reprocessKind: string | null;
  reprocessFailureReason: string | null;
  historicalIndexCleanupState: string;
  historicalIndexCleanupError: string | null;
  directorySourceId: string | null;
  directoryRootPath: string | null;
  directoryRelativePath: string | null;
  createdAt: string;
}

export interface KnowledgePageState {
  selectedLibrary: Readonly<Ref<string>>;
  busy: Ref<boolean>;
  message: Ref<string>;
}

export function useKnowledgeDocuments(
  { selectedLibrary, busy, message }: KnowledgePageState,
  library: Readonly<Ref<Library | undefined>>,
) {
  const documents = ref<DocumentItem[]>([]);
  const documentLoadFailed = ref(false);
  interface DocumentTask { id?: number; document_id: string; kind: string; state: string; error_message?: string;
    cleanup_step?: string; execution_id?: string; cleanup_observation?: string; cleanup_checked_at?: string }
  const documentTasks = ref<DocumentTask[]>([]);
  function cleanupTask(doc: DocumentItem) {
    return documentTasks.value.find(task => task.document_id === doc.id && task.state === 'reconcile'
      && !!task.cleanup_step && !!task.execution_id && (task.kind === 'delete_document' || task.kind === 'reprocess_document'));
  }
  async function recheckCleanup(doc: DocumentItem) {
    const task = cleanupTask(doc);
    if (!task?.id || !task.execution_id || busy.value) return;
    busy.value = true;
    try {
      const result = await request<{status: string; message: string}>(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/documents/${encodeURIComponent(doc.id)}/recheck-cleanup`, {
        method: 'POST', body: {taskId: task.id, executionId: task.execution_id}
      });
      message.value = result.message;
    } catch (e) { message.value = e instanceof Error ? e.message : '核实请求暂未取得结果，请刷新任务'; }
    finally { busy.value = false; await refreshDocuments(); }
  }
  // 优先展示结果待核实，再展示正在执行与排队状态，避免把失联显示成普通失败。
  function taskLabel(doc: DocumentItem) {
    const tasks=documentTasks.value.filter(task=>task.document_id===doc.id);
    const task=tasks.find(task=>task.state==='reconcile') ?? tasks.find(task=>task.state==='running') ?? tasks[0];
    if(!task) return '';
    const action=task.kind==='delete_document' ? '删除' : task.kind==='reprocess_document' ? '重建' : '处理';
    if(task.state==='reconcile') {
      const part = ({relation:"LightRAG 关系索引",document:"PageIndex 文档索引",files:"原文或解析产物"} as Record<string,string>)[task.cleanup_step ?? ""];
      return part ? `${action}结果待核实 · ${part}${task.error_message ? ' · ' + task.error_message : ''}` : `${action}结果待核实`;
    }
    return task.state==='running' ? `${action}中` : `等待${action}`;
  }
  // 版本替换期间共用资料组状态，页面据此控制按钮，最终仍由后端复核。
  function groupBusy(doc: DocumentItem) {
    return documents.value.some(item=>item.documentGroupId===doc.documentGroupId
      && (!!taskLabel(item) || item.reprocessState==='preparing'));
  }
  const documentQuery = ref("");
  const documentFilter = ref("all");
  const includeHistorical = ref(false);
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
  function searchableWith(doc: DocumentItem) {
    if (doc.relationSearchable !== undefined && doc.documentSearchable !== undefined) {
      return [doc.relationSearchable ? '关系检索' : '', doc.documentSearchable ? '文档检索' : ''].filter(Boolean);
    }
    const config = library.value;
    if (!config?.enabled || doc.versionState !== 'active' || doc.deletionState !== 'active' || doc.reprocessState !== 'idle') return [];
    return [config.relationEnabled && doc.relationStatus === 'indexed' ? '关系检索' : '',
      config.documentEnabled && doc.documentIndexStatus === 'indexed' ? '文档检索' : ''].filter(Boolean);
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
      if (!includeHistorical.value && doc.versionState === "historical") return false;
      const hasFailure = doc.status === "failed" || doc.relationStatus === "failed" || doc.documentIndexStatus === "failed" || doc.deletionState === "failed" || doc.reprocessState === "failed";
      const hasIndex = searchableWith(doc).length > 0;
      return documentFilter.value === "all"
        || (documentFilter.value === "failed" && hasFailure)
        || (documentFilter.value === "processing" && !!taskLabel(doc))
        || (documentFilter.value === "indexed" && hasIndex)
        || (documentFilter.value === "unindexed" && !hasIndex);
    });
  });
  const selectedFiles = ref<File[]>([]);
  const uploadOperations = new Map<string, string>();
  function sendFile(file: File, libraryCode: string, target?: string) {
    // 保留未收到确认的上传编号。重新选中原文件时，服务端仍会核对实际文件内容。
    const scope = `assistant.knowledge.upload:${JSON.stringify([auth.userId, libraryCode, target ?? '', file.name, file.size, file.lastModified])}`;
    let operation = uploadOperations.get(scope);
    try { operation ??= sessionStorage.getItem(scope) ?? undefined; } catch { /* 当前页面内仍能继续上传。 */ }
    if (!operation) {
      const bytes = window.crypto.getRandomValues(new Uint8Array(16));
      bytes[6] = (bytes[6] & 0x0f) | 0x40;
      bytes[8] = (bytes[8] & 0x3f) | 0x80;
      const hex = [...bytes].map(byte => byte.toString(16).padStart(2, "0")).join("");
      operation = [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join("-");
      uploadOperations.set(scope, operation);
      try { sessionStorage.setItem(scope, operation); } catch { /* 当前页面内仍能继续上传。 */ }
    }
    const data = new FormData();
    data.append("file", file);
    data.append("operationId", operation);
    return { data, confirmed: () => {
      uploadOperations.delete(scope);
      try { if (sessionStorage.getItem(scope) === operation) sessionStorage.removeItem(scope); } catch { /* 已更新页面内状态。 */ }
    } };
  }
  const fileInput = ref<HTMLInputElement | null>(null);
  const uploadProgress = ref("");

  // 并行加载资料状态和后台任务。这两份结果只应用到发请求时所选知识库。
  async function refreshDocuments() {
    const code=selectedLibrary.value;
    if (!code) return;
    try {
      const [result,tasks]=await Promise.all([
        request<DocumentItem[]>(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents`),
        request<DocumentTask[]>(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents/tasks`),
      ]);
      if (code===selectedLibrary.value) {
        documents.value=result;
        documentTasks.value=tasks;
        documentLoadFailed.value=false;
      }
    } catch(e) {
      if (code===selectedLibrary.value) {
        documentLoadFailed.value=true;
        message.value=e instanceof Error ? e.message : "读取资料失败";
      }
    }
  }

  function resetDocuments() {
    documents.value = [];
    documentLoadFailed.value = false;
    documentTasks.value = [];
    selectedFiles.value = [];
    detailId.value = null;
    if (fileInput.value) fileInput.value.value = "";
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
    const archiveOnly = supportsIndex(doc.fileName) && !supportsIndex(replacementFile.value.name);
    if (archiveOnly && !window.confirm("这个格式只保存原件。切换后旧版本的索引将清理，是否继续？")) return;
    const code=selectedLibrary.value;
    const {data, confirmed}=sendFile(replacementFile.value, code, doc.id);
    if (archiveOnly) data.append("acceptArchiveOnly", "true");
    busy.value=true; message.value="";
    try {
      const result=await request<{document: DocumentItem}>(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents/${encodeURIComponent(doc.id)}/replace`,{method:"POST",body:data});
      confirmed();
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
    if (busy.value || !selectedFiles.value.length || !selectedLibrary.value) return;
    const code = selectedLibrary.value;
    const files = [...selectedFiles.value];
    let uploaded = 0;
    busy.value=true; message.value="";
    try {
      for (const file of files) {
        uploadProgress.value = `正在上传 ${uploaded + 1}/${files.length} · ${file.name}`;
        const {data, confirmed}=sendFile(file, code);
        await request(`/v1/admin/knowledge/${encodeURIComponent(code)}/documents`,{method:"POST",body:data});
        confirmed();
        uploaded++;
      }
      if (fileInput.value) fileInput.value.value="";
      selectedFiles.value=[]; await refreshDocuments(); message.value=`已保存 ${uploaded} 个文件，处理状态请查看列表`;
    } catch(e) {
      if (fileInput.value) fileInput.value.value="";
      if (code !== selectedLibrary.value) return;
      selectedFiles.value=files.slice(uploaded); await refreshDocuments();
      message.value=`已确认保存 ${uploaded} 个文件。剩余 ${selectedFiles.value.length} 个可继续。刷新页面后可在同一标签页重新选择原文件核对登记。${e instanceof Error ? e.message : "上传失败"}`;
    }
    finally { busy.value=false; uploadProgress.value = ""; }
  }

  return {
    documentQuery, documentFilter, includeHistorical, documentLoadFailed, detailId, deletingId, processingId, replacementFile,
    selectedDocument, visibleDocuments, selectedFiles, fileInput, uploadProgress,
    documents, documentTasks, taskLabel, groupBusy, parseLabel, indexLabel, supportsIndex, searchableWith, documentNote, cleanupTask, recheckCleanup,
    refreshDocuments, resetDocuments, downloadDocument, deleteDocument, replaceDocument,
    activateVersion, reprocessDocument, retryDocument, retryDocumentIndex, retryRelationIndex, uploadDocument,
  };
}

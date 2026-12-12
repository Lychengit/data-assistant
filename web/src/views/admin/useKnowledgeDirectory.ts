import { computed, reactive, ref } from "vue";
import { request } from "@/api/http";
import type { DocumentItem, KnowledgePageState } from "./useKnowledgeDocuments";

interface DirectorySource { id: string; name: string; rootPath: string; enabled: boolean; revision: number; removed: boolean }
interface DirectoryEntry { relativePath: string; sizeBytes: number; modifiedMillis: number; supported: boolean; state: string; documentId: string | null }

export function useKnowledgeDirectory(
  { selectedLibrary, busy, message }: KnowledgePageState,
  { refreshDocuments, openDocument }: {
    refreshDocuments: () => Promise<void>;
    openDocument: (documentId: string) => void;
  },
) {
  const directories=ref<DirectorySource[]>([]);
  const sourceId=ref("");
  const sourceForm=reactive({name:"",rootPath:"",enabled:true});
  const sourceRemoved = computed(() => directories.value.find(item => item.id === sourceId.value)?.removed ?? false);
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
      const rows=await request<DirectorySource[]>(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources?includeRemoved=true`);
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
    if(!code || busy.value || sourceRemoved.value) return;
    busy.value=true; message.value="";
    try {
      if(sourceId.value) await request(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources/${encodeURIComponent(sourceId.value)}`,
        {method:"PUT",body:{...sourceForm,revision:directories.value.find(item=>item.id===sourceId.value)?.revision}});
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
    if(!source || source.removed || busy.value || sourceDirty.value) return;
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
        const entry=directoryEntries.value.find(item=>item.relativePath===relativePath);
        if (!entry) throw new Error("查不到扫描结果，请重新扫描");
        const doc=await request<DocumentItem>(`/v1/admin/knowledge/${encodeURIComponent(code)}/sources/${encodeURIComponent(source)}/import`,
          {method:"POST",body:{relativePath,revision,sizeBytes:entry.sizeBytes,modifiedMillis:entry.modifiedMillis}});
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
        {method:"POST",body:{relativePath:entry.relativePath,revision:scanRevision.value,documentId:entry.documentId,
          sizeBytes:entry.sizeBytes,modifiedMillis:entry.modifiedMillis}});
      entry.state='pending'; openDocument(result.document.id); await refreshDocuments();
      message.value=result.document.versionState === "active" ? "已切换到新版本" : "新版本已保存，处理完成后切换";
    } catch(e) { message.value=e instanceof Error ? e.message : "目录文件替换失败"; }
    finally { busy.value=false; }
  }

  function resetDirectories() {
    directories.value = [];
    sourceId.value = "";
    selectDirectory();
  }

  async function removeDirectory() {
    const source = directories.value.find(item => item.id === sourceId.value);
    if (!source || busy.value || !window.confirm(`移除目录来源「${source.name}」？已入库资料和目录中的原文件会保留。`)) return;
    busy.value = true;
    try {
      await request(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/sources/${encodeURIComponent(source.id)}?revision=${source.revision}`, { method: "DELETE" });
      sourceId.value = "";
      selectDirectory();
      await loadDirectories();
      message.value = "目录来源已移除。";
    } catch (e) { message.value = e instanceof Error ? e.message : "移除目录来源失败"; }
    finally { busy.value = false; }
  }

  async function restoreDirectory() {
    const source = directories.value.find(item => item.id === sourceId.value);
    if (!source?.removed || busy.value) return;
    busy.value = true;
    try {
      await request(`/v1/admin/knowledge/${encodeURIComponent(selectedLibrary.value)}/sources/${encodeURIComponent(source.id)}/restore`, { method: "POST", body: { revision: source.revision } });
      await loadDirectories();
      selectDirectory();
      message.value = "目录来源已恢复。核对路径后可以启用。";
    } catch (e) { message.value = e instanceof Error ? e.message : "恢复目录来源失败"; }
    finally { busy.value = false; }
  }

  return {
    directories, sourceId, sourceForm, sourceDirty, sourceRemoved, directoryEntries, selectedPaths, scanRevision, importProgress,
    loadDirectories, resetDirectories, selectDirectory, saveDirectory, scanDirectory, importDirectory,
    directoryState, replaceDirectoryFile, removeDirectory, restoreDirectory,
  };
}

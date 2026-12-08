<script setup lang="ts">
import { onMounted, ref } from "vue";
import { useRoute } from "vue-router";
import { request } from "@/api/http";
import { downloadFile } from "@/lib/download";

interface SourceInfo { documentId: string; fileName: string; sizeBytes: number }
const route=useRoute();
const source=ref<SourceInfo | null>(null);
const error=ref("");
const busy=ref(false);
const path=`/v1/knowledge/sources/${encodeURIComponent(String(route.params.id))}`;
onMounted(async () => {
  try { source.value=await request<SourceInfo>(path); }
  catch (e) { error.value=e instanceof Error ? e.message : "无法访问原文件"; }
});
async function download() {
  if(!source.value) return;
  busy.value=true;error.value="";
  try {
    await downloadFile(`${path}/content`,source.value.fileName);
  } catch(e) {
    if(!(e instanceof DOMException && e.name==="AbortError")) error.value=e instanceof Error ? e.message : "下载失败";
  } finally { busy.value=false; }
}
</script>
<template>
  <section class="card">
    <h1>原文件</h1>
    <p v-if="error">{{ error }}</p>
    <template v-if="source">
      <p>{{ source.fileName }}</p><p class="muted">{{ source.sizeBytes }} 字节</p>
      <button :disabled="busy" @click="download">{{ busy ? "正在下载…" : "下载原文件" }}</button>
    </template>
  </section>
</template>

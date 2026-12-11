<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import { useRoute } from "vue-router";
import { request, requestBlob } from "@/api/http";
import { downloadFile } from "@/lib/download";

interface SourceInfo { documentId: string; fileName: string; sizeBytes: number }
const route=useRoute();
const source=ref<SourceInfo | null>(null);
const error=ref("");
const busy=ref(false);
const loading=ref(true);
const previewing=ref(false);
const previewUrl=ref("");
let disposed = false;
const path=`/v1/knowledge/sources/${encodeURIComponent(String(route.params.id))}`;
async function load() {
  loading.value = true;
  error.value = "";
  try { source.value=await request<SourceInfo>(path); }
  catch (e) { error.value=e instanceof Error ? e.message : "无法访问原文件"; }
  finally { loading.value = false; }
}
onMounted(load);
onBeforeUnmount(() => { disposed = true; if (previewUrl.value) URL.revokeObjectURL(previewUrl.value); });

async function previewPdf() {
  if (previewing.value || previewUrl.value) return;
  previewing.value = true;
  error.value = "";
  try {
    const blob = await requestBlob(`${path}/content`);
    if (await blob.slice(0, 5).text() !== "%PDF-") throw new Error("文件无法作为 PDF 预览，请下载查看。");
    if (!disposed) previewUrl.value = URL.createObjectURL(blob.slice(0, blob.size, "application/pdf"));
  } catch (e) { error.value = e instanceof Error ? e.message : "预览失败，请下载查看"; }
  finally { previewing.value = false; }
}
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
  <section class="card source-page">
    <RouterLink :to="{ name: 'chat', query: { session: route.query.session, turn: route.query.turn } }">返回聊天</RouterLink>
    <h1>{{ source?.fileName ?? '原文件' }}</h1>
    <p v-if="loading" role="status">正在读取出处…</p>
    <p v-if="error" class="banner error" role="alert">{{ error }} <button v-if="!source" type="button" @click="load">重试</button></p>
    <template v-if="source">
      <p class="muted">{{ source.sizeBytes.toLocaleString('zh-CN') }} 字节</p>
      <div class="row">
        <button :disabled="busy" @click="download">{{ busy ? "正在下载…" : "下载原文件" }}</button>
        <button v-if="/\.pdf$/i.test(source.fileName) && !previewUrl" :disabled="previewing" @click="previewPdf">{{ previewing ? '正在读取 PDF…' : '预览 PDF' }}</button>
      </div>
      <iframe v-if="previewUrl" title="PDF 原文件" :src="previewUrl" />
    </template>
  </section>
</template>

<style scoped>
.source-page { width: min(980px, calc(100% - 32px)); margin: 24px auto; }
.source-page h1 { overflow-wrap: anywhere; }
.source-page iframe { width: 100%; height: 70vh; border: 1px solid var(--line); margin-top: 16px; }
</style>

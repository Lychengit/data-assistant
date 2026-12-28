<script setup lang="ts">
import { computed, ref } from "vue";
import { Activity, ChartNoAxesCombined, Check, ChevronDown, CircleHelp, Clock3, Copy, Download, ExternalLink, FileText, LibraryBig, ShieldAlert, Sparkles, TriangleAlert } from "lucide-vue-next";
import { downloadReportFile, reportFile } from "@/api/agent";
import AdminDialog from "@/views/admin/AdminDialog.vue";
import MessageTime from "@/components/MessageTime.vue";
import { renderChatMarkdown, webLink } from "@/lib/chatMarkdown";
import type { Card, Turn } from "@/lib/turn";

/**
 * 一轮对话的渲染（§12.2 事件表 → 界面）：
 * 步骤卡 / 技能卡 / 工具卡 / 沙箱进度 / 文件卡 / 确认按钮 / 澄清选项 / 流式文本 / 最终答案。
 *
 * 「需要用户做选择」按 §12.1 的硬要求画在**对话气泡内**，不用弹窗。
 * 弹窗会藏掉上下文，用户在不知道前因的情况下点确认才是真的危险。
 */
const props = defineProps<{ turn: Turn; sessionId: string | null; showReasoning: boolean; confirmPending: boolean; skillsAvailable: boolean }>();
const emit = defineEmits<{ confirm: [confirmId: string, approved: boolean]; useCandidate: [text: string]; saveSkill: [] }>();

const downloading = ref(false);
const downloadError = ref("");
const reportPreview = ref("");
const previewing = ref(false);
const copyState = ref<"idle" | "copied" | "failed">("idle");

async function downloadReport(report: Turn["reports"][number]): Promise<void> {
  if (!report || downloading.value) return;
  downloading.value = true;
  downloadError.value = "";
  try {
    await downloadReportFile(report.id, report.filename);
  } catch (error) {
    downloadError.value = error instanceof Error ? error.message : "报告暂时无法下载";
  } finally {
    downloading.value = false;
  }
}

async function previewReport(): Promise<void> {
  const report = props.turn.reports[0];
  if (!report || previewing.value) return;
  previewing.value = true;
  downloadError.value = "";
  try {
    const file = await reportFile(report.id);
    // 字符串在 template 内解析，不加载资源。预览保留静态排版，外部资源和主动行为由隔离策略拦截。
    const fragment = document.createElement("template");
    fragment.innerHTML = await file.text();
    fragment.content.querySelectorAll("meta, base, link, script, iframe, object, embed, form, template, foreignObject, animate, set, animateMotion, animateTransform").forEach(node => node.remove());
    fragment.content.querySelectorAll("a, area").forEach(node => {
      node.removeAttribute("href");
      node.removeAttributeNS("http://www.w3.org/1999/xlink", "href");
      node.removeAttribute("ping");
    });
    reportPreview.value = `<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'">${fragment.innerHTML}`;
  } catch (e) { downloadError.value = e instanceof Error ? e.message : "报告暂时无法预览"; }
  finally { previewing.value = false; }
}

const sources = computed(() => {
  const raw = props.turn.final?.["sources"] ?? props.turn.final?.["sourcesLabel"];
  if (!raw) {
    return [];
  }
  return (Array.isArray(raw) ? raw : [raw]).map((item) => {
    if (typeof item === "string") return { label: item, url: webLink(item) };
    const url = webLink(item?.sourceUrl ?? item?.url ?? item?.link);
    return { label: String(item?.fileName ?? item?.name ?? item?.title ?? (url || JSON.stringify(item))), url };
  });
});

const expressions = computed<string[]>(() => {
  const raw = props.turn.final?.["expressions"] ?? props.turn.final?.["formula"];
  if (!raw) {
    return [];
  }
  return Array.isArray(raw) ? raw.map(String) : [String(raw)];
});

const figures = computed<{ name: string; url: string }[]>(() => {
  const raw = props.turn.final?.["figures"];
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .map((item: any) => ({ name: String(item?.name ?? "图表"), url: webLink(item?.url ?? item?.link) }))
    .filter((item) => item.url !== "");
});

const answerText = computed<string>(() => {
  const finalAnswer = props.turn.final?.["answer"];
  return finalAnswer ? String(finalAnswer) : props.turn.answer;
});
// 等回复稳定后再排版 Markdown，流式正文不会因半截表格或代码块不断重排。
const answerHtml = computed(() => props.turn.status === "running" ? "" : renderChatMarkdown(answerText.value));
const steps = computed(() => props.turn.cards.filter((card) => card.title !== "文件" || !artifactLink(card)));
const attachments = computed(() => props.turn.cards.filter((card) => card.title === "文件" && artifactLink(card)));

function artifactLink(card: Card): string {
  return webLink(card.payload.link ?? card.payload.url ?? card.payload.downloadUrl);
}

async function copyAnswer(): Promise<void> {
  try {
    if (navigator.clipboard) {
      await navigator.clipboard.writeText(answerText.value);
    } else {
      const field = document.createElement("textarea");
      field.value = answerText.value;
      field.style.cssText = "position:fixed;inset:0;opacity:0;pointer-events:none";
      const focused = document.activeElement as HTMLElement | null;
      document.body.append(field);
      field.select();
      try {
        if (!document.execCommand("copy")) throw new Error("复制失败");
      } finally {
        field.remove();
        focused?.focus();
      }
    }
    copyState.value = "copied";
  } catch {
    copyState.value = "failed";
  }
}
</script>

<template>
  <article class="turn">
    <div v-if="!turn.scheduledLabel && turn.question" class="question">
      <span class="sr-only">你</span><div>{{ turn.question }}</div>
      <MessageTime v-if="turn.questionAtMs" class="question-time" :at-ms="turn.questionAtMs" label="发送" />
    </div>

    <div class="reply">
      <div class="reply-avatar" aria-hidden="true"><ChartNoAxesCombined :size="17" :stroke-width="2" /></div>
      <div class="reply-content">
        <div class="reply-title"><strong>数据助手</strong>
          <span v-if="turn.scheduledLabel" class="scheduled"><Clock3 :size="13" /> {{ turn.scheduledLabel }}</span>
          <MessageTime v-if="turn.scheduledPublishedAtMs" class="scheduled-published-time" :at-ms="turn.scheduledPublishedAtMs"
            :time-zone="turn.scheduledTimeZone" label="发布" always-visible />
          <MessageTime v-else-if="!turn.scheduledLabel && answerText && turn.replyAtMs"
            :at-ms="turn.replyAtMs" label="回复" />
        </div>

        <div v-if="turn.status === 'running' && !answerText && !turn.confirm" class="working" role="status">
          <span class="pulse"></span>{{ turn.statusHint || "正在准备回复…" }}
        </div>

        <div v-if="answerText && turn.status === 'running'" class="answer streaming">{{ answerText }}</div>
        <div v-else-if="answerText" class="answer markdown" v-html="answerHtml"></div>

        <div v-if="turn.clarify" class="decision">
          <div class="decision-title"><CircleHelp :size="16" /><strong>请补充信息</strong></div>
          <div v-if="turn.clarify.missingSlots?.length">{{ turn.clarify.missingSlots.join("、") }}</div>
          <ul v-if="turn.clarify.candidates?.length" class="candidates">
            <li v-for="(candidate, index) in turn.clarify.candidates" :key="index">
              <button v-if="typeof candidate === 'string'" type="button" @click="emit('useCandidate', candidate)">{{ candidate }}</button>
              <code v-else>{{ JSON.stringify(candidate) }}</code>
            </li>
          </ul>
        </div>

        <div v-if="turn.confirm" class="decision">
          <div class="decision-title"><ShieldAlert :size="17" /><strong>操作需要确认</strong></div>
          <div>{{ turn.confirm.summary || turn.confirm.action || "该操作将在你确认后执行。" }}</div>
          <div class="decision-actions">
            <button type="button" class="approve" :disabled="confirmPending || !turn.confirm.confirmId"
              @click="emit('confirm', turn.confirm.confirmId, true)">{{ confirmPending ? "正在提交…" : "确认执行" }}</button>
            <button type="button" :disabled="confirmPending || !turn.confirm.confirmId"
              @click="emit('confirm', turn.confirm.confirmId, false)">取消</button>
          </div>
        </div>

        <div v-if="turn.reports.length || attachments.length" class="files">
          <button v-for="report in turn.reports" :key="report.id" type="button" class="file" :disabled="downloading"
            :aria-label="`下载 ${report.filename}`" @click="downloadReport(report)">
            <FileText :size="19" /><span>{{ report.filename }}</span><Download :size="16" />
          </button>
          <button v-if="turn.reports[0] && /\.html?$/i.test(turn.reports[0].filename)" type="button" :disabled="previewing" @click="previewReport">{{ previewing ? '正在加载预览…' : '预览报告' }}</button>
          <AdminDialog :open="!!reportPreview" :title="turn.reports[0]?.filename ?? '报告预览'" wide @close="reportPreview = ''">
            <iframe title="报告内容" sandbox="" referrerpolicy="no-referrer" :srcdoc="reportPreview" style="width: 100%; height: 62vh; border: 0" />
          </AdminDialog>
          <a v-for="card in attachments" :key="card.key" class="file" :href="artifactLink(card)" target="_blank" rel="noopener noreferrer">
            <FileText :size="19" /><span>{{ card.payload.name || "打开文件" }}</span><ExternalLink :size="15" />
          </a>
          <p v-if="downloadError" class="hint error-text" role="alert">{{ downloadError }}</p>
        </div>
        <div v-if="turn.fileFailures.length" class="turn-error" role="alert">
          <TriangleAlert :size="16" />
          <span v-for="item in turn.fileFailures" :key="item.name">{{ item.name }}：{{ item.message }}</span>
        </div>

        <div v-if="turn.knowledgeSources?.length || sources.length" class="references">
          <div class="section-label"><LibraryBig :size="14" /> {{ turn.knowledgeSources?.length ? "检索来源" : "数据来源" }}</div>
          <div class="reference-list">
            <RouterLink v-for="source in turn.knowledgeSources ?? []" :key="source.url" class="reference" :to="{ path: source.url, query: { session: sessionId ?? undefined, turn: turn.id } }">
              <FileText :size="14" /><span>{{ source.name }}</span><ExternalLink :size="12" />
            </RouterLink>
            <template v-for="(source, index) in sources" :key="index">
              <a v-if="source.url" class="reference" :href="source.url" target="_blank" rel="noopener noreferrer"><span>{{ source.label }}</span><ExternalLink :size="12" /></a>
              <span v-else class="reference source-label"><span>{{ source.label }}</span></span>
            </template>
          </div>
        </div>

        <details v-if="expressions.length" class="trace">
          <summary>计算过程 <ChevronDown :size="14" /></summary>
          <div class="trace-body"><code v-for="(item, index) in expressions" :key="index" class="formula">{{ item }}</code></div>
        </details>
        <figure v-for="figure in figures" :key="figure.url" class="figure">
          <img :src="figure.url" :alt="figure.name" loading="lazy" referrerpolicy="no-referrer" /><figcaption>{{ figure.name }}</figcaption>
        </figure>

        <details v-if="steps.length || (showReasoning && turn.reasoning.length)" class="trace">
          <summary><Activity :size="14" /> 执行详情 <span v-if="steps.length" class="step-count">{{ steps.length }} 项</span><ChevronDown :size="14" /></summary>
          <div class="trace-body">
            <ol v-if="steps.length" class="steps">
              <li v-for="card in steps" :key="card.key">
                <span class="step-title">{{ card.title }}</span>
                <span v-if="card.detail" class="step-detail">{{ card.detail }}</span>
                <details v-if="card.payload && Object.keys(card.payload).length" class="step-data">
                  <summary>查看原始数据</summary>
                  <pre>{{ JSON.stringify(card.payload, null, 2) }}</pre>
                </details>
              </li>
            </ol>
            <details v-if="showReasoning && turn.reasoning.length" class="step-data">
              <summary>推理原文</summary><pre>{{ turn.reasoning.join("\n") }}</pre>
            </details>
          </div>
        </details>

        <p v-if="turn.statusHint && turn.status !== 'running' && (!answerText || turn.status === 'blocked' || turn.scheduledLabel)"
          class="hint">{{ turn.statusHint }}</p>
        <p v-if="turn.status === 'stopped'" class="hint">已停止生成，已收到的内容保留。</p>
        <div v-if="turn.error" class="turn-error" role="alert">
          <TriangleAlert :size="16" /><span>{{ turn.error.message }}<small v-if="turn.error.code">{{ turn.error.code }}</small></span>
        </div>

        <div v-if="answerText && turn.status !== 'running'" class="reply-actions">
          <button type="button" class="copy-action" @click="copyAnswer">
            <Check v-if="copyState === 'copied'" :size="15" /><Copy v-else :size="15" />
            {{ copyState === "copied" ? "已复制" : "复制回复" }}
          </button>
          <button v-if="skillsAvailable && turn.status === 'done' && !turn.scheduledLabel" class="copy-action" type="button" @click="emit('saveSkill')">
            <Sparkles :size="15" /> 保存为技能
          </button>
          <span v-if="copyState === 'failed'" class="hint" role="status">无法复制，请手动选取文字。</span>
        </div>
      </div>
    </div>
  </article>
</template>

<style scoped>
.turn { display: grid; gap: 21px; margin: 0 0 34px; }
.turn:last-child { margin-bottom: 0; }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
.question { justify-self: end; max-width: min(82%, 620px); min-width: 0; border: 1px solid #dce9de; border-radius: 14px 14px 3px 14px; padding: 10px 14px; background: #e8f1e9; color: var(--chat-ink); white-space: pre-wrap; overflow-wrap: anywhere; }
.question-time { display: flex; justify-content: flex-end; }
.scheduled-published-time { flex-basis: 100%; }
@media (hover: hover) and (pointer: fine) {
  .question:hover :deep(.message-time-tooltip), .reply:hover :deep(.message-time-tooltip) {
    visibility: visible;
  }
  .question-time :deep(.message-time-tooltip) { inset-inline: auto 0; }
}
.reply { display: grid; grid-template-columns: 31px minmax(0, 1fr); gap: 10px; }
.reply-avatar { display: grid; place-items: center; width: 31px; height: 31px; border-radius: 9px; background: var(--chat-accent); color: #fff; }
.reply-content { min-width: 0; display: grid; gap: 10px; }
.reply-title { min-height: 30px; display: flex; align-items: center; flex-wrap: wrap; gap: 4px 9px; }
.reply-title strong { font-size: 14px; font-weight: 685; }
.scheduled { max-width: 100%; display: inline-flex; align-items: center; gap: 5px; border-radius: 6px; background: #e8eef5; color: #3e5576; font-size: 11px; padding: 2px 7px; overflow-wrap: anywhere; }
.scheduled svg, .working .pulse, .decision-title svg, .turn-error svg { flex: none; }
.working { color: var(--chat-muted); font-size: 13px; display: flex; align-items: center; gap: 7px; }
.pulse { width: 7px; height: 7px; background: #509073; border-radius: 50%; animation: working 1.6s ease-in-out infinite; }
@keyframes working { 50% { opacity: .35; } }
.answer { font-size: 15px; line-height: 1.75; min-width: 0; overflow-wrap: anywhere; }
.streaming { white-space: pre-wrap; }
.streaming::after { content: ""; display: inline-block; width: 7px; height: 12px; margin-left: 4px; vertical-align: baseline; background: #7aad90; border-radius: 2px; }
.markdown { display: flow-root; }
.markdown :deep(p), .markdown :deep(ul), .markdown :deep(ol), .markdown :deep(pre), .markdown :deep(blockquote) { margin: 0 0 .8em; }
.markdown :deep(p:last-child), .markdown :deep(ul:last-child), .markdown :deep(ol:last-child), .markdown :deep(pre:last-child) { margin-bottom: 0; }
.markdown :deep(h1), .markdown :deep(h2), .markdown :deep(h3), .markdown :deep(h4) { font-size: 1.12em; line-height: 1.5; font-weight: 690; margin: .85em 0 .4em; }
.markdown :deep(h1:first-child), .markdown :deep(h2:first-child), .markdown :deep(h3:first-child) { margin-top: 0; }
.markdown :deep(ul), .markdown :deep(ol) { padding-left: 1.55em; }
.markdown :deep(li + li) { margin-top: .25em; }
.markdown :deep(a) { color: var(--chat-accent); text-decoration: underline; text-underline-offset: 3px; }
.markdown :deep(blockquote) { border-left: 3px solid #8cb09b; padding: 5px 11px; color: var(--chat-muted); background: #f2f7f2; }
.markdown :deep(code), .formula { background: #eef2ef; border-radius: 5px; padding: .14em .36em; font-size: .88em; }
.markdown :deep(pre), .step-data pre { background: #f0f3ef; border: 1px solid var(--chat-line); border-radius: 8px; padding: 10px 12px; overflow: auto; white-space: pre; color: #293d32; font-size: 12px; }
.markdown :deep(pre code) { padding: 0; background: transparent; font-size: inherit; }
.markdown :deep(table) { display: block; width: max-content; max-width: 100%; overflow-x: auto; margin: .7em 0; font-size: 13px; }
.markdown :deep(th), .markdown :deep(td) { border-bottom: 1px solid var(--chat-line); padding: 7px 9px; }
.markdown :deep(th) { background: #ecf3ed; color: var(--chat-ink); }
.decision { display: grid; gap: 8px; background: #fbf7eb; color: #5b4825; border: 1px solid #ece0c5; border-radius: 10px; padding: 12px; overflow-wrap: anywhere; }
.decision-title { display: flex; align-items: center; gap: 7px; }
.decision-actions, .candidates { display: flex; flex-wrap: wrap; gap: 7px; }
.decision button { border: 1px solid #ddd2be; background: #fff; color: inherit; padding: 4px 10px; border-radius: 7px; }
.decision button:hover:not(:disabled) { border-color: #a78656; }
.decision .approve { border-color: #785829; background: #785829; color: #fff; }
.candidates { list-style: none; margin: 0; padding: 0; }
.files { display: grid; justify-items: start; gap: 6px; }
.file { display: flex; align-items: center; gap: 8px; max-width: 100%; border: 1px solid var(--chat-line); background: #fff; color: var(--chat-accent); border-radius: 8px; padding: 7px 9px; font-size: 13px; }
.file:hover { background: var(--chat-accent-soft); }
.file svg { flex: none; }
.file span, .reference span { min-width: 0; overflow-wrap: anywhere; }
.section-label { font-size: 12px; display: flex; align-items: center; gap: 6px; color: var(--chat-muted); margin: 0 0 6px; }
.reference-list { display: flex; gap: 6px; flex-wrap: wrap; }
.reference { display: inline-flex; align-items: center; gap: 5px; max-width: 100%; background: #eff5ef; border: 1px solid #dde9df; color: var(--chat-accent); font-size: 12px; padding: 3px 7px; border-radius: 6px; }
.reference svg { flex: none; }
a.reference:hover { background: var(--chat-accent-soft); text-decoration: underline; }
.source-label { border-color: var(--chat-line); background: transparent; color: var(--chat-muted); }
.trace { align-self: start; justify-self: start; width: fit-content; max-width: 100%; min-width: 0; border-radius: 8px; background: #f3f6f2; border: 1px solid var(--chat-line); color: var(--chat-muted); font-size: 12px; }
.trace[open] { width: 100%; }
.trace > summary { display: flex; align-items: center; gap: 6px; padding: 5px 8px; list-style: none; font-weight: 600; cursor: pointer; }
.trace > summary::-webkit-details-marker { display: none; }
.trace[open] > summary > svg:last-child { transform: rotate(180deg); }
.step-count { color: var(--chat-muted); font-weight: 400; }
.trace-body { padding: 8px 9px; border-top: 1px solid var(--chat-line); min-width: 0; }
.steps { margin: 0; padding-left: 18px; }
.steps li { padding: 3px 0; overflow-wrap: anywhere; }
.step-title { color: var(--chat-ink); font-weight: 600; margin-right: 6px; }
.step-data summary { cursor: pointer; }
.step-data pre { margin: 4px 0 7px; white-space: pre-wrap; overflow-wrap: anywhere; }
.formula { display: block; width: fit-content; max-width: 100%; margin-bottom: 3px; overflow-wrap: anywhere; }
.figure { margin: 0; }
.figure img { max-width: 100%; border: 1px solid var(--chat-line); border-radius: 8px; }
.figure figcaption, .hint { margin: 0; color: var(--chat-muted); font-size: 12px; }
.turn-error { display: flex; align-items: flex-start; gap: 6px; border-radius: 7px; background: #fdf0ed; color: #8b342e; padding: 8px; font-size: 13px; overflow-wrap: anywhere; }
.turn-error svg { margin-top: 2px; }
.turn-error small { display: block; font: 11px/1.6 Consolas, monospace; }
.error-text { color: #8b342e; }
.reply-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.copy-action { display: inline-flex; align-items: center; justify-content: center; gap: 5px; min-height: 28px; padding: 2px 4px; background: transparent; border: 0; color: var(--chat-muted); font-size: 12px; }
.copy-action:hover { color: var(--chat-accent); background: var(--chat-accent-soft); }
@media (max-width: 760px) {
  .turn { gap: 15px; margin-bottom: 23px; }
  .question { max-width: 90%; }
  .reply { grid-template-columns: 24px minmax(0, 1fr); gap: 7px; }
  .reply-avatar { width: 24px; height: 24px; border-radius: 6px; }
  .reply-avatar svg { width: 14px; }
  .reply-title { min-height: 24px; }
  .answer { font-size: 14px; }
}
@media (prefers-reduced-motion: reduce) { .pulse { animation: none; } }
</style>

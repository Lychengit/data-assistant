<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { ArrowDown, ArrowRight, ArrowUp, ChartNoAxesCombined, ChevronRight, CircleAlert, Clock3, Database, LibraryBig, Menu, MessageCircleOff, SlidersHorizontal, Sparkles, Square } from "lucide-vue-next";
import * as agent from "@/api/agent";
import { ApiError } from "@/api/http";
import { currentCapabilities, type EndpointMetadata } from "@/api/workbench";
import { setTemporary, type PersonalSource } from "@/api/personal";
import ChatHistory from "@/components/ChatHistory.vue";
import PersonalPanel from "@/components/PersonalPanel.vue";
import TurnBlock from "@/components/TurnBlock.vue";
import AdminDialog from "./admin/AdminDialog.vue";
import { ChatStream, type StreamEvent, type StreamStatus } from "@/lib/sse";
import { applyEvent, newTurn, type Turn } from "@/lib/turn";
import { usePersonalState } from "@/lib/usePersonalState";
import { auth, ensureFreshToken } from "@/stores/auth";

/**
 * 对话页（§12.1 / §12.2 / §19.4）：Codex 风格流式展示「意图 → 权限 → 工具 → 思考 → 答案」，
 * 左侧是**历史会话列表**，随时切回旧会话接着聊。
 *
 * 接流方式是本页的关键：**消息走 POST、令牌走头、券进 SSE 的 query**。
 * 断开或刷新后用换券接口拿新券重连，并把最后收到的 seq 带回去，只补没看过的那一段。
 *
 * 历史会话没有自己的渲染路径：服务端回放的是**同一批事件**，我们喂给同一个 `applyEvent`，
 * 所以「切回去」看到的那一轮和刚答完时长得一模一样（§19.4：回放与续传共用一个事实源）。
 */
const turns = ref<Turn[]>([]);
const route = useRoute();
const sessionId = ref<string | null>(null);
const question = ref("");
const busy = ref(false);
const streamStatus = ref<StreamStatus | "idle">("idle");
const streamDetail = ref<string | null>(null);
const showReasoning = ref(false);
const scroller = ref<HTMLElement | null>(null);
const composerInput = ref<HTMLTextAreaElement | null>(null);
const historyDrawer = ref<HTMLDialogElement | null>(null);
const followLatest = ref(true);
const confirming = ref(false);
const stopping = ref(false);
const historyFailed = ref(false);
const needsReconnect = ref(false);
let historyRequest = 0;
let disposed = false;
/** 已收到的最后一条事件 seq：重连时带回去当起点，服务端只补后面那段（§19.4） */
const lastSeq = ref<number | null>(null);
/** 我的历史会话（服务端按最后活动倒序） */
const sessions = ref<agent.SessionSummary[]>([]);
/** 切换会话时正在回放它的历史 */
const historyLoading = ref(false);
/** 列表是否已经读过一次：没读过就说「还没有历史会话」正是「历史丢了」错觉的来源 */
const sessionsLoaded = ref(false);
const sessionsFailed = ref(false);
/** 正在归档 / 取消归档的会话号：期间禁掉那个按钮，免得连点两下发两次相反的请求 */
const archiving = ref<string | null>(null);
const changingTemporary = ref(false);
const navigationLocked = computed(() => busy.value || confirming.value || stopping.value || changingTemporary.value);
const currentTitle = computed(() =>
  sessions.value.find((item) => item.sessionId === sessionId.value)?.title
  || turns.value.find((turn) => !turn.scheduledLabel)?.question
  || (sessionId.value ? "当前对话" : "新对话")
);
const endpoints = ref<EndpointMetadata[]>([]);
const { personal, personalFailed, refreshPersonal, memoryAvailable, skillsAvailable, plansAvailable } = usePersonalState(sessionId);
type PanelSection = "preference" | "skill" | "settings";
const panel = ref<{ initial: PanelSection; skillCode?: string } | null>(null);
// 记忆建议里可能有用户原话。预填草稿只在输入框中保留，用户发送后按正常聊天处理。
let personalDraft = false;
const suggestions = computed(() => [
  { icon: LibraryBig, tone: "sage", name: "查知识库", prompt: "我可以访问哪些知识库？列出它们支持的检索方式。" },
  { icon: Database, tone: "blue", name: "分析业务数据", prompt: "我可以查询哪些业务数据？给出一个适合我的分析示例。" },
  { icon: Clock3, tone: "sand", name: "查看定时任务", prompt: "查看我有哪些定时任务，并列出各任务的下次执行时间。" }
].filter((_, index) => index === 0 ? endpoints.value.some(item => item.endpointCode.startsWith("knowledge."))
  : index === 1 ? endpoints.value.some(item => !item.requiredSkillCode && !item.endpointCode.startsWith("knowledge."))
  : plansAvailable.value));
const renaming = ref(false);
const renameBusy = ref(false);
const renameTitle = ref("");
const renameError = ref("");

/**
 * 正在生成的那一轮（没有就是 null）：发送键就在这时变成停止键。
 *
 * 从 turns 里算、而不是读下面那个 active 变量——active 是普通变量，被换掉时模板不会重算，
 * 按钮就会「点不动」或者「停不下来」。
 */
const runningTurn = computed(() => turns.value.find((turn) => turn.status === "running") ?? null);
const usedSkill = computed(() => skillsAvailable.value && !runningTurn.value && !historyLoading.value && !historyFailed.value
  ? personal.value?.usedSkill : null);
/** 停下之后状态行上的那句话：接口响应和收流事件两处都会用到，抽出来免得同一件事两种说法 */
const STOPPED_HINT = "已停止这一轮，可以接着问下一轮";

let stream: ChatStream | null = null;
/** 首发用发起轮返回的券；重连时置空，改走换券接口 */
let pendingTicket: string | null = null;
let active: Turn | null = null;

/** 只保存上次打开的会话编号。刷新后由服务端按登录人回放，不在本地缓存回答、工具参数或记忆。 */
const storageKey = `doctor-assistant.chat.${encodeURIComponent(auth.userId ?? "")}`;

function draftKey(id: string | null): string { return `${storageKey}.draft.${id ?? "new"}`; }
function readDraft(id: string | null): string {
  try { return auth.userId ? sessionStorage.getItem(draftKey(id)) ?? "" : ""; }
  catch { return ""; }
}
function writeDraft(id: string | null, text: string): void {
  if (!auth.userId) return;
  try {
    if (text && !personalDraft) sessionStorage.setItem(draftKey(id), text);
    else sessionStorage.removeItem(draftKey(id));
  } catch { /* 草稿仍保留在当前输入框。 */ }
}

async function showPanel(initial: PanelSection, skillCode?: string): Promise<void> {
  historyDrawer.value?.close();
  await refreshPersonal();
  if (!personal.value || disposed) return;
  const allowed = initial === "preference" ? memoryAvailable.value : initial === "skill" ? skillsAvailable.value : true;
  panel.value = allowed ? { initial, skillCode } : { initial: "settings" };
}

function prefillPersonal(text: string): void {
  if (question.value.trim() && !window.confirm("要用这条提示替换输入框里的草稿吗？")) return;
  panel.value = null;
  personalDraft = true;
  question.value = text;
  void nextTick(() => composerInput.value?.focus({ preventScroll: true }));
}

function saveSkill(turn: Turn): void {
  const subject = turn.question.length > 60 ? turn.question.slice(0, 60) + "…" : turn.question;
  const ref = turn.runtimeTurnId ? "（原轮次 " + turn.runtimeTurnId + "）" : "";
  prefillPersonal("请回看本次对话中关于「" + subject + "」的回答" + ref + "，将相关步骤、规则和输出要求保存为我的个人技能。");
}

function showSource(source: PersonalSource): void {
  if (navigationLocked.value) return;
  panel.value = null;
  void openSession(source.sessionId, sessionId.value === source.sessionId, source.turnId);
}

async function ensureSession(): Promise<string> {
  if (!sessionId.value) {
    const id = await agent.createSession();
    if (disposed) return id;
    sessionId.value = id;
    writeDraft(sessionId.value, question.value);
    writeDraft(null, "");
  }
  return sessionId.value;
}

async function toggleTemporary(): Promise<void> {
  if (!personal.value || navigationLocked.value || historyLoading.value || historyFailed.value || runningTurn.value) return;
  changingTemporary.value = true;
  const enabled = !personal.value.temporary;
  try {
    const id = await ensureSession();
    if (disposed) return;
    await setTemporary(id, enabled);
    streamDetail.value = null;
  } catch (reason) {
    reportError(reason);
  } finally {
    await refreshPersonal();
    changingTemporary.value = false;
  }
}

async function saveTitle(): Promise<void> {
  const id = sessionId.value;
  if (!id || !renameTitle.value.trim() || renameBusy.value) return;
  renameBusy.value = true;
  renameError.value = "";
  try {
    const updated = await agent.renameSession(id, renameTitle.value.trim());
    sessions.value = sessions.value.map(item => item.sessionId === id ? updated : item);
    renaming.value = false;
    void loadSessions();
  } catch (e) { renameError.value = e instanceof Error ? e.message : "改名失败"; }
  finally { renameBusy.value = false; }
}

watch(sessionId, id => {
  if (!auth.userId) return;
  try {
    if (id) sessionStorage.setItem(storageKey, id);
    else sessionStorage.removeItem(storageKey);
  } catch { /* 浏览器存储不可用时仍可从历史列表重新进入对话。 */ }
});

function lastSession(): string | null {
  try {
    const id = sessionStorage.getItem(storageKey);
    return sessions.value.some(item => item.sessionId === id) ? id : null;
  } catch { return null; }
}

/**
 * 会话列表：读不到就先空着——列表坏了不该把主流程（提问）一起拖死。
 *
 * 但要记下「读失败」而不是让它长得像「没有会话」：空列表和没读到在界面上一模一样，
 * 而用户看到「还没有历史会话」的第一反应是历史被清空了（§19.4 的会话一直都在日志里）。
 */
async function loadSessions(): Promise<void> {
  try {
    sessions.value = await agent.listSessions();
    sessionsFailed.value = false;
  } catch {
    // 列表读不到就保持现状：它是辅助信息，不该把整个对话页标红
    sessionsFailed.value = true;
  } finally {
    sessionsLoaded.value = true;
  }
}

/**
 * 归档 / 取消归档（逻辑标记，不是删除）。
 *
 * 只替换列表里的这一行、不整表重拉：归档本身也是一条新记录，重拉会让这一行「跳」到最上面，
 * 用户会以为自己点错了。就地替换则位置不动，只有归档标记变化。
 */
async function toggleArchive(item: agent.SessionSummary): Promise<void> {
  if (archiving.value) {
    return;
  }
  archiving.value = item.sessionId;
  try {
    const updated = await agent.archiveSession(item.sessionId, !item.archived);
    const index = sessions.value.findIndex((entry) => entry.sessionId === updated.sessionId);
    if (index >= 0) {
      sessions.value[index] = updated;
    }
  } catch (error) {
    reportError(error);
  } finally {
    archiving.value = null;
  }
}

/** 切换历史会话：先摘掉旧连接，再用回放事件重建整个对话。 */
async function openSession(id: string, refresh = false, sourceTurn?: string): Promise<void> {
  if (navigationLocked.value || disposed) return;
  historyDrawer.value?.close();
  if (!refresh && id === sessionId.value) return;
  const request = ++historyRequest;
  // 先摘引用再 close：close() 会同步回调 closed，留着引用会把「主动切走」记成「连接失败」
  detachStream();
  sessionId.value = id;
  if (!refresh) {
    personalDraft = false;
    question.value = readDraft(id);
    followLatest.value = true;
    turns.value = [];
    active = null;
  }
  lastSeq.value = null;
  streamStatus.value = "idle";
  streamDetail.value = null;
  needsReconnect.value = false;
  historyFailed.value = false;
  historyLoading.value = true;
  try {
    const history = await agent.sessionHistory(id);
    if (disposed || request !== historyRequest) return;
    turns.value = [];
    let maxSeq: number | null = null;
    for (const slice of history) {
      const turn = pushTurn(newTurn(slice.turnId, ""));
      for (const event of slice.events) {
        applyEvent(turn, event as StreamEvent);
        if (typeof event.data?.runtimeTurnId === "string") turn.runtimeTurnId = event.data.runtimeTurnId;
        if (maxSeq === null || event.seq > maxSeq) {
          maxSeq = event.seq;
        }
      }
      if (!turn.question) {
        // 老会话：提问正文是后来才进日志的（见后端 SessionHistory 的兼容说明）。
        // 空着会让用户以为界面坏了，所以明说「没保存」。
        turn.question = "（这条历史记录没有保存当时的提问）";
      }
    }
    lastSeq.value = maxSeq;
    active = turns.value.length ? turns.value[turns.value.length - 1] : null;
    if (active && active.status === "running") {
      // 最后一轮**没有结束标记**：它是在**别的实例**上跑着的那一轮（§19.4 / T1-09）。
      // 这里必须主动接上去等结果——不然用户刷新到别的实例上只会看到一个转圈的气泡，
      // 却没有任何连接在给它送后续事件。服务端会等那一轮跑完，再把整段结果补过来。
      // 游标清空：历史里的 seq 是「投影的第几条」，和实时流不是一套编号，换实例后带它没有意义。
      lastSeq.value = null;
      attach();
    }
  } catch (error) {
    if (!disposed && request === historyRequest) {
      historyFailed.value = true;
      reportError(error);
    }
  } finally {
    if (!disposed && request === historyRequest) {
      historyLoading.value = false;
      const turn = sourceTurn ?? (typeof route.query.turn === "string" && route.query.session === id ? route.query.turn : "");
      await nextTick();
      if (disposed || request !== historyRequest) return;
      // 记忆来源记录原始轮次号，聊天回放的展示编号可能随历史重建而变化。
      const linked = turn && (turns.value.find(t => t.runtimeTurnId === turn) ?? turns.value.find(t => t.id === turn));
      const target = linked ? document.getElementById(`turn-${linked.id}`) : null;
      if (target) target.scrollIntoView({ block: "start" });
      else if (turn && !historyFailed.value) streamDetail.value = "找不到这条原回复";
      else await scrollToEnd();
    }
  }
}

let schedulePoll: number | undefined;
let checkingSchedule = false;
let scheduleRevision = "none";
let scheduleSession: string | null = null;
let proactiveRevision: string | null = null;
let checkingProactive = false;

async function checkProactiveMessages(): Promise<void> {
  if (disposed || document.hidden || checkingProactive) return;
  checkingProactive = true;
  try {
    const revision = await agent.proactiveRevision();
    if (disposed) return;
    if (proactiveRevision !== revision) {
      await loadSessions();
      if (!sessionsFailed.value) proactiveRevision = revision;
    }
  } catch {
    // 下一次轮询继续检查。
  } finally { checkingProactive = false; }
}

// 当前聊天空闲时，比较后台执行修订号。只有发生变化才重新请求完整聊天历史。
async function checkScheduledReplies(): Promise<void> {
  const id = sessionId.value;
  if (!id || disposed || checkingSchedule || document.hidden || historyLoading.value || navigationLocked.value || runningTurn.value || needsReconnect.value || panel.value) return;
  checkingSchedule = true;
  try {
    const revision = await agent.scheduledRevision(id);
    if (disposed || sessionId.value !== id || historyLoading.value || navigationLocked.value || runningTurn.value || needsReconnect.value) return;
    if (scheduleSession !== id) {
      scheduleSession = id;
      scheduleRevision = "none";
    }
    if (scheduleRevision !== revision) {
      await openSession(id, true);
      void refreshPersonal();
      if (sessionId.value === id && !streamDetail.value) scheduleRevision = revision;
    }
  } catch {
    // A transient polling failure will be retried on the next tick.
  } finally {
    checkingSchedule = false;
  }
}

async function send(): Promise<void> {
  const text = question.value.trim();
  // 生成中不发新一轮：服务端的轮次闸门本来也会拒（「上一轮还在处理中」），
  // 但让界面自己先说清楚更好——这段时间发送键已经变成停止键了。
  if (!text || navigationLocked.value || historyLoading.value || historyFailed.value || runningTurn.value) {
    return;
  }
  busy.value = true;
  streamDetail.value = null;
  try {
    if (!(await ensureFreshToken()) || disposed) return;
    const id = await ensureSession();
    if (disposed) return;
    // 先向已登录接口提交文字拿到入场券，再用券订阅 SSE，登录令牌留在正常 API 请求头。
    const ticket = await agent.startTurn(id, text);
    if (disposed) return;
    if (question.value.trim() === text) question.value = "";
    // 游标**不清零**：同一会话的下一轮从上一轮结束的 seq 往后接，否则服务端会把整段重播回来
    active = pushTurn(newTurn(ticket.turnId, text));
    active.runtimeTurnId = ticket.turnId;
    followLatest.value = true;
    pendingTicket = ticket.ticket;
    attach();
    // 这一轮把新会话带进了列表（标题就是刚问的这句），刷新一次让左侧跟上
    void loadSessions();
  } catch (error) {
    reportError(error);
  } finally {
    busy.value = false;
    await scrollToEnd();
  }
}

/** HITL 确认（§19.9）：服务端续跑并给一张新券，我们换券继续看同一轮。 */
async function answerConfirm(turn: Turn, confirmId: string, approved: boolean): Promise<void> {
  if (!sessionId.value || navigationLocked.value) {
    return;
  }
  confirming.value = true;
  try {
    const ticket = await agent.confirm(sessionId.value, confirmId, approved);
    if (disposed) return;
    turn.confirm = null;
    turn.error = null;
    turn.status = "running";
    turn.runtimeTurnId = ticket.turnId;
    active = turn;
    followLatest.value = true;
    pendingTicket = ticket.ticket;
    attach();
  } catch (error) {
    reportError(error, turn);
  } finally {
    confirming.value = false;
  }
}

function attach(): void {
  needsReconnect.value = false;
  // 先摘引用、再关旧连接：close() 会**同步**回调 closed，此刻 stream 仍指着旧实例，
  // 守卫 stream !== self 拦不住它，就把「上一轮正常关闭」记到了刚开始的这一轮头上。
  const previous = stream;
  stream = null;
  previous?.close();
  let self: ChatStream;
  self = new ChatStream({
    urlFactory: async (afterSeq) => {
      if (pendingTicket) {
        const ticket = pendingTicket;
        pendingTicket = null;
        return agent.streamUrl(ticket, afterSeq);
      }
      // 重连必须换一张新券：旧券已核销（§19.4）
      const resumed = await agent.resumeTicket(sessionId.value!, active?.runtimeTurnId);
      return agent.streamUrl(resumed.ticket, afterSeq);
    },
    onEvent: (event) => {
      if (stream !== self || !active) {
        return;
      }
      applyEvent(active, event);
      if (event.name === "archived") {
        // 归档是会话级状态，不属于任何一轮：不落气泡，只把左侧列表刷新过来
        void loadSessions();
      }
      if (event.seq !== null) {
        lastSeq.value = event.seq;
      }
      if (event.name === "done") {
        void refreshPersonal();
        // 收流后主动关：不自闭的话服务端会一直挂着这条连接
        self.close();
        streamStatus.value = "closed";
        if (active?.status === "stopped") {
          // close() 会顺带把状态行文案清掉，这里把「已停止」那句补回来：
          // stopGenerating 里也设过同一句，谁先谁后都显示得出来
          streamDetail.value = STOPPED_HINT;
        }
      }
      void scrollToEnd();
    },
    onStatus: (status, detail) => {
      if (stream !== self) {
        return;
      }
      streamStatus.value = status;
      streamDetail.value = detail ?? null;
      if ((status === "failed" || status === "closed") && active && active.status === "running") {
        // 连接没了但这一轮还没跑完：如实告诉用户「没看完」，而不是假装回答结束了
        const reason = detail ?? "连接已断开，可以重新连接接着看";
        needsReconnect.value = true;
        streamDetail.value = reason;
      }
    }
  });
  stream = self;
  // 从当前游标接着看：不带上它，服务端会把整个会话重播一遍（上一轮的卡会跑到这一轮里）
  void stream.start(lastSeq.value);
}

/** 主动摘掉当前连接（切会话 / 新建会话 / 关闭页面都用它）。 */
function detachStream(): void {
  const previous = stream;
  stream = null;
  pendingTicket = null;
  previous?.close();
}

/** 手动续看：换券重连，从上次收到的位置继续（§19.4 断线续传）。 */
async function reconnect(): Promise<void> {
  if (!sessionId.value || !active || !needsReconnect.value || navigationLocked.value) return;
  streamDetail.value = null;
  active.status = "running";
  active.error = null;
  attach();
}

function stopReceiving(): void {
  if (!active || active.status !== "running") return;
  // 主动暂停只关掉浏览器的连接，保留已收的内容和游标。
  detachStream();
  streamStatus.value = "closed";
  streamDetail.value = "已暂停接收，回复仍可继续生成。";
  needsReconnect.value = true;
}

/**
 * 停止生成（§19.4 / H-09）：让**服务端真的取消**这一轮。
 *
 * 和上面 stopReceiving（只断这条 SSE、模型照跑）是两件事。这个按钮的语义是「别跑了」：
 * 只停这一轮（会话还在、已产出的内容保留），停了之后可以立刻接着问下一轮。
 *
 * 「已停止」这个结论有两条来源，它们说的是同一件事，不会打架：
 * ①正常情况：服务端收尾时发的 done 带 stopped=true，由 lib/turn.ts 把这一轮定稿成「已停止」；
 * ②这里兜底：流已经断了（点过「停止接收」、或连接失败）收不到那条 done 时，用接口返回的标记它。
 * 兜底这一条要求「界面这边也还认为它在跑」才动手，否则界面会从已经收好的答案翻回「已停止」，那是骗人的。
 * 幂等由服务端保证；连点两下由 stopping 期间禁用按钮挡住。
 */
async function stopGenerating(): Promise<void> {
  const turn = runningTurn.value;
  if (!turn || !sessionId.value || stopping.value) {
    return;
  }
  stopping.value = true;
  try {
    const result = await agent.stopTurn(sessionId.value, turn.runtimeTurnId ?? turn.id);
    if (turn.status === "running") streamDetail.value = result.state === "switched"
      ? "当前轮次已切换，请刷新聊天" : result.stopped ? "已请求停止，等待执行结束" : "这一轮已结束，可重新读取聊天";
  } catch (error) {
    reportError(error);
  } finally {
    stopping.value = false;
  }
}

/**
 * 新会话：**只清空当前对话**，左侧历史一条都不动。
 *
 * 这正是这次的要点——以前「新会话」把整个页面清成空白，历史会话就再也找不回来了。
 */
function newSession(): void {
  if (navigationLocked.value) return;
  historyDrawer.value?.close();
  historyRequest++;
  detachStream();
  sessionId.value = null;
  personalDraft = false;
  turns.value = [];
  active = null;
  question.value = readDraft(null);
  historyLoading.value = false;
  historyFailed.value = false;
  followLatest.value = true;
  lastSeq.value = null;
  streamStatus.value = "idle";
  streamDetail.value = null;
  needsReconnect.value = false;
  void nextTick(() => composerInput.value?.focus({ preventScroll: true }));
}

/**
 * 输入框回车：**Enter 发送、Shift+Enter 换行**（原来只有 Ctrl+Enter，太不顺手）。
 *
 * 输入法组合态必须放行（`event.isComposing` / 旧浏览器的 `keyCode === 229`）：
 * 中文拼音还没上屏时那个 Enter 是**选词**，拦下来会把半截拼音当提问发出去、候选框的字也一起丢。
 * 所以不写成 `@keydown.enter` 上的内联修饰符——修饰符拦不住输入法那一下。
 */
function onComposerEnter(event: KeyboardEvent): void {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) {
    return;
  }
  event.preventDefault();
  void send();
}

function reportError(error: unknown, turn?: Turn): void {
  const message = error instanceof ApiError ? error.message : "请求失败，请稍后重试";
  const code = error instanceof ApiError ? error.code : undefined;
  if (turn) {
    turn.error = { message, code };
    turn.status = "error";
  } else {
    streamDetail.value = message;
  }
}

function suggest(prompt: string): void {
  question.value = prompt;
  composerInput.value?.focus({ preventScroll: true });
}

function updateScroll(): void {
  const pane = scroller.value;
  if (pane) followLatest.value = pane.scrollHeight - pane.scrollTop - pane.clientHeight < 80;
}

function jumpToLatest(): void {
  followLatest.value = true;
  void scrollToEnd();
}

async function scrollToEnd(): Promise<void> {
  await nextTick();
  if (scroller.value && followLatest.value) {
    scroller.value.scrollTop = scroller.value.scrollHeight;
  }
}

/**
 * 入列并返回**响应式代理**。
 *
 * 这里必须把 push 进去的元素再读回来：`ref([])` 是深响应式的，数组元素在**读取时**才被包成代理。
 * 若继续持有 push 前的裸对象，后续 `applyEvent` 改的就是裸对象——界面不会重渲染（事件全收到、屏幕全不动）。
 */
function pushTurn(turn: Turn): Turn {
  turns.value.push(turn);
  return turns.value[turns.value.length - 1];
}

onMounted(async () => {
  void currentCapabilities().then(value => { endpoints.value = value.endpoints; }).catch(() => { endpoints.value = []; });
  const firstRead = historyRequest;
  await loadSessions();
  if (disposed) return;
  if (firstRead === historyRequest && !busy.value && !sessionId.value && !question.value) {
    // 新标签页优先接回最近未归档的对话。
    const linked = typeof route.query.session === "string" ? route.query.session : null;
    const previous = linked ?? lastSession() ?? sessions.value.find((item) => !item.archived)?.sessionId;
    if (previous) await openSession(previous);
    else question.value = readDraft(null);
  }
  if (disposed) return;
  if (!sessionId.value) void refreshPersonal();
  void checkScheduledReplies();
  void checkProactiveMessages();
  schedulePoll = window.setInterval(() => { void checkScheduledReplies(); void checkProactiveMessages(); }, 5000);
  document.addEventListener("visibilitychange", checkScheduledReplies);
});

onBeforeUnmount(() => {
  disposed = true;
  window.clearInterval(schedulePoll);
  document.removeEventListener("visibilitychange", checkScheduledReplies);
  detachStream();
});

watch(question, async () => {
  if (!question.value) personalDraft = false;
  writeDraft(sessionId.value, question.value);
  await nextTick();
  const input = composerInput.value;
  if (!input) return;
  input.style.height = "auto";
  input.style.height = `${Math.min(input.scrollHeight, 170)}px`;
});
watch(personalFailed, failed => { if (failed) panel.value = null; });
watch(() => [route.query.session, route.query.turn], () => {
  if (typeof route.query.session === "string") void openSession(route.query.session, route.query.session === sessionId.value);
});
</script>

<template>
  <div class="chat-layout">
    <PersonalPanel v-if="panel && personal" :initial="panel.initial" :state="personal" :skill-code="panel.skillCode"
      @close="panel = null" :refresh="refreshPersonal" @prompt="prefillPersonal" @source="showSource"
      @fresh="panel = null; newSession()" />
    <AdminDialog :open="renaming" title="修改聊天名称" :busy="renameBusy" @close="renaming = false">
      <form @submit.prevent="saveTitle">
        <label>聊天名称<input v-model="renameTitle" maxlength="120" required /></label>
        <p v-if="renameError" role="alert">{{ renameError }}</p>
        <button class="primary" :disabled="renameBusy">保存</button>
      </form>
    </AdminDialog>
    <div class="desktop-history">
      <ChatHistory :sessions="sessions" :selected="sessionId" :loaded="sessionsLoaded" :failed="sessionsFailed"
        :memory-available="memoryAvailable" :skills-available="skillsAvailable" @personal="showPanel"
        :archiving="archiving" :navigation-locked="navigationLocked"
        @new="newSession" @open="openSession" @archive="toggleArchive" @retry="loadSessions" />
    </div>
    <dialog ref="historyDrawer" class="history-drawer" aria-label="历史对话" @click.self="historyDrawer?.close()">
      <ChatHistory drawer :sessions="sessions" :selected="sessionId" :loaded="sessionsLoaded" :failed="sessionsFailed"
        :memory-available="memoryAvailable" :skills-available="skillsAvailable" @personal="showPanel"
        :archiving="archiving" :navigation-locked="navigationLocked"
        @new="newSession" @open="openSession" @archive="toggleArchive" @retry="loadSessions" @close="historyDrawer?.close()" />
    </dialog>

    <section class="chat-workspace" aria-label="聊天窗口">
      <header class="workspace-header">
        <div class="header-title">
          <button type="button" class="toolbar-button mobile-menu" title="历史对话" aria-label="打开历史对话"
            @click="historyDrawer?.showModal()"><Menu :size="20" /></button>
          <span class="workspace-label">对话</span><ChevronRight class="breadcrumb-separator" :size="14" />
          <h1 :title="currentTitle">{{ currentTitle }}</h1>
        </div>
        <div class="header-actions">
          <RouterLink v-if="plansAvailable" class="toolbar-button" :to="{ name: 'my-plans' }" title="我的定时任务" aria-label="我的定时任务"><Clock3 :size="18" /></RouterLink>
          <span v-if="runningTurn && !streamDetail" class="live-state"><i></i>{{ streamStatus === "connecting" ? "正在连接" : "正在处理" }}</span>
          <details class="chat-settings">
            <summary class="toolbar-button" title="对话设置" aria-label="对话设置"><SlidersHorizontal :size="18" /></summary>
            <div class="settings-menu">
              <button v-if="sessionId && !historyFailed" type="button" :disabled="navigationLocked" @click="renameTitle = currentTitle; renameError = ''; renaming = true">修改聊天名称</button>
              <label><input v-model="showReasoning" type="checkbox" /> 显示推理原文</label>
              <button v-if="streamStatus === 'open' && runningTurn" type="button" @click="stopReceiving">暂停接收回复</button>
              <button v-else-if="needsReconnect" type="button" @click="reconnect">继续接收回复</button>
            </div>
          </details>
        </div>
      </header>

      <div v-if="streamDetail" class="chat-notice" role="status">
        <CircleAlert :size="16" /><span>{{ streamDetail }}</span>
        <button v-if="historyFailed && sessionId" type="button" @click="openSession(sessionId, true)">重新加载</button>
        <button v-else-if="needsReconnect" type="button" @click="reconnect">继续接收</button>
      </div>
      <div v-if="personalFailed" class="chat-notice" role="status">
        <CircleAlert :size="16" /><span>暂时无法核对功能权限与临时对话设置。</span>
        <button type="button" @click="refreshPersonal">重试</button>
      </div>
      <div class="transcript-pane">
        <div ref="scroller" class="transcript-scroll" @scroll.passive="updateScroll">
          <div v-if="historyLoading && !turns.length" class="loading-state" role="status">正在加载对话…</div>
          <div v-else-if="!turns.length && !historyFailed" class="welcome">
            <div class="welcome-mark"><ChartNoAxesCombined :size="29" :stroke-width="1.8" /></div>
            <h2>今天想了解什么？</h2>
            <p>输入问题，开始对话。</p>
            <div v-if="suggestions.length" class="suggestions">
              <button v-for="item in suggestions" :key="item.name" type="button" @click="suggest(item.prompt)">
                <span class="suggestion-icon" :class="item.tone"><component :is="item.icon" :size="18" :stroke-width="1.8" /></span>
                <span>{{ item.name }}</span>
                <ArrowRight :size="15" class="suggestion-arrow" />
              </button>
            </div>
          </div>
          <div v-else-if="turns.length" class="transcript">
            <TurnBlock v-for="turn in turns" :id="`turn-${turn.id}`" :key="turn.id" :turn="turn" :session-id="sessionId" :show-reasoning="showReasoning"
              :skills-available="skillsAvailable" @save-skill="saveSkill(turn)"
              :confirm-pending="confirming" @confirm="(id, approved) => answerConfirm(turn, id, approved)"
              @use-candidate="suggest" />
          </div>
        </div>
        <button v-if="turns.length && !followLatest" type="button" class="jump-button" @click="jumpToLatest">
          <ArrowDown :size="15" /> 回到最新
        </button>
      </div>

      <footer class="composer-area">
        <div v-if="usedSkill" class="usage" role="status">
          <Sparkles :size="14" /><span :title="usedSkill.name">上次采用「{{ usedSkill.name }}」</span>
          <button type="button" @click="showPanel('skill', usedSkill.skillCode)">查看步骤</button>
          <button type="button" title="在输入框中要求不使用此技能，发送后重新处理"
            @click="prefillPersonal('这次请不要使用我的个人技能「' + usedSkill.name + '」，重新处理上一条请求。')">本次不用</button>
        </div>
        <div v-if="memoryAvailable && personal?.temporary" class="usage" role="status">
          临时对话仍保留聊天记录，不使用跨对话记忆，也不会自动学习。{{ skillsAvailable ? '个人技能仍可使用。' : '' }}
        </div>
        <form class="composer" @submit.prevent="send">
          <textarea ref="composerInput" v-model="question" rows="1" placeholder="输入你的问题…"
            aria-label="给数据助手发消息" :disabled="historyFailed" @keydown.enter="onComposerEnter"></textarea>
          <div class="composer-toolbar">
            <button v-if="memoryAvailable && (personal?.memoryEnabled || personal?.temporary)" type="button" class="temporary"
              :aria-pressed="personal?.temporary" :disabled="navigationLocked || !!runningTurn || historyFailed || historyLoading"
              title="本对话保留聊天记录，暂停跨对话记忆和自动学习" @click="toggleTemporary">
              <MessageCircleOff :size="15" /> {{ changingTemporary ? '正在设置' : personal?.temporary ? '临时对话已开启' : '临时对话' }}
            </button>
            <span class="keyboard-hint"><kbd>Enter</kbd> 发送<span class="shortcut-divider"></span><kbd>Shift + Enter</kbd> 换行</span>
            <button v-if="runningTurn" type="button" class="send-button stop-button" aria-label="停止生成" title="停止生成"
              :disabled="stopping" @click="stopGenerating"><Square :size="15" fill="currentColor" /> <span>停止</span></button>
            <button v-else class="send-button" type="submit" :disabled="navigationLocked || historyLoading || historyFailed || !question.trim()">
              <ArrowUp :size="17" :stroke-width="2.4" /> <span>{{ busy ? "发送中" : "发送" }}</span>
            </button>
          </div>
        </form>
      </footer>
    </section>
  </div>
</template>

<style scoped>
.chat-layout {
  --chat-side: #f3f5f2;
  --chat-paper: #fdfdfb;
  --chat-ink: #17241e;
  --chat-muted: #52635a;
  --chat-line: #dce4de;
  --chat-accent: #226047;
  --chat-accent-hover: #194e39;
  --chat-accent-soft: #e1eee5;
  --chat-width: 800px;
  display: grid;
  grid-template-columns: minmax(234px, 265px) minmax(0, 1fr);
  height: 100%;
  height: 100dvh;
  min-height: 0;
  overflow: hidden;
  background: var(--chat-paper);
  color: var(--chat-ink);
  font-family: "Inter", "Segoe UI", "Microsoft YaHei", system-ui, sans-serif;
}
.chat-layout :deep(:focus-visible) { outline: 2px solid var(--chat-accent); outline-offset: 3px; }
.desktop-history { overflow: hidden; border-right: 1px solid var(--chat-line); }
.chat-workspace { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.workspace-header { min-height: 66px; padding: 0 25px; border-bottom: 1px solid var(--chat-line); display: flex; align-items: center; justify-content: space-between; gap: 10px; background: #fff; z-index: 2; }
.header-title, .header-actions { display: flex; align-items: center; gap: 11px; min-width: 0; }
.header-actions { flex: none; }
.header-title h1 { margin: 0; min-width: 0; white-space: nowrap; text-overflow: ellipsis; overflow: hidden; font-size: 15px; font-weight: 660; }
.workspace-label, .breadcrumb-separator { color: var(--chat-muted); flex: none; font-size: 13px; }
.toolbar-button { display: grid; place-items: center; width: 37px; height: 37px; border: 1px solid transparent; border-radius: 8px; background: transparent; color: var(--chat-muted); cursor: pointer; padding: 0; }
.toolbar-button:hover, .chat-settings[open] summary { background: var(--chat-side); color: var(--chat-ink); border-color: var(--chat-line); }
.mobile-menu { display: none; }
.chat-settings { position: relative; }
.chat-settings summary { list-style: none; }
.chat-settings summary::-webkit-details-marker { display: none; }
.settings-menu { position: absolute; inset-inline-end: 0; top: calc(100% + 8px); min-width: 170px; border-radius: 10px; border: 1px solid var(--chat-line); padding: 7px; background: #fff; box-shadow: 0 10px 26px #1a3c2620; }
.settings-menu label, .settings-menu button { display: flex; align-items: center; gap: 9px; min-height: 37px; text-align: left; white-space: nowrap; width: 100%; padding: 4px 9px; border: 0; border-radius: 7px; cursor: pointer; font-size: 13px; }
.settings-menu label:hover, .settings-menu button:hover { background: var(--chat-side); }
.settings-menu input { width: auto; accent-color: var(--chat-accent); }
.live-state { display: flex; align-items: center; gap: 6px; color: var(--chat-muted); font-size: 12px; }
.live-state i { display: block; width: 7px; height: 7px; border-radius: 50%; background: #3f8e63; }
.chat-notice { display: flex; align-items: center; gap: 8px; padding: 8px 12px; background: #f7f4e9; border: 1px solid #e9e1cc; color: #69572e; border-radius: 8px; margin: 9px auto 0; width: min(var(--chat-width), calc(100% - 42px)); font-size: 13px; }
.chat-notice svg { flex: none; }
.chat-notice span { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.chat-notice button { white-space: nowrap; flex: none; border: 0; padding: 3px 6px; background: transparent; color: inherit; text-decoration: underline; }
.transcript-pane { position: relative; flex: 1 1 auto; min-height: 0; }
.transcript-scroll { height: 100%; overflow-y: auto; overscroll-behavior: contain; scrollbar-width: thin; }
.transcript { width: min(var(--chat-width), calc(100% - 56px)); margin: 0 auto; padding: 29px 0 30px; }
.loading-state { margin: 42px auto 0; text-align: center; color: var(--chat-muted); }
.welcome { width: min(var(--chat-width), calc(100% - 56px)); min-height: 100%; margin: 0 auto; display: flex; flex-direction: column; align-items: flex-start; justify-content: center; padding: 32px 0 42px; }
.welcome-mark { display: grid; place-items: center; width: 57px; height: 57px; border: 1px solid #d2e4d8; border-radius: 15px; margin-bottom: 18px; background: linear-gradient(150deg, #edf5ed, #deebe1); color: var(--chat-accent); }
.welcome h2 { margin: 0; color: var(--chat-ink); font-size: clamp(26px, 3.3vw, 39px); line-height: 1.35; letter-spacing: -.045em; font-weight: 730; }
.welcome p { color: var(--chat-muted); margin: 9px 0 25px; font-size: 14px; }
.suggestions { width: 100%; display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.suggestions button { min-width: 0; min-height: 57px; display: flex; align-items: center; gap: 10px; padding: 9px 11px; text-align: left; font-weight: 600; font-size: 13px; color: var(--chat-ink); background: #fff; border: 1px solid var(--chat-line); border-radius: 11px; box-shadow: 0 2px 3px #16241c06; }
.suggestions button:hover { border-color: #91b49f; background: #f6faf6; }
.suggestion-icon { display: grid; place-items: center; width: 32px; height: 32px; border-radius: 7px; flex: none; }
.sage { background: #e5f1e7; color: #28664c; }
.blue { background: #ebf0f7; color: #425f84; }
.sand { background: #f4ede1; color: #785d2c; }
.suggestion-arrow { margin-left: auto; color: var(--chat-muted); flex: none; }
.jump-button { display: flex; align-items: center; gap: 6px; position: absolute; left: 50%; bottom: 6px; transform: translateX(-50%); padding: 6px 11px; border: 1px solid var(--chat-line); border-radius: 999px; background: #fff; color: var(--chat-accent); box-shadow: 0 3px 12px #233b271c; font-size: 12px; }
.jump-button:hover { background: var(--chat-accent-soft); }
.composer-area { flex: none; padding: 10px 28px max(18px, env(safe-area-inset-bottom)); background: var(--chat-paper); }
.usage { width: min(var(--chat-width), 100%); display: flex; align-items: center; gap: 6px; margin: 0 auto 7px; color: var(--chat-muted); font-size: 12px; }
.usage span { overflow: hidden; min-width: 0; white-space: nowrap; text-overflow: ellipsis; }
.usage svg, .usage button { flex: none; }
.usage button, .temporary { border: none; background: transparent; padding: 4px; font-size: 12px; color: var(--chat-accent); }
.usage button:hover { text-decoration: underline; }
.temporary { display: flex; align-items: center; gap: 5px; color: var(--chat-muted); }
.temporary[aria-pressed="true"], .temporary:hover:not(:disabled) { background: var(--chat-accent-soft); color: var(--chat-accent); }
.composer { width: min(var(--chat-width), 100%); margin: 0 auto; border-radius: 15px; border: 1px solid #cedbd2; background: #fff; box-shadow: 0 5px 20px #1833220e; padding: 12px 12px 9px; transition: border-color .15s, box-shadow .15s; }
.composer:focus-within { border-color: #88ae97; box-shadow: 0 0 0 3px #dceee2a6, 0 5px 20px #1833220e; }
.composer textarea { display: block; min-height: 43px; max-height: 170px; border: 0; border-radius: 0; background: transparent; padding: 4px 6px; resize: none; outline: none !important; font: inherit; font-size: 15px; line-height: 1.6; }
.composer textarea::placeholder { color: #65746c; }
.composer-toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.keyboard-hint { display: flex; align-items: center; gap: 5px; color: var(--chat-muted); font-size: 11px; padding-left: 5px; }
kbd { font: inherit; background: var(--chat-side); padding: 0 5px; border: 1px solid var(--chat-line); border-radius: 4px; }
.shortcut-divider { width: 1px; height: 12px; margin: 0 3px; background: var(--chat-line); }
.send-button { margin-left: auto; min-height: 36px; padding: 0 11px; display: flex; justify-content: center; align-items: center; gap: 5px; border: 1px solid var(--chat-accent); background: var(--chat-accent); color: white; border-radius: 8px; font-size: 13px; font-weight: 650; }
.send-button:hover:not(:disabled) { background: var(--chat-accent-hover); }
.send-button:disabled { background: #e2ebe4; border-color: #e2ebe4; color: #4e6657; opacity: 1; }
.stop-button { background: #edf3ef; color: var(--chat-accent); border-color: #cedbd2; }
.stop-button:hover:not(:disabled) { background: var(--chat-accent-soft); }
.history-drawer { position: fixed; inset: 0 auto 0 0; width: min(330px, calc(100% - 36px)); height: 100%; height: 100dvh; max-height: none; margin: 0; padding: 0; border: 0; background: var(--chat-side); }
.history-drawer::backdrop { background: #17251eb0; }
@media (max-width: 795px) { .keyboard-hint { display: none; } }
@media (max-width: 760px) {
  .chat-layout { grid-template-columns: minmax(0, 1fr); }
  .desktop-history { display: none; }
  .workspace-header { min-height: 56px; padding: 0 10px; }
  .header-title, .header-actions { gap: 5px; }
  .mobile-menu { display: grid; flex: none; }
  .workspace-label, .breadcrumb-separator { display: none; }
  .live-state { font-size: 11px; white-space: nowrap; }
  .welcome, .transcript { width: calc(100% - 28px); }
  .transcript { padding-top: 21px; }
  .welcome { padding: 24px 0 28px; }
  .welcome-mark { width: 48px; height: 48px; margin-bottom: 13px; }
  .welcome p { margin-bottom: 17px; }
  .suggestions { grid-template-columns: 1fr; gap: 7px; }
  .suggestions button { min-height: 43px; padding: 5px 9px; }
  .suggestion-icon { width: 30px; height: 30px; }
  .composer-area { padding: 6px 12px max(12px, env(safe-area-inset-bottom)); }
  .composer { padding: 8px; }
  .composer textarea { font-size: 16px; min-height: 35px; }
  .keyboard-hint { display: none; }
  .composer-toolbar { justify-content: flex-end; }
  .chat-notice { width: calc(100% - 24px); }
}
@media (max-height: 440px) {
  .welcome { justify-content: flex-start; }
}
@media (prefers-reduced-motion: reduce) { .composer { transition: none; } }
</style>

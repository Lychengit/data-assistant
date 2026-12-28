import { downloadSession } from "@/api/http";

type SavePicker = (options: { suggestedName: string }) => Promise<{ createWritable: () => Promise<WritableStream<Uint8Array>> }>;

/** Keep the authenticated download streamed when the browser supports saving to a file. */
export async function downloadFile(path: string, fileName: string, nativeStream = false): Promise<void> {
  const session = downloadSession();
  const picker = (window as Window & { showSaveFilePicker?: SavePicker }).showSaveFilePicker;
  const handle = picker ? await picker({ suggestedName: fileName }) : null;
  session.check();
  const abort = new AbortController();
  const unsubscribe = session.onChange(() => abort.abort());
  try {
    const response = await session.fetch(path, abort.signal);
    if (handle && response.body) {
      await response.body.pipeTo(await handle.createWritable(), { signal: abort.signal });
      session.check();
      return;
    }
    if (nativeStream && response.body && window.isSecureContext && "serviceWorker" in navigator) {
      const worker = await downloadWorker(abort.signal);
      if (worker) {
        await streamDownload(response, fileName, abort.signal, worker);
        session.check();
        return;
      }
    }
    const blob = await response.blob();
    session.check();
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = fileName;
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  } finally {
    unsubscribe();
  }
}

async function downloadWorker(signal: AbortSignal): Promise<ServiceWorker | null> {
  try {
    const registration = await navigator.serviceWorker.register("/assistant-stream-download.js", {
      scope: "/__assistant_download__/"
    });
    const worker = registration.active ?? registration.installing ?? registration.waiting;
    if (!worker) return null;
    if (worker.state !== "activated") {
      await new Promise<void>((resolve, reject) => {
        const timeout = setTimeout(() => finish(new Error("浏览器无法启动文件下载")), 10000);
        const abort = () => finish(new DOMException("下载已中断", "AbortError"));
        const changed = () => {
          if (worker.state === "activated") finish();
          else if (worker.state === "redundant") finish(new Error("浏览器无法启动文件下载"));
        };
        const finish = (error?: Error) => {
          clearTimeout(timeout);
          worker.removeEventListener("statechange", changed);
          signal.removeEventListener("abort", abort);
          error ? reject(error) : resolve();
        };
        worker.addEventListener("statechange", changed);
        signal.addEventListener("abort", abort, { once: true });
        if (signal.aborted) abort(); else changed();
      });
    }
    return worker;
  } catch (error) {
    if (signal.aborted) throw error;
    return null;
  }
}

/** 不支持文件保存接口时，将响应流交给浏览器下载器。 */
async function streamDownload(response: Response, name: string, signal: AbortSignal, worker: ServiceWorker): Promise<void> {
  if (signal.aborted) throw new DOMException("下载已中断", "AbortError");
  const reader = response.body!.getReader();
  const channel = new MessageChannel();
  const port = channel.port1;
  const id = crypto.randomUUID();
  let started = false;
  let resolveReady!: () => void;
  let rejectReady!: (error: unknown) => void;
  let resolveDone!: () => void;
  let rejectDone!: (error: unknown) => void;
  const ready = new Promise<void>((resolve, reject) => { resolveReady = resolve; rejectReady = reject; });
  const done = new Promise<void>((resolve, reject) => { resolveDone = resolve; rejectDone = reject; });
  const fail = (error: unknown) => {
    if (started) rejectDone(error); else rejectReady(error);
  };
  const readyTimeout = setTimeout(() => fail(new Error("浏览器无法启动文件下载")), 15000);
  const abort = () => {
    port.postMessage({ type: "error" });
    void reader.cancel().catch(() => {});
    fail(new DOMException("下载已中断", "AbortError"));
  };
  let frame: HTMLIFrameElement | undefined;
  let completed = false;
  signal.addEventListener("abort", abort, { once: true });
  port.onmessage = async event => {
    if (event.data?.type === "ready") {
      clearTimeout(readyTimeout);
      started = true;
      resolveReady();
    } else if (event.data?.type === "pull") {
      try {
        const chunk = await reader.read();
        if (chunk.done) port.postMessage({ type: "end" });
        else port.postMessage({ type: "chunk", value: chunk.value }, [chunk.value.buffer]);
      } catch (error) {
        port.postMessage({ type: "error" });
        fail(error);
      }
    } else if (event.data?.type === "finished") {
      resolveDone();
    } else if (event.data?.type === "cancel") {
      void reader.cancel().catch(() => {});
      fail(new Error("浏览器下载已取消"));
    }
  };
  port.onmessageerror = () => fail(new Error("浏览器下载连接失败"));
  try {
    worker.postMessage({ id, name }, [channel.port2]);
    await ready;
    if (signal.aborted) throw new DOMException("下载已中断", "AbortError");
    frame = document.createElement("iframe");
    frame.hidden = true;
    frame.src = `/__assistant_download__/${id}`;
    document.body.appendChild(frame);
    await done;
    completed = true;
  } finally {
    frame?.remove();
    clearTimeout(readyTimeout);
    signal.removeEventListener("abort", abort);
    port.close();
    if (!completed) await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

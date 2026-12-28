/* 仅接管专用下载路径。文件内容经消息端口按需传输，不保存令牌或文件。 */
const sessions = new Map();
const prefix = "/__assistant_download__/";

self.addEventListener("install", event => event.waitUntil(self.skipWaiting()));
self.addEventListener("activate", event => event.waitUntil(self.clients.claim()));

self.addEventListener("message", event => {
  const { id, name } = event.data ?? {};
  const port = event.ports[0];
  if (!port || !/^[0-9a-f-]{36}$/.test(id) || typeof name !== "string" || sessions.has(id)) return;
  let finish;
  const lifetime = new Promise(resolve => { finish = resolve; });
  const timer = setTimeout(() => {
    sessions.delete(id);
    port.postMessage({ type: "cancel" });
    port.close();
    finish();
  }, 60000);
  sessions.set(id, { port, name, timer, finish });
  event.waitUntil(lifetime);
  port.postMessage({ type: "ready" });
});

self.addEventListener("fetch", event => {
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin || !url.pathname.startsWith(prefix)) return;
  const id = url.pathname.slice(prefix.length);
  const session = sessions.get(id);
  if (!session || event.request.method !== "GET") {
    event.respondWith(new Response(null, { status: 404 }));
    return;
  }
  sessions.delete(id);
  clearTimeout(session.timer);
  const { port } = session;
  let pending;
  let closed = false;
  const finish = () => {
    if (closed) return;
    closed = true;
    port.close();
    session.finish();
  };
  const body = new ReadableStream({
    start(controller) {
      port.onmessage = event => {
        const message = event.data;
        if (message?.type === "chunk" && pending) {
          controller.enqueue(message.value);
          pending.resolve();
          pending = undefined;
        } else if (message?.type === "end" && pending) {
          controller.close();
          pending.resolve();
          pending = undefined;
          port.postMessage({ type: "finished" });
          finish();
        } else if (message?.type === "error") {
          controller.error(new Error("下载中断"));
          if (pending) pending.reject(new Error("下载中断"));
          pending = undefined;
          finish();
        }
      };
    },
    pull() {
      return new Promise((resolve, reject) => {
        pending = { resolve, reject };
        port.postMessage({ type: "pull" });
      });
    },
    cancel() {
      port.postMessage({ type: "cancel" });
      if (pending) pending.resolve();
      pending = undefined;
      finish();
    }
  });
  const safeName = encodeURIComponent(session.name).replace(/['()*]/g, c => "%" + c.charCodeAt(0).toString(16).toUpperCase());
  const headers = new Headers({
    "Content-Type": "application/octet-stream",
    "Content-Disposition": "attachment; filename*=UTF-8''" + safeName,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff"
  });
  event.respondWith(new Response(body, { headers }));
});

import { auth, ensureFreshToken } from "@/stores/auth";

type SavePicker = (options: { suggestedName: string }) => Promise<{ createWritable: () => Promise<WritableStream<Uint8Array>> }>;

/** Keep the authenticated download streamed when the browser supports saving to a file. */
export async function downloadFile(path: string, fileName: string): Promise<void> {
  const picker = (window as Window & { showSaveFilePicker?: SavePicker }).showSaveFilePicker;
  const handle = picker ? await picker({ suggestedName: fileName }) : null;
  if (!await ensureFreshToken() || !auth.token) throw new Error("登录已过期，请重新登录");
  const response = await fetch(path, { headers: { Authorization: `Bearer ${auth.token}` }, credentials: "same-origin" });
  if (!response.ok) throw new Error("原文件不可访问或下载失败");
  if (handle && response.body) {
    await response.body.pipeTo(await handle.createWritable());
    return;
  }
  const blob = await response.blob();
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = fileName;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

import MarkdownIt from "markdown-it";

const markdown = new MarkdownIt({ html: false, breaks: true, linkify: true });
const externalLink = markdown.renderer.rules.link_open;
markdown.renderer.rules.link_open = (tokens, index, options, env, renderer) => {
  // 新标签打开链接，保留当前对话和正在接收的流。
  tokens[index].attrSet("target", "_blank");
  tokens[index].attrSet("rel", "noopener noreferrer");
  return externalLink?.(tokens, index, options, env, renderer) ?? renderer.renderToken(tokens, index, options);
};
// 模型文本里的图片只渲染说明。服务端返回的图表由独立的附件区展示。
markdown.renderer.rules.image = (tokens, index) => markdown.utils.escapeHtml(tokens[index].content);

export function renderChatMarkdown(text: string): string {
  return markdown.render(text);
}

export function webLink(value: unknown): string {
  if (typeof value !== "string") return "";
  const url = value.trim();
  return /^(?:https?:\/\/[^/\s\\]+|\/(?![\/\\]))/i.test(url) && !/[\\\s]/.test(url) ? url : "";
}

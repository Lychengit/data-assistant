"""Adapt text documents to the PageIndex 0.8.3 local storage contract."""
from datetime import datetime, timezone
import json
import uuid

from pageindex import md_to_tree
from pageindex.local_store import DocStore


SOURCE_SUFFIXES = {"pdf": ".pdf", "xmind": ".xmind", "markdown": ".md"}


class InvalidSource(ValueError):
    """The document cannot be indexed and no index was written."""


# 读取已解析的画布，将节点路径和备注重建为 PageIndex 可检索的内容树。
def xmind_tree(path):
    root = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(root, dict) or root.get("format") != "xmind-structure-v1":
        raise InvalidSource("unknown XMind parse format")
    tree = []
    for sheet in root.get("sheets", []):
        stack = []
        roots = []
        for item in sheet["nodes"]:
            parts = item["path"]
            del stack[len(parts)-1:]
            node = item["source"]
            notes = node.get("notes")
            plain = notes.get("plain") if isinstance(notes, dict) else None
            text = plain.get("content") if isinstance(plain, dict) else None
            title = " / ".join(part for part in parts if part)
            entry = {"title": title or "未命名节点", "text": text if isinstance(text, str) else "", "nodes": []}
            (stack[-1]["nodes"] if stack else roots).append(entry)
            stack.append(entry)
        if roots:
            tree.append({"title": sheet["source"].get("title") or "画布", "nodes": roots})
    return tree


# 按 Markdown 标题层级生成结构树，保留原文片段。
async def markdown_tree(path):
    result = await md_to_tree(path, if_add_node_text="yes")
    nodes = result["structure"]
    # md_to_tree starts at the first heading. Preserve introductory text and
    # headingless notes so all original text remains retrievable.
    line_count = nodes[0]["line_num"] - 1 if nodes else result["line_count"]
    if line_count:
        with path.open(encoding="utf-8-sig") as source:
            prefix = "".join(line for _, line in zip(range(line_count), source)).strip()
        if prefix:
            nodes.insert(0, {"title": "正文开头" if nodes else "正文", "text": prefix})
    return nodes


# 在当前库目录写 SDK 可读的索引结构，元数据登记原资料与本次索引任务。
def save_tree(directory, metadata, nodes):
    document_id, source_format = metadata["document_id"], metadata["source_format"]
    pages = []

    def encode(node):
        title = node["title"]
        text = node.get("text", "").strip()
        raw = (title + "\n\n" + text).strip()
        start = len(pages) + 1
        # The SDK addresses content by page number. For text documents these
        # numbers are internal block offsets and must not be exposed as PDF pages.
        for offset in range(0, len(raw), 4000):
            pages.append({"page_index": len(pages) + 1, "markdown": raw[offset:offset + 4000]})
        children = [encode(child) for child in node.get("nodes", [])]
        return {"title": title, "node_id": f"{start:04d}", "start_index": start,
                "end_index": len(pages), "nodes": children}

    tree = [encode(node) for node in nodes]
    if not pages:
        raise InvalidSource("no indexable text")
    headings = [heading["title"][:80] for node in tree[:4] for heading in [node, *node["nodes"][:2]]]
    index_id = "pi-" + uuid.uuid4().hex
    store = DocStore(str(directory))
    with store.lock():
        store.save_document(index_id, {
            "id": index_id,
            "name": document_id + SOURCE_SUFFIXES[source_format],
            "description": " / ".join(headings),
            "status": "completed",
            "createdAt": datetime.now(timezone.utc).isoformat(),
            "pageNum": len(pages),
            "folderId": None,
            "metadata": metadata,
            "mode": "flash",
        }, tree, pages)
    return index_id

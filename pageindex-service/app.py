"""Private PageIndex adapter. Access decisions belong to the knowledge service."""
import asyncio
import base64
from contextlib import asynccontextmanager
import hashlib
import hmac
import logging
import json
import os
from pathlib import Path
import re
import tempfile
import time
import uuid

import httpx
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from pageindex import PageIndexClient, PageIndexLocalClient
from pageindex.errors import PageIndexAPIError
import redis.asyncio as redis
from structured_index import InvalidSource, SOURCE_SUFFIXES, markdown_tree, save_tree, xmind_tree

log = logging.getLogger("knowledge.pageindex")
LIBRARY = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}\Z")
INDEX_ID = re.compile(r"pi-[a-f0-9]{32}\Z")
SECRET = os.environ.get("KNOWLEDGE_PAGE_SECRET", "")
SOURCE_SECRET = os.environ.get("KNOWLEDGE_PAGE_SOURCE_SECRET", "")
SOURCE_URL = os.environ.get("KNOWLEDGE_PAGE_SOURCE_URL", "").rstrip("/")
STORE = os.environ.get("KNOWLEDGE_PAGE_STORE", "")
REDIS_URL = os.environ.get("KNOWLEDGE_REDIS_URL", "redis://localhost:6379/0")


@asynccontextmanager
async def lifespan(app):
    if not SECRET.strip() or not SOURCE_SECRET.strip() or not SOURCE_URL or not STORE:
        raise RuntimeError("PageIndex 服务配置不完整")
    Path(STORE).mkdir(parents=True, exist_ok=True)
    app.state.redis = redis.from_url(REDIS_URL, decode_responses=True)
    await app.state.redis.ping()
    # Local SDK persistence does not provide a verified distributed write lock.
    app.state.lock = asyncio.Lock()
    try:
        yield
    finally:
        await app.state.redis.aclose()


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.get("/health")
async def health():
    return {"ready": True}


async def authorized(request, raw):
    timestamp = request.headers.get("x-timestamp", "")
    nonce = request.headers.get("x-nonce", "")
    if (request.headers.get("x-api-key") != "knowledge-service" or not timestamp.isdigit()
            or not re.fullmatch(r"[a-f0-9]{32}", nonce) or request.url.query
            or abs(int(time.time()) - int(timestamp)) > 300):
        return False
    canonical = "\n".join(("v1", "POST", request.url.path, "", timestamp, nonce, hashlib.sha256(raw).hexdigest()))
    expected = "v1:" + base64.b64encode(hmac.new(SECRET.encode(), canonical.encode(), hashlib.sha256).digest()).decode()
    if not hmac.compare_digest(expected, request.headers.get("x-signature", "")):
        return False
    return bool(await app.state.redis.set("knowledge:page:nonce:" + nonce, "1", ex=600, nx=True))


def library_for(body):
    if not isinstance(body, dict) or not LIBRARY.fullmatch(str(body.get("library", ""))):
        raise ValueError("invalid library")
    return body["library"]


def parse(body):
    library = library_for(body)
    cfg = body.get("model")
    if not isinstance(cfg, dict) or any(not isinstance(cfg.get(k), str) or not cfg[k].strip() for k in ("name", "base_url", "api_key")):
        raise ValueError("invalid model")
    return library, cfg


def library_directory(library):
    return Path(STORE) / ("kb_" + library.encode("utf-8").hex())


# 只将当前知识库的本地索引目录和本次模型配置交给 PageIndex 客户端。
def client_for(library, cfg):
    model = cfg["name"] if cfg["name"].startswith("openai/") else "openai/" + cfg["name"]
    backend = {"api_key": cfg["api_key"], "api_base": cfg["base_url"]}
    directory = library_directory(library)
    return PageIndexClient(storage_path=str(directory), index_model=model, summary_model=model,
                           chat_model=model, index_backend=backend, chat_backend=backend, optimize="off")


def signed_source_headers(path, body):
    timestamp = str(int(time.time()))
    nonce = uuid.uuid4().hex
    canonical = "\n".join(("v1", "POST", path, "", timestamp, nonce, hashlib.sha256(body).hexdigest()))
    sig = base64.b64encode(hmac.new(SOURCE_SECRET.encode(), canonical.encode(), hashlib.sha256).digest()).decode()
    return {"X-Api-Key": "pageindex-service", "X-Timestamp": timestamp, "X-Nonce": nonce,
            "X-Signature": "v1:" + sig, "Content-Type": "application/json"}


def documents(client, size=200):
    offset = 0
    while True:
        result = client.list_documents(limit=size, offset=offset)
        batch = result["documents"]
        yield from batch
        offset += len(batch)
        if not batch or offset >= result["total"]:
            return


def index_task_id(body):
    value = body.get("taskId")
    if value is not None and (not isinstance(value, str) or not re.fullmatch(r"[1-9][0-9]{0,18}", value)):
        raise ValueError("invalid indexing task ID")
    return value


# 从 SDK 目录按资料 ID 和可选任务编号找回完整索引；优先复用指定索引号，找不到时再从匹配项中选择。
def completed_index(client, document_id, task_id=None, preferred=None):
    matches = []
    for entry in documents(client):
        metadata = entry.get("metadata") or {}
        if metadata.get("document_id") != document_id:
            continue
        if task_id is not None and metadata.get("index_task_id") != task_id:
            continue
        index_id = entry["id"]
        if entry.get("status") != "completed" or not INDEX_ID.fullmatch(index_id):
            raise RuntimeError("PageIndex index is not complete")
        matches.append(index_id)
    if preferred in matches:
        return preferred
    return min(matches, default=None)


def document_source(item):
    metadata = item["metadata"]
    document_id = str(uuid.UUID(str(metadata["document_id"])))
    source_format = metadata.get("source_format", "pdf")
    if source_format not in SOURCE_SUFFIXES:
        raise ValueError("unknown document format")
    return document_id, source_format


def inspected_sources(client, messages):
    """Extract the documents exposed by the SDK's local tool transcript."""
    if not isinstance(messages, list):
        return [], set(), False
    calls, responses, sources, read_indexes = {}, set(), set(), set()
    complete = True
    for message in messages:
        if not isinstance(message, dict):
            complete = False
            continue
        for call in message.get("tool_calls") or []:
            try:
                fn = call["function"]
                calls[call["id"]] = (fn["name"], json.loads(fn.get("arguments") or "{}"))
            except (KeyError, TypeError, ValueError):
                complete = False
        if message.get("role") != "tool":
            continue
        call_id = message.get("tool_call_id")
        if call_id not in calls:
            complete = False
            continue
        responses.add(call_id)
        name, args = calls[call_id]
        try:
            content = message.get("content")
            if isinstance(content, list):
                if len(content) != 1 or not isinstance(content[0], dict) or content[0].get("type") != "text":
                    complete = False
                    continue
                content = content[0].get("text")
            result = json.loads(content or "")
            if not isinstance(result, dict) or result.get("success") is not True:
                complete = False
                continue
            if name == "browse_documents":
                if not isinstance(result.get("documents"), list):
                    complete = False
                    continue
                for item in result["documents"]:
                    document_id, _ = document_source(item)
                    sources.add(document_id)
            elif name in ("get_document", "get_document_structure", "get_page_content"):
                doc_name = args["doc_name"]
                indexed = client.get_document(client.get_document_id(doc_name))
                document_id, _ = document_source(indexed)
                if indexed.get("name") != doc_name:
                    complete = False
                    continue
                sources.add(document_id)
                read_indexes.add(indexed["id"])
            else:
                complete = False
        except (KeyError, TypeError, ValueError, PageIndexAPIError):
            complete = False
    return (["doc_" + uuid.UUID(value).hex for value in sorted(sources)], read_indexes,
            bool(calls) and complete and set(calls) == responses)


@app.post("/internal/index")
async def index(request: Request):
    raw = await request.body()
    if not await authorized(request, raw):
        return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        library, cfg = parse(body)
        document_id = str(uuid.UUID(str(body.get("documentId", ""))))
        task_id = index_task_id(body)
        async with app.state.lock:
            client = client_for(library, cfg)
            # 先找本次资料已完成的索引，已经建成且回执丢失时可直接复用。
            old = await asyncio.to_thread(completed_index, client, document_id, task_id)
            if old:
                return {"status": "indexed", "indexId": old}
            # 通过签名的 Java 来源接口流式下载原资料或标准化产物，临时文件仅供本次建索引。
            path = "/internal/page-source"
            payload = json.dumps({"library": library, "documentId": document_id}, separators=(",", ":")).encode()
            with tempfile.TemporaryDirectory(prefix="pageindex-") as tmp:
                async with httpx.AsyncClient(timeout=httpx.Timeout(60, read=600), trust_env=False) as http:
                    async with http.stream("POST", SOURCE_URL + path, content=payload,
                                           headers=signed_source_headers(path, payload)) as response:
                        response.raise_for_status()
                        source_format = {"application/pdf": "pdf", "application/octet-stream": "pdf",
                                         "application/json": "xmind", "text/markdown": "markdown"}.get(
                            response.headers.get("content-type", "").split(";", 1)[0].lower())
                        if not source_format:
                            raise InvalidSource("unsupported source format")
                        source = Path(tmp) / (document_id + SOURCE_SUFFIXES[source_format])
                        with source.open("wb") as target:
                            async for chunk in response.aiter_bytes():
                                target.write(chunk)
                metadata = {"document_id": document_id, "source_format": source_format}
                if task_id is not None:
                    metadata["index_task_id"] = task_id
                # PDF 走 SDK 直接导入，XMind 和 Markdown 生成树后写入同库目录。
                if source_format == "pdf":
                    try:
                        result = await asyncio.to_thread(client.submit_document, str(source), metadata=metadata)
                    except PageIndexAPIError as exc:
                        # In 0.8.3 these input errors occur before the SDK writes an index.
                        if str(exc).startswith(("Failed to submit document: could not read PDF:",
                                                "Failed to submit document: PDF has no content.")):
                            raise InvalidSource("unreadable or textless PDF") from exc
                        raise
                    index_id = result["doc_id"]
                else:
                    nodes = (await asyncio.to_thread(xmind_tree, source) if source_format == "xmind"
                             else await markdown_tree(source))
                    index_id = await asyncio.to_thread(save_tree, library_directory(library), metadata, nodes)
            return {"status": "indexed", "indexId": index_id}
    except (InvalidSource, UnicodeDecodeError, json.JSONDecodeError):
        return {"status": "invalid_source"}
    except httpx.HTTPStatusError as e:
        log.warning("PageIndex source request failed: status=%s", e.response.status_code)
        return JSONResponse({"error": "source_unavailable"}, status_code=500)
    except Exception as e:
        log.warning("PageIndex indexing failed: %s", type(e).__name__)
        return JSONResponse({"error": "index_failed"}, status_code=500)


@app.post("/internal/lookup")
async def lookup_document(request: Request):
    raw = await request.body()
    if not await authorized(request, raw):
        return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        library = library_for(body)
        document_id = str(uuid.UUID(str(body.get("documentId", ""))))
        task_id = index_task_id(body)
        if_idle = body.get("ifIdle") is True
        if if_idle and app.state.lock.locked():
            return {"status": "busy"}
        async with app.state.lock:
            client = PageIndexLocalClient(storage_path=str(library_directory(library)))
            index_id = await asyncio.to_thread(completed_index, client, document_id, task_id, body.get("preferredIndexId"))
        return {"status": "found" if index_id else "missing", "indexId": index_id}
    except Exception as e:
        log.warning("PageIndex lookup failed: %s", type(e).__name__)
        return JSONResponse({"error": "lookup_failed"}, status_code=500)


@app.post("/internal/cleanup-status")
@app.post("/internal/delete")
async def delete_document(request: Request):
    raw = await request.body()
    if not await authorized(request, raw):
        return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        check_only = request.url.path == "/internal/cleanup-status"
        library = library_for(body)
        document_id = str(uuid.UUID(str(body.get("documentId", ""))))
        index_id = body.get("indexId")
        keep_id = body.get("keepIndexId")
        if not isinstance(index_id, str) or not INDEX_ID.fullmatch(index_id):
            raise ValueError("missing trusted PageIndex ID")
        if keep_id is not None and (not isinstance(keep_id, str) or not INDEX_ID.fullmatch(keep_id) or keep_id == index_id):
            raise ValueError("invalid retained PageIndex ID")
        # PageIndex 0.8.3 may remove doc.json before failing to remove other
        # files. The caller must persist the trusted index ID before deletion so
        # retries can find the same local SDK directory even without metadata.
        directory = library_directory(library) / "docs" / index_id
        if (check_only or body.get("ifIdle") is True) and app.state.lock.locked():
            return {"status": "busy"}
        async with app.state.lock:
            client = PageIndexLocalClient(storage_path=str(library_directory(library)))
            if keep_id is not None:
                try:
                    keep = await asyncio.to_thread(client.get_document, keep_id)
                except PageIndexAPIError as e:
                    if "document not found" not in str(e).lower():
                        raise
                    return {"status": "keep_unavailable"}
                if keep.get("status") != "completed" or (keep.get("metadata") or {}).get("document_id") != document_id:
                    return {"status": "keep_unavailable"}
            try:
                indexed = await asyncio.to_thread(client.get_document, index_id)
            except PageIndexAPIError as e:
                if "document not found" not in str(e).lower():
                    raise
            else:
                if (indexed.get("metadata") or {}).get("document_id") != document_id:
                    raise RuntimeError("PageIndex document belongs to another source")
            if check_only:
                try:
                    directory.lstat()
                    return {"status": "present"}
                except FileNotFoundError:
                    return {"status": "deleted"}
            try:
                await asyncio.to_thread(client.delete_document, index_id)
            except PageIndexAPIError as e:
                if "document not found" not in str(e).lower():
                    raise
            # SDK delete ignores errors from rmtree; never treat a remaining
            # directory as successful cleanup, including on a repeated call.
            try:
                directory.lstat()
            except FileNotFoundError:
                pass
            else:
                raise RuntimeError("PageIndex document files remain")
        return {"status": "deleted"}
    except Exception as e:
        log.warning("PageIndex deletion failed: %s", type(e).__name__)
        return JSONResponse({"error": "delete_failed"}, status_code=500)


@app.post("/internal/completed-indexes")
async def completed_indexes(request: Request):
    raw = await request.body()
    if not await authorized(request, raw):
        return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        library = library_for(body)
        offset = body.get("offset", 0)
        if type(offset) is not int or offset < 0:
            raise ValueError("invalid index list offset")
        if app.state.lock.locked():
            return {"status": "busy"}
        async with app.state.lock:
            client = PageIndexLocalClient(storage_path=str(library_directory(library)))
            result = await asyncio.to_thread(client.list_documents, limit=200, offset=offset)
        batch = result["documents"]
        indexes = []
        for item in batch:
            index_id = item.get("id")
            if item.get("status") != "completed" or not isinstance(index_id, str) or not INDEX_ID.fullmatch(index_id):
                continue
            try:
                document_id, _ = document_source(item)
            except (KeyError, TypeError, ValueError):
                continue
            indexes.append({"documentId": document_id, "indexId": index_id})
        end = offset + len(batch)
        return {"status": "ok", "indexes": indexes,
                "nextOffset": end if batch and end < result["total"] else None}
    except Exception as e:
        log.warning("PageIndex list failed: %s", type(e).__name__)
        return JSONResponse({"error": "list_failed"}, status_code=500)


@app.post("/internal/search")
# 检索按库定位资料；解析 PageIndex 工具记录后，把组件判断和实际读取的证据传给 Java。
async def search(request: Request):
    raw = await request.body()
    if not await authorized(request, raw):
        return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        library, cfg = parse(body)
        query = body.get("query")
        if not isinstance(query, str) or not query.strip() or len(query) > 4000:
            raise ValueError("invalid query")
        async with app.state.lock:
            client = client_for(library, cfg)
            def retrieve():
                response = client.chat(query, citations=True, protocol="chat_completions",
                                       instructions="Include source citations. Page numbers of .xmind and .md documents "
                                                    "are internal content offsets. Do not describe them as original page numbers.")
                choice = response["choices"][0]
                if choice.get("finish_reason") not in ("stop", None):
                    raise RuntimeError("PageIndex answer incomplete")
                answer = choice["message"].get("content") or ""
                observed, read_indexes, trace_complete = inspected_sources(client, response.get("messages"))
                citations = client.get_citations(answer)
                chunks = []
                remaining = 10000
                excerpt_limited = False
                has_structured_source = False
                for citation in citations:
                    if remaining <= 0:
                        trace_complete = False
                        excerpt_limited = True
                        break
                    index_id, page = citation.get("doc_id"), citation.get("page")
                    if not isinstance(index_id, str) or not re.fullmatch(r"pi-[a-f0-9]{32}", index_id) or not isinstance(page, int) or page < 1:
                        trace_complete = False
                        continue
                    indexed = client.get_document(index_id)
                    doc, source_format = document_source(indexed)
                    has_structured_source |= source_format != "pdf"
                    if index_id not in read_indexes:
                        trace_complete = False
                    pages = client.get_page_content(index_id, str(page))
                    has_content = False
                    for record in pages:
                        content = record.get("markdown", "")
                        if isinstance(content, str) and content.strip():
                            has_content = True
                            if remaining <= 0:
                                excerpt_limited = True
                                break
                            excerpt = content[:remaining]
                            if len(content) > remaining:
                                excerpt_limited = True
                                excerpt += "\n（片段已截取，完整内容见原文件）"
                            chunk = {"source": "doc_" + uuid.UUID(doc).hex, "content": excerpt}
                            if source_format == "pdf":
                                chunk["page"] = page
                            chunks.append(chunk)
                            remaining -= min(len(content), remaining)
                    if not has_content:
                        trace_complete = False
                if has_structured_source:
                    answer = re.sub(r"<doc=[^<>]+;page=\d+[^<>]*>|<cite\s[^<>]*>(?:[^<>]*</cite>)?", "", answer)
                return {"status": "success", "chunks": chunks, "judgment": answer,
                        "observedSources": observed, "traceComplete": trace_complete, "excerptLimited": excerpt_limited}
            result = await asyncio.to_thread(retrieve)
        return result
    except Exception as e:
        log.warning("PageIndex retrieval failed: %s", type(e).__name__)
        return JSONResponse({"error": "search_failed"}, status_code=500)

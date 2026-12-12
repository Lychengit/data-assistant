"""Internal LightRAG adapter. Authentication and workspace choice are not model inputs."""
import asyncio
import base64
import hmac
import hashlib
import logging
import os
import re
import time
import uuid
from collections import defaultdict
from contextlib import asynccontextmanager
from pathlib import Path

import numpy as np
import redis.asyncio as redis
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from fastembed import TextEmbedding
from lightrag import LightRAG, QueryParam
from lightrag.llm.openai import openai_complete_if_cache
from lightrag.utils import EmbeddingFunc, Tokenizer
from lightrag.utils import make_relation_chunk_key
from tokenizers import Tokenizer as ModelTokenizer

log = logging.getLogger("knowledge.lightrag")
LIBRARY = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}\Z")
SECRET = os.environ.get("KNOWLEDGE_LR_SHARED_SECRET", "")
WORKDIR = os.environ.get("KNOWLEDGE_LR_WORK_DIR", "./data/lightrag")
MODEL = os.environ.get("KNOWLEDGE_EMBED_MODEL", "BAAI/bge-small-zh-v1.5")
MODEL_DIR = os.environ.get("KNOWLEDGE_EMBED_CACHE", "")
REDIS_URL = os.environ.get("KNOWLEDGE_REDIS_URL", "redis://localhost:6379/0")

@asynccontextmanager
async def lifespan(app):
    if not SECRET.strip():
        raise RuntimeError("缺少知识库内部服务签名密钥")
    if os.environ.get("POSTGRES_WORKSPACE", "").strip():
        raise RuntimeError("POSTGRES_WORKSPACE 会覆盖知识库隔离，不能设置")
    if not MODEL_DIR:
        raise RuntimeError("必须配置本地 embedding 模型缓存目录")
    app.state.redis = redis.from_url(REDIS_URL, decode_responses=True)
    await app.state.redis.ping()
    app.state.model = await asyncio.to_thread(TextEmbedding, model_name=MODEL, cache_dir=MODEL_DIR,
                                               threads=2, local_files_only=True)
    info = next((x for x in TextEmbedding.list_supported_models() if x["model"] == MODEL), None)
    if not info or not info.get("dim") or not hasattr(app.state.model.model, "tokenizer"):
        raise RuntimeError("embedding 模型未提供可用的维度或分词器")
    truncation = app.state.model.model.tokenizer.truncation or {}
    max_tokens = truncation.get("max_length")
    if not isinstance(max_tokens, int) or max_tokens <= 64:
        raise RuntimeError("无法确定 embedding 模型的输入长度")
    app.state.embedding_dim = info["dim"]
    app.state.max_tokens = max_tokens
    app.state.chunk_tokens = min(400, max_tokens - 32)
    app.state.tokenizer = ModelTokenizer.from_str(app.state.model.model.tokenizer.to_str())
    app.state.tokenizer.no_truncation()
    app.state.tokenizer.no_padding()
    app.state.write_locks = defaultdict(lambda: asyncio.BoundedSemaphore(1))
    Path(WORKDIR).mkdir(parents=True, exist_ok=True)
    try:
        yield
    finally:
        await app.state.redis.aclose()

app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

@app.get("/health")
async def health():
    return {"ready": True}

async def authorized(request: Request, raw: bytes):
    key = request.headers.get("x-api-key", "")
    timestamp = request.headers.get("x-timestamp", "")
    nonce = request.headers.get("x-nonce", "")
    supplied = request.headers.get("x-signature", "")
    if key != "knowledge-service" or not timestamp.isdigit() or not re.fullmatch(r"[a-f0-9]{32}", nonce):
        return False
    if abs(int(time.time()) - int(timestamp)) > 300:
        return False
    if request.url.query:
        return False
    canonical = "\n".join(("v1", "POST", request.url.path, "", timestamp, nonce, hashlib.sha256(raw).hexdigest()))
    expected = "v1:" + base64.b64encode(hmac.new(SECRET.encode(), canonical.encode(), hashlib.sha256).digest()).decode()
    if not hmac.compare_digest(expected, supplied):
        return False
    return bool(await app.state.redis.set("knowledge:lr:nonce:" + nonce, "1", ex=600, nx=True))

class BgeTokenizer(Tokenizer):
    def __init__(self, tokenizer): self.tokenizer = tokenizer
    def encode(self, text): return self.tokenizer.encode(text, add_special_tokens=False).ids
    def decode(self, tokens): return self.tokenizer.decode(tokens, skip_special_tokens=True)

async def embedding(texts, context="document"):
    def run():
        values = app.state.model.query_embed(texts) if context == "query" else app.state.model.embed(texts)
        return np.asarray(list(values), dtype=np.float32)
    return await asyncio.to_thread(run)

def workspace_for(body):
    if not isinstance(body, dict) or not LIBRARY.fullmatch(str(body.get("library", ""))):
        raise ValueError("invalid library")
    # Hex encoding is reversible and distinguishes case-sensitive library codes.
    return "kb_" + body["library"].encode("utf8").hex()

def parse_payload(body):
    workspace = workspace_for(body)
    cfg = body.get("model")
    if not isinstance(cfg, dict) or any(not isinstance(cfg.get(k), str) or not cfg[k].strip() for k in ("name", "base_url", "api_key")):
        raise ValueError("model missing")
    return workspace, cfg

def rag_for(workspace, cfg):
    async def llm(prompt, system_prompt=None, history_messages=None, **kwargs):
        if cfg is None:
            raise RuntimeError("read-only status request cannot call a language model")
        return await openai_complete_if_cache(cfg["name"], prompt, system_prompt=system_prompt,
            history_messages=history_messages, base_url=cfg["base_url"], api_key=cfg["api_key"], **kwargs)
    return LightRAG(workspace=workspace, working_dir=WORKDIR, kv_storage="PGKVStorage",
        graph_storage="PGTableGraphStorage", doc_status_storage="PGDocStatusStorage", vector_storage="PGVectorStorage",
        embedding_func=EmbeddingFunc(embedding_dim=app.state.embedding_dim,max_token_size=app.state.max_tokens,model_name=MODEL,supports_asymmetric=True,func=embedding),
        llm_model_func=llm, tokenizer=BgeTokenizer(app.state.tokenizer), chunk_token_size=app.state.chunk_tokens,
        chunk_overlap_token_size=min(40, app.state.chunk_tokens // 10), enable_llm_cache=False, enable_llm_cache_for_entity_extract=False)

# 每次打开指定知识库的存储，核对 SDK 各后端沿用了相同工作区。操作后释放存储连接。
async def with_rag(workspace, cfg, action):
    rag = rag_for(workspace, cfg)
    try:
        await rag.initialize_storages()
        for store in (rag.full_docs, rag.doc_status, rag.chunks_vdb, rag.chunk_entity_relation_graph):
            if store.workspace != workspace:
                raise RuntimeError("workspace override detected")
        return await action(rag)
    finally:
        await rag.finalize_storages()


# 同进程同库写操作互斥。状态恢复可先观察是否忙，查询走独立读取路径。
async def with_workspace_write(workspace, cfg, action, *, if_idle=False):
    # This lock coordinates writes within one adapter process.
    lock = app.state.write_locks[workspace]
    if if_idle and lock.locked():
        return {"status": "busy"}
    async with lock:
        return await with_rag(workspace, cfg, action)


async def graph_evidence(rag, tracking, key, chunk_cache, retrieved):
    """Check all origins and select one tracked excerpt per source for the response."""
    # 用 LightRAG 自己的关系或实体来源记录获取片段 ID，再核对片段所属的原始文档。
    row = await tracking.get_by_id(key)
    if not isinstance(row, dict) or not isinstance(row.get("chunk_ids"), list):
        return None
    chunk_ids = row["chunk_ids"]
    if not chunk_ids or row.get("count") != len(chunk_ids) or any(not isinstance(i, str) or not i for i in chunk_ids):
        return None
    by_source = {}
    for chunk_id in dict.fromkeys(chunk_ids):
        if chunk_id not in chunk_cache:
            chunk_cache[chunk_id] = await rag.text_chunks.get_by_id(chunk_id)
        chunk = chunk_cache[chunk_id]
        if not isinstance(chunk, dict):
            return None
        doc = chunk.get("full_doc_id")
        # 原文 ID 必须与该片段保存的来源字段匹配，供 Java 知识库服务复核当前有效版本。
        if not isinstance(doc, str) or not re.fullmatch(r"doc_[a-f0-9]{32}", doc) or chunk.get("file_path") != doc:
            return None
        content = chunk.get("content")
        if not isinstance(content, str) or not content.strip():
            return None
        current = by_source.get(doc)
        if current is None or (retrieved.get(current["chunkId"]) != doc and retrieved.get(chunk_id) == doc):
            by_source[doc] = {"source": doc, "chunkId": chunk_id, "content": content}
    return by_source

async def read_document_status(rag, source):
    record = await rag.doc_status.get_by_id(source)
    if record is None:
        if await duplicate_record_ids(rag, source, first_only=True):
            return {"status": "found", "documentStatus": "duplicate"}
        return {"status": "not_found"}
    value = record.get("status")
    value = getattr(value, "value", value)
    if not isinstance(value, str) or not value:
        raise RuntimeError("document status unavailable")
    return {"status": "found", "documentStatus": value.lower()}


async def duplicate_record_ids(rag, source, *, first_only=False):
    # The SDK gives duplicate records their own IDs, with the original source as file_path.
    duplicates = []
    page = 1
    while True:
        rows, total = await rag.doc_status.get_docs_paginated(page=page, page_size=200, sort_field="id", sort_direction="asc")
        for entry_id, entry in rows:
            if entry.file_path == source and (entry.metadata or {}).get("is_duplicate"):
                duplicates.append(entry_id)
                if first_only:
                    return duplicates
        if page * 200 >= total:
            break
        if not rows:
            raise RuntimeError("incomplete LightRAG document listing")
        page += 1
    return duplicates


async def purge_document_indexes(rag, source, *, allow_changes):
    duplicates = await duplicate_record_ids(rag, source)
    if not allow_changes:
        return not duplicates and await rag.doc_status.get_by_id(source) is None
    for entry_id in dict.fromkeys([*duplicates, source]):
        result = await rag.adelete_by_doc_id(entry_id)
        if result.status not in ("success", "not_found"):
            raise RuntimeError("LightRAG deletion did not complete")
    return True


@app.post("/internal/status")
async def document_status(request: Request):
    raw = await request.body()
    if not await authorized(request, raw): return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        workspace = workspace_for(body)
        source = "doc_" + uuid.UUID(str(body.get("documentId", ""))).hex
        # Read only the SDK's status store so a long index does not block observation.
        rag = rag_for(workspace, None)
        try:
            await rag.doc_status.initialize()
            if rag.doc_status.workspace != workspace:
                raise RuntimeError("workspace override detected")
            return await read_document_status(rag, source)
        finally:
            await rag.doc_status.finalize()
    except Exception as e:
        log.warning("document status request failed: %s", type(e).__name__)
        return JSONResponse({"error": "status_unavailable"}, status_code=500)


@app.post("/internal/recover")
# 先确认该库写入空闲，再调用 LightRAG 队列恢复入口，避免重复提交同一份资料。
async def recover_document(request: Request):
    raw = await request.body()
    if not await authorized(request, raw):
        return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        workspace, cfg = parse_payload(body)
        source = "doc_" + uuid.UUID(str(body.get("documentId", ""))).hex

        async def execute(rag):
            current = await read_document_status(rag, source)
            if current.get("documentStatus") in ("pending", "parsing", "analyzing", "processing"):
                # The SDK resumes pending and interrupted documents in this workspace.
                await rag.apipeline_process_enqueue_documents()
                current = await read_document_status(rag, source)
            if current.get("documentStatus") == "failed":
                await purge_document_indexes(rag, source, allow_changes=True)
                if (await read_document_status(rag, source))["status"] != "not_found":
                    raise RuntimeError("failed LightRAG document still exists after cleanup")
                return {"status": "failed_cleaned"}
            return current

        return await with_workspace_write(workspace, cfg, execute, if_idle=True)
    except Exception as e:
        log.warning("document recovery request failed: %s", type(e).__name__)
        return JSONResponse({"error": "recovery_failed"}, status_code=500)


@app.post("/internal/index")
async def index(request: Request):
    raw=await request.body()
    if not await authorized(request,raw): return JSONResponse({"error":"unauthorized"},status_code=401)
    try:
        body=await request.json(); workspace,cfg=parse_payload(body)
        document_id=uuid.UUID(str(body.get("documentId", "")))
        content=body.get("text")
        if not isinstance(content,str) or not content.strip(): raise ValueError("empty document")
        source="doc_"+document_id.hex
        async def execute(rag):
            prior=await rag.doc_status.get_by_id(source)
            if prior is None and await duplicate_record_ids(rag, source, first_only=True):
                return {"status":"duplicate","source":source}
            if prior:
                prior_status=str(prior.get("status", "")).lower()
                if prior_status in ("processed","docstatus.processed"):
                    return {"status":"indexed","source":source}
                if prior_status not in ("failed","docstatus.failed"):
                    raise RuntimeError("document already exists in a non-retryable state")
                # Delete only this failed document through the SDK before re-inserting it.
                removed=await rag.adelete_by_doc_id(source)
                if removed.status != "success":
                    raise RuntimeError("failed document cleanup did not complete")
            track=await rag.ainsert(content,ids=source,file_paths=source)
            status=await rag.doc_status.get_by_id(source)
            if status and str(status.get("status", "")).lower() in ("processed","docstatus.processed"):
                return {"status":"indexed","source":source}
            duplicates=await rag.aget_docs_by_track_id(track)
            for entry in duplicates.values():
                metadata=entry.metadata if hasattr(entry,"metadata") else entry.get("metadata",{})
                path=entry.file_path if hasattr(entry,"file_path") else entry.get("file_path")
                if path==source and metadata and metadata.get("is_duplicate"):
                    return {"status":"duplicate","source":source}
            raise RuntimeError("document was not processed")
        return await with_workspace_write(workspace, cfg, execute)
    except Exception as e:
        log.warning("index request failed: %s", type(e).__name__)
        return JSONResponse({"error":"index_failed"},status_code=500)

@app.post("/internal/cleanup-status")
@app.post("/internal/delete")
async def delete_document(request: Request):
    raw = await request.body()
    if not await authorized(request, raw): return JSONResponse({"error": "unauthorized"}, status_code=401)
    try:
        body = await request.json()
        workspace = workspace_for(body)
        check_only = request.url.path == "/internal/cleanup-status"
        cfg = parse_payload(body)[1] if not check_only and "model" in body else None
        source = "doc_" + uuid.UUID(str(body.get("documentId", ""))).hex
        async def execute(rag):
            if not await purge_document_indexes(rag, source, allow_changes=cfg is not None):
                if check_only:
                    return {"status": "present"}
                return JSONResponse({"error": "model_required_for_index_cleanup"}, status_code=503)
            return {"status": "deleted"}
        return await with_workspace_write(workspace, cfg, execute, if_idle=check_only)
    except Exception as e:
        log.warning("delete request failed: %s", type(e).__name__)
        return JSONResponse({"error": "delete_failed"}, status_code=500)

@app.post("/internal/search")
# 检索返回实体、关系与原文片段，并尽量保留每个图谱结果涉及的全部来源。
async def search(request: Request):
    raw=await request.body()
    if not await authorized(request,raw): return JSONResponse({"error":"unauthorized"},status_code=401)
    try:
        body=await request.json(); workspace,cfg=parse_payload(body)
        query=body.get("query")
        if not isinstance(query,str) or not query.strip() or len(query)>4000: raise ValueError("invalid query")
        async def execute(rag):
            result=await rag.aquery_data(query,param=QueryParam(mode="hybrid",top_k=8,chunk_top_k=8,enable_rerank=False))
            if result.get("status") != "success":
                if (result.get("metadata") or {}).get("failure_reason") == "no_results":
                    return {"status":"no_results", "chunks":[], "retrieval":result.get("metadata") or {}}
                raise RuntimeError("retrieval failed")
            data = result.get("data") or {}
            chunks = [{"source": chunk.get("file_path"), "content": chunk.get("content"),
                       "chunkId": chunk.get("chunk_id"), "referenceId": chunk.get("reference_id")}
                      for chunk in data.get("chunks", []) if chunk.get("file_path") and chunk.get("content")]
            retrieved = {chunk["chunkId"]: chunk["source"] for chunk in chunks if isinstance(chunk["chunkId"], str)}
            chunk_cache, supporting_chunks = {}, {}

            async def references(tracking, key):
                evidence = await graph_evidence(rag, tracking, key, chunk_cache, retrieved)
                if not evidence:
                    return {"sources": [], "sourcesComplete": False, "evidenceChunkIds": []}
                sources = sorted(evidence)
                ids = []
                for source in sources:
                    chunk = evidence[source]
                    chunk_id = chunk["chunkId"]
                    if chunk_id not in retrieved:
                        supporting_chunks.setdefault(chunk_id, chunk)
                    ids.append(chunk_id)
                return {"sources": sources, "sourcesComplete": True, "evidenceChunkIds": ids}

            entities, relations = [], []
            for item in data.get("entities", []):
                name = item.get("entity_name")
                if not isinstance(name, str) or not name:
                    continue
                entities.append({"name":name, "entityType":item.get("entity_type"),
                                 "description":item.get("description"), **await references(rag.entity_chunks, name)})
            for item in data.get("relationships", []):
                src, tgt = item.get("src_id"), item.get("tgt_id")
                if not isinstance(src, str) or not src or not isinstance(tgt, str) or not tgt:
                    continue
                relations.append({"sourceEntity":src, "targetEntity":tgt, "description":item.get("description"),
                                  "keywords":item.get("keywords"), "weight":item.get("weight"),
                                  **await references(rag.relation_chunks, make_relation_chunk_key(src, tgt))})
            return {"status":"success", "chunks":chunks, "supportingChunks":list(supporting_chunks.values()),
                    "entities":entities, "relations":relations, "retrieval":result.get("metadata") or {}}
        return await with_rag(workspace,cfg,execute)
    except Exception as e:
        log.warning("search request failed: %s",type(e).__name__)
        return JSONResponse({"error":"search_failed"},status_code=500)

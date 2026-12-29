"""运营管理端接口（需求规格 §2.3）。

- 知识库管理：列表 / 筛选、新增、更新、删除、批量导入导出
- 向量化管理：单条增量（增删改时自动触发）、全量重建
- 数据统计：问答量、回答成功率、拒答次数、Top N 高频问题、未命中问题导出
- 变更审计：记录操作人与操作时间

权限：默认本地演示不校验；配置 `OPS_TOKEN` 后要求请求头 `X-Ops-Token` 一致。
"""

import csv
import io
import json
import logging
import os
from datetime import datetime

from fastapi import APIRouter, Header, HTTPException, Depends, Query
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field
from typing import Literal, Annotated
from uuid import uuid4
from app.security import require_internal, require_operator
from app.jsonl import append, latest

from app.config import settings
from app.deps import knowledge
from app.embedding import embedder
from app.observability import METRICS_DIR, misses, summary, top_questions

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/ai/ops", tags=["ops"], dependencies=[Depends(require_internal)])

AUDIT_FILE = os.path.join(METRICS_DIR, "audit.jsonl")


# ---- 审计（可信 Java 身份；不记录密码、令牌或个人上下文） ----

def _audit(action: str, operator: str, **fields) -> None:
    record = {"at": datetime.now().isoformat(timespec="seconds"),
              "operator": operator, "action": action, **fields}
    try:
        append(AUDIT_FILE, record, sync=True)
    except OSError:
        logger.error("审计日志写入失败")
        # Do not falsely acknowledge an audited action as successful.
        raise HTTPException(503, detail="Audit persistence unavailable")


def audit_list(limit: int = 50) -> list[dict]:
    return latest(AUDIT_FILE, limit)


class _safe_writer:
    def __init__(self, target):
        self.writer = csv.writer(target)
    def writerow(self, values):
        def safe(value):
            text = str(value)
            return "'" + text if text.lstrip().startswith(("=", "+", "-", "@")) or text.startswith(("\t", "\r", "\n")) else text
        return self.writer.writerow([safe(value) for value in values])

# ---- 知识库管理 ----


class KnowledgeUpsert(BaseModel):
    id: str | None = Field(default=None, max_length=80, pattern=r"^[A-Za-z0-9_-]+$")
    shard: Literal["rules", "guides", "faq", "campus", "reference"] = "faq"
    title: str = Field(min_length=1, max_length=200)
    content: str = Field(min_length=1, max_length=8000)
    tags: list[Annotated[str, Field(max_length=80)]] = Field(default_factory=list, max_length=30)
    source: str = Field(default="", max_length=200)
    updated: str = Field(default="", max_length=40)


@router.get("/kb/shards")
def kb_shards():
    return {"success": True, "data": knowledge.shards_info(), "total": knowledge.count()}


@router.get("/kb/entries")
def kb_entries(shard: Literal["rules", "guides", "faq", "campus", "reference"] | None = None, q: str | None = Query(None, max_length=200), limit: int = Query(2000, ge=1, le=2000), offset: int = Query(0, ge=0, le=2000)):
    items = knowledge.list_entries(shard, q)
    return {"success": True, "total": len(items), "data": items[offset:offset+limit]}


@router.post("/kb/entries")
def kb_save(body: KnowledgeUpsert, x_operator: str = Depends(require_operator)):
    doc_id = (body.id or "").strip()
    if not doc_id:
        doc_id = uuid4().hex
    if not body.title.strip():
        raise HTTPException(status_code=400, detail="标题不能为空")

    entry = {
        "id": doc_id,
        "shard": body.shard,
        "title": body.title.strip(),
        "content": body.content,
        "tags": [t.strip() for t in body.tags if t.strip()],
        "source": body.source.strip() or f"{body.shard} 分片",
        "updated": body.updated.strip() or datetime.now().strftime("%Y-%m-%d"),
    }
    _audit("upsert_requested", x_operator, id=doc_id)
    try:
        created = knowledge.upsert(doc_id, entry)
    except ValueError as exc:
        raise HTTPException(400, detail="Invalid knowledge entry") from exc
    _audit("create" if created else "update", x_operator, id=doc_id, title=entry["title"])
    return {"success": True, "created": created, "id": doc_id,
            "message": "知识已保存，索引已增量更新"}


@router.delete("/kb/entries/{doc_id}")
def kb_delete(doc_id: str, x_operator: str = Depends(require_operator)):
    entry = knowledge.entry(doc_id)
    if not entry:
        raise HTTPException(status_code=404, detail="知识条目不存在")
    _audit("delete_requested", x_operator, id=doc_id)
    ok = knowledge.delete(doc_id)
    if not ok:
        raise HTTPException(status_code=404, detail="知识条目不存在")
    _audit("delete", x_operator, id=doc_id, title=entry.get("title", ""))
    return {"success": True, "message": "知识已删除，索引已更新"}


@router.get("/kb/entries.csv")
def kb_export():
    """批量导出知识库（需求 §2.3.1）。"""
    buffer = io.StringIO()
    writer = _safe_writer(buffer)
    writer.writerow(["知识ID", "所属分片", "标题", "正文", "标签", "溯源展示名", "更新时间"])
    for entry in knowledge.all_entries():
        writer.writerow([entry["id"], entry.get("shard", ""), entry["title"],
                         entry["content"].replace("\n", " / "),
                         "|".join(entry.get("tags", [])),
                         entry.get("source", ""), entry.get("updated", "")])
    return StreamingResponse(
        io.BytesIO(buffer.getvalue().encode("utf-8-sig")),
        media_type="text/csv",
        headers={"Content-Disposition": "attachment; filename=knowledge.csv"},
    )


class KnowledgeImport(BaseModel):
    entries: list[KnowledgeUpsert] = Field(min_length=1, max_length=100)


@router.post("/kb/import")
def kb_import(body: KnowledgeImport, x_operator: str = Depends(require_operator)):
    """Validate the complete batch before one atomic catalog commit."""
    entries = []
    for item in body.entries:
        doc_id = (item.id or "").strip() or uuid4().hex
        entries.append((doc_id, {
            "id": doc_id, "shard": item.shard, "title": item.title.strip(),
            "content": item.content, "tags": item.tags,
            "source": item.source or f"{item.shard} 分片",
            "updated": item.updated or datetime.now().strftime("%Y-%m-%d"),
        }))
    _audit("import_requested", x_operator, count=len(entries))
    try:
        imported = knowledge.import_entries(entries)
    except ValueError as exc:
        raise HTTPException(400, detail="Invalid import batch") from exc
    _audit("import", x_operator, count=imported)
    return {"success": True, "imported": imported, "total": knowledge.count()}


@router.post("/kb/reindex")
def kb_reindex(x_operator: str = Depends(require_operator)):
    """全量重建向量索引与 BM25 索引（需求 §2.3.2）。"""
    _audit("reindex_requested", x_operator)
    count = knowledge.rebuild_all()
    _audit("reindex", x_operator, count=count)
    return {"success": True, "count": count, "message": f"已重建索引，共 {count} 条"}


@router.get("/kb/audit")
def kb_audit(limit: int = Query(50, ge=1, le=500)):
    return {"success": True, "data": audit_list(limit)}


# ---- 数据统计 ----


@router.get("/stats/summary")
def stats_summary():
    data = summary()
    data["knowledgeCount"] = knowledge.count()
    data["embeddingMode"] = embedder.mode()
    data["llmMode"] = "api" if settings.llm_enabled else "extractive"
    data["refuseThreshold"] = settings.refuse_threshold
    data["retrieval"] = "BM25 + BGE向量 + RRF" if embedder.mode() == "vector" else "BM25 + 哈希词频（非语义）+ RRF"
    return {"success": True, "data": data}


@router.get("/stats/top-questions")
def stats_top(limit: int = Query(10, ge=1, le=500)):
    return {"success": True, "data": top_questions(limit)}


@router.get("/stats/misses")
def stats_misses(limit: int = Query(50, ge=1, le=500)):
    return {"success": True, "data": misses(limit)}


@router.get("/stats/misses.csv")
def stats_misses_csv(limit: int = Query(200, ge=1, le=500)):
    """未命中问题导出，供人工补充进知识库（需求 §2.3.3）。"""
    buffer = io.StringIO()
    writer = _safe_writer(buffer)
    writer.writerow(["时间", "未命中问题", "最高置信度"])
    for item in misses(limit):
        writer.writerow([item["at"], item["question"], item["confidence"]])
    return StreamingResponse(
        io.BytesIO(buffer.getvalue().encode("utf-8-sig")),
        media_type="text/csv",
        headers={"Content-Disposition": "attachment; filename=misses.csv"},
    )
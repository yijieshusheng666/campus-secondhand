"""RAG 智能问答（需求规格 §2.1）。

流水线：查询预处理 → 混合检索（BM25+向量+RRF+重排）→ 置信度判定 → 生成 → 合规后处理
（强制溯源 / 风险提示 / 模糊引导 / 拒答）。
"""

import logging

from fastapi import APIRouter, Header
from pydantic import BaseModel, Field, ConfigDict
from typing import Literal
from app.personal import is_personal_question, answer_personal

from app.config import settings
from app.deps import knowledge
from app.llm import llm
from app.financial_policy import FINANCIAL_BOUNDARY, financial_text, public_evidence
from app.observability import record_event, trace_span
from app.prompts import (
    RAG_QA,
    REFUSAL_ANSWER,
    build_context,
    build_history_block,
    build_structured_answer,
    pick_fuzzy_hint,
    pick_safety_tip,
    prompt_data,
)

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/ai", tags=["chat"])

EMPTY_ANSWER = "请告诉我你想问什么，比如「怎么退款」「怎么实名认证」「中区在哪面交」。"


# 输入上限。这些值足够容纳任何真实提问，同时挡住「一次塞几十 MB」的资源消耗：
# 问题文本会全量流经 jieba 分词 → BM25 → embedding → LLM，没有上限时
# 一个请求就能把 CPU 与 token 额度吃光（LLM 按 token 计费）。
MAX_QUESTION_LEN = 500
MAX_HISTORY_ITEMS = 12
MAX_HISTORY_ITEM_LEN = 500


class HistoryItem(BaseModel):
    role: Literal["user", "assistant"] = "user"
    content: str = Field(default="", max_length=MAX_HISTORY_ITEM_LEN)


class ChatRequest(BaseModel):
    # 检索结果会被拼进 prompt，用户输入又会进检索，二者没有隔离手段，
    # 长度上限是这里唯一能稳稳兜住的防线（见 prompts.build_context 的说明）。
    model_config = ConfigDict(populate_by_name=True)
    question: str = Field(max_length=MAX_QUESTION_LEN)
    personal_context: str = Field(default="", alias="personalContext", max_length=8000)
    personal_request: bool = Field(default=False, alias="personalRequest")
    history: list[HistoryItem] = Field(default_factory=list, max_length=MAX_HISTORY_ITEMS)
    top_k: int | None = Field(default=None, ge=1, le=20)


def _sources(hits) -> list[dict]:
    """来源溯源：需求 §2.1.3 要求规则类回答强制挂载。"""
    return [
        {
            "type": "knowledge",
            "id": hit.id,
            "title": hit.title,
            "snippet": hit.content[:120],
            "source": hit.source,          # 溯源展示名
            "shard": hit.shard,
            "tags": hit.tags,
            "updated": hit.updated,
            "evidence": hit.evidence,      # 为什么召回它
            "score": hit.confidence,
        }
        for hit in hits
    ]


def _compose(question: str, hits, trace, trace_id: str, top_k: int, history=None, retrieval_failed=False) -> dict:
    """置信度判定 + 生成 + 合规后处理。"""
    # Retrieval confidence and financial domain authority are separate. An
    # administrator or a model cannot introduce real monetary capabilities.
    hits = [hit for hit in hits if hit.confidence >= settings.refuse_threshold]
    hits, financial, boundary_only = public_evidence(question, hits[:top_k], history)
    refused = not hits and not boundary_only
    safety = pick_safety_tip(question, financial)
    hint = "" if boundary_only else pick_fuzzy_hint(question)
    if boundary_only:
        answer, mode = FINANCIAL_BOUNDARY, "rule"
    elif retrieval_failed:
        answer, mode = "知识检索暂时不可用，请稍后重试。", "unavailable"
    elif refused:
        logger.info("[%s] 拒答：缺少可信相关知识", trace_id)
        answer, mode = REFUSAL_ANSWER, "refused"
    elif financial:
        answer, mode = build_structured_answer(hits), "extractive"
    else:
        try:
            answer = llm.generate(RAG_QA.format(
                context=build_context(hits), question=prompt_data(question),
                history=build_history_block(history)))
            if financial_text(answer):
                raise ValueError("Unexpected financial model output")
            mode = "api"
        except Exception:
            answer = build_structured_answer(hits)
            mode = "extractive"
    if safety and safety not in answer:
        answer = f"{answer}\n\n{safety}"
    if hint and not refused and not boundary_only:
        answer = f"{answer}\n\n💡 {hint}"

    result = {
        "answer": answer,
        "mode": mode,
        "refused": refused,
        "confidence": hits[0].confidence if hits else 0.0,
        # 拒答时不下发来源，与非流式的 chat_stream 保持一致：置信度没过线的召回项
        # 挂上去会让用户误以为"平台就是这么规定的"，反而制造误导。
        "sources": _sources(hits) if not refused else [],
        "traceId": trace_id,
    }
    if safety:
        result["safetyTip"] = safety
    if hint:
        result["hint"] = hint
    rewritten = trace.get("normalized")
    if rewritten and rewritten != question:
        result["rewrittenQuery"] = rewritten
    try:
        record_event("chat", question, refused, hits, mode)
    except Exception as exc:
        logger.warning("Telemetry unavailable: %s", type(exc).__name__)
    return result


@router.post("/chat")
def chat(req: ChatRequest, x_operator: str | None = Header(None, alias="X-Operator")):
    question = (req.question or "").strip()
    if not question:
        return {"answer": EMPTY_ANSWER, "mode": "empty", "refused": False,
                "sources": [], "confidence": 0.0}

    history = [h.model_dump() for h in (req.history or [])][-settings.history_turns * 2:]
    top_k = req.top_k or settings.max_hits
    if req.personal_request or req.personal_context or is_personal_question(question, history):
        result = answer_personal(question, req.personal_context, bool(x_operator and x_operator.isascii() and x_operator.isdigit() and len(x_operator) <= 20 and int(x_operator) > 0))
        _, financial, _ = public_evidence(question, [], history)
        if financial and FINANCIAL_BOUNDARY not in result["answer"]:
            result["answer"] += "\n\n" + FINANCIAL_BOUNDARY
            result["safetyTip"] = FINANCIAL_BOUNDARY
        return {**result, "personal": True, "sources": [], "confidence": 0.0}

    with trace_span("chat") as span:
        retrieval_failed = False
        try:
            hits, trace = knowledge.search(question, history=history, top_k=top_k)
        except Exception as exc:
            logger.warning("Retrieval failed: %s", type(exc).__name__)
            hits, trace, retrieval_failed = [], {}, True
        span.update({
            "intents": trace.get("intents"),
            "seasons": trace.get("seasons"),
            "bm25Top": trace.get("bm25_top", [])[:3],
            "vecTop": trace.get("vec_top", [])[:3],
            "hitIds": [h.id for h in hits],
            "confidence": hits[0].confidence if hits else 0,
            "refuseThreshold": settings.refuse_threshold,
        })
        trace_id = span.trace_id

    return _compose(question, hits, trace, trace_id, top_k, history=history, retrieval_failed=retrieval_failed)
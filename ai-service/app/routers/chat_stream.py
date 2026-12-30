"""SSE streaming with one terminal done event and explicit replacement on failure."""
import asyncio
import json
import logging
import time
import uuid

from fastapi import APIRouter, Header
from fastapi.responses import StreamingResponse

from app.config import settings
from app.deps import knowledge
from app.llm import llm
from app.financial_policy import FINANCIAL_BOUNDARY, FinancialOutputGuard, public_evidence
from app.observability import record_event
from app.personal import answer_personal, is_personal_question
from app.routers.chat import ChatRequest, _sources
from app.prompts import (RAG_QA, REFUSAL_ANSWER, build_context, build_history_block,
                         build_structured_answer, pick_fuzzy_hint, pick_safety_tip, prompt_data)

router = APIRouter(prefix="/ai", tags=["chat"])
logger = logging.getLogger(__name__)
CHUNK_SIZE = 24


def _sse(payload):
    return f"data: {json.dumps(payload, ensure_ascii=False)}\n\n"


def _retrieval_digest(trace, hits, latency_ms):
    def flat(pairs):
        return [{"id": d, "score": round(float(s), 4)} for d, s in (pairs or [])[:5]]
    return {"latencyMs": round(float(latency_ms), 1), "normalized": trace.get("normalized") or "",
            "intents": trace.get("intents", []), "queries": trace.get("queries", []),
            "bm25": flat(trace.get("bm25_top")), "vector": flat(trace.get("vec_top")),
            "fused": flat(trace.get("fused")), "confidenceMode": trace.get("confidenceMode", ""),
            "absFactor": trace.get("absFactor"), "dropped": trace.get("dropped_by_rerank", [])[:3],
            "hitCount": len(hits), "threshold": settings.refuse_threshold}


async def _pieces(text):
    for start in range(0, len(text), CHUNK_SIZE):
        yield _sse({"event": "delta", "text": text[start:start + CHUNK_SIZE]})
        await asyncio.sleep(0)


@router.post("/chat/stream")
async def chat_stream(req: ChatRequest, x_operator: str | None = Header(None, alias="X-Operator")):
    question = req.question.strip()
    history = [h.model_dump() for h in req.history][-settings.history_turns * 2:]
    top_k = req.top_k or settings.max_hits

    async def gen():
        trace_id = uuid.uuid4().hex[:12]
        personal = bool(req.personal_request or req.personal_context or is_personal_question(question, history))
        hits, trace = [], {}
        safety = ""
        hint = "" if personal else pick_fuzzy_hint(question)
        retrieval_ms = 0
        result = None
        if not question:
            result = {"mode": "empty", "refused": False, "answer": "请先输入你的问题。"}
        elif personal:
            authorized = bool(x_operator and x_operator.isascii() and x_operator.isdigit() and len(x_operator) <= 20 and int(x_operator) > 0)
            result = answer_personal(question, req.personal_context, authorized)
            _, financial, _ = public_evidence(question, [], history)
            if financial and FINANCIAL_BOUNDARY not in result["answer"]:
                safety = FINANCIAL_BOUNDARY
                result["answer"] += "\n\n" + safety
        else:
            start = time.perf_counter()
            try:
                hits, trace = await asyncio.to_thread(knowledge.search, question, history, top_k)
            except Exception as exc:
                logger.warning("Retrieval failed: %s", type(exc).__name__)
                result = {"mode": "unavailable", "refused": True, "answer": "知识检索暂时不可用，请稍后重试。"}
            retrieval_ms = (time.perf_counter() - start) * 1000
            # Identical authority policy to the synchronous endpoint.
            hits, financial, boundary_only = public_evidence(question, [
                hit for hit in hits if hit.confidence >= settings.refuse_threshold
            ][:top_k], history)
            safety = pick_safety_tip(question, financial)
            if boundary_only:
                hint = ""
                result = {"mode": "rule", "refused": False, "answer": FINANCIAL_BOUNDARY}
            elif result is None and not hits:
                result = {"mode": "refused", "refused": True, "answer": REFUSAL_ANSWER}
            elif result is None and financial:
                result = {"mode": "extractive", "refused": False, "answer": build_structured_answer(hits)}
        refused = bool(result and result["refused"])
        confidence = hits[0].confidence if hits else 0.0
        digest = _retrieval_digest(trace, hits, retrieval_ms)
        sources = _sources(hits) if not refused and not personal else []
        suffix = ("\n\n" + safety if safety else "") + ("\n\n💡 " + hint if hint and not refused else "")
        yield _sse({"event": "meta", "traceId": trace_id, "refused": refused,
                    "confidence": confidence, "retrieval": digest, "personal": personal,
                    "sources": sources, "safetyTip": safety, "hint": hint})

        if result is not None:
            mode, answer = result["mode"], result["answer"]
            if not personal and mode != "rule":
                if safety and safety not in answer:
                    answer += "\n\n" + safety
                if hint and mode != "unavailable":
                    answer += "\n\n💡 " + hint
            async for event in _pieces(answer):
                yield event
        else:
            mode = "api"
            answer = ""
            guard = FinancialOutputGuard()
            prompt = RAG_QA.format(context=build_context(hits[:top_k]), question=prompt_data(question),
                                   history=build_history_block(history))
            iterator = None
            try:
                iterator = llm.stream(prompt)
                def next_piece():
                    try:
                        return next(iterator)
                    except StopIteration:
                        return None
                while True:
                    piece = await asyncio.to_thread(next_piece)
                    if piece is None:
                        break
                    if not isinstance(piece, str) or len(guard.text) + len(piece) > 12000:
                        raise ValueError("Invalid model output")
                    checked = guard.feed(piece)
                    if checked:
                        answer += checked
                        yield _sse({"event": "delta", "text": checked})
                tail = guard.finish()
                if tail:
                    answer += tail
                    yield _sse({"event": "delta", "text": tail})
                if not answer.strip():
                    raise ValueError("Empty model output")
            except Exception as exc:
                logger.warning("Model stream degraded: %s", type(exc).__name__)
                fallback = build_structured_answer(hits[:top_k]) + suffix
                mode = "extractive"
                if answer:
                    # Existing partial content must be replaced rather than appended.
                    yield _sse({"event": "error", "text": fallback, "mode": mode})
                else:
                    async for event in _pieces(fallback):
                        yield event
                answer = fallback
            finally:
                if iterator is not None and hasattr(iterator, "close"):
                    try:
                        iterator.close()
                    except (ValueError, RuntimeError):
                        # An in-flight thread on client disconnect will finish at its finite HTTP timeout.
                        pass
            if mode == "api" and suffix:
                answer += suffix
                async for event in _pieces(suffix):
                    yield event

        # Personal questions and their records never reach telemetry or the model.
        if not personal:
            try:
                await asyncio.to_thread(record_event, "chat_stream", question, refused, hits, mode)
            except Exception as exc:
                logger.warning("Telemetry unavailable: %s", type(exc).__name__)
        yield _sse({"event": "done", "traceId": trace_id, "mode": mode, "refused": refused,
                    "answer": answer, "confidence": confidence, "personal": personal, "sources": sources,
                    "hitIds": [h.id for h in hits] if not refused else [], "retrieval": digest,
                    "safetyTip": safety, "hint": hint})

    return StreamingResponse(gen(), media_type="text/event-stream",
                             headers={"Cache-Control": "no-cache, no-store", "X-Accel-Buffering": "no"})

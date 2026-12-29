from fastapi import APIRouter
from fastapi.responses import JSONResponse

from app.config import settings
from app.security import token_configured
from app.deps import knowledge, store
from app.embedding import embedder
from app.llm import llm
from app.routers.index import GOODS_COLLECTION

router = APIRouter()


@router.get("/health")
@router.get("/ai/health")
def health():
    # Readiness is local startup/KB/index state, not proof that a remote model is alive.
    ready = bool(token_configured() and knowledge.count() > 0)
    try:
        dim = embedder.dim()
        mode = embedder.mode()
        compatible = store.compatible(GOODS_COLLECTION, embedder.signature(), dim)
        result = {
            "status": "ok" if ready else "degraded",
            "ready": ready,
            "embedding": {"mode": mode, "dim": dim, "model": "configured" if mode == "vector" else None,
                          "technique": "dense-model" if mode == "vector" else "hashed-term-count"},
            "llm": {"mode": llm.mode(), "configured": bool(settings.llm_enabled)},
            "index": {"count": store.count(GOODS_COLLECTION), "compatible": compatible},
        }
    except Exception:
        result = {"status": "degraded", "ready": False}
    return JSONResponse(result, status_code=200 if result["ready"] else 503)

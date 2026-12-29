from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, Field

from app.config import settings
from app.deps import store
from app.embedding import embedder, _jieba_tokenize
from app.routers.index import GOODS_COLLECTION

router = APIRouter(prefix="/ai", tags=["search"])


class SearchRequest(BaseModel):
    query: str = Field(min_length=1, max_length=500)
    top_k: int = Field(default=5, ge=1, le=100)
    min_score: float | None = Field(default=None, ge=0, le=1)


@router.post("/search")
def search(req: SearchRequest):
    mode = embedder.mode()
    if not store.compatible(GOODS_COLLECTION, embedder.signature(), embedder.dim()):
        raise HTTPException(status_code=503, detail="Search index requires rebuilding")
    threshold = settings.default_threshold(mode) if req.min_score is None else req.min_score
    vector = embedder.embed_texts([req.query])[0]
    try:
        hits = store.search(GOODS_COLLECTION, vector, req.top_k, threshold)
    except ValueError as exc:
        raise HTTPException(503, detail="Search index requires rebuilding") from exc
    if mode == "tfidf" and threshold > 0:
        # Avoid purely hash-collision-based "semantic" hits in the lexical fallback mode.
        q_tokens = set(_jieba_tokenize(req.query))
        hits = [h for h in hits if q_tokens.intersection(_jieba_tokenize(h["text"]))]
    return {
        "mode": mode,
        "results": [{"goodsId": h["id"], "score": h["score"]} for h in hits],
    }

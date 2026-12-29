from fastapi import APIRouter, Depends
from app.security import require_internal
from pydantic import BaseModel, Field
from typing import Annotated
import numpy as np
import threading
from fastapi import HTTPException

from app.deps import store
from app.embedding import embedder

router = APIRouter(prefix="/ai/index", tags=["index"], dependencies=[Depends(require_internal)])

GOODS_COLLECTION = "goods"
_INDEX_MUTATION = threading.Lock()


class GoodsItem(BaseModel):
    goodsId: int = Field(gt=0)
    text: str = Field(min_length=1, max_length=2000)


class IndexRequest(BaseModel):
    items: list[GoodsItem] = Field(max_length=10000)


def _to_vectors(items: list[GoodsItem]) -> list[dict]:
    if not items:
        return []
    results = []
    # Convert each small batch to compact float32 storage instead of holding millions of Python floats.
    for start in range(0, len(items), 64):
        batch = items[start:start+64]
        vectors = np.asarray(embedder.embed_texts([item.text for item in batch]), dtype=np.float32)
        results.extend({"id": item.goodsId, "text": item.text, "vector": vectors[i]}
                       for i, item in enumerate(batch))
    return results


@router.post("")
def upsert_index(req: IndexRequest):
    if len(req.items) > 1000:
        raise HTTPException(status_code=422, detail="Index batch too large")
    with _INDEX_MUTATION:
        if not store.compatible(GOODS_COLLECTION, embedder.signature(), embedder.dim()):
            raise HTTPException(status_code=503, detail="Search index requires rebuilding")
        store.upsert(GOODS_COLLECTION, _to_vectors(req.items), signature=embedder.signature())
    return {"success": True, "indexed": len(req.items), "total": store.count(GOODS_COLLECTION)}


@router.post("/rebuild")
def rebuild_index(req: IndexRequest):
    with _INDEX_MUTATION:
        store.rebuild(GOODS_COLLECTION, _to_vectors(req.items), signature=embedder.signature())
    return {"success": True, "total": store.count(GOODS_COLLECTION)}

class IndexDeleteRequest(BaseModel):
    goodsIds: list[Annotated[int, Field(gt=0)]] = Field(min_length=1, max_length=1000)


@router.post("/delete")
def delete_index(req: IndexDeleteRequest):
    with _INDEX_MUTATION:
        store.delete(GOODS_COLLECTION, req.goodsIds)
    return {"success": True, "total": store.count(GOODS_COLLECTION)}

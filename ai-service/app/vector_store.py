"""In-process vector store. Single worker, locked, and atomic snapshots."""
import json
import logging
import os
import re
import tempfile
import threading


import numpy as np

logger = logging.getLogger(__name__)


class VectorStore:
    def __init__(self, index_dir: str):
        self.index_dir = index_dir
        os.makedirs(index_dir, exist_ok=True)
        self._lock = threading.RLock()
        self._collections = {}
        self.load()

    @staticmethod
    def _validate(collection):
        if not isinstance(collection, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", collection):
            raise ValueError("Invalid collection name")

    def _path(self, collection, suffix=".npz"):
        self._validate(collection)
        return os.path.join(self.index_dir, collection + suffix)

    @staticmethod
    def _entry(items, signature=None):
        # Collapse repeated IDs with deterministic last-write behavior.
        unique = {str(item["id"]): item for item in items}
        values = list(unique.values())
        vectors = np.asarray([i["vector"] for i in values], dtype=np.float32) if values else np.zeros((0, 0), dtype=np.float32)
        if vectors.ndim != 2 or not np.isfinite(vectors).all():
            raise ValueError("Invalid vectors")
        return {"ids": [i["id"] for i in values],
                "texts": [str(i.get("text", "")) for i in values], "vectors": vectors, "signature": signature}

    def _publish(self, collection, entry):
        path = self._path(collection)
        fd, tmp = tempfile.mkstemp(prefix=".index-", dir=self.index_dir)
        try:
            with os.fdopen(fd, "wb") as f:
                meta = json.dumps({"ids": entry["ids"], "texts": entry["texts"], "signature": entry.get("signature")}, ensure_ascii=False)
                np.savez(f, metadata=np.array(meta), vectors=entry["vectors"])
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp, path)
            self._collections[collection] = entry
        finally:
            if os.path.exists(tmp):
                os.unlink(tmp)

    def rebuild(self, collection, items, signature=None):
        with self._lock:
            self._publish(collection, self._entry(items, signature))

    def upsert(self, collection, items, signature=None):
        self._validate(collection)
        with self._lock:
            previous = self._collections.get(collection)
            values = []
            if previous:
                if previous["ids"] and signature is not None and previous.get("signature") != signature:
                    raise ValueError("Index embedding signature changed; rebuild required")
                values = [{"id": i, "text": t, "vector": v} for i, t, v in zip(
                    previous["ids"], previous["texts"], previous["vectors"])]
            self._publish(collection, self._entry(values + items, signature if signature is not None else (previous or {}).get("signature")))

    def delete(self, collection, ids):
        self._validate(collection)
        with self._lock:
            existing = self._collections.get(collection)
            if existing is None:
                return
            remove = {str(x) for x in ids}
            keep = [i for i, value in enumerate(existing["ids"]) if str(value) not in remove]
            if len(keep) == len(existing["ids"]):
                return
            entry = {"ids": [existing["ids"][i] for i in keep],
                     "texts": [existing["texts"][i] for i in keep],
                     "vectors": existing["vectors"][keep], "signature": existing.get("signature")}
            self._publish(collection, entry)

    def compatible(self, collection, signature, dim):
        self._validate(collection)
        with self._lock:
            entry = self._collections.get(collection)
            return not entry or not entry["ids"] or (entry.get("signature") == signature and entry["vectors"].shape[1] == dim)

    def dimension(self, collection):
        self._validate(collection)
        with self._lock:
            entry = self._collections.get(collection)
            return int(entry["vectors"].shape[1]) if entry is not None and entry["ids"] else None

    def count(self, collection):
        self._validate(collection)
        with self._lock:
            return len(self._collections.get(collection, {}).get("ids", []))

    def search(self, collection, query_vector, top_k, min_score):
        self._validate(collection)
        with self._lock:
            entry = self._collections.get(collection)
            if not entry or not entry["ids"]:
                return []
            query = np.asarray(query_vector, dtype=np.float32).reshape(-1)
            matrix = entry["vectors"]
            if matrix.shape[1] != query.shape[0]:
                raise ValueError("向量维度不一致，请重建索引")
            scores = matrix @ query
            return [{"id": entry["ids"][i], "score": round(float(scores[i]), 4), "text": entry["texts"][i]}
                    for i in np.argsort(-scores, kind="stable")[:max(0, top_k)] if scores[i] >= min_score]

    def save(self, collection):
        self._validate(collection)
        with self._lock:
            if collection in self._collections:
                self._publish(collection, self._collections[collection])

    def load(self):
        with self._lock:
            names = {os.path.splitext(f)[0] for f in os.listdir(self.index_dir)
                     if f.endswith((".npz", ".json", ".npy"))}
            for name in names:
                try:
                    self._validate(name)
                    if os.path.exists(self._path(name)):
                        with np.load(self._path(name), allow_pickle=False) as snapshot:
                            meta = json.loads(str(snapshot["metadata"].item()))
                            vectors = snapshot["vectors"]
                    else:
                        with open(self._path(name, ".json"), encoding="utf-8") as f:
                            meta = json.load(f)
                        vectors = np.load(self._path(name, ".npy"), allow_pickle=False)
                    if vectors.ndim != 2 or len(meta["ids"]) != len(meta["texts"]) or len(meta["ids"]) != len(vectors) or not np.isfinite(vectors).all():
                        raise ValueError("Invalid snapshot")
                    self._collections[name] = {**meta, "vectors": vectors}
                except Exception as exc:
                    raise RuntimeError(f"Index collection {name} cannot be loaded; restore or rebuild it") from exc

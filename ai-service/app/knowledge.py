"""Consistent KB snapshots and hybrid retrieval.

Original five shard files are bootstrap seed data; catalog-v1.json is the
authoritative snapshot after the first operation. A mutation validates and
prepares the new sparse/dense index before atomically replacing the catalog.
The derived vectors stay in memory and are rebuilt from the committed catalog
on restart. A failed write never publishes a partial live state.
"""
import copy
import hashlib
import json
import logging
import os
import re
import tempfile
import threading
from functools import wraps

import numpy as np

from app.bm25 import BM25Index
from app.config import settings
from app.embedding import embedder
from app.retrieval import Hit, HybridRetriever
from app.vector_store import VectorStore

logger = logging.getLogger(__name__)
SHARD_FILES = {
    "rules": "rules.json", "guides": "guides.json", "faq": "faq.json",
    "campus": "campus.json", "reference": "reference.json",
}
CATALOG_FILE = "catalog-v1.json"
MAX_ENTRIES = 2000
VECTOR_TEXT_TEMPLATE = "{title} {tags} {content}"


class KnowledgeAlreadyExists(ValueError):
    """A single-entry create may never overwrite a record."""


class KnowledgeNotFound(ValueError):
    """A single-entry update may never create a record."""


def synchronized(method):
    @wraps(method)
    def wrapped(self, *args, **kwargs):
        with self._lock:
            return method(self, *args, **kwargs)
    return wrapped


def _atomic_json(path, data):
    fd, temp = tempfile.mkstemp(prefix=".kb-", dir=os.path.dirname(path))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
            f.flush()
            os.fsync(f.fileno())
        os.replace(temp, path)
    finally:
        if os.path.exists(temp):
            os.unlink(temp)


class KnowledgeBase:
    def __init__(self, store: VectorStore):
        self._lock = threading.RLock()
        self.store = store
        self.entries = {}
        self.shards = {}
        self._raw = {}
        self.bm25 = BM25Index()
        self._retriever = None
        self._rows = ()
        self._vectors = np.empty((0, 0), dtype=np.float32)

    def _path(self):
        return os.path.join(settings.knowledge_dir, CATALOG_FILE)

    def _read_catalog(self):
        if os.path.exists(self._path()):
            with open(self._path(), encoding="utf-8") as f:
                raw = json.load(f)
            if raw.get("version") != 1 or not isinstance(raw.get("shards"), dict):
                raise ValueError("Unsupported KB catalog")
            return raw["shards"]
        raw = {}
        for shard, name in SHARD_FILES.items():
            path = os.path.join(settings.knowledge_dir, name)
            with open(path, encoding="utf-8") as f:
                raw[shard] = json.load(f)
        return raw

    @staticmethod
    def _migrate_shipped_policies(raw):
        # Compare exact previous shipped text fingerprints only; never overwrite
        # administrator-authored entries. Old named volumes otherwise retain stale promises.
        with open(os.path.join(os.path.dirname(__file__), "policy_migration.json"), encoding="utf8") as f:
            changes = json.load(f)
        changed = False
        for payload in raw.values():
            if not isinstance(payload, dict):
                continue
            for item in payload.get("items", []):
                for key, (old_hash, updated) in changes.get(str(item.get("id")), {}).items():
                    value = item.get(key)
                    if isinstance(value, str) and hashlib.sha256(value.encode("utf8")).hexdigest() == old_hash:
                        item[key] = updated
                        changed = True
        return changed

    def _prepare(self, raw):
        if set(raw) != set(SHARD_FILES):
            raise ValueError("Knowledge catalog must contain all known shards")
        entries, shards = {}, {}
        for shard, payload in raw.items():
            if not isinstance(payload, dict) or not isinstance(payload.get("items"), list):
                raise ValueError("Invalid knowledge shard")
            ids = []
            for item in payload["items"]:
                doc_id = str(item["id"])
                if not re.fullmatch(r"[A-Za-z0-9_-]{1,80}", doc_id) or doc_id in entries:
                    raise ValueError("Invalid or duplicate knowledge identifier")
                title, content, tags = item["title"], item["content"], item.get("tags", [])
                if not isinstance(title, str) or not title.strip() or len(title) > 200 or not isinstance(content, str) or not content.strip() or len(content) > 8000:
                    raise ValueError("Invalid knowledge title or content")
                if not isinstance(tags, list) or len(tags) > 30 or any(not isinstance(t, str) or len(t) > 80 for t in tags):
                    raise ValueError("Invalid knowledge tags")
                entries[doc_id] = {"id": doc_id, "shard": shard, "shard_name": payload.get("name", shard),
                                   "title": title, "content": content, "tags": list(tags),
                                   "source": str(item.get("source", payload.get("name", shard)))[:200],
                                   "updated": str(item.get("updated", ""))[:40]}
                ids.append(doc_id)
            shards[shard] = ids
        if len(entries) > MAX_ENTRIES:
            raise ValueError("Knowledge catalog capacity exceeded")
        rows = tuple(entries)
        texts = [VECTOR_TEXT_TEMPLATE.format(title=entries[i]["title"], tags=" ".join(entries[i]["tags"]),
                                               content=entries[i]["content"]) for i in rows]
        bm25 = BM25Index()
        bm25.build([{"id": i, "text": f"{i} {text}"} for i, text in zip(rows, texts)])
        matrices = [np.asarray(embedder.embed_texts(texts[i:i+64]), dtype=np.float32)
                    for i in range(0, len(texts), 64)]
        vectors = np.concatenate(matrices) if matrices else np.empty((0, embedder.dim()), dtype=np.float32)
        if vectors.ndim != 2 or len(vectors) != len(rows) or not np.isfinite(vectors).all():
            raise RuntimeError("Knowledge vector preparation failed")
        return entries, shards, bm25, rows, vectors

    def _install(self, raw, prepared):
        self._raw = raw
        self.entries, self.shards, self.bm25, self._rows, self._vectors = prepared
        self._retriever = HybridRetriever(self.bm25, self.entries, self._vec_search)

    @synchronized
    def load(self) -> int:
        raw = self._read_catalog()
        migrated = self._migrate_shipped_policies(raw)
        prepared = self._prepare(raw)
        if migrated:
            _atomic_json(self._path(), {"version": 1, "shards": raw})
            logger.info("Updated exact legacy seed-policy entries; custom entries retained")
        self._install(raw, prepared)
        logger.info("知识库已装载 %d 条", len(self.entries))
        return len(self.entries)

    def _commit(self, raw):
        prepared = self._prepare(raw)
        # Single authoritative file for ALL shard changes, including atomic bulk import.
        _atomic_json(self._path(), {"version": 1, "shards": raw})
        self._install(raw, prepared)

    def _vec_search(self, query: str, top_k: int, min_score: float):
        if not self._rows:
            return []
        q = np.asarray(embedder.embed_texts([query])[0], dtype=np.float32)
        scores = self._vectors @ q
        threshold = settings.sim_threshold if min_score is None else min_score
        return [{"id": self._rows[i], "score": round(float(scores[i]), 4)}
                for i in np.argsort(-scores, kind="stable")[:top_k] if scores[i] >= threshold]

    @property
    def retriever(self):
        if self._retriever is None:
            raise RuntimeError("Knowledge catalog not loaded")
        return self._retriever

    @synchronized
    def search(self, question: str, history=None, top_k: int = 4) -> tuple[list[Hit], dict]:
        return self.retriever.search(question, history=history, top_k=top_k)

    @synchronized
    def entry(self, doc_id: str):
        return copy.deepcopy(self.entries.get(doc_id, {}))

    @synchronized
    def all_entries(self):
        return copy.deepcopy(list(self.entries.values()))

    @synchronized
    def count(self):
        return len(self.entries)

    @synchronized
    def list_entries(self, shard=None, keyword=None):
        items = list(self.entries.values())
        if shard:
            items = [e for e in items if e["shard"] == shard]
        if keyword:
            key = keyword.strip()
            items = [e for e in items if key in e["title"] or key in e["content"] or any(key in t for t in e["tags"])]
        return copy.deepcopy(sorted(items, key=lambda e: (e["shard"], e["id"])))

    @synchronized
    def shards_info(self):
        return [{"shard": shard, "name": self._raw[shard].get("name", shard),
                 "description": self._raw[shard].get("description", ""), "count": len(ids)}
                for shard, ids in self.shards.items()]

    @staticmethod
    def _stage_upsert(raw, doc_id, entry):
        shard = entry.get("shard", "faq")
        if shard not in SHARD_FILES:
            raise ValueError("Unknown shard")
        for key, payload in raw.items():
            for item in payload["items"]:
                if str(item["id"]) == doc_id and key != shard:
                    raise ValueError("Cannot change knowledge shard")
        target = raw[shard]["items"]
        item = {k: entry.get(k, []) if k == "tags" else entry.get(k, "")
                for k in ("title", "content", "tags", "source", "updated")}
        item["id"] = doc_id
        for i, existing in enumerate(target):
            if str(existing["id"]) == doc_id:
                target[i] = item
                return False
        target.append(item)
        return True

    @synchronized
    def create(self, doc_id, entry):
        if doc_id in self.entries:
            raise KnowledgeAlreadyExists("Knowledge identifier already exists")
        raw = copy.deepcopy(self._raw)
        self._stage_upsert(raw, doc_id, entry)
        self._commit(raw)

    @synchronized
    def update(self, doc_id, entry):
        existing = self.entries.get(doc_id)
        if existing is None:
            raise KnowledgeNotFound("Knowledge identifier does not exist")
        if entry["shard"] != existing["shard"]:
            raise ValueError("Cannot change knowledge shard")
        # Keep optional metadata that was not supplied by an editor. Check
        # existence and shard under the same lock as the catalog/index commit.
        raw = copy.deepcopy(self._raw)
        self._stage_upsert(raw, doc_id, {**existing, **entry})
        self._commit(raw)

    @synchronized
    def import_entries(self, entries):
        raw = copy.deepcopy(self._raw)
        seen = set()
        for doc_id, entry in entries:
            if doc_id in seen:
                raise ValueError("Duplicate identifier in import")
            seen.add(doc_id)
            self._stage_upsert(raw, doc_id, entry)
        self._commit(raw)
        return len(entries)

    @synchronized
    def delete(self, doc_id):
        entry = self.entries.get(doc_id)
        if not entry:
            return False
        raw = copy.deepcopy(self._raw)
        payload = raw[entry["shard"]]
        payload["items"] = [i for i in payload["items"] if str(i["id"]) != doc_id]
        self._commit(raw)
        return True

    def rebuild_all(self):
        return self.load()

"""Explicit single-entry lifecycle, authorization, atomic non-mutation and import compatibility."""
import uuid
from concurrent.futures import ThreadPoolExecutor

from app.config import settings
from app.deps import knowledge

BASE = "/ai/ops/kb/entries"
OPERATOR = {"X-Operator": "37"}
def unique():
    return "test-edit-" + uuid.uuid4().hex

def body(doc_id, **overrides):
    return {"id": doc_id, "shard": "faq", "title": "独立知识测试", "content": "编辑前的唯一资料",
            "tags": ["原始标签"], "source": "测试溯源", "updated": "2026-01-01", **overrides}

def test_single_entry_http_identity_and_metadata(client):
    original, replacement = unique(), unique()
    before = knowledge.count()
    try:
        created = client.post(BASE, json=body(original), headers=OPERATOR)
        assert created.status_code == 200 and created.json()["created"] is True
        snapshot = knowledge.entry(original)
        assert client.post(BASE, json=body(original, content="冲突不应覆盖"), headers=OPERATOR).status_code == 409
        assert client.put(f"{BASE}/{original}", json=body(replacement), headers=OPERATOR).status_code == 400
        assert client.put(f"{BASE}/{replacement}", json=body(replacement), headers=OPERATOR).status_code == 404
        assert client.put(f"{BASE}/{original}", json=body(original, shard="guides"), headers=OPERATOR).status_code == 400
        assert client.put(f"{BASE}/{original}", json=body(original, id=None), headers=OPERATOR).status_code == 400
        assert client.put(f"{BASE}/{original}", json=body(original), headers={"X-Operator": "fake"}).status_code == 400
        assert client.put(f"{BASE}/{original}", json=body(original), headers={"X-Ops-Token": "", **OPERATOR}).status_code == 401
        assert knowledge.count() == before + 1 and knowledge.entry(original) == snapshot and not knowledge.entry(replacement)
        changed = client.put(f"{BASE}/{original}", json={"shard": "faq", "title": "独立知识测试更新", "content": "编辑后的唯一资料"}, headers=OPERATOR)
        assert changed.status_code == 200 and changed.json()["created"] is False and changed.json()["id"] == original
        record = knowledge.entry(original)
        assert record["content"] == "编辑后的唯一资料" and record["title"] == "独立知识测试更新"
        for field in ("id", "shard", "tags", "source", "updated"):
            assert record[field] == snapshot[field]
        assert knowledge.count() == before + 1 and not knowledge.entry(replacement)
        knowledge.load()
        assert knowledge.entry(original) == record
        hits, _ = knowledge.search("独立知识测试更新 编辑后的唯一资料")
        assert any(hit.id == original for hit in hits)
        audit = client.get("/ai/ops/kb/audit").json()["data"]
        actions = [r["action"] for r in audit if r.get("id") == original]
        assert actions.count("create") == 1 and actions.count("update") == 1
    finally:
        for item in (original, replacement):
            if knowledge.entry(item):
                client.delete(f"{BASE}/{item}", headers=OPERATOR)

def test_explicit_same_title_creation_and_import_upsert(client):
    original, other = unique(), unique()
    before = knowledge.count()
    try:
        for key in (original, other):
            assert client.post(BASE, json=body(key), headers=OPERATOR).status_code == 200
        assert knowledge.count() == before + 2
        # Same-title entries may intentionally be distinct; an explicit import remains an upsert.
        response = client.post("/ai/ops/kb/import", json={"entries": [body(original, content="导入后")]}, headers=OPERATOR)
        assert response.status_code == 200 and response.json()["imported"] == 1
        assert knowledge.entry(original)["content"] == "导入后"
        assert knowledge.entry(other)["content"] == body(other)["content"]
        assert knowledge.count() == before + 2
    finally:
        for item in (original, other):
            if knowledge.entry(item):
                client.delete(f"{BASE}/{item}", headers=OPERATOR)

def test_simultaneous_create_collision_is_atomic(client):
    from fastapi.testclient import TestClient
    from app.main import app
    doc_id = unique()
    before = knowledge.count()
    try:
        def create(i):
            concurrent = TestClient(app, headers={"X-Ops-Token": settings.ops_token})
            return concurrent.post(BASE, json=body(doc_id, content=f"测试 {i}"), headers=OPERATOR).status_code
        with ThreadPoolExecutor(max_workers=2) as pool:
            assert sorted(pool.map(create, range(2))) == [200, 409]
        assert knowledge.count() == before + 1
        assert knowledge.entry(doc_id)["content"] in ("测试 0", "测试 1")
    finally:
        if knowledge.entry(doc_id):
            client.delete(f"{BASE}/{doc_id}", headers=OPERATOR)

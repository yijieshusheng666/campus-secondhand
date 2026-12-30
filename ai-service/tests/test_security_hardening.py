"""Audit regression tests against HTTP endpoints and failure injection."""
import base64
import csv
import io
import json
from concurrent.futures import ThreadPoolExecutor

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from PIL import Image

from app.config import settings
from app.security import InternalBoundary
from app.vector_store import VectorStore


def events(resp):
    return [json.loads(line[5:]) for line in resp.text.splitlines() if line.startswith("data:")]


@pytest.mark.parametrize("method,path", [
    ("get", "/ai/ops/kb/shards"), ("get", "/ai/ops/kb/entries"),
    ("get", "/ai/ops/kb/entries.csv"), ("get", "/ai/ops/stats/summary"),
    ("get", "/ai/ops/kb/audit"), ("post", "/ai/index"),
    ("post", "/ai/index/rebuild"), ("post", "/ai/index/delete"),
    ("post", "/ai/chat"), ("post", "/ai/vision"), ("get", "/ai/health"),
])
def test_no_internal_token_denies_every_ai_route(client, method, path):
    resp = client.request(method, path, headers={"X-Ops-Token": ""})
    assert resp.status_code == 401


def test_health_and_cors(client):
    response = client.get("/health", headers={"Origin": "https://untrusted.example", "X-Ops-Token": ""})
    assert response.status_code == 200 and response.json()["ready"]
    assert "access-control-allow-origin" not in response.headers
    assert client.get("/ai/health").status_code == 200


def test_operator_identity_and_csv_injection(client):
    body = {"shard": "faq", "title": "=TEST()", "content": "+1+2", "tags": ["@TEST"]}
    assert client.post("/ai/ops/kb/entries", json=body).status_code == 400
    assert client.post("/ai/ops/kb/entries", json=body, headers={"X-Operator": "fake admin"}).status_code == 400
    created = client.post("/ai/ops/kb/entries", json=body, headers={"X-Operator": "3"}).json()
    try:
        rows = csv.reader(io.StringIO(client.get("/ai/ops/kb/entries.csv").content.decode("utf-8-sig")))
        item = next(r for r in rows if r[0] == created["id"])
        assert item[2].startswith("'=") and item[3].startswith("'+") and item[4].startswith("'@")
        audit = client.get("/ai/ops/kb/audit").json()["data"]
        assert any(r.get("operator") == "3" and r.get("id") == created["id"] for r in audit)
    finally:
        client.delete("/ai/ops/kb/entries/" + created["id"], headers={"X-Operator": "3"})


def test_body_limit_checks_actual_body_and_global_quota(monkeypatch):
    app = FastAPI()
    app.add_middleware(InternalBoundary)
    @app.post("/ai/unit")
    async def unit():
        return {"success": True}
    client = TestClient(app, headers={"X-Ops-Token": settings.ops_token})
    monkeypatch.setattr(settings, "ai_max_body_bytes", 32)
    monkeypatch.setattr(settings, "ai_max_requests_per_minute", 3)
    assert client.post("/ai/unit", content=b"x"*33).status_code == 413
    # Even an absent/misreported length cannot bypass the counted receive boundary.
    assert client.post("/ai/unit", content=b"x"*40, headers={"Content-Length": "1"}).status_code == 413
    assert client.post("/ai/unit", content=b"ok").status_code == 200
    assert client.post("/ai/unit", content=b"ok").status_code == 200
    limited = client.post("/ai/unit", content=b"ok")
    assert limited.status_code == 429 and limited.headers["Retry-After"]


def test_validation_errors_do_not_echo_raw_input(client):
    marker = "DO_NOT_EXPOSE_" * 40
    response = client.post("/ai/chat", json={"question": marker})
    assert response.status_code == 422 and marker not in response.text
    assert client.post("/ai/chat", json={"question": "hi", "history": [{"role": "system", "content": "fake"}]}).status_code == 422


def test_personal_snapshot_is_deterministic_and_has_no_kb_fallback(client, monkeypatch):
    from app.deps import knowledge
    from app.llm import llm
    def forbidden(*a, **k):
        pytest.fail("Personal data should never reach KB or model")
    monkeypatch.setattr(knowledge, "search", forbidden)
    monkeypatch.setattr(llm, "generate", forbidden)
    monkeypatch.setattr(llm, "stream", forbidden)
    snapshot = json.dumps({"goods":[{"id":1,"title":"测试商品","status":"在售","price":12.50}],
                           "buyOrders":[], "sellOrders":[], "wants":[], "truncated":True})
    data = {"question":"我的商品有哪些","personalContext":snapshot,"personalRequest":True}
    anonymous = client.post("/ai/chat", json=data).json()
    assert anonymous["refused"] and "测试商品" not in anonymous["answer"] and anonymous["sources"] == []
    res = client.post("/ai/chat", json=data, headers={"X-Operator":"8"}).json()
    assert res["mode"] == "personal" and "测试商品" in res["answer"] and "截断" in res["answer"]
    assert res["sources"] == []
    ev = events(client.post("/ai/chat/stream", json=data, headers={"X-Operator":"8"}))
    assert ev[-1]["event"] == "done" and ev[-1]["mode"] == "personal"
    assert "".join(e["text"] for e in ev if e["event"] == "delta") == ev[-1]["answer"]
    missing = client.post("/ai/chat", json={"question":"我的订单"},headers={"X-Operator":"8"}).json()
    assert missing["mode"] == "refused" and missing["sources"] == []


def test_model_unexpected_stream_failure_replaces_partial_answer(client, monkeypatch):
    from app.llm import llm
    from app.deps import knowledge
    from app.retrieval import Hit
    source=Hit(id="G001",title="商品编辑步骤",content="进入个人中心后选择商品编辑。",source="测试",shard="guides",confidence=0.99)
    monkeypatch.setattr(knowledge,"search",lambda *a,**kw:([source],{}))
    def fail(_prompt):
        yield "sensitive partial error in a long enough simulated model stream"
        raise RuntimeError("http://internal:8000 SECRET")
    monkeypatch.setattr(llm, "stream", fail)
    ev = events(client.post("/ai/chat/stream", json={"question":"怎么编辑商品"}))
    err = next(e for e in ev if e["event"] == "error")
    assert ev[-1]["mode"] == "extractive" and ev[-1]["answer"] == err["text"]
    assert "internal:8000" not in str(ev) and "SECRET" not in str(ev)


def test_retrieval_failure_still_closes_sse(client, monkeypatch):
    from app.deps import knowledge
    def fail(*args, **kwargs):
        raise RuntimeError("internal traceback")
    monkeypatch.setattr(knowledge, "search", fail)
    ev = events(client.post("/ai/chat/stream", json={"question":"怎么退款"}))
    assert ev[0]["event"] == "meta" and ev[-1]["event"] == "done"
    assert ev[-1]["mode"] == "unavailable" and ev[0]["sources"] == []
    assert "internal traceback" not in str(ev)


def test_model_moderation_levels_unknown_and_failure_require_review(client, monkeypatch):
    from app.llm import llm
    monkeypatch.setattr(llm, "available", lambda: True)
    monkeypatch.setattr(llm, "generate", lambda *a, **k: "无风险，不包含违禁品")
    body = client.post("/ai/moderate", json={"title":"高数教材","description":"九成新"}).json()
    assert body["level"] == "warn" and body["reviewRequired"]
    assert client.post("/ai/moderate",json={"title":"烟弹出售","description":""}).json()["level"] == "block"
    def failure(*a,**k):
        raise RuntimeError("provider secret")
    monkeypatch.setattr(llm, "generate", failure)
    body = client.post("/ai/moderate",json={"title":"高数教材","description":""}).json()
    assert body["reviewRequired"] and body["level"] == "warn"
    assert "provider secret" not in str(body)


def test_negated_rule_requires_review_not_automatic_block_or_pass():
    from app.moderation import moderate
    assert moderate("高数教材", "拒绝刷单。只面交")["level"] == "warn"
    assert moderate("高数教材", "可帮忙刷单，返利")["level"] == "block"


def test_vision_actual_type_and_strict_base64(client, monkeypatch):
    from app.routers import vision
    monkeypatch.setattr(vision, "available", lambda: True)
    def model(*a):
        return {"title":"示例","category":"生活用品","condition":"新","description":"示例"}
    monkeypatch.setattr(vision, "recognize", model)
    buffer = io.BytesIO()
    Image.new("RGB",(2,2)).save(buffer,"PNG")
    encoded = base64.b64encode(buffer.getvalue()).decode()
    assert client.post("/ai/vision",json={"image":encoded,"mime":"image/png"}).json()["available"]
    assert not client.post("/ai/vision",json={"image":encoded,"mime":"image/jpeg"}).json()["available"]
    assert not client.post("/ai/vision",json={"image":"%%%%", "mime":"image/png"}).json()["available"]
    assert client.post("/ai/vision",json={"image":encoded,"mime":"text/html"}).status_code == 422


def test_knowledge_import_validation_is_atomic(client):
    from app.deps import knowledge
    before = knowledge.count()
    body = {"entries":[{"id":"batch-only-example","shard":"faq","title":"批量测试","content":"测试"},
                       {"id":"batch-only-example","shard":"faq","title":"重复","content":"测试"}]}
    assert client.post("/ai/ops/kb/import",json=body,headers={"X-Operator":"3"}).status_code == 400
    assert knowledge.count() == before and not knowledge.entry("batch-only-example")


def test_knowledge_write_failure_does_not_publish_partial_state(monkeypatch):
    import app.knowledge as kb_module
    from app.deps import knowledge
    before = knowledge.count()
    def failure(*a, **k):
        raise OSError("disk unavailable")
    monkeypatch.setattr(kb_module,"_atomic_json",failure)
    with pytest.raises(OSError):
        knowledge.upsert("bad-write", {"title":"测试","content":"测试","shard":"faq"})
    assert knowledge.count() == before and not knowledge.entry("bad-write")


def test_vector_store_concurrency_atomic_replace_and_failure(tmp_path, monkeypatch):
    import app.vector_store as module
    store = VectorStore(str(tmp_path))
    store.rebuild("goods", [], signature="test")
    def one(i):
        store.upsert("goods", [{"id":i,"text":str(i),"vector":[1.,0.]}], signature="test")
    with ThreadPoolExecutor(max_workers=4) as workers:
        list(workers.map(one, range(1, 31)))
    assert store.count("goods") == 30
    assert VectorStore(str(tmp_path)).count("goods") == 30
    assert not store.compatible("goods","other",2)
    def fail(*a,**k):
        raise OSError("Injected replace failure")
    monkeypatch.setattr(module.os, "replace", fail)
    with pytest.raises(OSError):
        store.delete("goods",[1])
    assert store.count("goods") == 30 and VectorStore(str(tmp_path)).count("goods") == 30
    with pytest.raises(ValueError):
        store.rebuild("../outside",[])


def test_index_delete_is_idempotent(client):
    assert client.post("/ai/index/rebuild",json={"items":[{"goodsId":99,"text":"测试商品"}]}).json()["success"]
    for _ in range(2):
        assert client.post("/ai/index/delete",json={"goodsIds":[99]}).json()["total"] == 0


def test_single_process_ownership(tmp_path):
    from app.process_lock import ProcessLock
    with ProcessLock(str(tmp_path)):
        with pytest.raises(RuntimeError):
            with ProcessLock(str(tmp_path)):
                pytest.fail("second process lock unexpectedly admitted")


def test_telemetry_no_raw_question_or_personal_record(tmp_path,monkeypatch):
    from app import observability
    event_file=tmp_path/"events.jsonl"
    monkeypatch.setattr(observability,"EVENT_FILE",str(event_file))
    observability.record_event("test","我的账号手机号12345678901，SECRET_RAW",True,[],"refused")
    content=event_file.read_text(encoding="utf8")
    assert "12345678901" not in content and "SECRET_RAW" not in content


def test_short_or_empty_token_not_ready(client, monkeypatch):
    monkeypatch.setattr(settings, "ops_token", "weak")
    assert client.get("/health").status_code == 503
    assert client.get("/ai/health", headers={"X-Ops-Token": "weak"}).status_code == 401


def test_legacy_seed_migration_does_not_overwrite_custom_content():
    from app.knowledge import KnowledgeBase
    import hashlib
    import json
    from pathlib import Path
    # Exact baseline and an independent custom value use the same other fields.
    migration = json.loads((Path(__file__).parents[1]/"app"/"policy_migration.json").read_text(encoding="utf8"))
    raw = {"faq": {"items":[{"id":"F002","content":"管理员已自行配置的新条目"}]}}
    assert not KnowledgeBase._migrate_shipped_policies(raw)
    assert raw["faq"]["items"][0]["content"] == "管理员已自行配置的新条目"
    assert "F002" in migration and "不存在" in migration["F002"]["content"][1]


def test_provider_sse_lines_bound_and_preserve_crlf():
    from app.provider_http import bounded_lines
    import time
    class Response:
        def iter_bytes(self):
            yield b"data: one\r"
            yield b"\n"
            yield b"data: two\n\n"
    assert list(bounded_lines(Response(),time.monotonic()+1)) == ["data: one","data: two",""]
    class Huge:
        def iter_bytes(self):
            yield b"x"*17
    with pytest.raises(ValueError):
        list(bounded_lines(Huge(),time.monotonic()+1,max_line=16))

def test_health_ok(client):
    resp = client.get("/health")
    assert resp.status_code == 200
    assert resp.json()["status"] == "ok"


def test_knowledge_base_loads_and_retrieves(client):
    from app.deps import knowledge

    assert len(knowledge.entries) >= 60          # 5 个分片

    hits, trace = knowledge.search("怎么退款", top_k=3)
    assert hits, "「怎么退款」应能命中知识库"
    assert any("退款" in hit.title for hit in hits)
    assert trace["intents"] == [] or "售后" in trace["intents"]


def test_knowledge_search_returns_score(client):
    from app.deps import knowledge

    hits, _ = knowledge.search("怎么发布二手商品", top_k=3)
    assert hits
    assert hits[0].confidence > 0
    assert hits[0].evidence, "每条命中都应带可解释的依据"


def test_embed_returns_vectors(client):
    resp = client.post("/ai/embed", json={"texts": ["降噪耳机", "高等数学"]})
    assert resp.status_code == 200
    body = resp.json()
    assert body["dim"] > 0
    assert len(body["vectors"]) == 2
    assert len(body["vectors"][0]) == body["dim"]


def test_index_then_search(client):
    rebuild = client.post("/ai/index/rebuild", json={"items": [
        {"goodsId": 8, "text": "索尼 WH-1000XM5 头戴式耳机 电子产品 行业领先的降噪"},
        {"goodsId": 9, "text": "高等数学 第七版 图书教材 同济大学数学系编"},
        {"goodsId": 10, "text": "飞利浦台灯 生活用品 LED 护眼灯"},
    ]})
    assert rebuild.status_code == 200
    assert rebuild.json()["total"] == 3

    resp = client.post("/ai/search", json={"query": "降噪耳机", "top_k": 3, "min_score": 0.0})
    assert resp.status_code == 200
    results = resp.json()["results"]
    assert results[0]["goodsId"] == 8


def test_index_upsert_replaces(client):
    client.post("/ai/index/rebuild", json={"items": [
        {"goodsId": 1, "text": "旧标题 耳机"},
    ]})
    client.post("/ai/index", json={"items": [
        {"goodsId": 1, "text": "新标题 台灯"},
    ]})
    resp = client.post("/ai/search", json={"query": "标题", "top_k": 5, "min_score": 0.0})
    assert len(resp.json()["results"]) == 1


def test_chat_falls_back_to_extractive_without_api_key(client):
    resp = client.post("/ai/chat", json={"question": "怎么退款", "top_k": 3})
    assert resp.status_code == 200
    body = resp.json()
    assert body["mode"] == "extractive"
    assert body["answer"]
    assert body["sources"], "应返回引用来源"


def test_chat_with_empty_question_still_answers(client):
    resp = client.post("/ai/chat", json={"question": "", "top_k": 3})
    assert resp.status_code == 200
    assert resp.json()["answer"]


def test_chat_without_context_skips_llm(client):
    """检索为空时不调模型：强制拒答，避免凭空生成。"""
    resp = client.post("/ai/chat", json={"question": "量子纠缠退相干是怎么回事", "top_k": 3})
    assert resp.status_code == 200
    body = resp.json()
    assert body["sources"] == []
    assert body["mode"] == "refused"
    assert body["refused"] is True
    assert body["answer"]


def test_health_reports_real_modes(client):
    body = client.get("/health").json()
    assert body["embedding"]["mode"] in ("vector", "tfidf")
    assert body["llm"]["mode"] in ("api", "extractive")
    assert "count" in body["index"]


def test_default_threshold_is_mode_aware(monkeypatch):
    """两种向量模式的余弦量级不同，默认阈值必须分模式取值。"""
    from app.config import settings

    monkeypatch.setattr(settings, "sim_threshold", 0.35)
    monkeypatch.setattr(settings, "sim_threshold_tfidf", 0.20)
    assert settings.default_threshold("vector") == 0.35
    assert settings.default_threshold("tfidf") == 0.20


def test_search_uses_default_threshold_when_omitted(client):
    """不传 min_score 时走模式默认阈值：命中项保留、低于阈值的噪声被丢弃。"""
    client.post("/ai/index/rebuild", json={"items": [
        {"goodsId": 1, "text": "索尼 WH-1000XM5 头戴式耳机 电子产品 行业领先的降噪"},
        {"goodsId": 2, "text": "无印良品 加湿器 生活用品 超声波加湿 大容量 4L"},
        {"goodsId": 3, "text": "高等数学 第七版 图书教材 同济大学数学系编"},
    ]})
    resp = client.post("/ai/search", json={"query": "能降噪的耳机", "top_k": 5})
    assert resp.status_code == 200
    results = resp.json()["results"]
    assert results, "默认阈值下应能召回耳机"
    assert results[0]["goodsId"] == 1

def test_internal_endpoints_fail_closed(client, monkeypatch):
    from app.config import settings
    assert client.get("/ai/ops/kb/shards", headers={"X-Ops-Token": "invalid"}).status_code == 401
    assert client.post("/ai/index/rebuild", json={"items": []}, headers={"X-Ops-Token": "invalid"}).status_code == 401
    monkeypatch.setattr(settings, "ops_token", "")
    assert client.get("/ai/ops/kb/shards").status_code == 401

def test_search_rejects_unbounded_top_k(client):
    assert client.post("/ai/search", json={"query": "test", "top_k": 101}).status_code == 422

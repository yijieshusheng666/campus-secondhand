"""Financial policy and SSE provenance regression against real retrieval/seed catalog."""
import hashlib
import json
from pathlib import Path

import pytest

from app.config import settings
from app.financial_policy import FINANCIAL_BOUNDARY, financial_text, public_evidence
from app.retrieval import Hit


def events(response):
    assert response.status_code == 200
    return [json.loads(row[5:]) for row in response.text.splitlines() if row.startswith("data:")]


@pytest.mark.parametrize("question", [
    "发布需要收费吗", "平台抽成多少", "怎么提现", "多久到账", "卖家怎么拿到货款",
    "毕业季卖教材需要交费吗", "怎么退款", "付款后谁保管资金",
    "发商品要交费吗", "上架用不用交钱", "卖出去后平台给我多少钱",
    "可以转到我的微信零钱吗", "货卖完之后得怎么把钱取出来", "平台有没有扣费规则",
])
def test_real_retrieval_and_sse_share_the_simulation_contract(client, question):
    direct=client.post("/ai/chat",json={"question":question}).json()
    stream=events(client.post("/ai/chat/stream",json={"question":question}))
    assert FINANCIAL_BOUNDARY in direct["answer"]
    assert FINANCIAL_BOUNDARY in stream[-1]["answer"]
    assert "每天限一次" not in direct["answer"]
    assert "每天限一次" not in stream[-1]["answer"]
    assert "金额不低于 10 元" not in stream[-1]["answer"]
    assert stream[0]["event"] == "meta" and stream[-1]["event"] == "done"
    assert "".join(e["text"] for e in stream if e["event"] == "delta") == stream[-1]["answer"]
    assert stream[0]["sources"] == stream[-1]["sources"]
    assert [s["id"] for s in stream[-1]["sources"]] == [s["id"] for s in direct["sources"]]
    if "我的" in question:
        assert direct["personal"] and stream[-1]["personal"]
        assert not direct["sources"] and not stream[-1]["sources"]


def hit(id_,title,content):
    return Hit(id=id_,title=title,content=content,source="测试资料",shard="faq",
               confidence=0.99,evidence="test")


def test_admin_stale_policy_is_preserved_but_cannot_become_money_authority(client,monkeypatch):
    from app.deps import knowledge
    from app.llm import llm
    stale=hit("F008","发布需要收费吗","不收费，提现时金额不低于 10 元且每天限一次。")
    custom=hit("custom","额外教程","平台收款后立即放款，请联系银行卡。")
    clean=hit("customhelp","编辑商品","在个人中心编辑标题。")
    def search(*args,**kwargs): return [stale,custom,clean],{}
    def never(*args,**kwargs): raise AssertionError("Financial answer must not call the model")
    monkeypatch.setattr(knowledge,"search",search)
    monkeypatch.setattr(llm,"generate",never)
    monkeypatch.setattr(llm,"stream",never)
    for question in ("发布需要收费吗","怎么操作","退款怎么处理"):
        direct=client.post("/ai/chat",json={"question":question}).json()
        stream=events(client.post("/ai/chat/stream",json={"question":question}))
        assert FINANCIAL_BOUNDARY in direct["answer"] and FINANCIAL_BOUNDARY in stream[-1]["answer"]
        assert "不低于 10 元" not in direct["answer"] and "每天限一次" not in stream[-1]["answer"]
        assert not ({"F008","custom"} & {s["id"] for s in direct["sources"]})
        assert not ({"F008","custom"} & {s["id"] for s in stream[0]["sources"]})


def test_nonfinancial_generated_output_guard_catches_split_money_claim_before_streaming(client,monkeypatch):
    from app.deps import knowledge
    from app.llm import llm
    clean=hit("edit","编辑商品","在个人中心打开商品编辑页修改标题。")
    monkeypatch.setattr(knowledge,"search",lambda *args,**kw:([clean],{}))
    monkeypatch.setattr(llm,"generate",lambda _: "平台可以提现十元")
    def bad_stream(_):
        yield "在个人中心打开商品编辑页，确认商品标题后保存。"
        yield "平台可以提"
        yield "现十元"
    monkeypatch.setattr(llm,"stream",bad_stream)
    direct=client.post("/ai/chat",json={"question":"怎么编辑商品"}).json()
    stream=events(client.post("/ai/chat/stream",json={"question":"怎么编辑商品"}))
    assert direct["mode"]=="extractive" and "提现" not in direct["answer"]
    assert stream[-1]["mode"]=="extractive" and "提现" not in stream[-1]["answer"]
    assert any(e["event"]=="error" for e in stream)
    assert "提现" not in "".join(e["text"] for e in stream if e["event"]=="delta")
    assert stream[-1]["sources"][0]["id"]=="edit"


def test_reviewed_seed_scope_all_current_financial_evidence_and_exact_legacy_migration():
    from app.knowledge import KnowledgeBase
    base=Path(__file__).parents[1]
    changes=json.loads((base/"app/policy_migration.json").read_text(encoding="utf-8"))
    assert {"C002","C004","C005","F008","G021","P001","P010"} <= changes.keys()
    legacy="不收费。平台对个人卖家免上架费和成交手续费，只有提现时金额不低于 10 元且每天限一次，也同样不收手续费。"
    assert hashlib.sha256(legacy.encode()).hexdigest()==changes["F008"]["content"][0]
    raw={"faq":{"items":[{"id":"F008","content":legacy},{"id":"admin_custom","content":"自己的配置"}]}}
    assert KnowledgeBase._migrate_shipped_policies(raw)
    assert "没有提现金额门槛" in raw["faq"]["items"][0]["content"]
    assert raw["faq"]["items"][1]["content"]=="自己的配置"
    custom={"faq":{"items":[{"id":"F008","content":"管理员自己改写条目"}]}}
    assert not KnowledgeBase._migrate_shipped_policies(custom)
    for path in (base/"data/knowledge").glob("*.json"):
        for item in json.loads(path.read_text(encoding="utf-8"))["items"]:
            if financial_text(item["title"]+"\n"+item["content"]):
                source=hit(item["id"],item["title"],item["content"])
                allowed,financial,_=public_evidence("怎么操作",[source])
                assert financial and allowed==[source], f"Unreviewed shipped financial text: {item['id']}"

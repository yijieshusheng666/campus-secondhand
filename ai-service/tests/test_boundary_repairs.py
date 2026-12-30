import base64
import io
import json
import pytest
from PIL import Image
from app.assist import extract_prices, negotiate_scripts, summarize
from app.retrieval import lexical_support


UNKNOWN = ["冰河外星神秘粒子BAbd9655125何为无意义的符号", "量子蜂巢幽灵超导矿石ZXQBAbd9655125的制造规范是什么", "超导矿石制造规范是什么"]


@pytest.mark.parametrize("question", UNKNOWN)
def test_actual_unknown_queries_are_refused_and_record_nonprivate_miss(client, question):
    before = client.get("/ai/ops/stats/summary").json()["data"]["refused"]
    answer = client.post("/ai/chat", json={"question":question}).json()
    assert answer["refused"] and answer["mode"] == "refused" and not answer["sources"]
    events = [json.loads(line[5:]) for line in client.post("/ai/chat/stream", json={"question":question}).text.splitlines() if line.startswith("data:")]
    assert events[-1]["event"] == "done" and events[-1]["refused"] and events[-1]["sources"] == []
    after = client.get("/ai/ops/stats/summary").json()["data"]["refused"]
    assert after == before + 2
    latest = client.get("/ai/ops/stats/misses").json()["data"][0]
    assert latest["question"] == "其他问题" and question not in json.dumps(latest, ensure_ascii=False)


@pytest.mark.parametrize("question, expected", [("怎么发布闲置","F007"),("怎么退款","F003"),("发布的规范是什么","R009"),("中区在哪面交","C007"),("校园卡可以卖吗","C009"),("教材一般多少钱","P003")])
def test_actual_topic_coverage_keeps_in_domain_sources(client, question, expected):
    response=client.post("/ai/chat",json={"question":question}).json()
    assert not response["refused"], response
    assert expected in [s["id"] for s in response["sources"]], response


def test_actual_weak_generic_match_is_not_a_topic_anchor():
    from app.deps import knowledge
    hits, trace = knowledge.search(UNKNOWN[1])
    assert "R009" in trace["insufficient_topic_evidence"] and not hits
    assert lexical_support("矿石制造规范", ["规范"])[0] is False
    assert lexical_support("怎么发布闲置", ["发布"])[0] is True
    assert lexical_support("发布发布发布规范", ["发布"])[0] is True


def test_meeting_time_and_other_numbers_are_not_prices():
    messages=[{"role":"mine","content":"明天下午15点在图书馆门口见，可以吗？"},{"role":"peer","content":"教学楼302室，2026年12月30日，95新，42码，买2块拼图"}]
    result=summarize(messages,"合成教材",10)
    assert result["stats"]["prices"] == [] and "没谈到价格" in result["summary"]
    assert extract_prices(["¥0，最低280，售价300元，200块钱", "明天15:30见面，AB123，2块拼图", "价格能商量吗", "270吧"]) == ["0","280","300"]
    assert extract_prices(["多少钱？","280吧"]) == ["280"]
    assert extract_prices(["几点见？","15"]) == []
    assert extract_prices(["¥0，30元，50块，最低 25，2026年，20点"]) == ["0","30","50"]


def test_configured_model_summary_cannot_invent_money_and_gift_bypasses_model(client,monkeypatch):
    from app.routers import assist as route
    monkeypatch.setattr(route.llm,"available",lambda:True)
    calls=[]
    def fabricated(*a,**kw):
        calls.append(1)
        return "双方谈到 15 元并在图书馆见面"
    monkeypatch.setattr(route.llm,"generate",fabricated)
    response=client.post("/ai/summarize",json={"messages":[{"role":"mine","content":"明天下午15点图书馆见"}],"goodsTitle":"教材","goodsPrice":10}).json()
    assert response["mode"] == "rule" and "15 元" not in response["summary"] and response["stats"]["prices"] == []
    gift=client.post("/ai/negotiate",json={"goodsTitle":"赠送课本","goodsPrice":0}).json()
    assert len(calls)==1 and gift["mode"]=="rule" and len(gift["scripts"])==3
    assert not any("超我预算" in s["text"] or "便宜" in s["text"] or "最低价" in s["text"] for s in gift["scripts"])
    assert "0元赠送" in gift["scripts"][0]["text"]
    assert "最低价" in negotiate_scripts("未报价",None)[-1]["text"]
    assert "0.01 元" in negotiate_scripts("一分钱货品",0.01)[1]["text"]


def test_no_model_vision_rejects_truncated_real_magic_and_accepts_valid_png_fallback(client,monkeypatch):
    from app.routers import vision as route
    monkeypatch.setattr(route,"available",lambda:False)
    def never(*a,**kw): raise AssertionError("provider should not be invoked")
    monkeypatch.setattr(route,"recognize",never)
    truncated=base64.b64encode(b"\x89PNG\r\n\x1a\nAAAA").decode()
    assert client.post("/ai/vision",json={"image":truncated,"mime":"image/png"}).status_code == 400
    buffer=io.BytesIO(); Image.new("RGB",(2,2)).save(buffer,"PNG")
    valid=base64.b64encode(buffer.getvalue()).decode()
    assert client.post("/ai/vision",json={"image":valid,"mime":"image/jpeg"}).status_code == 400
    fallback=client.post("/ai/vision",json={"image":valid,"mime":"image/png"})
    assert fallback.status_code==200 and fallback.json()["available"] is False and "未配置" in fallback.json()["message"]

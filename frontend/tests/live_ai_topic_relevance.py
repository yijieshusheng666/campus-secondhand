"""Real isolated Chromium + Java + MySQL + Python topic-relevance acceptance.

CAMPUS_TEST_ISOLATED=1 CAMPUS_BASE=http://127.0.0.1:15601
WEB_ADMIN_STUID=... WEB_ADMIN_PASSWORD=...
python frontend/tests/live_ai_topic_relevance.py [--chrome PATH]
All browser and HTTP requests use the real application; no interception or
external model credentials. The synthetic knowledge fixture is deleted in finally.
"""
import argparse
import json
import os
import time
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

BASE = os.environ["CAMPUS_BASE"].rstrip("/")
assert os.environ.get("CAMPUS_TEST_ISOLATED") == "1"
parsed = urlparse(BASE)
assert (parsed.scheme in ("http", "https") and parsed.hostname in ("127.0.0.1", "localhost")
        and parsed.port and not any((parsed.path, parsed.query, parsed.fragment, parsed.username, parsed.password)))
HDR = {"X-CSRF-Guard": "1", "Origin": BASE}
DOC = "QAR4947139"
TITLE = "R4K947139 校园合成知识查验"
REFUSAL_TEXT = "没有找到足够相关的内容"


def request(context, method, path, **kwargs):
    r = context.request.fetch(BASE + path, method=method, headers=HDR, **kwargs)
    if r.status == 429:
        retry_after = int(r.headers["retry-after"])
        assert 0 < retry_after <= 300
        time.sleep(retry_after + 1)
        r = context.request.fetch(BASE + path, method=method, headers=HDR, **kwargs)
    assert r.ok, (r.status, r.text()[:500])
    return r.json()


def chat(context, question, history=None):
    return request(context, "POST", "/api/ai/chat", data={
        "question": question, "history": history or [],
    })


def assert_refused(answer):
    assert answer["refused"] is True and answer["sources"] == [], answer
    assert REFUSAL_TEXT in answer["answer"], answer


def ids(answer):
    return [source["id"] for source in answer["sources"]]


def ask(panel, question, clear=True):
    if clear:
        panel.get_by_role("button", name="清空", exact=True).click()
    messages = panel.locator(".message.ai")
    before = messages.count()
    panel.locator(".chat-input input").fill(question)
    panel.get_by_role("button", name="发送", exact=True).click()
    expect(messages).to_have_count(before + 1, timeout=15000)
    expect(panel.get_by_role("button", name="发送", exact=True)).to_be_visible(timeout=45000)
    return messages.last


def assert_ui_refused(message):
    expect(message).to_contain_text(REFUSAL_TEXT)
    expect(message.locator(".knowledge-source")).to_have_count(0)


def ui_ids(message):
    sources = message.locator(".knowledge-source")
    result = []
    for source in sources.all():
        source.locator("summary").click()
        result.append(source.locator(".knowledge-id").inner_text())
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--chrome")
    args = parser.parse_args()
    checks = []
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            headless=True, executable_path=args.chrome,
            channel=None if args.chrome else (os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome") or None),
        )
        guest = browser.new_context(viewport={"width": 1280, "height": 850})
        admin = browser.new_context()
        health = request(guest, "GET", "/api/ai/health")
        assert health["ready"] and health["embedding"]["mode"] == "tfidf"
        assert health["llm"]["mode"] == "extractive", health
        request(admin, "POST", "/api/login", form={
            "stuid": os.environ["WEB_ADMIN_STUID"],
            "password": os.environ["WEB_ADMIN_PASSWORD"],
        })
        page = guest.new_page()
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.goto(BASE + "/", wait_until="domcontentloaded")
        page.get_by_title("智能客服 (v3)").click()
        panel = page.locator(".chat-panel")
        expect(panel).to_be_visible()
        # Actual original query on clean catalog, then an independent semantic
        # subject without identifier and previous-knowledge contamination.
        for question in [TITLE, "校园合成知识查验", "毕业季专场的量子蜂巢超导矿石制造规范"]:
            answer = chat(guest, question)
            assert_refused(answer)
            assert_ui_refused(ask(panel, question))
            checks.append({"mode": "WEB_HTTP", "question": question, "refused": True, "ids": []})
        history = [{"role": "user", "content": "毕业季专场交易规则是什么"}]
        answer = chat(guest, "那量子蜂巢幽灵矿石呢", history)
        assert_refused(answer)
        good = ask(panel, history[0]["content"])
        assert any("C004" in value for value in ui_ids(good))
        assert_ui_refused(ask(panel, "那量子蜂巢幽灵矿石呢", clear=False))
        checks.append({"mode": "WEB_HTTP", "question": "explicit unrelated follow-up", "refused": True})
        # Short, paraphrased and real continuation questions still surface
        # sources; do not infer success merely from non-refusal.
        for question, expected in [
            ("在哪面交比较安全", {"C001", "C002"}),
            ("校园卡可以卖吗", {"C009"}),
            ("怎么发布闲置", {"F007"}),
            ("怎么退款", {"F003", "G005", "R005"}),
        ]:
            answer = chat(guest, question)
            assert not answer["refused"] and expected.intersection(ids(answer)), answer
            checks.append({"mode": "HTTP", "question": question, "ids": ids(answer)})
        msg = ask(panel, "线代教材多少钱")
        assert any("P003" in value for value in ui_ids(msg))
        msg = ask(panel, "那大英呢", clear=False)
        assert any("P003" in value for value in ui_ids(msg))
        checks.append({"mode": "WEB", "question": "线代教材多少钱 → 那大英呢", "id": "P003"})

        path = "/api/ai/ops/kb/entries"
        entry = {"id": DOC, "shard": "faq", "title": TITLE,
                 "content": "合成规则版本甲ALPHA947139：仅演示图书借阅。", "tags": ["合成测试"],
                 "source": "合成来源"}
        created = request(admin, "POST", path, data=entry)
        assert created["created"] and created["id"] == DOC
        try:
            first = chat(guest, TITLE)
            assert not first["refused"] and "ALPHA947139" in first["answer"] and DOC in ids(first)
            msg = ask(panel, TITLE)
            expect(msg).to_contain_text("ALPHA947139")
            assert any(DOC in value for value in ui_ids(msg))
            checks.append({"mode": "WEB_HTTP", "question": TITLE, "phase": "created", "id": DOC})
            direct = chat(guest, DOC)
            assert not direct["refused"] and ids(direct) == [DOC]
            wrong = chat(guest, TITLE + " ZXQ-84937")
            assert_refused(wrong)
            checks.append({"mode": "HTTP", "question": "exact known identifier / extra unknown identifier", "id": DOC})
            update = request(admin, "PUT", f"{path}/{DOC}", data={
                "title": TITLE, "shard": "faq",
                "content": "合成规则版本乙BETA947139：仅演示文具借阅。",
            })
            assert update["created"] is False
            current = chat(guest, TITLE)
            assert DOC in ids(current) and "BETA947139" in current["answer"] and "ALPHA947139" not in current["answer"]
            msg = ask(panel, TITLE)
            expect(msg).to_contain_text("BETA947139")
            expect(msg).not_to_contain_text("ALPHA947139")
            assert any(DOC in value for value in ui_ids(msg))
            checks.append({"mode": "WEB_HTTP", "question": TITLE, "phase": "updated", "id": DOC})
        finally:
            request(admin, "DELETE", f"{path}/{DOC}")
        after = chat(guest, TITLE)
        assert_refused(after)
        assert "BETA947139" not in after["answer"]
        assert_ui_refused(ask(panel, TITLE))
        assert_refused(chat(guest, DOC))
        checks.append({"mode": "WEB_HTTP", "question": TITLE, "phase": "deleted", "ids": []})
        # Actual admin read only exposes anonymous miss bucket, not test phrase.
        misses = request(admin, "GET", "/api/ai/ops/stats/misses")["data"]
        assert any(item["question"] == "其他问题" for item in misses)
        assert TITLE not in json.dumps(misses, ensure_ascii=False)
        checks.append({"mode": "HTTP", "question": "anonymized miss", "bucket": "其他问题"})
        assert not errors, errors
        browser.close()
    print(json.dumps({"checks": checks, "pass": len(checks), "pageErrors": []}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

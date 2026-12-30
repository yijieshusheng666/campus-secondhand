"""Run against the actual isolated Spring Boot + MySQL + FastAPI Web stack.

Usage: python frontend/tests/live_ai_web.py http://127.0.0.1:15186 [--chrome PATH]
No login, third-party model API or payment is required. Only the explicit 429
scenario intercepts a request; all normal SSE and health calls use the real app.
"""
import argparse
import json
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright


def ask(panel, question):
    ai_messages = panel.locator(".message.ai")
    count = ai_messages.count()
    panel.locator(".chat-input input").fill(question)
    panel.get_by_role("button", name="发送", exact=True).click()
    expect(ai_messages).to_have_count(count + 1, timeout=10000)
    expect(panel.get_by_role("button", name="发送", exact=True)).to_be_visible(timeout=45000)
    return ai_messages.last


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("base")
    parser.add_argument("--chrome",default=None)
    args = parser.parse_args()
    base = args.base.rstrip("/")
    assert urlparse(base).hostname in ("127.0.0.1","localhost"), "Only isolated local test stacks"
    reports = []
    with sync_playwright() as pw:
        browser=pw.chromium.launch(headless=True, executable_path=args.chrome)
        page=browser.new_page()
        health_requests=[]
        browser_errors=[]
        page.on("pageerror",lambda error:browser_errors.append(str(error)))
        page.on("request",lambda request:health_requests.append(request.url) if "/api/ai/health" in request.url else None)
        page.goto(base+"/",wait_until="domcontentloaded")
        fab=page.get_by_title("智能客服 (v3)")
        expect(fab).to_be_visible(timeout=15000)
        page.wait_for_timeout(600)
        assert not health_requests,"Hidden panel must not consume AI health quota"
        fab.click()
        panel=page.locator(".chat-panel")
        expect(panel).to_be_visible()
        expect(panel.get_by_text("可用 · 词项匹配检索",exact=False)).to_be_visible(timeout=15000)
        assert len(health_requests)==1, health_requests
        panel.get_by_title("关闭").click()
        expect(panel).to_be_hidden()
        fab.click()
        expect(panel).to_be_visible()
        page.wait_for_timeout(300)
        assert len(health_requests)==1,"Same panel must reuse cached health"
        reports.append("PASS: actual health once when shown; hidden + reopen cached")

        fee=ask(panel,"发布需要收费吗")
        expect(fee).to_contain_text("仅模拟交易状态")
        expect(fee).not_to_contain_text("每天限一次")
        expect(fee).not_to_contain_text("金额不低于 10 元")
        reports.append("PASS: real SSE indirect fee/payout policy")

        panel.get_by_role("button",name="清空",exact=True).click()
        cited=ask(panel,"怎么发布闲置")
        source=cited.locator(".knowledge-source").first
        expect(source).to_be_visible()
        expect(source.locator("summary")).not_to_be_empty()
        source.locator("summary").click()
        assert source.evaluate("(el) => el.open")
        expect(source.locator(".knowledge-id")).to_contain_text("条目编号")
        reports.append("PASS: real SSE public provenance and expandable evidence")

        personal=ask(panel,"我的订单")
        expect(personal).to_contain_text("请先登录")
        expect(personal.locator(".knowledge-sources")).to_have_count(0)
        reports.append("PASS: guest private request cannot expose public citation metadata")
        assert not browser_errors,browser_errors
        page.close()

        # A fresh context deliberately injects only the observed health-429
        # failure; do not consume actual service/IP quotas just to test this UI.
        page=browser.new_page()
        hits=[]
        def limited(route):
            hits.append(route.request.url)
            route.fulfill(status=429,headers={"Retry-After":"60"},content_type="application/json",body='{"message":"RATE_LIMITED"}')
        page.route("**/api/ai/health",limited)
        page.goto(base+"/",wait_until="domcontentloaded")
        fab=page.get_by_title("智能客服 (v3)")
        expect(fab).to_be_visible(timeout=15000)
        page.wait_for_timeout(600)
        assert not hits
        fab.click()
        panel=page.locator(".chat-panel")
        expect(panel.get_by_text("检测暂受限，并非服务离线",exact=True)).to_be_visible()
        expect(panel.get_by_text("服务暂不可用",exact=True)).to_have_count(0)
        panel.get_by_role("button",name="重新检测").click()
        panel.get_by_title("关闭").click()
        expect(panel).to_be_hidden()
        fab.click()
        expect(panel.get_by_text("检测暂受限，并非服务离线",exact=True)).to_be_visible()
        assert len(hits)==1,"Retry-After should prevent another health request"
        reports.append("PASS: injected 429 is detection-limited, not false offline; reopen/recheck does not repeat")
        browser.close()
    print(json.dumps(reports,ensure_ascii=False,indent=2))


if __name__=="__main__":
    main()

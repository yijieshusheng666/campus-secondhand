"""Chromium production-bundle test with deliberately delayed/mock responses.
Verifies browser cancellation, pagination deduplication and status-aware fallback.
Real DB freshness is separately exercised by TradeIntegrationTest and dispute_real_e2e.py.
"""
import os
import threading
import time
from http.server import ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
from playwright.sync_api import sync_playwright, expect
from browser_smoke import Handler, DIST

TRACE = []
OLD_STARTED = threading.Event()
def goods(id, title, status="在售"):
    return {"id": id, "userId": 2, "title": title, "status": status,
            "category": "图书教材", "price": 12, "images": []}
OLD = goods(1,"旧结果不得覆盖")
NEW = goods(2,"新查询精确结果")
NEXT = goods(3,"分页结果")
HIDDEN = goods(4,"不可售数据","已售")

class SearchHandler(Handler):
    def do_GET(self):
        parsed = urlparse(self.path)
        args = parse_qs(parsed.query)
        kw = args.get("keyword", [""])[0]
        if parsed.path == "/api/goods":
            if kw:
                TRACE.append(("keyword", kw))
            return self.reply([])
        if parsed.path != "/api/ai/search":
            return super().do_GET()
        page = int(args.get("page", ["1"])[0])
        TRACE.append(("ai", kw, page))
        if kw == "旧查询":
            OLD_STARTED.set()
            time.sleep(1.2)
            rows = [OLD]
        elif kw == "拒绝查询":
            return self.reply({"success": False, "message": "搜索参数无效"}, 400)
        elif kw == "新查询":
            rows = [NEW] if page == 1 else [NEW, NEXT, HIDDEN]
        else:
            rows = []
        try:
            self.reply({"success": True, "semantic": True, "embeddingMode": "tfidf",
                        "searchMode": "keyword", "data": rows, "hasMore": kw == "新查询" and page == 1})
        except (BrokenPipeError, ConnectionResetError):
            pass # Expected once the real browser aborts the intentionally delayed request.

def main():
    assert (DIST/"index.html").exists(), "Run npm run build first"
    server = ThreadingHTTPServer(("127.0.0.1", 0), SearchHandler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome") or None, headless=True)
            page = browser.new_page()
            errors=[]
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.goto(f"http://127.0.0.1:{server.server_port}/")
            search = page.get_by_placeholder("搜校园好物", exact=False)
            btn = page.get_by_role("button", name="搜一搜", exact=True)
            search.fill("旧查询")
            with page.expect_request(lambda r: "/api/ai/search?" in r.url):
                btn.click()
            assert OLD_STARTED.wait(3)
            search.fill("新查询")
            btn.click()
            expect(page.locator(".goods-card").first).to_contain_text(NEW["title"])
            # Old request completes behind the newer query: it must not render.
            page.wait_for_timeout(1400)
            expect(page.locator(".goods-card")).to_have_count(1)
            expect(page.get_by_text(OLD["title"])).to_have_count(0)
            expect(page.locator(".sm-tag")).to_contain_text("关键词匹配")
            print("PASS late obsolete query cannot overwrite current search", flush=True)
            page.get_by_role("button", name="加载更多", exact=True).click()
            expect(page.locator(".goods-card")).to_have_count(2)
            expect(page.locator(".goods-card").last).to_contain_text(NEXT["title"])
            expect(page.get_by_text(HIDDEN["title"])).to_have_count(0)
            expect(page.get_by_role("button", name="加载更多", exact=True)).to_have_count(0)
            print("PASS later page deduplicates and filters non-public rows", flush=True)
            search.fill("拒绝查询")
            btn.click()
            expect(page.locator(".search-alert")).to_contain_text("搜索参数无效")
            assert ("keyword", "拒绝查询") not in TRACE
            expect(page.get_by_text("没找到匹配的宝贝，换个说法试试")).to_have_count(0)
            print("PASS actual validation response is distinct from no result and never falls back", flush=True)
            before = len(TRACE)
            search.fill("😀"*501)
            btn.click()
            expect(page.locator(".search-alert")).to_contain_text("500")
            page.wait_for_timeout(250)
            assert len(TRACE) == before
            assert not errors, errors
            print("PASS over-limit input has no request and no browser exception", flush=True)
            browser.close()
    finally:
        server.shutdown()
        server.server_close()

if __name__ == "__main__":
    main()

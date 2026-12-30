"""Production-bundle browser regression against isolated mock HTTP responses.
Real Java/MySQL checks are in session_boundaries_live.py; this adds deterministic
out-of-order and denied-response tests, without pretending mock API is the backend.
"""
import json
import os
import threading
import time
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import expect, sync_playwright
import browser_smoke as smoke

if os.environ.get("CAMPUS_BOUNDARY_DIST"):
    smoke.DIST = Path(os.environ["CAMPUS_BOUNDARY_DIST"])
HISTORY = [{"id": 901, "goodsId": 12, "fromUserId": 4, "toUserId": 1,
            "content": "Disabled peer history remains readable", "createdAt": "2026-12-30T09:00:00"}]
CONVERSATIONS = [{"goodsId": 11, "peerId": 3, "goodsTitle": "Second listing", "peerName": "Second peer"},
                 {"goodsId": 12, "peerId": 4, "goodsTitle": "Archived listing", "peerName": "Disabled peer"}]
POSTS = []
SLOW_PEER = False

class Handler(smoke.Handler):
    def do_GET(self):
        parsed = urlparse(self.path)
        path, query = parsed.path, parse_qs(parsed.query)
        if path == "/api/messages/conversations":
            return self.reply(CONVERSATIONS)
        if path == "/api/messages":
            pair = (query.get("goodsId", [""])[0], query.get("peerId", [""])[0])
            if pair == ("10", "2"):
                return self.reply([])
            if pair == ("11", "3"):
                return self.reply([{"id": 801, "fromUserId": 3, "toUserId": 1, "content": "Second peer message",
                                    "createdAt": "2026-12-30T09:00:00"}])
            if pair == ("12", "4"):
                return self.reply(HISTORY)
            if pair == ("13", "2"):
                time.sleep(0.7)
                try: return self.reply([])
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError): return
            return self.reply({}, 403 if pair[0] == "10" else 404)
        if path.startswith("/api/users/"):
            target = path.rsplit("/", 1)[1]
            if target == "2" and SLOW_PEER:
                time.sleep(0.8)
            if target in ("2", "3"):
                try: return self.reply({"id": int(target), "username": "First peer" if target == "2" else "Second peer"})
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError): return
            return self.reply({}, 404)
        if path.startswith("/api/goods/"):
            gid = path.rsplit("/", 1)[1]
            if gid in ("10", "11", "13"):
                return self.reply({"id": int(gid), "title": "Listing " + gid, "price": 30,
                                   "userId": 3 if gid == "11" else 2, "status": "在售", "images": []})
            return self.reply({}, 404)
        if path in ("/api/wanted", "/api/wanted/open"):
            return self.reply([])
        return super().do_GET()

    def do_POST(self):
        if urlparse(self.path).path == "/api/messages":
            POSTS.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
            return self.reply({"success": True})
        return super().do_POST()

def main():
    assert smoke.DIST.is_dir(), "Build frontend production dist first"
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = "http://127.0.0.1:%d" % server.server_port
    failures, errors = [], []
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome") or None, headless=True)
            context = browser.new_context(viewport={"width": 1280, "height": 900})
            page = context.new_page()
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.goto(base + "/login")
            smoke.login(page, "student")

            def case(name, fn):
                try:
                    fn()
                    print("PASS", name, flush=True)
                except Exception as e:
                    failures.append(name)
                    print("FAIL", name, str(e)[:500], flush=True)

            def direct(gid, peer):
                with page.expect_response(lambda r: urlparse(r.url).path == "/api/messages"):
                    page.goto(base + f"/messages?goodsId={gid}&peerId={peer}", wait_until="domcontentloaded")
                expect(page.locator(".msg-layout")).to_be_visible()

            def invalid_missing():
                direct(999, 999)
                expect(page.locator(".msg-page .chat-input")).to_have_count(0)
                expect(page.locator(".conversation-error")).to_be_visible()
                assert not POSTS

            def invalid_unauthorized():
                direct(10, 3)
                expect(page.locator(".msg-page .chat-input")).to_have_count(0)
                expect(page.locator(".conversation-error")).to_be_visible()
                assert not POSTS

            def valid_new():
                direct(10, 2)
                expect(page.locator(".chat-peer")).to_contain_text("First peer")
                field = page.locator(".msg-page .chat-input input")
                field.fill("Synthetic initial message")
                with page.expect_response(lambda r: urlparse(r.url).path == "/api/messages" and r.request.method == "POST"):
                    page.locator(".msg-page .chat-input button").click()
                assert POSTS[-1]["goodsId"] == 10 and POSTS[-1]["toUserId"] == 2

            def history_disabled():
                direct(12, 4)
                expect(page.get_by_text(HISTORY[0]["content"], exact=True)).to_be_visible()
                expect(page.locator(".msg-page .chat-input button")).to_be_disabled()

            def stale_selection():
                global SLOW_PEER
                SLOW_PEER = True
                with page.expect_request(lambda r: urlparse(r.url).path == "/api/users/2"):
                    page.goto(base + "/messages?goodsId=13&peerId=2", wait_until="domcontentloaded")
                page.locator(".conv-item").filter(has_text="Second listing").click()
                expect(page.locator(".chat-peer")).to_contain_text("Second peer")
                expect(page.get_by_text("Second peer message", exact=True)).to_be_visible()
                page.wait_for_timeout(1000)
                SLOW_PEER = False
                expect(page.locator(".chat-peer")).to_contain_text("Second peer")
                expect(page.get_by_text("First peer", exact=False)).to_have_count(0)

            def browser_history_routes():
                direct(10, 2)
                expect(page.locator(".chat-peer")).to_contain_text("First peer")
                page.locator(".conv-item").filter(has_text="Second listing").click()
                expect(page.locator(".chat-peer")).to_contain_text("Second peer")
                page.go_back()
                expect(page.locator(".chat-peer")).to_contain_text("First peer")
                page.go_forward()
                expect(page.locator(".chat-peer")).to_contain_text("Second peer")

            def narrow_missing():
                page.set_viewport_size({"width": 375, "height": 800})
                direct(999, 999)
                expect(page.locator(".conversation-error")).to_be_visible()
                expect(page.locator(".msg-page .chat-input")).to_have_count(0)
                page.locator(".conversation-error .chat-back").click()
                expect(page).to_have_url(base + "/messages")
                expect(page.locator(".conv-list")).to_be_visible()
                page.set_viewport_size({"width": 1280, "height": 900})

            def keyboard_routes():
                page.goto(base + "/wanted")
                links = page.locator(".tabs").get_by_role("link")
                expect(links).to_have_count(2)
                expect(links.first).to_have_attribute("aria-current", "page")
                links.first.focus()
                page.keyboard.press("Tab")
                expect(links.last).to_be_focused()
                page.keyboard.press("Enter")
                expect(page).to_have_url(base + "/wanted/square")
                expect(page.locator(".tabs").get_by_role("link").last).to_have_attribute("aria-current", "page")
                square = page.locator(".tabs").get_by_role("link")
                square.first.focus()
                page.keyboard.press("Enter")
                expect(page).to_have_url(base + "/wanted")

            for name, fn in [("missing pair", invalid_missing), ("forbidden pair", invalid_unauthorized),
                             ("new authorized contact", valid_new), ("history disabled recipient", history_disabled),
                             ("stale selection", stale_selection), ("browser history routes", browser_history_routes),
                             ("narrow missing", narrow_missing), ("keyboard page navigation", keyboard_routes)]:
                case(name, fn)
            browser.close()
        assert not errors, errors
        assert not failures, failures
    finally:
        server.shutdown()
        server.server_close()

if __name__ == "__main__":
    main()

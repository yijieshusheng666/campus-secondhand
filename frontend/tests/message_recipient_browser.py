"""Deterministic Chromium contract regression for live conversation capability.
Mock HTTP is intentionally isolated; message_recipient_live.py verifies real Java/MySQL.
"""
import json
import os
import threading
from http.server import ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse
from playwright.sync_api import expect, sync_playwright
import browser_smoke as smoke

CAPABILITY = "X-Conversation-Recipient-Available"
PEERS = {2: True, 3: True}
HISTORY = {
    10: [{"id": 101, "goodsId": 10, "fromUserId": 2, "toUserId": 1,
          "content": "Existing first chat", "createdAt": "2026-12-30T09:00:00"}],
    11: [{"id": 102, "goodsId": 11, "fromUserId": 3, "toUserId": 1,
          "content": "Existing second chat", "createdAt": "2026-12-30T09:00:00"}],
}
CONVERSATIONS = [{"goodsId": 10, "peerId": 2, "goodsTitle": "First listing", "peerName": "First peer"},
                 {"goodsId": 11, "peerId": 3, "goodsTitle": "Second listing", "peerName": "Second peer"}]
POSTS, READS = [], []

class Handler(smoke.Handler):
    def conversation(self, gid, available):
        payload = json.dumps(HISTORY[gid]).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header(CAPABILITY, str(available).lower())
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        try:
            self.wfile.write(payload)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass

    def do_GET(self):
        parsed = urlparse(self.path)
        path = parsed.path
        if path == "/api/messages/conversations":
            return self.reply(CONVERSATIONS)
        if path == "/api/messages":
            if not smoke.SESSIONS.get(self.session()):
                return self.reply({"success": False}, 401)
            query = parse_qs(parsed.query)
            gid = int(query.get("goodsId", ["0"])[0])
            peer = int(query.get("peerId", ["0"])[0])
            if (gid, peer) not in [(10, 2), (11, 3)]:
                return self.reply({"success": False}, 403)
            READS.append((gid, PEERS[peer]))
            return self.conversation(gid, PEERS[peer])
        if path.startswith("/api/users/"):
            uid = int(path.rsplit("/", 1)[1])
            if uid in PEERS and PEERS[uid]:
                return self.reply({"id": uid, "username": "First peer" if uid == 2 else "Second peer"})
            return self.reply({}, 404)
        if path.startswith("/api/goods/"):
            gid = int(path.rsplit("/", 1)[1])
            if gid in HISTORY:
                return self.reply({"id": gid, "title": "Listing " + str(gid), "price": 20,
                                   "userId": 2 if gid == 10 else 3, "status": "在售", "images": []})
            return self.reply({}, 404)
        return super().do_GET()

    def do_POST(self):
        if urlparse(self.path).path != "/api/messages":
            return super().do_POST()
        assert self.headers.get("X-CSRF-Guard") == "1"
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        POSTS.append(body.copy())
        gid, peer = body["goodsId"], body["toUserId"]
        if not PEERS.get(peer):
            return self.reply({"success": False, "code": "RECIPIENT_UNAVAILABLE", "message": "接收人不可用"}, 400)
        if body["content"] == "Synthetic validation failure":
            return self.reply({"success": False, "message": "消息内容无效"}, 400)
        if body["content"] == "Synthetic network failure":
            return self.reply({"success": False, "message": "暂时不可用"}, 503)
        HISTORY[gid].append({"id": 500 + len(POSTS), "goodsId": gid, "fromUserId": 1, "toUserId": peer,
                             "content": body["content"], "createdAt": "2026-12-30T09:01:00"})
        return self.reply({"success": True})

def main():
    assert smoke.DIST.is_dir(), "Run npm run build first"
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{server.server_port}"
    errors = []
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome") or None, headless=True)
            page = browser.new_page(viewport={"width": 1280, "height": 900})
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.goto(base + "/login")
            smoke.login(page, "student")
            field = page.locator(".msg-page .chat-input input")
            send = page.locator(".msg-page .chat-input button")

            def enter_first():
                page.goto(base + "/messages?goodsId=10&peerId=2")
                expect(page.get_by_text("Existing first chat", exact=True)).to_be_visible()

            def send_text(text,status,code=None):
                field.fill(text)
                with page.expect_response(lambda r:urlparse(r.url).path=="/api/messages" and r.request.method=="POST") as reply:
                    send.click()
                assert reply.value.status == status, reply.value.status
                if code is not None:
                    assert reply.value.json().get("code")==code

            enter_first()
            expect(send).to_be_enabled()
            PEERS[2]=False
            send_text("Synthetic unsent draft",400,"RECIPIENT_UNAVAILABLE")
            expect(send).to_be_disabled(timeout=1500)
            expect(field).to_be_disabled()
            expect(field).to_have_value("Synthetic unsent draft")
            expect(page.get_by_text("Existing first chat",exact=True)).to_be_visible()
            expect(page.locator(".conversation-unavailable")).to_be_visible()
            count=len(POSTS)
            page.keyboard.press("Enter")
            page.wait_for_timeout(200)
            assert len(POSTS)==count
            print("PASS authoritative denied send locks composer and retains unsent draft/history",flush=True)

            PEERS[2]=True
            expect(send).to_be_enabled(timeout=7500)
            expect(field).to_have_value("Synthetic unsent draft")
            assert len(POSTS)==count, "draft must not auto-send on reenabling"
            send.click()
            expect(page.get_by_text("Synthetic unsent draft",exact=True)).to_be_visible()
            expect(field).to_have_value("")
            print("PASS authorized polling re-enables same conversation without auto-send",flush=True)

            send_text("Synthetic validation failure",400)
            expect(send).to_be_enabled()
            expect(field).to_have_value("Synthetic validation failure")
            send_text("Synthetic network failure",503)
            expect(send).to_be_enabled()
            expect(field).to_have_value("Synthetic network failure")
            print("PASS generic validation and transport failures do not imply disabled recipient",flush=True)

            PEERS[2]=False
            count=len(POSTS)
            expect(send).to_be_disabled(timeout=7500)
            expect(page.get_by_text("Existing first chat",exact=True)).to_be_visible()
            assert len(POSTS)==count
            enter_first()
            expect(send).to_be_disabled()
            expect(page.get_by_text("Existing first chat",exact=True)).to_be_visible()
            PEERS[2]=True
            expect(send).to_be_enabled(timeout=7500)
            print("PASS idle polling and direct history re-entry reconcile actual capability",flush=True)

            # Delay an earlier successful availability response from the same conversation.
            held=[]
            def hold_first(route):
                if route.request.method=="GET" and "goodsId=10" in route.request.url and not held:
                    real=route.fetch()
                    assert real.headers[CAPABILITY.lower()]=="true"
                    held.append((route,real))
                else:
                    route.continue_()
            page.route("**/api/messages?*",hold_first)
            try:
                for _ in range(65):
                    if held: break
                    page.wait_for_timeout(125)
                assert held,"did not obtain prior availability poll"
                PEERS[2]=False
                send_text("Synthetic stale true draft",400,"RECIPIENT_UNAVAILABLE")
                expect(send).to_be_disabled(timeout=1500)
                try: held[0][0].fulfill(response=held[0][1])
                except Exception: pass
                page.wait_for_timeout(300)
                expect(send).to_be_disabled()
                expect(field).to_have_value("Synthetic stale true draft")
            finally:
                page.unroute("**/api/messages?*",hold_first)
            print("PASS delayed older true capability cannot undo explicit denied send",flush=True)

            # Delay a false capability for first peer, switch to second authorized peer.
            held=[]
            def hold_old_peer(route):
                if route.request.method=="GET" and "goodsId=10" in route.request.url and not held:
                    real=route.fetch()
                    assert real.headers[CAPABILITY.lower()]=="false"
                    held.append((route,real))
                else:
                    route.continue_()
            page.route("**/api/messages?*",hold_old_peer)
            try:
                for _ in range(65):
                    if held: break
                    page.wait_for_timeout(125)
                assert held
                page.locator(".conv-item").filter(has_text="First listing").click()
                # Switching to the same active route may issue its own request; select second.
                page.locator(".conv-item").filter(has_text="Second listing").click()
                expect(page.get_by_text("Existing second chat",exact=True)).to_be_visible()
                expect(send).to_be_enabled()
                try: held[0][0].fulfill(response=held[0][1])
                except Exception: pass
                page.wait_for_timeout(350)
                expect(send).to_be_enabled()
                expect(page.get_by_text("Existing first chat",exact=True)).to_have_count(0)
            finally:
                page.unroute("**/api/messages?*",hold_old_peer)
            before=len(READS)
            page.evaluate("for(let i=0;i<100;i++) window.dispatchEvent(new Event('focus'))")
            page.wait_for_timeout(450)
            assert len(READS)-before<=1, "focus burst drained message polling"
            print("PASS old peer response cannot affect current chat and focus burst bounded",flush=True)
            assert not errors,errors
            browser.close()
    finally:
        server.shutdown()
        server.server_close()

if __name__ == "__main__":
    main()

"""Browser smoke of the production frontend against a deliberately isolated mock API.

Run after npm ci && npm run build; requires Python Playwright and a local Chromium/Chrome.
It proves browser behavior and contract expectations, not Java/MySQL correctness.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
from http.cookies import SimpleCookie
from pathlib import Path
import json
import mimetypes
import os
import secrets
import threading

from playwright.sync_api import sync_playwright, expect

DIST = Path(__file__).resolve().parents[1] / "dist"
SESSIONS = {}
REQUESTS = []
PRIVATE_ANSWER = "这是隔离测试的个人信息"
USERS = {
    "student": {"id": 1, "username": "同学甲", "stuid": "student", "role": "user"},
    "admin": {"id": 2, "username": "测试管理", "stuid": "admin", "role": "admin"},
    "reset": {"id": 3, "username": "改密测试", "stuid": "reset", "role": "user", "mustChangePassword": True},
}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def session(self):
        cookie = SimpleCookie(self.headers.get("Cookie", ""))
        sid = cookie.get("CAMPUS_SESSION")
        return sid.value if sid else ""

    def reply(self, data, status=200, cookie=None, kind="application/json"):
        payload = json.dumps(data, ensure_ascii=False).encode() if kind == "application/json" else data
        self.send_response(status)
        self.send_header("Content-Type", kind + ("; charset=utf-8" if kind.startswith("text/") or kind == "application/json" else ""))
        self.send_header("Content-Length", len(payload))
        self.send_header("Cache-Control", "no-store")
        if cookie:
            self.send_header("Set-Cookie", cookie)
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/api/auth/me":
            user = SESSIONS.get(self.session())
            return self.reply({"success": bool(user), "user": user}, 200 if user else 401)
        if path == "/api/ai/health":
            return self.reply({"success": True, "available": True, "ready": True, "embedding": {"mode": "tfidf"}})
        if path == "/api/categories":
            return self.reply([])
        if path in ("/api/goods", "/api/orders", "/api/goods/mine", "/api/messages/conversations"):
            if path != "/api/goods" and not SESSIONS.get(self.session()):
                return self.reply({"success": False}, 401)
            return self.reply([])
        if path in ("/api/disputes", "/api/reviews"):
            return self.reply({"success": True, "data": [], "sent": []})
        if path == "/api/admin/users":
            if SESSIONS.get(self.session(), {}).get("role") != "admin":
                return self.reply({"success": False}, 403)
            return self.reply({"success": True, "total": 1, "data": [{
                **USERS["student"], "verified": False, "enabled": True, "verificationStatus": "PENDING",
                "realName": "测试姓名"
            }]})
        if path.startswith("/api/"):
            return self.reply({"success": True, "data": []})
        target = (DIST / path.lstrip("/")).resolve()
        if not target.is_relative_to(DIST.resolve()):
            return self.reply(b"Not found", 404, kind="text/plain")
        if not target.is_file():
            target = DIST / "index.html"
        return self.reply(target.read_bytes(), kind=mimetypes.guess_type(str(target))[0] or "application/octet-stream")

    def do_POST(self):
        path = urlparse(self.path).path
        raw = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if self.headers.get("X-CSRF-Guard") != "1":
            return self.reply({"success": False, "message": "CSRF guard missing"}, 403)
        if path == "/api/login":
            assert not urlparse(self.path).query, "credentials must not be in URL"
            form = parse_qs(raw.decode())
            user = USERS.get(form.get("stuid", [""])[0])
            if not user:
                return self.reply({"success": False, "message": "账号或密码错误"}, 401)
            sid = secrets.token_urlsafe(24)
            SESSIONS.pop(self.session(), None)
            SESSIONS[sid] = user
            return self.reply({"success": True, "user": user}, cookie=f"CAMPUS_SESSION={sid}; Path=/; HttpOnly; SameSite=Strict")
        if path in ("/api/auth/logout", "/api/auth/change-password"):
            SESSIONS.pop(self.session(), None)
            return self.reply({"success": True}, cookie="CAMPUS_SESSION=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict")
        if path == "/api/ai/chat/stream":
            body = json.loads(raw)
            REQUESTS.append(body)
            assert "personalContext" not in body
            question = body["question"]
            def frame(data):
                return ("data: " + json.dumps(data, ensure_ascii=False) + "\r\n\r\n").encode("utf-8")
            if question == "流式断流":
                payload = frame({"event": "delta", "text": "不应保留的片段"})
            elif question == "我的订单":
                payload = frame({"event": "meta", "personal": True}) + frame({"event": "done", "mode": "personal", "personal": True, "answer": PRIVATE_ANSWER})
            else:
                payload = frame({"event": "meta", "personal": False}) + frame({"event": "delta", "text": "你好"}) + frame({"event": "done", "mode": "extractive", "answer": "你好"})
            return self.reply(payload, kind="text/event-stream")
        return self.reply({"success": True})


def login(page, account):
    page.get_by_placeholder("请输入学号").filter(visible=True).fill(account)
    page.get_by_placeholder("请输入密码").filter(visible=True).fill("TestAccount2026#")
    page.get_by_role("button", name="登录", exact=True).click()


def main():
    assert (DIST / "index.html").exists(), "run npm run build first"
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{server.server_port}"
    try:
        with sync_playwright() as p:
            channel = os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome")
            browser = p.chromium.launch(channel=channel or None, headless=True)
            context = browser.new_context(viewport={"width": 1280, "height": 850})
            page = context.new_page()
            errors = []
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.goto(base + "/orders")
            expect(page).to_have_url(base + "/login?redirect=/orders")
            login(page, "student")
            expect(page).to_have_url(base + "/orders")
            expect(page.get_by_text("模拟担保交易 · 不发生真实支付、托管、退款或放款")).to_be_visible()
            assert page.evaluate("localStorage.getItem('token') === null && localStorage.getItem('user') === null")
            cookie = next(c for c in context.cookies() if c["name"] == "CAMPUS_SESSION")
            assert cookie["httpOnly"] and cookie["sameSite"] == "Strict"
            assert "CAMPUS_SESSION" not in page.evaluate("document.cookie")
            other = context.new_page()
            other.goto(base + "/orders")
            expect(other).to_have_url(base + "/orders")
            page.goto(base + "/admin/users")
            expect(page).to_have_url(base + "/forbidden")
            expect(page.get_by_text("403 · 无权访问此页面")).to_be_visible()
            page.goto(base + "/bad-path")
            expect(page.get_by_text("404 · 这个页面不存在")).to_be_visible()
            page.goto(base + "/")
            page.get_by_title("智能客服 (v3)").click()
            panel = page.locator(".chat-panel")
            expect(panel).to_be_visible()
            expect(panel.get_by_text("可用 · 词项匹配检索")).to_be_visible()
            field = panel.get_by_placeholder("输入你的问题或想要的宝贝…")
            def ask(question, expected):
                field.fill(question)
                panel.get_by_role("button", name="发送", exact=True).click()
                expect(panel.get_by_text(expected, exact=True).last).to_be_visible(timeout=12000)
                expect(panel.get_by_role("button", name="发送", exact=True)).to_be_visible(timeout=12000)
            ask("我的订单", PRIVATE_ANSWER)
            ask("公开规则", "你好")
            assert PRIVATE_ANSWER not in json.dumps(REQUESTS[-1], ensure_ascii=False)
            assert "我的订单" not in json.dumps(REQUESTS[-1], ensure_ascii=False)
            ask("流式断流", "回复未完整返回，请稍后重试。")
            expect(panel.get_by_text("服务暂不可用")).to_be_visible()
            assert "不应保留的片段" not in panel.inner_text()
            page.get_by_role("button", name="退出", exact=True).click()
            page.get_by_role("button", name="确定退出").click()
            expect(page).to_have_url(base + "/login")
            expect(other).to_have_url(base + "/login?redirect=/orders", timeout=12000)
            login(page, "reset")
            expect(page).to_have_url(base + "/change-password")
            expect(page.get_by_text("首次登录 · 修改密码")).to_be_visible()
            page.locator('input[autocomplete="current-password"]').fill("TestAccount2026#")
            fields = page.locator('input[autocomplete="new-password"]')
            fields.nth(0).fill("NewSecurePass2026#")
            fields.nth(1).fill("NewSecurePass2026#")
            page.get_by_role("button", name="保存新密码").click()
            expect(page).to_have_url(base + "/login")
            login(page, "admin")
            page.goto(base + "/admin/users")
            expect(page.get_by_text("待人工核验",exact=True)).to_be_visible()
            expect(page.get_by_role("button",name="核验申请")).to_be_visible()
            assert not errors, errors
            browser.close()
        print("PASS: production UI/isolated mock auth, cross-tab logout, role and password routes, SSE personal/truncation, admin verification")
    finally:
        server.shutdown()
        server.server_close()


if __name__ == "__main__":
    main()

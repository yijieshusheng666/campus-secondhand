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
TEST_REAL_NAME = "测试姓名"
TEST_STUID = "202600123456"
IDENTITY = {"name": TEST_REAL_NAME}
IDENTITY_EVENTS = {"withdraw": 0, "detail": 0, "history": 0, "approval": 0, "submit": 0}
USERS = {
    "student": {"id": 1, "username": "同学甲", "stuid": TEST_STUID, "role": "user", "verified": False, "verificationStatus": "PENDING"},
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
        if path == "/api/users/1":
            user = SESSIONS.get(self.session())
            if not user or user["id"] != 1:
                return self.reply({"success": False}, 403)
            return self.reply({**USERS["student"], "realNameMasked": "测**" if user.get("verified") else ""})
        if path == "/api/admin/users":
            if SESSIONS.get(self.session(), {}).get("role") != "admin":
                return self.reply({"success": False}, 403)
            student = USERS["student"]
            return self.reply({"success": True, "total": 1, "data": [{
                **student, "stuid": "20***56", "enabled": True,
                # Stale/overbroad payload deliberately included here to prove client defense.
                "realName": IDENTITY["name"], "evidenceReference": "DO-NOT-RENDER-IN-LIST"
            }]})
        if path in ("/api/admin/users/1/verification-detail", "/api/admin/users/1/verification-history"):
            if SESSIONS.get(self.session(), {}).get("role") != "admin":
                return self.reply({"success": False}, 403)
            if path.endswith("verification-detail"):
                if USERS["student"]["verificationStatus"] != "PENDING":
                    return self.reply({"success": False}, 409)
                IDENTITY_EVENTS["detail"] += 1
                return self.reply({"success": True, "data": {
                    "id": 1, "username": "同学甲", "stuid": TEST_STUID,
                    "realName": IDENTITY["name"], "verificationStatus": "PENDING"
                }})
            IDENTITY_EVENTS["history"] += 1
            return self.reply({"success": True, "total": 3, "page": 1, "size": 20, "data": [
                {"id": 1, "userId": 1, "reviewerId": 2, "approved": False, "evidenceReference": "SCHOOL-2026-001", "reviewedAt": "2026-12-20T10:00:00"},
                {"id": 2, "userId": 1, "reviewerId": 2, "approved": True, "evidenceReference": None, "reviewedAt": "2026-09-20T10:00:00", "evidenceRedactedAt": "2026-12-20T10:00:00"},
                {"id": 3, "userId": 1, "reviewerId": 2, "approved": False, "evidenceReference": "原始材料 私密文本", "reviewedAt": "2026-12-19T10:00:00"}
            ]})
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
        if path == "/api/user/verification/withdraw":
            user = SESSIONS.get(self.session())
            if not user or user["id"] != 1:
                return self.reply({"success": False}, 403)
            IDENTITY_EVENTS["withdraw"] += 1
            IDENTITY["name"] = ""
            user.update(verified=False, verificationStatus="NONE")
            return self.reply({"success": True, "verified": False, "verificationStatus": "NONE", "realNameMasked": ""})
        if path == "/api/user/verify":
            user = SESSIONS.get(self.session())
            if not user or user["id"] != 1:
                return self.reply({"success": False}, 403)
            body = json.loads(raw)
            assert set(body) == {"realName"}, "application must not send caller identity or extraneous material"
            IDENTITY_EVENTS["submit"] += 1
            IDENTITY["name"] = body["realName"]
            user.update(verified=False, verificationStatus="PENDING")
            return self.reply({"success": True, "verified": False, "verificationStatus": "PENDING", "realNameMasked": ""})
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


    def do_PUT(self):
        path = urlparse(self.path).path
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))))
        if path != "/api/admin/users/1/verification" or self.headers.get("X-CSRF-Guard") != "1":
            return self.reply({"success": False}, 403)
        if SESSIONS.get(self.session(), {}).get("role") != "admin" or not IDENTITY_EVENTS["detail"]:
            return self.reply({"success": False}, 403)
        assert set(body) == {"approved", "evidenceReference"}
        assert body["evidenceReference"] == "SCHOOL-2026-NEW"
        IDENTITY_EVENTS["approval"] += 1
        USERS["student"].update(verified=body["approved"], verificationStatus="APPROVED" if body["approved"] else "REJECTED")
        return self.reply({"success": True})


def login(page, account):
    page.get_by_placeholder("请输入学号").filter(visible=True).fill(account)
    page.get_by_placeholder("请输入密码").filter(visible=True).fill("TestAccount2026#")
    with page.expect_response(lambda r: urlparse(r.url).path == "/api/login" and r.request.method == "POST") as login_response:
        page.get_by_role("button", name="登录", exact=True).click()
    assert login_response.value.ok and login_response.value.json()["success"]
    page.wait_for_url(lambda url: urlparse(url).path != "/login", timeout=15000)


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
            expect(page.locator(".orders-page").get_by_text("暂无订单")).to_be_visible()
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
            # Identity withdrawal is explicit, cancellable and only changes the current verification.
            page.goto(base + "/user")
            expect(page.locator(".user-card .verify-tag:visible").get_by_text("待人工核验", exact=True)).to_be_visible()
            withdrawal = page.get_by_role("button", name="撤回身份核验", exact=True)
            withdrawal.click()
            page.get_by_role("button", name="保留认证", exact=True).click()
            assert IDENTITY_EVENTS["withdraw"] == 0
            withdrawal.click()
            page.get_by_role("button", name="确认撤回", exact=True).click()
            expect(page.locator(".user-card .verify-tag:visible").get_by_text("未实名", exact=True)).to_be_visible()
            expect(withdrawal).to_have_count(0)
            assert IDENTITY_EVENTS["withdraw"] == 1 and not IDENTITY["name"]
            assert page.url == base + "/user"
            page.get_by_role("button", name="实名认证", exact=True).click()
            page.get_by_placeholder("请输入 2-10 位中文真实姓名").fill(TEST_REAL_NAME)
            page.get_by_role("button", name="提交认证", exact=True).click()
            expect(page.locator(".user-card .verify-tag:visible").get_by_text("待人工核验", exact=True)).to_be_visible()
            assert IDENTITY_EVENTS["submit"] == 1 and IDENTITY["name"] == TEST_REAL_NAME
            assert TEST_REAL_NAME not in page.locator("body").text_content()
            page.set_viewport_size({"width": 390, "height": 844})
            expect(withdrawal).to_be_visible()
            assert page.locator(".menu-row").evaluate("(el) => el.scrollWidth <= el.clientWidth + 2")
            page.set_viewport_size({"width": 1280, "height": 850})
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
            expect(page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text="同学甲").locator(".el-tag:visible").get_by_text("待人工核验", exact=True)).to_be_visible()
            expect(page.get_by_role("button",name="详情")).to_be_visible()
            assert TEST_REAL_NAME not in page.locator("body").text_content()
            assert TEST_STUID not in page.locator("body").text_content()
            assert "DO-NOT-RENDER-IN-LIST" not in page.locator("body").text_content()
            assert IDENTITY_EVENTS["detail"] == 0 and IDENTITY_EVENTS["history"] == 0
            page.get_by_role("button", name="详情", exact=True).click()
            dialog = page.locator(".el-dialog:visible")
            decision = dialog.get_by_role("button", name="人工核验通过", exact=True)
            expect(decision).to_be_disabled()
            assert TEST_REAL_NAME not in dialog.text_content()
            dialog.get_by_role("button", name="读取待核验资料", exact=True).click()
            expect(dialog.get_by_text(TEST_REAL_NAME, exact=True)).to_be_visible()
            expect(dialog.get_by_text(TEST_STUID, exact=True)).to_be_visible()
            expect(decision).to_be_enabled()
            assert IDENTITY_EVENTS["detail"] == 1
            dialog.get_by_role("button", name="查看核验历史", exact=True).click()
            expect(dialog.get_by_text("审核记录编号：SCHOOL-2026-001")).to_be_visible()
            expect(dialog.get_by_text("审核记录编号：已按留存政策清除")).to_be_visible()
            expect(dialog.get_by_text("审核记录编号：历史格式不符合最小披露要求，已隐藏")).to_be_visible()
            assert "原始材料 私密文本" not in dialog.text_content()
            assert IDENTITY_EVENTS["history"] == 1
            dialog.get_by_role("button", name="关闭", exact=True).click()
            expect(page.locator(".el-dialog:visible")).to_have_count(0)
            assert TEST_REAL_NAME not in page.locator("body").text_content()
            assert TEST_STUID not in page.locator("body").text_content()
            assert "SCHOOL-2026-001" not in page.locator("body").text_content()
            # Re-opening never reuses old raw details or approval authorization.
            page.get_by_role("button", name="详情", exact=True).click()
            expect(decision).to_be_disabled()
            dialog.get_by_role("button", name="读取待核验资料", exact=True).click()
            expect(decision).to_be_enabled()
            decision.click()
            reference = page.get_by_placeholder("校方核验记录编号")
            reference.fill("原始材料 私密文本")
            page.get_by_role("button", name="提交人工结论", exact=True).click()
            expect(page.get_by_text("请输入1–120位记录编号（字母、数字或编号符号，不含空格）")).to_be_visible()
            assert IDENTITY_EVENTS["approval"] == 0
            reference.fill("SCHOOL-2026-NEW")
            page.get_by_role("button", name="提交人工结论", exact=True).click()
            expect(page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text="同学甲").locator(".el-tag:visible").get_by_text("已实名", exact=True)).to_be_visible()
            expect(page.locator(".el-dialog:visible")).to_have_count(0)
            assert IDENTITY_EVENTS["approval"] == 1
            assert TEST_REAL_NAME not in page.locator("body").text_content()
            assert TEST_STUID not in page.locator("body").text_content()

            # Completed decisions are independently accessible; current pending
            # claimant data and decision controls must remain unavailable.
            page.get_by_role("button", name="详情", exact=True).click()
            expect(dialog.get_by_role("button", name="读取待核验资料")).to_have_count(0)
            expect(decision).to_have_count(0)
            expect(dialog.get_by_role("button", name="驳回", exact=True)).to_have_count(0)
            assert IDENTITY_EVENTS["history"] == 1
            dialog.get_by_role("button", name="查看核验历史", exact=True).click()
            expect(dialog.get_by_text("审核记录编号：SCHOOL-2026-001")).to_be_visible()
            assert IDENTITY_EVENTS["history"] == 2 and IDENTITY_EVENTS["detail"] == 2
            dialog.get_by_role("button", name="隐藏核验历史", exact=True).click()
            expect(dialog.get_by_text("审核记录编号：SCHOOL-2026-001")).to_have_count(0)
            dialog.get_by_role("button", name="关闭", exact=True).click()

            # Approved identity withdrawal through the real browser UI. Cancellation
            # leaves approval intact; confirmation withdraws current identity only.
            participant = browser.new_context(viewport={"width": 1280, "height": 850})
            person = participant.new_page()
            person.on("pageerror", lambda e: errors.append(str(e)))
            person.goto(base + "/login?redirect=/user")
            login(person, "student")
            expect(person).to_have_url(base + "/user")
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("✅ 已实名", exact=True)).to_be_visible()
            expect(person.get_by_role("button", name="撤回身份核验", exact=True)).to_be_visible()
            person.get_by_role("button", name="查看实名认证", exact=True).click()
            person_dialog = person.locator(".el-dialog:visible")
            expect(person_dialog.get_by_text("人工核验通过", exact=True)).to_be_visible()
            expect(person_dialog.get_by_text("测**", exact=True)).to_be_visible()
            expect(person_dialog.get_by_placeholder("请输入 2-10 位中文真实姓名")).to_have_count(0)
            person_dialog.get_by_role("button", name="撤回当前身份核验", exact=True).click()
            person.get_by_role("button", name="保留认证", exact=True).click()
            assert IDENTITY_EVENTS["withdraw"] == 1
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("✅ 已实名", exact=True)).to_be_visible()
            person_dialog.get_by_role("button", name="撤回当前身份核验", exact=True).click()
            person.get_by_role("button", name="确认撤回", exact=True).click()
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("未实名", exact=True)).to_be_visible()
            expect(person.get_by_role("button", name="撤回身份核验", exact=True)).to_have_count(0)
            expect(person.locator(".el-dialog:visible")).to_have_count(0)
            assert IDENTITY_EVENTS["withdraw"] == 2 and not IDENTITY["name"]
            assert person.url == base + "/user"
            person.reload()
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("未实名", exact=True)).to_be_visible()
            unauthorized = participant.request.get(base + "/api/admin/users/1/verification-history")
            assert unauthorized.status == 403 and IDENTITY_EVENTS["history"] == 2

            # The address book is intentionally in-memory, no secret browser
            # persistence or API activity. Chinese default confirmation labels.
            person.get_by_role("button", name="临时收货地址", exact=True).click()
            expect(person_dialog.get_by_text("仅在当前标签页暂存", exact=True)).to_be_visible()
            expect(person_dialog.get_by_text("不会保存为账号地址", exact=False)).to_be_visible()
            person_dialog.get_by_placeholder("收货人").fill("浏览器测试员")
            person_dialog.get_by_placeholder("联系电话").fill("012-3456")
            person_dialog.get_by_placeholder("详细地址").fill("隔离演示地址A")
            person_dialog.get_by_role("button", name="暂存地址", exact=True).click()
            expect(person_dialog.get_by_text("隔离演示地址A", exact=True)).to_be_visible()
            expect(person.get_by_text("已暂存到当前标签页，刷新或退出后清空")).to_be_visible()
            assert person.evaluate("""() => !JSON.stringify(localStorage).includes('隔离演示地址A')
                && !JSON.stringify(sessionStorage).includes('隔离演示地址A')""")
            person_dialog.get_by_role("button", name="删除第1条临时地址", exact=True).click()
            msgbox = person.locator(".el-message-box:visible")
            expect(msgbox.get_by_role("button", name="确定", exact=True)).to_be_visible()
            expect(msgbox.get_by_role("button", name="取消", exact=True)).to_be_visible()
            expect(msgbox.get_by_role("button", name="OK", exact=True)).to_have_count(0)
            msgbox.get_by_role("button", name="取消", exact=True).click()
            expect(person_dialog.get_by_text("隔离演示地址A", exact=True)).to_be_visible()
            person_dialog.get_by_role("button", name="关闭", exact=True).click()
            person.get_by_role("button", name="临时收货地址", exact=True).click()
            expect(person_dialog.get_by_text("隔离演示地址A", exact=True)).to_be_visible()
            expect(person_dialog.get_by_placeholder("收货人")).to_have_value("")
            person_dialog.get_by_role("button", name="删除第1条临时地址", exact=True).click()
            msgbox.get_by_role("button", name="确定", exact=True).click()
            expect(person_dialog.get_by_text("暂无临时地址，请在下方添加")).to_be_visible()
            person_dialog.get_by_placeholder("收货人").fill("浏览器测试员")
            person_dialog.get_by_placeholder("联系电话").fill("012-3456")
            person_dialog.get_by_placeholder("详细地址").fill("隔离演示地址B")
            person_dialog.get_by_role("button", name="暂存地址", exact=True).click()
            expect(person_dialog.get_by_text("隔离演示地址B", exact=True)).to_be_visible()
            person.reload()
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("未实名", exact=True)).to_be_visible()
            person.get_by_role("button", name="临时收货地址", exact=True).click()
            expect(person_dialog.get_by_text("暂无临时地址，请在下方添加")).to_be_visible()
            expect(person_dialog.get_by_text("隔离演示地址B", exact=True)).to_have_count(0)
            person_dialog.get_by_role("button", name="关闭", exact=True).click()

            # History is still explicitly readable after withdrawal (NONE).
            page.reload()
            expect(page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text="同学甲").locator(".el-tag:visible").get_by_text("未实名", exact=True)).to_be_visible()
            page.get_by_role("button", name="详情", exact=True).click()
            expect(dialog.get_by_role("button", name="读取待核验资料")).to_have_count(0)
            dialog.get_by_role("button", name="查看核验历史", exact=True).click()
            expect(dialog.get_by_text("审核记录编号：SCHOOL-2026-001")).to_be_visible()
            assert IDENTITY_EVENTS["history"] == 3
            dialog.get_by_role("button", name="关闭", exact=True).click()

            # A rejected application can also be withdrawn; do not require
            # resubmission first. Use an independent mocked admin decision.
            person.get_by_role("button", name="实名认证", exact=True).click()
            person.get_by_placeholder("请输入 2-10 位中文真实姓名").fill(TEST_REAL_NAME)
            person.get_by_role("button", name="提交认证", exact=True).click()
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("待人工核验", exact=True)).to_be_visible()
            page.reload()
            expect(page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text="同学甲").locator(".el-tag:visible").get_by_text("待人工核验", exact=True)).to_be_visible()
            page.get_by_role("button", name="详情", exact=True).click()
            dialog.get_by_role("button", name="读取待核验资料", exact=True).click()
            dialog.get_by_role("button", name="驳回", exact=True).click()
            page.get_by_placeholder("校方核验记录编号").fill("SCHOOL-2026-NEW")
            page.get_by_role("button", name="提交人工结论", exact=True).click()
            expect(page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text="同学甲").locator(".el-tag:visible").get_by_text("核验未通过", exact=True)).to_be_visible()
            page.get_by_role("button", name="详情", exact=True).click()
            expect(dialog.get_by_role("button", name="读取待核验资料")).to_have_count(0)
            dialog.get_by_role("button", name="查看核验历史", exact=True).click()
            expect(dialog.get_by_text("审核记录编号：SCHOOL-2026-001")).to_be_visible()
            dialog.get_by_role("button", name="关闭", exact=True).click()
            person.reload()
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("核验未通过", exact=True)).to_be_visible()
            expect(person.get_by_role("button", name="重新申请认证", exact=True)).to_be_visible()
            person.get_by_role("button", name="撤回身份核验", exact=True).click()
            person.get_by_role("button", name="确认撤回", exact=True).click()
            expect(person.locator(".user-card .verify-tag:visible").get_by_text("未实名", exact=True)).to_be_visible()
            assert IDENTITY_EVENTS["withdraw"] == 3 and not IDENTITY["name"]
            participant.close()

            # Admin defaults (unconfigured per-dialog buttons) must also be Chinese.
            page.get_by_role("button", name="禁用", exact=True).click()
            admin_msgbox = page.locator(".el-message-box:visible")
            expect(admin_msgbox.get_by_role("button", name="确定", exact=True)).to_be_visible()
            expect(admin_msgbox.get_by_role("button", name="取消", exact=True)).to_be_visible()
            admin_msgbox.get_by_role("button", name="取消", exact=True).click()
            assert not errors, errors
            browser.close()
        print("PASS: production UI/isolated mock auth, cross-tab logout, role and password routes, SSE personal/truncation, admin verification, withdrawal and scoped privacy")
    finally:
        server.shutdown()
        server.server_close()


if __name__ == "__main__":
    main()

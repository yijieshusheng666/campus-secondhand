
"""Real-stack identity/address regressions. Run ONLY against disposable local
Java/MySQL/Web instances with a synthetic bootstrap administrator.

CAMPUS_E2E_URL=http://127.0.0.1:15186
CAMPUS_E2E_ADMIN_STUID=...
CAMPUS_E2E_ADMIN_PASSWORD=...
python tests/browser_identity_live.py --isolated-test

Creates one synthetic student, submits/approves/rejects/withdraws identity
through Chromium, and leaves only the synthetic account and retained history.
Optional --address-only runs the same address flow with the disposable admin,
without registering or changing any account or identity.
Optional --include-miss-draft additionally tests actual miss recording and draft UI;
requires extractive-only local model configuration. No live credentials, school
authority, financial operations or network mocks.
"""
import os
import sys
import uuid
import secrets
import re
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright, expect


def main():
    address_only = "--address-only" in sys.argv
    include_miss_draft = "--include-miss-draft" in sys.argv
    if "--isolated-test" not in sys.argv:
        raise SystemExit("explicit --isolated-test required")
    base = os.environ["CAMPUS_E2E_URL"].rstrip("/")
    parsed = urlparse(base)
    assert parsed.scheme in ("http", "https") and parsed.hostname in ("127.0.0.1", "localhost", "::1"), "local disposable stack only"
    admin_stuid = os.environ["CAMPUS_E2E_ADMIN_STUID"]
    admin_pass = os.environ["CAMPUS_E2E_ADMIN_PASSWORD"]
    name = "WEBA" + uuid.uuid4().hex[:12]
    password = "Synthetic9" + secrets.token_hex(12)
    real_name = "𠮷·甲"
    print("Synthetic fixture:", name if not address_only else "address marker only, no registration", flush=True)
    errors = []
    http_failures = []
    results = []

    def passed(label):
        results.append(label)
        print("PASS:", label, flush=True)

    def button(page, text):
        return page.get_by_role("button", name=text, exact=True).filter(visible=True)

    def dialog(page):
        return page.locator(".el-dialog:visible")

    def messagebox(page):
        return page.locator(".el-message-box:visible")

    def badge(page, label):
        expect(page.locator(".user-card .verify-tag").filter(has_text=label)).to_be_visible(timeout=15000)

    def navigate(page, path):
        response = page.goto(base + path, wait_until="domcontentloaded")
        if response:
            assert response.ok, f"page load failed {response.status}"

    def login(page, account, pwd, path):
        navigate(page, "/login?redirect=" + path)
        page.get_by_placeholder("请输入学号").filter(visible=True).fill(account)
        page.get_by_placeholder("请输入密码").filter(visible=True).fill(pwd)
        with page.expect_response(lambda r: urlparse(r.url).path == "/api/login" and r.request.method == "POST") as rr:
            button(page, "登录").click()
        data = rr.value.json()
        assert rr.value.ok and data.get("success"), "login failed"
        expect(page).to_have_url(base + path)
        return data["user"]

    def register(page):
        navigate(page, "/login")
        page.get_by_role("tab", name="用户注册").click()
        page.get_by_placeholder("请输入用户名").filter(visible=True).fill(name)
        page.get_by_placeholder("请输入学号").filter(visible=True).fill(name)
        page.get_by_placeholder("请输入密码").filter(visible=True).fill(password)
        with page.expect_response(lambda r: urlparse(r.url).path == "/api/register" and r.request.method == "POST") as rr:
            button(page, "注册").click()
        assert rr.value.ok and rr.value.json().get("success"), "registration failed"
        expect(button(page, "登录")).to_be_visible()

    def browser_api(page, method, route, body=None):
        return page.evaluate("""async ({method, route, body}) => {
            const headers = { Accept: "application/json", "X-CSRF-Guard": "1" }
            if (body !== null) headers["Content-Type"] = "application/json"
            const response = await fetch(route, { method, headers, credentials: "same-origin",
                cache: "no-store", body: body === null ? undefined : JSON.stringify(body) })
            return { status: response.status, data: await response.json() }
        }""", {"method": method, "route": route, "body": body})

    def submit(page, test_invalid=False):
        badge(page, "未实名")
        button(page, "实名认证").click()
        field = dialog(page).get_by_placeholder("请输入 2-10 位中文真实姓名")
        if test_invalid:
            writes = []
            def track_name(r):
                if r.method == "POST" and urlparse(r.url).path == "/api/user/verify": writes.append(r.method)
            page.on("request", track_name)
            field.fill("··")
            button(dialog(page), "提交认证").click()
            expect(page.locator(".el-message:visible").get_by_text("间隔点（·或・）只能分隔姓名", exact=False)).to_be_visible()
            assert not writes, "invalid punctuation-only name should be stopped in Web"
            page.remove_listener("request", track_name)
        field.fill(real_name)
        with page.expect_response(lambda r: urlparse(r.url).path == "/api/user/verify" and r.request.method == "POST") as rr:
            button(dialog(page), "提交认证").click()
        assert rr.value.ok and rr.value.json().get("verificationStatus") == "PENDING"
        expect(dialog(page)).to_have_count(0)
        badge(page, "待人工核验")

    def row(page):
        navigate(page, "/admin/users")
        page.get_by_placeholder("搜索昵称 / 学号").fill(name)
        with page.expect_response(lambda r: urlparse(r.url).path == "/api/admin/users" and "kw=" in r.url):
            button(page, "查询").click()
        item = page.locator(".el-table__body-wrapper tbody tr").filter(has_text=name)
        expect(item).to_have_count(1)
        return item

    def inspect(page):
        item = row(page)
        assert real_name not in item.inner_text()
        button(item, "详情").click()
        expect(dialog(page)).to_be_visible()
        return dialog(page)

    def decide(page, approved, reference, test_invalid=False):
        d = inspect(page)
        assert real_name not in d.inner_text()
        expect(button(d, "人工核验通过")).to_be_disabled()
        with page.expect_response(lambda r: urlparse(r.url).path.endswith("/verification-detail")) as rr:
            button(d, "读取待核验资料").click()
        assert rr.value.ok and "no-store" in rr.value.headers.get("cache-control", "")
        expect(d.get_by_text(real_name, exact=True)).to_be_visible()
        if test_invalid:
            invalid_refs = ["https://example.invalid/synthetic", "A" * 121, "00000000000", "０００００００００００", "000-0000-0000"]
            before = browser_api(page, "GET", f"/api/admin/users/{uid}/verification-history")
            assert before["status"] == 200 and before["data"]["total"] == 0
            for bad in invalid_refs:
                result = browser_api(page, "PUT", f"/api/admin/users/{uid}/verification", {"approved": True, "evidenceReference": bad})
                assert result["status"] == 400 and result["data"]["success"] is False, (result["status"], "invalid reference")
            after = browser_api(page, "GET", f"/api/admin/users/{uid}/verification-history")
            assert after["status"] == 200 and after["data"]["total"] == 0
            own = browser_api(student, "GET", f"/api/users/{uid}")
            assert own["data"]["verificationStatus"] == "PENDING" and not own["data"]["verified"]
        button(d, "人工核验通过" if approved else "驳回").click()
        field = page.get_by_placeholder("校方核验记录编号")
        if test_invalid:
            requests = []
            def track_evidence(r):
                if r.method == "PUT" and urlparse(r.url).path.endswith("/verification"): requests.append(r.method)
            page.on("request", track_evidence)
            for invalid in ["https://example.invalid/synthetic", "A"*121, "00000000000"]:
                field.fill(invalid)
                button(messagebox(page), "提交人工结论").click()
                expect(messagebox(page).get_by_text("请输入1–120位记录编号", exact=False)).to_be_visible()
            assert not requests
            page.remove_listener("request", track_evidence)
        field.fill(reference)
        with page.expect_response(lambda r: urlparse(r.url).path.endswith("/verification") and r.request.method == "PUT") as rr:
            button(messagebox(page), "提交人工结论").click()
        assert rr.value.ok and rr.value.json().get("success"), "review decision failed"
        expect(dialog(page)).to_have_count(0)

    def history(page, references):
        d = inspect(page)
        expect(button(d, "读取待核验资料")).to_have_count(0)
        expect(button(d, "人工核验通过")).to_have_count(0)
        expect(button(d, "驳回")).to_have_count(0)
        assert all(ref not in d.inner_text() for ref in references)
        with page.expect_response(lambda r: urlparse(r.url).path.endswith("/verification-history")) as rr:
            button(d, "查看核验历史").click()
        response = rr.value
        assert response.ok and "no-store" in response.headers.get("cache-control", "")
        for ref in references:
            expect(d.get_by_text("审核记录编号：" + ref, exact=True)).to_be_visible()
        button(d, "隐藏核验历史").click()
        for ref in references:
            expect(d.get_by_text("审核记录编号：" + ref, exact=True)).to_have_count(0)
        button(d, "关闭").click()
        expect(dialog(page)).to_have_count(0)

    def withdraw(page, source):
        button(source, "撤回当前身份核验" if source is not page else "撤回身份核验").click()
        expect(messagebox(page).get_by_text("登录学号、账号与交易记录不删除。", exact=False)).to_be_visible()
        with page.expect_response(lambda r: urlparse(r.url).path == "/api/user/verification/withdraw" and r.request.method == "POST") as rr:
            button(messagebox(page), "确认撤回").click()
        result = rr.value.json()
        assert rr.value.ok and result.get("verificationStatus") == "NONE" and result.get("verified") is False
        assert result.get("realNameMasked") == ""
        badge(page, "未实名")
        expect(button(page, "撤回身份核验")).to_have_count(0)

    def address_flow(student):
        button(student, "临时收货地址").click()
        student_dialog = dialog(student)
        expect(student_dialog.get_by_text("仅在当前标签页暂存", exact=True)).to_be_visible()
        expect(student_dialog.get_by_text("不会保存为账号地址", exact=False)).to_be_visible()
        address = "隔离测试地址" + name
        address_posts = []
        other_mutations = []
        def address_request(r):
            p = urlparse(r.url)
            if p.netloc != parsed.netloc or p.scheme != parsed.scheme or not p.path.startswith("/api/"):
                return
            if r.method in ("POST", "PUT", "PATCH", "DELETE"):
                # Only relevant same-origin address mutations or the exact
                # synthetic address marker in a request constitute an address write.
                payload_has_address = name in (r.post_data or "")
                if "address" in p.path.lower() or payload_has_address:
                    address_posts.append((r.method, p.path))
                else:
                    other_mutations.append((r.method, p.path))
        student.on("request", address_request)
        student_dialog.get_by_placeholder("收货人").fill("隔离测试")
        student_dialog.get_by_placeholder("联系电话").fill("012-3456")
        student_dialog.get_by_placeholder("详细地址").fill(address)
        button(student_dialog, "暂存地址").click()
        expect(student_dialog.get_by_text(address, exact=True)).to_be_visible()
        assert student.evaluate("""addr => !JSON.stringify(localStorage).includes(addr)
            && !JSON.stringify(sessionStorage).includes(addr)""", address)
        assert not address_posts, address_posts
        button(student_dialog, "删除第1条临时地址").click()
        expect(button(messagebox(student), "确定")).to_be_visible()
        button(messagebox(student), "取消").click()
        expect(student_dialog.get_by_text(address, exact=True)).to_be_visible()
        button(student_dialog, "关闭").click()
        button(student, "临时收货地址").click()
        expect(student_dialog.get_by_text(address, exact=True)).to_be_visible()
        expect(student_dialog.get_by_placeholder("收货人")).to_have_value("")
        student.reload()
        expect(student.locator(".user-card")).to_be_visible()
        button(student, "临时收货地址").click()
        expect(student_dialog.get_by_text("暂无临时地址，请在下方添加", exact=True)).to_be_visible()
        expect(student_dialog.get_by_text(address, exact=True)).to_have_count(0)
        assert not address_posts, address_posts
        print("Other same-origin API mutation paths during address flow:", other_mutations, flush=True)
        passed("temporary address clear disclosure; no persistent browser or server write; reload clears; Chinese cancel")

    def category_flow(page):
        category_name = (name + "𠮷" * 20)[:20]
        emoji = "📦" * 8
        navigate(page, "/admin/categories")
        expect(button(page, "新增分类")).to_be_visible()
        before = browser_api(page, "GET", "/api/categories")["data"]
        assert not any(c["name"] == category_name for c in before)
        for invalid in [
            {"name": category_name, "emoji": "X"*21, "sortOrder": 0},
            {"name": category_name, "emoji": "📦"*9, "sortOrder": 0},
            {"name": category_name, "emoji": emoji, "sortOrder": -1},
            {"name": category_name, "emoji": emoji, "sortOrder": 1000},
            {"name": category_name, "emoji": emoji, "sortOrder": 1.5},
        ]:
            result = browser_api(page, "POST", "/api/admin/categories", invalid)
            assert result["status"] == 400, (result["status"], "invalid category")
        assert not any(c["name"] == category_name for c in browser_api(page, "GET", "/api/categories")["data"])
        button(page, "新增分类").click()
        d = dialog(page)
        d.get_by_placeholder("例如：图书教材").fill(category_name)
        icon = d.get_by_placeholder("例如：📚")
        icon.fill("📦" * 9)
        requests = []
        def track(r):
            if r.method == "POST" and urlparse(r.url).path == "/api/admin/categories": requests.append(r.method)
        page.on("request", track)
        button(d, "保存").click()
        expect(page.locator(".el-message:visible").get_by_text("分类图标不能超过8个有效字符", exact=True)).to_be_visible()
        assert not requests
        page.remove_listener("request", track)
        icon.fill(emoji)
        d.get_by_role("spinbutton").fill("999")
        d.get_by_placeholder("例如：图书教材").click()
        category_id = None
        try:
            with page.expect_response(lambda r: urlparse(r.url).path == "/api/admin/categories" and r.request.method == "POST") as rr:
                button(d, "保存").click()
            value = rr.value.json()
            assert rr.value.ok and value.get("success"), value
            category_id = value["categoryId"]
            expect(dialog(page)).to_have_count(0)
            record = next(c for c in browser_api(page, "GET", "/api/categories")["data"] if c["id"] == category_id)
            assert record["name"] == category_name and record["emoji"] == emoji and record["sortOrder"] == 999
            for invalid in [
                {"name": category_name, "emoji": "X"*21, "sortOrder": 0},
                {"name": category_name, "emoji": "📚", "sortOrder": -1},
                {"name": category_name, "emoji": "📚", "sortOrder": 1000},
            ]:
                result = browser_api(page, "PUT", f"/api/admin/categories/{category_id}", invalid)
                assert result["status"] == 400
            unchanged = next(c for c in browser_api(page, "GET", "/api/categories")["data"] if c["id"] == category_id)
            assert unchanged["name"] == category_name and unchanged["emoji"] == emoji and unchanged["sortOrder"] == 999
            valid = browser_api(page, "PUT", f"/api/admin/categories/{category_id}", {"name": category_name, "emoji": "👨‍👩‍👧‍👦", "sortOrder": 0})
            assert valid["status"] == 200 and valid["data"]["success"]
            updated = next(c for c in browser_api(page, "GET", "/api/categories")["data"] if c["id"] == category_id)
            assert updated["emoji"] == "👨‍👩‍👧‍👦" and updated["sortOrder"] == 0
            passed("category invalid create/update rejected before storage, Web blocks oversized emoji, Unicode 20/8 and sort999/0 accepted")
        finally:
            if category_id is not None:
                cleanup = browser_api(page, "DELETE", f"/api/admin/categories/{category_id}")
                assert cleanup["status"] == 200

    def miss_draft_flow(page, asker):
        summary = browser_api(page, "GET", "/api/ai/ops/stats/summary")
        assert summary["status"] == 200 and summary["data"]["data"]["llmMode"] == "extractive", "requires local extractive-only test fixture"
        question = "量子蜂巢幽灵超导矿石ZXQBAbd9655125的制造规范是什么"
        topic = "其他问题"
        before = browser_api(page, "GET", "/api/ai/ops/stats/misses?limit=200")
        assert before["status"] == 200
        previous = sum(x["question"] == topic for x in before["data"]["data"])
        answer = browser_api(asker, "POST", "/api/ai/chat", {"question": question, "history": []})
        assert answer["status"] == 200 and answer["data"].get("refused") is True, "synthetic unknown question did not produce a real refusal"
        after_summary = browser_api(page, "GET", "/api/ai/ops/stats/summary")
        assert after_summary["status"] == 200 and after_summary["data"]["data"]["refused"] >= summary["data"]["data"]["refused"] + 1
        misses = browser_api(page, "GET", "/api/ai/ops/stats/misses?limit=200")
        rows = misses["data"]["data"]
        # Operations telemetry intentionally retains privacy-safe topic buckets,
        # never the original question. On a fresh isolated stack the bucket grows.
        assert misses["status"] == 200 and sum(x["question"] == topic for x in rows) > previous
        assert all(question not in x["question"] for x in rows)
        navigate(page, "/admin/kb")
        page.get_by_role("tab", name=re.compile("知识盲区")).click()
        row = page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text=topic).first
        expect(row).to_be_visible(timeout=15000)
        button(row, "补录").click()
        d = dialog(page)
        expect(d.get_by_placeholder("标题：用户会怎么问，就怎么写")).to_have_value(topic)
        expect(d.locator("textarea")).to_have_value("")
        assert question not in d.inner_text()
        button(d, "取消").click()
        passed("actual local refusal recorded only as privacy-safe topic; Web draft prefilled topic without fabricating content")

    with sync_playwright() as p:
        channel = os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome")
        browser = p.chromium.launch(channel=channel or None, headless=True)
        contexts = [browser.new_context(viewport={"width": 1280, "height": 850}) for _ in range(2)]
        admin, student = [ctx.new_page() for ctx in contexts]
        for page in (admin, student):
            page.set_default_timeout(15000)
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.on("response", lambda r: http_failures.append((r.status, urlparse(r.url).path)) if r.status >= 500 else None)
        try:
            if address_only:
                assert login(student, admin_stuid, admin_pass, "/user")["role"] == "admin"
                address_flow(student)
                assert not errors, errors
                assert not http_failures, http_failures
                print("PASS: address-only real-stack browser regression; no registration or account mutation; 0 page errors, 0 HTTP 5xx", flush=True)
                return
            register(student)
            uid = login(student, name, password, "/user")["id"]
            assert login(admin, admin_stuid, admin_pass, "/admin/users")["role"] == "admin"
            invalid_name = browser_api(student, "POST", "/api/user/verify", {"realName": "··"})
            assert invalid_name["status"] == 400 and invalid_name["data"]["success"] is False
            own = browser_api(student, "GET", f"/api/users/{uid}")
            assert own["data"]["verificationStatus"] == "NONE" and not own["data"]["verified"]
            submit(student, test_invalid=True)
            passed("Unicode Han name and internal separator accepted; punctuation-only rejected in Web and server without claim")
            approved_ref = ("SCHOOL-E2E-" + name + "-AP").ljust(120, "X")
            rejected_ref = "SCHOOL-E2E-" + name + "-RJ"
            decide(admin, True, approved_ref, test_invalid=True)
            passed("server and Web reject URL/121 characters/phone-shaped evidence without approval or audit; valid max120 accepted")
            history(admin, [approved_ref])
            passed("APPROVED history remains available, no current raw identity or decision controls")
            student.reload()
            badge(student, "已实名")
            button(student, "查看实名认证").click()
            student_dialog = dialog(student)
            expect(student_dialog.get_by_text("人工核验通过", exact=True)).to_be_visible()
            assert real_name not in student_dialog.inner_text()
            writes = []
            student.on("request", lambda r: writes.append(urlparse(r.url).path) if r.method == "POST" and urlparse(r.url).path.endswith("/verification/withdraw") else None)
            button(student_dialog, "撤回当前身份核验").click()
            button(messagebox(student), "保留认证").click()
            badge(student, "已实名")
            assert not writes
            withdraw(student, student_dialog)
            assert len(writes) == 1
            student.reload()
            badge(student, "未实名")
            own = contexts[1].request.get(base + "/api/users/" + str(uid)).json()
            assert own.get("verificationStatus") == "NONE" and not own.get("realNameMasked")
            assert contexts[1].request.get(base + "/api/admin/users/" + str(uid) + "/verification-history").status == 403
            passed("APPROVED cancellation no write; confirmed withdrawal clears current identity; ordinary history denied")
            history(admin, [approved_ref])
            passed("NONE retains auditable historical decision without current evidence")
            submit(student)
            decide(admin, False, rejected_ref)
            history(admin, [approved_ref, rejected_ref])
            student.reload()
            badge(student, "核验未通过")
            expect(button(student, "重新申请认证")).to_be_visible()
            withdraw(student, student)
            assert len(writes) == 2
            passed("REJECTED history and self-withdrawal; no resubmission required")

            # Admin and user unconfigured default confirmation labels.
            item = row(admin)
            button(item, "禁用").click()
            expect(button(messagebox(admin), "确定")).to_be_visible()
            button(messagebox(admin), "取消").click()
            expect(item.get_by_text("正常", exact=True)).to_be_visible()
            passed("global Chinese confirmation on admin action, canceled without mutation")

            address_flow(student)
            category_flow(admin)
            if include_miss_draft:
                miss_draft_flow(admin, student)
            assert not errors, errors
            assert not http_failures, http_failures
            print(f"PASS: {len(results)} real-stack grouped regressions; one synthetic account: {name}; 0 page errors, 0 HTTP 5xx", flush=True)
        finally:
            browser.close()


if __name__ == "__main__":
    main()

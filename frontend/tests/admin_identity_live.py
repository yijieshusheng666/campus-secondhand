'''Real Chromium / Java / MySQL / FastAPI KB identity and goods-review regression.

CAMPUS_TEST_ISOLATED=1 CAMPUS_BASE=http://127.0.0.1:...
WEB_ADMIN_STUID=... WEB_ADMIN_PASSWORD=... python frontend/tests/admin_identity_live.py

Run only on an explicitly disposable loopback stack with inert AI credentials.
Creates one synthetic account, two synthetic goods and scoped KB records; no
real personal data or financial transactions. Removes its own KB entries.
'''
import os
import re
import secrets
from urllib.parse import urlparse, urlencode
from playwright.sync_api import sync_playwright, expect

BASE = os.environ["CAMPUS_BASE"].rstrip("/")
url = urlparse(BASE)
assert os.environ.get("CAMPUS_TEST_ISOLATED") == "1"
assert url.scheme in ("http", "https") and url.hostname in ("127.0.0.1", "localhost") and url.port and not url.path and not url.query
ADMIN = os.environ["WEB_ADMIN_STUID"]
ADMIN_PASS = os.environ["WEB_ADMIN_PASSWORD"]
STAMP = "AdminFix" + secrets.token_hex(5)
PASSWORD = "Synthetic9" + secrets.token_hex(10)
ORIGINAL, REPLACEMENT = STAMP + "_original", STAMP + "_other"
TITLE = STAMP + "知识编辑测试"
KB = "/api/ai/ops/kb/entries"


def btn(scope, name):
    return scope.get_by_role("button", name=name, exact=True).filter(visible=True)


def path(response):
    return urlparse(response.url).path


def page_go(page, route):
    page.goto(BASE + route, wait_until="domcontentloaded")


def api(page, method, route, body=None, *, form=False):
    return page.evaluate("""async ({method, route, body, form}) => {
      const headers = {'X-CSRF-Guard': '1', Accept: 'application/json'}
      let encoded
      if (body !== null) {
        if (form) {
          encoded = new FormData()
          for (const [k,v] of Object.entries(body)) encoded.append(k,v)
        } else {
          headers['Content-Type'] = 'application/json'
          encoded = JSON.stringify(body)
        }
      }
      const response = await fetch(route, {method, headers, body: encoded, credentials: 'same-origin', cache:'no-store'})
      return {status: response.status, data: await response.json()}
    }""", {"method": method, "route": route, "body": body, "form": form})


def login(page, account, password, redirect):
    page_go(page, "/login?" + urlencode({"redirect": redirect}))
    page.get_by_placeholder("请输入学号").filter(visible=True).fill(account)
    page.get_by_placeholder("请输入密码").filter(visible=True).fill(password)
    with page.expect_response(lambda r: path(r) == "/api/login" and r.request.method == "POST") as result:
        btn(page, "登录").click()
    data = result.value.json()
    assert result.value.ok and data["success"]
    expect(page).to_have_url(BASE + redirect)
    return data["user"]


def register(page):
    page_go(page, "/login")
    page.get_by_role("tab", name="用户注册").click()
    page.get_by_placeholder("请输入用户名").filter(visible=True).fill(STAMP)
    page.get_by_placeholder("请输入学号").filter(visible=True).fill(STAMP)
    page.get_by_placeholder("请输入密码").filter(visible=True).fill(PASSWORD)
    with page.expect_response(lambda r: path(r) == "/api/register" and r.request.method == "POST") as result:
        btn(page, "注册").click()
    assert result.value.ok and result.value.json()["success"]


def dialog(page):
    return page.locator(".el-dialog:visible")


def advanced(page):
    d = dialog(page)
    d.get_by_text("高级选项", exact=True).click()
    id_field = d.locator(".el-form-item").filter(has_text="ID").locator("input")
    expect(id_field).to_be_visible()
    return id_field


def entries(admin):
    result = api(admin, "GET", KB + "?" + urlencode({"q": TITLE}))
    assert result["status"] == 200
    return result["data"]["data"]


def body(**changes):
    return {"id": ORIGINAL, "shard": "faq", "title": TITLE, "content": "自动化测试正文",
            "tags": ["合成标签甲", "合成标签乙"], "source": "合成溯源", **changes}


def row(page, text):
    item = page.locator(".el-table__body-wrapper tbody tr:visible").filter(has_text=text)
    expect(item).to_have_count(1)
    return item


def publish(page, title):
    result = api(page, "POST", "/api/goods", {"title": title, "category": "图书教材",
        "price": "12", "description": "合成本地商品测试"}, form=True)
    assert result["status"] == 200 and result["data"]["status"] == "待审核"
    return result["data"]["goodsId"]


def audits(page, goods_id):
    result = api(page, "GET", f"/api/admin/goods/{goods_id}/audits")
    assert result["status"] == 200
    return result["data"]["data"]


def main():
    with sync_playwright() as playwright:
        channel = os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome")
        browser = playwright.chromium.launch(channel=channel or None, headless=True)
        admin = browser.new_context(viewport={"width": 1440, "height": 900}).new_page()
        reviewer = browser.new_context(viewport={"width": 1440, "height": 900}).new_page()
        guest = browser.new_context().new_page()
        errors = []
        for page in (admin, reviewer, guest):
            page.set_default_timeout(15000)
            page.on("pageerror", lambda e: errors.append(str(e)))
        login(admin, ADMIN, ADMIN_PASS, "/admin/kb")
        try:
            admin.get_by_role("tab", name="知识库", exact=True).click()
            btn(admin, "＋ 新增知识").click()
            d = dialog(admin)
            expect(d.get_by_text("新增知识", exact=True)).to_be_visible()
            d.get_by_placeholder("标题：用户会怎么问，就怎么写").fill(TITLE)
            d.locator("textarea").fill("合成原始正文")
            field = advanced(admin)
            field.fill(ORIGINAL)
            expect(d.get_by_text("新增知识", exact=True)).to_be_visible()
            d.get_by_placeholder("顿号分隔，例如：退款、订单").fill("合成标签甲、合成标签乙")
            d.get_by_placeholder("留空则自动填「{分片} 分片」").fill("合成溯源")
            with admin.expect_response(lambda r: path(r) == KB and r.request.method == "POST") as result:
                btn(d, "保存").click()
            assert result.value.ok and result.value.json()["created"] is True
            expect(dialog(admin)).to_have_count(0)
            original_rows = entries(admin)
            assert len(original_rows) == 1 and original_rows[0]["id"] == ORIGINAL
            original = original_rows[0]
            assert original["tags"] == body()["tags"] and original["source"] == "合成溯源"
            print("PASS explicit manual ID remains create; persisted row", flush=True)

            btn(row(admin, TITLE), "编辑").click()
            d = dialog(admin)
            expect(d.get_by_text("编辑知识", exact=True)).to_be_visible()
            expect(d.get_by_text("条目 ID 和分片不可更改；保存只更新当前知识。", exact=True)).to_be_visible()
            expect(d.locator(".kb-shard .el-select__wrapper")).to_have_class(re.compile("is-disabled"))
            field = advanced(admin)
            expect(field).to_have_value(ORIGINAL)
            assert not field.is_editable()
            # Simulate a local DOM edit: the request must still use the immutable
            # selected row identity, not what a manipulated input displays.
            field.evaluate("""(input, value) => {
                input.removeAttribute('readonly')
                input.value = value
                input.dispatchEvent(new Event('input', {bubbles:true}))
            }""", REPLACEMENT)
            d.locator("textarea").fill("合成更新后的正文")
            with admin.expect_response(lambda r: path(r) == KB + "/" + ORIGINAL and r.request.method == "PUT") as result:
                btn(d, "保存").click()
            assert result.value.ok and result.value.json()["created"] is False
            sent = result.value.request.post_data_json
            assert sent["id"] == ORIGINAL and sent["shard"] == "faq"
            assert "tags" not in sent and "source" not in sent
            expect(dialog(admin)).to_have_count(0)
            changed = entries(admin)
            assert len(changed) == 1 and changed[0]["id"] == ORIGINAL and changed[0]["content"] == "合成更新后的正文"
            for key in ("tags", "source", "updated", "shard"):
                assert changed[0][key] == original[key]
            print("PASS immutable ID and shard, same-record PUT, untouched metadata preserved", flush=True)

            # Deliberate create with an existing ID is a collision, not an overwrite.
            btn(admin, "＋ 新增知识").click()
            d = dialog(admin)
            d.get_by_placeholder("标题：用户会怎么问，就怎么写").fill(TITLE)
            d.locator("textarea").fill("冲突内容不得覆盖")
            advanced(admin).fill(ORIGINAL)
            expect(d.get_by_text("新增知识", exact=True)).to_be_visible()
            with admin.expect_response(lambda r: path(r) == KB and r.request.method == "POST") as result:
                btn(d, "保存").click()
            assert result.value.status == 409
            expect(admin.locator(".el-message:visible").get_by_text("知识 ID 已存在", exact=False)).to_be_visible()
            expect(d).to_be_visible()
            btn(d, "取消").click()
            expect(dialog(admin)).to_have_count(0)
            cases = [
                (KB + "/" + ORIGINAL, body(id=REPLACEMENT), 400),
                (KB + "/" + REPLACEMENT, body(id=REPLACEMENT), 404),
                (KB + "/" + ORIGINAL, body(shard="guides"), 400),
            ]
            for route, payload, expected in cases:
                result = api(admin, "PUT", route, payload)
                assert result["status"] == expected, result["status"]
            assert entries(admin) == changed
            print("PASS 409 duplicate create; tampered ID, shard and missing edit rejected without mutation", flush=True)

            # An explicitly distinct creation remains allowed even with the same title.
            result = api(admin, "POST", KB, body(id=REPLACEMENT))
            assert result["status"] == 200 and result["data"]["created"]
            assert {item["id"] for item in entries(admin)} == {ORIGINAL, REPLACEMENT}
            print("PASS intentional distinct ID with same title allowed", flush=True)

            page_go(guest, "/login")
            assert api(guest, "PUT", KB + "/" + ORIGINAL, body())["status"] in (401,403)
            register(reviewer)
            ordinary = login(reviewer, STAMP, PASSWORD, "/user")
            assert ordinary["role"] == "user"
            assert api(reviewer, "POST", KB, body())["status"] == 403
            assert api(reviewer, "PUT", KB + "/" + ORIGINAL, body())["status"] == 403
            print("PASS guest/ordinary KB mutations denied", flush=True)

            own_title, other_title = STAMP + "本人的课本", STAMP + "他人的课本"
            own_id = publish(admin, own_title)
            other_id = publish(reviewer, other_title)
            page_go(admin, "/admin/goods")
            own = row(admin, own_title)
            expect(own.get_by_text("本人发布，需其他管理员审核", exact=True)).to_be_visible()
            expect(btn(own, "通过")).to_have_count(0)
            expect(btn(own, "驳回")).to_have_count(0)
            expect(btn(own, "详情")).to_be_enabled()
            for approved in (True, False):
                result = api(admin, "PUT", f"/api/admin/goods/{own_id}/audit", {"approved": approved, "reason": "合成测试"})
                assert result["status"] == 403
            assert audits(admin, own_id) == []
            expect(own.get_by_text("待审核", exact=True)).to_be_visible()
            print("PASS self-review unavailable in Web, both direct actions denied, no state or audit change", flush=True)

            other = row(admin, other_title)
            expect(btn(other, "通过")).to_be_enabled()
            expect(btn(other, "驳回")).to_be_enabled()
            btn(other, "通过").click()
            with admin.expect_response(lambda r: path(r) == f"/api/admin/goods/{other_id}/audit" and r.request.method == "PUT") as result:
                admin.locator(".el-message-box:visible .el-button--primary").click()
            assert result.value.ok
            expect(other.get_by_text("在售", exact=True)).to_be_visible()
            assert len(audits(admin, other_id)) == 1
            print("PASS different seller review still works in real UI", flush=True)

            # The actual seller of own_id is the bootstrap admin; a second
            # authenticated administrator must be able to review admin-owned goods.
            promoted = api(admin, "PUT", f"/api/admin/users/{ordinary['id']}/role", {"role":"admin"})
            assert promoted["status"] == 200 and promoted["data"]["success"]
            # Promotion revokes the old session, so use a clean browser context.
            reviewer.context.close()
            reviewer = browser.new_context(viewport={"width": 1440, "height": 900}).new_page()
            reviewer.on("pageerror", lambda e: errors.append(str(e)))
            elevated = login(reviewer, STAMP, PASSWORD, "/admin/goods")
            assert elevated["role"] == "admin"
            different = row(reviewer, own_title)
            expect(btn(different, "通过")).to_be_enabled()
            expect(btn(different, "驳回")).to_be_enabled()
            btn(different, "驳回").click()
            box = reviewer.locator(".el-message-box:visible")
            box.locator("input").fill("合成测试驳回")
            with reviewer.expect_response(lambda r: path(r) == f"/api/admin/goods/{own_id}/audit" and r.request.method == "PUT") as result:
                btn(box, "确认驳回").click()
            assert result.value.ok
            expect(different.get_by_text("未通过", exact=True)).to_be_visible()
            assert len(audits(reviewer, own_id)) == 1
            print("PASS other administrator can reject admin-owned pending goods", flush=True)
            assert not errors, errors
        finally:
            # Never delete anything except records with this invocation's generated IDs.
            for identifier in (ORIGINAL, REPLACEMENT):
                if any(item["id"] == identifier for item in entries(admin)):
                    result = api(admin, "DELETE", KB + "/" + identifier)
                    assert result["status"] == 200
            browser.close()
    print("PASS: 8 real Web/API groups; isolated synthetic fixtures only.", flush=True)

if __name__ == "__main__":
    main()

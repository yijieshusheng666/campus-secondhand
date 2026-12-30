"""Real Chromium dispute regression: isolated, running Java + MySQL + frontend REQUIRED.

Run against a dedicated disposable loopback stack only; creates synthetic accounts,
one item/order, one dispute, immutable evidence and a simulated ruling/appeal.
Never accepts an external or production URL. Browser requests are real, no mocks.
Required env: CAMPUS_DISPUTE_E2E_BASE, CAMPUS_DISPUTE_E2E_ADMIN_STUID,
CAMPUS_DISPUTE_E2E_ADMIN_PASSWORD. Optional CHROME_PATH (Chromium/Chrome executable).
"""
import os
import re
import secrets
import struct
import zlib
from pathlib import Path
from types import SimpleNamespace
from urllib.parse import urlparse

from playwright.sync_api import sync_playwright, expect

BASE = os.environ.get("CAMPUS_DISPUTE_E2E_BASE", "").rstrip("/")
parsed = urlparse(BASE)
if parsed.scheme not in ("http", "https") or parsed.hostname not in ("127.0.0.1", "localhost") or not parsed.port or parsed.path:
    raise SystemExit("Explicit loopback disposable stack URL with port required")
ADMIN = os.environ["CAMPUS_DISPUTE_E2E_ADMIN_STUID"]
ADMIN_PASSWORD = os.environ["CAMPUS_DISPUTE_E2E_ADMIN_PASSWORD"]
PREFIX = "QADE" + secrets.token_hex(4)
PASSWORD = "DisputeBrowserOnly" + secrets.token_hex(8)
TITLE = PREFIX + " 真实浏览器举证测试课本"
CHAT = PREFIX + " 合成聊天凭证"
IMAGE = PREFIX + " 合成图片证据"
APPEAL = PREFIX + " 合成申诉说明"
RESPONSE = PREFIX + " 合成人工复核"
checks = 0


def checked(label):
    global checks
    checks += 1
    print("PASS", checks, label, flush=True)


def button(p, text):
    return p.get_by_role("button", name=text, exact=True).filter(visible=True)


def dialog(p, title):
    obj = p.get_by_role("dialog").filter(has_text=title).filter(visible=True).last
    expect(obj).to_be_visible(timeout=15000)
    return obj


def confirm(p):
    modal = p.locator(".el-message-box:visible").last
    expect(modal).to_be_visible()
    modal.locator(".el-message-box__btns .el-button--primary").click()


def goto(p, path):
    p.goto(BASE + path, wait_until="domcontentloaded")


def login(p, stuid, password):
    goto(p, "/login")
    p.get_by_role("tab", name="用户登录").click()
    p.get_by_placeholder("请输入学号").filter(visible=True).fill(stuid)
    p.get_by_placeholder("请输入密码").filter(visible=True).fill(password)
    with p.expect_response(lambda r: r.request.method == "POST" and r.url.endswith("/api/login")) as rr:
        button(p, "登录").click()
    result = rr.value.json()
    assert rr.value.ok and result["success"], "Synthetic login failed"
    p.wait_for_url(lambda url: "/login" not in url, timeout=15000)


def register(p, role):
    stuid = PREFIX + role
    goto(p, "/login")
    p.get_by_role("tab", name="用户注册").click()
    p.get_by_placeholder("请输入用户名").filter(visible=True).fill(stuid)
    p.get_by_placeholder("请输入学号").filter(visible=True).fill(stuid)
    p.get_by_placeholder("请输入密码").filter(visible=True).fill(PASSWORD)
    with p.expect_response(lambda r: r.request.method == "POST" and r.url.endswith("/api/register")) as rr:
        button(p, "注册").click()
    assert rr.value.ok and rr.value.json()["success"], "Synthetic registration failed"
    login(p, stuid, PASSWORD)


def select(d, p, type_or_message, label):
    select_locator = d.locator(".composer .el-select").nth(type_or_message)
    select_locator.click()
    p.locator(".el-select-dropdown__item:visible").filter(has_text=label).first.click()


def post_ok(page, path, action):
    with page.expect_response(lambda r: r.request.method == "POST" and r.url.endswith(path), timeout=25000) as rr:
        action()
    assert rr.value.ok and rr.value.json()["success"], "Expected successful POST " + path
    return rr.value.json()


def png():
    def chunk(k, payload):
        return struct.pack("!I", len(payload)) + k + payload + struct.pack("!I", zlib.crc32(k + payload) & 0xffffffff)
    # Valid synthetic 4x4 RGB image (no real photo or metadata).
    raw = b"".join(b"\x00" + b"\xdd\xaa\x22" * 4 for _ in range(4))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack("!IIBBBBB",4,4,8,2,0,0,0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND",b"")


def order_row(p, seller=False):
    goto(p, "/user" if seller else "/orders")
    row = p.locator(".sale-row" if seller else ".order-card").filter(has_text=TITLE)
    expect(row).to_be_visible(timeout=15000)
    return row


def order_action(p, row, label, status):
    row.get_by_role("button", name=label, exact=True).click()
    confirm(p)
    expect(row.locator(".sale-tags,.order-tags")).to_contain_text(status, timeout=15000)


def card(p):
    # An exact title must be returned by the first real response, not eventually
    # appear after another click, retry or wait for the AI outbox worker.
    goto(p, "/")
    p.get_by_placeholder("搜校园好物，比如 MacBook、高数书").fill(TITLE)
    with p.expect_response(lambda r: r.request.method == "GET" and
                           ("/api/ai/search?" in r.url or
                            ("/api/goods?" in r.url and "keyword=" in r.url)),
                           timeout=15000) as rr:
        button(p, "搜一搜").click()
    response = rr.value
    assert response.ok, response.status
    result_data = response.json()
    rows = result_data if isinstance(result_data, list) else result_data["data"]
    assert rows and rows[0]["title"] == TITLE and rows[0]["status"] == "在售", "Exact live title missing from first ranked result"
    assert len({r["id"] for r in rows}) == len(rows), "Duplicate goods in ranked result"
    result = p.locator(".goods-card").filter(has_text=TITLE)
    expect(result).to_be_visible(timeout=15000)
    expect(p.locator(".goods-card").first.locator(".gc-title")).to_have_text(TITLE)
    return result


def admin_card(p):
    goto(p, "/admin/disputes")
    item = p.locator(".dispute-card").filter(has_text=TITLE)
    expect(item).to_be_visible(timeout=15000)
    return item


def workbench(p, seller=False):
    row = order_row(p, seller)
    row.get_by_role("button", name="纠纷记录与举证", exact=True).click()
    d = dialog(p, "交易纠纷记录与举证")
    expect(d.get_by_text(re.compile(r"举证截止："))).to_be_visible(timeout=15000)
    return d


def main():
    with sync_playwright() as playwright:
        args = {"headless":True}
        if os.environ.get("CHROME_PATH"):
            args["executable_path"] = os.environ["CHROME_PATH"]
        browser = playwright.chromium.launch(**args)
        contexts = [browser.new_context(viewport={"width":1440,"height":980}) for _ in range(3)]
        buyer, seller, admin = [c.new_page() for c in contexts]
        # Outsider assertions are real authenticated same-origin HTTP calls, not
        # UI interactions. Keep their separate cookie jar without a fourth renderer.
        outsider_request = playwright.request.new_context()
        stranger = SimpleNamespace(context=SimpleNamespace(request=outsider_request))
        errors = []
        for page in [buyer, seller, admin]:
            page.set_default_timeout(15000)
            page.on("pageerror", lambda e: errors.append(str(e)))
        try:
            register(buyer, "B")
            register(seller, "S")
            stuid=PREFIX+"X"
            registration=outsider_request.post(BASE+"/api/register",form={"username":stuid,"stuid":stuid,"password":PASSWORD},headers={"X-CSRF-Guard":"1"})
            assert registration.ok and registration.json()["success"]
            outsider_login=outsider_request.post(BASE+"/api/login",form={"stuid":stuid,"password":PASSWORD},headers={"X-CSRF-Guard":"1"})
            assert outsider_login.ok and outsider_login.json()["success"]
            assert outsider_request.get(BASE+"/api/auth/me").ok
            login(admin, ADMIN, ADMIN_PASSWORD)
            checked("actual browser buyer/seller/admin and separately authenticated outsider HTTP context")
            goto(seller, "/publish")
            seller.get_by_placeholder("请输入商品名称").fill(TITLE)
            seller.get_by_placeholder("请输入出售价格").fill("12.34")
            seller.get_by_placeholder("详细描述商品成色、使用情况等").fill("真实浏览器自动化测试专用合成课本")
            goods = post_ok(seller, "/api/goods", lambda: button(seller,"提交发布").click())
            seller.wait_for_url("**/user")
            expect(seller.locator(".goods-row").filter(has_text=TITLE)).to_contain_text("待审核")
            goto(admin, "/admin/goods")
            admin.get_by_placeholder("搜索标题 / 描述").fill(TITLE)
            button(admin,"查询").click()
            r=admin.locator(".el-table__body tr").filter(has_text=TITLE).first
            expect(r).to_be_visible()
            r.get_by_role("button",name="通过",exact=True).click()
            confirm(admin)
            expect(r).to_contain_text("在售")
            checked("real publish and moderation")
            card(buyer)
            checked("first real search immediately after approval ranks exact live catalog title without index wait")
            # Input length validation uses Unicode code points across the UI and both real endpoints.
            goto(buyer, "/")
            search_calls = []
            def record_search(req):
                if "/api/ai/search?" in req.url or ("/api/goods?" in req.url and "keyword=" in req.url):
                    search_calls.append(req.url)
            buyer.on("request", record_search)
            search = buyer.get_by_placeholder("搜校园好物，比如 MacBook、高数书")
            search.fill("😀" * 501)
            button(buyer, "搜一搜").click()
            expect(buyer.locator(".search-alert")).to_contain_text("500")
            expect(buyer.get_by_text("没找到匹配的宝贝，换个说法试试")).to_have_count(0)
            buyer.wait_for_timeout(200)
            assert not search_calls, "Overlength input must not make AI or keyword HTTP requests"
            buyer.remove_listener("request", record_search)
            for endpoint in ("/api/ai/search", "/api/goods"):
                valid = stranger.context.request.get(BASE + endpoint, params={"keyword":"😀" * 500})
                assert valid.status == 200, (endpoint, valid.status)
                invalid = stranger.context.request.get(BASE + endpoint, params={"keyword":"😀" * 501})
                assert invalid.status == 400, (endpoint, invalid.status)
            checked("501 Unicode code points explicitly rejected in UI and both real APIs; 500 accepted")
            card(buyer).get_by_role("button", name="聊一聊", exact=True).click()
            buyer.wait_for_url("**/messages?**")
            buyer.get_by_placeholder("问一问成色、能不能便宜点…").fill(CHAT)
            button(buyer, "发送").click()
            expect(buyer.locator(".msg-row").last).to_contain_text(CHAT)
            checked("real authorized chat for later server-side snapshot")
            card(buyer).get_by_role("button",name="我想要",exact=True).click()
            d=dialog(buyer,"确认订单")
            d.get_by_placeholder("收货人").fill("自动化测试")
            d.get_by_placeholder("联系电话").fill("00000000000")
            d.get_by_placeholder("详细地址").fill("合成测试地址")
            submit=d.get_by_role("button",name=re.compile("^(?:创建订单|确认下单|确认付款)$"))
            order=post_ok(buyer, "/api/orders", submit.click)
            assert order["status"] == "待付款" and order["paymentMode"] == "simulation"
            order_id=order["orderId"]
            r=order_row(buyer)
            expect(r).to_contain_text("模拟付款截止")
            expect(r).to_contain_text("剩余")
            expect(r).to_contain_text(order["expiresAt"].replace("T"," ")[:16])
            checked("server-authoritative expiry and pending countdown")
            order_action(buyer, r, "模拟付款", "待发货")
            order_action(seller, order_row(seller, True), "标记发货", "已发货")
            r=order_row(buyer)
            r.get_by_role("button",name="申请平台介入",exact=True).click()
            d=dialog(buyer,"申请平台介入")
            d.locator("textarea").fill(PREFIX+" 商品与描述不符，合成测试")
            created=post_ok(buyer,"/api/disputes",lambda:d.get_by_role("button",name="提交申请",exact=True).click())
            dispute_id=created["disputeId"]
            d=dialog(buyer,"交易纠纷记录与举证")
            expect(d).to_contain_text("买家已提交 1 条")
            expect(d).to_contain_text("卖家已提交 0 条")
            expect(d).to_contain_text("举证截止")
            checked("creation immediately opens buyer evidence workbench, initial counts and deadline")
            ar=admin_card(admin)
            expect(ar.get_by_role("button",name="支持买家 · 模拟退款")).to_be_disabled()
            expect(ar).to_contain_text("尚待双方举证")
            checked("admin cannot rule prematurely")
            select(d,buyer,0,"站内聊天记录")
            d.locator(".composer .el-select").nth(1).click()
            buyer.locator(".el-select-dropdown__item:visible").filter(has_text=CHAT).first.click()
            post_ok(buyer,f"/api/disputes/{dispute_id}/evidence",lambda:d.get_by_role("button",name="提交证据并归档",exact=True).click())
            expect(d).to_contain_text("买家已提交 2 条")
            expect(d.locator(".evidence-history")).to_contain_text(CHAT)
            d.get_by_role("button",name="关闭",exact=True).last.click()
            checked("buyer selects true scoped message and backend archives server copy")
            d=workbench(seller, True)
            select(d,seller,0,"交付凭证说明")
            d.get_by_role("textbox",name="证据说明").fill(PREFIX+" 合成交付说明")
            post_ok(seller,f"/api/disputes/{dispute_id}/evidence",lambda:d.get_by_role("button",name="提交证据并归档",exact=True).click())
            expect(d).to_contain_text("卖家已提交 1 条")
            select(d,seller,0,"图片证据")
            d.locator("input[type=file]").set_input_files({"name":"synthetic.png","mimeType":"image/png","buffer":png()})
            d.get_by_role("textbox",name="证据说明").fill(IMAGE)
            post_ok(seller,f"/api/disputes/{dispute_id}/evidence/image",lambda:d.get_by_role("button",name="提交证据并归档",exact=True).click())
            expect(d).to_contain_text("卖家已提交 2 条")
            expect(d.locator(".evidence-history")).to_contain_text(IMAGE)
            d.get_by_role("button",name="关闭",exact=True).last.click()
            checked("seller submits description and real PNG multipart, new counts visible")
            d=workbench(buyer)
            expect(d).to_contain_text("卖家已提交 2 条")
            d.get_by_role("button",name="查看图片证据",exact=True).first.click()
            image=d.get_by_alt_text("已归档的纠纷图片证据")
            expect(image).to_be_visible()
            buyer.wait_for_function("document.querySelector('img[alt=\"已归档的纠纷图片证据\"]').naturalWidth > 0")
            assert image.get_attribute("src").startswith("blob:")
            d.get_by_role("button",name="关闭",exact=True).last.click()
            checked("authorized buyer views decoded private evidence, blob URL")
            # Use actual browser context cookie/CSRF. These are authorized isolated negative tests.
            metadata=buyer.context.request.get(BASE+f"/api/disputes/order/{order_id}").json()["data"][0]
            image_path=next(e["imageUrl"] for e in metadata["evidence"] if e["kind"]=="image")
            assert stranger.context.request.get(BASE+f"/api/disputes/order/{order_id}").status==404
            assert stranger.context.request.get(BASE+image_path).status==404
            assert stranger.context.request.post(BASE+f"/api/disputes/{dispute_id}/evidence",headers={"X-CSRF-Guard":"1"},data={"kind":"description","content":"越权合成测试"}).status==404
            checked("unrelated authenticated account denied scoped case, private image and evidence mutation")
            ar=admin_card(admin)
            expect(ar.get_by_role("button",name="支持买家 · 模拟退款")).to_be_enabled()
            expect(ar).to_contain_text(CHAT)
            expect(ar).to_contain_text(IMAGE)
            ar.get_by_role("button",name="查看图片证据",exact=True).first.click()
            expect(ar.get_by_alt_text("已归档的纠纷图片证据")).to_be_visible()
            ar.get_by_role("textbox",name="裁定依据和说明").fill(PREFIX+" 合成审核依据")
            post_ok(admin,f"/api/disputes/{dispute_id}/rule",lambda:(ar.get_by_role("button",name="支持买家 · 模拟退款").click(),confirm(admin)))
            # Immediately query through another actual user's Chromium context;
            # no polling, sleeping or second search to hide an unsettled index.
            card(buyer)
            checked("first search immediately after adjudicated simulated refund sees exact current live item")
            expect(admin.locator(".done-card").filter(has_text=TITLE)).to_be_visible()
            expect(order_row(buyer)).to_contain_text("已退款")
            checked("admin sees immutable evidence, rules only when eligible, actual simulated refund updated order")
            d=workbench(seller, True)
            expect(d).to_contain_text("申诉截止")
            d.get_by_role("textbox",name="申诉说明").fill(APPEAL)
            post_ok(seller,f"/api/disputes/{dispute_id}/appeal",lambda:d.get_by_role("button",name="提交申诉",exact=True).click())
            expect(d.locator(".evidence-history")).to_contain_text(APPEAL)
            expect(d.get_by_role("button",name="提交申诉",exact=True)).to_have_count(0)
            d.get_by_role("button",name="关闭",exact=True).last.click()
            checked("losing party accesses historical dispute and submits one appeal")
            ar=admin_card(admin)
            ar.get_by_role("textbox",name="申诉复核意见").fill(RESPONSE)
            post_ok(admin,f"/api/disputes/{dispute_id}/appeal-response",lambda:(ar.get_by_role("button",name="提交申诉复核意见").click(),confirm(admin)))
            expect(ar.locator(".evidence-history")).to_contain_text(RESPONSE)
            d=workbench(seller,True)
            expect(d.locator(".evidence-history")).to_contain_text(RESPONSE)
            expect(d.get_by_role("button",name="提交申诉",exact=True)).to_have_count(0)
            expect(order_row(buyer)).to_contain_text("已退款")
            checked("admin records appeal review, parties see append-only history, original ruling unchanged")
            assert not errors, errors
            checked("no unhandled browser exceptions")
        finally:
            outsider_request.dispose()
            browser.close()


if __name__ == "__main__":
    main()
    print("ALL", checks, "actual Chromium dispute checks passed")

"""Real browser/Java/MySQL boundary regressions (two synthetic registrations, five logins).
Run ONLY on a disposable loopback stack. No external payments, school data or keys.
Requires CAMPUS_TEST_ISOLATED=1, CAMPUS_BASE and WEB_ADMIN_* (synthetic admin).
"""
import json
import os
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright
import customer_live as e  # has mandatory loopback/isolated guards and fixture helpers

BUYER = "UCBuyer" + e.STAMP
SELLER = "UCSeller" + e.STAMP
BUYER_NAME = "UC Buyer " + e.STAMP
TITLE = "Synthetic message " + e.STAMP
# These deliberately contain no ASCII letters and/or digits; only disposable test secrets.
UNICODE = "汉字学生测试密码甲乙丙1"
CHANGED = "学生测试账号改密新的密码٣"
TEMP = "管理员临时测试密码甲乙９"
FINAL = "强制修改密码测试甲乙丙丁４"
PASSED = []

def save(name):
    PASSED.append(name)
    report = {"passed": PASSED, "network": e.REPORT["network"], "errors": e.REPORT["errors"]}
    (e.OUT / "results-session-boundaries.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("PASS", name, flush=True)

def path_is(r, path, method="GET"):
    return urlparse(r.url).path == path and r.request.method == method

def change_password(page, old, new):
    e.go(page, "/change-password")
    inputs = page.locator(".password-page input")
    inputs.nth(0).fill(old)
    inputs.nth(1).fill(new)
    inputs.nth(2).fill(new)
    with page.expect_response(lambda r: path_is(r, "/api/auth/change-password", "POST")) as reply:
        page.locator(".password-page button[type=submit]").click()
    assert reply.value.status == 200 and reply.value.json()["success"]
    expect(page).to_have_url(e.BASE + "/login")

def direct(page, goods, peer, status):
    with page.expect_response(lambda r: path_is(r, "/api/messages")) as response:
        e.go(page, f"/messages?goodsId={goods}&peerId={peer}")
    assert response.value.status == status, response.value.status

def keyboard(page):
    e.go(page, "/wanted")
    links = page.locator(".tabs").get_by_role("link")
    expect(links).to_have_count(2)
    expect(links.first).to_have_attribute("aria-current", "page")
    links.first.focus()
    page.keyboard.press("Tab")
    expect(links.last).to_be_focused()
    page.keyboard.press("Enter")
    expect(page).to_have_url(e.BASE + "/wanted/square")
    expect(page.locator(".tabs").get_by_role("link").last).to_have_attribute("aria-current", "page")
    page.locator(".tabs").get_by_role("link").first.focus()
    page.keyboard.press("Enter")
    expect(page).to_have_url(e.BASE + "/wanted")

def main():
    with sync_playwright() as p:
        browser = p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome") or None, headless=True)
        buyer_ctx, buyer = e.page_for(browser, "unicode-buyer")
        seller_ctx, seller = e.page_for(browser, "synthetic-seller")
        admin_ctx, admin = e.page_for(browser, "synthetic-admin")
        ascii_pw = e.PASS
        e.PASS = UNICODE
        e.register(buyer, BUYER, BUYER_NAME)
        buyer_id = e.login(buyer, BUYER, UNICODE)["user"]["id"]
        e.PASS = ascii_pw
        save("unicode_registration_and_login_real")
        e.register(seller, SELLER, "UC Seller " + e.STAMP)
        seller_id = e.login(seller, SELLER, ascii_pw)["user"]["id"]
        e.go(admin, "/login")
        admin_id = e.login(admin, e.ADMIN, e.APASS)["user"]["id"]
        goods_id = e.publish(seller, TITLE, 20, [])
        e.approve(admin, TITLE)
        save("synthetic_listing_real")

        direct(buyer, 9007199254740991, 9007199254740991, 404)
        expect(buyer.locator(".conversation-error")).to_be_visible()
        expect(buyer.locator(".msg-page .chat-input")).to_have_count(0)
        direct(buyer, goods_id, admin_id, 403)
        expect(buyer.locator(".conversation-error")).to_be_visible()
        expect(buyer.locator(".msg-page .chat-input")).to_have_count(0)
        direct(seller, goods_id, admin_id, 403)
        expect(seller.locator(".conversation-error")).to_be_visible()
        expect(seller.locator(".msg-page .chat-input")).to_have_count(0)
        assert not any(r["method"] == "POST" and r["path"] == "/api/messages" for r in e.REPORT["network"])
        save("missing_and_forbidden_pair_no_phantom_composer_real")

        direct(buyer, goods_id, seller_id, 200)
        expect(buyer.locator(".msg-page .chat-input input")).to_be_enabled()
        buyer.locator(".msg-page .chat-input input").fill("Synthetic authorized deep-link message")
        with buyer.expect_response(lambda r: path_is(r, "/api/messages", "POST")) as reply:
            buyer.locator(".msg-page .chat-input button").click()
        assert reply.value.status == 200 and reply.value.json()["success"]
        direct(seller, goods_id, buyer_id, 200)
        expect(seller.get_by_text("Synthetic authorized deep-link message", exact=True)).to_be_visible()
        save("new_contact_real_send_and_seller_history")
        buyer.set_viewport_size({"width": 375, "height": 800})
        direct(buyer, 9007199254740991, 9007199254740991, 404)
        expect(buyer.locator(".conversation-error")).to_be_visible()
        buyer.locator(".conversation-error .chat-back").click()
        expect(buyer).to_have_url(e.BASE + "/messages")
        expect(buyer.locator(".conv-list")).to_be_visible()
        buyer.set_viewport_size({"width": 1440, "height": 900})
        keyboard(buyer)
        save("responsive_invalid_pair_and_keyboard_wanted_routes")

        change_password(buyer, UNICODE, CHANGED)
        assert buyer_ctx.request.get(e.BASE + "/api/auth/me").status == 401
        e.login(buyer, BUYER, CHANGED)
        save("unicode_decimal_own_password_rotation_real")

        e.go(admin, "/admin/users")
        row = admin.locator("tr:visible").filter(has_text=BUYER_NAME).first
        expect(row).to_be_visible()
        row.get_by_role("button", name="重置密码", exact=True).click()
        admin.locator(".el-message-box input[type=password]").fill(TEMP)
        with admin.expect_response(lambda r: path_is(r, f"/api/admin/users/{buyer_id}/reset-password", "POST") or
                                              path_is(r, f"/api/admin/users/{buyer_id}/reset-password", "PUT")) as reply:
            admin.locator(".el-message-box__btns button").last.click()
        assert reply.value.status == 200 and reply.value.json()["success"]
        assert buyer_ctx.request.get(e.BASE + "/api/auth/me").status == 401
        e.go(buyer, "/login")
        data = e.login(buyer, BUYER, TEMP)
        assert data["user"]["mustChangePassword"]
        expect(buyer).to_have_url(e.BASE + "/change-password")
        change_password(buyer, TEMP, FINAL)
        save("unicode_admin_temp_password_force_rotate_real")
        assert not e.REPORT["errors"], e.REPORT["errors"]
        browser.close()
        print(f"PASS {len(PASSED)} real integration groups", flush=True)

if __name__ == "__main__":
    main()

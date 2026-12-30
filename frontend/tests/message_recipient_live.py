"""Real production Web and Java/MySQL recipient capability regression.
Only run on a dedicated disposable loopback stack (customer_live enforces guards).
Two synthetic registrations, four logins, one listing and real synthetic chat.
No payment or external service credentials.
"""
import json
import os
from urllib.parse import urlparse
from playwright.sync_api import expect, sync_playwright
import customer_live as e

BUYER="CapBuyer"+e.STAMP
SELLER="CapSeller"+e.STAMP
SELLER_NAME="Cap Seller "+e.STAMP
TITLE="CapRecipient "+e.STAMP
HEADER="x-conversation-recipient-available"
PASSED=[]

def save(name):
    PASSED.append(name)
    report={"passed":PASSED,"network":e.REPORT["network"],"errors":e.REPORT["errors"]}
    (e.OUT/"message-recipient-live-results.json").write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
    print("PASS",name,flush=True)

def path_is(r,path,method="GET"):
    return urlparse(r.url).path==path and r.request.method==method

def direct(page,goods,peer,status,available=None):
    with page.expect_response(lambda r:path_is(r,"/api/messages")) as response:
        e.go(page,f"/messages?goodsId={goods}&peerId={peer}")
    r=response.value
    assert r.status==status,r.status
    if available is None:
        assert HEADER not in r.headers, "unauthorized pair discloses recipient status"
    else:
        assert r.headers.get(HEADER)==str(available).lower(),r.headers.get(HEADER)
        assert isinstance(r.json(),list), "history array contract changed"
    if status!=200:
        expect(page.locator(".conversation-error")).to_be_visible()
        expect(page.locator(".msg-page .chat-input")).to_have_count(0)

def status_toggle(admin,seller_id,enabled):
    e.go(admin,"/admin/users")
    row=admin.locator("tr:visible").filter(has_text=SELLER_NAME).first
    expect(row).to_be_visible()
    row.get_by_role("button",name="启用" if enabled else "禁用",exact=True).click()
    box=admin.locator(".el-message-box:visible");expect(box).to_be_visible()
    with admin.expect_response(lambda r:path_is(r,f"/api/admin/users/{seller_id}/status","PUT")) as reply:
        box.locator(".el-message-box__btns button").last.click()
    assert reply.value.status==200 and reply.value.json()["success"]
    expect(row.get_by_role("button",name="禁用" if enabled else "启用",exact=True)).to_be_visible()

def send(page,text,expect_status):
    page.locator(".msg-page .chat-input input").fill(text)
    with page.expect_response(lambda r:path_is(r,"/api/messages","POST")) as reply:
        page.locator(".msg-page .chat-input button").click()
    assert reply.value.status==expect_status,reply.value.status
    return reply.value.json()

def main():
    with sync_playwright() as p:
        browser=p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL","chrome") or None,headless=True)
        buyer_ctx,buyer=e.page_for(browser,"capability-buyer")
        seller_ctx,seller=e.page_for(browser,"capability-seller")
        admin_ctx,admin=e.page_for(browser,"capability-admin")
        e.register(buyer,BUYER,"Cap Buyer "+e.STAMP)
        buyer_id=e.login(buyer,BUYER,e.PASS)["user"]["id"]
        e.register(seller,SELLER,SELLER_NAME)
        seller_id=e.login(seller,SELLER,e.PASS)["user"]["id"]
        e.go(admin,"/login")
        admin_id=e.login(admin,e.ADMIN,e.APASS)["user"]["id"]
        goods=e.publish(seller,TITLE,20,[])
        e.approve(admin,TITLE)
        direct(buyer,9007199254740991,9007199254740991,404)
        direct(buyer,goods,admin_id,403)
        save("missing_and_forbidden_pair_has_no_capability_or_composer")

        direct(buyer,goods,seller_id,200,True)
        field=buyer.locator(".msg-page .chat-input input")
        button=buyer.locator(".msg-page .chat-input button")
        expect(button).to_be_enabled()
        assert send(buyer,"Synthetic existing history",200)["success"]
        expect(buyer.get_by_text("Synthetic existing history",exact=True)).to_be_visible()
        save("authorized_contact_real_send_and_history")

        # Hold periodic GET deliveries during the real admin disable to make the
        # race deterministic. No backend response is mocked: send is actual HTTP.
        held=[]
        hold=True
        def delay_poll(route):
            if route.request.method=="GET" and hold:
                held.append(route)
            else:
                route.continue_()
        buyer.route("**/api/messages?*",delay_poll)
        try:
            status_toggle(admin,seller_id,False)
            assert seller_ctx.request.get(e.BASE+"/api/auth/me").status==401
            expect(button).to_be_enabled() # old trusted snapshot deliberately held
            result=send(buyer,"Synthetic unsent draft",400)
            assert result["code"]=="RECIPIENT_UNAVAILABLE" and result["success"] is False
            expect(button).to_be_disabled(timeout=1500)
            expect(field).to_have_value("Synthetic unsent draft")
            expect(buyer.get_by_text("Synthetic existing history",exact=True)).to_be_visible()
            expect(buyer.locator(".conversation-unavailable")).to_be_visible()
        finally:
            hold=False
            for route in held:
                try: route.continue_()
                except Exception: pass
            buyer.unroute("**/api/messages?*",delay_poll)
        count=sum(r["method"]=="POST" and r["path"]=="/api/messages" for r in e.REPORT["network"])
        buyer.wait_for_timeout(300)
        assert sum(r["method"]=="POST" and r["path"]=="/api/messages" for r in e.REPORT["network"])==count
        expect(buyer.locator(".msg-row").filter(has_text="Synthetic unsent draft")).to_have_count(0)
        save("real_disable_denied_send_immediate_readonly_history_draft_preserved")

        status_toggle(admin,seller_id,True)
        expect(button).to_be_enabled(timeout=7500)
        expect(field).to_have_value("Synthetic unsent draft")
        assert sum(r["method"]=="POST" and r["path"]=="/api/messages" for r in e.REPORT["network"])==count
        with buyer.expect_response(lambda r:path_is(r,"/api/messages","POST")) as reply:
            button.click()
        assert reply.value.status==200 and reply.value.json()["success"]
        expect(buyer.get_by_text("Synthetic unsent draft",exact=True)).to_be_visible()
        expect(field).to_have_value("")
        save("real_reenable_same_chat_polling_no_auto_send_manual_send")

        count=sum(r["method"]=="POST" and r["path"]=="/api/messages" for r in e.REPORT["network"])
        status_toggle(admin,seller_id,False)
        expect(button).to_be_disabled(timeout=7500)
        assert sum(r["method"]=="POST" and r["path"]=="/api/messages" for r in e.REPORT["network"])==count
        expect(buyer.get_by_text("Synthetic existing history",exact=True)).to_be_visible()
        direct(buyer,goods,seller_id,200,False)
        expect(button).to_be_disabled()
        expect(buyer.get_by_text("Synthetic unsent draft",exact=True)).to_be_visible()
        # Reading existing history remains authorized, and no send was inserted
        # until the explicit successful click after reenabling.
        save("real_idle_disable_polling_and_direct_history_readonly")

        status_toggle(admin,seller_id,True)
        expect(button).to_be_enabled(timeout=7500)
        e.go(seller,"/login")
        e.login(seller,SELLER,e.PASS)
        direct(seller,goods,buyer_id,200,True)
        expect(seller.get_by_text("Synthetic unsent draft",exact=True)).to_have_count(1)
        expect(seller.get_by_text("Synthetic existing history",exact=True)).to_have_count(1)
        save("real_reenabled_seller_relogin_persisted_messages_exactly_once")
        assert not e.REPORT["errors"],e.REPORT["errors"]
        browser.close()
        print(f"PASS {len(PASSED)} real integration groups",flush=True)

if __name__=="__main__":
    main()

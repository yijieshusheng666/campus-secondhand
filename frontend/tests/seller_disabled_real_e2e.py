"""Real Chromium regression for seller suspension/eligibility (no mocked API).
Requires the same explicit disposable loopback env as dispute_real_e2e.py:
CAMPUS_DISPUTE_E2E_BASE, CAMPUS_DISPUTE_E2E_ADMIN_STUID,
CAMPUS_DISPUTE_E2E_ADMIN_PASSWORD; optional CHROME_PATH.
Creates exactly two synthetic user accounts, three listings and simulated orders.
"""
import os
from playwright.sync_api import sync_playwright, expect
import dispute_real_e2e as h

BASE=h.BASE
SELLER=h.PREFIX+"S"
TITLES={k:h.PREFIX+" "+v for k,v in {
    "fresh":"停用卖家新下单测试","pending":"停用卖家待付款历史","paid":"停用卖家已付款历史"}.items()}
ids={}
orders={}
checks=0

def passed(name):
    global checks
    checks+=1
    print("PASS",checks,name,flush=True)

def publish(s,a,key):
    h.goto(s,"/publish")
    s.get_by_placeholder("请输入商品名称").fill(TITLES[key])
    s.get_by_placeholder("请输入出售价格").fill("12.34")
    s.get_by_placeholder("详细描述商品成色、使用情况等").fill("合成卖家状态回归")
    j=h.post_ok(s,"/api/goods",lambda:h.button(s,"提交发布").click())
    ids[key]=j["goodsId"]
    s.wait_for_url("**/user")
    h.goto(a,"/admin/goods")
    a.get_by_placeholder("搜索标题 / 描述").fill(TITLES[key])
    h.button(a,"查询").click()
    row=a.locator(".el-table__body tr").filter(has_text=TITLES[key]).first
    expect(row).to_contain_text("待审核")
    row.get_by_role("button",name="通过",exact=True).click();h.confirm(a)
    expect(row).to_contain_text("在售")

def search(p,key,visible=True):
    h.goto(p,"/")
    p.get_by_placeholder("搜校园好物",exact=False).fill(TITLES[key])
    with p.expect_response(lambda r:r.request.method=="GET" and
                          ("/api/ai/search?" in r.url or ("/api/goods?" in r.url and "keyword=" in r.url))) as rr:
        h.button(p,"搜一搜").click()
    assert rr.value.ok
    j=rr.value.json();rows=j if isinstance(j,list) else j["data"]
    if visible:
        assert rows and rows[0]["id"]==ids[key] and rows[0]["publiclyPurchasable"] is True
    else:
        assert ids[key] not in {r["id"] for r in rows}
    card=p.locator(".goods-card").filter(has_text=TITLES[key])
    if visible:expect(card).to_be_visible()
    else:expect(card).to_have_count(0)
    return card

def checkout(p,key):
    search(p,key).get_by_role("button",name="我想要",exact=True).click()
    d=h.dialog(p,"确认订单")
    d.get_by_placeholder("收货人").fill("合成测试")
    d.get_by_placeholder("联系电话").fill("00000000000")
    d.get_by_placeholder("详细地址").fill("合成地址，仅测试")
    return d

def create(p,key):
    d=checkout(p,key)
    j=h.post_ok(p,"/api/orders",lambda:h.button(d,"创建订单").click())
    assert j["status"]=="待付款" and j["paymentMode"]=="simulation"
    orders[key]=j["orderId"]
    expect(d).not_to_be_visible()

def row(p,key,seller=False):
    h.goto(p,"/user" if seller else "/orders")
    item=p.locator(".sale-row" if seller else ".order-card").filter(has_text=TITLES[key])
    expect(item).to_be_visible()
    return item

def set_enabled(a,enabled):
    h.goto(a,"/admin/users")
    a.get_by_placeholder("搜索昵称 / 学号").fill(SELLER)
    h.button(a,"查询").click()
    row=a.locator(".el-table__body tr").filter(has_text=SELLER).first
    expect(row).to_be_visible()
    label="启用" if enabled else "禁用"
    with a.expect_response(lambda r:r.request.method=="PUT" and "/api/admin/users/" in r.url and r.url.endswith("/status")) as rr:
        row.get_by_role("button",name=label,exact=True).click();h.confirm(a)
    assert rr.value.ok and rr.value.json()["success"]
    expect(row.get_by_role("button",name="禁用" if enabled else "启用",exact=True)).to_be_visible()

def status(p,oid):
    data=p.context.request.get(BASE+"/api/orders").json()
    return next(x for x in data if x["id"]==oid)

def mutation(p,method,path,data,expected):
    r=p.context.request.fetch(BASE+"/api"+path,method=method,
        headers={"X-CSRF-Guard":"1"},data=data)
    assert r.status in expected, (path,r.status)
    return r.json()

def main():
    with sync_playwright() as p:
        args={"headless":True}
        if os.environ.get("CHROME_PATH"):args["executable_path"]=os.environ["CHROME_PATH"]
        browser=p.chromium.launch(**args)
        contexts=[browser.new_context(viewport={"width":1440,"height":980}) for _ in range(3)]
        b,s,a=[c.new_page() for c in contexts]
        guest=p.request.new_context()
        errors=[]
        for page in (b,s,a):page.on("pageerror",lambda e:errors.append(str(e)))
        try:
            h.register(b,"B");h.register(s,"S");h.login(a,h.ADMIN,h.ADMIN_PASSWORD)
            for key in TITLES:publish(s,a,key)
            passed("actual two synthetic accounts and three approved listings")
            create(b,"pending");create(b,"paid")
            h.order_action(b,row(b,"paid"),"模拟付款","待发货")
            stale=checkout(b,"fresh")
            passed("unpaid reservation and already-paid simulated order exist before suspension")
            set_enabled(a,False)
            assert s.context.request.get(BASE+"/api/auth/me").status==401
            with b.expect_response(lambda r:r.request.method=="POST" and r.url.endswith("/api/orders")) as rr:
                h.button(stale,"创建订单").click()
            assert rr.value.status==409 and rr.value.json()["code"]=="SELLER_UNAVAILABLE"
            expect(stale).not_to_be_visible()
            passed("actual admin suspension revokes seller session; already-open checkout denied and refreshed")
            assert guest.get(BASE+f"/api/goods/{ids['fresh']}").status==404
            search(b,"fresh",False)
            ordinary=guest.get(BASE+"/api/goods",params={"keyword":TITLES["fresh"]}).json()
            assert all(x["id"]!=ids["fresh"] for x in ordinary)
            j=mutation(b,"POST","/orders",{"goodsId":ids["fresh"],"receiver":"合成测试","phone":"123456","address":"合成"},(409,))
            assert j["code"]=="SELLER_UNAVAILABLE"
            passed("disabled seller not public in live catalog, exact AI search, detail or direct create")
            # The real bounded scheduler may cancel before this check, or buyer can cancel pending.
            r=row(b,"pending")
            expect(r.get_by_role("button",name="模拟付款",exact=True)).to_have_count(0)
            if "待付款" in r.locator(".order-tags").inner_text():
                expect(r).to_contain_text("卖家账号暂不可交易")
                pay=mutation(b,"PUT",f"/orders/{orders['pending']}/status",{"status":"待发货"},(400,409))
                if status(b,orders["pending"])["status"]=="待付款":
                    assert pay["code"]=="SELLER_UNAVAILABLE"
                    # A real scheduler tick may concurrently have closed it. Both
                    # buyer cancellation and already-canceled terminal result are valid.
                    with b.expect_response(lambda response:response.request.method=="PUT" and response.url.endswith(f"/api/orders/{orders['pending']}/status")) as rr:
                        r.get_by_role("button",name="取消订单",exact=True).click();h.confirm(b)
                    assert rr.value.status in (200,400)
            assert status(b,orders["pending"])["status"]=="已取消"
            passed("prior unpaid reservation cannot pay, buyer cancellation or actual scheduler releases stock")
            assert status(b,orders["paid"])["status"]=="待发货"
            history=b.context.request.get(BASE+f"/api/orders/{orders['paid']}/events")
            assert history.ok and len(history.json()["data"])==2
            r=row(b,"paid");expect(r).to_contain_text("已有订单的退款及平台介入权益仍然保留")
            h.order_action(b,r,"申请退款","退款中")
            passed("paid order ledger/state preserved; buyer refund remedy remains available")
            set_enabled(a,True)
            h.login(s,SELLER,h.PASSWORD)
            h.order_action(s,row(s,"paid",True),"同意模拟退款","已退款")
            expect(row(b,"paid")).to_contain_text("已退款")
            search(b,"fresh")
            search(b,"pending")
            search(b,"paid")
            create(b,"fresh")
            h.order_action(b,row(b,"fresh"),"取消订单","已取消")
            passed("re-enable restores legitimate stock; historic refund and new valid trade both work")
            assert not errors,errors
            passed("no uncaught browser exceptions")
        finally:
            guest.dispose()
            browser.close()

if __name__=="__main__":
    main()
    print("ALL",checks,"actual Chromium disabled-seller checks passed")

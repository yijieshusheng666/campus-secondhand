"""Real HTTP smoke of an explicitly disposable loopback Web/API/AI/MySQL stack.

Creates synthetic users, goods, simulated order and review. Never run against
existing or production data. Optional browser uses the real backend, not mocks.
"""
import argparse
import json
import os
import secrets
import struct
import zlib
from urllib.parse import urlparse
import requests


def require(condition, label):
    if not condition:
        raise AssertionError(label)


def png_fixture():
    def chunk(name, payload):
        return struct.pack(">I", len(payload)) + name + payload + struct.pack(">I", zlib.crc32(name + payload) & 0xffffffff)
    header = struct.pack(">IIBBBBB", 4, 4, 8, 2, 0, 0, 0)
    rows = b"".join(bytes([0, 127, 156, 209, 127, 156, 209, 127, 156, 209, 127, 156, 209]) for _ in range(4))
    return bytes([137,80,78,71,13,10,26,10]) + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url",default="http://127.0.0.1:8091")
    parser.add_argument("--disposable",action="store_true",help="confirm the entire connected stack/DB is disposable")
    parser.add_argument("--browser",action="store_true",help="run an additional real Chromium login/route smoke")
    args=parser.parse_args()
    base=args.base_url.rstrip("/")
    parsed=urlparse(base)
    if not args.disposable or parsed.scheme!="http" or parsed.hostname not in ("127.0.0.1","localhost","::1") or parsed.path or parsed.query or parsed.username:
        parser.error("Only an explicitly disposable HTTP loopback stack may be mutated")
    admin_id=os.environ.get("CAMPUS_SMOKE_ADMIN_STUID")
    admin_pw=os.environ.get("CAMPUS_SMOKE_ADMIN_PASSWORD")
    require(bool(admin_id and admin_pw), "Set the disposable bootstrap admin environment")
    nonce=secrets.token_hex(5)
    seller_id="sell"+nonce
    buyer_id="buyer"+nonce
    password="TestOnly9"+secrets.token_urlsafe(16)
    title="审计测试台灯"+nonce

    def session():
        s=requests.Session()
        s.trust_env=False
        s.headers.update({"X-CSRF-Guard":"1","Origin":base})
        return s

    def req(s,method,path,expected=200,**kw):
        r=s.request(method,base+path,timeout=20,allow_redirects=False,**kw)
        require(r.status_code in (expected if isinstance(expected,tuple) else (expected,)),f"{method} {path}: expected {expected}, got {r.status_code}")
        return r

    def ok(r,label):
        payload=r.json()
        require(isinstance(payload,dict) and payload.get("success") is True,label)
        return payload

    def login(s,account,pw):
        r=req(s,"POST","/api/login",data={"stuid":account,"password":pw})
        payload=ok(r,"Login response unsuccessful")
        require("token" not in payload and bool(s.cookies),"Cookie-only login expected")
        require("HttpOnly" in r.headers.get("Set-Cookie","") and "SameSite=Strict" in r.headers.get("Set-Cookie",""),"Session cookie security attributes missing")
        return payload["user"]

    with session() as guest, session() as admin, session() as seller, session() as buyer:
        require("<html" in req(guest,"GET","/").text.lower(),"Static Web entrypoint expected")
        req(guest,"GET","/api/auth/me",401)
        req(guest,"GET","/api/ai/ops/kb/shards",(401,403))
        cat=req(guest,"GET","/api/categories").json()
        require(isinstance(cat,list) and cat,"Categories fixture missing")
        category=cat[0]["name"]
        login(admin,admin_id,admin_pw)
        ok(req(admin,"GET","/api/ai/ops/kb/shards"),"Java trusted AI ops proxy")
        for account,name,sess in ((seller_id,"审计卖家",seller),(buyer_id,"审计买家",buyer)):
            ok(req(guest,"POST","/api/register",data={"stuid":account,"username":name,"password":password}),"Fixture register")
            login(sess,account,password)

        # V7: applicants' claim data is only disclosed during audited review.
        claimant=ok(req(buyer,"GET","/api/auth/me"),"Claimant session")["user"]["id"]
        identity=ok(req(buyer,"POST","/api/user/verify",json={"realName":"测试姓名"}),"Submit synthetic identity claim")
        require(identity["verificationStatus"]=="PENDING" and not identity["verified"],"No self-approval")
        base_verify=f"/api/admin/users/{claimant}/verification"
        roster=ok(req(admin,"GET","/api/admin/users",params={"kw":buyer_id}),"Minimized admin list")["data"]
        require(len(roster)==1 and roster[0]["stuid"]!=buyer_id and "realName" not in roster[0],"Identity data leaked in bulk list")
        req(seller,"GET",base_verify+"-detail",403)
        evidence="SYNTHETIC-AUDIT-ONLY-"+nonce
        decision={"approved":True,"evidenceReference":evidence}
        req(admin,"PUT",base_verify,409,json=decision)
        review_response=req(admin,"GET",base_verify+"-detail")
        detail=ok(review_response,"Audited claim review")["data"]
        require("no-store" in review_response.headers.get("Cache-Control","") and detail["stuid"]==buyer_id and detail["realName"]=="测试姓名","Scoped identity disclosure")
        ok(req(admin,"PUT",base_verify,json=decision),"Synthetic manual approval")
        req(seller,"GET",base_verify+"-history",403)
        hist_resp=req(admin,"GET",base_verify+"-history")
        require("no-store" in hist_resp.headers.get("Cache-Control","") and ok(hist_resp,"Audited history")["data"][0]["evidenceReference"]==evidence,"Audited evidence read")
        if not args.browser:
            withdrawn=ok(req(buyer,"POST","/api/user/verification/withdraw",json={}),"Withdraw current identity")
            require(withdrawn["verificationStatus"]=="NONE" and not withdrawn["verified"],"Withdrawal state")
            require(ok(req(admin,"GET",base_verify+"-history"),"Retained history")["data"][0]["evidenceReference"]==evidence,"Cannot silently delete historical decision")

        payload=ok(req(seller,"POST","/api/goods",data={"title":title,"category":category,"description":"仅本地隔离测试台灯","price":"20.00"},
                       files=[("images",("fixture.png",png_fixture(),"image/png"))]),"Create product fixture")
        goods_id=payload["goodsId"]
        req(guest,"GET",f"/api/goods/{goods_id}",404)
        detail=req(seller,"GET",f"/api/goods/{goods_id}").json()
        img=detail["images"][0]["imageUrl"]
        req(guest,"GET",img,(401,403,404))
        req(seller,"GET",img,200)
        req(seller,"PUT",f"/api/admin/goods/{goods_id}/audit",403,json={"approved":True})
        ok(req(admin,"PUT",f"/api/admin/goods/{goods_id}/audit",json={"approved":True}),"Approve fixture")
        req(guest,"GET",f"/api/goods/{goods_id}")
        req(guest,"GET",img)
        ok(req(admin,"POST","/api/ai/reindex",json={}),"Rebuild AI index via trusted Java proxy")
        search=ok(req(guest,"GET","/api/ai/search",params={"keyword":title,"topK":10}),"AI search")
        require(any(x["id"]==goods_id for x in search.get("data",[])),"New approved good missing from AI search")

        stream=req(guest,"POST","/api/ai/chat/stream",json={"question":"如何发布二手商品？","history":[]})
        require("text/event-stream" in stream.headers.get("Content-Type",""),"Expected SSE")
        # SSE is UTF-8 by spec. Do not use requests' text default for text/*,
        # and don't split on Unicode line-separators inside Chinese JSON.
        text=stream.content.decode("utf-8").replace(chr(13)+chr(10),chr(10)).replace(chr(13),chr(10))
        events=[]
        for block in text.split(chr(10)*2):
            data=[line[5:].lstrip(" ") for line in block.split(chr(10)) if line.startswith("data:")]
            if data:
                events.append(json.loads(chr(10).join(data)))
        require(events and events[-1].get("event")=="done" and bool(events[-1].get("answer")),"Missing terminal answer in real SSE")

        order=ok(req(buyer,"POST","/api/orders",json={"goodsId":goods_id,"receiver":"测试收件","phone":"13800000000","address":"仅隔离测试虚构地址"}),"Create simulated order")
        order_id=order["orderId"]
        require(order.get("paymentMode")=="simulation" and order.get("status")=="待付款","No direct real payment path")
        req(guest,"GET",f"/api/goods/{goods_id}",404)
        for client,state in ((buyer,"待发货"),(seller,"已发货"),(buyer,"已完成")):
            ok(req(client,"PUT",f"/api/orders/{order_id}/status",json={"status":state}),"Simulated transition "+state)
        history=ok(req(buyer,"GET",f"/api/orders/{order_id}/events"),"Simulated state events")
        require(history.get("paymentMode")=="simulation" and len(history.get("data",[]))>=4,"Missing simulated event log")
        review={"orderId":order_id,"score":5,"content":"仅隔离测试评价"}
        ok(req(buyer,"POST","/api/reviews",json=review),"Completed-order review")
        req(buyer,"POST","/api/reviews",(400,409),json=review)
        req(buyer,"POST","/api/auth/logout",200,json={})
        req(buyer,"GET","/api/auth/me",401)

    if args.browser:
        from playwright.sync_api import expect,sync_playwright
        with sync_playwright() as p:
            b=p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL","chrome") or None,headless=True)
            context=b.new_context(viewport={"width":1280,"height":850})
            page=context.new_page()
            page.goto(base+"/orders")
            expect(page).to_have_url(base+"/login?redirect=/orders")
            page.get_by_placeholder("请输入学号").filter(visible=True).fill(buyer_id)
            page.get_by_placeholder("请输入密码").filter(visible=True).fill(password)
            page.get_by_role("button",name="登录",exact=True).click()
            expect(page).to_have_url(base+"/orders")
            expect(page.get_by_text("模拟担保交易 · 不发生真实支付、托管、退款或放款")).to_be_visible()
            expect(page.get_by_text(title,exact=True)).to_be_visible(timeout=10000)
            cookie=next(c for c in context.cookies() if c["name"]=="CAMPUS_SESSION")
            require(cookie["httpOnly"] and cookie["sameSite"]=="Strict","Browser did not receive secure session attributes")
            require(page.evaluate("localStorage.getItem('token')===null"),"Legacy token persisted")
            page.goto(base+"/user")
            expect(page.get_by_text("人工核验通过",exact=True)).to_be_visible(timeout=10000)
            page.get_by_role("button",name="撤回身份核验",exact=True).click()
            page.get_by_role("button",name="确认撤回",exact=True).click()
            expect(page.get_by_role("button",name="申请身份核验",exact=True)).to_be_visible(timeout=10000)
            page.goto(base+"/admin/users")
            expect(page).to_have_url(base+"/forbidden")
            b.close()
    print("PASS: real Web entry, auth cookie, audited identity claim/approval/withdrawal, privileged AI ops token, image ACL, listing audit, index search, SSE, simulated order lifecycle and logout"+(", Chromium" if args.browser else ""))


if __name__=="__main__":
    main()
